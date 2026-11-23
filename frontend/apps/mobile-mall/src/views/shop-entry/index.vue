<template>
  <div class="shop-entry">
    <div class="brand">
      <div class="logo">
        <van-icon name="shop-o" size="34" color="#fff" />
      </div>
      <h1>企智连·订货商城</h1>
      <p>请进入你的专属店铺</p>
    </div>

    <div class="card">
      <van-field
        v-model="code"
        label="店铺编码"
        placeholder="如 HZJDYPSH"
        clearable
        @keyup.enter="enter"
      />
      <div class="actions">
        <van-button
          block
          round
          type="primary"
          :loading="loading"
          @click="enter"
        >
          进入商城
        </van-button>
      </div>
      <p class="hint">店铺编码可向商家索取，或扫描商家提供的店铺二维码</p>
      <!-- 店铺进入失败提示：role="alert" 让读屏立即播报失败原因 -->
      <p v-if="error" class="error" role="alert" aria-live="polite">{{ error }}</p>
    </div>

    <p class="footer">每个租户独立店铺 · 商品与价格按店铺隔离</p>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { resolveShopByCode } from '@/utils/shop'

const emit = defineEmits<{ entered: [] }>()
const route = useRoute()
const router = useRouter()

const code = ref('')
const loading = ref(false)
const error = ref('')

const enter = async () => {
  const value = code.value.trim()
  if (!value) {
    error.value = '请输入店铺编码'
    return
  }
  loading.value = true
  error.value = ''
  try {
    const tenantId = await resolveShopByCode(value)
    if (!tenantId) {
      error.value = '未找到该店铺，请核对编码'
      return
    }
    emit('entered')
    // 直接访问 `/s/{code}` 时由本页自身跳回首页；根组件场景下重复 replace 无副作用
    router.replace('/')
  } catch {
    error.value = '店铺解析失败，请稍后重试'
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  // 两种等价写法：`?shop=hzjd` 与 `/s/hzjd`
  const fromQuery = new URLSearchParams(window.location.search).get('shop')
  const fromPath = typeof route.params.code === 'string' ? route.params.code : ''
  const fromUrl = fromQuery || fromPath
  if (fromUrl) {
    code.value = fromUrl
    void enter()
  }
})
</script>

<style scoped lang="scss">
.shop-entry {
  min-height: 100vh;
  min-height: 100dvh;
  background:
    radial-gradient(520px 420px at 12% 8%, rgba(47, 107, 255, 0.22), transparent 62%),
    linear-gradient(160deg, #0b1220 0%, #101b33 60%, #0b1220 100%);
  padding: calc(64px + var(--safe-area-top, 0px)) 20px 24px;
  box-sizing: border-box;
}

.brand {
  text-align: center;
  color: #fff;
  margin-bottom: 32px;

  .logo {
    width: 72px;
    height: 72px;
    margin: 0 auto 14px;
    border-radius: 18px;
    display: flex;
    align-items: center;
    justify-content: center;
    background: linear-gradient(150deg, #2f6bff, #6d5ef8);
    box-shadow: 0 10px 24px rgba(47, 107, 255, 0.35);
  }

  h1 {
    margin: 0;
    font-size: 22px;
  }

  p {
    margin: 8px 0 0;
    font-size: 14px;
    opacity: 0.8;
  }
}

.card {
  background: var(--surface);
  border-radius: 16px;
  padding: 18px 16px 16px;
  box-shadow: 0 18px 40px rgba(0, 0, 0, 0.25);

  .actions {
    padding: 18px 8px 0;
  }

  .hint {
    margin: 14px 0 0;
    font-size: 12px;
    color: var(--text-3);
    text-align: center;
    line-height: 1.6;
  }

  .error {
    margin: 8px 0 0;
    font-size: 12px;
    color: var(--danger-500);
    text-align: center;
  }
}

.footer {
  margin-top: 28px;
  text-align: center;
  font-size: 12px;
  color: rgba(255, 255, 255, 0.6);
}
</style>
