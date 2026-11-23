<script setup lang="ts">
import { useRouter } from 'vue-router'
import { NavBar, Empty, Button } from 'vant'

const router = useRouter()
</script>

<template>
  <div class="not-found-page">
    <NavBar title="页面不存在" left-arrow @click-left="router.back()" />
    <div class="content">
      <Empty description="页面不存在或已移除" />
      <Button type="primary" block round @click="router.replace('/')">
        返回首页
      </Button>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.not-found-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
}

.content {
  padding: 60px 24px;
  max-width: 420px;
  margin: 0 auto;
}
</style>
