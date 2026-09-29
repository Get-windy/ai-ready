#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""扫「Java 实体字段类型 vs 数据库列类型」不符的地方（只读，预防 500）。

由来：`erp_sale_outbound_item.expiry_date` 在库里是 varchar、实体却是 LocalDate，
只要表里有数据，读结果集就抛 `Cannot convert the column of type VARCHAR to
requested type java.time.LocalDate` ⇒ 整页 500。这类问题编译期发现不了，
静态看代码也看不出来，只有跑起来有数据才炸 —— 所以反过来用 DB 元数据对一遍。

用法： python tools/audit-entity-column-types.py
       python tools/audit-entity-column-types.py --only erp   # 只看某个目录前缀
"""
import io
import os
import re
import sys

import psycopg2

# Windows 控制台默认 GBK，中文/箭头字符会直接抛 UnicodeEncodeError
sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

ROOT = r"I:\AI-Ready\backend"
DB = dict(host="localhost", port=5432, user="devuser", password="devuser123", dbname="devdb")

# Java 类型 → 可接受的 PG 列类型（data_type 小写）
ACCEPT = {
    "LocalDate": {"date"},
    "LocalDateTime": {"timestamp without time zone", "timestamp with time zone"},
    "Date": {"date", "timestamp without time zone", "timestamp with time zone"},
    "BigDecimal": {"numeric", "real", "double precision", "money"},
    "Integer": {"integer", "smallint", "bigint", "numeric"},
    "int": {"integer", "smallint", "bigint", "numeric"},
    "Long": {"bigint", "integer", "smallint", "numeric"},
    "long": {"bigint", "integer", "smallint", "numeric"},
    "Boolean": {"boolean"},
    "boolean": {"boolean"},
    "String": None,          # String 什么都收，不检查
}

TABLE_RE = re.compile(r'@TableName\(\s*(?:value\s*=\s*)?"([^"]+)"')

# 已知例外（不是缺陷，别再报）：同一列被两个实体以不同类型映射，两边都能工作
KNOWN_EXCEPTIONS = {
    ("erp_sale_order", "order_date"):
        "销售侧 SaleOrder.orderDate=LocalDate，商城侧 ErpSaleOrderMall.orderDate=LocalDateTime"
        "（MallOrderServiceImpl 下单写 LocalDateTime.now()）⇒ 列必须留 timestamp；"
        "PG JDBC 允许 LocalDate ← timestamp，销售侧不受影响。见 V11.549.0 注释。",
}
FIELD_RE = re.compile(
    r'(?:@TableField\([^)]*exist\s*=\s*false[^)]*\)\s*)?'          # 排除 exist=false
    r'private\s+([A-Za-z_][\w<>, .]*?)\s+(\w+)\s*(?:=[^;]+)?;')


def camel_to_snake(name: str) -> str:
    return re.sub(r'(?<!^)(?=[A-Z])', '_', name).lower()


def main():
    only = None
    if "--only" in sys.argv:
        only = sys.argv[sys.argv.index("--only") + 1]

    conn = psycopg2.connect(**DB)
    cur = conn.cursor()
    cur.execute("""SELECT table_name, column_name, data_type
                   FROM information_schema.columns WHERE table_schema='public'""")
    db = {}
    for t, c, dt in cur.fetchall():
        db.setdefault(t, {})[c] = dt

    problems = []
    checked = 0
    for dirpath, _dirs, files in os.walk(ROOT):
        if "target" in dirpath or "test" in dirpath.lower():
            continue
        if only and only not in dirpath:
            continue
        for fn in files:
            if not fn.endswith(".java"):
                continue
            p = os.path.join(dirpath, fn)
            try:
                src = io.open(p, encoding="utf-8", errors="ignore").read()
            except OSError:
                continue
            m = TABLE_RE.search(src)
            if not m:
                continue
            table = m.group(1)
            cols = db.get(table)
            if not cols:
                continue
            for body in re.findall(r'@TableField\([^)]*exist\s*=\s*false[^)]*\)', src):
                pass
            # 逐行找 private 字段（跳过标了 exist=false 的）
            lines = src.split("\n")
            skip_next_private = False
            for i, line in enumerate(lines):
                if "@TableField" in line and "exist" in line and "false" in line:
                    skip_next_private = True
                    continue
                fm = FIELD_RE.search(line)
                if not fm:
                    continue
                jt = fm.group(1).strip().split("<")[0].strip()
                name = fm.group(2)
                if skip_next_private:
                    skip_next_private = False
                    continue
                allowed = ACCEPT.get(jt)
                if allowed is None:
                    continue
                col = camel_to_snake(name)
                if col not in cols:
                    continue
                checked += 1
                actual = cols[col]
                if actual not in allowed:
                    if (table, col) in KNOWN_EXCEPTIONS:
                        continue
                    problems.append((table, col, jt, actual, p.replace(ROOT, "")))

    print(f"核对了 {checked} 个「实体字段 ↔ 同名 DB 列」，发现 {len(problems)} 处类型不符：\n")
    for table, col, jt, actual, path in problems:
        print(f"  {table}.{col}")
        print(f"      Java {jt}  vs  DB {actual}")
        print(f"      {path}")
    if not problems:
        print("  （无）")
    print(f"\n另有 {len(KNOWN_EXCEPTIONS)} 处**已知例外**被跳过（不是缺陷）：")
    for (t, c), why in KNOWN_EXCEPTIONS.items():
        print(f"  {t}.{c} —— {why}")
    cur.close()
    conn.close()


if __name__ == "__main__":
    main()
