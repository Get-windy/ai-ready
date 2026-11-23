<script setup lang="ts">
/**
 * 库位查询（PDA）。
 *
 * <p>后端 `GET /api/v1/warehouse/location/list` 按仓库/编码返回货位；
 * 未指定仓库时返回前 500 个可用货位，供现场直接按编码查找。</p>
 */
import { ref, onMounted } from 'vue'
import { NavBar, Search, Cell, Tag, Empty, showToast, showLoadingToast, closeToast } from 'vant'
import { api } from '@/api'

interface LocationRow {
  id: number
  warehouseId?: number
  warehouseName?: string
  locationCode?: string
  locationName?: string
  status?: number
  isEnabled?: number
  locationType?: number
}

const keyword = ref('')
const list = ref<LocationRow[]>([])
const loading = ref(false)

const load = async () => {
  loading.value = true
  showLoadingToast({ message: '加载中...', forbidClick: true })
  try {
    const res: any = await api.location.getList({
      keyword: keyword.value.trim() || undefined
    })
    list.value = Array.isArray(res) ? res : (res?.records || [])
  } catch (err: any) {
    console.error('[库位] 加载失败', err)
    list.value = []
    showToast(err?.message || '加载库位失败')
  } finally {
    loading.value = false
    closeToast()
  }
}

onMounted(load)

const statusText = (row: LocationRow) => {
  if (row.isEnabled === 0) return '停用'
  return row.status === 3 ? '冻结' : row.status === 2 ? '占用' : '空闲'
}
const statusColor = (row: LocationRow) => {
  if (row.isEnabled === 0) return 'var(--text-3)'
  return row.status === 3 ? 'var(--danger-500)' : row.status === 2 ? 'var(--warning-500)' : 'var(--success-500)'
}
</script>

<template>
  <div class="location-page">
    <NavBar title="库位查询" left-arrow @click-left="$router.back()" />

    <Search
      v-model="keyword"
      placeholder="输入货位编码/名称"
      :loading="loading"
      @search="load"
      @clear="load"
    />

    <div class="summary">共 {{ list.length }} 个货位</div>

    <Empty v-if="!loading && list.length === 0" description="未找到货位" />

    <div v-else class="list">
      <Cell
        v-for="row in list"
        :key="row.id"
        :title="row.locationCode || '—'"
        :label="`${row.warehouseName || '未知仓库'}${row.locationName ? ' · ' + row.locationName : ''}`"
      >
        <template #value>
          <Tag :color="statusColor(row)">{{ statusText(row) }}</Tag>
        </template>
      </Cell>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.location-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
}

.summary {
  padding: 8px 16px;
  font-size: 12px;
  color: var(--text-3);
}

.list {
  background: var(--surface);
}
</style>
