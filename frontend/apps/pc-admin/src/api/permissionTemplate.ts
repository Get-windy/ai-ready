import request, { type ApiResponse } from '@/utils/request'

/**
 * 岗位权限模板（`sys_permission_template`）
 *
 * 用途：新建/已有角色「先套岗位模板、再微调」，这是成熟 ERP（Odoo Groups、金蝶/用友预置角色）
 * 降低权限配置复杂度的主手段。后端控制器
 * `cn.aiedge.base.controller.PermissionTemplateController`（前缀 `/api/permission-template`）早就齐了，
 * 前端此前**零接入**（2026-10-12 才接上）。
 *
 * 系统预置的 6 个岗位模板由迁移 `V11.630.0__Seed_Position_Permission_Templates.sql` 落库：
 * 店长（管理员）/ 业务员 / 仓管 / 采购 / 财务 / 客服。
 */
export interface PermissionTemplateItem {
  /** 模板 id（雪花量级，按字符串透传，禁止 Number()） */
  id: string | number
  templateName: string
  templateCode: string
  description?: string
  /** 1-系统默认 2-自定义 */
  templateType?: number
  /** 0-启用 1-禁用 */
  status?: number
  /**
   * 权限 id 数组。
   * 后端实体上是 `JacksonTypeHandler`（且 `@TableName(autoResultMap = true)`），
   * 所以正常返回的是**数组**；理论失败时可能是字符串，故这里两者都容错。
   */
  permissionConfig?: Array<string | number> | string | null
}

export const permissionTemplateApi = {
  /**
   * 系统预置模板（后端条件：`template_type = 1 AND status = 0`）。
   *
   * `sys_permission_template` 在 MyBatisPlusConfig 的租户忽略清单里（「权限模板系统级」），
   * 所以租户会话能读到 tenant_id=1 的这套系统模板。
   */
  systemTemplates(): Promise<ApiResponse<PermissionTemplateItem[]>> {
    return request.get('/permission-template/system-templates')
  },

  /**
   * 把模板套用到角色。
   *
   * ⚠️ **覆盖式语义**：后端 `applyTemplateToRole` 调的是
   * `SysRoleServiceImpl#assignPermissions`，它是「先删光该角色已有 `sys_role_permission`、
   * 再按模板重建」——**不是增量叠加**。调用方必须先让用户确认。
   *
   * 后端用 `@RequestParam`，故参数走 query string（与 `roleInheritanceApi.set` 同口径）。
   */
  applyToRole(templateId: string | number, roleId: string | number): Promise<ApiResponse<void>> {
    return request.post(
      `/permission-template/apply-to-role?templateId=${encodeURIComponent(String(templateId))}`
      + `&roleId=${encodeURIComponent(String(roleId))}`,
    )
  },
}

export default permissionTemplateApi
