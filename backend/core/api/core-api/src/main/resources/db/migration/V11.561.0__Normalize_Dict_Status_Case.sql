-- V11.561.0__Normalize_Dict_Status_Case.sql
-- 最终版本号：V11.561.0
-- 让号原因：落笔时 db/migration 最高为 V11.560.0（Seed_User_Type_Dict），另有并行会话占用
--   V11.550.0 / V11.560.0；写入前已 `ls db/migration/ | grep V11.56` 复核：无 V11.561.0、无重复，
--   故直接顺号取 V11.561.0，无需再让号。
--
-- 【修什么】
--   sys_dict_type / sys_dict_item 的 status 存在「一张表两种大小写」的存量数据：
--   写入侧历史实现落的是小写（DictItem/DictType 的 Status 枚举 code='enabled'，
--   见 V9.25.0__Sync_Direction_And_Field_Mapping.sql:54 的种子也是 'enabled'），
--   读取侧（DictItemMapper.xml / DictTypeMapper.xml）却按大写 'ENABLED' 筛选。
--   后果：新增/编辑的字典项「保存成功但立刻读不到」（列表、下拉都为空），且返回成功。
--   本迁移把存量小写行纠正为文档口径的大写。
--
-- 【为什么现在才修】
--   代码侧本次已统一：枚举 code 改大写、写入前 normalize 为大写、读取改为 UPPER(status) 宽容匹配。
--   但**存量小写行**依然会命中读取筛选之外的行为差异（例如前端按 'ENABLED' 精确比较会显示成「停用」），
--   故一并纠正数据，让落库值回归唯一口径。
--
-- 【为什么不改 V9.25.0】
--   V9.25.0 是**已应用**的 Flyway 迁移，改它会动 checksum，导致所有环境的 flyway validate 失败，
--   与 V11.550.0 的处理方式一致：新增本迁移覆盖存量，不动旧文件。
--
-- 【为什么不写更宽的 UPPER 转换】
--   全仓扫过所有字典链路的写入点（Java 服务、mapper、种子迁移、前端），除已知小写外没有
--   其他大小写变体（如 'Enabled'），故只做精确的小写 → 大写纠正，不做无差别 UPPER(status)，
--   避免把非 ENABLED/DISABLED 的脏值也一并改动、掩盖问题。
--
-- 【幂等】
--   四条 UPDATE 都是条件更新，第二次执行匹配 0 行；无 DO 块，兼容
--   tools/apply_sql_migration.py 的朴素「按分号切分」预应用方式。

UPDATE sys_dict_item SET status = 'ENABLED' WHERE status = 'enabled';
UPDATE sys_dict_item SET status = 'DISABLED' WHERE status = 'disabled';
UPDATE sys_dict_type SET status = 'ENABLED' WHERE status = 'enabled';
UPDATE sys_dict_type SET status = 'DISABLED' WHERE status = 'disabled';

-- 顺手把列注释对齐到文档口径（大写），避免后来者再按注释写出小写值
COMMENT ON COLUMN sys_dict_type.status IS '状态：ENABLED-启用, DISABLED-禁用（大小写口径统一为大写）';
COMMENT ON COLUMN sys_dict_item.status IS '状态：ENABLED-启用, DISABLED-禁用（大小写口径统一为大写）';
