<script setup lang="ts">
import { onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { NavBar, Checkbox, Stepper, Button, Empty, Dialog, showToast } from 'vant'
import { useCartStore } from '@/stores/cart'

const router = useRouter()
const cartStore = useCartStore()

onMounted(() => {
  // 以服务端购物车为准；接口失败时 store 会回退本地兜底并置 offline
  void cartStore.fetchCart()
})

const handleSelectAll = () => {
  cartStore.toggleAllSelected()
}

const handleQuantityChange = async (id: string, quantity: number) => {
  try {
    await cartStore.updateQuantity(id, quantity)
  } catch (err: any) {
    showToast(err?.response?.data?.message || '修改数量失败')
  }
}

const handleRemoveItem = async (id: string) => {
  const confirmed = await Dialog.confirm({
    title: '提示',
    message: '确定要删除该商品吗？'
  }).catch(() => false)
  if (!confirmed) return
  try {
    await cartStore.removeItem(id)
  } catch (err: any) {
    showToast(err?.response?.data?.message || '删除失败')
  }
}

const handleCheckout = () => {
  if (cartStore.selectedCount === 0) {
    Dialog.alert({ message: '请选择要结算的商品' })
    return
  }
  router.push('/order')
}
</script>

<template>
  <div class="cart-page">
    <NavBar title="购物车" />

    <div v-if="cartStore.offline" class="offline-tip">
      当前显示的是本地离线数据，联网后会自动同步
    </div>

    <div v-if="cartStore.items.length === 0" class="empty-container">
      <Empty description="购物车空空如也" />
      <Button type="primary" block @click="router.push('/')">
        去逛逛
      </Button>
    </div>
    
    <div v-else class="cart-list">
      <div class="cart-header">
        <Checkbox 
          :checked="cartStore.isAllSelected"
          @change="handleSelectAll"
        >
          全选
        </Checkbox>
        <span class="total-count">共 {{ cartStore.totalCount }} 件</span>
      </div>
      
      <div class="cart-items">
        <div 
          v-for="item in cartStore.items" 
          :key="item.id"
          class="cart-item"
        >
          <Checkbox 
            :checked="item.selected"
            @change="cartStore.toggleSelected(item.id)"
          />
          
          <div class="item-image">
            <img v-if="item.productImage" :src="item.productImage" :alt="item.productName" />
            <van-icon v-else name="photo-o" size="24" color="var(--text-4)" />
          </div>

          <div class="item-info">
            <div class="item-name">
              {{ item.productName }}
            </div>
            <div class="item-price">¥{{ item.price.toFixed(2) }}</div>
            <div class="item-actions">
              <Stepper
                :model-value="item.quantity"
                :max="9999"
                @change="(val: number) => handleQuantityChange(item.id, val)"
              />
              <Button 
                size="small" 
                type="danger" 
                plain
                @click="handleRemoveItem(item.id)"
              >
                删除
              </Button>
            </div>
          </div>
        </div>
      </div>
      
      <div class="cart-footer">
        <div class="footer-left">
          <Checkbox 
            :checked="cartStore.isAllSelected"
            @change="handleSelectAll"
          >
            全选
          </Checkbox>
          <span class="selected-count">
            已选 {{ cartStore.selectedCount }} 件
          </span>
        </div>
        <div class="footer-right">
          <div class="total-price">
            合计: <span class="price">¥{{ cartStore.totalPrice.toFixed(2) }}</span>
          </div>
          <Button 
            type="primary" 
            :disabled="cartStore.selectedCount === 0"
            @click="handleCheckout"
          >
            结算
          </Button>
        </div>
      </div>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.cart-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  /* 底部结算栏（+ 其上方的 TabBar）占位，避免最后一件商品被遮住 */
  padding-bottom: calc(
    var(--van-tabbar-height, 54px) + env(safe-area-inset-bottom, 0px) + 66px
  );
}

.offline-tip {
  margin: 8px 12px 0;
  padding: 6px 12px;
  background: var(--warning-50);
  color: var(--warning-600);
  font-size: 12px;
  border-radius: var(--radius-xs);
}

.empty-container {
  padding: 60px 20px;
  text-align: center;
}

.cart-list {
  padding-bottom: 100px;
}

.cart-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 12px 16px;
  background: var(--surface);
  
  .total-count {
    color: var(--text-3);
    font-size: 14px;
  }
}

.cart-items {
  margin-top: 8px;
}

.cart-item {
  display: flex;
  align-items: center;
  padding: 12px 16px;
  background: var(--surface);
  margin-bottom: 8px;
  
  .item-image {
    width: 80px;
    height: 80px;
    margin-left: 12px;
    border-radius: var(--radius-xs);
    overflow: hidden;
    background: var(--surface-hover);
    display: flex;
    align-items: center;
    justify-content: center;

    img {
      width: 100%;
      height: 100%;
      object-fit: cover;
    }
  }
  
  .item-info {
    flex: 1;
    margin-left: 12px;
    
    .item-name {
      font-size: 14px;
      color: var(--text-1);
      line-height: 1.4;
      margin-bottom: 8px;
    }
    
    .item-price {
      font-size: 16px;
      color: var(--danger-500);
      font-weight: 600;
      margin-bottom: 8px;
    }
    
    .item-actions {
      display: flex;
      justify-content: space-between;
      align-items: center;
    }
  }
}

.cart-footer {
  position: fixed;
  /* 贴在底部 TabBar 之上（TabBar 高 54px + 安全区），不再写死 50px */
  bottom: calc(var(--van-tabbar-height, 54px) + env(safe-area-inset-bottom, 0px));
  left: 0;
  right: 0;
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 12px 16px;
  background: var(--surface);
  border-top: 1px solid var(--border-subtle);
  
  .footer-left {
    display: flex;
    align-items: center;
    
    .selected-count {
      margin-left: 12px;
      color: var(--text-3);
      font-size: 14px;
    }
  }
  
  .footer-right {
    display: flex;
    align-items: center;
    
    .total-price {
      margin-right: 12px;
      font-size: 14px;
      
      .price {
        font-size: 18px;
        color: var(--danger-500);
        font-weight: 600;
      }
    }
  }
}
</style>