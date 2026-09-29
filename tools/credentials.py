# -*- coding: utf-8 -*-
"""统一读取本地真实凭据：环境变量优先，其次 tools/.secrets.local.json（已 gitignore，不入库）。

用法：
    from credentials import cred
    user = cred("ql361", "username", "QL361_USER")
    pwd  = cred("ql361", "password", "QL361_PWD")

section 取值：erp（本系统租户超管）、ql361（对标系统账号）。
"""
import json
import os

_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), ".secrets.local.json")
_cache = None


def _load():
    global _cache
    if _cache is None:
        if os.path.exists(_FILE):
            with open(_FILE, encoding="utf-8") as f:
                _cache = json.load(f)
        else:
            _cache = {}
    return _cache


def cred(section, key, env=None):
    """取凭据值：环境变量 env 命中则优先，否则读本地凭据文件；都没有则报错退出。"""
    if env:
        value = os.environ.get(env)
        if value:
            return value
    value = (_load().get(section) or {}).get(key)
    if not value:
        raise SystemExit(
            f"缺少凭据 {section}.{key}：请设置环境变量 {env or '(未指定)'}，"
            f"或在 {_FILE} 中补充该字段"
        )
    return value
