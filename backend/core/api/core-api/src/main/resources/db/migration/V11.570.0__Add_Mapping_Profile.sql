-- 「字段映射方案」：让同步配置可以显式选择一个映射方案
--
-- 背景（用户 2026-09-29）：「同步配置里面应该用户可以选择映射方案」。
-- 现状是映射**按平台唯一**（`sync_field_mapping.source_config_id = 0` 那套通用映射），
-- 配置里没有"方案"这个概念，界面上也就看不出映射挂没挂上、更无法为特殊客户换一套。
--
-- 设计（**保持向后兼容，默认行为不变**）：
--   · `sync_field_mapping.profile`  —— 映射属于哪个方案，默认 `default`（= 现有的通用映射）；
--   · `sync_data_source.mapping_profile` —— 该配置用哪个方案，默认 `default`。
--   同步时按 (平台, 单据类型, 方案) 取映射；方案不存在时回退 `default`。
--   于是「不选」= 用通用那套（与改造前完全一致），「要选」= 多套并存互不干扰。

ALTER TABLE sync_field_mapping
    ADD COLUMN IF NOT EXISTS profile VARCHAR(64) DEFAULT 'default';

ALTER TABLE sync_data_source
    ADD COLUMN IF NOT EXISTS mapping_profile VARCHAR(64) DEFAULT 'default';

-- 存量记录统一归到 default 方案
UPDATE sync_field_mapping SET profile = 'default' WHERE profile IS NULL OR profile = '';
UPDATE sync_data_source  SET mapping_profile = 'default' WHERE mapping_profile IS NULL OR mapping_profile = '';

COMMENT ON COLUMN sync_field_mapping.profile IS '字段映射方案；default = 平台通用映射（全租户共用）';
COMMENT ON COLUMN sync_data_source.mapping_profile IS '该同步配置使用的字段映射方案；default = 平台通用';
