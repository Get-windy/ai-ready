-- 自然人锚点（身份与主体模型，docs/reports/身份与主体模型设计-20261121.md）
--
-- 【定位】iam_person 只回答「这是现实中同一个人」，不承载任何权限。
--   一个人可以同时是：A 租户的员工、B 租户商城的买家、C 租户往来单位的联系人。
--   权限仍然落在各自的 membership（sys_user_tenant / shop_user_tenant /
--   shop_user_party_link / biz_party_contact）上。
--
-- 【为什么没有 tenant_id】自然人跨租户存在。该表已加入 MyBatisPlusConfig 的租户忽略清单，
--   任何查询都不能假设插件会替你过滤。
--
-- 【回填口径】按规范化手机号（仅数字，7~20 位）建锚点：
--   · 只建锚点，**不合并账号**、不改登录凭据；
--   · 手机号未验证，phone_verified 一律 0；
--   · 同名不同手机号不会自动合并。
-- =============================================================

CREATE TABLE IF NOT EXISTS iam_person (
    id             BIGINT       NOT NULL,
    display_name   VARCHAR(200),
    phone          VARCHAR(32),
    phone_verified INTEGER      NOT NULL DEFAULT 0,
    id_card_no     VARCHAR(64),
    status         INTEGER      NOT NULL DEFAULT 0,
    remark         VARCHAR(500),
    deleted        INTEGER      NOT NULL DEFAULT 0,
    create_time    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_iam_person PRIMARY KEY (id)
);

COMMENT ON TABLE iam_person IS '自然人锚点：跨员工/买家/联系人的同一个人；不承载权限';
COMMENT ON COLUMN iam_person.phone IS '规范化手机号（仅数字）；弱匹配键，未验证';
COMMENT ON COLUMN iam_person.phone_verified IS '0 未验证 / 1 已验证';
COMMENT ON COLUMN iam_person.id_card_no IS '可选：仅允许存脱敏尾号或哈希，禁止明文';

CREATE UNIQUE INDEX IF NOT EXISTS uk_iam_person_phone
    ON iam_person (phone)
    WHERE phone IS NOT NULL AND deleted = 0;

-- 各域的关联列（只做加法，全部可空）
ALTER TABLE sys_user     ADD COLUMN IF NOT EXISTS person_id BIGINT;
ALTER TABLE shop_user    ADD COLUMN IF NOT EXISTS person_id BIGINT;
ALTER TABLE biz_contact  ADD COLUMN IF NOT EXISTS person_id BIGINT;
ALTER TABLE hr_employee  ADD COLUMN IF NOT EXISTS person_id BIGINT;
ALTER TABLE dms_rider    ADD COLUMN IF NOT EXISTS person_id BIGINT;

CREATE INDEX IF NOT EXISTS idx_sys_user_person     ON sys_user (person_id)    WHERE person_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_shop_user_person    ON shop_user (person_id)   WHERE person_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_biz_contact_person  ON biz_contact (person_id) WHERE person_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_hr_employee_person  ON hr_employee (person_id) WHERE person_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_dms_rider_person    ON dms_rider (person_id)   WHERE person_id IS NOT NULL;

-- ── 回填 1：按手机号建自然人 ──────────────────────────────────────────────
WITH phones AS (
    SELECT phone, MAX(name) AS name
    FROM (
        SELECT regexp_replace(u.phone, '[^0-9]', '', 'g') AS phone,
               COALESCE(NULLIF(u.real_name, ''), NULLIF(u.nickname, ''), u.username) AS name
        FROM sys_user u
        WHERE u.deleted = 0 AND u.phone IS NOT NULL AND btrim(u.phone) <> ''

        UNION ALL
        SELECT regexp_replace(s.phone, '[^0-9]', '', 'g'),
               COALESCE(NULLIF(s.contact_name, ''), NULLIF(s.nickname, ''), s.username)
        FROM shop_user s
        WHERE s.deleted = 0 AND s.phone IS NOT NULL AND btrim(s.phone) <> ''

        UNION ALL
        SELECT regexp_replace(c.mobile, '[^0-9]', '', 'g'), c.contact_name
        FROM biz_contact c
        WHERE c.deleted = 0 AND c.mobile IS NOT NULL AND btrim(c.mobile) <> ''

        UNION ALL
        SELECT regexp_replace(c.phone, '[^0-9]', '', 'g'), c.contact_name
        FROM biz_contact c
        WHERE c.deleted = 0 AND c.phone IS NOT NULL AND btrim(c.phone) <> ''

        UNION ALL
        SELECT regexp_replace(e.phone, '[^0-9]', '', 'g'), e.employee_name
        FROM hr_employee e
        WHERE e.deleted = 0 AND e.phone IS NOT NULL AND btrim(e.phone) <> ''

        UNION ALL
        SELECT regexp_replace(r.phone, '[^0-9]', '', 'g'), r.real_name
        FROM dms_rider r
        WHERE r.deleted = 0 AND r.phone IS NOT NULL AND btrim(r.phone) <> ''
    ) src
    WHERE length(phone) BETWEEN 7 AND 20
    GROUP BY phone
),
base AS (
    SELECT COALESCE(MAX(id), 0) AS max_id FROM iam_person
)
INSERT INTO iam_person (id, display_name, phone, phone_verified, status, deleted, create_time, update_time)
SELECT base.max_id + row_number() OVER (ORDER BY p.phone), p.name, p.phone, 0, 0, 0, now(), now()
FROM phones p CROSS JOIN base
WHERE NOT EXISTS (
    SELECT 1 FROM iam_person x WHERE x.phone = p.phone AND x.deleted = 0
);

-- ── 回填 2：各域挂到自然人 ────────────────────────────────────────────────

UPDATE sys_user u
SET person_id = p.id
FROM iam_person p
WHERE u.person_id IS NULL
  AND u.deleted = 0
  AND p.deleted = 0
  AND length(regexp_replace(COALESCE(u.phone, ''), '[^0-9]', '', 'g')) BETWEEN 7 AND 20
  AND p.phone = regexp_replace(u.phone, '[^0-9]', '', 'g');

UPDATE shop_user s
SET person_id = p.id
FROM iam_person p
WHERE s.person_id IS NULL
  AND s.deleted = 0
  AND p.deleted = 0
  AND length(regexp_replace(COALESCE(s.phone, ''), '[^0-9]', '', 'g')) BETWEEN 7 AND 20
  AND p.phone = regexp_replace(s.phone, '[^0-9]', '', 'g');

UPDATE biz_contact c
SET person_id = p.id
FROM iam_person p
WHERE c.person_id IS NULL
  AND c.deleted = 0
  AND p.deleted = 0
  AND length(regexp_replace(COALESCE(NULLIF(c.mobile, ''), NULLIF(c.phone, ''), ''), '[^0-9]', '', 'g')) BETWEEN 7 AND 20
  AND p.phone = regexp_replace(COALESCE(NULLIF(c.mobile, ''), NULLIF(c.phone, '')), '[^0-9]', '', 'g');

UPDATE hr_employee e
SET person_id = p.id
FROM iam_person p
WHERE e.person_id IS NULL
  AND e.deleted = 0
  AND p.deleted = 0
  AND length(regexp_replace(COALESCE(e.phone, ''), '[^0-9]', '', 'g')) BETWEEN 7 AND 20
  AND p.phone = regexp_replace(e.phone, '[^0-9]', '', 'g');

UPDATE dms_rider r
SET person_id = p.id
FROM iam_person p
WHERE r.person_id IS NULL
  AND r.deleted = 0
  AND p.deleted = 0
  AND length(regexp_replace(COALESCE(r.phone, ''), '[^0-9]', '', 'g')) BETWEEN 7 AND 20
  AND p.phone = regexp_replace(r.phone, '[^0-9]', '', 'g');
