<template>
  <div class="page">
    <van-nav-bar title="消息通知" left-arrow @click-left="router.back()">
      <template #right>
        <span class="read-all" @click="readAll">全部已读</span>
      </template>
    </van-nav-bar>

    <van-pull-refresh v-model="refreshing" @refresh="reload">
      <van-list
        v-model:loading="loading"
        :finished="finished"
        finished-text="没有更多了"
        @load="loadMore"
      >
        <van-cell-group v-if="list.length" inset>
          <van-cell
            v-for="n in list"
            :key="n.id"
            :title="n.title || '通知'"
            :label="n.content || n.summary || ''"
            :value="fmt(n.sendTime || n.createTime)"
            :class="{ unread: Number(n.readStatus) === 0 }"
            is-link
            @click="open(n)"
          >
            <template #icon>
              <van-badge v-if="Number(n.readStatus) === 0" dot />
            </template>
          </van-cell>
        </van-cell-group>
        <van-empty v-if="!loading && !list.length" description="暂无消息" />
      </van-list>
    </van-pull-refresh>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { showDialog, showToast } from 'vant'
import { api, pageRecords, pageTotal } from '@/api'

const router = useRouter()
const list = ref<any[]>([])
const pageNum = ref(1)
const pageSize = 20
const loading = ref(false)
const finished = ref(false)
const refreshing = ref(false)

const fmt = (v: any) => (v ? String(v).replace('T', ' ').slice(0, 16) : '')

const loadMore = async () => {
  loading.value = true
  try {
    const res = await api.notification.page({ pageNum: pageNum.value, pageSize })
    const records = pageRecords(res)
    list.value = pageNum.value === 1 ? records : list.value.concat(records)
    finished.value = list.value.length >= pageTotal(res) || records.length === 0
    if (!finished.value) pageNum.value += 1
  } catch (e: any) {
    showToast(e?.response?.data?.message || '消息加载失败')
    finished.value = true
  } finally {
    loading.value = false
    refreshing.value = false
  }
}

const reload = () => {
  pageNum.value = 1
  finished.value = false
  list.value = []
  loadMore()
}

const open = async (n: any) => {
  if (Number(n.readStatus) === 0) {
    try {
      await api.notification.read(String(n.id))
      n.readStatus = 1
    } catch {
      // 标记已读失败不阻塞查看
    }
  }
  showDialog({ title: n.title || '通知', message: n.content || n.summary || '—' })
}

const readAll = async () => {
  try {
    await api.notification.readAll()
    list.value.forEach(n => { n.readStatus = 1 })
    showToast('已全部标为已读')
  } catch (e: any) {
    showToast(e?.response?.data?.message || '操作失败')
  }
}

reload()
</script>

<style scoped lang="scss">
.page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 20px;
}

.read-all {
  font-size: 14px;
  color: var(--brand-500);
}

:deep(.unread) {
  background: var(--brand-50);
}
</style>
