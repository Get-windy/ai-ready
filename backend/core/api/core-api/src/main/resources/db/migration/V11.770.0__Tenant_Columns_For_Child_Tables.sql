-- 两张子表补 tenant_id：它们此前无租户列，但都挂在租户级父表下。
-- 不补列的后果：租户插件会给 SELECT/INSERT 注入 tenant_id ⇒ SQL 报错；
-- 若简单登记为忽略表，又会出现「按父 id 跨租户读取/修改」的越权面。
-- 因此选择补列 + 从父表回填 + 建组合索引。

-- 1) 打印机组子表：父表 sys_print_printer_group.tenant_id
ALTER TABLE sys_print_printer_group_item
    ADD COLUMN IF NOT EXISTS tenant_id BIGINT;

UPDATE sys_print_printer_group_item i
SET tenant_id = COALESCE(p.tenant_id, 1)
FROM sys_print_printer_group p
WHERE i.group_id = p.group_id
  AND i.tenant_id IS NULL;

UPDATE sys_print_printer_group_item SET tenant_id = 1 WHERE tenant_id IS NULL;

ALTER TABLE sys_print_printer_group_item ALTER COLUMN tenant_id SET DEFAULT 1;

CREATE INDEX IF NOT EXISTS idx_print_printer_group_item_tenant
    ON sys_print_printer_group_item (tenant_id, group_id, deleted);

-- 2) 产品属性选项子表：父表 erp_product_attribute_def.tenant_id
ALTER TABLE erp_product_attribute_option
    ADD COLUMN IF NOT EXISTS tenant_id BIGINT;

UPDATE erp_product_attribute_option o
SET tenant_id = COALESCE(d.tenant_id, 1)
FROM erp_product_attribute_def d
WHERE o.attr_def_id = d.id
  AND o.tenant_id IS NULL;

UPDATE erp_product_attribute_option SET tenant_id = 1 WHERE tenant_id IS NULL;

ALTER TABLE erp_product_attribute_option ALTER COLUMN tenant_id SET DEFAULT 1;

CREATE INDEX IF NOT EXISTS idx_product_attribute_option_tenant
    ON erp_product_attribute_option (tenant_id, attr_def_id, deleted);
