"""
外链同步口令（``sync_data_source.source_password``）的字段级加解密，AES-256-GCM。

与 Java 侧 ``cn.aiedge.integration.crypto.SyncCredCipher`` **逐字互认** ——
写密文的是 Java（保存配置），解密文的是本引擎（拿口令去登录旧系统），
两侧的密文格式与密钥来源必须完全一致，任一侧改动都会让引擎登录失败。

密文格式：``enc:v1:`` + base64(iv(12 字节) || 密文 || tag(16 字节))

密钥：``SYNC_CRED_KEY``（base64 编码的 32 字节，见 config.Settings）。
**未配置即视为未启用加密**，原样返回 —— 这是刻意的 opt-in：加密方与解密方必须同时
拿到同一把密钥，只在一侧配置的后果是引擎把密文当口令去登录、整个同步全挂，
所以宁可「没配就明文」，也不做只开一半的加密。

存量明文（无 ``enc:v1:`` 前缀）一律原样通过，因此不需要数据迁移。
"""
from __future__ import annotations

import base64
import binascii
import os

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

PREFIX = "enc:v1:"

# 与 Java 侧逐字一致：12 字节 IV、16 字节 GCM tag、32 字节密钥（AES-256）
_IV_BYTES = 12
_KEY_BYTES = 32


def is_encrypted(value: str | None) -> bool:
    """是否已加密（只看前缀）。没有前缀的一律当存量明文。"""
    return isinstance(value, str) and value.startswith(PREFIX)


def load_key() -> bytes | None:
    """
    从 ``SYNC_CRED_KEY`` 解析密钥；未配置返回 None（= 未启用加密）。

    每次读取都重新取（不缓存）：本函数只在读配置这条低频路径上调用，
    而缓存会让"改完 .env 重启前"的行为难以推断，不值得。
    密钥存在但不合法（非 base64 / 非 32 字节）时抛错，**不回落明文** ——
    否则运维会以为已经加密了，实际却是明文，比报错危险得多（fail closed）。
    """
    from config import settings

    raw = (settings.SYNC_CRED_KEY or "").strip()
    if not raw:
        return None
    try:
        key = base64.b64decode(raw, validate=True)
    except (binascii.Error, ValueError) as e:
        raise RuntimeError(f"SYNC_CRED_KEY 不是合法的 base64：{e}") from e
    if len(key) != _KEY_BYTES:
        raise RuntimeError(
            f"SYNC_CRED_KEY 必须是 base64 编码的 {_KEY_BYTES} 字节（AES-256），实际 {len(key)} 字节"
        )
    return key


def decrypt(value: str | None) -> str | None:
    """
    解密口令。无前缀的存量明文原样返回；有前缀但密钥没配 / 解不开时抛错，
    不静默降级为明文 —— 否则会把密文当口令送去登录，源系统报的是"账号密码错误"，
    与真实原因（密钥没配）八竿子打不着，极难排查。
    """
    if not is_encrypted(value):
        return value
    key = load_key()
    if key is None:
        raise RuntimeError(
            f"口令是加密存储的（{PREFIX}），但 SYNC_CRED_KEY 未配置，无法解密"
        )
    try:
        envelope = base64.b64decode(value[len(PREFIX):], validate=True)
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


def encrypt(plain: str | None) -> str | None:
    """
    加密（引擎侧只读，正常不写这条列）。存在的意义是让**格式定义只有一处**：
    跨语言往返校验脚本直接用它，避免把 ``enc:v1:`` 的拼装规则在外面复制一份。
    密钥未配置或入参为空/已是密文时原样返回，与 Java 侧口径一致。
    """
    if not plain or is_encrypted(plain):
        return plain
    key = load_key()
    if key is None:
        return plain
    nonce = os.urandom(_IV_BYTES)
    sealed = AESGCM(key).encrypt(nonce, plain.encode("utf-8"), None)  # 输出为 密文||tag
    return PREFIX + base64.b64encode(nonce + sealed).decode("ascii")
