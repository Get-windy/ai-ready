-- 往来单位联系人对齐 biz_contact（身份与主体模型 阶段 2）
--
-- 【背景】biz_party_contact 已有 contact_id 列但从未启用，biz_contact 为 0 行；
--   同一联系人出现在多个往来单位下时是彼此独立的记录，无法归到同一个自然人。
--
-- 【口径】
--   · 只按「租户 + 规范化手机号」去重建 biz_contact；
--   · 没有有效手机号的 35 条联系人**不猜**（同名不等于同一人），contact_id 留空；
--   · 不删除、不改写 biz_party_contact 的业务字段，只补 contact_id。
-- =============================================================

-- ── 1) 建 biz_contact（按租户+手机号去重） ──────────────────────────────
WITH src AS (
    SELECT bc.tenant_id,
           regexp_replace(COALESCE(NULLIF(bc.mobile, ''), NULLIF(bc.phone, '')), '[^0-9]', '', 'g') AS phone,
           bc.contact_name,
           bc.gender,
           bc.email,
           bc.wechat,
           bc.qq,
           bc.remark
    FROM biz_party_contact bc
    WHERE bc.deleted = 0
      AND bc.contact_id IS NULL
),
valid AS (
    SELECT * FROM src WHERE length(phone) BETWEEN 7 AND 20
),
dedup AS (
    SELECT DISTINCT ON (tenant_id, phone) *
    FROM valid
    ORDER BY tenant_id, phone, contact_name
),
base AS (
    SELECT COALESCE(MAX(id), 0) AS max_id FROM biz_contact
)
INSERT INTO biz_contact (id, tenant_id, contact_name, gender, mobile, email, wechat, qq,
                         remark, status, deleted, create_time, update_time)
SELECT base.max_id + row_number() OVER (ORDER BY d.tenant_id, d.phone),
       d.tenant_id, d.contact_name, d.gender, d.phone, d.email, d.wechat, d.qq,
       d.remark, 1, 0, now(), now()
FROM dedup d CROSS JOIN base
WHERE NOT EXISTS (
    SELECT 1 FROM biz_contact c
    WHERE c.deleted = 0
      AND c.tenant_id = d.tenant_id
      AND regexp_replace(COALESCE(c.mobile, ''), '[^0-9]', '', 'g') = d.phone
);

-- ── 1b) 新联系人里出现的手机号，补建自然人（V11.710 建表时 biz_contact 还是空表） ──
WITH phones AS (
    SELECT regexp_replace(COALESCE(c.mobile, ''), '[^0-9]', '', 'g') AS phone,
           MAX(c.contact_name) AS name
    FROM biz_contact c
    WHERE c.deleted = 0
      AND c.person_id IS NULL
      AND length(regexp_replace(COALESCE(c.mobile, ''), '[^0-9]', '', 'g')) BETWEEN 7 AND 20
    GROUP BY 1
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

-- ── 2) 联系人挂到统一联系人实体 ──────────────────────────────────────────
UPDATE biz_party_contact bc
SET contact_id = c.id
FROM biz_contact c
WHERE bc.contact_id IS NULL
  AND bc.deleted = 0
  AND c.deleted = 0
  AND c.tenant_id = bc.tenant_id
  AND length(regexp_replace(COALESCE(NULLIF(bc.mobile, ''), NULLIF(bc.phone, ''), ''), '[^0-9]', '', 'g')) BETWEEN 7 AND 20
  AND regexp_replace(COALESCE(NULLIF(bc.mobile, ''), NULLIF(bc.phone, '')), '[^0-9]', '', 'g')
      = regexp_replace(COALESCE(c.mobile, ''), '[^0-9]', '', 'g');

-- ── 3) 新联系人实体挂自然人 ──────────────────────────────────────────────
UPDATE biz_contact c
SET person_id = p.id
FROM iam_person p
WHERE c.person_id IS NULL
  AND c.deleted = 0
  AND p.deleted = 0
  AND length(regexp_replace(COALESCE(c.mobile, ''), '[^0-9]', '', 'g')) BETWEEN 7 AND 20
  AND p.phone = regexp_replace(COALESCE(c.mobile, ''), '[^0-9]', '', 'g');
