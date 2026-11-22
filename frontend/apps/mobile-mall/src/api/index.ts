import axios from 'axios'
import { useUserStore } from '@/stores/user'
import { currentShopTenantId } from '@/utils/shop'

// ── 数据接口定义 ──
export interface BannerItem {
  id?: string | number
  imageUrl?: string
  title?: string
  linkUrl?: string
  sortOrder?: number
  status?: number
}

export interface CategoryItem {
  id: string | number
  name?: string
  icon?: string
}

/**
 * 商品 DTO（对齐后端 ProductListDTO / ProductDetailDTO）。
 *
 * 2026-11-20：原类型混用了 name/price/originalPrice/stock/skus，
 * 与后端真实字段（productName/salePrice/marketPrice/imageUrl/stockQuantity）对不上，
 * 商品详情整屏空。这里同时保留两套字段名以便渐进迁移，但页面必须优先读真实字段。
 * 注意：后端 ProductDetailDTO **没有 skus**（SKU 能力未落地），页面不得再显示 SKU 选择。
 */
export interface ProductItem {
  /** 视图主键（v_mall_product.id）——用于详情路由 /products/{id} */
  id: string | number
  /** 商品编码（业务主键）——加购与下单必须用它 */
  productId?: string
  productName?: string
  imageUrl?: string
  salePrice?: number | null
  marketPrice?: number | null
  stockQuantity?: number
  salesCount?: number
  categoryId?: string
  categoryName?: string
  industryCategory?: string
  specification?: string
  unitName?: string
  productTag?: string
  description?: string
  minOrderQuantity?: number
  productType?: string
  /** 详情页附加（后端 images 目前恒为空数组） */
  images?: string[]
  specs?: string[]
  /** 兼容旧字段（不要再依赖） */
  name?: string
  price?: number
  originalPrice?: number
  image?: string
  detailImages?: string[]
  stock?: number
  status?: string
  isHot?: boolean
  isNew?: boolean
  isPromotion?: boolean
}

export interface SkuItem {
  id: string | number
  name?: string
  price?: number
  stock?: number
}

/**
 * 收货地址（与后端 AddressDTO / 表 mall_address 对齐）。
 * 2026-09-26：原先这里是 name/tel/province/city/district/detail 那一套，
 * 而表实际是 region（省市区一个串）+ address（详细）—— 对不上就会 500。
 */
export interface AddressItem {
  id: string | number
  consignee?: string
  phone?: string
  region?: string
  address?: string
  isDefault?: boolean
}

/** 订单商品（对齐后端 OrderDetailDTO.OrderItemDTO） */
export interface OrderItem {
  id?: string | number
  productId?: string
  productName?: string
  /** 后端目前恒为 null（erp_sale_order_item 不存图片），页面需容忍缺图 */
  productImage?: string | null
  price?: number
  quantity?: number
  subtotal?: number
}

/**
 * 订单（对齐后端 OrderListDTO / OrderDetailDTO）。
 * 详情比列表多 consignee/phone/address/items；**没有** paymentMethod/freight/remark/createTime。
 */
export interface OrderInfo {
  id?: string | number
  orderNo?: string
  totalAmount?: number
  payAmount?: number
  orderStatus?: string
  createdAt?: string
  itemCount?: number
  customerName?: string
  consignee?: string
  phone?: string
  /** 详情返回的是字符串地址（不是 AddressItem） */
  address?: string
  items?: OrderItem[]
}

export interface LogisticsItem {
  time?: string
  content?: string
}

/**
 * 本实例的**响应拦截器已经把 `AxiosResponse` 解成业务体**（见下方 interceptors.response）。
 * 但 axios 的静态类型并不知道这件事 —— `axios.create()` 仍声明成返回 `AxiosResponse<T>`，
 * 于是 `request.get<{data: AddressItem[]}>(...)` 的 `res.data` 在类型上是整个信封
 * `{data: AddressItem[]}`、而**运行期**它就是里面的数组。
 *
 * 后果是"运行对、类型错"：调用方写 `res.data`（正确）却被 TS 判为把对象赋给数组。
 * 这里用一个最小的 `HttpClient` 接口把类型对齐到事实：**resolve 出来就是业务体**。
 * （不改成 `AxiosResponse` 是因为那会与拦截器的实际行为不符，反而要所有调用点加 `.data.data`。）
 */
interface HttpClient {
  get<T = any>(url: string, config?: any): Promise<T>
  post<T = any>(url: string, data?: any, config?: any): Promise<T>
  put<T = any>(url: string, data?: any, config?: any): Promise<T>
  delete<T = any>(url: string, config?: any): Promise<T>
}

const axiosInstance = axios.create({
  baseURL: '/api/v1/mall',
  timeout: 10000
})

axiosInstance.interceptors.request.use(
  (config: any) => {
    const userStore = useUserStore()
    if (userStore.token) {
      // ⚠️ 2026-09-26 修 P0：这里原本写的是自定义头 `Sa-Token: <token>`，
      //    而后端 sa-token 配置是 `token-name: Authorization`（+ `Bearer` 前缀），
      //    pc-admin 也是发 `Authorization: Bearer <token>`。
      //    头名对不上 ⇒ **登录成功但之后每个请求都 401**（真机实测：
      //    `Sa-Token` 头 401 / `Authorization: Bearer` 200），
      //    C 端所有需登录页面（购物车/我的/订单/地址/资料）实际都进不去。
      config.headers.Authorization = `Bearer ${userStore.token}`
    }
    // 店铺识别：游客没有会话，后端只能靠这个头知道"游客在逛哪家店"。
    // 不带 ⇒ 所有 C 端接口 400「无法确定店铺」（见 utils/shop.ts 注释）。
    const tenantId = currentShopTenantId()
    if (tenantId) {
      config.headers['X-Tenant-Id'] = tenantId
    }
    return config
  },
  (error: any) => Promise.reject(error)
)

axiosInstance.interceptors.response.use(
  (response: any) => response.data,
  (error: any) => {
    if (error.response?.status === 401) {
      const userStore = useUserStore()
      userStore.logout()
      // 重定向到登录页
      const currentPath = window.location.pathname
      if (currentPath !== '/login' && currentPath !== '/register') {
        window.location.href = '/login?redirect=' + encodeURIComponent(currentPath)
      }
    }
    return Promise.reject(error)
  }
)

/**
 * 对外请求器：**resolve 出来就是业务体**（拦截器已解包）。
 * 实例本体是 `axiosInstance`（保留 AxiosInstance 类型，拦截器要用），
 * 这里只做一层类型对齐，避免调用方被迫写 `res.data.data`。
 */
const request = axiosInstance as unknown as HttpClient

// ── 身份体系 ──
export interface IdentityItem {
  partyId?: number
  type?: 'MEMBER' | 'ENTERPRISE'
  name?: string
  code?: string
  memberCardNo?: string
  phone?: string
}

export const api = {
  /** 店铺配置（2026-09-26 新增，`GET /v1/mall/shop/config`，游客可达）
   *  返回白名单字段：店铺名/logo/主题色/展示与交易开关；不含任何凭据。 */
  shop: {
    getConfig: () => request.get('/shop/config')
  },

  /** 公告（`GET /v1/mall/notice/list`，游客可达；原管理端路径 /erp/mall/notice 已迁移） */
  notice: {
    getList: (limit = 10) => request.get('/notice/list', { params: { limit } })
  },

  /** 商品标签（`GET /v1/mall/tags`，游客可达）
   *  用途：**分类页最顶部的标签栏** + 商品卡角标 code→name 翻译 */
  tag: {
    getList: () => request.get('/tags')
  },

  auth: {
    login: (data: { username: string; password: string }) => request.post('/auth/login', data),
    register: (data: any) => request.post('/auth/register', data),
    logout: () => request.post('/auth/logout'),
    refreshToken: () => request.post('/auth/refresh-token'),
    /** 获取当前用户可切换的所有身份（个人会员 + 企业客户） */
    getIdentities: () => request.get<{ data: IdentityItem[] }>('/auth/identities'),
    /** 切换下单身份 */
    switchIdentity: (partyId: number) => request.post('/auth/switch-identity', null, { params: { partyId } })
  },

  user: {
    getInfo: () => request.get('/user/info'),
    updateProfile: (data: any) => request.put('/user/profile', data),
    getAddresses: () => request.get<{ data: AddressItem[] }>('/user/addresses'),
    addAddress: (data: any) => request.post('/user/addresses', data),
    updateAddress: (id: string, data: any) => request.put(`/user/addresses/${id}`, data),
    deleteAddress: (id: string) => request.delete(`/user/addresses/${id}`),
    setDefaultAddress: (id: string) => request.put(`/user/addresses/${id}/default`)
  },

  product: {
    getList: (params: any) => request.get('/products', { params }),
    getDetail: (id: string) => request.get(`/products/${id}`),
    getCategories: () => request.get('/products/categories'),
    getCategoryProducts: (categoryId: string, params: any) =>
      request.get(`/products/categories/${categoryId}/products`, { params }),
    search: (keyword: string, params: any) => request.get('/products/search', { params: { keyword, ...params } }),
    getRecommendations: () => request.get('/products/recommendations'),
    getHotProducts: () => request.get('/products/hot'),
    getBanners: () => request.get('/products/banners')
  },

  /**
   * 购物车（backend MallCartController 真实契约）。
   * 注意：后端 PUT /cart/{id} 的请求体是 CartAddRequest（productId + quantity），
   * 只按 quantity 更新；**没有**修改勾选状态的接口。
   */
  cart: {
    getList: () => request.get('/cart'),
    add: (data: { productId: string; quantity: number }) => request.post('/cart', data),
    update: (id: string, quantity: number) => request.put(`/cart/${id}`, { quantity }),
    remove: (id: string) => request.delete(`/cart/${id}`),
    /** 批量删除（body 为购物车行 id 数组） */
    removeBatch: (ids: string[]) => request.delete('/cart/batch', { data: ids }),
    clear: () => request.delete('/cart'),
    /** 后端无请求体，只校验当前用户已勾选行的库存 */
    checkStock: () => request.post('/cart/check-stock')
  },

  order: {
    create: (data: any) => request.post('/orders', data),
    getList: (params: any) => request.get('/orders', { params }),
    getDetail: (id: string) => request.get(`/orders/${id}`),
    cancel: (id: string) => request.put(`/orders/${id}/cancel`),
    confirm: (id: string) => request.put(`/orders/${id}/confirm`),
    getPaymentMethods: () => request.get('/orders/payment-methods'),
    // ⚠️ 2026-09-23 删除 `pay`：后端 `POST /orders/{id}/pay` 已移除（它只把订单置为已付、
    //    不产生支付记录，等于"白拿单"通道）。付款一律走下面的 payment.createPayment +
    //    渠道回调驱动订单状态。详见 TRADE_MODULE_AUDIT_20260923.md P0-5。
    /** F-06 物流信息：发货信息（物流公司/运单号）+ traces（真实轨迹待承运商对接） */
    track: (id: string) => request.get(`/orders/${id}/track`),
    /** F-05 订单状态计数：五宫格 / 顶部 Tab 角标（口径与列表一致） */
    getCounts: () => request.get('/orders/counts')
  },

  payment: {
    /**
     * 线下付款闭环（2026-11-19）。
     *
     * <p>在线渠道没有商户凭据，前端不再调用一个只会返回“支付创建成功”的空接口；
     * 买家先发起付款意向（PENDING），由财务确认到账后支付单才变 CONFIRMED。
     * **前端任何情况下都不得本地把订单改成已支付** —— 只展示后端返回的状态。</p>
     */
    /** 发起线下付款：同一订单已有待确认支付单时后端直接复用（幂等） */
    createOfflinePayment: (data: { orderId: number | string; remark?: string }) =>
      request.post('/payments/offline', data),
    /** 查询支付单状态 + 订单支付状态（买家本人或具备商城订单权限的管理员） */
    getPaymentStatus: (paymentId: string | number) =>
      request.get(`/payments/${paymentId}/status`),
    /** 查询某订单最近一张线下支付单；data 为 null 表示尚未发起付款 */
    getLatestByOrder: (orderId: string | number) =>
      request.get(`/payments/order/${orderId}`)
    // ⚠️ 2026-09-23 删除 `callback`：支付回调只能由渠道服务器调用后端，
    //    前端调用它既无意义（会被 Sa-Token 拦成 401）又会被误当成"支付完成"的信号。
    // ⚠️ 2026-11-19 删除 `createPayment`（POST /payments）：后端该桩接口已删除，
    //    它只打日志却返回“支付创建成功”，属于假成功。
  }
}

/** 线下付款单（与后端 OfflinePaymentDTO 对齐） */
export interface OfflinePaymentGuidance {
  title?: string
  channelLabel?: string
  amount?: number
  orderNo?: string
  statusText?: string
  tips?: string[]
}

export interface OfflinePayment {
  paymentId: string | number
  orderId: string | number
  orderNo?: string
  amount?: number
  channel?: string
  status?: string
  statusText?: string
  remark?: string
  createdAt?: string
  confirmedBy?: string | number
  confirmedAt?: string
  orderStatus?: string
  orderPaymentStatus?: number
  reused?: boolean
  guidance?: OfflinePaymentGuidance
}

export default api