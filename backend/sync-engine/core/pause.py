"""
暂停注册表（**按 config_id**，并保留「全局暂停」的兼容语义）

为什么要有这个模块
------------------
原来的暂停是一个**进程级全局布尔**（`pipeline._PAUSE_FLAG`）：用户在租户 A 的页面上点
「暂停同步」，租户 B / C 的同步也一起停在页边界 —— 一条配置的动作把一个进程里所有租户
都掐了。多租户引擎里这个语义是错的：暂停是**某条同步配置**的操作。

本模块把「是否暂停」从一个布尔升级成一张**注册表**：

    全局暂停（scope = ALL）  —— 语义最宽，压住所有配置（兼容原有的「点一下就全停」）
    配置暂停（config_id=N）  —— 只压住这一条配置

判定规则（`status` 一次算清，供 `/api/sync/state` 回读）：

    配置 N 现在算不算暂停？
        全局暂停为真  →  暂停（且 reason = "global"）
        否则 config_id=N 在配置集合里  →  暂停（reason = "config"）
        否则           →  不暂停

设计取舍
--------
1. **纯内存**：与原来的语义一致 —— 暂停是运行期的意图，进程重启自然清零。
   这一点是刻意的：暂停状态若落库，引擎重启后同步会被一个"看不见的锁"挡住，
   用户点「立即同步」却什么都不发生，反而更难排查（README 里那条
   「重启后点立即同步自动续传」就依赖它）。
2. **不做 DB 抢占 / 不做队列**：本次只把「暂停的作用域」做对。多副本引擎之间谁先抢到
   调度权、暂停要不要跨副本生效、排队与公平调度，都属于**后续**的并发调度改造
   （见报告）。这里的注册表是进程内的，多副本时各自独立。
3. **无锁**：所有操作都是字典的 set/discard/读，都在事件循环线程里执行，
   没有 await 打断就不会有中间状态；不引入锁反而少一类死锁面。
"""
from __future__ import annotations

from typing import Any, Dict, List, Optional

# 全局暂停标志（兼容：没有 config_id 的 pause / resume 走这里）
_GLOBAL_PAUSED: bool = False

# 按配置暂停的集合（config_id -> 暂停时写入的说明，方便状态回读时给出"谁按的"）
_CONFIG_PAUSED: Dict[int, str] = {}


def _normalize(config_id: Any) -> Optional[int]:
    """把入参规整成 int；None / 空串 / 非法值一律当「没指定」返回 None"""
    if config_id is None or config_id == "":
        return None
    try:
        cid = int(config_id)
    except (TypeError, ValueError):
        return None
    return cid if cid > 0 else None


def pause(config_id: Any = None) -> Dict[str, Any]:
    """
    暂停。

    - `config_id` 有效 ⇒ **只暂停这一条配置**；
    - `config_id` 为 None/非法 ⇒ **暂停全部**（兼容原有全局语义）。

    返回一份操作结果（给 API 层直接组装响应，字段名保持原有 `success`/`paused`）。
    """
    global _GLOBAL_PAUSED

    cid = _normalize(config_id)
    if cid is None:
        _GLOBAL_PAUSED = True
        return {"scope": "all", "config_id": None, "paused": True}
    _CONFIG_PAUSED[cid] = "user"
    return {"scope": "config", "config_id": cid, "paused": True}


def resume(config_id: Any = None) -> Dict[str, Any]:
    """
    继续（解除暂停）。

    - `config_id` 有效 ⇒ 只解除这一条配置的暂停；
    - `config_id` 为 None/非法 ⇒ 解除**全局**暂停。

    ⚠️ 解除全局暂停时**不清空**按配置的集合：用户可能先按了「全部暂停」，
    又单独按暂停了某条配置；此时点「全部继续」的预期是"全部都能跑了"，
    所以这里一并把按配置的暂停也清掉（清空 = 全部继续，符合按钮语义）。
    """
    global _GLOBAL_PAUSED

    cid = _normalize(config_id)
    if cid is None:
        _GLOBAL_PAUSED = False
        _CONFIG_PAUSED.clear()
        return {"scope": "all", "config_id": None, "paused": False}
    _CONFIG_PAUSED.pop(cid, None)
    return {"scope": "config", "config_id": cid, "paused": False}


def is_paused(config_id: Any = None) -> bool:
    """
    当前**是否应该停下**（pipeline 在页边界只调这一个函数）。

    - 传了 `config_id`：全局暂停 **或** 该配置被单独暂停 ⇒ True；
    - 没传 `config_id`：只看全局暂停（兼容老代码里 `is_paused()` 的调用口径）。
    """
    if _GLOBAL_PAUSED:
        return True
    cid = _normalize(config_id)
    if cid is None:
        return False
    return cid in _CONFIG_PAUSED


def pause_reason(config_id: Any = None) -> Optional[str]:
    """暂停原因：`global` / `config` / None（未暂停）—— 写日志用，区分"谁按的" """
    if _GLOBAL_PAUSED:
        return "global"
    cid = _normalize(config_id)
    if cid is not None and cid in _CONFIG_PAUSED:
        return "config"
    return None


def status() -> Dict[str, Any]:
    """
    注册表快照（`GET /api/sync/state` 用它回读）。

    `paused` 与原来**同义**：全局暂停 **或** 任意配置被暂停都算「页面该显示继续按钮」。
    另外给出 `globalPaused` 与 `pausedConfigs` 两个附加字段，让前端/Java 能区分
    「全部停了」还是「只有某几条停了」；新增字段只增不改，老调用方读 `paused` 不受影响。
    """
    return {
        "paused": bool(_GLOBAL_PAUSED or _CONFIG_PAUSED),
        "globalPaused": _GLOBAL_PAUSED,
        "pausedConfigs": sorted(_CONFIG_PAUSED.keys()),
    }


def paused_config_ids() -> List[int]:
    """被单独暂停的配置 id 列表（已排序，便于直接回显）"""
    return sorted(_CONFIG_PAUSED.keys())


def reset() -> None:
    """清空整张注册表（测试 / 引擎重启时用；等价于「全部继续」）"""
    global _GLOBAL_PAUSED
    _GLOBAL_PAUSED = False
    _CONFIG_PAUSED.clear()
