<template>
  <div class="page">
    <van-nav-bar title="更多功能" left-arrow @click-left="$router.back()" />
    <!--
      2026-10-02 T5/D6：原先这里是 6 个 `url: ''` 的**死入口**（库存查询/供应商/考勤/任务/文档/会议），
      点了没有任何反应、后端也没有对应端点 —— 属于"装作有"的假菜单，已整体移除。
      后续要恢复，必须先把后端能力做出来再接线（不允许再放空 url 的占位）。
    -->
    <van-empty description="暂无更多功能" />
  </div>
</template>

<script setup lang="ts">
// 无本地数据：本页只作为「更多」入口的占位，且不再展示任何假入口
</script>

<style scoped>
.page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
}
</style>
