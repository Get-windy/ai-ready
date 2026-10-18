"""
数据源适配器注册表（可插拔）

**新增一个外部平台只需三步**（ql361 只是第一个）：
1. 在 `adapters/sources/<platform>/` 下实现 `SourceAdapter`（只读拉取，见 core/readonly.py）
2. 在下面的 `SOURCE_REGISTRY` 里加一行
3. `sync_data_source.source_type` 填该 key，Java「外链同步」页即可选用

```python
SOURCE_REGISTRY["yonyou"] = SourceSpec(
    code="yonyou",
    display_name="用友 U8+",
    description="用友 U8+ ERP 系统",
    factory=lambda **kw: YonyouSourceAdapter(**kw),
    bill_types={"101": "销售订单", ...},
)
```

注意：`bill_types` 是**以源系统编码为准**的真源。Java 前端不得再维护第二套
同一编码的语义（历史上出现过前端 601=客户、引擎 601=销售出库单的冲突，
导致同步结果完全错位）。前端应从 `/api/sync/sources` 取本注册表再展示。
"""
from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any, Callable, Dict, List, Optional, Tuple

from core.source import SourceAdapter


@dataclass(frozen=True)
class SourceSpec:
    """一个外部平台的静态描述"""

    code: str
    display_name: str
    description: str
    factory: Callable[..., SourceAdapter]
    bill_types: Dict[str, str] = field(default_factory=dict)
    # 业务域分组：{分组名: [单据类型编码]}，供前端「数据集合」渲染。
    # 以本注册表为准，前端不得再硬编码同一批编码的另一种含义。
    bill_groups: Dict[str, List[str]] = field(default_factory=dict)
    # 同步阶段：**资料（主数据）必须先于业务（单据）**。
    # 业务单据里的 customer_id / supplier_id / product_id / warehouse_id 都是
    # 指向资料表的**外键**——资料没同步时这些外键只能是 0（"订单里客户是空的"
    # 就是这么来的）。所以引擎按本字段给出的阶段顺序执行，而不是按 bill_types 的声明顺序。
    sync_stages: List[Tuple[str, List[str]]] = field(default_factory=list)
    default_base_url: str = ""

    def ordered_bill_types(self) -> List[str]:
        """
        按**同步阶段**排好序的单据类型清单（资料在前，业务在后）。

        未在 sync_stages 里声明的类型排在最后（保持声明顺序），保证"新加了类型但忘了
        登记阶段"时**仍然会被同步**，只是顺序不受控 —— 缺省可用优于静默丢失。
        """
        ordered: List[str] = []
        for _stage, codes in self.sync_stages:
            for code in codes:
                if code in self.bill_types and code not in ordered:
                    ordered.append(code)
        for code in self.bill_types:
            if code not in ordered:
                ordered.append(code)
        return ordered

    def to_dict(self) -> Dict[str, Any]:
        return {
            "systemCode": self.code,
            "systemName": self.display_name,
            "description": self.description,
            "billTypes": [
                {"code": c, "name": n} for c, n in self.bill_types.items()
            ],
            "billGroups": [
                {"key": g, "label": g, "billTypes": codes}
                for g, codes in self.bill_groups.items()
            ],
            "syncStages": [
                {"stage": s, "billTypes": codes} for s, codes in self.sync_stages
            ],
            # 基础资料的执行顺序（真源 = core/master_sync.MASTER_ORDER）。
            # **动态取、不抄一份** —— 两份清单必然漂移，而漂移的表现是
            # "界面说先跑员工、实际先跑客户"，这种最难查。
            "masterOrder": _master_order(),
            "defaultBaseUrl": self.default_base_url,
        }


def _master_order() -> List[str]:
    """
    基础资料的执行顺序（供前端展示「先资料后单据」的阶段划分）。

    懒 import：`core.master_sync` 依赖较重，模块顶层 import 会与 adapters 形成循环。
    取不到就返回空列表 —— 少一个展示字段而已，不该让"来源列表"整个接口挂掉。
    """
    try:
        from core.master_sync import MASTER_ORDER
        return list(MASTER_ORDER)
    except Exception:  # noqa: BLE001
        return []


def _ql361_factory(**kwargs: Any):
    from .ql361 import QL361SourceAdapter

    return QL361SourceAdapter(**kwargs)


SOURCE_REGISTRY: Dict[str, SourceSpec] = {
    "ql361": SourceSpec(
        code="ql361",
        display_name="来肯云商",
        description="来肯企汇 ERP（ql361.com）",
        factory=_ql361_factory,
        # ⚠️ 清单与名称来自 **实际拉数据核对**（tools/ql361-billtype-scan.py +
        #    tools/ql361-billtype-identify.py），不是靠猜。
        #    2026-09-28 扫描发现：原先人工列的 19 种里**有 8 种名称是错的**
        #    （901 被当成"库存中转单"实为"提现存现转款单"、903 被当成"报损单"实为"费用单"、
        #     904 被当成"领料出库单"实为"其他收入单"、803/804/805 被当成核销/冲抵实为
        #     应收/应付增减…），导致它们被同步进了**完全不相干的业务表**；
        #    同时**漏掉了 10 种有数据的类型**（含 807 预收款单 2.6 万条、705 报损 1897 条、
        #     706 报溢 1381 条、709 抽盘 419 条）——整类单据静默漏迁。
        bill_types={
            # ── 销售 ──
            "601": "销售出库单",
            "602": "销售退货单",
            "603": "销售换货单",
            "604": "销售订单",
            "605": "销售退货申请单",
            "607": "零售单",
            "612": "预订货单",
            # ── 采购 ──
            "501": "采购入库单",
            "502": "采购退货单",
            "504": "采购订单",
            "508": "采购费用分摊单",
            # ── 库存 ──
            "702": "调拨单",
            "705": "报损单",
            "706": "报溢单",
            "707": "成本调价单",
            "709": "抽盘",
            "711": "其他出库单",
            "715": "借出单",
            "733": "组装单",
            # ── 资金 / 往来 ──
            "801": "收款单",
            "802": "付款单",
            "803": "应收增加单",
            "804": "应收减少单",
            "805": "应付增加单",
            "806": "应付减少单",
            "807": "预收款单",
            "808": "预付款单",
            "809": "预订货收款单",
            # ⚠️ 821/822（期初应收/应付）**刻意不登记在这里**：它们是账套启用时的
            #    基线余额，不是单据 ⇒ 归基础资料阶段（见 bill_groups 的「资料数据」
            #    里的 master:partyopenrecv / master:partyopenpay，以及 MASTER_ORDER）。
            #    登记进来的话，`ordered_bill_types()` 的兜底会把它们当单据排在最后去拉，
            #    而 ql361 对这两个类型根本没有单据接口
            #    （billbllmanager 直接报「对不起，您没有此操作的权限」）。
            # ── 财务 ──
            "901": "提现存现转款单",
            "903": "费用单",
            "904": "其他收入单",
            # ⚠️ 905（对方会计凭证）已停用（2026-10-18）：总账由业务单据自算，
            #    不再登记为可同步类型，避免在前端被重新勾选。
        },
        bill_groups={
            "销售数据": ["601", "602", "603", "604", "605", "607", "612"],
            "采购数据": ["501", "502", "504", "508"],
            "库存数据": ["702", "705", "706", "707", "709", "711", "715", "733"],
            "资金往来": ["801", "802", "803", "804", "805", "806", "807", "808", "809"],
            "财务单据": ["901", "903", "904"],
            # ── 资料（主数据）──
            # 这些**不是单据**：它们走独立入口（customer.getlist / baseinfomanager.getlist 等），
            # 不属于 getdatalist 的报表实体，所以**只登记在这里供「字段映射」页展示与维护**，
            # 不放进 bill_types（否则单据同步会误把它们当单据去拉，全部报错）。
            # bill_type 用 `master:<kind>` 的形式，与同步引擎 MASTER_ORDER 的 kind 对齐。
            "资料数据": [
                # 员工排最前：往来单位的默认经手人、单据的经手人/开单人/审核人都指向它
                "master:clerk",
                "master:customer", "master:supplier", "master:logistics",
                "master:goods", "master:category", "master:brand", "master:unit",
                "master:barcode", "master:productunit", "master:productprice",
                "master:grade", "master:pricegrade", "master:gradeprice",
                "master:pricerule", "master:region", "master:store",
                "master:account", "master:subject", "master:acctperiod",
                # 期初/存量类：账套启用时的基线，不是业务单据（与 partybalance 同类）
                "master:partyopenrecv", "master:partyopenpay",
                "master:stock", "master:partybalance", "master:acctbalance",
                "master:tag", "master:partygrade", "master:contact",
            ],
        },
        # 同步阶段：**资料在前、业务在后**（业务单据的外键指向资料，顺序反了外键只能是 0）。
        # ⚠️ master 阶段目前是**空的**：客户/商品/供应商/仓库的接口独立于单据接口
        #    （getdatalist 对它们报「未定义的报表实体类型」），方法名尚未抓包确认。
        #    它落地之前，业务单据的 customer_id / product_id / warehouse_id 只能是 0 ——
        #    这也是「订单里客户和商品是空的」的根本原因。
        sync_stages=[
            # ── 阶段 1：基础资料 ──
            # 列表留空是**刻意的**：这里放不下 kind（本字段的元素是 bill_type 码），
            # 真正的执行顺序与清单在 `core/master_sync.py` 的 `MASTER_ORDER`（27 项，
            # 顺序有依赖，员工排第 0 位）。`to_dict()` 会把它作为 `masterOrder` 一并吐给前端。
            ("master", []),
            # ── 阶段 2：业务单据 ──
            ("biz", [
                # 业务链路顺序：销售订单 → 出库 → 退换 → 采购订单 → 入库 →
                #               退货 → 库存作业 → 资金收付 → 财务凭证（凭证引用前面所有单据）
                #
                # ⚠️ 821/822（期初应收/应付）**不在这里**：它们是账套启用时的**基线余额**，
                #    不是业务动作产生的单据 —— 归基础资料阶段（见 MASTER_ORDER 的
                #    partyopenrecv / partyopenpay，与 partybalance/acctbalance/stock 同类）。
                #    用户口径（2026-10-15）：「期初应收和期初应付应该都算是基础资料吧！」
                #
                # ⚠️ **"601 销售出库单"刻意排在最后**（2026-09-29 调整）：
                #    它是全量最大的一块（源端 112592 条，占全部单据约八成），
                #    单类型串行跑要十几小时。原先排在销售组第三位，结果
                #    **一次全量卡在它身上，后面 25 种类型（含全部采购/库存/资金/财务）
                #    一张都没同步**（2026-09-29 实测：跑了 8 小时才 40%，其余全堵着）。
                #    放到最后 ⇒ 先让小额的类型全部落地，再慢慢啃这块大石头。
                # ────────────────────────────────────────────────────────────
                # 排序依据 = **业务链路 + 数据依赖**（用户口径 2026-10-15）：
                #   订单 → 执行 → 存货调整 → 资金 → 财务凭证
                #   「先采购，后销售」；「库存以核对为准」（存量是结果不是输入）；
                #   资金类里**先付款后收款**；凭证引用前面所有单据，永远最后。
                # ────────────────────────────────────────────────────────────

                # ① 采购链 —— 库存的**入口**。先有进货，才有得卖。
                "504",   # 采购订单
                "501",   # 采购入库（订单到货）
                "502",   # 采购退货（退给供应商）
                "508",   # 采购费用分摊（分摊进入库成本，紧跟入库）

                # ② 销售链 —— 库存的**出口**。退货/换货引用出库或订单，故排其后。
                "604",   # 销售订单（意向）
                # ★ 601 销售出库单 —— **整条业务链上最要紧的那个节点**（用户口径 2026-10-15）：
                #   「销售出库单才是最重要的销售出库交付行为的发生，以及库存、应收应付
                #     发生的重要节点」。
                #   订单只是**意向**，**出库才是交付真正发生**：库存的变动、应收应付的产生
                #   都挂在这一张单上。所以：
                #     · 紧跟销售订单（意向 → 兑现）；
                #     · 必须排在**存货作业与资金之前** —— 后面的调拨/报损/收付款，
                #       都要建立在"货已出、账已发生"这个事实之上；
                #     · 这也正是 `stock`/`acctbalance`/`partybalance` 不再从源系统同步的原因
                #       （见 master_sync.py）：**库存与应收应付的真源就是这张单**，
                #       不是旧系统的存量快照 —— 用快照覆盖反而会把算对的数字抹掉。
                #   工程上唯一要留意的是量大（112592 条，单类型十几小时），跑全量建议分批。
                "601",   # 销售出库单（库存 / 应收应付的发生节点）
                "612",   # 预订货单
                "602",   # 销售退货单
                "603",   # 销售换货单
                "605",   # 销售退货申请单
                "607",   # 零售单

                # ③ 存货作业 —— 对**库存结果**的调整，排在进出货之后。
                "702",   # 调拨
                "711",   # 其他出库
                "715",   # 借出
                "733",   # 组装（拆解/组装会改变库存结构）
                "709",   # 抽盘
                "705",   # 报损
                "706",   # 报溢
                "707",   # 成本调价（改的是成本口径，放这一组的最后）

                # ④ 资金 —— 先付款后收款（用户口径），再挂往来增减（"调账"）。
                "802",   # 付款单
                "801",   # 收款单
                "807",   # 预收款单
                "808",   # 预付款单
                "809",   # 预订货收款单
                "803", "804",   # 应收增加 / 减少
                "805", "806",   # 应付增加 / 减少

                # ⑤ 财务 —— 凭证引用前面所有单据，永远最后。
                "903",   # 费用单
                "904",   # 其他收入单
                "901",   # 提现存现转款单
            ]),
        ],
        default_base_url="https://www.ql361.com",
    ),
}


def list_sources() -> List[Dict[str, Any]]:
    """列出所有已注册的来源（供 Java 前端展示）"""
    return [spec.to_dict() for spec in SOURCE_REGISTRY.values()]


def get_source_spec(source_type: str) -> SourceSpec:
    spec = SOURCE_REGISTRY.get(source_type)
    if spec is None:
        raise ValueError(
            f"不支持的来源类型: {source_type}（已注册: {', '.join(SOURCE_REGISTRY)}）"
        )
    return spec


def create_source(
    source_type: str,
    *,
    username: str,
    password: str,
    base_url: Optional[str] = None,
    bill_types: Optional[List[str]] = None,
) -> SourceAdapter:
    """按 source_type 实例化数据源适配器"""
    spec = get_source_spec(source_type)
    return spec.factory(
        username=username,
        password=password,
        base_url=base_url or spec.default_base_url,
        bill_types=bill_types,
    )
