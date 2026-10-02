# -*- coding: utf-8 -*-
"""把**一个完整的** Flyway 迁移 .sql 作为**单条语句**交给 PG 执行（整文件一个事务）。

与既有的 `tools/apply_sql_migration.py` 的区别（不是替代，是补位）：

  · `apply_sql_migration.py` 按 `;` 切分语句 —— 遇到 `DO $$ … $$;` 这类**块体**会切错，
    只能跑纯 DML/DDL 列表；
  · 本脚本把整个文件一次性 execute（psycopg2 无参数调用不做 `%` 插值，`format('%s')`
    与 `RAISE NOTICE '%'` 都能原样下发），因此能吃 `DO $$ … $$` 块、能拿到 NOTICE。

用途：并行会话共用 devdb 时，不必重启别人的实例就能让迁移立即生效；
迁移本身写成幂等（条件 UPDATE / WHERE NOT EXISTS），下次应用启动时 Flyway
再跑一遍不会产生重复数据。

用法：
    python tools/flyway-apply-file.py <sql 文件路径> [--db devdb] [--port 5432]

退出码：0 成功；1 失败（已自动 ROLLBACK，并打印 PG 的报错与上下文）。
"""
import argparse
import io
import os
import sys

import psycopg2

DEFAULT_DSN = "host=localhost port={port} dbname={dbname} user=devuser password=devuser123"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("path", help="要执行的 .sql 文件")
    ap.add_argument("--db", default="devdb", help="库名（默认 devdb）")
    ap.add_argument("--port", type=int, default=5432, help="端口（默认 5432）")
    args = ap.parse_args()

    if not os.path.isfile(args.path):
        print(f"文件不存在: {args.path}", file=sys.stderr)
        return 1

    with io.open(args.path, encoding="utf-8") as fh:
        sql = fh.read()

    dsn = DEFAULT_DSN.format(port=args.port, dbname=args.db)
    conn = psycopg2.connect(dsn)
    conn.autocommit = False
    # psycopg2 把服务端 NOTICE（RAISE NOTICE）累积在 conn.notices 里
    conn.notices.clear()
    try:
        with conn.cursor() as cur:
            cur.execute(sql)
        conn.commit()
        print(f"OK  {os.path.basename(args.path)}  -> {args.db}:{args.port}")
    except Exception as exc:  # noqa: BLE001 - 意图就是把 PG 报错原样带出去
        conn.rollback()
        print(f"FAIL {os.path.basename(args.path)}  -> 已回滚", file=sys.stderr)
        print(str(exc).strip(), file=sys.stderr)
        for n in conn.notices:
            print("  " + n.strip(), file=sys.stderr)
        conn.close()
        return 1

    for n in conn.notices:
        print("  " + n.strip())
    conn.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
