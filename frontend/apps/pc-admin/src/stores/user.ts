import { defineStore } from 'pinia'
import { userApi, type UserInfo, type LoginForm, type LoginResponse } from '@/api/user'
import { menuApi, type MenuInfo } from '@/api/menu'
import { tenantModuleApi } from '@/api/tenantModule'
import { getSseClient, destroySseClient } from '@/utils/sseClient'

/** 超级管理员角色编码列表（与后端 system.super-admin.role-codes 配置保持一致） */
const SUPER_ADMIN_ROLES = ['SUPER_ADMIN', 'admin', 'super_admin']

interface UserState {
  token: string
  userId: number
  tenantId: number
  tenantName: string
  userTenants: { id: number; tenantName: string; tenantCode: string; status: number }[]
  userInfo: UserInfo | null
  permissions: string[]
  roles: string[]
  menus: MenuInfo[]
  billTypes: string[]
  validModuleCodes: string[]
  /**
   * 是否已尝试加载过模块授权数据。
   * 用来区分「尚未加载 / 加载失败」与「确实一个模块都没授权」——
   * 前者不该放行（fail-closed 前必须先能区分），后者本就该拒绝。见 hasValidModule 注释。
   */
  moduleCodesLoaded: boolean
}

export const useUserStore = defineStore('user', {
  state: (): UserState => ({
    token: localStorage.getItem('token') || '',
    userId: 0,
    tenantId: Number(localStorage.getItem('tenantId')) || 1,
    tenantName: localStorage.getItem('tenantName') || '',
    userTenants: JSON.parse(localStorage.getItem('userTenants') || '[]'),
    userInfo: null,
    permissions: [],
    roles: [],
    menus: [],
    billTypes: [],
    validModuleCodes: [],
    // 注意：该字段刻意**不持久化**（见 persist.paths）——每次会话都要重新确认模块授权
    moduleCodesLoaded: false
  }),

  getters: {
    isLoggedIn: (state) => !!state.token,
    username: (state) => state.userInfo?.username || '',
    nickname: (state) => state.userInfo?.nickname || '',
    userType: (state) => state.userInfo?.userType || 2,
    avatar: (state) => state.userInfo?.avatar || '',
    isSystemUser: (state) => (state.userInfo?.userType ?? 2) === 0,
    isEnterpriseAdmin: (state) => (state.userInfo?.userType ?? 2) <= 1
  },

  actions: {
    /** 清除本地缓存的陈旧会话数据，强制下次从后端重新获取 */
    clearStaleSessionData() {
      this.userInfo = null
      this.permissions = []
      this.roles = []
      this.menus = []
    },

    /**
     * 建立 SSE 通知连接，监听服务端推送的缓存失效事件
     */
    connectSse() {
      const token = this.token || localStorage.getItem('token')
      if (!token) return
      const sse = getSseClient()
      sse.on('cache-invalidate', () => {
        console.info('[SSE] 收到缓存失效通知，重新加载权限数据...')
        if (this.userInfo) {
          this.getUserInfo()
        }
      })
      sse.on('permission-change', (data: any) => {
        console.info('[SSE] 收到权限变更通知，清除菜单缓存并重新加载权限...')
        // 清除菜单本地缓存
        this.clearMenuCache()
        if (this.userInfo) {
          this.getUserInfo()
        }
      })
      sse.connect(token)
    },

    /** 断开 SSE 连接（登出时调用） */
    disconnectSse() {
      destroySseClient()
    },

    /**
     * 登录第一步：只校验身份（用户名 + 密码 + 验证码）。
     *
     * 返回 `needSelectTenant: true` 表示该账号关联多个企业，此时**尚未签发 token**，
     * 需由登录页弹出企业选择框，再用 `selectTenant` 完成登录。
     * 企业在候选列表里的顺序即推荐顺序（上次登录的排第一）。
     */
    async login(loginForm: LoginForm) {
      // 登录前先清除旧的登录状态，避免残留token干扰
      this.clearLoginState()

      const res = await userApi.login(loginForm) as any
      if (res?.needSelectTenant) {
        return {
          needSelectTenant: true,
          selectToken: res.selectToken as string,
          tenants: res.tenants || [],
          lastLoginTenantId: res.lastLoginTenantId as number | undefined
        }
      }
      this.applyLoginResult(res)
      return { needSelectTenant: false }
    },

    /** 手机号验证码登录（同样支持单/多企业分流） */
    async loginBySms(form: { phone: string; smsCode: string }) {
      this.clearLoginState()

      const res = await userApi.loginBySms(form) as any
      if (res?.needSelectTenant) {
        return {
          needSelectTenant: true,
          selectToken: res.selectToken as string,
          tenants: res.tenants || [],
          lastLoginTenantId: res.lastLoginTenantId as number | undefined
        }
      }
      this.applyLoginResult(res)
      return { needSelectTenant: false }
    },

    /** 登录第二步：选定企业后完成登录（会话随之绑定到该企业） */
    async selectTenant(selectToken: string, tenantId: number) {
      const res = await userApi.selectTenant({ selectToken, tenantId }) as any
      this.applyLoginResult(res)
    },

    /** 登录成功后落地状态（token / 当前企业 / 企业候选列表） */
    applyLoginResult(res: any) {
      this.token = res.token
      this.userId = res.userId || 0
      this.tenantId = res.tenantId
      this.tenantName = res.tenantName || ''
      this.userTenants = res.tenants || []
      // 立即同步存储（localStorage.setItem 是同步操作）
      localStorage.setItem('token', res.token)
      localStorage.setItem('tenantId', String(res.tenantId))
      localStorage.setItem('tenantName', res.tenantName || '')
      localStorage.setItem('userTenants', JSON.stringify(res.tenants || []))
      // ⚠️ 2026-10-03 补：**登录成功也要清菜单缓存**。
      // 菜单树在 localStorage 按 `menu_cache_<userId>_<tenantId>_<clientType>` 缓存 30 分钟，
      // 而 clearMenuCache 原先只在 logout 里调 ⇒ "重新登录"不会刷新菜单：
      // 平台刚给租户开了模块，用户重登后侧栏仍是旧菜单（实测反馈：「还是看不见外链同步」）。
      this.clearMenuCache()
      console.info('[登录] Token已存储:', String(res.token).substring(0, 8) + '...')
      // 登录成功后建立 SSE 通知连接
      this.connectSse()
    },

    /** 清空登录态（登录前 / 登出时） */
    clearLoginState() {
      this.token = ''
      this.userId = 0
      // 登出后不保留「租户 1」假上下文：0 会让 X-Tenant-Id 不再发送，
      // 避免未登录请求被误当成平台租户的请求。
      this.tenantId = 0
      this.tenantName = ''
      this.userTenants = []
      localStorage.removeItem('token')
      localStorage.removeItem('tenantId')
      localStorage.removeItem('tenantName')
      localStorage.removeItem('userTenants')
    },

    async getUserInfo() {
      try {
        const res = await userApi.getUserInfo() as any
        if (res) {
          this.userInfo = res
          this.userId = res.userId
          this.permissions = res.permissions || []
          this.roles = res.roles || []
          this.billTypes = (res as Record<string, any>).billTypes || []
        }
        // 菜单由 loadDynamicRoutes() 负责加载，避免重复赋值导致 a-menu 重渲染崩溃

        // 加载当前租户的有效模块编码（用于路由守卫模块校验）
        // ⚠️ 必须 await：不等待的话路由守卫会在数据到位前就执行模块校验，
        //    而 hasValidModule 现在是 fail-closed，会误把正常页面判成无权访问。
        await this.loadValidModuleCodes()

        // 建立 SSE 通知连接（页面刷新后重新连接）
        this.connectSse()
      } catch (error) {
        console.error('获取用户信息失败:', error)
        this.logout()
      }
    },

    async loadValidModuleCodes() {
      try {
        // 传字符串（接口已改为字符串口径，见 api/tenantModule.ts）：雪花 ID 用 Number 会丢精度。
        // ⚠️ 本 store 的 `tenantId: number` 仍是遗留口径（user.ts:34 的 Number(localStorage...)）——
        //    对**普通账号**无影响（后端 getValidModuleCodes 一律用会话租户覆盖传入值），
        //    但对可指定任意租户的平台账号有偏差，已登记待整改（见 PERMISSION_MODEL_RESEARCH §7.6）。
        const res: any = await tenantModuleApi.getValidModuleCodes(String(this.tenantId || 1))
        // ⚠️ 响应拦截器**已解包**（utils/request.ts 的成功分支返回的正是 `data` 本身），
        //    所以这里的 res 就是模块码数组。原先写的 `res.data` 恒为 undefined
        //    ⇒ validModuleCodes 恒为空 ⇒ hasValidModule 对**一切**模块判 false（fail-closed）
        //    ⇒ 所有「能匹配到模块」的路由一律 403。
        //    典型症状：销售订单**列表能进、详情/修改打不开** ——
        //    因为列表路径 `sales/order/index` 在 MODULE_ROUTE_MAP 里匹配不上而被跳过校验，
        //    详情 `sale/order/:id` 能匹配到 'sale' ⇒ 走进校验 ⇒ 模块集为空 ⇒ 拒。
        //    这里对两种形状都兼容，避免以后形状再变时又静默失效。
        this.validModuleCodes = Array.isArray(res) ? res : (res?.data || [])
      } catch {
        this.validModuleCodes = []
      } finally {
        // 无论成功失败都标记「已尝试」——hasValidModule 据此区分
        // 「尚未加载」（拒绝）与「已加载但确实没授权」（也拒绝，但语义不同）。
        this.moduleCodesLoaded = true
      }
    },

    async logout() {
      try {
        await userApi.logout()
      } catch {
        // 后端不可用（重启中 502）时登出接口必然失败：本地状态仍要清干净，
        // 更不能把异常抛回路由守卫造成 Unhandled Promise。
      } finally {
        this.token = ''
        this.userId = 0
        this.tenantId = 0
        this.tenantName = ''
        this.userTenants = []
        this.userInfo = null
        this.permissions = []
        this.roles = []
        this.billTypes = []
        this.validModuleCodes = []
        this.moduleCodesLoaded = false
        this.menus = []
        localStorage.removeItem('token')
        localStorage.removeItem('tenantId')
        localStorage.removeItem('tenantName')
        localStorage.removeItem('userTenants')
        // 清除菜单缓存
        this.clearMenuCache()
        // 断开 SSE 通知连接
        this.disconnectSse()
      }
    },

    /** 清除菜单数据缓存 */
    clearMenuCache() {
      const keysToRemove: string[] = []
      for (let i = 0; i < localStorage.length; i++) {
        const key = localStorage.key(i)
        if (key && (key.startsWith('menu_cache_') || key.startsWith('menu_cache_expiry_'))) {
          keysToRemove.push(key)
        }
      }
      keysToRemove.forEach(key => localStorage.removeItem(key))
    },

    hasPermission(permission: string): boolean {
      return this.permissions.includes(permission) || this.permissions.includes('*')
    },

    hasRole(role: string): boolean {
      return this.roles.includes(role) || this.roles.some(r => SUPER_ADMIN_ROLES.includes(r))
    },

    hasAnyPermission(permissions: string[]): boolean {
      return permissions.some(p => this.hasPermission(p))
    },

    hasAllPermissions(permissions: string[]): boolean {
      return permissions.every(p => this.hasPermission(p))
    },

    hasAnyRole(roles: string[]): boolean {
      return roles.some(r => this.hasRole(r))
    },

    /**
     * 检查路由对应的模块是否对当前租户有效
     * @param routePath 路由路径（如 "sale/order"）
     * @returns true=模块有效或无需校验
     */
    hasValidModule(moduleCode: string): boolean {
      // 系统用户不限制模块
      if (this.isSystemUser) return true

      // 不受模块授权管辖的路径（getRouteModule 返回 undefined）不会走到这里；
      // 走到这里的都是已登记在 MODULE_ROUTE_MAP 里的模块码。
      if (!moduleCode) return true

      // ⚠️ 模块授权数据尚未就绪（首次进入的竞态、或接口失败）→ **拒绝**，不静默放行。
      //    旧实现是 `length === 0 → return true`（fail-open），与后端语义相反：
      //    TenantModuleService.hasModuleAccess 是 `validCodes.isEmpty() → false`（fail-closed）。
      //    两边语义不一致时，前端成了唯一的宽松方——「接口挂了 = 全模块解锁」。
      if (!this.moduleCodesLoaded) return false

      // 精确匹配
      if (this.validModuleCodes.includes(moduleCode)) return true

      // 前缀匹配（如 "sale:order" 匹配 "sale"）
      let prefix = moduleCode
      while (prefix.includes(':')) {
        prefix = prefix.substring(0, prefix.lastIndexOf(':'))
        if (this.validModuleCodes.includes(prefix)) return true
      }

      return false
    }
  },

  persist: {
    key: 'user-store',
    storage: localStorage,
    // 只持久化凭据和租户信息，不持久化用户数据和权限
    // userInfo/permissions/roles/menus 每次页面加载从后端重新获取
    paths: ['token', 'userId', 'tenantId', 'tenantName', 'userTenants']
  }
})