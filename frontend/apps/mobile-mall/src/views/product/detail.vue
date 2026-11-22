<script setup lang="ts">
/**
 * 商品详情。
 *
 * 2026-11-20 修字段映射：后端 ProductDetailDTO 是
 * `productName / salePrice / marketPrice / stockQuantity / imageUrl`，
 * 且 `images` 恒为空数组、**没有 skus**。页面按真实字段渲染，不再显示 SKU 选择。
 * 加购用 `product.productId`（商品编码），不是 URL 里的视图主键 id。
 */
import { ref, onMounted, computed } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { NavBar, Swipe, SwipeItem, Cell, CellGroup, Button, Stepper, showToast, showLoadingToast, closeToast } from 'vant'
import { api, type ProductItem } from '@/api'
import { useCartStore } from '@/stores/cart'
import { useUserStore } from '@/stores/user'
import { useShopStore } from '@/stores/shop'

const router = useRouter()
const route = useRoute()
const cartStore = useCartStore()
const userStore = useUserStore()
const shop = useShopStore()

const productId = route.params.id as string
const product = ref<ProductItem | null>(null)
const quantity = ref(1)

const images = computed<string[]>(() => {
  const p = product.value
  if (!p) return []
  if (p.imageUrl) return [p.imageUrl]
  return Array.isArray(p.images) ? p.images.filter(Boolean) : []
})

const currentPrice = computed<number | null>(() => {
  const p = product.value
  if (!p) return null
  return p.salePrice ?? p.price ?? null
})

const priceHidden = computed(() => shop.pricePlaceholder !== null)
const priceText = computed(() => {
  if (priceHidden.value) return shop.pricePlaceholder ?? ''
  return currentPrice.value === null ? '暂无价格' : currentPrice.value.toFixed(2)
})

const originalPrice = computed<number | null>(() => {
  const p = product.value
  if (!p) return null
  return p.marketPrice ?? p.originalPrice ?? null
})

const currentStock = computed(() => {
  const p = product.value
  return p?.stockQuantity ?? p?.stock ?? 0
})

const maxQuantity = computed(() => (currentStock.value > 0 ? currentStock.value : 9999))

onMounted(async () => {
  showLoadingToast({ message: '加载中...', forbidClick: true })
  try {
    const res: any = await api.product.getDetail(productId)
    product.value = res?.data ?? res ?? null
  } catch (err: any) {
    console.warn('[商品详情] 加载失败', err?.response?.data?.message || err?.message)
    product.value = null
  } finally {
    closeToast()
  }
})

const requireLogin = () => {
  if (userStore.isLoggedIn) return true
  showToast('请先登录')
  router.push({ path: '/login', query: { redirect: route.fullPath } })
  return false
}

const addToCart = async (): Promise<boolean> => {
  const p = product.value
  if (!p) return false
  if (!requireLogin()) return false
  const code = String(p.productId ?? '').trim()
  if (!code) {
    showToast('商品编码缺失，无法加入购物车')
    return false
  }
  if (currentStock.value === 0) {
    showToast('该商品暂时缺货')
    return false
  }
  try {
    await cartStore.addItem(
      {
        productId: code,
        name: p.productName ?? '',
        image: images.value[0] ?? '',
        price: currentPrice.value ?? 0
      },
      quantity.value
    )
    return true
  } catch (err: any) {
    showToast(err?.response?.data?.message || err?.message || '加入购物车失败')
    return false
  }
}

const handleAddToCart = async () => {
  if (await addToCart()) {
    showToast({ type: 'success', message: '已添加到购物车' })
  }
}

const handleBuyNow = async () => {
  const p = product.value
  if (!p) return
  if (await addToCart()) {
    cartStore.selectOnly(String(p.productId ?? ''))
    router.push('/order')
  }
}

const handleQuantityChange = (val: number) => {
  quantity.value = val
}
</script>

<template>
  <div class="product-detail-page">
    <NavBar 
      title="商品详情" 
      left-arrow
      @click-left="router.back()"
    />
    
    <div v-if="product" class="detail-content">
      <Swipe v-if="images.length" class="product-swipe" :autoplay="3000" indicator-color="white">
        <SwipeItem v-for="(image, index) in images" :key="index">
          <img :src="image" class="swipe-image" />
        </SwipeItem>
      </Swipe>
      <div v-else class="product-swipe product-swipe--empty">
        <van-icon name="photo-o" size="48" color="#c8c9cc" />
      </div>

      <div class="product-info">
        <div class="product-name">{{ product.productName || product.name || '—' }}</div>
        <div v-if="product.description" class="product-desc">{{ product.description }}</div>
        <div class="product-price">
          <template v-if="priceHidden || currentPrice === null">
            <span class="price-placeholder">{{ priceText }}</span>
          </template>
          <template v-else>
            <span class="price-symbol">¥</span>
            <span class="price-value">{{ priceText }}</span>
            <span v-if="originalPrice !== null" class="original-price">
              ¥{{ originalPrice.toFixed(2) }}
            </span>
          </template>
        </div>
      </div>

      <CellGroup inset>
        <Cell v-if="product.specification || product.specs?.length" title="规格" :value="product.specification || product.specs?.join(' / ')" />
        <Cell title="库存" :value="`${currentStock} 件`" />
        <Cell v-if="product.salesCount !== undefined && product.salesCount !== null" title="销量" :value="`${product.salesCount} 件`" />
      </CellGroup>

      <CellGroup v-if="product.description" inset title="商品详情">
        <div class="detail-text">{{ product.description }}</div>
      </CellGroup>

      <div class="bottom-bar">
        <div class="quantity-selector">
          <span class="label">数量</span>
          <Stepper
            :model-value="quantity"
            :min="1"
            :max="maxQuantity"
            @change="handleQuantityChange"
          />
        </div>

        <div class="action-buttons">
          <Button type="warning" @click="handleAddToCart">
            加入购物车
          </Button>
          <Button type="danger" @click="handleBuyNow">
            立即购买
          </Button>
        </div>
      </div>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.product-detail-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
  padding-bottom: 60px;
}

.product-swipe {
  height: 375px;

  .swipe-image {
    width: 100%;
    height: 100%;
    object-fit: cover;
  }

  &--empty {
    display: flex;
    align-items: center;
    justify-content: center;
    background: #f0f1f3;
  }
}

.product-info {
  padding: 16px;
  background: var(--surface, #fff);
  
  .product-name {
    font-size: 18px;
    font-weight: 600;
    color: var(--text-1, #0f172a);
  }
  
  .product-desc {
    font-size: 14px;
    color: var(--text-3, #64748b);
    margin-top: 8px;
  }
  
  .product-price {
    margin-top: 12px;
    
    .price-symbol {
      font-size: 14px;
      color: var(--danger-500, #e5484d);
    }
    
    .price-value {
      font-size: 24px;
      color: var(--danger-500, #e5484d);
      font-weight: 600;
    }
    
    .original-price {
      font-size: 14px;
      color: var(--text-3, #64748b);
      margin-left: 8px;
      text-decoration: line-through;
    }

    .price-placeholder {
      font-size: 15px;
      color: var(--text-3, #64748b);
      background: #f2f3f5;
      padding: 2px 10px;
      border-radius: 3px;
    }
  }
  
  .product-tags {
    margin-top: 8px;
    
    .tag {
      font-size: 12px;
      padding: 2px 6px;
      border-radius: 2px;
      margin-right: 8px;
      
      &.hot {
        background: #fff1e6;
        color: var(--warning-500, #f59e0b);
      }
      
      &.new {
        background: var(--brand-50, #eef3ff);
        color: var(--brand-500, #2f6bff);
      }
      
      &.promotion {
        background: #ffe6e6;
        color: var(--danger-500, #e5484d);
      }
    }
  }
}

.detail-text {
  padding: 12px 16px;
  font-size: 14px;
  color: var(--text-2, #334155);
  line-height: 1.7;
  white-space: pre-wrap;
}

.bottom-bar {
  position: fixed;
  bottom: 50px;
  left: 0;
  right: 0;
  display: flex;
  align-items: center;
  padding: 12px 16px;
  background: var(--surface, #fff);
  border-top: 1px solid var(--border-subtle, #eef2f7);
  
  .quantity-selector {
    display: flex;
    align-items: center;
    
    .label {
      font-size: 14px;
      color: var(--text-1, #0f172a);
      margin-right: 12px;
    }
  }
  
  .action-buttons {
    flex: 1;
    display: flex;
    justify-content: flex-end;
    gap: 8px;
  }
}

.sku-selector {
  padding: 16px;
  
  .sku-list {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    margin-bottom: 16px;
  }
  
  .sku-info {
    margin-bottom: 16px;
    
    .sku-price {
      font-size: 20px;
      color: var(--danger-500, #e5484d);
      font-weight: 600;
    }
    
    .sku-stock {
      font-size: 14px;
      color: var(--text-3, #64748b);
      margin-top: 4px;
    }
  }
}
</style>