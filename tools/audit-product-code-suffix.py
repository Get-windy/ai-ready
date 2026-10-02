# -*- coding: utf-8 -*-
"""商品编码「自动后缀」脏数据清单（V11.584 口径返工配套，可重复执行）

背景：`ProductServiceImpl.resolveImportProductCode`（已于 2026-10-02 删除）在导入建档时
对重码自动追加 `-2 / -3 …` 后缀。该行为把"编码重复"掩盖成一批看似合法的编码。
本脚本找出历史上由该行为产生的编码，供人工决定是否改回。

判据（两层，避免误报）：
  ① **确认为自动后缀**：编码形如 `基码-N`，且**同一租户内基码本身也是一条未删除商品**
     —— 这是"重码自动改名"的唯一签名。
  ② **疑似但未确认**：编码形如 `xxx-N`，但同租户内找不到基码。可能是自动后缀后基码被删，
     也可能是业务上本就长这样（如 `SP-20260704-041`、`SP-TEST-001`）。**只列出、不改动**。

用法：
  python tools/audit-product-code-suffix.py                 # 打印清单
  python tools/audit-product-code-suffix.py --write         # 同时写入 docs/整改-历史脏编码清单-20261002.md
"""
import sys
import psycopg2

DSN = "host=localhost port=5432 dbname=devdb user=devuser password=devuser123"
OUT = "docs/整改-历史脏编码清单-20261002.md"

CONFIRMED_SQL = """
SELECT p.tenant_id, p.product_code, p.product_name, p.create_time, b.product_name AS base_name,
       (SELECT COUNT(*) FROM erp_product c WHERE c.tenant_id = p.tenant_id AND c.deleted = 0
          AND c.product_code LIKE p.product_code || '-%') AS downstream_suffixes
  FROM erp_product p
  JOIN erp_product b ON b.tenant_id = p.tenant_id AND b.deleted = 0
   AND b.product_code = regexp_replace(p.product_code, '-[0-9]+$', '')
 WHERE p.deleted = 0
   AND p.product_code ~ '-[0-9]+$'
 ORDER BY p.tenant_id, p.product_code
"""

SUSPECT_SQL = """
SELECT p.tenant_id, p.product_code, p.product_name, p.create_time
  FROM erp_product p
 WHERE p.deleted = 0
   AND p.product_code ~ '-[0-9]+$'
   AND NOT EXISTS (SELECT 1 FROM erp_product b
                    WHERE b.tenant_id = p.tenant_id AND b.deleted = 0
                      AND b.product_code = regexp_replace(p.product_code, '-[0-9]+$', ''))
 ORDER BY p.tenant_id, p.product_code
"""

# 引用面：这些编码是否已被单据/库存引用（改回去的影响面）
REF_SQL = """
SELECT COUNT(*) FROM erp_sale_order_item WHERE product_id = %s
"""


def main():
    write = "--write" in sys.argv
    conn = psycopg2.connect(DSN)
    cur = conn.cursor()

    cur.execute(CONFIRMED_SQL)
    confirmed = cur.fetchall()
    cur.execute(SUSPECT_SQL)
    suspects = cur.fetchall()

    print("=" * 70)
    print("① 确认为自动后缀（基码在同租户存在）：%d 条" % len(confirmed))
    for r in confirmed:
        print("  tenant=%s code=%s base=%s downstream=%s name=%s"
              % (r[0], r[1], r[4], r[5], r[2]))

    print("=" * 70)
    print("② 疑似后缀但找不到基码（只列出，需人工确认）：%d 条" % len(suspects))
    for r in suspects:
        print("  tenant=%s code=%s name=%s" % (r[0], r[1], r[2]))

    # 自检：确认清单里不应再有"基码不存在"的行
    assert all(r[4] for r in confirmed), "确认清单出现基码为空的行"
    print("=" * 70)
    print("自检通过：确认清单 %d 条均可定位到同租户基码" % len(confirmed))

    if write:
        with open(OUT, "w", encoding="utf-8") as f:
            f.write("# 历史脏商品编码清单（V11.584 口径返工配套）\n\n")
            f.write("- 生成时间：2026-10-02\n")
            f.write("- 生成脚本：`tools/audit-product-code-suffix.py`（可重复执行）\n")
            f.write("- 背景：导入建档曾对重码自动追加 `-2/-3` 后缀（`resolveImportProductCode`，"
                    "已于 2026-10-02 删除，改为显式拒绝）。\n")
            f.write("- 口径：**只列出，不自动改写**。是否改回由人工裁决（改回会牵动单据/库存引用）。\n\n")
            f.write("## ① 确认为自动后缀（同租户内基码真实存在）：%d 条\n\n" % len(confirmed))
            f.write("| 租户 | 现编码 | 基码 | 基码商品名 | 现商品名 | 建档时间 | 已挂下级后缀数 |\n")
            f.write("|---|---|---|---|---|---|---|\n")
            for r in confirmed:
                f.write("| %s | `%s` | `%s` | %s | %s | %s | %s |\n"
                        % (r[0], r[1], r[4], r[2], r[4], r[3], r[5]))
            f.write("\n## ② 疑似后缀、但同租户找不到基码（人工确认）：%d 条\n\n" % len(suspects))
            f.write("| 租户 | 编码 | 商品名 | 建档时间 |\n|---|---|---|---|\n")
            for r in suspects:
                f.write("| %s | `%s` | %s | %s |\n" % (r[0], r[1], r[2], r[3]))
            f.write("\n## 处置建议\n\n")
            f.write("- ① 类：若该批编码对用户/外部系统无引用，建议按基码语义重新命名或合并；"
                    "若已被引用，保留现编码并在商品档案备注中标注来源。\n")
            f.write("- ② 类：`SP-*` / `SP-TEST-*` 属系统生成或测试数据，不是自动后缀产物，**不要动**。\n")
        print("已写入 %s" % OUT)

    cur.close()
    conn.close()


if __name__ == "__main__":
    main()
