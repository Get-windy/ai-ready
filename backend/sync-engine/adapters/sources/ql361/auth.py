"""
QL361 认证模块

处理来肯云商的登录认证流程:
1. 账号密码登录获取 token/sign（新版 JSON 响应）
2. 子域名认证（访问 desktop.html 带 token_/verify_ 参数）
3. 管理认证令牌

新 API 端点: 22stable.ql361.com/v_22stable/api.cc
认证方式: URL 查询参数 &s=xxx&tok=xxx

**会话持久化（重启免重登）**
ql361 同一账号是「后登录踢前登录」，每多登一次就多一次把租户自己在网页端的操作
顶下线的机会，频繁登录还会被平台判为异常登录甚至锁号。而引擎重启（发版、容器
重建、OOM）本身并不代表源站会话失效 —— 只要 tok/s 还有效，就完全没必要重登。
因此这里把登录会话**加密落盘**（AES-256-GCM，密钥复用 core.crypto 的
SYNC_CRED_KEY），下次启动时尽最大努力复用，把「重启 → 重登 → 踢号」这条链路掐断。
持久化是 best-effort：任何异常都只记日志，绝不影响登录流程本身。
"""
from __future__ import annotations

import asyncio
import hashlib
import json
import os
import time
from pathlib import Path
from typing import Any, Dict, Optional, Tuple

import httpx
from loguru import logger

from core.engine_metrics import increment

# ── 会话持久化的环境变量（**全部调用时读取**，不在 import 时固化）──────
# 固化会在测试里造成「先 import 再改环境变量不生效」的假象，也让运维改 env
# 后必须重启进程才能生效，与其它配置项口径不一致。
ENV_SESSION_PERSIST = "SYNC_SESSION_PERSIST"
ENV_SESSION_MAX_AGE_MINUTES = "SYNC_SESSION_MAX_AGE_MINUTES"
ENV_SESSION_DIR = "SYNC_SESSION_DIR"

# 默认会话最长可复用时长（分钟）。480 = 8 小时：跨一个夜班/一次发版窗口仍能复用，
# 又不至于把一个早就被平台回收的会话一直当成有效（那样反而会白跑一轮请求再重登）。
DEFAULT_SESSION_MAX_AGE_MINUTES = 480.0

# 防锁窗口与阈值（登录时间戳滑动窗口）
_LOGIN_WINDOW_SECONDS = 300.0
_LOGIN_WINDOW_MAX = 5


def _env_flag(name: str, default: bool = True) -> bool:
    """读布尔型环境变量：缺省/空串取默认，``0``/``false``/``no``/``off`` 视为关闭。"""
    raw = (os.environ.get(name) or "").strip().lower()
    if not raw:
        return default
    return raw not in ("0", "false", "no", "off")


def _env_float(name: str, default: float) -> float:
    """读浮点型环境变量；非法或负数回落到默认值。"""
    raw = (os.environ.get(name) or "").strip()
    if not raw:
        return default
    try:
        value = float(raw)
    except (TypeError, ValueError):
        logger.debug("环境变量 {} 不是合法数字（{}），使用默认值 {}", name, raw, default)
        return default
    if value < 0:
        return default
    return value


def session_persist_enabled() -> bool:
    """是否启用登录会话持久化（``SYNC_SESSION_PERSIST``，默认开启）。"""
    return _env_flag(ENV_SESSION_PERSIST, True)


def session_max_age_seconds() -> float:
    """会话可复用的最长时长（秒），来自 ``SYNC_SESSION_MAX_AGE_MINUTES``。"""
    return _env_float(ENV_SESSION_MAX_AGE_MINUTES, DEFAULT_SESSION_MAX_AGE_MINUTES) * 60.0


def session_dir() -> Path:
    """
    会话目录：``SYNC_SESSION_DIR`` 覆盖，默认 ``<settings.project_root>/runtime/sessions``。

    默认放在项目内而不是用户家目录：与 logs/ 同级，容器里挂载项目卷时能一起持久化。
    """
    raw = (os.environ.get(ENV_SESSION_DIR) or "").strip()
    if raw:
        return Path(raw)
    from config import settings

    return Path(settings.project_root) / "runtime" / "sessions"


class QLAuthError(Exception):
    """认证相关错误"""


class QLAuthManager:
    """
    来肯云商认证管理器

    维护登录会话，自动处理认证和令牌刷新。

    Args:
        base_url: 主站地址（默认 https://www.ql361.com）
        username: 登录账号
        password: 登录密码
        timeout: HTTP 请求超时秒数

    Examples:
        >>> auth = QLAuthManager(username="xxx", password="yyy")
        >>> await auth.login()
        >>> auth.get_request_params()
        {"s": "...", "tok": "...", "pagetype": "crmoa", "from": "allinoneclient", "platform": "pc"}
    """

    def __init__(
        self,
        username: str,
        password: str,
        base_url: str = "https://www.ql361.com",
        timeout: float = 30.0,
    ):
        self.base_url = base_url.rstrip("/")
        self.username = username
        self.password = password
        self.timeout = timeout

        self._client: Optional[httpx.AsyncClient] = None
        # 建 `_client` 时所用的中转开关版本（core/relay.version()）。
        # -1 = 还没建过客户端 / 已被 close() 复位，下一次取 client 必定重建。
        self._proxy_version: int = -1
        self._tok: Optional[str] = None
        self._s: Optional[str] = None
        self._subdomain: Optional[str] = None
        self._version_path: Optional[str] = None
        self._last_login: float = 0.0
        # 重登单飞锁（惰性创建，避免在没有事件循环时构造 asyncio 原语）
        self._login_lock: Optional["asyncio.Lock"] = None
        # 登录时间戳滑动窗口 —— 用于"防锁"熔断（见 login 里的说明）
        self._login_times: list[float] = []

        # 构造末尾尝试恢复上次进程留下的加密会话。**best-effort**：
        # 失败只记日志，实例照常可用（_tok/_s 为空 ⇒ ensure_logged_in 会正常登录）。
        if session_persist_enabled():
            self._load_session()

    @property
    def client(self) -> httpx.AsyncClient:
        """
        当前 HTTP 客户端（惰性创建；**中转开关变化时自动重建**）。

        为什么要认版本号：`core.relay` 每 5s 把「本地中转同步」开关读进进程内状态，
        开关一变，后续请求就必须换出口（开启 = 走本地 CONNECT 代理，关闭 = 直连）。
        但**不能每取一次就重建** —— 重建会丢掉连接池和源站下发的 WAF cookie
        （`acw_tc` 等），反而更容易触发风控。所以只在 `relay.version()` 变了才换。

        旧客户端不能直接丢掉：httpx 的 `aclose()` 是协程，而本属性是同步的，
        所以把它摘下来之后交给事件循环异步关闭；没有运行中的循环时（同步上下文/退出阶段）
        只能放弃等待 —— 此时进程即将结束，连接由 OS 回收，不影响正确性。
        """
        from core import relay

        ver = relay.version()
        if self._client is not None and ver != self._proxy_version:
            old = self._client
            # 先摘下来再关：并发取 client 的协程不会拿到一个正在被关闭的实例
            self._client = None
            try:
                asyncio.get_running_loop().create_task(old.aclose())
            except RuntimeError:
                # 没有运行中的事件循环：无法异步关闭，直接放弃（进程退出/同步上下文）
                logger.debug("中转开关变化但无运行中的事件循环，旧 HTTP 客户端未显式关闭")
            except Exception as e:  # noqa: BLE001 - 关闭旧客户端失败不能挡住新建
                logger.debug("关闭旧 HTTP 客户端失败（忽略）: {}", e)

        if self._client is None:
            kwargs: Dict[str, Any] = {
                "timeout": httpx.Timeout(self.timeout),
                "follow_redirects": True,
                "headers": {
                    "User-Agent": (
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                        "AppleWebKit/537.36 (KHTML, like Gecko) "
                        "Chrome/120.0.0.0 Safari/537.36"
                    ),
                },
            }
            # 本地中转同步：开启时所有 ql361 请求走 HTTP CONNECT 代理
            # （配置见 core/relay.py；关闭时保持服务端直连，与改造前一致）。
            proxy = relay.proxy_url()
            if proxy:
                kwargs["proxy"] = proxy
            self._client = httpx.AsyncClient(**kwargs)
            self._proxy_version = ver
            if proxy:
                logger.info("ql361 HTTP 客户端已切换到本地中转代理: {}", proxy)
        return self._client

    async def login(self, force: bool = False) -> None:
        """
        执行完整登录流程（**单飞**：并发的重登只真正执行一次）

        Args:
            force: 是否强制重新登录（忽略 10 分钟的会话缓存）

        Raises:
            QLAuthError: 登录失败
        """
        if not force and self._tok and self._s and (time.time() - self._last_login < 600):
            logger.debug("使用缓存的登录会话")
            return

        # ⚠️ 必须串行化：`_fetch_details` 并发发几十个详情请求，一旦会话失效，
        #    它们会同时走到这里。没有这把锁时每个协程各登一次 ——
        #    而 ql361 同一账号是「后登录踢前登录」⇒ 后登的把先登的顶掉，先登的请求报
        #    "已退出登录"又去重登 …… 永远收敛不了
        #    （2026-09-30 实测日志：同一秒里两条"登录成功"夹两条"认证错误"，补明细卡死）。
        if self._login_lock is None:
            import asyncio

            self._login_lock = asyncio.Lock()
        # 进锁前记下"我看到的登录时刻"，用来判断**等锁期间**是否有别人替我们登过了
        observed_last_login = self._last_login
        async with self._login_lock:
            # 等锁期间有别的协程刚登成功 ⇒ 直接复用它的会话。
            # 判据是"登录时刻变了"，而不是"刚刚登过" —— 后者会把一个**已经失效**的旧会话
            # 也当成可复用，导致 3 次重试全打在坏会话上、白耗重试次数。
            if (self._tok and self._s and self._last_login > observed_last_login):
                logger.debug("复用其它协程刚建立的登录会话")
                return

            logger.info("开始登录 [{}]", self.username)
            # 指标①：真正开始登录（**在防锁熔断之前**）—— 被熔断挡下的那些也算\"发起过\"：
            # \"试图登录\"本身就是风险信号，不计进去会让人以为登录并不多。
            increment("sync_engine_login_attempts_total")

            # ── 防锁熔断 ────────────────────────────────────────────────
            # 短窗口内反复登录，在平台侧看就是"异常登录"，轻则限流、重则锁号；
            # 而且 ql361 是**后登录踢前登录**，每多登一次就多一次把租户自己在网页端的
            # 操作顶下线的机会（2026-10-15：租户反馈"我自己拉客户/供应商卡得拉不下来"）。
            # 所以宁可让本轮同步失败并告警，也不无限重登把账号刷坏。
            now = time.time()
            self._login_times = [t for t in self._login_times if now - t < _LOGIN_WINDOW_SECONDS]
            if len(self._login_times) >= _LOGIN_WINDOW_MAX:
                raise QLAuthError(
                    "5 分钟内已登录 %d 次，暂停登录以防账号被平台锁定"
                    "（若同时有人在网页端用同一个账号，请换成一个专用的同步账号）"
                    % len(self._login_times)
                )
            self._login_times.append(now)

            try:
                # Step 1: 账号密码登录获取 token/sign
                tok, sign, subdomain, version_path = await self._step1_login()

                self._tok = tok
                self._s = sign
                self._subdomain = subdomain
                self._version_path = version_path

                # Step 2: 子域名认证（访问 desktop.html 带 URL 参数）
                await self._step2_subdomain_auth(tok, sign)

                self._last_login = time.time()
                # 会话落盘：放在 _last_login 之后，落盘的内容才是本次真实登录。
                # best-effort —— _save_session 内部吞掉所有异常，此处不必再包 try。
                if session_persist_enabled():
                    self._save_session()
                # 指标②：登录成功（与 attempts 一起看，能算出失败率）
                increment("sync_engine_login_success_total")
                logger.info("登录成功 [{}]", self.subdomain)

            except Exception as e:
                # 指标③：登录失败。**放在这里而不是 _step1_login 里**：
                # 这里才是"一次登录尝试"的完整边界（含防锁熔断、子域名认证、会话落盘）。
                increment("sync_engine_login_failures_total")
                raise QLAuthError(f"登录失败: {e}") from e

    async def _step1_login(self) -> Tuple[str, str, str, str]:
        """登录获取 token/sign 和子域名信息"""
        url = f"{self.base_url}/account/Auth"
        data = {
            "username": self.username,
            "password": self.password,
            "rememberMe": "true",
        }
        headers = {
            "X-Requested-With": "XMLHttpRequest",
            "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8",
        }

        response = await self.client.post(url, data=data, headers=headers)
        body = response.text.strip()
        content_type = (response.headers.get("content-type") or "").lower()

        # 源站 WAF / 安全策略拦截：生产服务器出口 IP 被 EdgeOne 拦截时返回 HTTP 567 + HTML。
        # 这不是账号密码错误，必须给出可执行的排查方向，而不是把 200 字 HTML 塞进错误信息。
        if response.status_code == 567 or "text/html" in content_type:
            if "安全策略" in body or "EdgeOne" in body or "Restricted Access" in body:
                # ── kill switch：登录接口都被 WAF 拦了，其它接口必然也被拦 ──
                # 这是"风控已经把我们拦住"最强的证据：登录是每个副本都要走的第一步，
                # 它被拦 ⇒ 继续发任何请求（包括别的副本、别的配置的同步）都只会加重风控。
                # 所以这里**直接触发全局停机**，让所有副本/配置立即停发请求，等人处理
                # 出口 IP / 解封。失败安全：停机设施本身出错也绝不能把登录错误信息吞掉。
                try:
                    from core import risk_guard

                    if risk_guard.enabled():
                        await risk_guard.trip(
                            "global", "WAF/安全策略（登录接口被拦截）", detail=body[:500],
                        )
                except Exception:                          # noqa: BLE001 - 失败安全
                    pass
                raise QLAuthError(
                    "源站安全策略拦截（HTTP %s / Tencent EdgeOne）：服务器出口 IP 被 WAF 限制，"
                    "请让平台把服务器 IP 加入白名单，或使用平台许可的固定出口；"
                    "这不是账号密码错误。"
                    % response.status_code
                )
            raise QLAuthError(
                f"登录返回非 JSON（HTTP {response.status_code}, {content_type or '未知类型'}）: {body[:160]}"
            )

        # 新版 JSON 响应
        try:
            resp = json.loads(body)
        except json.JSONDecodeError:
            raise QLAuthError(f"登录返回非 JSON（HTTP {response.status_code}）: {body[:200]}")

        if not resp.get("success"):
            raise QLAuthError(f"登录失败: {body[:200]}")

        token = resp.get("token", "")
        sign = resp.get("sign", "")
        company = resp.get("companydata", {})

        # 子域名来自 releaseversion
        release_version = company.get("releaseversion", "")
        if not release_version:
            raise QLAuthError("无法获取 releaseversion")

        subdomain = release_version  # e.g. "22stable"
        version_path = f"v_{release_version}"  # e.g. "v_22stable"

        if not token or not sign:
            raise QLAuthError("登录后无法获取 token/sign")

        return token, sign, subdomain, version_path

    async def _step2_subdomain_auth(self, token: str, sign: str) -> None:
        """
        子域名认证

        访问子域的 desktop.html 并传递 token_/verify_ 参数，
        确保 WAF cookie (acw_tc) 设置到子域名。
        """
        if not self._subdomain:
            return

        auth_url = (
            f"https://{self._subdomain}.ql361.com/desktop.html"
            f"?token_={token}&verify_={sign}#/"
        )
        try:
            await self.client.get(auth_url)
            logger.debug("子域名认证完成")
        except Exception as e:
            logger.warning("子域名认证请求失败（不影响 API 调用）: {}", e)

    @property
    def api_base(self) -> str:
        """API 基地址（含子域名和版本路径）"""
        if not self._subdomain:
            raise QLAuthError("尚未登录，无法获取 API 地址")
        return f"https://{self._subdomain}.ql361.com/{self._version_path}"

    @property
    def subdomain(self) -> str:
        return self._subdomain or "?"

    def get_api_url(self, method: str) -> str:
        """
        构造完整的 API 请求 URL

        Args:
            method: API 方法名，如 'cc.erp.bll.bill.billbllmanager.getdatalist'
        """
        if not self._subdomain:
            raise QLAuthError("尚未登录")

        # URL: https://{sub}.ql361.com/v_22stable/api.cc?___method={method}&pagetype=...
        return (
            f"{self.api_base}/api.cc"
            f"?___method={method}"
            f"&pagetype=crmoa"
            f"&from=allinoneclient"
            f"&platform=pc"
        )

    def get_request_params(self) -> Dict[str, str]:
        """
        获取需要在 API 请求 URL 中携带的认证参数
        """
        params: Dict[str, str] = {}
        if self._s:
            params["s"] = self._s
        if self._tok:
            params["tok"] = self._tok
        return params

    async def ensure_logged_in(self) -> None:
        """
        确保会话有效，必要时重新登录。

        ⚠️ **只在真的没有会话时才登录，不再做"定时强制重登"**（2026-10-15 改）。

        改造前这里还有一条 `超过 30 分钟就 force 重登` 的分支 —— 那是**纯粹多余的登录**：
        API 认证走 URL 参数（`tok` / `s`），只要它们还有效就不需要新会话；而 ql361 是
        **后登录踢前登录**，每多登一次就多一次把别人（尤其是租户自己在网页端的操作）
        顶下线的机会。实测日志里"同一秒 8 次认证错误 + 3 次登录成功"就是这么来的。
        """
        if not self._tok or not self._s:
            logger.info("认证信息缺失，重新登录")
            await self.login(force=True)

    def login_attempts_last_hour(self) -> int:
        """
        最近 1 小时内发起过多少次登录（供进程内指标/告警使用）。

        只统计 `_login_times` 里 3600 秒内的记录；**不**裁剪列表本身
        （裁剪由 login 的 300 秒窗口负责），避免指标读取反过来影响防锁判定。
        进程重启后从会话文件恢复的登录时间也会计入，这样「重启后仍被计入
        防锁窗口」与实际登录次数一致。
        """
        now = time.time()
        return sum(1 for t in self._login_times if now - t < 3600.0)

    # ══════════════════════════════════════════════════════════════
    # 会话加密持久化
    # ══════════════════════════════════════════════════════════════

    def _session_path(self) -> Path:
        """
        会话文件路径：``sha256(f"{base_url}|{username}")[:16] + ".json"``。

        用摘要而不是明文账号名做文件名：账号可能含 ``/``、``:`` 等非法字符，
        且目录里不该出现用户的登录账号（运维随手 ``ls`` 就能看到）。
        """
        digest = hashlib.sha256(
            f"{self.base_url}|{self.username}".encode("utf-8")
        ).hexdigest()
        return session_dir() / f"{digest[:16]}.json"

    def _save_session(self) -> None:
        """
        把当前会话加密落盘。**best-effort：任何异常只记 debug，绝不影响登录成功。**

        为什么重启后要复用会话（减少登录 → 减少踢号）：
        ql361 同一账号「后登录踢前登录」，且频繁登录会被判为异常登录甚至锁号。
        引擎重启（发版/容器重建/OOM）与源站会话是否有效毫无关系 —— 只要 tok/s
        还在有效期内，复用它能完全省掉一次登录，也就少一次把租户在网页端踢下线、
        少一次给平台的风控添一条记录。
        """
        try:
            if not (self._tok and self._s):
                return

            from core.crypto import encrypt

            payload: Dict[str, Any] = {
                "username": self.username,
                "base_url": self.base_url,
                "tok": self._tok,
                "s": self._s,
                "subdomain": self._subdomain,
                "version_path": self._version_path,
                "last_login": self._last_login,
                # 只留 1 小时内的，避免文件随运行时长无限膨胀
                "login_times": [t for t in self._login_times if time.time() - t < 3600.0],
            }
            plain = json.dumps(payload, ensure_ascii=False)
            sealed = encrypt(plain)
            if not sealed:
                return

            path = self._session_path()
            path.parent.mkdir(parents=True, exist_ok=True)
            # 先写 .tmp 再 os.replace：同分区 rename 是原子操作，断电/崩溃时
            # 磁盘上要么是旧的完整文件、要么是新的完整文件，不会留下半截密文
            # （半截密文解不开，只会白多一条 warning）。
            tmp = path.with_name(path.name + ".tmp")
            tmp.write_text(sealed, encoding="utf-8")
            # Windows 上 os.replace 语义与 POSIX 一致（覆盖目标），这里统一用它。
            os.replace(tmp, path)
            try:
                # 权限尽力而为：POSIX 上是真正的 0600；Windows 上 chmod 只影响只读位，
                # 会静默成功但不生效，因此失败/无效都不报错。
                os.chmod(path, 0o600)
            except OSError:
                pass
            logger.debug("登录会话已加密落盘 [{}] -> {}", self.username, path)
        except Exception as e:  # noqa: BLE001 —— 落盘失败绝不能影响登录
            logger.debug("登录会话落盘失败（忽略）: {}", e)

    def _load_session(self) -> None:
        """
        从文件恢复会话。**best-effort：任何异常只记日志并忽略，绝不抛出。**

        校验链：文件存在 → 未超过 ``SYNC_SESSION_MAX_AGE_MINUTES`` → 能解密 →
        username/base_url 匹配 → tok/s 非空。任何一环不过就不恢复（宁可在需要时
        正常登录一次，也不把一个来路不明的会话塞进去导致后续全是认证错误）。
        """
        try:
            path = self._session_path()
            if not path.exists():
                return

            from core.crypto import decrypt

            sealed = path.read_text(encoding="utf-8").strip()
            if not sealed:
                return
            plain = decrypt(sealed)
            if not plain:
                return
            data = json.loads(plain)
            if not isinstance(data, dict):
                return

            # 账号/站点必须对得上：同一目录下可能放着多个账号的会话文件，
            # 文件名虽然是摘要，但改名/换 base_url 后仍可能撞上，必须显式校验。
            if (data.get("username") or "") != self.username:
                logger.debug("会话文件的账号不匹配，忽略")
                return
            if (data.get("base_url") or "") != self.base_url:
                logger.debug("会话文件的主站地址不匹配，忽略")
                return

            tok = data.get("tok") or ""
            sign = data.get("s") or ""
            if not tok or not sign:
                return

            last_login = float(data.get("last_login") or 0.0)
            max_age = session_max_age_seconds()
            age = time.time() - last_login
            if last_login <= 0 or age > max_age:
                logger.debug("会话已过期（{:.0f}s > {:.0f}s），忽略", age, max_age)
                return

            self._tok = tok
            self._s = sign
            self._subdomain = data.get("subdomain") or None
            self._version_path = data.get("version_path") or None
            self._last_login = last_login

            # 恢复防锁窗口：重启不是「重新计数」的理由，否则重启即可绕过熔断。
            now = time.time()
            times = data.get("login_times") or []
            self._login_times = [
                float(t) for t in times
                if isinstance(t, (int, float)) and 0 <= now - float(t) < _LOGIN_WINDOW_SECONDS
            ]
            logger.info(
                "已复用持久化的登录会话 [{}]（{:.0f} 分钟前登录，免去一次重登）",
                self.username, age / 60.0,
            )
        except Exception as e:  # noqa: BLE001 —— 文件损坏/密钥变了/解密失败都只忽略
            logger.warning("恢复持久化登录会话失败（忽略，将按需重新登录）: {}", e)

    async def close(self) -> None:
        """
        关闭 HTTP 客户端

        `_proxy_version` 一并复位为 -1：下次再取 `client` 时按**当时**的中转开关重建，
        不会复用一个「关掉开关前建的」代理客户端。其余会话（tok/s/防锁窗口）保持不变。
        """
        if self._client:
            await self._client.aclose()
            self._client = None
        self._proxy_version = -1
