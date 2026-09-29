-- =============================================================================
-- 修复 sys_user.status 的 DDL 默认值：0 → 1
-- =============================================================================
--
-- 【为什么改】
--   本库状态字段口径是「1 = 启用/正常，0 = 停用/禁用」（AGENTS.md「状态字段规范」），
--   登录门 SysUserServiceImpl#verifyCredentials 也只放行 status == 1。
--   但 V5.0.0 建表时 sys_user.status 的默认值写的是 0（旧约定「0-正常」的残留），
--   与口径正好相反 —— 任何**漏写 status 列**的 INSERT 都会直接造出一个
--   必然登不进去的账号（403「用户已禁用或锁定」），而列表页只看得到状态列，
--   从表象上完全看不出这是默认值在拒绝登录。
--
-- 【为什么现在才改】
--   修复后，所有写入路径都已**显式**写 status：
--     · SysUserServiceImpl#createUser     —— null 时兜底 1
--     · UserServiceOptimizedImpl#create   —— null 时兜底 1
--     · DatabaseInitializer 的种子/补齐语句 —— 逐列显式赋值
--   也就是说默认值**不再参与任何决策**，改它不是为了改变现有行为，
--   而纯粹是**防御未来**：将来新增一条 INSERT 漏了 status 列时，
--   落库的是「启用」而不是「一个怎么都登不进去的账号」。
--   本迁移不 UPDATE 任何现有行 —— 现有 status=0 的账号可能是管理员**有意**停用的，
--   批量翻转等于误伤，不在本次范围内。
--
-- 【为什么不改 V5.0.0】
--   V5.0.0 是**已应用**的 Flyway 迁移，改它会动 checksum，导致所有环境的
--   flyway validate 失败。故新增本迁移，不动旧文件。
--
-- 【幂等】
--   ALTER COLUMN ... SET DEFAULT 重复执行结果一致，可安全在 devdb 上预应用
--   （tools/apply_sql_migration.py），下次应用启动时 Flyway 再执行一遍也无副作用。
-- =============================================================================

ALTER TABLE sys_user ALTER COLUMN status SET DEFAULT 1;

COMMENT ON COLUMN sys_user.status IS '状态（1-启用/正常，0-停用/禁用；默认 1）';
