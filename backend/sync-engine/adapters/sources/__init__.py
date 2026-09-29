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
            "defaultBaseUrl": self.default_base_url,
        }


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
            # ── 财务 ──
            "901": "提现存现转款单",
            "903": "费用单",
            "904": "其他收入单",
            "905": "会计凭证",
        },
        bill_groups={
            "销售数据": ["601", "602", "603", "604", "605", "607", "612"],
            "采购数据": ["501", "502", "504"],
            "库存数据": ["702", "705", "706", "707", "709", "711", "715", "733"],
            "资金往来": ["801", "802", "803", "804", "805", "806", "807", "808", "809"],
            "财务凭证": ["901", "903", "904", "905"],
            # ── 资料（主数据）──
            # 这些**不是单据**：它们走独立入口（customer.getlist / baseinfomanager.getlist 等），
            # 不属于 getdatalist 的报表实体，所以**只登记在这里供「字段映射」页展示与维护**，
            # 不放进 bill_types（否则单据同步会误把它们当单据去拉，全部报错）。
            # bill_type 用 `master:<kind>` 的形式，与同步引擎 MASTER_ORDER 的 kind 对齐。
            "资料数据": [
                "master:customer", "master:supplier", "master:logistics",
                "master:goods", "master:category", "master:brand", "master:unit",
                "master:barcode", "master:productunit", "master:productprice",
                "master:grade", "master:pricegrade", "master:gradeprice",
                "master:pricerule", "master:region", "master:store",
                "master:account", "master:subject", "master:acctperiod",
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
            ("master", []),   # 客户 / 商品 / 供应商 / 仓库（待实现）
            ("biz", [
                # 业务链路顺序：销售订单 → 出库 → 退换 → 采购订单 → 入库 → 退货 →
                #               库存作业 → 资金收付 → 财务凭证（凭证引用前面的所有单据）
                #
                # ⚠️ **"601 销售出库单"刻意排在最后**（2026-09-29 调整）：
                #    它是全量最大的一块（源端 112592 条，占全部单据约八成），
                #    单类型串行跑要十几小时。原先排在销售组第三位，结果
                #    **一次全量卡在它身上，后面 25 种类型（含全部采购/库存/资金/财务）
                #    一张都没同步**（2026-09-29 实测：跑了 8 小时才 40%，其余全堵着）。
                #    放到最后 ⇒ 先让小额的类型全部落地，再慢慢啃这块大石头。
                "604", "612",
                "602", "603", "605", "607",
                "504",
                "501", "502",
                "702", "705", "706", "707", "709", "711", "715", "733",
                "801", "802", "803", "804", "805", "806", "807", "808", "809",
                "901", "903", "904", "905",
                "601",   # 112592 条，压轴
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
