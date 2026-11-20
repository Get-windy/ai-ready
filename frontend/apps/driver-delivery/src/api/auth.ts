/**
 * 司机端认证 API —— **复用管理端统一账号体系**（`/api/auth/*`）。
 *
 * <p>⚠️ 2026-09-27 修正：此前 `api/index.ts` 的 `auth.login` 打的是
 * `POST /api/v1/delivery/auth/login` —— **该前缀下后端没有任何控制器**
 * （全仓仅测试用例里出现过这个字符串）⇒ 司机端登录恒 404，整端进不去。
 * 同时它自带一套 axios 实例（`baseURL=/api/v1/delivery`），与
 * `utils/request.ts`（`baseURL=/api`）并存，是 `order/map/user` 三组死契约的根源。</p>
 *
 * <p>口径：司机就是租户内的员工，与管理端共用 Sa-Token 会话，**不另立账号体系**；
 * 登录后由 {@link getMyRider} 判定其是否已绑定配送员档案。</p>
 */
import request from '@/utils/request'

export interface LoginPayload {
  username: string
  password: string
  /** 可选：单租户账号不需要；多租户账号请先在 PC 端选择企业 */
  tenantName?: string
  captcha: string
  captchaKey: string
}

export interface CaptchaResult {
  uuid: string
  /** base64 图片（data:image/png;base64,...） */
  img: string
}

export interface LoginResult {
  token?: string
  accessToken?: string
  [key: string]: unknown
}

export const authApi = {
  /** 图形验证码（登录前必取：后端校验 captcha + captchaKey） */
  captcha: () => request.get<CaptchaResult>('/auth/captcha'),

  /** 统一登录（与 pc-admin 同一接口、同一账号体系） */
  login: (data: LoginPayload) => request.post<LoginResult>('/auth/login', data),

  /** 当前登录人信息（角色、权限码、tenantId） */
  userinfo: () => request.get<Record<string, unknown>>('/auth/userinfo'),

  logout: () => request.post('/auth/logout'),

  /**
   * 当前登录人对应的配送员档案（`GET /api/dms/verification/me/rider`）。
   *
   * <p>后端按登录用户 id 反查 `dms_rider.user_id`；**未绑定配送员时返回空**
   * ⇒ 登录页据此拒绝非配送员进入，避免进来后处处空态。</p>
   */
  getMyRider: () => request.get<Record<string, unknown> | null>('/dms/verification/me/rider'),
}

export default authApi
