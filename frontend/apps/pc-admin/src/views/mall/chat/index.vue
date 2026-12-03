<script setup lang="ts">
/**
 * 客服工作台（交易 → 商城管理 → 客户会话）。
 *
 * 买家、人工、AI 同一条会话线程：这里看到的每条消息都来自后端会话，
 * AI 的回复与人工回复在数据结构上没有区别，只在发送人上标注。
 *
 * 人工回复成功后，后端会关闭该会话中 AI 尚未完成的委托（AI 退场）。
 * AI 应答节奏（上班/下班延迟、人工等待、下班提示语）在同一页面右侧弹窗配置。
 */
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import { mallChatApi, type ChatAiRule, type ChatConversation, type ChatMessage } from '@/api/mall-chat'

const route = useRoute()
const router = useRouter()

const conversations = ref<ChatConversation[]>([])
const total = ref(0)
const listLoading = ref(false)
const unreadOnly = ref(false)
const keyword = ref('')
const unreadCount = ref(0)

const current = ref<ChatConversation | null>(null)
const messages = ref<ChatMessage[]>([])
const msgLoading = ref(false)
const hasMore = ref(true)
const sending = ref(false)
const draft = ref('')
const listRef = ref<HTMLElement | null>(null)

const ruleVisible = ref(false)
const ruleSaving = ref(false)
const rule = reactive<ChatAiRule>({
  enabled: true,
  workStart: '09:00',
  workEnd: '18:00',
  workDelaySeconds: 20,
  offDelaySeconds: 3600,
  humanWaitSeconds: 300,
  offHoursNotice: ''
})

const POLL_MS = 5000
let timer: number | undefined

const currentId = computed(() => current.value?.id || '')
const canSend = computed(() => draft.value.trim().length > 0 && !sending.value)

function errText(err: any, fallback = '操作失败'): string {
  return err?.response?.data?.message || err?.message || fallback
}

function formatTime(raw?: string): string {
  if (!raw) return ''
  const s = String(raw).replace('T', ' ')
  const today = new Date()
  const ymd = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, '0')}-${String(today.getDate()).padStart(2, '0')}`
  return s.startsWith(ymd) ? s.slice(11, 16) : s.slice(5, 16)
}

function senderLabel(m: ChatMessage): string {
  if (m.senderType === 'AI') return `${m.senderName || 'AI'}（AI）`
  if (m.senderType === 'SYSTEM') return '系统'
  return m.senderName || '客服'
}

async function loadConversations(silent = false) {
  if (!silent) listLoading.value = true
  try {
    const res = await mallChatApi.conversations({
      pageNum: 1,
      pageSize: 100,
      keyword: keyword.value || undefined,
      unreadOnly: unreadOnly.value
    })
    const data: any = res.data
    conversations.value = data?.records || []
    total.value = Number(data?.total || 0)
    const cnt = await mallChatApi.unreadCount()
    unreadCount.value = Number(cnt.data?.unreadCount || 0)
  } catch (err: any) {
    if (!silent) message.error(errText(err, '会话列表加载失败'))
  } finally {
    listLoading.value = false
  }
}

function mergeMessages(incoming: ChatMessage[]) {
  if (!incoming.length) return
  const byId = new Map<string, ChatMessage>()
  for (const m of messages.value) byId.set(String(m.id), m)
  for (const m of incoming) byId.set(String(m.id), m)
  messages.value = Array.from(byId.values()).sort((a, b) => {
    const ai = BigInt(String(a.id))
    const bi = BigInt(String(b.id))
    return ai < bi ? -1 : ai > bi ? 1 : 0
  })
}

async function scrollToBottom() {
  await nextTick()
  const el = listRef.value
  if (el) el.scrollTop = el.scrollHeight
}

async function loadMessages(silent = false) {
  if (!currentId.value) return
  if (!silent) msgLoading.value = true
  try {
    const res = await mallChatApi.messages(currentId.value, { pageSize: 50 })
    const data: any = res.data
    mergeMessages(data?.records || [])
    hasMore.value = (data?.records || []).length >= 50
    if (!silent) await scrollToBottom()
  } catch (err: any) {
    if (!silent) message.error(errText(err, '消息加载失败'))
  } finally {
    msgLoading.value = false
  }
}

async function loadMore() {
  if (!currentId.value || !messages.value.length || !hasMore.value) return
  const el = listRef.value
  const prevHeight = el?.scrollHeight || 0
  try {
    const res = await mallChatApi.messages(currentId.value, {
      beforeId: String(messages.value[0].id),
      pageSize: 50
    })
    const records: ChatMessage[] = (res.data as any)?.records || []
    hasMore.value = records.length >= 50
    if (records.length) {
      mergeMessages(records)
      await nextTick()
      if (el) el.scrollTop = el.scrollHeight - prevHeight
    }
  } catch (err: any) {
    message.error(errText(err, '加载更多失败'))
  }
}

function onScroll() {
  const el = listRef.value
  if (el && el.scrollTop <= 8) loadMore()
}

async function selectConversation(conv: ChatConversation) {
  current.value = conv
  messages.value = []
  hasMore.value = true
  router.replace({ path: '/mall/chat', query: { id: conv.id } })
  await loadMessages()
  await mallChatApi.markRead(conv.id).catch(() => undefined)
  conv.staffUnread = 0
  loadConversations(true)
}

async function send() {
  if (!canSend.value || !currentId.value) return
  sending.value = true
  try {
    const res = await mallChatApi.reply(currentId.value, draft.value.trim())
    draft.value = ''
    if (res.data) mergeMessages([res.data])
    await scrollToBottom()
    await loadConversations(true)
  } catch (err: any) {
    message.error(errText(err, '发送失败'))
  } finally {
    sending.value = false
  }
}

async function openRule() {
  ruleVisible.value = true
  try {
    const res = await mallChatApi.getRule()
    Object.assign(rule, res.data || {})
  } catch (err: any) {
    message.error(errText(err, '规则加载失败'))
  }
}

async function saveRule() {
  ruleSaving.value = true
  try {
    await mallChatApi.saveRule({ ...rule })
    message.success('AI 应答规则已保存')
    ruleVisible.value = false
  } catch (err: any) {
    message.error(errText(err, '保存失败'))
  } finally {
    ruleSaving.value = false
  }
}

function pickFromRoute() {
  const id = String(route.query.id || '')
  if (!id) return
  const found = conversations.value.find(c => String(c.id) === id)
  if (found) selectConversation(found)
}

function startPolling() {
  stopPolling()
  timer = window.setInterval(() => {
    if (document.visibilityState !== 'visible') return
    loadConversations(true)
    if (currentId.value) loadMessages(true)
  }, POLL_MS)
}

function stopPolling() {
  if (timer !== undefined) {
    window.clearInterval(timer)
    timer = undefined
  }
}

watch(unreadOnly, () => loadConversations())

onMounted(async () => {
  await loadConversations()
  pickFromRoute()
  startPolling()
})

onBeforeUnmount(stopPolling)
</script>

<template>
  <div class="chat-workbench">
    <!-- ═══ 左：会话列表 ═══ -->
    <aside class="side">
      <div class="side__head">
        <div class="side__title">
          客户会话
          <a-badge :count="unreadCount" :overflow-count="99" />
        </div>
        <div class="side__filters">
          <a-input
            v-model:value="keyword"
            size="small"
            placeholder="搜索客户/消息"
            allow-clear
            @press-enter="loadConversations()"
            @change="!keyword && loadConversations()"
          />
          <label class="side__unread">
            <a-switch v-model:checked="unreadOnly" size="small" />
            <span>只看未读</span>
          </label>
        </div>
      </div>

      <div class="side__list">
        <a-spin :spinning="listLoading">
          <div
            v-for="c in conversations"
            :key="c.id"
            class="conv"
            :class="{ 'is-active': String(c.id) === currentId }"
            @click="selectConversation(c)"
          >
            <div class="conv__head">
              <span class="conv__name">{{ c.buyerName || '买家' }}</span>
              <span class="conv__time">{{ formatTime(c.lastMessageAt) }}</span>
            </div>
            <div class="conv__bottom">
              <span class="conv__preview">{{ c.lastMessagePreview || '（暂无消息）' }}</span>
              <a-badge v-if="c.staffUnread" :count="c.staffUnread" />
            </div>
          </div>
          <a-empty v-if="!conversations.length && !listLoading" :description="`暂无会话（共 ${total} 条）`" />
        </a-spin>
      </div>
    </aside>

    <!-- ═══ 右：对话窗口 ═══ -->
    <section class="pane">
      <template v-if="current">
        <header class="pane__head">
          <div>
            <div class="pane__name">{{ current.buyerName || '买家' }}</div>
            <div class="pane__hint">
              {{ current.status === 'CLOSED' ? '会话已关闭' : '会话进行中' }} ·
              人工与 AI 同事都会在这里回复
            </div>
          </div>
          <a-button size="small" @click="openRule">AI 应答规则</a-button>
        </header>

        <div ref="listRef" class="pane__body" @scroll="onScroll">
          <a-spin :spinning="msgLoading">
            <a-empty v-if="!messages.length && !msgLoading" description="还没有消息，发一条试试" />
            <div
              v-for="m in messages"
              :key="m.id"
              class="msg"
              :class="m.direction === 'OUT' ? 'msg--out' : 'msg--in'"
            >
              <div class="msg__meta">
                <span>{{ m.direction === 'OUT' ? senderLabel(m) : (m.senderName || '买家') }}</span>
                <span>{{ formatTime(m.createdAt) }}</span>
              </div>
              <div class="msg__bubble">{{ m.content }}</div>
            </div>
          </a-spin>
        </div>

        <footer class="pane__composer">
          <a-textarea
            v-model:value="draft"
            :rows="2"
            :maxlength="500"
            placeholder="输入回复内容，Enter 发送 / Shift+Enter 换行"
            @press-enter.exact.prevent="send"
          />
          <a-button type="primary" :disabled="!canSend" :loading="sending" @click="send">
            发送
          </a-button>
        </footer>
      </template>

      <div v-else class="pane__empty">
        <a-empty description="从左侧选择一条客户会话" />
      </div>
    </section>

    <!-- ═══ AI 应答规则（租户级配置） ═══ -->
    <a-modal
      v-model:open="ruleVisible"
      title="AI 应答规则（当前租户）"
      :confirm-loading="ruleSaving"
      ok-text="保存"
      @ok="saveRule"
    >
      <a-form layout="vertical" class="rule-form">
        <a-form-item label="启用 AI 同事">
          <a-switch v-model:checked="rule.enabled" />
          <span class="rule-hint">关闭后客户消息只进人工队列</span>
        </a-form-item>
        <a-form-item label="上班时段">
          <a-input v-model:value="rule.workStart" placeholder="09:00" style="width: 100px" />
          <span class="rule-sep">至</span>
          <a-input v-model:value="rule.workEnd" placeholder="18:00" style="width: 100px" />
        </a-form-item>
        <a-form-item label="上班时，买家消息后多久交给 AI（秒）">
          <a-input-number v-model:value="rule.workDelaySeconds" :min="0" :max="86400" />
        </a-form-item>
        <a-form-item label="下班时，买家消息后多久交给 AI（秒）">
          <a-input-number v-model:value="rule.offDelaySeconds" :min="0" :max="86400" />
        </a-form-item>
        <a-form-item label="人工同事刚回复过，AI 至少等待（秒）">
          <a-input-number v-model:value="rule.humanWaitSeconds" :min="0" :max="86400" />
        </a-form-item>
        <a-form-item label="下班自动提示语（留空则不发送）">
          <a-textarea
            v-model:value="rule.offHoursNotice"
            :rows="2"
            :maxlength="300"
            placeholder="例如：已下班，客服会在上班后第一时间回复您。"
          />
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<style scoped>
.chat-workbench {
  display: flex;
  height: calc(100vh - 100px);
  min-height: 520px;
  background: var(--surface);
  border-radius: var(--radius-sm);
  overflow: hidden;
  box-shadow: 0 1px 3px rgba(15, 23, 42, 0.06);
}

.side {
  width: 300px;
  border-right: 1px solid var(--border-subtle);
  display: flex;
  flex-direction: column;
}

.side__head {
  padding: 12px;
  border-bottom: 1px solid var(--border-subtle);
}

.side__title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
  margin-bottom: 8px;
}

.side__filters {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.side__unread {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--text-3);
}

.side__list {
  flex: 1;
  overflow-y: auto;
}

.conv {
  padding: 10px 12px;
  border-bottom: 1px solid var(--border-subtle);
  cursor: pointer;
}

.conv:hover,
.conv.is-active {
  background: #f0f6ff;
}

.conv__head,
.conv__bottom {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.conv__name {
  font-size: 14px;
  font-weight: 500;
  color: var(--text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.conv__time {
  font-size: 12px;
  color: var(--text-4);
  flex: 0 0 auto;
}

.conv__bottom {
  margin-top: 4px;
}

.conv__preview {
  font-size: 12px;
  color: var(--text-3);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.pane {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.pane__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 16px;
  border-bottom: 1px solid var(--border-subtle);
}

.pane__name {
  font-size: 15px;
  font-weight: 600;
}

.pane__hint {
  font-size: 12px;
  color: var(--text-4);
  margin-top: 2px;
}

.pane__body {
  flex: 1;
  overflow-y: auto;
  padding: 16px;
  background: #fafbfc;
}

.msg {
  display: flex;
  flex-direction: column;
  margin-bottom: 14px;
  align-items: flex-start;
}

.msg--out {
  align-items: flex-end;
}

.msg__meta {
  display: flex;
  gap: 6px;
  font-size: 11px;
  color: var(--text-4);
  margin-bottom: 4px;
}

.msg__bubble {
  max-width: 70%;
  padding: 8px 12px;
  border-radius: var(--radius-lg);
  background: var(--surface);
  color: var(--text-1);
  font-size: 14px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
  border: 1px solid var(--border-subtle);
}

.msg--out .msg__bubble {
  background: var(--brand-500);
  border-color: var(--brand-500);
  color: #fff;
}

.pane__composer {
  display: flex;
  gap: 8px;
  align-items: flex-end;
  padding: 12px 16px;
  border-top: 1px solid var(--border-subtle);
}

.pane__empty {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
}

.rule-form :deep(.ant-form-item) {
  margin-bottom: 12px;
}

.rule-hint {
  margin-left: 8px;
  font-size: 12px;
  color: var(--text-4);
}

.rule-sep {
  margin: 0 8px;
  color: var(--text-4);
}
</style>
