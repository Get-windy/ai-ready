-- 车辆专属配送员（强关联：专人专车）2026-11-20
--
-- 弱关联（默认）：车辆可临时绑定给任意配送员，出车前验车并选择当班车辆，配送结束交车。
-- 强关联（租户配置 verification.vehicle.bind.strong=true）：车辆指定专属配送员，
--   出车绑定时只允许该配送员使用；本列即“专属配送员”。
--
-- 注意：强关联的开关在 dms_config（参数中心），此处只提供归属字段；
-- current_rider_id 仍表示“本次出车的当前驾驶员”，二者不要混用。

ALTER TABLE dms_vehicle
    ADD COLUMN IF NOT EXISTS fixed_rider_id BIGINT;

CREATE INDEX IF NOT EXISTS idx_dms_vehicle_fixed_rider
    ON dms_vehicle (tenant_id, fixed_rider_id)
    WHERE deleted = 0 AND fixed_rider_id IS NOT NULL;
