-- ══════════════════════════════════════════════════════════════════════════════
-- 外链同步字段映射 v2：成熟映射模型
--
-- 目标（2026-12-05 用户口径：完整改造为成熟方案）：
--   ① 显式 header/detail 作用域，不再依赖 source_label 的「明细.」前缀；
--   ② 映射方案（profile）独立建模，支持草稿 / 发布 / 版本 / 回滚；
--   ③ 结构化 transform_config（JSONB）与可复用值字典 value_map；
--   ④ 源字段目录（schema field）与影响分析所需的元数据；
--   ⑤ 兼容旧表：保留 profile / transform_rule / source_config_id，旧接口与引擎可继续读。
--
-- 说明：本迁移只做加列、建表、回填，不删除任何旧列/旧数据。
-- ══════════════════════════════════════════════════════════════════════════════

-- ── ① 映射方案 ───────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS sync_mapping_profile (
    id              BIGINT PRIMARY KEY,
    tenant_id       BIGINT       NOT NULL DEFAULT 0,
    source_type     VARCHAR(64)  NOT NULL,
    profile_code    VARCHAR(64)  NOT NULL,
    profile_name    VARCHAR(100) NOT NULL,
    description     VARCHAR(500),
    current_version INTEGER      NOT NULL DEFAULT 1,
    status          VARCHAR(16)  NOT NULL DEFAULT 'PUBLISHED', -- DRAFT / PUBLISHED / ARCHIVED
    is_default      BOOLEAN      NOT NULL DEFAULT FALSE,
    published_at    TIMESTAMP,
    published_by    BIGINT,
    create_time     TIMESTAMP DEFAULT now(),
    update_time     TIMESTAMP DEFAULT now(),
    create_by       BIGINT,
    update_by       BIGINT,
    deleted         INTEGER   NOT NULL DEFAULT 0,
    version         INTEGER   NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_sync_mapping_profile
    ON sync_mapping_profile (tenant_id, source_type, profile_code) WHERE deleted = 0;
COMMENT ON TABLE sync_mapping_profile IS '外链同步映射方案；tenant_id=0 为平台通用方案';

-- ── ② 版本快照（发布/回滚）────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS sync_mapping_revision (
    id           BIGINT PRIMARY KEY,
    profile_id   BIGINT NOT NULL,
    version      INTEGER NOT NULL,
    snapshot     JSONB NOT NULL DEFAULT '[]'::jsonb,
    remark       VARCHAR(300),
    published_at TIMESTAMP DEFAULT now(),
    published_by BIGINT,
    create_time  TIMESTAMP DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_sync_mapping_revision
    ON sync_mapping_revision (profile_id, version);
COMMENT ON TABLE sync_mapping_revision IS '映射方案发布快照，用于回滚/对比';

-- ── ③ 可复用值字典 ───────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS sync_value_mapping (
    id          BIGINT PRIMARY KEY,
    tenant_id   BIGINT      NOT NULL DEFAULT 0,
    source_type VARCHAR(64) NOT NULL,
    map_code    VARCHAR(64) NOT NULL,
    map_name    VARCHAR(100) NOT NULL,
    description VARCHAR(300),
    items_json  JSONB       NOT NULL DEFAULT '{}'::jsonb,
    status      INTEGER     NOT NULL DEFAULT 1,
    create_time TIMESTAMP DEFAULT now(),
    update_time TIMESTAMP DEFAULT now(),
    create_by   BIGINT,
    update_by   BIGINT,
    deleted     INTEGER NOT NULL DEFAULT 0,
    version     INTEGER NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_sync_value_mapping
    ON sync_value_mapping (tenant_id, source_type, map_code) WHERE deleted = 0;
COMMENT ON TABLE sync_value_mapping IS '外链同步值字典：枚举/代码值与本地值的复用映射';

-- ── ④ 源字段目录 ─────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS sync_source_schema_field (
    id             BIGINT PRIMARY KEY,
    tenant_id      BIGINT      NOT NULL DEFAULT 0,
    source_type    VARCHAR(64) NOT NULL,
    bill_type      VARCHAR(64) NOT NULL,
    field_name     VARCHAR(100) NOT NULL,
    field_label    VARCHAR(100),
    data_type      VARCHAR(32),
    required       BOOLEAN     NOT NULL DEFAULT FALSE,
    sample_value   VARCHAR(500),
    source_version VARCHAR(64),
    discovered_at  TIMESTAMP DEFAULT now(),
    create_time    TIMESTAMP DEFAULT now(),
    update_time    TIMESTAMP DEFAULT now(),
    deleted        INTEGER NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_sync_source_schema_field
    ON sync_source_schema_field (tenant_id, source_type, bill_type, field_name) WHERE deleted = 0;
COMMENT ON TABLE sync_source_schema_field IS '外部系统字段目录，供映射页面选择与漂移对比';

-- ── ⑤ 旧映射表加列 ───────────────────────────────────────────────────────────
ALTER TABLE sync_field_mapping ADD COLUMN IF NOT EXISTS profile_id      BIGINT;
ALTER TABLE sync_field_mapping ADD COLUMN IF NOT EXISTS source_type     VARCHAR(64);
ALTER TABLE sync_field_mapping ADD COLUMN IF NOT EXISTS scope           VARCHAR(16) NOT NULL DEFAULT 'HEADER';
ALTER TABLE sync_field_mapping ADD COLUMN IF NOT EXISTS transform_config JSONB;
ALTER TABLE sync_field_mapping ADD COLUMN IF NOT EXISTS value_map_code  VARCHAR(64);
ALTER TABLE sync_field_mapping ADD COLUMN IF NOT EXISTS mapping_status  VARCHAR(16) NOT NULL DEFAULT 'PUBLISHED';
ALTER TABLE sync_field_mapping ADD COLUMN IF NOT EXISTS mapping_version INTEGER NOT NULL DEFAULT 1;

-- ── ⑥ 回填 source_type ───────────────────────────────────────────────────────
UPDATE sync_field_mapping m
SET source_type = COALESCE(
        (SELECT c.source_type FROM sync_data_source c WHERE c.id = m.source_config_id),
        'ql361')
WHERE m.source_type IS NULL;

-- ── ⑦ 建立平台默认方案 + 现有方案 ────────────────────────────────────────────
INSERT INTO sync_mapping_profile
    (id, tenant_id, source_type, profile_code, profile_name, description,
     current_version, status, is_default, published_at, create_time, update_time, deleted, version)
SELECT 950000000000000001, 0, 'ql361', 'default', '默认方案', '平台通用映射',
       1, 'PUBLISHED', TRUE, now(), now(), now(), 0, 0
WHERE NOT EXISTS (
    SELECT 1 FROM sync_mapping_profile
     WHERE tenant_id = 0 AND source_type = 'ql361' AND profile_code = 'default' AND deleted = 0
);

WITH keys AS (
    SELECT DISTINCT
           tenant_id,
           COALESCE(source_type, 'ql361') AS source_type,
           COALESCE(profile, 'default')   AS profile_code
      FROM sync_field_mapping
     WHERE deleted = 0
), numbered AS (
    SELECT *, row_number() OVER (ORDER BY tenant_id, source_type, profile_code) AS rn
      FROM keys
)
INSERT INTO sync_mapping_profile
    (id, tenant_id, source_type, profile_code, profile_name, description,
     current_version, status, is_default, published_at, create_time, update_time, deleted, version)
SELECT 950000000000010000 + rn,
       k.tenant_id, k.source_type, k.profile_code,
       CASE WHEN k.profile_code = 'default' THEN '默认方案' ELSE k.profile_code END,
       '迁移自 sync_field_mapping',
       1, 'PUBLISHED',
       (k.tenant_id = 0 AND k.profile_code = 'default'),
       now(), now(), now(), 0, 0
  FROM numbered k
 WHERE NOT EXISTS (
     SELECT 1 FROM sync_mapping_profile p
      WHERE p.tenant_id = k.tenant_id
        AND p.source_type = k.source_type
        AND p.profile_code = k.profile_code
        AND p.deleted = 0
 );

-- ── ⑧ 回填 profile_id / scope / transform_config / 发布状态 ──────────────────
UPDATE sync_field_mapping m
SET profile_id = p.id
  FROM sync_mapping_profile p
 WHERE m.deleted = 0
   AND p.deleted = 0
   AND p.tenant_id = m.tenant_id
   AND p.source_type = COALESCE(m.source_type, 'ql361')
   AND p.profile_code = COALESCE(m.profile, 'default')
   AND m.profile_id IS NULL;

UPDATE sync_field_mapping
   SET scope = CASE
       WHEN COALESCE(source_label, '') LIKE '明细.%' THEN 'DETAIL'
       ELSE 'HEADER'
   END
 WHERE scope IS NULL OR scope = '';

UPDATE sync_field_mapping
   SET transform_config = CASE
       WHEN transform_type = 'default' THEN jsonb_build_object('value', COALESCE(default_value, ''))
       WHEN transform_type = 'to_date' THEN jsonb_build_object('format', 'yyyy-MM-dd')
       WHEN transform_type = 'to_float' THEN jsonb_build_object('scale', 2)
       WHEN transform_type = 'to_str' THEN jsonb_build_object('trim', TRUE)
       ELSE '{}'::jsonb
   END
 WHERE transform_config IS NULL;

UPDATE sync_field_mapping SET mapping_status = 'PUBLISHED' WHERE mapping_status IS NULL;
UPDATE sync_field_mapping SET mapping_version = 1 WHERE mapping_version IS NULL;

-- ── ⑧.1 源字段目录：从已有映射反推（避免映射页「源字段」下拉为空）──────────
WITH fields AS (
    SELECT source_type,
           bill_type,
           source_field,
           MAX(source_label) AS source_label,
           BOOL_OR(COALESCE(required, FALSE)) AS required
      FROM sync_field_mapping
     WHERE deleted = 0
       AND source_config_id = 0
       AND COALESCE(source_field, '') <> ''
     GROUP BY source_type, bill_type, source_field
), numbered AS (
    SELECT *, row_number() OVER (ORDER BY source_type, bill_type, source_field) AS rn
      FROM fields
)
INSERT INTO sync_source_schema_field
    (id, tenant_id, source_type, bill_type, field_name, field_label,
     data_type, required, sample_value, source_version,
     discovered_at, create_time, update_time, deleted)
SELECT 970000000000000000 + rn,
       0, source_type, bill_type, source_field, source_label,
       NULL, required, NULL, 'seed-from-mapping',
       now(), now(), now(), 0
  FROM numbered
ON CONFLICT DO NOTHING;

-- ── ⑨ 初始版本快照 ───────────────────────────────────────────────────────────
INSERT INTO sync_mapping_revision
    (id, profile_id, version, snapshot, remark, published_at, published_by, create_time)
SELECT 950000000000000000 + row_number() OVER (ORDER BY p.id),
       p.id, p.current_version,
       COALESCE((SELECT jsonb_agg(to_jsonb(m))
                   FROM sync_field_mapping m
                  WHERE m.profile_id = p.id AND m.deleted = 0), '[]'::jsonb),
       '迁移初始版本', now(), 1, now()
  FROM sync_mapping_profile p
 WHERE p.deleted = 0
   AND NOT EXISTS (
       SELECT 1 FROM sync_mapping_revision r
        WHERE r.profile_id = p.id AND r.version = p.current_version
   );

-- ── ⑩ 索引 ───────────────────────────────────────────────────────────────────
CREATE INDEX IF NOT EXISTS idx_sync_mapping_lookup
    ON sync_field_mapping (profile_id, bill_type, mapping_status, scope, sort_order)
    WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_sync_value_mapping_lookup
    ON sync_value_mapping (tenant_id, source_type, map_code)
    WHERE deleted = 0;
CREATE INDEX IF NOT EXISTS idx_sync_schema_field_lookup
    ON sync_source_schema_field (tenant_id, source_type, bill_type)
    WHERE deleted = 0;

-- ── 自检 ─────────────────────────────────────────────────────────────────────
DO $$
DECLARE
    n int;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM sync_mapping_profile
                    WHERE tenant_id = 0 AND source_type = 'ql361'
                      AND profile_code = 'default' AND deleted = 0) THEN
        RAISE EXCEPTION '平台默认映射方案未创建';
    END IF;

    SELECT count(*) INTO n FROM sync_field_mapping
     WHERE deleted = 0 AND profile_id IS NULL;
    IF n > 0 THEN
        RAISE EXCEPTION '仍有 % 条字段映射未回填 profile_id', n;
    END IF;

    SELECT count(*) INTO n FROM sync_field_mapping
     WHERE deleted = 0 AND mapping_status = 'PUBLISHED';
    IF n = 0 THEN
        RAISE EXCEPTION '字段映射发布状态回填失败';
    END IF;
END $$;
