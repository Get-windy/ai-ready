"""
单向只读护栏

**业务硬约束（用户 2026-09-27 明确要求）**：
从外部平台同步数据是**单向**的 —— 只允许「外部平台 → 本系统」，
任何时候都**不得修改、删除外部平台的数据**。

这不是一句口号：迁移期的双系统并行里，我们只是外部平台的一个只读消费者，
一旦写回（改单据、删数据、标记已同步），就可能破坏客户正在使用的生产数据。

实现方式：在源适配器的 API 调用入口（`QLAPIClient.call`）做**方法名白名单**校验。
只读方法必须以 `get/list/query/search/load/fetch/count` 开头；其余一律拒绝。
这是「默认拒绝」而不是「黑名单拦截」—— 新增的写接口不会被漏掉。
"""
from __future__ import annotations


class ReadOnlyViolation(RuntimeError):
    """试图调用可能写外部平台的接口"""


# 允许的只读方法名前缀（小写匹配）。
# 匹配的是方法名**最后一段**（点号分割），因为 ql361 的方法是全限定名，
# 如 `cc.erp.bll.bill.billbllmanager.getdatalist` → 末段 `getdatalist`。
ALLOWED_PREFIXES: tuple[str, ...] = (
    "get",
    "list",
    "query",
    "search",
    "load",
    "fetch",
    "count",
    "export",
)

# 即使前缀命中，只要方法名里含这些词也拒绝（防 `getsavexxx` 这类伪装，也防误加）
FORBIDDEN_KEYWORDS: tuple[str, ...] = (
    "save",
    "update",
    "delete",
    "remove",
    "insert",
    "create",
    "submit",
    "audit",
    "approve",
    "reject",
    "cancel",
    "void",
    "push",
    "write",
    "modify",
    "batchadd",
    "bathadd",
    "setstatus",
)


# 精确白名单：**名字里含禁用词、但实际是只读**的方法（必须逐个确认后列出）。
# ql361 把一些「页面的数据源查询」也命名成了 ...ModifyDataSource（是**取数**
# 给"价格修改"页面用，不是执行修改），这类会被关键词规则误伤。
# 加进来前必须确认：① 方法是 Get 开头；② 前端只在**打开页面**时调它取数。
EXPLICIT_ALLOW: tuple[str, ...] = (
    "cc.erp.bll.bas.goods.getgoodslicemodifydatasource",
    "cc.erp.bll.bas.goods.getgoodslicemodifydatasource",
    "cc.erp.bll.bas.goods.getgoodspricemodifydatasource",
)


def assert_readonly_method(method: str) -> None:
    """
    校验 API 方法名是否为只读。

    Raises:
        ReadOnlyViolation: 方法名疑似写操作，或不在只读白名单内
    """
    if not method or not isinstance(method, str):
        raise ReadOnlyViolation(f"非法的 API 方法名: {method!r}")

    lowered = method.strip().lower()
    if lowered in EXPLICIT_ALLOW:
        return

    for kw in FORBIDDEN_KEYWORDS:
        if kw in lowered:
            raise ReadOnlyViolation(
                f"同步引擎只允许只读调用，拒绝调用疑似写接口: {method}"
            )

    last_segment = lowered.rsplit(".", 1)[-1]
    if not last_segment.startswith(ALLOWED_PREFIXES):
        raise ReadOnlyViolation(
            f"同步引擎只允许只读调用，{method} 不在只读白名单内。"
            f"若确为只读接口，请把方法名加入 core/readonly.py 的 ALLOWED_PREFIXES。"
        )
