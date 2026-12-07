"""
进程内指标注册表（供 ``/metrics`` 集成）

为什么要有这个东西
------------------
引擎的 ``/metrics`` 此前是「现算」：每个指标都在渲染时去库/去内存对象里取。
可用，但有两个明显缺口：

* **只能反映"当前状态"**，记不住"发生过多少次" —— 比如「本轮起了几次登录」
  「抖动睡了多久」「死信重投派发了几组」，这些是累加量，取不到；
* 加一个新指标就得改 ``api_server`` 的渲染逻辑，观测需求散落在多处。

于是抽出一个极小的进程内注册表：业务代码只 ``increment`` / ``set_gauge``，
渲染统一走 ``render_prometheus()``，``/metrics`` 只要把它的输出拼上去即可。

设计口径
--------
* **只用标准库**，不引入 prometheus_client（项目禁止随意加依赖，且它的
  多进程模式对 asyncio 单进程引擎是多余的复杂度）。
* **线程安全**：看门狗、告警自检等可能在别的线程/任务里写指标，读渲染也可能
  并发，因此所有读写都在同一把 ``threading.Lock`` 下完成。锁内只做字典操作，
  不写日志、不做 IO —— 指标绝不该成为阻塞点。
* **序列键** ``(name, tuple(sorted(labels.items())))``：标签顺序不影响身份，
  ``{"a":"1","b":"2"}`` 与 ``{"b":"2","a":"1"}`` 是同一个序列。
* **类型靠名字后缀推断**：``*_total`` 视为 counter，其余视为 gauge。
  指标名由业务方决定，约定越简单越不容易写错。
* **进程重启即归零**：这是进程内指标，不是持久化台账。需要跨重启的量
  （同步历史、死信）本来就在库里，不该在这里重复造一份。
"""
from __future__ import annotations

import math
import threading
from typing import Any, Dict, List, Tuple

# 序列键：(指标名, 已排序的标签元组)
SeriesKey = Tuple[str, Tuple[Tuple[str, str], ...]]

# 存储：{序列键: 数值}
_VALUES: Dict[SeriesKey, float] = {}

# 每个 name 的文档串（第一条写入时按 name 记一个，渲染时用作 HELP）
_HELP: Dict[str, str] = {}

# 一把锁保护上面两个字典：可能被看门狗线程调用，也可能被渲染线程并发读
_LOCK = threading.Lock()

# counter 的判定后缀
_COUNTER_SUFFIX = "_total"


def _make_key(name: str, labels: Dict[str, str] | None) -> SeriesKey:
    """把 (name, labels) 归一化成序列键；标签值统一转字符串。"""
    if not labels:
        return (name, ())
    return (name, tuple(sorted((str(k), str(v)) for k, v in labels.items())))


def _metric_type(name: str) -> str:
    """指标类型：``*_total`` → counter，其余 gauge。"""
    return "counter" if name.endswith(_COUNTER_SUFFIX) else "gauge"


def increment(name: str, amount: int = 1, labels: Dict[str, str] | None = None) -> None:
    """
    counter / gauge 自增（累加）。

    ``amount`` 允许为负（用于把某个累计量回退），但**不**做非负裁剪 ——
    Prometheus 的 counter 语义上只增，业务方真要减请改用 ``set_gauge``。
    """
    if not name:
        return
    key = _make_key(name, labels)
    delta = float(amount)
    with _LOCK:
        _VALUES[key] = _VALUES.get(key, 0.0) + delta


def set_gauge(name: str, value: float, labels: Dict[str, str] | None = None) -> None:
    """把序列设为指定值（覆盖写）。"""
    if not name:
        return
    key = _make_key(name, labels)
    try:
        fvalue = float(value)
    except (TypeError, ValueError):
        return
    with _LOCK:
        _VALUES[key] = fvalue


def describe(name: str, help_text: str) -> None:
    """
    给某个指标登记一句帮助文案（渲染成 ``# HELP``）。

    可选：不登记也有兜底 HELP。放在这里而不是 ``increment(help=...)``，
    是为了让调用点保持「只报数」的极简形态。
    """
    if not name or not help_text:
        return
    with _LOCK:
        _HELP.setdefault(name, help_text)


def snapshot() -> Dict[str, Any]:
    """
    当前所有序列的快照（深拷贝，脱离锁后随便读）。

    返回结构便于 ``/metrics`` 的 JSON 视图与会话内调试使用::

        {"series": [{"name": ..., "type": "counter"|"gauge",
                     "labels": {...}, "value": 12.0}, ...]}
    """
    with _LOCK:
        items = list(_VALUES.items())
    series: List[Dict[str, Any]] = []
    for (name, labels), value in items:
        series.append({
            "name": name,
            "type": _metric_type(name),
            "labels": dict(labels),
            "value": value,
        })
    # 稳定排序：name → 标签，输出可 diff、测试可断言
    series.sort(key=lambda s: (s["name"], sorted(s["labels"].items())))
    return {"series": series}


def _escape_label(value: str) -> str:
    """Prometheus 标签值转义：反斜杠、双引号、换行。"""
    return value.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n")


def _escape_help(text: str) -> str:
    """HELP 文本转义：反斜杠与换行（HELP 里引号无需转义）。"""
    return text.replace("\\", "\\\\").replace("\n", "\\n")


def _format_value(value: float) -> str:
    """数值格式化：整数不带小数点，非有限值按 Prometheus 约定输出 +Inf/-Inf/NaN。"""
    if math.isnan(value):
        return "NaN"
    if math.isinf(value):
        return "+Inf" if value > 0 else "-Inf"
    if value == int(value) and abs(value) < 1e15:
        return str(int(value))
    return repr(value)


def render_prometheus() -> str:
    """
    渲染成 Prometheus 文本格式（每行一个样本），末尾带换行；无指标时返回空串。

    分组顺序：按 name 升序，同一 name 先输出 ``# HELP`` / ``# TYPE``，再输出样本。
    标签按 key 升序排列，保证多次渲染结果逐字稳定（便于抓取端 diff）。
    """
    with _LOCK:
        items = list(_VALUES.items())
        helps = dict(_HELP)

    grouped: Dict[str, List[Tuple[Tuple[Tuple[str, str], ...], float]]] = {}
    for (name, labels), value in items:
        grouped.setdefault(name, []).append((labels, value))

    lines: List[str] = []
    for name in sorted(grouped):
        mtype = _metric_type(name)
        help_text = helps.get(name) or f"sync engine {mtype} {name}"
        lines.append(f"# HELP {name} {_escape_help(help_text)}")
        lines.append(f"# TYPE {name} {mtype}")
        for labels, value in sorted(grouped[name], key=lambda x: x[0]):
            if labels:
                label_str = ",".join(
                    f'{k}="{_escape_label(v)}"' for k, v in labels
                )
                lines.append(f"{name}{{{label_str}}} {_format_value(value)}")
            else:
                lines.append(f"{name} {_format_value(value)}")
    return "\n".join(lines) + ("\n" if lines else "")


def reset() -> None:
    """清空所有序列与 HELP（**只给测试与进程内重启用**）。"""
    with _LOCK:
        _VALUES.clear()
        _HELP.clear()
