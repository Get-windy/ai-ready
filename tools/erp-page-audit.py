#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""带登录态逐个调「承接页面」用的列表接口，打印各自的条数。

目的：证明同步进来的数据，**页面真正调用的那些接口**都能取到 —— 不只是库里躺着。
前提：先跑 python tools/erp-login.py 落盘登录态。

用法： python tools/erp-page-audit.py
"""
import json
import os
import sys

import requests

HERE = os.path.dirname(os.path.abspath(__file__))
SESSION = os.path.join(HERE, "out", "erp-session.json")

# (说明, 路径, query)
CASES = [
    ("往来单位-客户",   "/erp/md/customer/page", {"partnerType": "CUSTOMER", "pageSize": 1}),
    ("往来单位-供应商", "/erp/md/customer/page", {"partnerType": "SUPPLIER", "pageSize": 1}),
    ("往来单位-物流",   "/erp/md/customer/page", {"partnerType": "LOGISTICS", "pageSize": 1}),
    ("往来单位-其他",   "/erp/md/customer/page", {"partnerType": "OTHER", "pageSize": 1}),
    ("往来单位-全部",   "/erp/md/customer/page", {"pageSize": 1}),
    ("商品",           "/erp/product/page", {"pageSize": 1}),
    ("商品条码",       "/erp/product/barcodes/page", {"pageSize": 1}),
    ("商品分类",       "/erp/product-category/tree", {}),
    ("商品品牌",       "/erp/product-brand/page", {"pageSize": 1}),
    ("商品单位字典",   "/erp/product-unit-dict/page", {"pageSize": 1}),
    ("库存现存量",     "/erp/stock/page", {"pageSize": 1}),
    ("仓库",           "/erp/stock/warehouses", {}),
    ("商品价格",       "/erp/md/product-price/page", {"pageSize": 1}),
    ("商品等级价",     "/erp/md/product-price/level-price/page", {"pageSize": 1}),
    ("等级折扣",       "/erp/md/product-price/grade-discount/page", {"pageSize": 1}),
    ("会计科目",       "/erp/finance/subject/list", {}),
    ("会计期间",       "/erp/finance/period/page", {"pageSize": 1}),
    ("银行/资金账户",  "/erp/finance/bank-account/page", {"pageSize": 1}),
]


def count_of(data):
    """分页接口取 total；树接口取递归节点数。"""
    if isinstance(data, dict):
        if "total" in data:
            return data["total"]
        if "records" in data:
            return len(data["records"])
        # 有的封装是 data.records
        for v in data.values():
            if isinstance(v, dict) and "total" in v:
                return v["total"]
    if isinstance(data, list):
        # 树形列表要递归数 children，否则只会得到顶级节点数
        if any(isinstance(x, dict) and x.get("children") for x in data):
            return tree_count(data)
        return len(data)
    return None


def tree_count(nodes):
    if not isinstance(nodes, list):
        return None
    n = 0
    for x in nodes:
        n += 1
        if isinstance(x, dict):
            n += tree_count(x.get("children")) or 0
    return n


def main():
    with open(SESSION, encoding="utf-8") as f:
        sess = json.load(f)
    h = {sess["tokenName"]: f"Bearer {sess['token']}"}
    base = sess["base"]
    print(f"租户 {sess['tenantName']} (tenantId={sess['tenantId']})\n")

    for label, path, query in CASES:
        try:
            r = requests.get(base + "/api" + path, params=query, headers=h, timeout=60)
            body = r.json()
        except Exception as e:
            print(f"  {label:<16} 异常 {e}")
            continue
        if body.get("code") != 200:
            print(f"  {label:<16} HTTP {r.status_code} code={body.get('code')} {body.get('message')}")
            continue
        data = body.get("data")
        n = count_of(data)
        if n is None:
            n = tree_count(data)
        print(f"  {label:<16} {n if n is not None else '?'}   ({path})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
