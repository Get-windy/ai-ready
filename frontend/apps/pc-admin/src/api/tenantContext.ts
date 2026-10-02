import request, { type ApiResponse } from '@/utils/request'

/**
 * 平台超管的「租户上下文」（Act-as）接口。
 *
 * 背景（2026-10-02）：超管此前在租户隔离上被整体豁免，业务列表是所有租户混在一起的，
 * 既看不出某条数据属于哪个租户，也分不清「两个租户各有一条」和「同一条被写了两遍」。
 * 现在改为：超管必须先选定一个租户，之后的读写与该租户用户完全一致。
 */
export interface TenantContextState {
  /** 当前登录者是否平台超管（只有超管才需要选租户） */
  platformAdmin: boolean
  /** 已选定的活动租户；null = 尚未显式选定 */
  activeTenantId: number | null
  activeTenantName: string | null
  /** 实际生效的租户：未显式选定时等于会话租户 */
  effectiveTenantId: number | null
  effectiveTenantName: string | null
}

export const tenantContextApi = {
  /** 查询当前租户上下文 */
  get(): Promise<ApiResponse<TenantContextState>> {
    return request.get('/tenant-context')
  },

  /** 以指定租户身份查看 */
  switchTo(
    tenantId: number,
  ): Promise<ApiResponse<{ activeTenantId: number; activeTenantName: string }>> {
    return request.post('/tenant-context/switch', null, { params: { tenantId } })
  },

  /** 退出当前租户上下文 */
  exit(): Promise<ApiResponse<void>> {
    return request.post('/tenant-context/exit')
  },
}
