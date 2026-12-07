"""登录会话加密持久化单测（stdlib unittest，不依赖真实网络/DB）。"""
from __future__ import annotations

import base64
import json
import os
import shutil
import tempfile
import time
import unittest
from pathlib import Path

from adapters.sources.ql361.auth import QLAuthManager

_ENV_KEYS = (
    "SYNC_SESSION_DIR",
    "SYNC_CRED_KEY_FILE",
    "SYNC_SESSION_PERSIST",
    "SYNC_SESSION_MAX_AGE_MINUTES",
    "SYNC_CRED_KEY",
    "SYNC_CRED_KEY_OLD",
)

BASE_URL = "https://example.com"
USERNAME = "u"
PASSWORD = "p"
TOKEN = "TOKEN-PLAINTEXT-9f8e7d"
SIGN = "SIGN-PLAINTEXT-1a2b3c"


class AuthSessionPersistenceTest(unittest.TestCase):
    """_save_session / _load_session 的正反路径。"""

    def setUp(self) -> None:
        self._saved_env = {k: os.environ.get(k) for k in _ENV_KEYS}
        self._tmpdir = Path(tempfile.mkdtemp(prefix="sync-session-test-"))
        self.session_dir = self._tmpdir / "sessions"
        key_file = self._tmpdir / "sync-cred.key"
        key_file.write_text(
            base64.b64encode(os.urandom(32)).decode("ascii"), encoding="utf-8"
        )

        os.environ["SYNC_SESSION_DIR"] = str(self.session_dir)
        os.environ["SYNC_CRED_KEY_FILE"] = str(key_file)
        os.environ["SYNC_SESSION_PERSIST"] = "1"
        os.environ.pop("SYNC_SESSION_MAX_AGE_MINUTES", None)
        # 环境变量优先于密钥文件，必须清掉，否则会读到真实部署的密钥
        os.environ.pop("SYNC_CRED_KEY", None)
        os.environ.pop("SYNC_CRED_KEY_OLD", None)

    def tearDown(self) -> None:
        for key, value in self._saved_env.items():
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value
        shutil.rmtree(self._tmpdir, ignore_errors=True)

    # ── 辅助 ──────────────────────────────────────────────────────
    def _manager(self, username: str = USERNAME, base_url: str = BASE_URL) -> QLAuthManager:
        return QLAuthManager(username=username, password=PASSWORD, base_url=base_url)

    def _primed_manager(self, last_login: float | None = None) -> QLAuthManager:
        """手工造一个「已登录」的 manager（不碰网络）。"""
        auth = self._manager()
        auth._tok = TOKEN
        auth._s = SIGN
        auth._subdomain = "22stable"
        auth._version_path = "v_22stable"
        auth._last_login = time.time() if last_login is None else last_login
        return auth

    # ── 用例 ──────────────────────────────────────────────────────
    def test_filename_is_sha256_prefix(self) -> None:
        """文件名为 sha256(base_url|username) 前 16 位 + .json。"""
        import hashlib

        auth = self._primed_manager()
        auth._save_session()
        expected = hashlib.sha256(f"{BASE_URL}|{USERNAME}".encode("utf-8")).hexdigest()[:16]
        self.assertEqual(auth._session_path().name, expected + ".json")
        self.assertTrue((self.session_dir / (expected + ".json")).exists())

    def test_session_restored_by_new_manager(self) -> None:
        """第二个 manager 构造时自动恢复会话字段。"""
        first = self._primed_manager()
        first._save_session()

        second = self._manager()
        self.assertEqual(second._tok, TOKEN)
        self.assertEqual(second._s, SIGN)
        self.assertEqual(second._subdomain, "22stable")
        self.assertEqual(second._version_path, "v_22stable")
        self.assertAlmostEqual(second._last_login, first._last_login, places=3)
        # 恢复的会话应让 ensure_logged_in 不再登录（这里只断言状态，不跑协程）
        self.assertEqual(second.get_request_params(), {"s": SIGN, "tok": TOKEN})

    def test_file_is_encrypted(self) -> None:
        """落盘的是密文：文件里读不到明文 token/sign。"""
        auth = self._primed_manager()
        auth._save_session()
        raw = auth._session_path().read_text(encoding="utf-8")
        self.assertNotIn(TOKEN, raw)
        self.assertNotIn(SIGN, raw)
        self.assertTrue(raw.startswith("enc:v"), "应为 core.crypto 的信封格式")

        # 反向确认：用 core.crypto 能解出明文 JSON（说明确实是可逆加密而非乱码）
        from core.crypto import decrypt

        payload = json.loads(decrypt(raw))
        self.assertEqual(payload["tok"], TOKEN)
        self.assertEqual(payload["s"], SIGN)
        self.assertEqual(payload["username"], USERNAME)
        self.assertEqual(payload["base_url"], BASE_URL)
        self.assertIn("login_times", payload)

    def test_expired_session_not_loaded(self) -> None:
        """超过 SYNC_SESSION_MAX_AGE_MINUTES 的会话不再复用。"""
        stale = self._primed_manager(last_login=time.time() - 120 * 60)  # 2 小时前
        stale._save_session()

        # 默认 480 分钟之内 → 复用
        self.assertEqual(self._manager()._tok, TOKEN)

        # 把上限压到 60 分钟 → 不加载
        os.environ["SYNC_SESSION_MAX_AGE_MINUTES"] = "60"
        fresh = self._manager()
        self.assertIsNone(fresh._tok)
        self.assertIsNone(fresh._s)
        self.assertEqual(fresh._last_login, 0.0)

    def test_persist_disabled_skips_load(self) -> None:
        """SYNC_SESSION_PERSIST=0 时既不读也不写。"""
        first = self._primed_manager()
        first._save_session()

        os.environ["SYNC_SESSION_PERSIST"] = "0"
        self.assertIsNone(self._manager()._tok)

    def test_corrupted_file_is_ignored(self) -> None:
        """文件损坏只忽略，绝不抛。"""
        auth = self._primed_manager()
        auth._save_session()
        auth._session_path().write_text("enc:v2:deadbeef:notbase64!!!", encoding="utf-8")

        second = self._manager()          # 不应抛异常
        self.assertIsNone(second._tok)

    def test_username_mismatch_is_ignored(self) -> None:
        """账号不匹配（同目录复用文件）不加载。"""
        auth = self._primed_manager()
        auth._save_session()

        # 同一 base_url+username 才有相同路径；换账号即换路径，因此这里直接构造
        # 「路径相同但内容账号不同」的场景：覆盖对方文件的密文。
        from core.crypto import encrypt

        other = json.dumps({
            "username": "someone-else",
            "base_url": BASE_URL,
            "tok": TOKEN,
            "s": SIGN,
            "subdomain": "22stable",
            "version_path": "v_22stable",
            "last_login": time.time(),
            "login_times": [],
        })
        auth._session_path().write_text(encrypt(other), encoding="utf-8")
        self.assertIsNone(self._manager()._tok)

    def test_login_times_restored_within_window(self) -> None:
        """login_times 恢复后只保留最近 300 秒，且供 login_attempts_last_hour 统计。"""
        now = time.time()
        auth = self._primed_manager()
        auth._login_times = [now - 10, now - 200, now - 400, now - 3600]
        auth._save_session()

        second = self._manager()
        self.assertEqual(len(second._login_times), 2)   # 10s / 200s 落在 300s 窗口内
        self.assertEqual(second.login_attempts_last_hour(), 2)

    def test_login_attempts_last_hour_counts_only_recent(self) -> None:
        auth = self._manager()
        now = time.time()
        auth._login_times = [now - 10, now - 3000, now - 3700]
        self.assertEqual(auth.login_attempts_last_hour(), 2)

    def test_save_is_best_effort_when_dir_unwritable(self) -> None:
        """落盘失败（目录不可写）只吞掉异常，不影响调用方。"""
        # 把 SYNC_SESSION_DIR 指向一个「已存在的普通文件」，mkdir 必然失败
        blocker = self._tmpdir / "not-a-dir"
        blocker.write_text("x", encoding="utf-8")
        os.environ["SYNC_SESSION_DIR"] = str(blocker)

        auth = self._primed_manager()
        auth._save_session()               # 不应抛
        self.assertIsNone(self._manager()._tok)


if __name__ == "__main__":
    unittest.main()
