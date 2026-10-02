# 变更说明（2026-10-02）：租户上下文改造（Act-as）+ 同步重复与发号缺陷修复

> 起因：用户报告「外链同步同步进来的资料，15095664266 租户和平台超管都能看到，疑似导入到了系统租户；
> 目前看到重复的有客户资料和销售出库单」。

## 一、结论：数据没有写错租户，重复是另外两个原因

数据核对（只读查库，`sync_history` / `sync_data_source` / `biz_party` / `erp_sale_outbound`）：

| 事实 | 数据 |
| --- | --- |
| 同步历史 235 条 | **全部** `tenant_id = 2104228493089542145`（用户自己的租户） |
| 同步配置 `sync_data_source` | 该租户行 `tenant_id = 2104228493089542145`，`source_type=ql361` |
| 客户 `biz_party` | 3675 条在该租户下 |
| `tenant_id=0/1` 里的数据 | 全是 E2E 测试/探针（"E2E复查"、"券金额探针"、"客户甲"）与 9-18 前的旧落 0 数据，与本次同步无关 |

**平台超管能看到，是因为他在租户拦截器上被「整体豁免」（查询不带 tenant_id）。** 那不是「数据写错了租户」，
而是「超管没有租户上下文」——列表里所有租户混在一起，既无法归因「这条属于谁」，也分不清
「两个租户各有一条」与「同一条被写了两遍」。本次把这个口径改成业界通行的控制平面做法。

真正的两个重复成因见下。

## 二、改动清单

### 1. 客户/供应商交叉建档（sync-engine）

`backend/sync-engine/adapters/targets/ai_ready/resolver.py`

- 原状：单据解析查档案时，名称回退查询把 `party_type/roles` 当过滤条件，导致**同名但另一身份**的单位查不到 →
  自动建档再建一条（`QL-` 哈希码）。实测同一单位出现「一条 CUSTOMER + 一条 SUPPLIER」共 **29 组**。
- 改法：新增 3b) 兜底 —— 按身份查不到时，**按名称不限身份**再查一次，命中就复用并把当前身份补进
  `roles`（逗号分隔多值，幂等）；只有确无同名才建档。
- 依据：同文件 `expense_partner` 本来就是这么做的（注释写着"否则会给同一个单位建出第二张档案"）；
  客户/供应商列表的查询口径是「本类型 ∪ **roles 中含该身份**」（`MdCustomerController` 的 `showAsRole`），
  所以补完 `roles` 后两个列表都看得到，而档案只有一条。

### 2. 出库单号撞号

- **兜底约束**：`V11.604.0__Unique_Sale_Outbound_No.sql` —— 清洗存量重复 + 建部分唯一索引
  `(tenant_id, outbound_no) WHERE deleted=0 AND outbound_no IS NOT NULL`。
- **发号器**：`SaleOutboundServiceImpl#generateOutboundNo` 原为「查当天最大号 +1」（无锁），并发下两个单据
  会拿到同一个号（实测 `XSCK202609300001` 落在两条不同客户、不同金额的单据上）。改走
  `BizNumberGeneratorService#nextCompactNumber("XSCK", tenantId)`（`selectForUpdate` 行锁 + 按日重置），
  格式保持不带连字符，与库中既有单号一致。
- **号段对齐**：`V11.605.0__Align_Xsck_Number_Sequence.sql` —— XSCK 号段模板虽早已存在但从未被消费
  （`current_seq=0`），直接启用会从 0001 重来撞上既有单号；本迁移把它对齐到「该租户当天已用的最大序号」。

### 3. 租户上下文改造：豁免 → Act-as 选定租户

- `MyBatisPlusConfig`：新增 `getActiveTenantId() / setActiveTenantId() / clearActiveTenantId()`；
  `getCurrentTenantIdValue()` 对**平台超管**改为「优先活动租户，未选定回退会话租户」——
  与旧口径的关键差别是**任何时刻都只有一个租户上下文**，不再有跨租户混合视图。
  （未选定时不返回 null，否则 `sys_user` 已不做租户忽略，超管登录后连自己的用户信息都查不到。）
- `AiReadyTenantLineInnerInterceptor`：删掉「超管整体豁免」分支；`processInsert` 对「已登录却无租户」
  改为 fail-closed **拒绝写入**并提示先切租户，避免再产生 tenant_id=0 的静默脏数据。
- `TenantContextController`（新增）：`GET /api/tenant-context`（当前上下文，含实际生效租户）、
  `POST /api/tenant-context/switch?tenantId=`（切换，仅平台超管）、`POST /api/tenant-context/exit`。
  切换与退出都带 `@OperLog` 审计 + 应用日志。
- 前端：新增 `components/TenantScopeBar`（挂在 `BasicLayout` 头部），超管可见「正在查看：XXX 租户」横幅 +
  租户下拉 + 退出；切换后整页 reload。文案走 i18n（`tenantScope.*`）。非超管不渲染。

## 三、数据清空与重新导入

- **备份**：`backups/devdb_premigrate_20261002_225839.dump`（56MB，校验通过）。
  还原：`pg_restore -h localhost -p 5432 -U devuser -d devdb --clean --if-exists <该文件>`
- **已清空**：全部租户的**业务数据** 206 张表 / 652803 行（单据、主数据、库存、凭证、同步明细与历史、统计指标）。
  清空明细见 `backups/purge-20261002.log`。
- **已保留**：`sys_*`（菜单/权限/角色/用户/租户/字典/配置）、`flyway_schema_history`、号段表
  `biz_number_sequence`、同步**配置** `sync_data_source` 与 `sync_field_mapping`，以及名字含
  config/dict/template/setting 的配置表。
- 重新导入前请：**重新构建并重启后端**（加载本次改动 + 自动执行 V11.604.0/V11.605.0 迁移）、
  重新构建前端；随后在「外链同步」页直接点同步即可（同步配置与字段映射都还在）。

## 四、遗留（2026-10-02 复核后订正）

- ~~`mvn test-compile` 失败在既存测试类（`SysRoleServiceTest`、`LogAuditIntegrationTest` 等缺 import）~~
  —— **订正：不成立**。复核时实跑 `mvn -o test-compile` = **BUILD SUCCESS**。
  `SysRoleServiceTest` 与 4 个 core-base 集成类（含 `LogAuditIntegrationTest`）早在第三批就已分类处置：
  前者补 `@Mock`（含 `sysUserRoleMapper` / `stpInterface`）修绿；后者是**有意**打的
  `@Tag("integration")` + 根 pom `<excludedGroups>integration</excludedGroups>` 显式排除
  （并非失败，且已修 H2 驱动与 `@MapperScan`）。core-base 实测 **121/0/0**。
  ⇒ 不要去"修"这些本来就没坏的东西；要让它们跑起来用 `-DexcludedGroups= -Dgroups=integration`。
- 前端 `vue-tsc` 的既存类型错误分布在 `src/views/*`（stocktake / voucher / wh 等），本次新增文件不在其中。

## 五、复核后的补充修复（2026-10-02 晚，独立复核发现）

复核（读码 + 查库 + 实跑编译）确认了本次改造的**方向与两处修法**（Act-as 存会话、
号段行锁 + 自愈 + 唯一约束兜底），同时发现三处需要补，已一并修掉：

1. **文档与代码不符：超管"未选租户"不是 fail-closed，而是回退会话租户。**
   `getCurrentTenantIdValue()` 对超管在"未选定活动租户"时**回退到会话租户**，
   而 `admin` 的 `sys_user.tenant_id = 1`（登录时写入 session）⇒ 拦截器注释与本文档
   原来写的"返回 null ⇒ 查不到 ⇒ 必须先选租户"**不成立**，实际是**静默按租户 1 读写**；
   `processInsert` 的"拒绝写入"守卫在那条路上**永不触发**。
   ⇒ 新增**表级守卫**（`isPlatformAdminWithoutSelectedTenant()` + 表是否在忽略清单 +
   **是否已显式盖章**）：超管未选定租户、且调用方没显式 `setTenantId` 时，
   **拒绝写业务表**并提示先切租户。平台表（`sys_*`）与"租户开通/部门角色复制/审批回调"
   这类显式盖章的路径不受影响（它们本来就自带 tenant_id 列，父类 `ignoreInsert` 本也跳过覆盖）。
   同时把该守卫的异常从 `IllegalStateException` 改成 `BusinessException.badRequest`（不再 500）。
2. **平台控制平面查询会被静默收敛到单租户。** `sys_tenant_module` / `sys_module` / `sys_role`
   都**不在** `IGNORE_TENANT_TABLES` 里。已确证并修：
   · `ModuleServiceImpl` 的"已授权租户数"（语义本身跨租户）⇒ 会被注入 `tenant_id=1`，
     退化成"我自己有没有开这个模块"；
   · `SetAppCenterController#modules()` / `openedModuleCount`：`requireTenantId()` 显式 eq
     + 注入 ⇒ 活动租户≠请求租户时恒空 ⇒ 显示"什么都没开通"。
   ⇒ 统一改走 mapper 上 `@InterceptorIgnore(tenantLine="true")` + 显式条件的方法
   （新增 `selectByTenantIdIgnoreTenant`、`selectGrantedModuleTenantPairsIgnoreTenant`；
   既有的 `selectValidByTenantId` / `selectInstalledModules` 已是这个范式，一并复用）。
3. **切换/退出租户上下文时不清缓存。** entitlement 与权限解析都按租户/按用户缓存
   （默认 30 秒 TTL + 显式 evict）⇒ 切了租户仍可能按上一个租户的判定走，
   症状是"时好时坏"。⇒ `switch` / `exit` 现在失效**旧、新两个租户**的模块缓存
   与当前用户的权限缓存，并把切换前后的租户一起写进日志。

另：`resolver.py` 的名称兜底（存在同名不同主体的误并风险）保留语义，
但每次"按名称复用并补身份"都记 `WARNING` 留痕，便于事后核对/回滚（`biz_party` 无税号列，
做不了强标识匹配 —— 若要做到"零误并"，需先给该表加强标识列，属另一件事）。
