"""
敏感数据掩码（PII / 密钥）

为什么需要
----------
`sync_records.data` 保存的是源端**全字段 JSONB** 原始报文。源系统里常见口令类字段
（password / token …）与个人敏感信息（身份证 / 银行卡号 …）。这些值一旦落库/进日志：

  · 台账是全库备份、只读运维账号都能看的地方，明文口令等于把源账号交出去；
  · 排查问题时 `_short(record)` 之类的摘要会进日志、进错误消息，再被前端展示；
  · 合规口径上「不该留明文的地方就不留」。

但掩码是**有代价**的：`core/repair.py` 会用 `sync_records.data` 还原业务列，被掩掉的
字符永远还原不回来。所以这里做成**可分级**的（见 config 的 `SYNC_RECORD_MASK_MODE`）：

====================  ==================  ==================
字段类别               secrets（默认）     pii
====================  ==================  ==================
密钥类                脱敏                脱敏
PII 类                原样                脱敏
手机/电话             原样                原样
====================  ==================  ==================

默认只脱密钥、不脱业务 PII —— 手机号/身份证是业务要用的（对账、开票、联系客户），
掩了会直接损伤业务可用性；而密钥类字段同步链路里**根本用不到**，掩掉零成本。

设计约束
--------
1. **纯函数、不抛异常、不依赖 DB / 配置对象**：可被适配器、日志、错误摘要任何地方复用。
2. **递归**处理 dict/list，键名与值都可能是线索（值里嵌 JSON 字符串的也尽量处理，
   见 `_mask_json_string`）。
3. **不就地修改入参**：调用方（adapter 的业务映射）用的是内存里的原 record，
   掩码只作用于入库副本 —— 用一个新对象返回保证这一点。
"""
from __future__ import annotations

import json
import re
from typing import Any, Iterable

# ── 掩码模式 ──
MODE_OFF = "off"          # 完全不处理（应急开关：掩码本身出问题时可在同步前关掉）
MODE_SECRETS = "secrets"  # 只掩密钥类字段（默认）
MODE_PII = "secrets+pii"  # 密钥 + PII 一起掩（合规要求更严的场景）

VALID_MODES = (MODE_OFF, "secrets", "pii", "secrets+pii", "all")

# 密钥类字段：**永远脱敏**，与模式无关。
# 同步链路不需要这些值（它们只用于登录源系统，且已单独加密存在 sync_data_source 里）。
SECRET_KEYS = frozenset({
    "password", "pwd", "passwd", "pass", "secret", "clientsecret", "appsecret",
    "token", "accesstoken", "refreshtoken", "authorization", "cookie", "setcookie",
    "apikey", "api_key", "privatekey", "private_key", "credential", "credentials",
})

# PII 类字段：仅在 mode 含 pii 时脱敏（保留前 3 后 4）。
# 注意 "accountno/cardno" 这类字段名在 ERP 里既可能是银行卡也可能是「账号编码」，
# 所以默认不掩 —— 掩错列比不掩更麻烦（修不回来）。
PII_KEYS = frozenset({
    "idcard", "idno", "idnumber", "id_card", "identitycard", "identityno",
    "bankaccount", "bankaccountno", "accountno", "cardno", "bankcardno",
})

# 手机/电话：**默认不脱敏**（业务需要：联系客户、对账、短信通知）。
# 需要时把模式扩展成含 "phone" 的字符串即可（如 "secrets+pii+phone"），
# 出于兼容考虑 `mask_payload` 用的是子串判断而不是枚举比较。
PHONE_KEYS = frozenset({
    "phone", "mobile", "tel", "telephone", "contactphone", "mobilephone", "linkphone",
})

# 键名归一化：去掉分隔符与大小写差异（id_card / idCard / ID-CARD → idcard）
_KEY_NOISE = re.compile(r"[\s_\-.]+")
# 键名上的前缀噪声（源端常见 f_/field_/src_ 之类，如 f_password）
_KEY_PREFIXES = ("f", "field", "src", "source", "ext", "biz")

MASK = "***"


def _norm_key(key: Any) -> str:
    """把字段名归一化成可比较的形式（小写、去分隔符、去常见前缀）"""
    if not isinstance(key, str):
        return ""
    k = _KEY_NOISE.sub("", key).strip().lower()
    if not k:
        return ""
    for p in _KEY_PREFIXES:
        if k.startswith(p) and len(k) > len(p) + 2:
            stripped = k[len(p):]
            # 只在剥完仍像已知字段时才剥，避免把 "express" 之类误伤
            if _classify(stripped) is not None:
                return stripped
    return k


def _classify(norm_key: str) -> str | None:
    """按归一化键名分类：secret / pii / phone / None"""
    if not norm_key:
        return None
    if norm_key in SECRET_KEYS:
        return "secret"
    if norm_key in PII_KEYS:
        return "pii"
    if norm_key in PHONE_KEYS:
        return "phone"
    # 子串兜底：userpassword / old_password / bank_account_no 这类复合键名
    for k in SECRET_KEYS:
        if len(k) >= 4 and k in norm_key:
            return "secret"
    for k in PII_KEYS:
        if len(k) >= 4 and k in norm_key:
            return "pii"
    for k in PHONE_KEYS:
        if len(k) >= 4 and k in norm_key:
            return "phone"
    return None


def _mode_flags(mode: Any) -> tuple[bool, bool, bool]:
    """
    解析模式字符串 → (是否掩 PII, 是否掩手机号, 是否**完全关闭**)。

    <p>用**子串**判断而不是精确枚举：`pii` / `secrets+pii` / `all` 都表示要掩 PII，
    将来加 `+phone` 之类的扩展也不必改调用方。</p>

    <p>只有显式写 `off` 才表示「什么都不掩」：密钥类字段是**无条件**脱敏的，
    写错一个模式名（如 `secret`）绝不能变成「口令明文入库」—— 那正好是这套机制要防的事。
    非法/未知模式一律按 secrets 处理（失败安全侧）。</p>
    """
    m = str(mode or MODE_SECRETS).strip().lower()
    if m in ("", "none"):
        m = MODE_SECRETS
    if m == MODE_OFF:
        # 唯一「放行明文」的入口：应急开关，必须写得一清二楚才会生效
        return False, False, True
    want_pii = m in ("all", "pii") or "pii" in m
    want_phone = "phone" in m or "mobile" in m or m == "all"
    return want_pii, want_phone, False


def _mask_value_by_class(value: Any, cls: str) -> Any:
    """按分类对**单个值**做掩码（非字符串一律给固定占位）"""
    if value is None or value == "":
        return value
    if isinstance(value, bool):
        return MASK
    if isinstance(value, (int, float)):
        # 数字型字段（有些源端把手机号/卡号存成数字）：转字符串后同样规则，返回字符串
        return _mask_text(str(value), cls)
    if isinstance(value, str):
        return _mask_text(value, cls)
    # dict / list / 其它：整体替换，别把源端结构泄漏出去
    return MASK


def _mask_text(text_value: str, cls: str) -> str:
    """
    字符串掩码规则。

    · secret：整段替换为 `***`（口令长度本身也是信息，不留长度线索）；
    · pii：保留前 3 后 4，其余 `*`（不足 8 位则全掩 —— 短值保留前后等于没掩）；
    · phone：保留前 3 后 4（同 pii 规则，仅在被显式要求时生效）。
    """
    if not text_value:
        return text_value
    if cls == "secret":
        return MASK
    if len(text_value) <= 4:
        return MASK
    if len(text_value) < 8:
        # 7 位及以下：保留前后各 3/4 会暴露大半个值，直接全掩
        return MASK
    keep_head, keep_tail = 3, 4
    return text_value[:keep_head] + ("*" * (len(text_value) - keep_head - keep_tail)) + text_value[-keep_tail:]


# ── 值内嵌 JSON 字符串的处理 ──
# 源端偶尔把明细整包塞进一个字符串字段（如 "extinfo":"{\"password\":\"x\"}"）。
# 只在字符串看起来是 JSON 对象/数组时才尝试解析，解析失败原样返回（绝不因掩码报错）。
_JSON_HINT = re.compile(r'^\s*[\{\[]')


def _mask_json_string(value: str, mode: Any, depth: int) -> str:
    """字符串值本身是 JSON 时递归掩码；不是 JSON 就原样返回"""
    if depth <= 0 or len(value) > 1_000_000 or not _JSON_HINT.match(value):
        return value
    try:
        parsed = json.loads(value)
    except Exception:                      # noqa: BLE001 —— 不是 JSON，正常情况
        return value
    if not isinstance(parsed, (dict, list)):
        return value
    try:
        return json.dumps(mask_payload(parsed, mode, _depth=depth - 1), ensure_ascii=False)
    except Exception:                      # noqa: BLE001
        return value


# ── 对外 API ──

def mask_payload(obj: Any, mode: str = MODE_SECRETS, *, _depth: int = 6) -> Any:
    """
    递归掩码 dict / list 中的敏感字段，返回**新对象**（不修改入参）。

    <p>规则：</p>
    <ul>
      <li>密钥类字段（password/pwd/passwd/token/secret/authorization/cookie…）**永远**脱敏；</li>
      <li>PII 类字段（idcard/idno/bankaccount/accountno/cardno…）在 mode 含 `pii` 时脱敏，
          保留前 3 后 4；</li>
      <li>phone/mobile/tel 默认**不脱敏**（业务需要），mode 含 `phone` 时才脱敏；</li>
      <li>mode=off 时只做深拷贝，一个字都不改。</li>
    </ul>

    Args:
        obj: 任意结构（一般是源端记录 dict）
        mode: `off` / `secrets` / `secrets+pii` / `all`

    Returns:
        掩码后的新对象；输入是标量/None 时原样返回（掩码只改「有键名的字段」，
        顶层标量没有键名，无从判断该不该掩）。
    """
    try:
        want_pii, want_phone, hard_off = _mode_flags(mode)
        return _walk(obj, want_pii, want_phone, hard_off, _depth, None)
    except Exception:                      # noqa: BLE001
        # 掩码失败**不能**让同步失败：丢回原数据由调用方决定怎么记日志
        return obj


def _walk(node: Any, want_pii: bool, want_phone: bool, hard_off: bool,
          depth: int, inherited: str | None) -> Any:
    """
    递归主体。

    `inherited` = 从父级键名继承下来的分类：`{"password": {"value": "x"}}` 这种嵌套结构里，
    子键名（value）本身没有语义，要靠父级键名才知道是口令。

    `hard_off` = 模式显式为 `off`：此时连密钥类字段也原样保留（应急开关），
    其余情况密钥类字段**一律**脱敏。
    """
    if node is None:
        return None
    if depth <= 0:
        # 超过深度不做无限递归；保守整块掩掉（宁可少存，不可漏存明文）
        if hard_off:
            return node
        return MASK if inherited in ("secret", "pii", "phone") else node

    if isinstance(node, dict):
        out: dict = {}
        for k, v in node.items():
            norm = _norm_key(k)
            cls = _classify(norm) or inherited
            should_mask = (
                (cls == "secret" and not hard_off)
                or (cls == "pii" and want_pii)
                or (cls == "phone" and want_phone)
            )
            if should_mask:
                # 该键整块处理：值可能是标量，也可能是嵌套结构（口令对象/卡号列表）
                out[k] = _mask_node(v, cls)
            else:
                out[k] = _walk(v, want_pii, want_phone, hard_off, depth - 1, cls)
        return out

    if isinstance(node, (list, tuple)):
        items = [_walk(v, want_pii, want_phone, hard_off, depth - 1, inherited) for v in node]
        return items if isinstance(node, list) else tuple(items)

    if isinstance(node, str):
        if hard_off:
            return node
        return _mask_json_string(node, _mode_from_flags(want_pii, want_phone), depth - 1)

    return node


def _mode_from_flags(want_pii: bool, want_phone: bool) -> str:
    """把布尔开关还原成模式串（供递归处理内嵌 JSON 时继续传递）"""
    parts = [MODE_SECRETS]
    if want_pii:
        parts.append("pii")
    if want_phone:
        parts.append("phone")
    return "+".join(parts)


def _mask_node(value: Any, cls: str) -> Any:
    """对「已判定为敏感」的键值整块掩码（保留结构形状，值全部替换）"""
    if isinstance(value, dict):
        return {k: _mask_node(v, cls) for k, v in value.items()}
    if isinstance(value, list):
        return [_mask_node(v, cls) for v in value]
    if isinstance(value, tuple):
        return tuple(_mask_node(v, cls) for v in value)
    return _mask_value_by_class(value, cls)


# ── 日志/错误摘要用 ──

# 文本里的 k=v / "k": "v" / 'k':'v' 形态一律替换（值是连续的可见字符）
_TEXT_KV = re.compile(
    r'(?P<key>["\']?)(?P<name>[A-Za-z_][A-Za-z0-9_\-]{1,63})(?P=key)'
    r'(?P<sep>\s*["\']?\s*[:=]\s*["\']?)'
    r'(?P<val>[^"\'\,;\}\s]{1,200})',
    re.IGNORECASE,
)


def redact_text(text_value: Any, mode: str = MODE_SECRETS) -> str:
    """
    脱敏**任意文本**里的敏感键值，用于日志 / 错误摘要 / 前端提示。

    <p>场景：`error_messages.append(f"写入失败 {source_id}: {e}")`、`_short(record)` 之类
    会把源端报文片段拼进字符串，SQL 异常里也可能带 `"password":"..."`。写日志前过一遍本函数。</p>

    <p>处理三类文本形态：</p>
    <ol>
      <li>JSON / 伪 JSON：`"password":"abc123"` → `"password":"***"`；</li>
      <li>查询串 / 表单：`password=abc123&user=x` → `password=***`；</li>
      <li>对象 repr（Python dict 打印）：`'password': 'abc123'` → `'password': '***'`。</li>
    </ol>
    <p>只替换**密钥类**键值；PII 默认不动（错误摘要里保留手机号有助于定位是哪条数据，
    真要一起掩就传 mode 含 `pii`）。</p>
    """
    if text_value is None:
        return ""
    s = str(text_value)
    if not s:
        return s
    try:
        want_pii, want_phone, hard_off = _mode_flags(mode)
    except Exception:                      # noqa: BLE001
        want_pii, want_phone, hard_off = False, False, False

    def _repl(m: "re.Match[str]") -> str:
        norm = _norm_key(m.group("name"))
        cls = _classify(norm)
        should = (
            (cls == "secret" and not hard_off)
            or (cls == "pii" and want_pii)
            or (cls == "phone" and want_phone)
        )
        if not should:
            return m.group(0)
        return m.group("key") + m.group("name") + m.group("key") + m.group("sep") + MASK

    try:
        return _TEXT_KV.sub(_repl, s)
    except Exception:                      # noqa: BLE001
        # 兜底：连正则都失败时，至少别把原文吐出去
        return "[redacted]"


def redact_obj(obj: Any, mode: str = MODE_SECRETS) -> str:
    """
    把对象序列化后脱敏，返回可安全写入日志的**字符串**（截断到 500 字符）。

    <p>`redact_text` 只处理正则能识别的形态；这里先 `mask_payload` 再序列化，能兜住
    嵌套结构与非常规键名。两者一起用：结构化对象走本函数，纯文本走 `redact_text`。</p>
    """
    try:
        safe = mask_payload(obj, mode)
        s = json.dumps(safe, ensure_ascii=False, default=str)
    except Exception:                      # noqa: BLE001
        s = redact_text(str(obj), mode)
    return s[:500]


def iter_secret_keys() -> Iterable[str]:
    """供测试/文档列出「永远脱敏」的键名集合（排序后的副本）"""
    return tuple(sorted(SECRET_KEYS))
