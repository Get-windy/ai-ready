# -*- coding: utf-8 -*-
"""本地补齐同步状态 —— **不重拉源系统**。

## 它补的是什么

外链同步把单据拉下来时，原始列表行 JSON 已存进 `sync_records`（含 `status/statusname`）。
如果后来修了状态映射（例如 905 凭证、802 付款单），存量行不必整批重拉：
读本地 `sync_records.data` → 用最新映射重算 → 只 UPDATE 业务表里不一致的 `status`。

## 用法

    python tools/repair-sync-status.py --dry-run 905 802   # 只统计，不写库
    python tools/repair-sync-status.py 905 802             # 实际补齐
    python tools/repair-sync-status.py                     # 补齐该配置下所有已登记状态机的类型

配置默认取「deleted=0 AND status=1」的那条；也可用 `--config-id` 指定。

## ⚠️ 上线后不许随便跑

脚本只回写「同步后本地没改过」的行（判定依据是 `sync_records.mapped_status`）。
本地审核/审批/作废改过 status 的行会被跳过，计入 `保护`。

老数据没有 `mapped_status` 基线，默认一律跳过（`无基线跳过`）。
只有明确知道「上线前本地没人动过」时，才用 `--allow-unverified` 做一次性存量补齐；
**上线后不要加这个参数**。详见 `docs/DEPLOYMENT_AND_ROLLBACK.md` §9。

## 它补不了什么

源端**从来没拉下来过**的单据（`sync_records` 里没有）不在这里补 ——
那部分要等引擎启动后走**增量同步**（`sync_type=incremental` + 指定 `bill_types`），
不是 force 全量重拉。
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "backend" / "sync-engine"))

from config import settings                       # noqa: E402
from core.repair import repair_status_from_records  # noqa: E402


def _resolve_active_config() -> tuple[int, int]:
    """取当前启用且未删除的同步配置 → (config_id, tenant_id)。"""
    import psycopg2

    conn = psycopg2.connect(settings.db_url_sync)
    try:
        cur = conn.cursor()
        cur.execute(
            "SELECT id, tenant_id FROM sync_data_source "
            "WHERE deleted = 0 AND status = 1 ORDER BY id DESC LIMIT 1"
        )
        row = cur.fetchone()
        cur.close()
    finally:
        conn.close()
    if not row:
        raise SystemExit("没有可用的同步配置（deleted=0 AND status=1）")
    return int(row[0]), int(row[1])


def main() -> None:
    ap = argparse.ArgumentParser(description="从 sync_records 本地补齐业务表 status（不重拉源系统）")
    ap.add_argument("bill_types", nargs="*", help="单据类型，如 905 802；不传=所有类型")
    ap.add_argument("--config-id", type=int, default=0, help="同步配置 id（默认取当前启用配置）")
    ap.add_argument("--dry-run", action="store_true", help="只统计，不写库")
    ap.add_argument(
        "--allow-unverified", action="store_true",
        help="对没有 mapped_status 基线的老数据也回写。仅限上线前本地没人动过时使用",
    )
    args = ap.parse_args()

    config_id = args.config_id
    tenant_id = 0
    if config_id:
        import psycopg2

        conn = psycopg2.connect(settings.db_url_sync)
        try:
            cur = conn.cursor()
            cur.execute("SELECT tenant_id FROM sync_data_source WHERE id = %s AND deleted = 0",
                        (config_id,))
            row = cur.fetchone()
            cur.close()
        finally:
            conn.close()
        if not row:
            raise SystemExit(f"配置 {config_id} 不存在或已删除")
        tenant_id = int(row[0])
    else:
        config_id, tenant_id = _resolve_active_config()

    print(f"配置 {config_id} / 租户 {tenant_id} / "
          f"{'DRY-RUN（不写库）' if args.dry_run else '实际写入'}")
    if args.allow_unverified:
        print("⚠️  已开启 --allow-unverified：没有基线的老数据也会被回写；上线后禁止使用")

    types = args.bill_types or [None]
    for bt in types:
        result = repair_status_from_records(
            settings.db_url_sync, tenant_id, config_id,
            bill_type=bt, dry_run=args.dry_run,
            allow_unverified=args.allow_unverified,
        )
        for bill_type, info in (result.get("results") or {}).items():
            if "skipped" in info:
                print(f"  {bill_type:5} 跳过：{info['skipped']}")
                continue
            line = (f"  {bill_type:5} {info.get('table', ''):24} "
                    f"键={info.get('matchKey', '-'):16} "
                    f"扫描 {info.get('scanned', 0):7} / 可映射 {info.get('mapped', 0):7} / "
                    f"{'将更新' if args.dry_run else '更新'} "
                    f"{info.get('wouldUpdate' if args.dry_run else 'updated', 0):7} / "
                    f"保护本地改动 {info.get('protectedLocalChanges', 0):7} / "
                    f"无基线跳过 {info.get('skippedUnverified', 0):7}")
            if info.get("missingBusinessRows") is not None:
                line += f" / 本地缺失 {info['missingBusinessRows']}"
            if info.get("error"):
                line += f" / 错误：{info['error']}"
            print(line)


if __name__ == "__main__":
    main()
