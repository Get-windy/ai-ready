# 数据库 schema 基线（V11.770.0）

本目录的 `ai-ready-baseline-v11.770.0.sql` 是从**生产库**（PostgreSQL 15.20）导出的
`--schema-only` 结构，已合并 V11.768.0 / V11.769.0 / V11.770.0 三个迁移的变更。

- 导出时间：2026-12-08
- 生产 Flyway 版本：V11.767.0（导出时），基线已补齐到 V11.770.0
- 内容：约 599 张表的结构、索引、约束、注释；**不含任何业务数据**
- 不包含 `flyway_schema_history`（迁移历史由 Flyway 自己维护）
- 已去掉 `psql` 专用元命令（`\restrict` / `\unrestrict`），可直接用 `psql -f` 加载

## 什么时候用

1. **全新环境快速初始化**：先把基线加载进空库，再执行
   `flyway baseline -baselineVersion=11.770.0`，之后只跑新迁移。
2. **灾备/审计参考**：核对线上真实结构与代码里的迁移是否一致。

## 不要怎么用

- **不要**把本文件加进 `db/migration` 当普通迁移执行 —— 它会和已有 V1~V11.770 迁移重复建表。
- **不要**在已有业务数据的库上执行 —— 基线里的 `CREATE TABLE` 会与现有表冲突。
- 日常发布仍走现有 Flyway 迁移链；本文件只是「新库起点」和「结构真值」。

## 校验

```bash
bash scripts/db/verify-baseline.sh
```

脚本会起一个临时 PostgreSQL 容器、加载基线、断言表数量，然后自动清理。
CI 的 `db-baseline-verify` 工作流也执行同一脚本。
