"""
外链同步口令（``sync_data_source.source_password``）的字段级加解密，AES-256-GCM。

与 Java 侧 ``cn.aiedge.integration.crypto.SyncCredCipher`` **逐字互认** ——
写密文的是 Java（保存配置），解密文的是本引擎（拿口令去登录旧系统），
两侧的密文格式与密钥来源必须完全一致，任一侧改动都会让引擎登录失败。

密文格式（两代并存）：
  * v1：``enc:v1:`` + base64(iv(12 字节) || 密文 || tag(16 字节)) —— 历史格式，无 keyId
  * v2：``enc:v2:<keyId>:`` + base64(iv || 密文 || tag) —— 现行格式，带密钥指纹

``keyId`` = ``SHA-256(当前密钥的原始 base64 字符串的 UTF-8 字节)`` 的十六进制**前 8 位**。
两侧都用「原始 base64 字符串」而非解码后的字节算指纹，这样换行/空白处理之外的任何
差异都会显式暴露出来，不会出现「密钥其实不同但指纹相同」的错觉。

密钥来源：
  ① 当前钥：``SYNC_CRED_KEY`` 环境变量（Python 经 ``config.settings``）→
     密钥文件（``SYNC_CRED_KEY_FILE``，默认 ``~/.ai-ready/sync-cred.key``），
     文件不存在就**自动生成并写盘** —— 必须与 Java 侧 ``SyncCredCipher`` 读到同一把。
  ② 旧钥：``SYNC_CRED_KEY_OLD`` 环境变量，支持**逗号分隔多把**（轮换期的过渡钥）。
     仅用于解密；Python 侧**不写** ``.env``，因此直接读 ``os.environ``，
     与 Java 侧 ``System.getenv("SYNC_CRED_KEY_OLD")`` 口径一致。

容器重建曾导致密钥文件丢失 → 全部密文一起解不开。密钥环（旧钥并存）就是为了让
「换钥」不再是全量重录：新密文写 v2 带 keyId，旧密文仍能被旧钥解开。

存量明文（无 ``enc:v1:`` / ``enc:v2:`` 前缀）一律原样通过，因此不需要数据迁移。
"""
from __future__ import annotations

import base64
import binascii
import hashlib
import os
from pathlib import Path

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

# v1：无 keyId 的历史格式；v2：带 keyId（``PREFIX_V2`` 后面紧跟 keyId 与 ':'）
PREFIX = "enc:v1:"
PREFIX_V2 = "enc:v2:"

# 与 Java 侧逐字一致：12 字节 IV、16 字节 GCM tag、32 字节密钥（AES-256）、keyId 8 位十六进制
_IV_BYTES = 12
_KEY_BYTES = 32
_KEY_ID_HEX_LEN = 8


def is_encrypted(value: str | None) -> bool:
    """是否已加密（v1 或 v2 前缀）。没有前缀的一律当存量明文。"""
    return isinstance(value, str) and (value.startswith(PREFIX) or value.startswith(PREFIX_V2))


def is_encrypted_v2(value: str | None) -> bool:
    """是否是带 keyId 的 v2 密文。"""
    return isinstance(value, str) and value.startswith(PREFIX_V2)


def _key_file() -> Path:
    """
    密钥文件路径：``SYNC_CRED_KEY_FILE`` 可覆盖，默认 ``~/.ai-ready/sync-cred.key``。

    **必须与 Java 侧 ``SyncCredCipher.keyFilePath()`` 逐字一致** —— 写密文的是 Java、
    解密文的是本引擎，两边读的不是同一把密钥就会登录失败，而报出来的原因会指向账号密码。
    """
    override = (os.environ.get("SYNC_CRED_KEY_FILE") or "").strip()
    if override:
        return Path(override)
    return Path.home() / ".ai-ready" / "sync-cred.key"


def _read_or_create_key_file() -> str:
    """读密钥文件；不存在就生成一把并写盘（**只创建、不覆盖**，避免并发各生成一把）。"""
    path = _key_file()
    if path.exists():
        return path.read_text(encoding="utf-8").strip()
    key = base64.b64encode(os.urandom(_KEY_BYTES)).decode("ascii")
    path.parent.mkdir(parents=True, exist_ok=True)
    try:
        # 'x' 模式 = 只创建不覆盖：并发时后到的会抛 FileExistsError，改读先写入的那把
        with open(path, "x", encoding="utf-8") as fh:
            fh.write(key)
        return key
    except FileExistsError:
        return path.read_text(encoding="utf-8").strip()


def load_raw_key() -> str:
    """
    取**当前钥的原始 base64 字符串**（keyId 的输入就是它，所以必须原样返回、不 trim 掉内部空白）。

    ① 环境变量 ``SYNC_CRED_KEY``（经 ``config.settings``，便于走统一配置）→ ② 密钥文件
    （``SYNC_CRED_KEY_FILE``，默认 ``~/.ai-ready/sync-cred.key``）→ ③ **自动生成并写盘**。

    改造前这里是"未配置返回 None = 明文"，那是个静默的安全缺口 —— 租户交给我们的是
    旧系统的账号口令，明文落库是真实合规风险（2026-10-15 实测 dev 库就是明文）。
    现在三条路径必然能拿到密钥，**不再有"没配就明文"这一档**。
    """
    from config import settings

    return (settings.SYNC_CRED_KEY or "").strip() or _read_or_create_key_file()


def load_key() -> bytes | None:
    """
    解析**当前钥**（AES-256 的 32 字节）。密钥来源见 ``load_raw_key``。

    每次读取都重新取（不缓存）：本函数只在读配置这条低频路径上调用，
    而缓存会让"改完 .env 重启前"的行为难以推断，不值得。
    密钥存在但不合法（非 base64 / 非 32 字节）时抛错，**不回落明文** ——
    否则运维会以为已经加密了，实际却是明文，比报错危险得多（fail closed）。
    """
    return _parse_key(load_raw_key(), "SYNC_CRED_KEY")


def load_old_raw_keys() -> list[str]:
    """
    解析旧钥列表：环境变量 ``SYNC_CRED_KEY_OLD``，逗号分隔多把（轮换期过渡钥）。

    Python 侧没有写 ``.env`` 的能力（只读 ``config.settings``），因此这里直接读
    ``os.environ`` —— 与 Java 侧 ``System.getenv("SYNC_CRED_KEY_OLD")`` 完全同源。
    空项直接跳过；不去重也不排序，保持运维填写的顺序（解密时按序尝试）。
    """
    raw = os.environ.get("SYNC_CRED_KEY_OLD") or ""
    return [part.strip() for part in raw.split(",") if part.strip()]


def key_id(raw_key: str | None = None) -> str:
    """
    计算 keyId：``SHA-256(密钥原始 base64 字符串的 UTF-8 字节)`` 的十六进制前 8 位。

    **必须与 Java 侧 ``SyncCredCipher.keyIdOf`` 逐字一致**。传 ``None`` 表示用当前钥。
    """
    material = load_raw_key() if raw_key is None else raw_key
    digest = hashlib.sha256(material.encode("utf-8")).hexdigest()
    return digest[:_KEY_ID_HEX_LEN]


def _parse_key(raw: str, source: str) -> bytes:
    """base64 → 32 字节；不合法直接抛错（fail closed，绝不回落明文）。"""
    try:
        key = base64.b64decode(raw, validate=True)
    except (binascii.Error, ValueError) as e:
        raise RuntimeError(f"口令加密密钥不是合法的 base64（{source}）：{e}") from e
    if len(key) != _KEY_BYTES:
        raise RuntimeError(
            f"口令加密密钥必须是 base64 编码的 {_KEY_BYTES} 字节（AES-256），"
            f"实际 {len(key)} 字节（{source}）"
        )
    return key


def _key_ring() -> list[tuple[str | None, str]]:
    """
    密钥环：``[(keyId, 原始 base64), ...]``，顺序为**当前钥 + 旧钥**。

    当前钥的 keyId 用它自己的原始串算；旧钥同理（旧钥若恰好等于当前钥，
    keyId 自然相同，解密时会先命中当前钥，无副作用）。
    """
    ring: list[tuple[str | None, str]] = []
    try:
        current = load_raw_key()
    except Exception:  # noqa: BLE001 —— 当前钥异常时旧钥仍应可解（见 decrypt 的兜底）
        current = None
    if current:
        ring.append((key_id(current), current))
    for old in load_old_raw_keys():
        ring.append((key_id(old), old))
    return ring


def _decrypt_with(raw_key: str, envelope_b64: str) -> str:
    """用指定原始密钥解开信封；解不开抛 RuntimeError。"""
    key = _parse_key(raw_key, "解密")
    try:
        envelope = base64.b64decode(envelope_b64, validate=True)
    except (binascii.Error, ValueError) as e:
        raise RuntimeError(f"外链同步口令密文不是合法 base64：{e}") from e
    if len(envelope) <= _IV_BYTES:
        raise RuntimeError("外链同步口令密文长度非法（短于 IV）")
    nonce, sealed = envelope[:_IV_BYTES], envelope[_IV_BYTES:]
    try:
        plain = AESGCM(key).decrypt(nonce, sealed, None)
    except Exception as e:  # InvalidTag 等；密钥不匹配或密文损坏
        raise RuntimeError("外链同步口令解密失败（密钥不匹配或密文损坏）") from e
    return plain.decode("utf-8")


def decrypt(value: str | None) -> str | None:
    """
    解密口令。分支：

    * 无前缀（存量明文）→ 原样返回，保持既有语义；
    * ``enc:v2:<keyId>:`` → **只**用密钥环里 keyId 匹配的那把钥解，找不到直接报错。
      刻意不"把其它钥挨个试一遍"：试成功也无法说明这把钥对不对，密文与密钥的对应关系
      会变得不可推断；keyId 本来就是为消除这种含糊而引入的。
    * ``enc:v1:`` → 依次用当前钥、旧钥尝试（v1 没有 keyId，只能靠试）；
      全部失败才抛错。

    **绝不静默降级为明文** —— 否则会把密文当口令送去登录，源系统报的是"账号密码错误"，
    与真实原因（密钥不对）八竿子打不着，极难排查。
    """
    if not is_encrypted(value):
        return value

    if is_encrypted_v2(value):
        return _decrypt_v2(value)
    return _decrypt_v1(value)


def _decrypt_v2(value: str) -> str:
    """``enc:v2:<8 位十六进制>:<base64>`` —— 按 keyId 精确选钥。"""
    rest = value[len(PREFIX_V2):]
    sep = rest.find(":")
    if sep < 0:
        raise RuntimeError("外链同步口令密文格式非法：enc:v2: 后面缺少 keyId 分隔符")
    want_id = rest[:sep]
    body = rest[sep + 1:]
    if not want_id:
        raise RuntimeError("外链同步口令密文格式非法：keyId 为空")

    matched = [(kid, raw) for kid, raw in _key_ring() if kid == want_id]
    if not matched:
        raise RuntimeError(
            f"外链同步口令密文的 keyId={want_id} 不在密钥环中"
            f"（已检查当前钥与 SYNC_CRED_KEY_OLD 中的旧钥，当前钥 keyId={_safe_current_key_id()}）"
            f"，无法解密"
        )
    return _decrypt_with(matched[0][1], body)


def _decrypt_v1(value: str) -> str:
    """``enc:v1:`` + base64（无 keyId）—— 按「当前钥 → 旧钥」顺序尝试。"""
    body = value[len(PREFIX):]
    # 先按正常路径算密钥（当前钥不合法时也应立刻暴露，而不是悄悄改用旧钥）
    current = load_raw_key()
    candidates = [(key_id(current), current)] if current else []
    candidates.extend((key_id(old), old) for old in load_old_raw_keys())
    if not candidates:
        raise RuntimeError(
            f"口令是加密存储的（{PREFIX}），但 SYNC_CRED_KEY 与 SYNC_CRED_KEY_OLD 均未配置，无法解密"
        )

    errors: list[str] = []
    for _kid, raw in candidates:
        try:
            return _decrypt_with(raw, body)
        except RuntimeError as e:
            errors.append(str(e))
    raise RuntimeError(
        "外链同步口令解密失败：当前钥与 SYNC_CRED_KEY_OLD 中的所有旧钥均无法解开该 v1 密文"
        f"（{errors[-1] if errors else '无可用密钥'}）"
    )


def _safe_current_key_id() -> str:
    """报错信息里带当前钥 keyId；算不出来时不掩盖原始异常。"""
    try:
        return key_id()
    except Exception:  # noqa: BLE001
        return "<不可用>"


def encrypt(plain: str | None) -> str | None:
    """
    加密，**一律写 v2**：``enc:v2:<keyId>:<base64(iv||ct||tag)>``，keyId 取当前钥。

    引擎侧只读，正常不写这条列。存在的意义是让**格式定义只有一处**：
    跨语言往返校验脚本直接用它，避免把密文拼装规则在外面复制一份。
    入参为空或已是密文（v1/v2）时原样返回，与 Java 侧口径一致。
    """
    if not plain or is_encrypted(plain):
        return plain
    raw = load_raw_key()
    key = _parse_key(raw, "SYNC_CRED_KEY")
    nonce = os.urandom(_IV_BYTES)
    sealed = AESGCM(key).encrypt(nonce, plain.encode("utf-8"), None)  # 输出为 密文||tag
    return PREFIX_V2 + key_id(raw) + ":" + base64.b64encode(nonce + sealed).decode("ascii")
