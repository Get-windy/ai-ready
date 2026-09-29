# -*- coding: utf-8 -*-
"""status 字段只读诊断（原「地雷脚本」已拆除，本文件**绝不写库**）。

历史与拆除原因
--------------
本文件原名不动，但内容已由「一次性 UPDATE 六张表的 status」改造为**只读诊断**。
旧版本对以下 6 张表执行 `UPDATE ... SET status = 1 WHERE status = 0`：
    sys_user / sys_role / sys_department / sys_dict_type / sys_dict_item
    / sys_permission_template / sys_project_config
它用**旧约定（0=正常）**写成，与当前各表真实口径整体冲突，属于地雷：

  · sys_role 现行口径是 **0=启用**（见 SysRole 注释 / role/index.vue:1060），
    旧脚本把 0 改成 1 ⇒ **一次跑完把所有角色禁用**，按 sys_role.status=0 的过滤全线失效；
  · sys_user 的 0 里混有 TenantRegistrationService.java:137/150 写入的「**待审批**」，
    旧脚本 0→1 ⇒ **静默批量批准所有待审批用户**；
  · sys_dict_type / sys_dict_item 的 status 是**字符串** 'ENABLED'/'DISABLED'，
    旧脚本写 `status = 1` 会塞进字符串 '1'，反而让字典项读不出来
    （DictItemMapper.xml:41 只认 status='ENABLED'）。

拆除方式：**删除全部写操作**，不做 `--apply` 兜底（宁可少一个能力，也不留误触发口）。
若确需修数据，必须走带版本的 Flyway 迁移，并按**该表自己的口径**逐表书写。

各表 status 口径（来源：AGENTS.md「状态字段规范」+ 各表实体/查询实测）
--------------------------------------------------------------------
    sys_user           1=启用/正常       0=停用（注意：注册流程也写 0=待审批）
    sys_user_tenant    1=启用           0=停用
    sys_department     1=启用           0=停用（注意：存量种子部门全为 0，见 DepartmentServiceImpl 注释）
    sys_menu           1=启用           0=停用
    sys_role           0=启用/正常       1=停用   ← 与 sys_user 相反
    sys_permission     0=正常           1=禁用   ← 见 PermissionMapper.xml:13 注释
    sys_project_config 0=生效           1=未生效 ← 见 SysProjectConfigMapper#getConfigValue
    sys_permission_template  口径未在文档明确，仅打印分布
    sys_dict_type / sys_dict_item   status 为字符串 'ENABLED'（读筛选），非整数 0/1

用法：python scripts/dev/backend/sql/execute_fix_user_role_status.py
"""
import os
import sys

import psycopg2

# Windows 控制台默认 GBK，避免个别字符导致 UnicodeEncodeError 中断诊断
for _stream in (sys.stdout, sys.stderr):
    try:
        _stream.reconfigure(errors="replace")  # type: ignore[attr-defined]
    except Exception:
        pass

DSN = dict(
    host=os.environ.get("DB_HOST", "localhost"),
    port=int(os.environ.get("DB_PORT", "5432")),
    dbname=os.environ.get("DB_NAME", "devdb"),
    user=os.environ.get("DB_USER", "devuser"),
    password=os.environ.get("DB_PASSWORD", "devuser123"),
)

# (表名, status 列类型, 启用值/值域说明, 逐值备注)
INT_TABLES = [
    ("sys_user", {1: "启用/正常", 0: "停用；注意：注册流程写 0=待审批（不可批量置 1）"}),
    ("sys_user_tenant", {1: "启用", 0: "停用"}),
    ("sys_department", {1: "启用", 0: "停用；注意：存量种子部门实测全为 0"}),
    ("sys_menu", {1: "启用", 0: "停用"}),
    ("sys_role", {0: "启用/正常", 1: "停用（注意：与 sys_user 相反：0 才是启用）"}),
    ("sys_permission", {0: "正常", 1: "禁用（注意：0 才是正常）"}),
    ("sys_project_config", {0: "生效", 1: "未生效（注意：0 才生效）"}),
    ("sys_permission_template", {}),  # 口径未明确，仅打印
]

# 字典两表：status 是字符串，读筛选只认 'ENABLED'
DICT_TABLES = ["sys_dict_type", "sys_dict_item"]


def table_exists(cur, table):
    cur.execute(
        "SELECT 1 FROM information_schema.tables WHERE table_name = %s AND table_schema = 'public'",
        (table,),
    )
    return cur.fetchone() is not None


def has_column(cur, table, column):
    cur.execute(
        "SELECT 1 FROM information_schema.columns WHERE table_name = %s AND column_name = %s",
        (table, column),
    )
    return cur.fetchone() is not None


def print_distribution(cur, table):
    """打印某表 status 分布；返回「可疑」值列表。"""
    # sys_user_tenant 没有 deleted 列（其余表都有），按实际列拼 WHERE
    where = " WHERE deleted = 0" if has_column(cur, table, "deleted") else ""
    cur.execute(
        "SELECT status, COUNT(*) FROM {t}{w} "
        "GROUP BY status ORDER BY status NULLS FIRST".format(t=table, w=where)
    )
    rows = cur.fetchall()
    if not rows:
        print("    （无未删除行）")
    for value, count in rows:
        print("    status={!r:<12} {:,} 行".format(value, count))
    return rows


def diagnose_int(cur, table, semantics):
    print("\n[{}]".format(table))
    if not table_exists(cur, table):
        print("    表不存在，跳过。")
        return 0
    rows = print_distribution(cur, table)
    suspicious = 0
    for value, count in rows:
        note = semantics.get(value)
        if note is None:
            if semantics:  # 有明确口径却出现表外值
                print("    可疑：status={!r}（{:,} 行）不在已知口径内".format(value, count))
                suspicious += 1
            else:
                print("    · status={!r}（{:,} 行）口径未明确，需人工确认".format(value, count))
        else:
            print("    = status={!r} 语义：{}".format(value, note))
    if semantics:
        enabled = [v for v in semantics if semantics[v].startswith(("启用", "正常", "生效"))]
        print("    口径：启用值={}，其余为停用/禁用/未生效".format(enabled))
    return suspicious


def diagnose_dict(cur, table):
    print("\n[{}]（status 为字符串，读筛选只认 'ENABLED'）".format(table))
    if not table_exists(cur, table):
        print("    表不存在，跳过。")
        return 0
    rows = print_distribution(cur, table)
    suspicious = 0
    for value, count in rows:
        if value == "ENABLED":
            continue
        # 小写 'enabled' / 数字 '1' 都会让读取恒空
        print("    可疑：status={!r}（{:,} 行）— 不会被 status='ENABLED' 的读取命中".format(value, count))
        suspicious += 1
    return suspicious


def main():
    print("=" * 72)
    print("status 字段只读诊断（不写库；连接成功后立即置会话为 READ ONLY）")
    print("=" * 72)

    conn = psycopg2.connect(**DSN)
    try:
        # 双重保险：即便未来有人误加写操作，PostgreSQL 也会直接拒绝
        conn.set_session(readonly=True)
        cur = conn.cursor()

        suspicious_total = 0
        for table, semantics in INT_TABLES:
            suspicious_total += diagnose_int(cur, table, semantics)
        for table in DICT_TABLES:
            suspicious_total += diagnose_dict(cur, table)

        cur.close()
    finally:
        conn.close()

    print("\n" + "=" * 72)
    print("诊断完成：可疑项 {} 个（0 表示各表 status 分布与已知口径自洽）。".format(suspicious_total))
    print("本脚本只读，未对任何表执行写操作。")
    print("=" * 72)


if __name__ == "__main__":
    main()
