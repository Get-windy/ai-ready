<script setup lang="ts">
/**
 * 消息（底部第 3 个主 Tab）——《商城App设计方案》§4.3。
 * 顶部二级 Tab：**客服（默认）** / 消息。
 *
 * 「消息」Tab 已接入真实买家消息接口（`/api/v1/mall/messages`）：
 *   · 列表分页（下拉刷新 / 上拉加载）、未读样式、单条已读、全部已读、未读数角标；
 *   · 登录态 / 空态 / 失败态都按真实结果展示 —— 失败时显示后端原始错误并给「重试」，
 *     不伪造消息；
 *   · 消息归属由后端按「会话租户 + shop_user.id」过滤，前端不传任何买家标识。
 *
 * 「客服」Tab 仍是骨架：AI 问答（F-09）与企业微信人工客服为后续能力，
 * 现在只做 FAQ 跳转，不伪造自动应答。
 */
import { ref, computed, onMounted, watch } from 'vue'
import { useRouter } from 'vue-router'
import { storeToRefs } from 'pinia'
import { showToast, showDialog } from 'vant'
import { useUserStore } from '@/stores/user'
import { useMessageStore, type MallMessage } from '@/stores/message'
import TopTabs, { type TopTabItem } from '@/components/layout/TopTabs.vue'

const router = useRouter()
const userStore = useUserStore()
const messageStore = useMessageStore()
const { messages, loading, error, finished, unreadCount } = storeToRefs(messageStore)

const topTabs: TopTabItem[] = [
  { key: 'service', name: '客服' },
  { key: 'notice', name: '消息' }
]
const activeTab = ref('service')
/** 客服输入框（一期只做引导，不发请求） */
const askText = ref('')
/** 下拉刷新中 */
const refreshing = ref(false)
/** 「全部已读」请求中 */
const markingAll = ref(false)

/**
 * 展示用未读数：取「服务端未读」与「当前已加载列表里的未读」的较大值。
 * 未读数接口偶发失败时，列表明明有红点、按钮却是禁用态 —— 这里用真实记录兜底，
 * 不凭空造数（比服务器多出来的部分只可能来自已加载的真实未读消息）。
 */
const localUnread = computed(() => messages.value.filter(m => !m.read).length)
const displayedUnread = computed(() => Math.max(unreadCount.value, localUnread.value))

/** FAQ 快捷问：一期先做成"跳对应页面"，不需要后端 */
const faqs = [
  { q: '我的订单到哪了？', action: () => requireLoginThen('/order/list') },
  { q: '怎么改收货地址？', action: () => requireLoginThen('/user/address') },
  { q: '如何申请退货/换货？', action: () => requireLoginThen('/after-sale/create') },
  { q: '发票怎么开？', action: () => requireLoginThen('/invoice/create') },
  { q: '账期与额度怎么算？', action: () => showToast('请咨询业务员') }
]

function requireLoginThen(path: string) {
  if (!userStore.isLoggedIn) {
    router.push({ path: '/login', query: { redirect: path } })
    return
  }
  router.push(path)
}

function onAsk() {
  // ⚠️ F-09 未落地：`POST /v1/mall/chat/ask` 尚不存在，这里**不伪造回答**
  showToast('AI 客服接入中，请先用下方快捷问题')
}

function onTransferHuman() {
  // 二期：企业微信客服（wx.openCustomerServiceChat / 扫码）
  showToast('人工客服接入中（二期）')
}

// ───────────── 消息 Tab ─────────────

/** 后端/网络错误取真实文案，不吞成"加载失败" */
function errorText(err: any, fallback = '操作失败'): string {
  return err?.response?.data?.message || err?.response?.data?.msg || err?.message || fallback
}

function typeLabel(type: string): string {
  if (type === 'ORDER') return '订单'
  if (type === 'SYSTEM') return '系统'
  return type || '消息'
}

function formatTime(raw?: string): string {
  if (!raw) return ''
  const s = String(raw).replace('T', ' ')
  return s.length >= 16 ? s.slice(0, 16) : s
}

async function onRefresh() {
  if (!userStore.isLoggedIn) {
    refreshing.value = false
    return
  }
  refreshing.value = true
  try {
    await messageStore.refresh()
  } finally {
    refreshing.value = false
  }
}

async function ensureListLoaded() {
  if (!userStore.isLoggedIn) return
  if (loading.value) return
  // 每次进入「消息」Tab 都重拉第一页：已读/新消息可能在其他页面或另一端产生，
  // 用缓存会让角标与列表对不上。
  await messageStore.refresh()
}

watch(activeTab, key => {
  if (key === 'notice') ensureListLoaded()
})

onMounted(() => {
  if (activeTab.value === 'notice') ensureListLoaded()
})

async function onMarkAllRead() {
  if (markingAll.value || displayedUnread.value === 0) return
  markingAll.value = true
  try {
    const n = await messageStore.markAllRead()
    showToast(n > 0 ? `已将 ${n} 条标记为已读` : '没有未读消息')
  } catch (err) {
    showToast(errorText(err, '全部已读失败'))
  } finally {
    markingAll.value = false
  }
}

function onMessageClick(msg: MallMessage) {
  // 已读失败不阻塞阅读，但如实提示
  messageStore.markRead(msg.id).catch((err: any) => {
    showToast(errorText(err, '标记已读失败'))
  })

  const canOpenOrder = msg.type === 'ORDER' && !!msg.businessId
  const lines = [msg.content || '（无详细内容）']
  if (msg.businessNo) lines.push(`单号：${msg.businessNo}`)
  if (msg.createdAt) lines.push(`时间：${formatTime(msg.createdAt)}`)

  showDialog({
    title: msg.title,
    message: lines.join('\n'),
    showCancelButton: canOpenOrder,
    cancelButtonText: '关闭',
    confirmButtonText: canOpenOrder ? '查看订单' : '知道了'
  })
    .then(() => {
      if (canOpenOrder) router.push(`/order/${msg.businessId}`)
    })
    .catch(() => {
      // 点「关闭」或遮罩取消：不做事
    })
}
</script>

<template>
  <div class="message-page">
    <TopTabs v-model="activeTab" :tabs="topTabs" />

    <!-- ═══ 客服 ═══ -->
    <div v-show="activeTab === 'service'" class="service">
      <div class="service-hero">
        <van-icon name="service-o" size="64" color="#fff" />
        <div class="service-hero__title">企智连商城客服</div>
        <div class="service-hero__sub">AI 智能问答 + 人工客服（建设中）</div>
      </div>

      <div class="service-ask">
        <van-field
          v-model="askText"
          placeholder="描述你的问题…"
          readonly
          is-link
          @click="onAsk"
        />
        <van-button type="primary" block round @click="onAsk">发送</van-button>
      </div>

      <div class="section">
        <div class="section-title">常见问题</div>
        <van-cell
          v-for="item in faqs"
          :key="item.q"
          :title="item.q"
          is-link
          @click="item.action"
        />
      </div>

      <div class="section">
        <van-cell title="转人工客服" is-link @click="onTransferHuman">
          <template #icon><van-icon name="friends-o" class="cell-icon" /></template>
        </van-cell>
      </div>

      <div class="tip">
        AI 客服接口（设计文档 F-09）与企业微信客服为二期内容；
        当前不提供自动应答，以免给出与真实库存/价格不符的回答。
      </div>
    </div>

    <!-- ═══ 消息 ═══ -->
    <div v-show="activeTab === 'notice'" class="notice">
      <!-- 未登录 -->
      <van-empty v-if="!userStore.isLoggedIn" description="登录后查看消息">
        <van-button
          type="primary"
          size="small"
          round
          @click="router.push({ path: '/login', query: { redirect: '/message' } })"
        >去登录</van-button>
      </van-empty>

      <template v-else>
        <div class="notice-toolbar">
          <span class="notice-toolbar__count">
            {{ displayedUnread > 0 ? `${displayedUnread} 条未读` : '暂无未读' }}
          </span>
          <van-button
            size="mini"
            plain
            type="primary"
            :disabled="displayedUnread === 0"
            :loading="markingAll"
            @click="onMarkAllRead"
          >全部已读</van-button>
        </div>

        <van-pull-refresh v-model="refreshing" @refresh="onRefresh">
          <!-- 首屏加载 -->
          <div v-if="loading && !messages.length" class="notice-loading">
            <van-loading size="24" vertical>加载中…</van-loading>
          </div>

          <van-empty
            v-else-if="!messages.length"
            :description="error || '暂无消息'"
          >
            <template v-if="error">
              <van-button size="small" type="primary" round @click="onRefresh">重试</van-button>
            </template>
            <div v-else class="empty-tip">
              订单状态、系统通知会出现在这里。
            </div>
          </van-empty>

          <van-list
            v-else
            v-model:loading="loading"
            :finished="finished"
            :immediate-check="false"
            :finished-text="error ? '' : '没有更多了'"
            loading-text="加载中…"
            @load="messageStore.loadMore"
          >
            <div
              v-for="msg in messages"
              :key="msg.id"
              class="msg-item"
              :class="{ 'is-unread': !msg.read }"
              @click="onMessageClick(msg)"
            >
              <div class="msg-item__head">
                <i v-if="!msg.read" class="msg-item__dot" />
                <span class="msg-item__title">{{ msg.title }}</span>
                <van-tag :type="msg.type === 'ORDER' ? 'primary' : 'default'" plain>
                  {{ typeLabel(msg.type) }}
                </van-tag>
              </div>
              <div class="msg-item__content">{{ msg.content || '（无详细内容）' }}</div>
              <div class="msg-item__foot">
                <span v-if="msg.businessNo">{{ msg.businessNo }}</span>
                <span>{{ formatTime(msg.createdAt) }}</span>
              </div>
            </div>

            <!-- 加载更多失败：真实错误 + 重试（下拉刷新也可重试） -->
            <div v-if="error" class="notice-error">
              <span>{{ error }}</span>
              <van-button size="mini" type="primary" plain @click="onRefresh">重试</van-button>
            </div>
          </van-list>
        </van-pull-refresh>
      </template>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.message-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
}

.service-hero {
  background: linear-gradient(135deg, var(--mall-primary, var(--brand-500, #2f6bff)), #4facfe);
  padding: 24px 16px;
  display: flex;
  flex-direction: column;
  align-items: center;
  color: #fff;

  &__title { margin-top: 8px; font-size: 17px; font-weight: 600; }
  &__sub { margin-top: 4px; font-size: 12px; opacity: 0.85; }
}

.service-ask {
  margin: -16px 12px 0;
  background: var(--surface, #fff);
  border-radius: 8px;
  padding: 8px 0 12px;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.04);

  .van-button { width: calc(100% - 32px); margin: 8px 16px 0; }
}

.section {
  margin-top: 12px;
  background: var(--surface, #fff);

  .section-title {
    padding: 12px 16px 4px;
    font-size: 14px;
    color: #323233;
    font-weight: 600;
  }
}

.cell-icon { margin-right: 8px; color: var(--mall-primary, var(--brand-500, #2f6bff)); }

.tip {
  margin: 12px 16px;
  padding: 10px 12px;
  background: #fffbe8;
  color: #ed6a0c;
  font-size: 12px;
  line-height: 1.6;
  border-radius: 6px;
}

.empty-tip {
  margin-top: 8px;
  font-size: 12px;
  color: var(--text-3, #64748b);
  line-height: 1.7;
}

/* ── 消息 Tab ── */
.notice {
  padding-bottom: 12px;
}

.notice-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 16px;
  background: var(--surface, #fff);
  border-bottom: 1px solid #f2f3f5;

  &__count {
    font-size: 13px;
    color: var(--text-3, #64748b);
  }
}

.notice-loading {
  display: flex;
  justify-content: center;
  padding: 48px 0;
}

.msg-item {
  padding: 12px 16px;
  background: var(--surface, #fff);
  border-bottom: 1px solid #f5f6f8;

  &:active {
    background: #f7f8fa;
  }

  &__head {
    display: flex;
    align-items: center;
    gap: 6px;
  }

  &__dot {
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: #ee0a24;
    flex: 0 0 auto;
  }

  &__title {
    flex: 1;
    min-width: 0;
    font-size: 14px;
    color: var(--text-1, #0f172a);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  &__content {
    margin-top: 6px;
    font-size: 13px;
    line-height: 1.6;
    color: var(--text-2, #475569);
    display: -webkit-box;
    -webkit-line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }

  &__foot {
    margin-top: 8px;
    display: flex;
    justify-content: space-between;
    gap: 8px;
    font-size: 12px;
    color: var(--text-3, #94a3b8);
  }

  /* 未读：标题加粗（与红点同时出现，不只依赖颜色） */
  &.is-unread &__title {
    font-weight: 600;
  }
}

.notice-error {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 12px 16px;
  font-size: 12px;
  color: #ee0a24;
  background: #fff;
}
</style>
