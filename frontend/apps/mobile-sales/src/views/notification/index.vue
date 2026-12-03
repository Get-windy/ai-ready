<template>
  <div class="page">
    <van-nav-bar title="消息通知" left-arrow @click-left="router.back()">
      <template #right>
        <span class="read-all" @click="onReadAll">全部已读</span>
      </template>
    </van-nav-bar>

    <van-pull-refresh v-model="refreshing" @refresh="reload">
      <van-list
        v-model:loading="loading"
        :finished="finished"
        finished-text="没有更多了"
        @load="loadMore"
      >
        <div class="msg-list">
          <van-swipe-cell v-for="item in list" :key="item.id">
            <div class="msg-card" @click="openMessage(item)">
              <div class="msg-head">
                <span class="msg-title">
                  <span v-if="!isRead(item)" class="dot" />
                  {{ item.title || '（无标题）' }}
                </span>
                <van-tag plain type="primary">{{ typeText(item.type) }}</van-tag>
              </div>
              <p class="msg-summary">{{ summaryOf(item) }}</p>
              <div class="msg-foot">
                <span>{{ fmtTime(item.sendTime || item.createTime) }}</span>
                <span v-if="!isRead(item)" class="unread">未读</span>
              </div>
            </div>
            <template #right>
              <van-button
                square
                type="danger"
                class="delete-btn"
                text="删除"
                @click="onRemove(item)"
              />
            </template>
          </van-swipe-cell>
        </div>
        <van-empty v-if="!loading && !list.length" description="暂无消息" />
      </van-list>
    </van-pull-refresh>

    <van-popup v-model:show="showDetail" position="bottom" round :style="{ height: '75%' }">
      <div v-if="current" class="detail">
        <van-nav-bar title="消息详情" @click-left="showDetail = false">
          <template #left><van-icon name="cross" /></template>
        </van-nav-bar>
        <div class="detail-body">
          <h3 class="detail-title">{{ current.title || '（无标题）' }}</h3>
          <div class="detail-meta">
            <van-tag plain type="primary">{{ typeText(current.type) }}</van-tag>
            <span>{{ fmtTime(current.sendTime || current.createTime) }}</span>
          </div>
          <div class="detail-content">{{ current.content || current.summary || '（无内容）' }}</div>
        </div>
      </div>
    </van-popup>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { showDialog, showToast } from 'vant'
import { api, pageRecords, pageTotal } from '@/api'

const router = useRouter()

/** 通知类型：1系统通知 2业务通知 3审批通知 */
const TYPE_TEXT: Record<number, string> = {
  1: '系统',
  2: '业务',
  3: '审批'
}

const typeText = (t: any) => TYPE_TEXT[Number(t)] || '通知'

/** readStatus：0未读 1已读 */
const isRead = (item: any) => Number(item?.readStatus) === 1

const list = ref<any[]>([])
const pageNum = ref(1)
const pageSize = 10
const loading = ref(false)
const finished = ref(false)
const refreshing = ref(false)

const summaryOf = (item: any) => {
  const text = item?.summary || item?.content || ''
  return text ? String(text) : '（无内容）'
}

const fmtTime = (v: any) => {
  if (!v) return '—'
  return String(v).replace('T', ' ').slice(0, 16)
}

const loadMore = async () => {
  loading.value = true
  try {
    const res: any = await api.notification.page({
      pageNum: pageNum.value,
      pageSize
    })
    const records = pageRecords(res)
    list.value = pageNum.value === 1 ? records : [...list.value, ...records]
    finished.value = list.value.length >= pageTotal(res)
    pageNum.value += 1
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

const showDetail = ref(false)
const current = ref<any>(null)

/** 点击消息：未读先标记已读，再展示完整内容（标记失败要提示，不能本地假成功） */
const openMessage = async (item: any) => {
  if (!isRead(item)) {
    try {
      await api.notification.read(String(item.id))
      item.readStatus = 1
    } catch (e: any) {
      showToast(e?.response?.data?.message || '标记已读失败')
    }
  }
  current.value = item
  showDetail.value = true
}

const onReadAll = () => {
  showDialog({
    title: '全部已读',
    message: '确认将所有消息标记为已读？',
    showCancelButton: true
  })
    .then(async () => {
      try {
        await api.notification.readAll()
        showToast('已全部标记为已读')
        reload()
      } catch (e: any) {
        showToast(e?.response?.data?.message || '操作失败')
      }
    })
    .catch(() => {
      // 取消
    })
}

const onRemove = (item: any) => {
  showDialog({
    title: '删除消息',
    message: '确认删除这条消息？',
    showCancelButton: true
  })
    .then(async () => {
      try {
        await api.notification.remove(String(item.id))
        showToast('已删除')
        reload()
      } catch (e: any) {
        showToast(e?.response?.data?.message || '删除失败')
      }
    })
    .catch(() => {
      // 取消
    })
}
</script>

<style scoped lang="scss">
.page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 20px;
}

.read-all {
  font-size: 13px;
  color: var(--brand-500);
}

.msg-list {
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.msg-card {
  background: var(--surface);
  border-radius: var(--radius-lg);
  padding: 14px;
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.04);
  width: 100%;
  box-sizing: border-box;

  .msg-head {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 8px;
  }

  .msg-title {
    flex: 1;
    min-width: 0;
    font-size: 15px;
    font-weight: 600;
    color: var(--text-1);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .dot {
    display: inline-block;
    width: 8px;
    height: 8px;
    margin-right: 6px;
    border-radius: 50%;
    background: var(--danger-500);
    vertical-align: middle;
  }

  .msg-summary {
    margin: 8px 0 0;
    font-size: 13px;
    color: var(--text-2);
    overflow: hidden;
    text-overflow: ellipsis;
    display: -webkit-box;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    line-clamp: 2;
  }

  .msg-foot {
    display: flex;
    justify-content: space-between;
    align-items: center;
    margin-top: 10px;
    font-size: 12px;
    color: var(--text-3);

    .unread {
      color: var(--danger-500);
    }
  }
}

.delete-btn {
  height: 100%;
}

.detail {
  height: 100%;
  display: flex;
  flex-direction: column;

  .detail-body {
    flex: 1;
    overflow-y: auto;
    padding: 8px 16px 24px;
  }

  .detail-title {
    margin: 4px 0 10px;
    font-size: 17px;
    color: var(--text-1);
  }

  .detail-meta {
    display: flex;
    align-items: center;
    gap: 10px;
    font-size: 12px;
    color: var(--text-3);
    padding-bottom: 12px;
    border-bottom: 1px solid var(--border-subtle);
  }

  .detail-content {
    margin-top: 14px;
    font-size: 14px;
    line-height: 1.7;
    color: var(--text-1);
    white-space: pre-wrap;
    word-break: break-word;
  }
}
</style>
