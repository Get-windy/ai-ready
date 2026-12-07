#!/usr/bin/env python3
"""
本地出口转发（最小 HTTP CONNECT 代理）+ 健康检查服务。

用途：生产 sync-engine 设置 HTTPS_PROXY 指向本代理，代理用本地网络出口访问
ql361。只允许 ql361 域名，拒绝其它目标，避免变成开放代理。

链路：
  生产 sync-engine --HTTPS_PROXY--> 172.17.0.1:7890
    -> socat -> 生产 127.0.0.1:7890
    -> SSH -R -> 本地 127.0.0.1:7890
    -> 本代理 -> 本地出口 -> ql361

  本地管理端页面 --> http://127.0.0.1:7891/health --> 判断代理是否在跑

安全边界：
  · 只允许 PROXY_ALLOW_SUFFIXES 里的域名；
  · 可选 PROXY_AUTH=user:pass，要求 Proxy-Authorization: Basic；
  · 本代理只应绑定回环/隧道入口，不暴露公网。

两个服务（CONNECT 代理 7890、健康服务 7891）跑在同一个 asyncio 事件循环里，
任一启动失败则进程以非 0 退出码退出。
"""
from __future__ import annotations

import asyncio
import base64
import json
import os
import sys

# ── 配置 ──
HOST = os.environ.get("PROXY_HOST", "0.0.0.0")
# 容器内必须监听 0.0.0.0 才能被端口映射命中；此处默认值仅作兜底
PORT = int(os.environ.get("PROXY_PORT", "7890"))
HEALTH_HOST = os.environ.get("HEALTH_HOST", "0.0.0.0")
HEALTH_PORT = int(os.environ.get("HEALTH_PORT", "7891"))

ALLOW = [
    s.strip().lower()
    for s in os.environ.get("PROXY_ALLOW_SUFFIXES", ".ql361.com,ql361.com").split(",")
    if s.strip()
]
AUTH = (os.environ.get("PROXY_AUTH") or "").strip()
MAX_CONN = int(os.environ.get("PROXY_MAX_CONN", "200"))
_SEM = asyncio.Semaphore(MAX_CONN)

# 健康服务的 CORS 头：管理端页面可能与健康地址不同源
_CORS = {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Headers": "*",
    "Access-Control-Allow-Methods": "GET,OPTIONS",
}


def _allowed(host: str) -> bool:
    h = host.lower().strip("[]")
    for suffix in ALLOW:
        base = suffix.lstrip(".")
        if h == base or h.endswith("." + base):
            return True
    return False


def _auth_ok(headers: dict[str, str]) -> bool:
    if not AUTH:
        return True
    want = "Basic " + base64.b64encode(AUTH.encode("utf-8")).decode("ascii")
    return (headers.get("proxy-authorization") or "").strip() == want


# ── CONNECT 代理（7890）──


async def _pipe(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
    try:
        while True:
            data = await reader.read(65536)
            if not data:
                break
            writer.write(data)
            await writer.drain()
    except Exception:
        pass
    finally:
        try:
            writer.close()
        except Exception:
            pass


async def _reject(writer: asyncio.StreamWriter, status: str) -> None:
    try:
        writer.write(f"HTTP/1.1 {status}\r\nConnection: close\r\n\r\n".encode("ascii"))
        await writer.drain()
    except Exception:
        pass
    finally:
        try:
            writer.close()
        except Exception:
            pass


async def handle(client_reader: asyncio.StreamReader, client_writer: asyncio.StreamWriter) -> None:
    async with _SEM:
        try:
            head = await asyncio.wait_for(client_reader.readuntil(b"\r\n\r\n"), timeout=15)
        except Exception:
            await _reject(client_writer, "408 Request Timeout")
            return
        if len(head) > 16384:
            await _reject(client_writer, "431 Request Header Fields Too Large")
            return
        try:
            lines = head.decode("iso-8859-1").split("\r\n")
            method, target, _ = lines[0].split(" ", 2)
        except Exception:
            await _reject(client_writer, "400 Bad Request")
            return

        headers: dict[str, str] = {}
        for line in lines[1:]:
            if ":" in line:
                key, value = line.split(":", 1)
                headers[key.strip().lower()] = value.strip()

        # 非 CONNECT：直接 405，不接受明文转发（避免被当成普通 HTTP 代理）
        if method.upper() != "CONNECT":
            await _reject(client_writer, "405 Method Not Allowed")
            return
        if not _auth_ok(headers):
            await _reject(client_writer, "407 Proxy Authentication Required")
            return

        if ":" in target:
            host, port_text = target.rsplit(":", 1)
            try:
                port = int(port_text)
            except ValueError:
                port = 443
        else:
            host, port = target, 443
        host = host.strip("[]")

        # 只允许转发 ql361 域名；其它目标一律 403
        if not _allowed(host):
            print(f"DENY {host}:{port}", flush=True)
            await _reject(client_writer, "403 Forbidden")
            return

        try:
            upstream_reader, upstream_writer = await asyncio.wait_for(
                asyncio.open_connection(host, port), timeout=15,
            )
        except Exception as e:  # noqa: BLE001 - 代理失败按 502 返回，不崩
            print(f"CONNECT {host}:{port} failed ({type(e).__name__})", flush=True)
            await _reject(client_writer, "502 Bad Gateway")
            return

        # 日志只打印目标，绝不打印凭据
        print(f"CONNECT {host}:{port}", flush=True)
        try:
            client_writer.write(b"HTTP/1.1 200 Connection Established\r\n\r\n")
            await client_writer.drain()
        except Exception:
            upstream_writer.close()
            return

        await asyncio.gather(
            _pipe(client_reader, upstream_writer),
            _pipe(upstream_reader, client_writer),
        )


# ── 健康服务（7891）──


def _health_response(status: str, body: bytes, extra: dict[str, str] | None = None) -> bytes:
    headers = {
        "Content-Type": "application/json; charset=utf-8",
        "Content-Length": str(len(body)),
        "Cache-Control": "no-store",
        "Connection": "close",
    }
    headers.update(_CORS)
    if extra:
        headers.update(extra)
    head = "".join(f"{k}: {v}\r\n" for k, v in headers.items())
    return f"HTTP/1.1 {status}\r\n{head}\r\n".encode("ascii") + body


async def handle_health(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
    try:
        try:
            head = await asyncio.wait_for(reader.readuntil(b"\r\n\r\n"), timeout=10)
        except Exception:
            writer.close()
            return

        try:
            first = head.decode("iso-8859-1").split("\r\n", 1)[0]
            method, target, *_ = first.split(" ")
        except Exception:
            writer.write(_health_response("400 Bad Request", b'{"ok": false}'))
            await writer.drain()
            return

        method = method.upper()
        path = target.split("?", 1)[0]

        if method == "OPTIONS":
            writer.write(
                (
                    "HTTP/1.1 204 No Content\r\n"
                    + "".join(f"{k}: {v}\r\n" for k, v in _CORS.items())
                    + "Content-Length: 0\r\nConnection: close\r\n\r\n"
                ).encode("ascii")
            )
            await writer.drain()
            return

        if method == "GET" and path == "/health":
            body = json.dumps({"ok": True, "proxy": str(PORT)}, separators=(",", ":")).encode("utf-8")
            writer.write(_health_response("200 OK", body))
            await writer.drain()
            return

        if method in ("GET", "HEAD"):
            writer.write(_health_response("404 Not Found", b'{"ok": false,"error":"not found"}'))
            await writer.drain()
            return

        writer.write(
            _health_response(
                "405 Method Not Allowed",
                b'{"ok": false,"error":"method not allowed"}',
                {"Allow": "GET,OPTIONS"},
            )
        )
        await writer.drain()
    except Exception:
        pass
    finally:
        try:
            writer.close()
        except Exception:
            pass


# ── 启动 ──


async def main() -> None:
    # 两个服务在同一事件循环；任一失败都会抛异常 -> 非 0 退出
    proxy_server = await asyncio.start_server(handle, HOST, PORT)
    try:
        health_server = await asyncio.start_server(handle_health, HEALTH_HOST, HEALTH_PORT)
    except Exception:
        proxy_server.close()
        raise

    print(
        f"onprem proxy listening on {HOST}:{PORT} "
        f"allow={ALLOW} auth={'on' if AUTH else 'off'}",
        flush=True,
    )
    print(f"health server listening on {HEALTH_HOST}:{HEALTH_PORT}", flush=True)

    async with proxy_server, health_server:
        await asyncio.gather(
            proxy_server.serve_forever(),
            health_server.serve_forever(),
        )


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        sys.exit(0)
    except SystemExit:
        raise
    except Exception as e:  # noqa: BLE001 - 启动失败必须以非 0 退出
        print(f"FATAL startup error: {type(e).__name__}: {e}", file=sys.stderr, flush=True)
        sys.exit(1)
