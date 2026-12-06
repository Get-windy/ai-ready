-- 明细详情缓存状态（2026-12-06）
-- 目的：完结单据不会改（除非红冲），重复同步时可跳过详情接口。
--   · list_fingerprint：列表行内容指纹；变了说明源端改过（含红冲标记/状态变化）
--   · detail_synced_at：最近一次成功拉详情并写业务表的时间；为空表示从未成功
ALTER TABLE sync_records
    ADD COLUMN IF NOT EXISTS list_fingerprint VARCHAR(64),
    ADD COLUMN IF NOT EXISTS detail_synced_at TIMESTAMP;

COMMENT ON COLUMN sync_records.list_fingerprint IS
  '列表行内容 SHA-256（用于判断完结单是否变化；变化才重新拉详情）';
COMMENT ON COLUMN sync_records.detail_synced_at IS
  '最近一次成功拉取详情并写入业务表的时间；NULL=从未成功';
