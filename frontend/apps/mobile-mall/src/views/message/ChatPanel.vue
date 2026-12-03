<script setup lang="ts">
/**
 * 客服会话面板（商城「客服」Tab）。
 *
 * 买家、人工客服、AI 同事在同一个窗口：消息只有一个来源（后端会话），
 * 前端不区分「AI 消息」与「人工消息」的展示逻辑，只在气泡上显示发送人。
 *
 * 轮询而非 SSE：C 端页面生命周期短，5 秒轮询足够；接口失败如实提示，
 * 不伪造消息、不静默吞错。
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { showToast } from 'vant'
import { useUserStore } from '@/stores/user'
import { chatApi, type ChatConversation, type ChatMessage } from '@/api/chat'

const userStore = useUserStore()

const conversation = ref<ChatConversation | null>(null)
const messages = ref<ChatMessage[]>([])
const loading = ref(false)
const loadingMore = ref(false)
const sending = ref(false)
const error = ref('')
const input = ref('')
const listRef = ref<HTMLElement | null>(null)
const hasMore = ref(true)

const POLL_MS = 5000
let timer: number | undefined

const canSend = computed(() => input.value.trim().length > 0 && !sending.value)
const isLoggedIn = computed(() => userStore.isLoggedIn)

function errorText(err: any, fallback = '操作失败'): string {
  return err?.response?.data?.message || err?.response?.data?.msg || err?.message || fallback
}

function formatTime(raw?: string): string {
  if (!raw) return ''
  const s = String(raw).replace('T', ' ')
  return s.length >= 16 ? s.slice(5, 16) : s
}

/** 买家自己的气泡靠右；其他人（客服/AI/系统）靠左 */
function isMine(msg: ChatMessage): boolean {
  return msg.direction === 'IN'
}

function senderLabel(msg: ChatMessage): string {
  if (msg.senderType === 'AI') return msg.senderName ? `${msg.senderName}（AI）` : 'AI 同事'
  if (msg.senderType === 'SYSTEM') return '系统'
  return msg.senderName || '客服'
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

async function loadLatest(silent = false) {
  if (!isLoggedIn.value) return
  if (!silent) loading.value = true
  try {
    const [convRes, msgRes] = await Promise.all([
      chatApi.conversation(),
      chatApi.messages({ pageSize: 30 })
    ])
    conversation.value = convRes?.data ?? null
    mergeMessages((msgRes?.data?.records || []).slice())
    hasMore.value = (msgRes?.data?.records || []).length >= 30
    error.value = ''
    await chatApi.markRead().catch(() => undefined)
    await scrollToBottom()
  } catch (err: any) {
    error.value = errorText(err, '会话加载失败')
  } finally {
    loading.value = false
  }
}

async function loadMore() {
  if (loadingMore.value || !hasMore.value || !messages.value.length) return
  loadingMore.value = true
  const el = listRef.value
  const prevHeight = el?.scrollHeight || 0
  try {
    const first = messages.value[0]
    const res = await chatApi.messages({ beforeId: String(first.id), pageSize: 30 })
    const records = res?.data?.records || []
    hasMore.value = records.length >= 30
    if (records.length) {
      mergeMessages(records)
      await nextTick()
      if (el) el.scrollTop = el.scrollHeight - prevHeight
    }
  } catch (err: any) {
    showToast(errorText(err, '加载更多失败'))
  } finally {
    loadingMore.value = false
  }
}

function onScroll() {
  const el = listRef.value
  if (el && el.scrollTop <= 8) loadMore()
}

async function send() {
  if (!canSend.value) return
  const content = input.value.trim()
  const clientMsgId = `${Date.now()}-${Math.random().toString(36).slice(2, 10)}`
  sending.value = true
  try {
    const res = await chatApi.send(content, clientMsgId)
    input.value = ''
    const created = res?.data
    if (created) {
      mergeMessages([created])
    } else {
      await loadLatest(true)
    }
    await scrollToBottom()
  } catch (err: any) {
    // 失败不吞：保留输入内容，提示真实原因
    showToast(errorText(err, '发送失败'))
  } finally {
    sending.value = false
  }
}

function startPolling() {
  stopPolling()
  timer = window.setInterval(() => {
    if (document.visibilityState === 'visible' && isLoggedIn.value) {
      loadLatest(true)
    }
  }, POLL_MS)
}

function stopPolling() {
  if (timer !== undefined) {
    window.clearInterval(timer)
    timer = undefined
  }
}

watch(
  () => userStore.isLoggedIn,
  (logged) => {
    if (logged) {
      loadLatest()
      startPolling()
    } else {
      conversation.value = null
      messages.value = []
      stopPolling()
    }
  }
)

onMounted(() => {
  if (isLoggedIn.value) {
    loadLatest()
    startPolling()
  }
})

onBeforeUnmount(stopPolling)
</script>

<template>
  <div class="chat">
    <div v-if="!isLoggedIn" class="chat-empty">
      <van-empty description="登录后即可联系店铺客服" />
    </div>

    <template v-else>
      <div ref="listRef" class="chat-list" @scroll="onScroll">
        <div v-if="loading" class="chat-loading">
          <van-loading size="22" vertical>加载中…</van-loading>
        </div>

        <div v-else-if="error" class="chat-error">
          <span>{{ error }}</span>
          <van-button size="mini" type="primary" plain @click="loadLatest()">重试</van-button>
        </div>

        <div v-else-if="!messages.length" class="chat-empty">
          <van-empty description="有问题直接说，客服和 AI 同事会在这里回复你" />
        </div>

        <template v-else>
          <div v-if="loadingMore" class="chat-more">加载更早的消息…</div>
          <div
            v-for="msg in messages"
            :key="msg.id"
            class="bubble-row"
            :class="{ 'is-mine': isMine(msg) }"
          >
            <div class="bubble-meta">
              <span class="bubble-sender">{{ isMine(msg) ? '我' : senderLabel(msg) }}</span>
              <span class="bubble-time">{{ formatTime(msg.createdAt) }}</span>
            </div>
            <div class="bubble" :class="{ 'bubble--mine': isMine(msg) }">
              {{ msg.content }}
            </div>
          </div>
        </template>
      </div>

      <div class="composer">
        <van-field
          v-model="input"
          class="composer__input"
          type="textarea"
          rows="1"
          autosize
          maxlength="500"
          placeholder="输入消息…"
          @keydown.enter.exact.prevent="send"
        />
        <van-button
          type="primary"
          size="small"
          round
          :disabled="!canSend"
          :loading="sending"
          @click="send"
        >发送</van-button>
      </div>
    </template>
  </div>
</template>

<style scoped>
.chat {
  display: flex;
  flex-direction: column;
  min-height: calc(100vh - 46px);
  background: var(--surface-sunken);
}

.chat-list {
  flex: 1;
  overflow-y: auto;
  padding: 12px 12px 80px;
  -webkit-overflow-scrolling: touch;
}

.chat-loading,
.chat-more {
  padding: 16px 0;
  text-align: center;
  font-size: 12px;
  color: var(--text-3);
}

.chat-empty {
  padding-top: 40px;
}

.chat-error {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 16px;
  font-size: 12px;
  color: var(--danger-500);
}

.bubble-row {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  margin-bottom: 14px;
}

.bubble-row.is-mine {
  align-items: flex-end;
}

.bubble-meta {
  display: flex;
  gap: 6px;
  font-size: 11px;
  color: var(--text-3);
  margin-bottom: 4px;
}

.bubble {
  max-width: 78%;
  padding: 9px 12px;
  border-radius: var(--radius-md);
  background: var(--surface);
  color: var(--text-1);
  font-size: 14px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-word;
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.05);
}

.bubble--mine {
  background: var(--mall-primary, var(--brand-500));
  color: #fff;
}

.composer {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  display: flex;
  align-items: flex-end;
  gap: 8px;
  padding: 8px 12px calc(8px + env(safe-area-inset-bottom));
  background: var(--surface);
  border-top: 1px solid var(--border-subtle);
}

.composer__input {
  flex: 1;
  padding: 6px 10px;
  background: var(--surface-sunken);
  border-radius: var(--radius-control);
}
</style>
