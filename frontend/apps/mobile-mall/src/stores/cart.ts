import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { api } from '@/api'
import { useUserStore } from '@/stores/user'
import { currentShopTenantId } from '@/utils/shop'

/**
 * 购物车。
 *
 * <p>2026-11-20 改为**以服务端为准**：登录后所有读写都走
 * `GET/POST/PUT/DELETE /api/v1/mall/cart/**`（见 backend MallCartController）。
 * localStorage 只作为**离线兜底**（接口失败/网络不可用时展示上次数据），
 * 且键里带 tenantId + 用户 id，避免换店/换账号互相串数据。</p>
 *
 * <p>关于「勾选」：后端 `CartAddRequest` 只有 productId/quantity，
 * `PUT /cart/{id}` 也只更新数量，**没有修改 checked 的接口**。
 * 因此勾选只作为**本次结算的本地状态**保存在 store（不伪造服务端能力）；
 * 页面刷新/重新登录后回到后端下发的 checked 值（新增行恒为已勾选）。</p>
 */

/** 后端 CartDTO 对齐的购物车项 */
export interface CartItem {
  /** 购物车行 id（mall_cart.id）—— 改数量/删除都用它 */
  id: string
  /** 商品编码（mall_cart.product_id）—— 下单 items 用它 */
  productId: string
  productName: string
  productImage: string
  price: number
  quantity: number
  /** 仅本地结算态；后端无修改接口 */
  selected: boolean
}

/** 加购入参：必须提供商品编码 productId，不能用视图主键 id */
export interface CartProduct {
  productId: string
  name?: string
  image?: string
  price?: number
}

interface RawCartItem {
  id?: string | number
  productId?: string
  productName?: string
  productImage?: string
  price?: number | string
  quantity?: number
  checked?: boolean
}

function toNumber(v: unknown, fallback = 0): number {
  const n = Number(v)
  return Number.isFinite(n) ? n : fallback
}

function mapCartItem(raw: RawCartItem, selected?: boolean): CartItem {
  return {
    id: String(raw.id ?? ''),
    productId: String(raw.productId ?? ''),
    productName: raw.productName ?? '',
    productImage: raw.productImage ?? '',
    price: toNumber(raw.price),
    quantity: Math.max(1, toNumber(raw.quantity, 1)),
    selected: selected ?? raw.checked !== false
  }
}

export const useCartStore = defineStore('cart', () => {
  const items = ref<CartItem[]>([])
  const loading = ref(false)
  /** 最近一次请求失败后是否在用本地兜底（页面可据此提示"离线数据"） */
  const offline = ref(false)

  const totalCount = computed(() => items.value.reduce((sum, item) => sum + item.quantity, 0))
  const totalPrice = computed(() =>
    items.value
      .filter(item => item.selected)
      .reduce((sum, item) => sum + item.price * item.quantity, 0)
  )
  const selectedCount = computed(() => items.value.filter(item => item.selected).length)
  const selectedItems = computed(() => items.value.filter(item => item.selected))
  const isAllSelected = computed(() =>
    items.value.length > 0 && items.value.every(item => item.selected)
  )

  /** 离线兜底键：tenantId + 用户 id（游客用 guest），避免跨店/跨账号串数据 */
  function storageKey(): string {
    const userStore = useUserStore()
    const tenant = currentShopTenantId() || 'anon'
    const user = userStore.user?.id || 'guest'
    return `mall_cart_${tenant}_${user}`
  }

  function saveLocal() {
    try {
      localStorage.setItem(storageKey(), JSON.stringify(items.value))
    } catch {
      /* 隐私模式/配额不足时忽略 */
    }
  }

  function loadLocal() {
    try {
      const raw = localStorage.getItem(storageKey())
      if (!raw) {
        items.value = []
        return
      }
      const parsed = JSON.parse(raw)
      items.value = Array.isArray(parsed)
        ? parsed.map((it: RawCartItem) => mapCartItem(it))
        : []
    } catch {
      items.value = []
    }
  }

  /** 拉取服务端购物车；未登录或失败时回退本地兜底 */
  async function fetchCart(): Promise<void> {
    const userStore = useUserStore()
    if (!userStore.isLoggedIn) {
      offline.value = false
      loadLocal()
      return
    }
    loading.value = true
    // 保留本次会话内的勾选状态（后端无 checked 更新接口）
    const selectedBefore = new Map(items.value.map(item => [item.id, item.selected]))
    try {
      const res: any = await api.cart.getList()
      const list = res?.data ?? res
      items.value = (Array.isArray(list) ? list : []).map((raw: RawCartItem) =>
        mapCartItem(raw, selectedBefore.get(String(raw.id ?? '')))
      )
      offline.value = false
      saveLocal()
    } catch (err: any) {
      console.warn('[购物车] 加载失败，使用本地兜底', err?.response?.data?.message || err?.message)
      offline.value = true
      loadLocal()
    } finally {
      loading.value = false
    }
  }

  /**
   * 加购。登录态走服务端并刷新；未登录/接口失败落到本地（离线兜底）。
   * 失败会抛错，由调用方提示用户（不假装成功）。
   */
  const addItem = async (product: CartProduct, quantity: number = 1): Promise<void> => {
    const productId = String(product.productId ?? '').trim()
    if (!productId) throw new Error('缺少商品编码 productId')

    const userStore = useUserStore()
    if (userStore.isLoggedIn) {
      await api.cart.add({ productId, quantity })
      await fetchCart()
      return
    }

    // 离线兜底：按商品编码合并，不生成假的购物车 id（用编码作为本地键）
    const existing = items.value.find(item => item.productId === productId)
    if (existing) {
      existing.quantity += quantity
    } else {
      items.value.push({
        id: `local-${productId}`,
        productId,
        productName: product.name ?? '',
        productImage: product.image ?? '',
        price: toNumber(product.price),
        quantity: Math.max(1, quantity),
        selected: true
      })
    }
    offline.value = true
    saveLocal()
  }

  const removeItem = async (id: string): Promise<void> => {
    const userStore = useUserStore()
    if (userStore.isLoggedIn && !id.startsWith('local-')) {
      await api.cart.remove(id)
    }
    items.value = items.value.filter(item => item.id !== id)
    saveLocal()
  }

  const removeItems = async (ids: string[]): Promise<void> => {
    const valid = ids.filter(Boolean)
    if (valid.length === 0) return
    const userStore = useUserStore()
    const remoteIds = valid.filter(id => !id.startsWith('local-'))
    if (userStore.isLoggedIn && remoteIds.length > 0) {
      await api.cart.removeBatch(remoteIds)
    }
    const idSet = new Set(valid)
    items.value = items.value.filter(item => !idSet.has(item.id))
    saveLocal()
  }

  const updateQuantity = async (id: string, quantity: number): Promise<void> => {
    const item = items.value.find(it => it.id === id)
    const next = Math.max(1, Math.floor(quantity))
    if (!item) return
    item.quantity = next
    const userStore = useUserStore()
    if (userStore.isLoggedIn && !id.startsWith('local-')) {
      await api.cart.update(id, next)
    }
    saveLocal()
  }

  const toggleSelected = (id: string) => {
    const item = items.value.find(it => it.id === id)
    if (item) {
      item.selected = !item.selected
      saveLocal()
    }
  }

  const toggleAllSelected = () => {
    const next = !isAllSelected.value
    items.value.forEach(item => (item.selected = next))
    saveLocal()
  }

  /** 立即购买：只勾选指定商品，其余取消勾选 */
  const selectOnly = (productId: string) => {
    items.value.forEach(item => {
      item.selected = item.productId === productId
    })
    saveLocal()
  }

  const clearCart = async (): Promise<void> => {
    const userStore = useUserStore()
    if (userStore.isLoggedIn) {
      await api.cart.clear()
    }
    items.value = []
    saveLocal()
  }

  const clearSelectedItems = async (): Promise<void> => {
    await removeItems(items.value.filter(item => item.selected).map(item => item.id))
  }

  /** App 启动时调用：先读本地兜底，再尝试同步服务端 */
  const loadCart = () => {
    loadLocal()
    const userStore = useUserStore()
    if (userStore.isLoggedIn) {
      void fetchCart()
    }
  }

  return {
    items,
    loading,
    offline,
    totalCount,
    totalPrice,
    selectedCount,
    selectedItems,
    isAllSelected,
    addItem,
    removeItem,
    removeItems,
    updateQuantity,
    toggleSelected,
    toggleAllSelected,
    selectOnly,
    clearCart,
    clearSelectedItems,
    fetchCart,
    loadCart
  }
})
