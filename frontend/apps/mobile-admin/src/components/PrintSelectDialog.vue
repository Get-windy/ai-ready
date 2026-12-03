<template>
  <van-popup
    v-model:show="visible"
    position="fullscreen"
    class="print-screen"
    :close-on-popstate="true"
    @closed="cleanup"
  >
    <div class="print-head">
      <span class="print-title">打印预览</span>
      <van-icon
        name="cross"
        role="button"
        tabindex="0"
        aria-label="关闭打印预览"
        @click="close"
        @keyup.enter="close"
      />
    </div>

    <van-cell-group inset class="print-toolbar">
      <van-field
        :model-value="templateLabel"
        readonly
        is-link
        label="打印模板"
        @click="openTemplateSheet"
      />
    </van-cell-group>

    <div v-if="loadNotice" class="print-notice">
      <span>{{ loadNotice }}</span>
      <button type="button" class="notice-retry" @click="reload">重试</button>
    </div>

    <div ref="previewContainerRef" class="print-body">
      <div v-if="previewHtml" class="preview-stage" :style="previewStageStyle">
        <iframe
          ref="previewFrameRef"
          class="preview-frame"
          :srcdoc="previewHtml"
          :style="previewFrameStyle"
          title="打印预览"
          @load="onPreviewFrameLoad"
        />
      </div>
      <div v-if="loading || rendering" class="preview-loading">
        <van-loading vertical>{{ loading ? '加载打印配置…' : '正在生成预览…' }}</van-loading>
      </div>
      <div v-else-if="!previewHtml" class="preview-empty">
        <van-icon name="printer" size="40" />
        <p>{{ previewError || '暂无预览内容' }}</p>
        <van-button
          round
          size="small"
          type="primary"
          plain
          @click="renderPreview"
        >
          重新加载预览
        </van-button>
      </div>
    </div>

    <!-- 第一步只做本地预览；点「打印」才进入第二步选打印端 -->
    <div class="print-foot">
      <van-button
        block
        round
        type="primary"
        :disabled="!previewHtml || rendering || loading"
        @click="openPrintStep"
      >
        打印
      </van-button>
    </div>

    <van-action-sheet
      v-model:show="templateSheetVisible"
      :actions="templateActions"
      :description="templates.length ? '' : '未获取到已发布模板，将使用系统默认模板'"
      cancel-text="取消"
      close-on-click-action
      @select="onTemplateSelect"
    />

    <!-- 第二步：选打印端 + 份数，确认后才真正下发打印任务 -->
    <van-popup
      v-model:show="printSheetVisible"
      position="bottom"
      round
      closeable
      :style="{ maxHeight: '78%' }"
    >
      <div class="print-sheet">
        <h3 class="sheet-title">选择打印端</h3>

        <van-loading v-if="chainLoading" class="sheet-loading" vertical>加载打印端…</van-loading>

        <template v-else>
          <van-radio-group v-model="chainId">
            <van-cell-group inset>
              <van-cell
                v-for="c in chains"
                :key="c.chainId"
                :title="c.chainName || `打印链 ${c.chainId}`"
                :label="chainLabel(c)"
                clickable
                @click="chainId = c.chainId"
              >
                <template #right-icon>
                  <van-radio :name="c.chainId" />
                </template>
              </van-cell>
            </van-cell-group>
          </van-radio-group>

          <div v-if="chainError" class="sheet-error">
            {{ chainError }}
          </div>
          <van-empty
            v-else-if="!chains.length"
            image-size="56"
            description="该页面未配置启用的打印端，请先在 PC 端「打印管理 → 打印链路」配置"
          />

          <div class="sheet-copies">
            <span>份数</span>
            <van-stepper
              v-model="copies"
              :min="1"
              :max="99"
              integer
              button-size="24"
              input-width="34"
            />
          </div>

          <div class="sheet-actions">
            <van-button
              block
              round
              type="primary"
              :loading="submitting"
              :disabled="!chainId || submitting"
              @click="submit"
            >
              发送到打印客户端（{{ copies }} 份）
            </van-button>
          </div>
        </template>
      </div>
    </van-popup>
  </van-popup>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { showSuccessToast, showToast } from 'vant'
import { api, unwrap } from '@/api'
import { useUserStore } from '@/stores/user'

const props = defineProps<{
  pageCode: string
  documentId: string
  documentNo?: string
}>()

const userStore = useUserStore()

const visible = ref(false)
const loading = ref(false)
const submitting = ref(false)
const rendering = ref(false)

const templates = ref<any[]>([])
const chains = ref<any[]>([])
const templateId = ref<number | null>(null)
const chainId = ref<number | null>(null)
const copies = ref(1)

const templateSheetVisible = ref(false)
const printSheetVisible = ref(false)
const chainLoading = ref(false)
const chainError = ref('')

/**
 * 预览用 iframe(srcdoc)，与 PC 端同一套做法：
 * · 渲染结果是完整 HTML 文档，v-html 会把模板样式泄漏到整个弹窗；
 * · srcdoc 在 iOS/Android WebView 都能直接加载，比 blob: URL 少一层兼容性风险。
 */
const previewHtml = ref('')
const previewError = ref('')
const loadNotice = ref('')

/** 预览自适应：按内容原生尺寸缩放，手机窄屏也能看到整页 */
const previewContainerRef = ref<HTMLElement | null>(null)
const previewFrameRef = ref<HTMLIFrameElement | null>(null)
const previewNatural = ref({ width: 0, height: 0 })
const previewScale = ref(1)
let previewResizeObserver: ResizeObserver | null = null

const previewFrameStyle = computed(() => {
  const { width, height } = previewNatural.value
  if (!width || !height) return { width: '100%', height: '60vh', minHeight: '320px', border: '0' }
  return {
    width: `${width}px`,
    height: `${height}px`,
    border: '0',
    transform: `scale(${previewScale.value})`,
    transformOrigin: 'top left',
  }
})

/** transform 不改变布局，外层要撑出缩放后的实际尺寸 */
const previewStageStyle = computed(() => {
  const { width, height } = previewNatural.value
  if (!width || !height) return {}
  return {
    width: `${Math.ceil(width * previewScale.value)}px`,
    height: `${Math.ceil(height * previewScale.value)}px`,
  }
})

const chainLabel = (c: any) => {
  const count = Array.isArray(c.items) ? c.items.length : 0
  return `${c.status === 'ENABLED' || c.status === '1' ? '启用' : c.status || ''}${count ? ` · ${count} 个节点` : ''}`
}

const currentTemplate = computed(() =>
  templates.value.find(t => Number(t.templateId) === Number(templateId.value))
)

const templateLabel = computed(() => {
  if (currentTemplate.value) return currentTemplate.value.templateName || `模板 ${templateId.value}`
  return '系统默认模板'
})

const currentChain = computed(() =>
  chains.value.find(c => Number(c.chainId) === Number(chainId.value))
)

const templateActions = computed(() => {
  if (!templates.value.length) return []
  return templates.value.map(t => ({
    name: t.templateName || `模板 ${t.templateId}`,
    subname: `${t.paperSize || 'A4'}${t.isDefault ? ' · 默认' : ''}${Number(t.templateId) === Number(templateId.value) ? ' · 当前' : ''}`,
    value: t.templateId,
  }))
})

function resetPreview() {
  previewHtml.value = ''
  previewError.value = ''
  previewNatural.value = { width: 0, height: 0 }
  previewScale.value = 1
}

function cleanup() {
  resetPreview()
  rendering.value = false
  printSheetVisible.value = false
  chainLoading.value = false
  chainError.value = ''
  previewResizeObserver?.disconnect()
  previewResizeObserver = null
}

function updatePreviewScale() {
  const container = previewContainerRef.value
  const { width } = previewNatural.value
  if (!container || !width) {
    previewScale.value = 1
    return
  }
  const available = Math.max(container.clientWidth - 16, 200)
  previewScale.value = Math.min(1, available / width)
}

/** iframe 加载完成后量内容尺寸；宽度落到原生值后可能重新折行，再量一次高度 */
function onPreviewFrameLoad() {
  const doc = previewFrameRef.value?.contentDocument
  if (!doc) return
  const root = doc.documentElement
  const body = doc.body
  const width = Math.max(root?.scrollWidth || 0, body?.scrollWidth || 0)
  const height = Math.max(root?.scrollHeight || 0, body?.scrollHeight || 0)
  if (!width || !height) return
  previewNatural.value = { width, height }
  updatePreviewScale()
  ensurePreviewObserver()
  window.setTimeout(() => {
    const again = previewFrameRef.value?.contentDocument
    if (!again) return
    const h = Math.max(again.documentElement?.scrollHeight || 0, again.body?.scrollHeight || 0)
    if (h > 0 && Math.abs(h - previewNatural.value.height) > 2) {
      previewNatural.value = { ...previewNatural.value, height: h }
      updatePreviewScale()
    }
  }, 60)
}

function ensurePreviewObserver() {
  if (!previewContainerRef.value || typeof ResizeObserver === 'undefined') return
  if (previewResizeObserver) return
  previewResizeObserver = new ResizeObserver(() => updatePreviewScale())
  previewResizeObserver.observe(previewContainerRef.value)
}

/** 模板列表是「可选能力」：只有 print:format:view 也能用系统默认模板预览 */
function canUse(code: string) {
  const permissions = userStore.user?.permissions || []
  // 权限尚未回填时先尝试请求，接口侧仍会兜底鉴权
  if (!permissions.length) return true
  return permissions.includes(code) || permissions.includes('*')
}

/** 第一步：只加载模板并渲染预览，不碰打印端 */
async function load() {
  loading.value = true
  loadNotice.value = ''
  templates.value = []
  templateId.value = null

  const canListTemplates = canUse('print:template:list')
  if (!canListTemplates) {
    loadNotice.value = '当前角色无模板列表权限，将使用系统默认模板预览'
    loading.value = false
    return
  }
  try {
    const res: any = await api.print.getDocumentTemplates(props.pageCode)
    const tplData = unwrap(res) || {}
    templates.value = Array.isArray(tplData.templates) ? tplData.templates : []
    templateId.value = tplData.defaultTemplateId || templates.value[0]?.templateId || null
  } catch {
    loadNotice.value = '未获取到模板列表，将使用系统默认模板预览'
  } finally {
    loading.value = false
  }
}

/** 第二步才加载打印端：预览阶段不需要它 */
async function loadChains() {
  chainLoading.value = true
  chainError.value = ''
  try {
    const res: any = await api.print.getChains({ page: 1, size: 50, pageCode: props.pageCode })
    const page = unwrap(res) || {}
    const records = Array.isArray(page.records) ? page.records : Array.isArray(page) ? page : []
    chains.value = records.filter((c: any) => c.status === 'ENABLED' || c.status === '1')
    chainId.value = chains.value[0]?.chainId || null
  } catch (e: any) {
    chainError.value = e?.response?.data?.message || e?.message || '打印端加载失败'
  } finally {
    chainLoading.value = false
  }
}

async function openPrintStep() {
  if (!canUse('print:task:execute') || !canUse('print:chain:list')) {
    showToast('当前角色没有远程打印权限，可先预览后联系管理员授权')
    return
  }
  printSheetVisible.value = true
  if (chains.value.length) return
  await loadChains()
}

async function renderPreview() {
  if (!props.documentId) {
    previewError.value = '缺少单据信息，无法预览'
    return
  }
  rendering.value = true
  previewError.value = ''
  resetPreview()
  try {
    const res: any = await api.print.renderDocument(props.pageCode, props.documentId, templateId.value)
    const data = unwrap(res) || {}
    const html = String(data.html || '')
    // 用户可能已关闭弹窗：不要再落一份无用的 HTML
    if (!visible.value) return
    if (!html) {
      previewError.value = '预览内容为空，请检查模板与单据数据'
      return
    }
    previewHtml.value = html
  } catch (e: any) {
    if (!visible.value) return
    previewError.value = e?.response?.data?.message || e?.message || '预览生成失败'
  } finally {
    rendering.value = false
  }
}

async function open() {
  visible.value = true
  printSheetVisible.value = false
  chains.value = []
  chainId.value = null
  chainError.value = ''
  resetPreview()
  await load()
  await renderPreview()
}

async function reload() {
  if (loading.value) return
  chains.value = []
  chainId.value = null
  chainError.value = ''
  resetPreview()
  await load()
  await renderPreview()
}

function close() {
  printSheetVisible.value = false
  visible.value = false
}

function openTemplateSheet() {
  if (!templates.value.length) {
    showToast('暂无可用模板，将使用系统默认模板')
    return
  }
  templateSheetVisible.value = true
}

function onTemplateSelect(action: any) {
  templateSheetVisible.value = false
  if (action?.value === undefined || action.value === null) return
  if (Number(action.value) === Number(templateId.value)) return
  templateId.value = Number(action.value)
  void renderPreview()
}

async function submit() {
  if (!chainId.value) {
    showToast('请先选择打印端')
    return
  }
  const userId = String(userStore.user?.id || '')
  const tenantId = String(userStore.tenantId || '')
  if (!userId || !tenantId) {
    showToast('登录信息未就绪，请重新登录后再试')
    return
  }
  submitting.value = true
  try {
    let chain: any = currentChain.value
    if (!Array.isArray(chain?.items) || !chain.items.length) {
      const detail: any = await api.print.getChain(String(chainId.value))
      chain = unwrap(detail) || chain
    }
    const items = Array.isArray(chain?.items) ? chain.items : []
    const steps = items.map((it: any) => Number(it.stepOrder)).filter((n: number) => Number.isFinite(n))
    const startStep = steps.length ? Math.min(...steps) : 0
    const endStep = steps.length ? Math.max(...steps) : 0

    const res: any = await api.print.executeChain({
      chainId: Number(chainId.value),
      dataJson: {},
      pageCode: props.pageCode,
      documentType: props.pageCode,
      documentId: props.documentId,
      documentNo: props.documentNo,
      startStep,
      endStep,
      copies: copies.value,
    }, userId, tenantId)
    const tasks = unwrap(res)
    const count = Array.isArray(tasks) ? tasks.length : 0
    showSuccessToast(count ? `已分发 ${count} 个打印任务` : '已发送到打印客户端')
    printSheetVisible.value = false
    visible.value = false
  } catch (e: any) {
    showToast(e?.response?.data?.message || e?.message || '打印提交失败')
  } finally {
    submitting.value = false
  }
}

onBeforeUnmount(cleanup)

defineExpose({ open })
</script>

<style scoped lang="scss">
.print-screen {
  display: flex;
  flex-direction: column;
  height: 100vh;
  height: 100dvh;
  background: var(--surface-sunken);
}

.print-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-shrink: 0;
  padding: calc(10px + env(safe-area-inset-top, 0px)) 16px 10px;
  background: var(--surface);
  border-bottom: 1px solid var(--border-subtle);
  font-size: 16px;
  font-weight: 650;
  color: var(--text-1);
}

.print-toolbar {
  flex-shrink: 0;
  margin: 10px 12px 0;
  border-radius: var(--radius-lg);
  overflow: hidden;

  :deep(.van-field__label) {
    width: 4.6em;
    color: var(--text-2);
  }

  :deep(.van-field__control) {
    color: var(--text-1);
  }

  :deep(.van-cell) {
    padding-top: 11px;
    padding-bottom: 11px;
  }
}

.print-notice {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
  margin: 8px 12px 0;
  padding: 7px 10px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--warning-600);
  background: var(--warning-50);
  border: 1px solid color-mix(in srgb, var(--warning-500) 30%, transparent);
  border-radius: var(--radius-md);

  span {
    flex: 1;
  }
}

.notice-retry {
  flex-shrink: 0;
  padding: 2px 8px;
  font-size: 12px;
  color: var(--warning-600);
  background: var(--surface);
  border: 1px solid color-mix(in srgb, var(--warning-500) 40%, transparent);
  border-radius: var(--radius-sm);
  cursor: pointer;
}

.print-body {
  position: relative;
  flex: 1;
  min-height: 0;
  margin: 10px 12px;
  overflow: auto;
  background: var(--surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-card);
}

.preview-stage {
  margin: 8px auto;
  overflow: hidden;
}

.preview-frame {
  display: block;
  border: 0;
  background: #fff;
}

.preview-loading {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  background: color-mix(in srgb, var(--surface) 82%, transparent);
  backdrop-filter: blur(2px);
}

.preview-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  height: 100%;
  gap: 10px;
  padding: 24px;
  text-align: center;
  color: var(--text-3);

  p {
    margin: 0;
    font-size: 13px;
    line-height: 1.5;
  }
}

.print-foot {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
  padding: 10px 12px calc(10px + env(safe-area-inset-bottom, 0px));
  background: var(--surface);
  border-top: 1px solid var(--border-subtle);

  :deep(.van-button) {
    flex: 1;
  }
}

/* 第二步：选打印端 */
.print-sheet {
  padding: 20px 16px calc(20px + env(safe-area-inset-bottom, 0px));
  overflow-y: auto;
}

.sheet-title {
  margin: 0 0 14px;
  font-size: 17px;
  font-weight: 650;
  text-align: center;
  color: var(--text-1);
}

.sheet-loading {
  padding: 32px 0;
}

.sheet-error {
  margin: 12px 8px;
  padding: 8px 10px;
  font-size: 13px;
  line-height: 1.5;
  color: var(--danger-600);
  background: color-mix(in srgb, var(--danger-500) 8%, transparent);
  border-radius: var(--radius-md);
}

.sheet-copies {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: 16px 8px 0;
  padding: 0 8px;
  font-size: 14px;
  color: var(--text-2);
}

.sheet-actions {
  padding: 20px 0 0;
}
</style>
