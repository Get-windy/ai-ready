#!/usr/bin/env python3
"""
方案 B：本地同步节点控制代理。

生产 backend 的「启动同步 / 停止同步」通过 SSH 反向隧道 + 生产侧回环桥接调用本服务：
  POST /start  -> docker compose up -d
  POST /stop   -> docker compose stop
  GET  /health -> 容器是否在跑

安全边界：
  · 只监听 127.0.0.1，不暴露到办公网/公网；
  · 必须带 X-Control-Token，token 为空时拒绝启动；
  · 只能执行固定的 compose 文件与服务名，不接受调用方传命令。
"""
from __future__ import annotations

import json
import os
import subprocess
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HERE = Path(__file__).resolve().parent
# 容器名（health 用）与 compose 服务名（up/stop 用）可以不同：
#   本地：service=sync-engine-onprem, container=sync-engine-onprem
#   生产：service=sync-engine,          container=ai-ready-sync-engine
CONTAINER_NAME = os.environ.get("ONPREM_SERVICE", "sync-engine-onprem")
COMPOSE_SERVICE = os.environ.get("ONPREM_COMPOSE_SERVICE", CONTAINER_NAME)
HOST = os.environ.get("ONPREM_CONTROL_HOST", "127.0.0.1")
PORT = int(os.environ.get("ONPREM_CONTROL_PORT", "9801"))
# 生产端控制代理与本地端共用这一份脚本：用环境变量区分 compose 文件/工作目录。
# COMPOSE_FILE 留空时让 compose 自动加载 compose/docker-compose + override，
# 这样生产端能吃到 docker-compose.override.yml，而不需要把长串 -f 写进 systemd。
COMPOSE_FILE = os.environ.get("ONPREM_COMPOSE_FILE", "")
COMPOSE_ENV = os.environ.get("ONPREM_COMPOSE_ENV", ".env")
COMPOSE_CWD = os.environ.get("ONPREM_COMPOSE_CWD", str(HERE))


def _load_dotenv() -> dict[str, str]:
    """读取本目录 .env（只做简单的 KEY=VALUE，不支持多行/插值）。"""
    data: dict[str, str] = {}
    path = HERE / ".env"
    if not path.exists():
        return data
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        data[key.strip()] = value.strip().strip('"').strip("'")
    return data


_ENV = _load_dotenv()
TOKEN = (
    os.environ.get("ONPREM_CONTROL_TOKEN")
    or os.environ.get("SYNC_ENGINE_CONTROL_TOKEN")
    or _ENV.get("ONPREM_CONTROL_TOKEN", "")
).strip()


def _run(args: list[str]) -> tuple[int, str]:
    """执行固定命令，返回 (exit_code, 合并输出)。失败不抛。"""
    try:
        proc = subprocess.run(
            args, cwd=COMPOSE_CWD, capture_output=True, text=True, timeout=180,
        )
        return proc.returncode, (proc.stdout or "") + (proc.stderr or "")
    except Exception as e:  # noqa: BLE001 - 控制面失败要返回给人看，而不是崩掉
        return 1, f"{type(e).__name__}: {e}"


def _compose(*args: str) -> tuple[int, str]:
    cmd = ["docker", "compose", "--env-file", COMPOSE_ENV]
    if COMPOSE_FILE:
        cmd += ["-f", COMPOSE_FILE]
    cmd += list(args)
    return _run(cmd)


def _container_running() -> bool:
    code, out = _run(["docker", "inspect", "-f", "{{.State.Running}}", CONTAINER_NAME])
    return code == 0 and out.strip().lower() == "true"


class Handler(BaseHTTPRequestHandler):
    def _send(self, code: int, payload: dict) -> None:
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _authorized(self) -> bool:
        if not TOKEN:
            return False
        return (self.headers.get("X-Control-Token") or "").strip() == TOKEN

    def do_GET(self) -> None:  # noqa: N802 - BaseHTTPRequestHandler 约定
        if self.path.split("?", 1)[0] != "/health":
            self._send(404, {"ok": False, "message": "not found"})
            return
        try:
            self._send(200, {"ok": True, "running": _container_running()})
        except Exception as e:  # noqa: BLE001
            self._send(503, {"ok": False, "error": str(e)})

    def do_POST(self) -> None:  # noqa: N802
        if not self._authorized():
            self._send(401, {"ok": False, "message": "invalid control token"})
            return
        action = self.path.split("?", 1)[0].strip("/")
        if action not in ("start", "stop"):
            self._send(404, {"ok": False, "message": "not found"})
            return
        if action == "start":
            code, out = _compose("up", "-d", COMPOSE_SERVICE)
        else:
            code, out = _compose("stop", COMPOSE_SERVICE)
        self._send(
            200 if code == 0 else 500,
            {"ok": code == 0, "running": _container_running(), "output": out[-2000:]},
        )

    def log_message(self, fmt: str, *args) -> None:
        sys.stderr.write("%s - %s\n" % (self.address_string(), fmt % args))


def main() -> None:
    if not TOKEN:
        print("ONPREM_CONTROL_TOKEN 为空，拒绝启动未鉴权的控制服务", file=sys.stderr)
        raise SystemExit(2)
    server = ThreadingHTTPServer((HOST, PORT), Handler)
    print(f"onprem control listening on http://{HOST}:{PORT}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
