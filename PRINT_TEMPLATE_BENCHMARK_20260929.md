# 打印模板功能现状与生产级对标（2026-09-29）

> 调研方式：代码库只读扫描 + 成熟 ERP/进销存系统方案对标。
> 关键结论：**功能骨架已在（模板表、拖拽设计器、双打印通道、数据装配 SPI），但渲染层停在「HTML 占位符」水平**——条码不编码、纸张不控幅、坐标无校准，这是用户感知「差别很大」的三个直接原因。

## 一、现状

**存储**
- 主表 `sys_print_template`，`template_json JSONB` 存结构化定义：`backend/erp/erp-printing/src/main/java/cn/aiedge/erp/printing/entity/v2/SysPrintTemplate.java:24`；DDL `backend/core/api/core-api/src/main/resources/db/migration/V1.4.0__Create_Print_Module_Tables.sql:17`
- 含 `page_code` / `tenant_id` / `status(DRAFT|PUBLISHED|DISABLED)` / `is_default` / `version`（`:12,:29-31`）；纸张 CHECK 仅 `A4/A5/CUSTOM`（`:41`）
- 另有一套旧表 `erp_print_template.content TEXT` 并存（`.../entity/PrintTemplate.java:27`）——存在双轨

**渲染**
- 纯字符串拼 HTML，**无任何 PDF 库**（`backend/erp/erp-printing/pom.xml`）
- 两条路径：v1 绝对坐标（`.../engine/FormatEngineImpl.java:148-195`）、v2 分区流式 sections（`:386`）
- v1 **不打 `@page`，纸宽硬编码 `190mm×277mm`**（`:179`）
- **条码/二维码只输出 `[条码]` 占位 div**（`:297-311`；`frontend/apps/print-client/src/main/services/formatEngine.ts:210-224` 同），全仓无 zxing
- 金额大写已有（`:887`）

**接口**
- `/api/v2/print/documents/{pageCode}/{id}/render`（`.../controller/v2/DocumentPrintController.java:80`）、`/format/render`（`FormatController.java:44`）
- 取数靠 17 个 `PrintDataProvider` 实现（`.../spi/PrintDataProvider.java`），覆盖销售/采购/配送/财务/预算等单据

**前端**
- 自研拖拽设计器 `frontend/apps/pc-admin/src/views/printing/designer/index.vue`（1476 行）；组件仅 label/field/table/barcode/qrcode/image/line
- **字段绑定是自由文本框**（`:420-424`），无字段选择器
- 打印 = iframe + `window.print`（`frontend/apps/pc-admin/src/components/PrintDialog/index.vue:544-567`）
- 批量 = 逐张渲染拼接后 print（`frontend/apps/pc-admin/src/utils/printDocuments.ts:59,71`）
- 远程打印走 Electron `webContents.print({silent:true})`、pageSize 默认 A4（`frontend/apps/print-client/src/main/services/printer.ts:133-167`）
- 菜单权限齐备（`V11.428.0...sql:183`、`V11.465.0__Seed_Print_Permissions.sql`）

**能力清单**

| 已有 | 缺失 |
| --- | --- |
| 拖拽设计器 | 真条码 / 二维码编码 |
| 模板 CRUD / 复制 / 发布 | 针式纸型与毫米级偏移校准 |
| 租户隔离 | 多联打印 |
| 金额大写 | 字段选择器（现靠手输字段名） |
| 按 pageCode 选模板 | 模板版本回滚 |
| 打印日志 | 条件模板路由 |
| 静默打印客户端 | 明细跨页分页（设计器不产出 sections） |
| 批量合并打印 | PDF 存档 |

## 二、差距（按用户可感知排序）

1. **条码/二维码打出来是虚线框**（`FormatEngineImpl.java:297-311`）——扫码枪扫不出，仓库一眼判定不可用。
2. **针式套打对不齐**——无 241mm 纸型、无 mm 级偏移校准、无「模板+打印机」绑定；v1 又不打 `@page`，位置随驱动漂移。
3. **明细超一页被截断**——设计器只产出 v1 坐标，服务端 v2 的 `rowsPerPage` / 承前过次 / 每页表头重印 / 合计全用不上。
4. **字段靠猜**——只能手输字段名，填错即空白。
5. **无多联、版本回滚、条件路由、批次汇总**（`printBehavior.ts` 自认 7 项配置中 2 项「未接线」）。

## 三、优化方案

**阶段 ① 最小可用**
- ✅ 引入 zxing（`BarcodeImageRenderer`），后端输出真实码图；前端 print-client 用 bwip-js 出同款 SVG
- ✅ v1 补 `@page size`，按模板纸型输出
- ✅ 模板级 `offsetX/offsetY`（mm）：后端渲染整体平移，模板管理页表单可配置
- ✅ 设计器字段改为可选下拉：新增 `GET /api/v2/print/documents/{pageCode}/fields`
  （`PrintDataProvider.sample()` 采样 → 只返回字段名与类型，**不带值**），
  设计器改用 `a-auto-complete`，既能选也能手输（兼容历史模板）
- ✅ 字段清单覆盖全部装配器：通用装配器按实体属性自动采样；16 个手写装配器逐个补齐
  （其中 3 个「委托型」页面直接委托被委托装配器，保证两个 pageCode 字段一致）
- ✅ 针式规格预设：模板管理页提供 241×140 / 241×93 / 241×279 一键填入（走 CUSTOM，不动纸型枚举）
- ✅ v1 明细表跨页改善：`thead` 每页重印、单行不被拦腰截断
- ✅ v2 流式区补 `barcode` / `qrcode` / `image`：原实现只有 label/field/pageNumber，
  分区模板（明细要分页的单据，如拣货单）会因此丢掉扫码能力；值不符合码制时退回文字，不让整页打不出来

**阶段 ② 完整方案**
- 设计器支持 v2 sections（分页、承前过次、每页表头小计）
- 补 241×140 / 241×93 针式规格
- 模板版本表 + 发布/回滚
- 条件模板路由（按金额 / 客户 / 仓库）
- 模板导入导出
- 服务端 openhtmltopdf 生成 PDF 存档
- 打印次数限制

## 四、需求清单（供勾选）

- **财务**：合计/小计/每页合计、多联一次打印、打印次数限制防重打、PDF 存档（金额大写已有）
- **仓库**：真条码/二维码、241mm 针式套打 + 偏移微调、拣货单按仓位排序、批量静默打印
- **销售**：客户联/存根联、按客户/金额条件选模板、公章/电子签章、价格隐藏控制
- **管理者**：模板版本与回滚、模板导入导出复用、打印日志与次数报表、按角色/仓库分配模板
