-- 回款单补业务员归属（2026-11-20）
--
-- 【背景】erp_receipt 45095 行全部 create_by=租户管理员、sales_person_id 为空。
--   销售角色（无 doc:view-others）按 create_by 过滤时看不到自己的回款；
--   有跟单员角色（doc:view-others）的账号则看到全租户。
--
-- 【口径】回款归属优先取销售订单的业务员；订单没有业务员时，
--   取客户档案的负责人（hr_employee）绑定的系统账号 sys_user.id。
--   仍无法判定的保持 NULL（由财务/管理员处理），不硬塞。

UPDATE erp_receipt r
SET sales_person_id = o.salesman_id,
    update_time = now()
FROM erp_sale_order o
WHERE r.order_id = o.id
  AND r.sales_person_id IS NULL
  AND o.salesman_id IS NOT NULL;

UPDATE erp_receipt r
SET sales_person_id = e.user_id,
    update_time = now()
FROM biz_party p
JOIN hr_employee e
  ON e.id = p.default_handler_id
 AND e.tenant_id = p.tenant_id
 AND e.deleted = 0
WHERE r.customer_id = p.id
  AND r.sales_person_id IS NULL
  AND e.user_id IS NOT NULL;

DO $$
DECLARE
    total_count BIGINT;
    with_sales BIGINT;
BEGIN
    SELECT count(*) INTO total_count FROM erp_receipt WHERE deleted = 0;
    SELECT count(*) INTO with_sales FROM erp_receipt WHERE deleted = 0 AND sales_person_id IS NOT NULL;
    RAISE NOTICE 'V11.704.0: 回款单 % 行，已补业务员归属 % 行', total_count, with_sales;
END $$;
