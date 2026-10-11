-- ============================================================================
-- V4.0.0__Create_Stock_Module_Tables.sql
-- 库存管理扩展模块：成本调价、报溢/报损、组装/拆分、BOM
-- ============================================================================

-- ── 1. 成本调价单 ─────────────────────────────────────────
CREATE TABLE IF NOT EXISTS erp_stock_cost_adjust (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    adjust_no VARCHAR(64) NOT NULL,
    adjust_type SMALLINT NOT NULL DEFAULT 1,
    adjust_date DATE NOT NULL,
    warehouse_id BIGINT,
    warehouse_name VARCHAR(100),
    total_adjust_amount DECIMAL(18,2) DEFAULT 0,
    total_items INT DEFAULT 0,
    reason_type VARCHAR(32),
    reason_desc VARCHAR(500),
    status SMALLINT NOT NULL DEFAULT 0,
    applicant_id BIGINT,
    applicant_name VARCHAR(50),
    apply_time TIMESTAMP,
    approved_by BIGINT,
    approved_time TIMESTAMP,
    approved_note VARCHAR(200),
    executed_by BIGINT,
    executed_time TIMESTAMP,
    remark VARCHAR(500),
    deleted SMALLINT DEFAULT 0,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    create_by BIGINT,
    update_by BIGINT,
    version_no INT DEFAULT 0
);
COMMENT ON TABLE erp_stock_cost_adjust IS '成本调价单';
CREATE INDEX IF NOT EXISTS erp_stock_cost_adjust__idx_tenant_status ON erp_stock_cost_adjust (tenant_id, status);
CREATE INDEX IF NOT EXISTS erp_stock_cost_adjust__idx_adjust_no ON erp_stock_cost_adjust (adjust_no);
COMMENT ON COLUMN erp_stock_cost_adjust.id IS '主键';
COMMENT ON COLUMN erp_stock_cost_adjust.tenant_id IS '租户ID';
COMMENT ON COLUMN erp_stock_cost_adjust.adjust_no IS '调价单号';
COMMENT ON COLUMN erp_stock_cost_adjust.adjust_type IS '调价类型 1-移动加权 2-全月平均 3-个别计价';
COMMENT ON COLUMN erp_stock_cost_adjust.adjust_date IS '调价日期';
COMMENT ON COLUMN erp_stock_cost_adjust.warehouse_id IS '仓库ID';
COMMENT ON COLUMN erp_stock_cost_adjust.warehouse_name IS '仓库名称';
COMMENT ON COLUMN erp_stock_cost_adjust.total_adjust_amount IS '调价总金额';
COMMENT ON COLUMN erp_stock_cost_adjust.total_items IS '调价商品数';
COMMENT ON COLUMN erp_stock_cost_adjust.reason_type IS '调价原因类型: market/supplier/exchange/other';
COMMENT ON COLUMN erp_stock_cost_adjust.reason_desc IS '调价原因说明';
COMMENT ON COLUMN erp_stock_cost_adjust.status IS '状态 0-草稿 1-待审批 2-已审批 3-已执行 4-已拒绝 5-已取消';
COMMENT ON COLUMN erp_stock_cost_adjust.applicant_id IS '申请人ID';
COMMENT ON COLUMN erp_stock_cost_adjust.applicant_name IS '申请人';
COMMENT ON COLUMN erp_stock_cost_adjust.apply_time IS '申请时间';
COMMENT ON COLUMN erp_stock_cost_adjust.approved_by IS '审批人ID';
COMMENT ON COLUMN erp_stock_cost_adjust.approved_time IS '审批时间';
COMMENT ON COLUMN erp_stock_cost_adjust.approved_note IS '审批意见';
COMMENT ON COLUMN erp_stock_cost_adjust.executed_by IS '执行人ID';
COMMENT ON COLUMN erp_stock_cost_adjust.executed_time IS '执行时间';
COMMENT ON COLUMN erp_stock_cost_adjust.remark IS '备注';
COMMENT ON COLUMN erp_stock_cost_adjust.deleted IS '逻辑删除';
COMMENT ON COLUMN erp_stock_cost_adjust.create_time IS '创建时间';
COMMENT ON COLUMN erp_stock_cost_adjust.update_time IS '更新时间';
COMMENT ON COLUMN erp_stock_cost_adjust.create_by IS '创建人';
COMMENT ON COLUMN erp_stock_cost_adjust.update_by IS '更新人';
COMMENT ON COLUMN erp_stock_cost_adjust.version_no IS '乐观锁';

CREATE TABLE IF NOT EXISTS erp_stock_cost_adjust_item (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    adjust_id BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    product_code VARCHAR(64),
    product_name VARCHAR(200),
    product_spec VARCHAR(100),
    product_unit VARCHAR(20),
    warehouse_id BIGINT,
    batch_no VARCHAR(64),
    current_quantity DECIMAL(18,4) DEFAULT 0,
    old_cost DECIMAL(18,2) DEFAULT 0,
    new_cost DECIMAL(18,2) DEFAULT 0,
    diff_amount DECIMAL(18,2) DEFAULT 0,
    remark VARCHAR(200),
    deleted SMALLINT DEFAULT 0,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE erp_stock_cost_adjust_item IS '成本调价明细';
CREATE INDEX IF NOT EXISTS erp_stock_cost_adjust_item__idx_adjust_id ON erp_stock_cost_adjust_item (adjust_id);
CREATE INDEX IF NOT EXISTS erp_stock_cost_adjust_item__idx_product ON erp_stock_cost_adjust_item (product_id);
COMMENT ON COLUMN erp_stock_cost_adjust_item.id IS '主键';
COMMENT ON COLUMN erp_stock_cost_adjust_item.tenant_id IS '租户ID';
COMMENT ON COLUMN erp_stock_cost_adjust_item.adjust_id IS '调价单ID';
COMMENT ON COLUMN erp_stock_cost_adjust_item.product_id IS '产品ID';
COMMENT ON COLUMN erp_stock_cost_adjust_item.product_code IS '产品编码';
COMMENT ON COLUMN erp_stock_cost_adjust_item.product_name IS '产品名称';
COMMENT ON COLUMN erp_stock_cost_adjust_item.product_spec IS '规格';
COMMENT ON COLUMN erp_stock_cost_adjust_item.product_unit IS '单位';
COMMENT ON COLUMN erp_stock_cost_adjust_item.warehouse_id IS '仓库ID';
COMMENT ON COLUMN erp_stock_cost_adjust_item.batch_no IS '批次号';
COMMENT ON COLUMN erp_stock_cost_adjust_item.current_quantity IS '当前库存数量';
COMMENT ON COLUMN erp_stock_cost_adjust_item.old_cost IS '调前成本价';
COMMENT ON COLUMN erp_stock_cost_adjust_item.new_cost IS '调后成本价';
COMMENT ON COLUMN erp_stock_cost_adjust_item.diff_amount IS '调价差额 = (new_cost - old_cost) * quantity';
COMMENT ON COLUMN erp_stock_cost_adjust_item.remark IS '备注';

-- ── 2. 报溢单 ────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS erp_stock_overflow (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    overflow_no VARCHAR(64) NOT NULL,
    overflow_date DATE NOT NULL,
    warehouse_id BIGINT NOT NULL,
    warehouse_name VARCHAR(100),
    location_id BIGINT,
    location_code VARCHAR(64),
    total_quantity DECIMAL(18,4) DEFAULT 0,
    total_amount DECIMAL(18,2) DEFAULT 0,
    total_items INT DEFAULT 0,
    source_type VARCHAR(32),
    status SMALLINT NOT NULL DEFAULT 0,
    applicant_id BIGINT,
    applicant_name VARCHAR(50),
    apply_time TIMESTAMP,
    approved_by BIGINT,
    approved_time TIMESTAMP,
    approved_note VARCHAR(200),
    executed_by BIGINT,
    executed_time TIMESTAMP,
    remark VARCHAR(500),
    deleted SMALLINT DEFAULT 0,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    create_by BIGINT,
    update_by BIGINT
);
COMMENT ON TABLE erp_stock_overflow IS '报溢单';
CREATE INDEX IF NOT EXISTS erp_stock_overflow__idx_tenant_status ON erp_stock_overflow (tenant_id, status);
CREATE INDEX IF NOT EXISTS erp_stock_overflow__idx_overflow_no ON erp_stock_overflow (overflow_no);
COMMENT ON COLUMN erp_stock_overflow.id IS '主键';
COMMENT ON COLUMN erp_stock_overflow.tenant_id IS '租户ID';
COMMENT ON COLUMN erp_stock_overflow.overflow_no IS '报溢单号';
COMMENT ON COLUMN erp_stock_overflow.overflow_date IS '报溢日期';
COMMENT ON COLUMN erp_stock_overflow.warehouse_id IS '仓库ID';
COMMENT ON COLUMN erp_stock_overflow.warehouse_name IS '仓库名称';
COMMENT ON COLUMN erp_stock_overflow.location_id IS '货位ID';
COMMENT ON COLUMN erp_stock_overflow.location_code IS '货位编码';
COMMENT ON COLUMN erp_stock_overflow.total_quantity IS '报溢总数量';
COMMENT ON COLUMN erp_stock_overflow.total_amount IS '报溢总金额';
COMMENT ON COLUMN erp_stock_overflow.total_items IS '报溢商品数';
COMMENT ON COLUMN erp_stock_overflow.source_type IS '来源类型: check_discover/discover/other';
COMMENT ON COLUMN erp_stock_overflow.status IS '状态 0-草稿 1-待审批 2-已审核 3-已入库 4-已拒绝 5-已取消';
COMMENT ON COLUMN erp_stock_overflow.applicant_id IS '申请人ID';
COMMENT ON COLUMN erp_stock_overflow.applicant_name IS '申请人';
COMMENT ON COLUMN erp_stock_overflow.apply_time IS '申请时间';
COMMENT ON COLUMN erp_stock_overflow.approved_by IS '审批人ID';
COMMENT ON COLUMN erp_stock_overflow.approved_time IS '审批时间';
COMMENT ON COLUMN erp_stock_overflow.approved_note IS '审批意见';
COMMENT ON COLUMN erp_stock_overflow.executed_by IS '执行人ID';
COMMENT ON COLUMN erp_stock_overflow.executed_time IS '执行时间(入库时间)';
COMMENT ON COLUMN erp_stock_overflow.remark IS '备注';

CREATE TABLE IF NOT EXISTS erp_stock_overflow_item (
    id BIGINT NOT NULL PRIMARY KEY,
    overflow_id BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    product_code VARCHAR(64),
    product_name VARCHAR(200),
    product_spec VARCHAR(100),
    product_unit VARCHAR(20),
    quantity DECIMAL(18,4) NOT NULL DEFAULT 0,
    unit_cost DECIMAL(18,2) DEFAULT 0,
    amount DECIMAL(18,2) DEFAULT 0,
    batch_no VARCHAR(64),
    production_date DATE,
    remark VARCHAR(200),
    deleted SMALLINT DEFAULT 0,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE erp_stock_overflow_item IS '报溢明细';
CREATE INDEX IF NOT EXISTS erp_stock_overflow_item__idx_overflow_id ON erp_stock_overflow_item (overflow_id);
CREATE INDEX IF NOT EXISTS erp_stock_overflow_item__idx_product ON erp_stock_overflow_item (product_id);
COMMENT ON COLUMN erp_stock_overflow_item.id IS '主键';
COMMENT ON COLUMN erp_stock_overflow_item.overflow_id IS '报溢单ID';
COMMENT ON COLUMN erp_stock_overflow_item.product_id IS '产品ID';
COMMENT ON COLUMN erp_stock_overflow_item.product_code IS '产品编码';
COMMENT ON COLUMN erp_stock_overflow_item.product_name IS '产品名称';
COMMENT ON COLUMN erp_stock_overflow_item.product_spec IS '规格';
COMMENT ON COLUMN erp_stock_overflow_item.product_unit IS '单位';
COMMENT ON COLUMN erp_stock_overflow_item.quantity IS '报溢数量';
COMMENT ON COLUMN erp_stock_overflow_item.unit_cost IS '入库单价';
COMMENT ON COLUMN erp_stock_overflow_item.amount IS '金额';
COMMENT ON COLUMN erp_stock_overflow_item.batch_no IS '批次号';
COMMENT ON COLUMN erp_stock_overflow_item.production_date IS '生产日期';
COMMENT ON COLUMN erp_stock_overflow_item.remark IS '备注';

-- ── 3. 报损单 ────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS erp_stock_damage (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    damage_no VARCHAR(64) NOT NULL,
    damage_date DATE NOT NULL,
    warehouse_id BIGINT NOT NULL,
    warehouse_name VARCHAR(100),
    location_id BIGINT,
    location_code VARCHAR(64),
    total_quantity DECIMAL(18,4) DEFAULT 0,
    total_amount DECIMAL(18,2) DEFAULT 0,
    total_items INT DEFAULT 0,
    damage_cause SMALLINT NOT NULL DEFAULT 1,
    status SMALLINT NOT NULL DEFAULT 0,
    applicant_id BIGINT,
    applicant_name VARCHAR(50),
    apply_time TIMESTAMP,
    approved_by BIGINT,
    approved_time TIMESTAMP,
    approved_note VARCHAR(200),
    executed_by BIGINT,
    executed_time TIMESTAMP,
    remark VARCHAR(500),
    deleted SMALLINT DEFAULT 0,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    create_by BIGINT,
    update_by BIGINT
);
COMMENT ON TABLE erp_stock_damage IS '报损单';
CREATE INDEX IF NOT EXISTS erp_stock_damage__idx_tenant_status ON erp_stock_damage (tenant_id, status);
CREATE INDEX IF NOT EXISTS erp_stock_damage__idx_damage_no ON erp_stock_damage (damage_no);
COMMENT ON COLUMN erp_stock_damage.id IS '主键';
COMMENT ON COLUMN erp_stock_damage.tenant_id IS '租户ID';
COMMENT ON COLUMN erp_stock_damage.damage_no IS '报损单号';
COMMENT ON COLUMN erp_stock_damage.damage_date IS '报损日期';
COMMENT ON COLUMN erp_stock_damage.warehouse_id IS '仓库ID';
COMMENT ON COLUMN erp_stock_damage.warehouse_name IS '仓库名称';
COMMENT ON COLUMN erp_stock_damage.location_id IS '货位ID';
COMMENT ON COLUMN erp_stock_damage.location_code IS '货位编码';
COMMENT ON COLUMN erp_stock_damage.total_quantity IS '报损总数量';
COMMENT ON COLUMN erp_stock_damage.total_amount IS '报损总金额';
COMMENT ON COLUMN erp_stock_damage.total_items IS '报损商品数';
COMMENT ON COLUMN erp_stock_damage.damage_cause IS '报损原因 1-自然损耗 2-人为损坏 3-过期 4-质量异常 5-其他';
COMMENT ON COLUMN erp_stock_damage.status IS '状态 0-草稿 1-待审批 2-已审核 3-已出库 4-已拒绝 5-已取消';
COMMENT ON COLUMN erp_stock_damage.applicant_id IS '申请人ID';
COMMENT ON COLUMN erp_stock_damage.applicant_name IS '申请人';
COMMENT ON COLUMN erp_stock_damage.apply_time IS '申请时间';
COMMENT ON COLUMN erp_stock_damage.approved_by IS '审批人ID';
COMMENT ON COLUMN erp_stock_damage.approved_time IS '审批时间';
COMMENT ON COLUMN erp_stock_damage.approved_note IS '审批意见';
COMMENT ON COLUMN erp_stock_damage.executed_by IS '执行人ID';
COMMENT ON COLUMN erp_stock_damage.executed_time IS '执行时间(出库时间)';
COMMENT ON COLUMN erp_stock_damage.remark IS '备注';

CREATE TABLE IF NOT EXISTS erp_stock_damage_item (
    id BIGINT NOT NULL PRIMARY KEY,
    damage_id BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    product_code VARCHAR(64),
    product_name VARCHAR(200),
    product_spec VARCHAR(100),
    product_unit VARCHAR(20),
    quantity DECIMAL(18,4) NOT NULL DEFAULT 0,
    unit_cost DECIMAL(18,2) DEFAULT 0,
    amount DECIMAL(18,2) DEFAULT 0,
    batch_no VARCHAR(64),
    production_date DATE,
    remark VARCHAR(200),
    deleted SMALLINT DEFAULT 0,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE erp_stock_damage_item IS '报损明细';
CREATE INDEX IF NOT EXISTS erp_stock_damage_item__idx_damage_id ON erp_stock_damage_item (damage_id);
CREATE INDEX IF NOT EXISTS erp_stock_damage_item__idx_product ON erp_stock_damage_item (product_id);
COMMENT ON COLUMN erp_stock_damage_item.id IS '主键';
COMMENT ON COLUMN erp_stock_damage_item.damage_id IS '报损单ID';
COMMENT ON COLUMN erp_stock_damage_item.product_id IS '产品ID';
COMMENT ON COLUMN erp_stock_damage_item.product_code IS '产品编码';
COMMENT ON COLUMN erp_stock_damage_item.product_name IS '产品名称';
COMMENT ON COLUMN erp_stock_damage_item.product_spec IS '规格';
COMMENT ON COLUMN erp_stock_damage_item.product_unit IS '单位';
COMMENT ON COLUMN erp_stock_damage_item.quantity IS '报损数量';
COMMENT ON COLUMN erp_stock_damage_item.unit_cost IS '出库单价';
COMMENT ON COLUMN erp_stock_damage_item.amount IS '金额';
COMMENT ON COLUMN erp_stock_damage_item.batch_no IS '批次号';
COMMENT ON COLUMN erp_stock_damage_item.production_date IS '生产日期';
COMMENT ON COLUMN erp_stock_damage_item.remark IS '备注';

-- ── 4. BOM 物料清单 ──────────────────────────────────────
CREATE TABLE IF NOT EXISTS erp_stock_bom (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    bom_no VARCHAR(64) NOT NULL,
    bom_name VARCHAR(200),
    product_id BIGINT NOT NULL,
    product_code VARCHAR(64),
    product_name VARCHAR(200),
    product_spec VARCHAR(100),
    product_unit VARCHAR(20),
    output_quantity DECIMAL(18,4) DEFAULT 1,
    total_cost DECIMAL(18,2) DEFAULT 0,
    bom_type SMALLINT DEFAULT 1,
    status SMALLINT DEFAULT 1,
    effective_date DATE,
    expire_date DATE,
    remark VARCHAR(500),
    deleted SMALLINT DEFAULT 0,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    create_by BIGINT,
    update_by BIGINT
);
COMMENT ON TABLE erp_stock_bom IS 'BOM物料清单';
CREATE INDEX IF NOT EXISTS erp_stock_bom__idx_tenant ON erp_stock_bom (tenant_id);
CREATE INDEX IF NOT EXISTS erp_stock_bom__idx_product ON erp_stock_bom (product_id);
CREATE INDEX IF NOT EXISTS erp_stock_bom__idx_bom_no ON erp_stock_bom (bom_no);
COMMENT ON COLUMN erp_stock_bom.id IS '主键';
COMMENT ON COLUMN erp_stock_bom.tenant_id IS '租户ID';
COMMENT ON COLUMN erp_stock_bom.bom_no IS 'BOM编号';
COMMENT ON COLUMN erp_stock_bom.bom_name IS 'BOM名称';
COMMENT ON COLUMN erp_stock_bom.product_id IS '成品产品ID';
COMMENT ON COLUMN erp_stock_bom.product_code IS '成品编码';
COMMENT ON COLUMN erp_stock_bom.product_name IS '成品名称';
COMMENT ON COLUMN erp_stock_bom.product_spec IS '成品规格';
COMMENT ON COLUMN erp_stock_bom.product_unit IS '成品单位';
COMMENT ON COLUMN erp_stock_bom.output_quantity IS '产出数量(成品数量)';
COMMENT ON COLUMN erp_stock_bom.total_cost IS 'BOM总成本';
COMMENT ON COLUMN erp_stock_bom.bom_type IS '类型 1-组装BOM 2-拆分BOM 3-通用';
COMMENT ON COLUMN erp_stock_bom.status IS '状态 0-停用 1-启用';
COMMENT ON COLUMN erp_stock_bom.effective_date IS '生效日期';
COMMENT ON COLUMN erp_stock_bom.expire_date IS '失效日期';
COMMENT ON COLUMN erp_stock_bom.remark IS '备注';

CREATE TABLE IF NOT EXISTS erp_stock_bom_item (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    bom_id BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    product_code VARCHAR(64),
    product_name VARCHAR(200),
    product_spec VARCHAR(100),
    product_unit VARCHAR(20),
    quantity DECIMAL(18,4) NOT NULL DEFAULT 1,
    unit_cost DECIMAL(18,2) DEFAULT 0,
    cost DECIMAL(18,2) DEFAULT 0,
    wastage_rate DECIMAL(10,6) DEFAULT 0,
    remark VARCHAR(200),
    deleted SMALLINT DEFAULT 0,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE erp_stock_bom_item IS 'BOM物料清单明细';
CREATE INDEX IF NOT EXISTS erp_stock_bom_item__idx_bom_id ON erp_stock_bom_item (bom_id);
CREATE INDEX IF NOT EXISTS erp_stock_bom_item__idx_product ON erp_stock_bom_item (product_id);
COMMENT ON COLUMN erp_stock_bom_item.id IS '主键';
COMMENT ON COLUMN erp_stock_bom_item.tenant_id IS '租户ID';
COMMENT ON COLUMN erp_stock_bom_item.bom_id IS 'BOM ID';
COMMENT ON COLUMN erp_stock_bom_item.product_id IS '子件产品ID';
COMMENT ON COLUMN erp_stock_bom_item.product_code IS '子件编码';
COMMENT ON COLUMN erp_stock_bom_item.product_name IS '子件名称';
COMMENT ON COLUMN erp_stock_bom_item.product_spec IS '子件规格';
COMMENT ON COLUMN erp_stock_bom_item.product_unit IS '子件单位';
COMMENT ON COLUMN erp_stock_bom_item.quantity IS '子件用量';
COMMENT ON COLUMN erp_stock_bom_item.unit_cost IS '子件单价';
COMMENT ON COLUMN erp_stock_bom_item.cost IS '子件成本 = quantity * unit_cost';
COMMENT ON COLUMN erp_stock_bom_item.wastage_rate IS '损耗率';
COMMENT ON COLUMN erp_stock_bom_item.remark IS '备注';

-- ── 5. 组装单 ─────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS erp_stock_assemble (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    assemble_no VARCHAR(64) NOT NULL,
    assemble_date DATE NOT NULL,
    warehouse_id BIGINT NOT NULL,
    warehouse_name VARCHAR(100),
    in_warehouse_id BIGINT,
    in_warehouse_name VARCHAR(100),
    out_warehouse_id BIGINT,
    out_warehouse_name VARCHAR(100),
    handler_name VARCHAR(50),
    produce_unit VARCHAR(100),
    print_count INT DEFAULT 0,
    print_records VARCHAR(500),
    bom_id BIGINT,
    bom_no VARCHAR(64),
    bom_name VARCHAR(200),
    product_id BIGINT NOT NULL,
    product_code VARCHAR(64),
    product_name VARCHAR(200),
    product_spec VARCHAR(100),
    product_unit VARCHAR(20),
    assemble_quantity DECIMAL(18,4) NOT NULL DEFAULT 1,
    sub_total_cost DECIMAL(18,2) DEFAULT 0,
    assemble_fee DECIMAL(18,2) DEFAULT 0,
    total_cost DECIMAL(18,2) DEFAULT 0,
    output_quantity DECIMAL(18,4) DEFAULT 0,
    total_items INT DEFAULT 0,
    status SMALLINT NOT NULL DEFAULT 0,
    applicant_id BIGINT,
    applicant_name VARCHAR(50),
    apply_time TIMESTAMP,
    approved_by BIGINT,
    approved_time TIMESTAMP,
    approved_note VARCHAR(200),
    executed_by BIGINT,
    executed_time TIMESTAMP,
    remark VARCHAR(500),
    deleted SMALLINT DEFAULT 0,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    create_by BIGINT,
    update_by BIGINT
);
COMMENT ON TABLE erp_stock_assemble IS '组装单';
CREATE INDEX IF NOT EXISTS erp_stock_assemble__idx_tenant ON erp_stock_assemble (tenant_id);
CREATE INDEX IF NOT EXISTS erp_stock_assemble__idx_assemble_no ON erp_stock_assemble (assemble_no);
COMMENT ON COLUMN erp_stock_assemble.id IS '主键';
COMMENT ON COLUMN erp_stock_assemble.tenant_id IS '租户ID';
COMMENT ON COLUMN erp_stock_assemble.assemble_no IS '组装单号';
COMMENT ON COLUMN erp_stock_assemble.assemble_date IS '组装日期';
COMMENT ON COLUMN erp_stock_assemble.warehouse_id IS '仓库ID';
COMMENT ON COLUMN erp_stock_assemble.warehouse_name IS '仓库名称';
COMMENT ON COLUMN erp_stock_assemble.in_warehouse_id IS '成品入库仓库ID';
COMMENT ON COLUMN erp_stock_assemble.in_warehouse_name IS '成品入库仓库名称';
COMMENT ON COLUMN erp_stock_assemble.out_warehouse_id IS '原料出库仓库ID';
COMMENT ON COLUMN erp_stock_assemble.out_warehouse_name IS '原料出库仓库名称';
COMMENT ON COLUMN erp_stock_assemble.handler_name IS '经手人';
COMMENT ON COLUMN erp_stock_assemble.produce_unit IS '生产单位';
COMMENT ON COLUMN erp_stock_assemble.print_count IS '打印次数';
COMMENT ON COLUMN erp_stock_assemble.print_records IS '打印记录';
COMMENT ON COLUMN erp_stock_assemble.bom_id IS 'BOM ID';
COMMENT ON COLUMN erp_stock_assemble.bom_no IS 'BOM编号';
COMMENT ON COLUMN erp_stock_assemble.bom_name IS 'BOM名称';
COMMENT ON COLUMN erp_stock_assemble.product_id IS '成品产品ID';
COMMENT ON COLUMN erp_stock_assemble.product_code IS '成品编码';
COMMENT ON COLUMN erp_stock_assemble.product_name IS '成品名称';
COMMENT ON COLUMN erp_stock_assemble.product_spec IS '成品规格';
COMMENT ON COLUMN erp_stock_assemble.product_unit IS '成品单位';
COMMENT ON COLUMN erp_stock_assemble.assemble_quantity IS '组装数量';
COMMENT ON COLUMN erp_stock_assemble.sub_total_cost IS '子件总成本';
COMMENT ON COLUMN erp_stock_assemble.assemble_fee IS '组装费用';
COMMENT ON COLUMN erp_stock_assemble.total_cost IS '总成本 = sub_total_cost + assemble_fee';
COMMENT ON COLUMN erp_stock_assemble.output_quantity IS '产出数量';
COMMENT ON COLUMN erp_stock_assemble.total_items IS '子件数量';
COMMENT ON COLUMN erp_stock_assemble.status IS '状态 0-草稿 1-待审批 2-已审核 3-已完成 4-已拒绝 5-已取消';
COMMENT ON COLUMN erp_stock_assemble.executed_time IS '执行时间(子件出库+成品入库)';

CREATE TABLE IF NOT EXISTS erp_stock_assemble_item (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    assemble_id BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    product_code VARCHAR(64),
    product_name VARCHAR(200),
    product_spec VARCHAR(100),
    product_unit VARCHAR(20),
    quantity DECIMAL(18,4) NOT NULL DEFAULT 1,
    unit_cost DECIMAL(18,2) DEFAULT 0,
    cost DECIMAL(18,2) DEFAULT 0,
    remark VARCHAR(200),
    deleted SMALLINT DEFAULT 0,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE erp_stock_assemble_item IS '组装单明细(子件)';
CREATE INDEX IF NOT EXISTS erp_stock_assemble_item__idx_assemble_id ON erp_stock_assemble_item (assemble_id);
CREATE INDEX IF NOT EXISTS erp_stock_assemble_item__idx_product ON erp_stock_assemble_item (product_id);
COMMENT ON COLUMN erp_stock_assemble_item.id IS '主键';
COMMENT ON COLUMN erp_stock_assemble_item.tenant_id IS '租户ID';
COMMENT ON COLUMN erp_stock_assemble_item.assemble_id IS '组装单ID';
COMMENT ON COLUMN erp_stock_assemble_item.product_id IS '子件产品ID';
COMMENT ON COLUMN erp_stock_assemble_item.product_code IS '子件编码';
COMMENT ON COLUMN erp_stock_assemble_item.product_name IS '子件名称';
COMMENT ON COLUMN erp_stock_assemble_item.product_spec IS '子件规格';
COMMENT ON COLUMN erp_stock_assemble_item.product_unit IS '子件单位';
COMMENT ON COLUMN erp_stock_assemble_item.quantity IS '子件数量(按BOM计算)';
COMMENT ON COLUMN erp_stock_assemble_item.unit_cost IS '子件单价(实际出库成本)';
COMMENT ON COLUMN erp_stock_assemble_item.cost IS '子件成本 = quantity * unit_cost';

-- ── 6. 拆分单 ─────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS erp_stock_split (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    split_no VARCHAR(64) NOT NULL,
    split_date DATE NOT NULL,
    warehouse_id BIGINT NOT NULL,
    warehouse_name VARCHAR(100),
    in_warehouse_id BIGINT,
    in_warehouse_name VARCHAR(100),
    out_warehouse_id BIGINT,
    out_warehouse_name VARCHAR(100),
    handler_name VARCHAR(50),
    print_count INT DEFAULT 0,
    print_records VARCHAR(500),
    bom_id BIGINT,
    bom_no VARCHAR(64),
    bom_name VARCHAR(200),
    product_id BIGINT NOT NULL,
    product_code VARCHAR(64),
    product_name VARCHAR(200),
    product_spec VARCHAR(100),
    product_unit VARCHAR(20),
    split_quantity DECIMAL(18,4) NOT NULL DEFAULT 1,
    output_total_cost DECIMAL(18,2) DEFAULT 0,
    sub_total_cost DECIMAL(18,2) DEFAULT 0,
    total_items INT DEFAULT 0,
    status SMALLINT NOT NULL DEFAULT 0,
    applicant_id BIGINT,
    applicant_name VARCHAR(50),
    apply_time TIMESTAMP,
    approved_by BIGINT,
    approved_time TIMESTAMP,
    approved_note VARCHAR(200),
    executed_by BIGINT,
    executed_time TIMESTAMP,
    remark VARCHAR(500),
    deleted SMALLINT DEFAULT 0,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    create_by BIGINT,
    update_by BIGINT
);
COMMENT ON TABLE erp_stock_split IS '拆分单';
CREATE INDEX IF NOT EXISTS erp_stock_split__idx_tenant ON erp_stock_split (tenant_id);
CREATE INDEX IF NOT EXISTS erp_stock_split__idx_split_no ON erp_stock_split (split_no);
COMMENT ON COLUMN erp_stock_split.id IS '主键';
COMMENT ON COLUMN erp_stock_split.tenant_id IS '租户ID';
COMMENT ON COLUMN erp_stock_split.split_no IS '拆分单号';
COMMENT ON COLUMN erp_stock_split.split_date IS '拆分日期';
COMMENT ON COLUMN erp_stock_split.warehouse_id IS '仓库ID';
COMMENT ON COLUMN erp_stock_split.warehouse_name IS '仓库名称';
COMMENT ON COLUMN erp_stock_split.in_warehouse_id IS '原料入库仓库ID';
COMMENT ON COLUMN erp_stock_split.in_warehouse_name IS '原料入库仓库名称';
COMMENT ON COLUMN erp_stock_split.out_warehouse_id IS '成品出库仓库ID';
COMMENT ON COLUMN erp_stock_split.out_warehouse_name IS '成品出库仓库名称';
COMMENT ON COLUMN erp_stock_split.handler_name IS '经手人';
COMMENT ON COLUMN erp_stock_split.print_count IS '打印次数';
COMMENT ON COLUMN erp_stock_split.print_records IS '打印记录';
COMMENT ON COLUMN erp_stock_split.bom_id IS 'BOM ID';
COMMENT ON COLUMN erp_stock_split.bom_no IS 'BOM编号';
COMMENT ON COLUMN erp_stock_split.bom_name IS 'BOM名称';
COMMENT ON COLUMN erp_stock_split.product_id IS '成品产品ID(被拆分)';
COMMENT ON COLUMN erp_stock_split.product_code IS '成品编码';
COMMENT ON COLUMN erp_stock_split.product_name IS '成品名称';
COMMENT ON COLUMN erp_stock_split.product_spec IS '成品规格';
COMMENT ON COLUMN erp_stock_split.product_unit IS '成品单位';
COMMENT ON COLUMN erp_stock_split.split_quantity IS '拆分数量';
COMMENT ON COLUMN erp_stock_split.output_total_cost IS '成品出库总成本';
COMMENT ON COLUMN erp_stock_split.sub_total_cost IS '子件入库总成本';
COMMENT ON COLUMN erp_stock_split.total_items IS '子件数量';
COMMENT ON COLUMN erp_stock_split.status IS '状态 0-草稿 1-待审批 2-已审核 3-已完成 4-已拒绝 5-已取消';

CREATE TABLE IF NOT EXISTS erp_stock_split_item (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    split_id BIGINT NOT NULL,
    product_id BIGINT NOT NULL,
    product_code VARCHAR(64),
    product_name VARCHAR(200),
    product_spec VARCHAR(100),
    product_unit VARCHAR(20),
    quantity DECIMAL(18,4) NOT NULL DEFAULT 1,
    unit_cost DECIMAL(18,2) DEFAULT 0,
    cost DECIMAL(18,2) DEFAULT 0,
    allocation_ratio DECIMAL(10,6) DEFAULT 0,
    remark VARCHAR(200),
    deleted SMALLINT DEFAULT 0,
    create_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE erp_stock_split_item IS '拆分单明细(子件)';
CREATE INDEX IF NOT EXISTS erp_stock_split_item__idx_split_id ON erp_stock_split_item (split_id);
CREATE INDEX IF NOT EXISTS erp_stock_split_item__idx_product ON erp_stock_split_item (product_id);
COMMENT ON COLUMN erp_stock_split_item.id IS '主键';
COMMENT ON COLUMN erp_stock_split_item.tenant_id IS '租户ID';
COMMENT ON COLUMN erp_stock_split_item.split_id IS '拆分单ID';
COMMENT ON COLUMN erp_stock_split_item.product_id IS '子件产品ID';
COMMENT ON COLUMN erp_stock_split_item.product_code IS '子件编码';
COMMENT ON COLUMN erp_stock_split_item.product_name IS '子件名称';
COMMENT ON COLUMN erp_stock_split_item.product_spec IS '子件规格';
COMMENT ON COLUMN erp_stock_split_item.product_unit IS '子件单位';
COMMENT ON COLUMN erp_stock_split_item.quantity IS '子件数量';
COMMENT ON COLUMN erp_stock_split_item.unit_cost IS '子件入库单价(分摊成本)';
COMMENT ON COLUMN erp_stock_split_item.cost IS '子件成本 = quantity * unit_cost';
COMMENT ON COLUMN erp_stock_split_item.allocation_ratio IS '分摊比例';
