-- sync_watermark 表：增量同步的「水位」独立记账（2026-12-05）
--
-- 【背景】增量水位原先取 sync_history 里最新一行的 start_time，partial 也算成功，于是：
--   ① 重跑某一类单据（补数据/改映射后重跑）不会推进该类水位 —— 下次增量仍从老水位拉；
--   ② 用「开始时间」当水位，会把同步过程中源端新增/修改的数据漏掉（水位早于数据实际变化时刻）。
--
-- 【语义】本表按 (tenant_id, config_id, bill_type) 一行，`watermark_at` = 已确认同步成功的数据里
--   源端更新时间的最大值；只有「整类同步零失败」（status=success）时由同步引擎推进，
--   partial / skipped / failed 一律不动（宁可下次多拉一段，也不能漏）。
--   源侧仍有 15 分钟回看重叠（见 ql361 源适配器），与本表的水位推进互为兜底。
--
-- 【兼容】老库/首次同步时本表可能没有对应行，同步引擎会回退到 sync_history 的旧逻辑取水位。

CREATE TABLE IF NOT EXISTS sync_watermark (
    id              BIGSERIAL PRIMARY KEY,
    tenant_id       BIGINT       NOT NULL,
    config_id       BIGINT       NOT NULL,
    bill_type       VARCHAR(64)  NOT NULL,
    source_name     VARCHAR(64)  NOT NULL DEFAULT 'ql361',
    watermark_at    TIMESTAMP    NOT NULL,
    last_success_at TIMESTAMP    NOT NULL,
    create_time     TIMESTAMP    DEFAULT now(),
    update_time     TIMESTAMP    DEFAULT now()
);

-- 幂等键：同一租户 + 同一配置 + 同一单据类型只有一行水位
-- （source_name 只做匹配偏好，不进唯一键：同一配置下按类型换源时不该出现两行互相打架）
CREATE UNIQUE INDEX IF NOT EXISTS uk_watermark_tenant_cfg_bill
    ON sync_watermark (tenant_id, config_id, bill_type);

COMMENT ON TABLE  sync_watermark                 IS '增量同步水位（按租户+配置+单据类型一行）';
COMMENT ON COLUMN sync_watermark.bill_type       IS '单据类型代码（如 604）';
COMMENT ON COLUMN sync_watermark.source_name     IS '最近一次推进水位的源系统名称';
COMMENT ON COLUMN sync_watermark.watermark_at    IS '水位：已成功同步数据里源端更新时间的最大值';
COMMENT ON COLUMN sync_watermark.last_success_at IS '最近一次整类零失败同步的完成时刻';
