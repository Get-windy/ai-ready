<template>
  <a-modal
    v-model:open="visible"
    title="打印"
    :width="1080"
    :footer="null"
    :closable="true"
    :mask-closable="false"
    wrap-class-name="print-dialog-wrap"
    @cancel="handleClose"
  >
    <div class="print-dialog-body">
      <!-- 左侧：选项区 -->
      <div class="print-options">
        <div class="option-group">
          <label class="option-label">打印模板</label>
          <a-select
            v-model:value="selectedTemplateId"
            placeholder="选择打印模板"
            style="width: 100%"
            :loading="loadingTemplates"
            :disabled="alwaysUseTemplate && !!selectedTemplateId"
            @change="handleTemplateChange"
          >
            <a-select-option
              v-for="tpl in templates"
              :key="tpl.templateId"
              :value="tpl.templateId"
            >
              {{ tpl.templateName }}
              <a-tag
                v-if="tpl.isDefault"
                color="blue"
                size="small"
              >
                默认
              </a-tag>
            </a-select-option>
          </a-select>
          <!-- 空态：不只解释原因，还给出「初始化当前页面模板」「打开设计器」两个可执行出口 -->
          <div
            v-if="!loadingTemplates && !templates.length"
            class="option-empty"
          >
            <div class="option-hint">
              该页面还没有已发布的单据打印模板。可先初始化平台内置模板，
              或直接打开设计器自定义模板；同一租户内的模板在 PC / PDA / 移动端共享。
            </div>
            <a-button
              type="primary"
              size="small"
              block
              :loading="seeding"
              @click="handleInitTemplates"
            >
              <template #icon>
                <ThunderboltOutlined />
              </template>
              初始化当前页面模板
            </a-button>
            <a-button
              size="small"
              block
              @click="handleOpenDesigner"
            >
              <template #icon>
                <EditOutlined />
              </template>
              打开设计器
            </a-button>
          </div>
        </div>

        <div class="option-group">
          <label class="option-label">打印模式</label>
          <a-radio-group
            v-model:value="printMode"
            button-style="solid"
            size="small"
          >
            <a-radio-button value="local">
              本地打印
            </a-radio-button>
            <!-- 「打印设置 → 远程打印」关闭时禁用该模式（配置真实生效，不是装饰） -->
            <a-radio-button
              value="remote"
              :disabled="remoteDisabled"
            >
              远程打印
            </a-radio-button>
          </a-radio-group>
          <div
            v-if="remoteDisabled"
            class="option-hint"
          >
            远程打印已在「打印设置」中关闭
          </div>
        </div>

        <!-- 远程目标：链路节点多选 / 无链时在线客户端多选（组件内部读取当前 pageCode 的链） -->
        <RemoteTargetSelect
          v-if="printMode === 'remote'"
          ref="remoteSelectRef"
          :page-code="pageCode"
        />

        <div class="option-group">
          <label class="option-label">打印份数</label>
          <a-input-number
            v-model:value="copies"
            :min="1"
            :max="99"
            size="small"
            style="width: 100%"
          />
        </div>

        <div class="option-group">
          <label class="option-label">页面范围</label>
          <a-radio-group
            v-model:value="pageRangeType"
            size="small"
          >
            <a-radio value="all">
              全部
            </a-radio>
            <a-radio value="custom">
              指定页
            </a-radio>
          </a-radio-group>
          <a-input
            v-if="pageRangeType === 'custom'"
            v-model:value="pageRangeInput"
            size="small"
            placeholder="如 1,3,5-12"
            allow-clear
          />
          <div
            v-if="pageRangeType === 'custom' && printMode === 'remote'"
            class="option-hint"
          >
            远程打印由客户端整单输出，页码范围只对本地打印生效
          </div>
        </div>

        <!-- 本页已生效的打印设置（读不到配置时整块不渲染，界面与改造前一致） -->
        <div
          v-if="appliedHints.length"
          class="option-hint"
        >
          <div
            v-for="hint in appliedHints"
            :key="hint"
          >
            {{ hint }}
          </div>
        </div>

        <div class="option-actions">
          <a-button
            type="primary"
            :loading="rendering"
            @click="handlePreview"
          >
            <template #icon>
              <EyeOutlined />
            </template>
            预览
          </a-button>
          <a-button
            type="primary"
            ghost
            :loading="printing"
            :disabled="!canSubmitPrint || rendering"
            @click="handlePrint"
          >
            <template #icon>
              <PrinterOutlined />
            </template>
            打印
          </a-button>
        </div>

        <div class="option-group option-checks">
          <a-checkbox v-model:checked="alwaysUseTemplate">
            始终使用选中模板，下次打印不再弹框
          </a-checkbox>
          <a-checkbox v-model:checked="rememberCopies">
            记住份数
          </a-checkbox>
          <div
            v-if="alwaysUseTemplate"
            class="option-hint option-hint--muted"
          >
            下次点打印将直接出纸；按住 Shift 点击打印可强制打开本弹窗。
          </div>
        </div>

        <div class="option-footer">
          <a-button
            type="link"
            size="small"
            @click="handleOpenDesigner"
          >
            <template #icon>
              <EditOutlined />
            </template>
            模板设计器
          </a-button>
        </div>
      </div>

      <!-- 右侧：预览区（打开弹窗 / 切换模板后自动渲染） -->
      <div
        ref="previewContainerRef"
        class="print-preview"
      >
        <div
          v-if="previewPageCount > 0"
          class="preview-pages"
        >
          共 {{ previewPageCount }} 页
        </div>
        <div
          v-if="rendering && !previewHtml"
          class="preview-placeholder"
        >
          <a-spin />
          <p>正在生成打印预览…</p>
        </div>
        <div
          v-else-if="!previewHtml"
          class="preview-placeholder"
        >
          <FileTextOutlined style="font-size: 48px; color: var(--text-4);" />
          <p>选择模板后自动预览；如未显示请点击「预览」</p>
        </div>
        <!--
          用 iframe(srcdoc) 而不是 v-html：渲染结果是**完整 HTML 文档**，v-html 会把其中的
          <style> 提到当前页面里生效 —— 模板的 body/table 样式会污染整个后台界面，
          而预览本身又丢了 <head> 里的设置，所见与所打不一致。iframe 天然隔离样式，且保真。
        -->
        <div
          v-else
          class="preview-stage"
          :style="previewStageStyle"
        >
          <iframe
            ref="previewFrameRef"
            class="preview-content"
            :srcdoc="previewHtml"
            :style="previewFrameStyle"
            title="打印预览"
            @load="onPreviewFrameLoad"
          />
        </div>
      </div>
    </div>
  </a-modal>
</template>

<script setup lang="ts">
import { ref, computed, nextTick, onMounted, onUnmounted } from 'vue'
import { message } from 'ant-design-vue'
import {
  PrinterOutlined,
  EyeOutlined,
  EditOutlined,
  FileTextOutlined,
  ThunderboltOutlined,
} from '@ant-design/icons-vue'
import { printingApi, type DocumentTemplatesVO } from '@/api/printing'
import { useRouter } from 'vue-router'
import request from '@/utils/request'
import { useUserStore } from '@/stores/user'
import type { PrintBehaviorConfig } from '@/api/set/print-config'
import RemoteTargetSelect from './RemoteTargetSelect.vue'
import {
  loadPrintBehaviorConfig,
  applyPrintBehavior,
  isDraftDocument,
  resolveDocumentNo,
} from './printBehavior'
import {
  loadPrintPreferences,
  savePrintPreferences,
  parsePageRange,
  printPreferenceScope,
} from './printPreferences'
import { preparePrintHtml, countPrintPages } from './printHtml'

defineOptions({ name: 'PrintDialog' })

const props = defineProps<{
  /** 页面编码，用于筛选对应页面的模板，如 'sale', 'purchase', 'receipt' */
  pageCode: string
  /**
   * 单据主键。**给了它就走后端装配数据的系统级路径**：取数、挑模板、打印设置加工全在服务端，
   * 页面不必准备 printData。该页面在后端注册了 PrintDataProvider 时才生效
   * （以 `GET /v2/print/documents/{pageCode}/templates` 返回的 supported 为准）。
   */
  documentId?: number | string | null
  /**
   * 打印数据（兼容路径：页面自己准备数据，前端调渲染接口）。
   * 与 documentId 二选一；两者都给时优先 documentId。
   */
  printData?: Record<string, any>
  /**
   * 页面打印设置：默认打印模板ID（未指定时用模板自身的默认标记）。
   *
   * 后端把 Long 序列化为字符串（AI_DEVELOPER_RULES §12.1），页面配置里拿到的
   * 往往是 `"203"` 而不是 `203`；这里按字符串统一比较，避免默认模板静默不生效。
   */
  defaultTemplateId?: number | string | null
  /** 页面打印设置：默认打印份数（页面配置可能从 JSON 读成字符串） */
  defaultCopies?: number | string
  /** 页面打印设置：始终使用最后一次打印的模板，打印时不再选择 */
  alwaysLastTemplate?: boolean
  /**
   * 单据是否草稿（可选，**显式声明**「允许打印草稿」门控所需的单据状态）。
   * 不传时由 `printBehavior.isDraftDocument` 从打印数据自动推断（见该函数注释里的判定顺序与兜底）。
   */
  isDraft?: boolean
  /** 单据类型（可选，仅用于远程打印任务留痕；不传时退化为 pageCode） */
  documentType?: string
}>()

const emit = defineEmits<{
  'print-success': []
}>()

const router = useRouter()
const userStore = useUserStore()

const visible = ref(false)
const templates = ref<DocumentTemplatesVO['templates']>([])

/** 后端是否已为该页面注册数据装配器（true 才能只给单据主键就打印） */
const backendAssemble = ref(false)
const selectedTemplateId = ref<number | null>(null)
const printMode = ref<'local' | 'remote'>('local')
const copies = ref(1)
const pageRangeType = ref<'all' | 'custom'>('all')
const pageRangeInput = ref('')
/** 「始终使用选中模板，下次打印不再弹框」——本机偏好 */
const alwaysUseTemplate = ref(false)
/** 「记住份数」——本机偏好 */
const rememberCopies = ref(false)
const previewHtml = ref('')
/** 预览页数（只有分区模板有分页结构；自由布局/标签为 0，不显示） */
const previewPageCount = computed(() => previewHtml.value ? countPrintPages(previewHtml.value) : 0)

// ── 预览自适应：按内容原生尺寸缩放铺满预览区，整页可见而不是被裁掉 ──
const previewContainerRef = ref<HTMLElement | null>(null)
const previewFrameRef = ref<HTMLIFrameElement | null>(null)
/** 渲染结果的原生宽高（px） */
const previewNatural = ref({ width: 0, height: 0 })
/** 横向适配缩放比（≤1） */
const previewScale = ref(1)
let previewResizeObserver: ResizeObserver | null = null

const previewFrameStyle = computed(() => {
  const { width, height } = previewNatural.value
  if (!width || !height) return { width: '100%', height: '60vh', minHeight: '400px', border: '0' }
  return {
    width: `${width}px`,
    height: `${height}px`,
    border: '0',
    transform: `scale(${previewScale.value})`,
    transformOrigin: 'top left',
  }
})

/** 缩放后占位的真正尺寸（transform 不改变布局，需要外层撑出对应大小） */
const previewStageStyle = computed(() => {
  const { width, height } = previewNatural.value
  if (!width || !height) return {}
  return {
    width: `${Math.ceil(width * previewScale.value)}px`,
    height: `${Math.ceil(height * previewScale.value)}px`,
  }
})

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

/** iframe 加载完成后量出内容尺寸；宽度落到原生值后可能重新折行，再量一次高度 */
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
  // 弹窗内容若在 open() 之后才挂载，这里补挂一次尺寸监听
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

/** 换模板 / 重开弹窗时清掉上一份预览与尺寸 */
function resetPreview() {
  previewHtml.value = ''
  previewNatural.value = { width: 0, height: 0 }
  previewScale.value = 1
}

async function ensurePreviewObserver() {
  await nextTick()
  if (!previewContainerRef.value || typeof ResizeObserver === 'undefined') return
  previewResizeObserver?.disconnect()
  previewResizeObserver = new ResizeObserver(() => updatePreviewScale())
  previewResizeObserver.observe(previewContainerRef.value)
}

onMounted(() => {
  // 弹窗内容可能在首次打开后才挂载，open() 里会再调一次 ensurePreviewObserver
  ensurePreviewObserver()
})

onUnmounted(() => {
  previewResizeObserver?.disconnect()
  previewResizeObserver = null
})
const loadingTemplates = ref(false)
const rendering = ref(false)
const printing = ref(false)
/** 预览请求序号：只采纳最后一次渲染结果 */
let previewRequestSeq = 0
/** 空态里初始化当前页面内置模板 */
const seeding = ref(false)
/** 远程打印目标选择（链路节点 / 在线客户端） */
const remoteSelectRef = ref<InstanceType<typeof RemoteTargetSelect> | null>(null)

/**
 * 打印设置（设置 → 打印管理 → 打印设置）。
 * **null = 没读到（无权限/接口失败）** → 组件完全按改造前的原有行为工作（见 printBehavior.ts 纪律 ①）。
 */
const printBehavior = ref<PrintBehaviorConfig | null>(null)

/** 「打印设置 → 远程打印」关闭 → 远程模式不可选 */
const remoteDisabled = computed(() => printBehavior.value?.remoteEnabled === false)

/**
 * 「打印」按钮是否可点。
 * · 预览过 → 可点（改造前的唯一条件）；
 * · 选了「远程打印」→ 可点（内容由打印链上的模板渲染，不依赖本弹窗的预览）；
 * · 「助手打印」开启 → 可点（点击时先自动渲染再打印）。
 * 配置读不到时只剩「预览过」一个条件，即改造前的行为。
 */
const canSubmitPrint = computed(() =>
  !!previewHtml.value
  || printMode.value === 'remote'
  || printBehavior.value?.assistantEnabled === true,
)

/**
 * 弹窗内如实展示「正在改变打印行为的设置项」（读不到配置时为空 → 不渲染，界面与改造前一致）。
 * 只列**会改变操作结果**的项，避免把默认值也当提示刷屏。
 */
const appliedHints = computed(() => {
  const cfg = printBehavior.value
  if (!cfg) return []
  const hints: string[] = []
  if (cfg.assistantEnabled) hints.push('助手打印已开启：点击「打印」将跳过预览直接打印')
  if (cfg.decimalEnabled) {
    hints.push(`单据打印小数位数已开启：数量 ${cfg.qtyDecimal} 位、单价 ${cfg.priceDecimal} 位`)
  }
  return hints
})

/**
 * 打开弹窗。
 *
 * 两道与打印设置相关的关卡（读不到配置时两道都不生效，即改造前的行为）：
 * ① 「允许打印草稿」关闭时，草稿单据**不允许打印**并给出明确提示（ql361 原文：关闭后不可打印草稿）；
 * ② 「远程打印」关闭时把模式收敛回本地打印。
 */
async function open(options: { forceDialog?: boolean } = {}) {
  printBehavior.value = await loadPrintBehaviorConfig()

  // 走后端装配（只给 documentId）时前端拿不到单据字段，草稿判定只能靠调用方显式传 :is-draft，
  // 否则这一关不生效（与改造前「配置读不到就不拦」同一降级口径）
  if (printBehavior.value?.allowDraftPrint === false
    && isDraftDocument(props.printData || {}, props.isDraft)) {
    message.warning(
      '当前单据为草稿状态。「打印设置」中已关闭「允许打印草稿」，不允许打印；'
      + '请先保存/审核生效，或由管理员在「设置 → 打印管理 → 打印设置」中开启该选项。',
    )
    return
  }

  if (remoteDisabled.value) printMode.value = 'local'

  // 先打开弹窗给用户即时反馈（模板加载可能超过 1 秒，不能静默等待），再决定是否跳过弹窗
  visible.value = true
  resetPreview()
  await ensurePreviewObserver()
  await loadTemplates()
  if (!templates.value.length) return

  // 「始终使用选中模板，下次打印不再弹框」——Shift+点击由调用方传 forceDialog 强制弹窗
  const autoPrint = !options.forceDialog && alwaysUseTemplate.value && !!selectedTemplateId.value
  if (autoPrint) {
    // 直接出纸：关闭弹窗，失败时再打开让用户看见原因
    visible.value = false
    const ok = printMode.value === 'remote' ? await submitRemotePrint() : await printLocal(true)
    if (ok) {
      persistPreferences()
      emit('print-success')
    } else {
      visible.value = true
    }
    return
  }

  // 默认直接预览当前页面的打印效果，而不是等用户点「预览」
  await handlePreview()
}

/** 关闭弹窗 */
function handleClose() {
  visible.value = false
  resetPreview()
}

/**
 * 本机打印偏好（按租户 + 用户 + 页面隔离）。
 *
 * 生产级弹窗的「始终使用选中模板，下次打印不再弹框」「记住份数」都靠它落地：
 * 打印成功后回写，下次打开（或直接出纸）时恢复。
 */
const preferenceScope = computed(() =>
  printPreferenceScope(userStore.tenantId, userStore.userId, props.pageCode))

function restorePreferences() {
  const prefs = loadPrintPreferences(preferenceScope.value, props.pageCode)
  printMode.value = prefs.printMode === 'remote' && !remoteDisabled.value ? 'remote' : 'local'
  // 页面级强制「始终使用上次模板」与用户本机勾选合并（任一为真即生效）
  alwaysUseTemplate.value = prefs.alwaysUseTemplate || props.alwaysLastTemplate === true
  rememberCopies.value = prefs.rememberCopies
  if (prefs.rememberCopies) copies.value = prefs.copies
  pageRangeType.value = prefs.pageRange ? 'custom' : 'all'
  pageRangeInput.value = prefs.pageRange
  return prefs
}

function persistPreferences() {
  savePrintPreferences(preferenceScope.value, {
    templateId: selectedTemplateId.value,
    // 没勾「记住份数」就不留份数，下次仍回到页面默认
    copies: rememberCopies.value ? copies.value : 1,
    printMode: printMode.value,
    alwaysUseTemplate: alwaysUseTemplate.value,
    rememberCopies: rememberCopies.value,
    pageRange: pageRangeType.value === 'custom' ? pageRangeInput.value : '',
  })
}

/**
 * 加载当前 pageCode 的**已发布**模板。
 *
 * 「只有已发布才能打印」这条规则由服务端定（`GET /v2/print/documents/{pageCode}/templates`），
 * 前端不再自己拼 status —— 早先前端发 `status: 1`（数字）、后端列是 varchar 存 'PUBLISHED'，
 * 查询恒不命中，模板下拉永远空白。
 */
async function loadTemplates() {
  loadingTemplates.value = true
  try {
    // 单据打印弹窗只取整页单据模板（DOC → PAGE）；标签场景由 LabelPrintDialog 负责
    const res: any = await printingApi.getDocumentTemplates(props.pageCode, 'DOC')
    const body = res?.data || res || {}
    templates.value = body.templates || []
    backendAssemble.value = body.supported === true

    const prefs = restorePreferences()
    if (!prefs.rememberCopies) {
      const defaultCopies = Number(props.defaultCopies)
      copies.value = Number.isFinite(defaultCopies) && defaultCopies > 0 ? defaultCopies : 1
    }

    // 优先级：勾选「始终使用」时的本机模板 > 页面打印设置指定模板 > 上次使用 > 模板默认 > 第一个
    // ID 一律按字符串比较：后端 Long 序列化为字符串，Number 与 String 混比会静默匹配失败。
    const sameId = (a: unknown, b: unknown) => a != null && b != null && String(a) === String(b)
    const byPreferred = (alwaysUseTemplate.value && prefs.templateId)
      ? templates.value.find(t => sameId(t.templateId, prefs.templateId))
      : undefined
    const bySetting = props.defaultTemplateId != null
      ? templates.value.find(t => sameId(t.templateId, props.defaultTemplateId))
      : undefined
    const byLastUsed = (!alwaysUseTemplate.value && prefs.templateId)
      ? templates.value.find(t => sameId(t.templateId, prefs.templateId))
      : undefined
    const byDefault = templates.value.find(t => t.isDefault)
    const picked = byPreferred || bySetting || byLastUsed || byDefault || templates.value[0]
    selectedTemplateId.value = picked?.templateId || null
  } catch (e) {
    templates.value = []
    selectedTemplateId.value = null
    backendAssemble.value = false
  } finally {
    loadingTemplates.value = false
  }
}

/**
 * 空态「初始化当前页面模板」：调用后端幂等 seed（只补缺失，不覆盖用户自定义内容）。
 * 完成后重新拉取模板下拉，用户无需关闭弹窗。
 */
async function handleInitTemplates() {
  if (!props.pageCode) {
    message.warning('当前页面缺少 pageCode，无法初始化模板')
    return
  }
  seeding.value = true
  try {
    const res: any = await printingApi.seedTemplates(false, props.pageCode)
    const report = res?.data || res || {}
    message.success(
      `已初始化当前页面模板：新增 ${report.inserted ?? 0} 套、`
      + `跳过 ${report.skipped ?? 0} 套、失败 ${report.failed ?? 0} 套`,
    )
    await loadTemplates()
  } catch (e: any) {
    message.error('初始化模板失败：' + (e?.message || '未知错误'))
  } finally {
    seeding.value = false
  }
}

/** 模板切换后立刻按新模板重新预览 */
function handleTemplateChange() {
  resetPreview()
  handlePreview()
}

/**
 * 渲染预览。
 *
 * 两条路径：
 * ① **后端装配**（给了 documentId 且该页面已注册 PrintDataProvider）——
 *    服务端自己取数、挑模板、应用打印设置，页面什么都不用准备；
 * ② **兼容路径**（页面自己给 printData）—— 模板正文按需单独取（列表接口不再回传 templateJson），
 *    打印设置仍由前端加工（这份口径已在服务端另有一份实现，供路径 ① 使用）。
 */
function hasDocumentContext(): boolean {
  return props.documentId !== null && props.documentId !== undefined && props.documentId !== ''
}

/**
 * 单据页与报表页的数据路径边界。
 *
 * <p>页面已注册后端 PrintDataProvider（backendAssemble=true）时，打印数据必须由后端
 * 按 documentId 装配 —— 不允许再走前端 printData，否则两套字段契约会漂移（销售订单
 * 的 products/items 就是这样丢失明细的）。报表/列表页没有单据主键，才走页面自备数据。</p>
 */
function hasLocalPrintRows(): boolean {
  const data = normalizePrintData(props.printData)
  return Array.isArray(data.items) && data.items.length > 0
}

function guardDataPath(): boolean {
  if (backendAssemble.value && !hasDocumentContext() && !hasLocalPrintRows()) {
    message.warning('该页面按单据打印：请先保存单据，或确保页面提供了当前明细数据')
    return false
  }
  return true
}

/**
 * 兼容路径的数据归一化：模板统一用 {@code items} 引用明细，
 * 但各业务页面的 printData 可能叫 products/details/lines/rows。
 * 不在这里补一层，模板里的明细表就会因为取不到 items 而整块不打印。
 */
function normalizePrintData(raw: Record<string, any> | undefined): Record<string, any> {
  const data = { ...(raw || {}) }
  if (Array.isArray(data.items) && data.items.length > 0) return data
  for (const key of ['products', 'details', 'lines', 'orderItems', 'rows', 'records']) {
    if (Array.isArray(data[key]) && data[key].length > 0) {
      data.items = data[key]
      break
    }
  }
  // 结果集模板用的是 rows；两个键互为兜底，避免「模板要 rows、页面给 items」时整表不打印
  if ((!Array.isArray(data.rows) || data.rows.length === 0) && Array.isArray(data.items)) {
    data.rows = data.items
  }
  return data
}

async function handlePreview() {
  if (!selectedTemplateId.value) {
    message.warning('请先选择打印模板')
    return
  }
  if (!guardDataPath()) return
  // 快速切换模板时只认最后一次请求，避免旧结果覆盖新预览
  const seq = ++previewRequestSeq
  rendering.value = true
  try {
    const docId = props.documentId
    if (docId !== null && docId !== undefined && docId !== '' && backendAssemble.value) {
      const res: any = await printingApi.renderDocument(
        props.pageCode, docId, selectedTemplateId.value,
      )
      if (seq !== previewRequestSeq) return
      previewHtml.value = res?.data?.html || res?.html || '<p>渲染结果为空</p>'
      return
    }

    const tpl = templates.value.find(t => t.templateId === selectedTemplateId.value)
    if (!tpl?.templateJson) {
      message.error('模板不存在')
      return
    }
    // 模板正文可能是 JSON 串（实体列）也可能是对象，两种都兜住
    const templateJson = typeof tpl.templateJson === 'string'
      ? tpl.templateJson
      : JSON.stringify(tpl.templateJson)
    // 打印设置在此处**真正作用于打印内容**：小数位格式化 + 「打印内容」派生的 batchEffectiveText
    // （配置读不到时 applyPrintBehavior 原样返回）
    const renderData = applyPrintBehavior(normalizePrintData(props.printData), printBehavior.value)
    const res = await printingApi.renderTemplate({
      templateJson,
      dataJson: JSON.stringify(renderData),
    })
    if (seq !== previewRequestSeq) return
    previewHtml.value = res?.data?.html || res?.html || '<p>渲染结果为空</p>'
  } catch (e: any) {
    if (seq !== previewRequestSeq) return
    message.error('模板渲染失败：' + (e?.message || '未知错误'))
    previewHtml.value = ''
  } finally {
    if (seq === previewRequestSeq) rendering.value = false
  }
}

/**
 * 提交远程打印（复用打印链执行能力，不重复实现打印执行）。
 *
 * 多客户端口径：
 * ① 前端只负责展示链路节点并让用户勾选，不在前端做「拿第一个客户端探活」这种假前置检查；
 * ② 后端 by-chain 会为链上的每个节点（clientId + printerName）各建一个任务，
 *    天然支持一次分发到多个打印客户端；
 * ③ 后端执行范围只支持 startStep/endStep，所以勾选的节点按**连续步骤**拆成若干区间，
 *    每个区间提交一次；返回的任务数即本次实际分发的任务数；
 * ④ 没有可执行打印链时不伪造任务，明确提示先配置打印链，并回显用户已勾选的在线客户端。
 */
async function submitRemotePrint(): Promise<boolean> {
  if (!guardDataPath()) return false
  if (remoteDisabled.value) {
    message.warning('远程打印已在「打印设置 → 远程打印」中关闭，请改用本地打印')
    return false
  }

  const plan = remoteSelectRef.value?.getDispatchPlan()
  if (!plan) {
    message.warning('请先勾选要分发的打印节点或在线客户端')
    return false
  }

  if (!plan.chainId) {
    const names = remoteSelectRef.value?.getSelectedClientNames?.() || []
    message.warning(
      `本页（${props.pageCode}）没有已启用的打印链，无法远程分发。`
      + (names.length ? `已选择在线客户端：${names.join('、')}。` : '')
      + '请先在「打印管理 → 打印链路」中为该页面配置并启用打印链。',
    )
    return false
  }

  printing.value = true
  try {
    // 两条取数路径与「预览」一致（见 handlePreview 的说明）：
    //  · 后端装配（只给 documentId）→ dataJson 留空，服务端按 pageCode + documentId 自己取；
    //  · 兼容路径（页面给 printData）→ 前端加工后随请求发出。
    const docId = props.documentId
    const useBackend = docId !== null && docId !== undefined && docId !== '' && backendAssemble.value
    const renderData = useBackend
      ? {}
      : applyPrintBehavior(normalizePrintData(props.printData), printBehavior.value)

    let createdTasks = 0
    for (const range of plan.ranges) {
      const res: any = await request.post(
        '/v2/print/tasks/by-chain',
        {
          chainId: plan.chainId,
          // dataJson 是**对象**（后端 ChainTaskExecuteRequest.dataJson 为 Map）
          dataJson: renderData,
          pageCode: props.pageCode,
          documentType: props.documentType || props.pageCode,
          documentId: useBackend ? docId : undefined,
          // 后端装配模式下 renderData 是空的，单号仍从页面给的 printData 里取（拿不到就留空）
          documentNo: resolveDocumentNo(useBackend ? (props.printData || {}) : renderData),
          startStep: range.startStep,
          endStep: range.endStep,
          copies: copies.value,
        },
        // userId 走请求头（打印任务接口要求 tenantId/userId 两个请求头；tenantId 由 request 拦截器统一注入）
        { headers: { userId: String(userStore.userId || 0) } },
      )
      const tasks = res?.data ?? res
      createdTasks += Array.isArray(tasks) ? tasks.length : 0
    }

    message.success(
      `已分发到 ${plan.clientCount || createdTasks} 个打印客户端`
      + `（共 ${createdTasks || plan.stepCount} 个打印任务）`,
    )
    return true
  } catch (e: any) {
    message.error('远程打印提交失败：' + (e?.message || '未知错误'))
    return false
  } finally {
    printing.value = false
  }
}

/** 执行打印 */
/**
 * 打印兜底样式：只补模板自身通常不声明的部分。
 *
 * ⚠️ 必须放在模板自己的 `<style>` **之前** —— 模板要覆盖就能覆盖。
 * 尤其**不要**在这里写 `td,th{border:…}`：无边框模板会被强行加上边框，
 * 打出来和设计器里看到的不是一个东西。
 */
const PRINT_FALLBACK_STYLE =
  '<style>body{margin:0;font-family:SimSun,serif;font-size:12px;}</style>'

/**
 * 把渲染结果包成可直接 `doc.write` 的完整文档。
 *
 * 渲染接口返回的本来就是完整 HTML（含模板的 `<style>` 与 `@page`），
 * 旧实现把它塞进 `<body>` 再外套一层 `<html>` —— 文档套文档，内层 `<head>`/`<style>`
 * 会被浏览器丢弃或错位，模板的字体与纸张尺寸设置随之失效。已是完整文档就直接写。
 */
function buildPrintDocument(html: string): string {
  if (/<html[\s>]/i.test(html)) {
    return html.includes('<head>')
      ? html.replace('<head>', `<head>${PRINT_FALLBACK_STYLE}`)
      : PRINT_FALLBACK_STYLE + html
  }
  return `<!DOCTYPE html><html><head><meta charset="utf-8"><title>打印</title>`
    + `${PRINT_FALLBACK_STYLE}</head><body>${html}</body></html>`
}

async function printLocal(autoRender = false): Promise<boolean> {
  if (!guardDataPath()) return false
  if (!previewHtml.value) {
    if (!autoRender) {
      message.warning('请先预览模板')
      return false
    }
    await handlePreview()
    if (!previewHtml.value) return false // 渲染失败：handlePreview 已给出可读提示
  }

  const pages = pageRangeType.value === 'custom'
    ? parsePageRange(pageRangeInput.value)
    : null
  if (pageRangeType.value === 'custom' && !pages) {
    message.warning('页码范围格式不正确，请按 1,3,5-12 填写')
    return false
  }

  printing.value = true
  try {
    // 浏览器 window.print 不接受份数/页码参数，先按弹窗选择加工文档
    const prepared = preparePrintHtml(previewHtml.value, pages, copies.value)
    if (pages && !prepared.rangeApplied) {
      message.warning('当前模板没有分页结构，页码范围未生效，将打印全部内容')
    }

    const iframe = document.createElement('iframe')
    iframe.style.position = 'fixed'
    iframe.style.right = '0'
    iframe.style.bottom = '0'
    iframe.style.width = '0'
    iframe.style.height = '0'
    iframe.style.border = '0'
    document.body.appendChild(iframe)

    const doc = iframe.contentDocument || iframe.contentWindow?.document
    if (!doc) {
      message.error('无法创建打印窗口')
      document.body.removeChild(iframe)
      return false
    }
    doc.open()
    doc.write(buildPrintDocument(prepared.html))
    doc.close()

    // 等待内容加载
    await new Promise(resolve => setTimeout(resolve, 300))

    if (iframe.contentWindow) {
      iframe.contentWindow.focus()
      iframe.contentWindow.print()
    }

    // 清理 iframe
    setTimeout(() => {
      document.body.removeChild(iframe)
    }, 1000)

    message.success(`已发送到本地打印机（${prepared.copies} 份）`)
    return true
  } catch (e: any) {
    message.error('打印失败：' + (e?.message || '未知错误'))
    return false
  } finally {
    printing.value = false
  }
}

async function handlePrint() {
  // 「打印设置 → 助手打印」开启后跳过预览直接打印（ql361 原文：开启助手打印，将跳过预览直接打印）
  if (printMode.value === 'remote') {
    const ok = await submitRemotePrint()
    if (ok) {
      persistPreferences()
      emit('print-success')
    }
    return
  }

  const ok = await printLocal(printBehavior.value?.assistantEnabled === true)
  if (ok) {
    persistPreferences()
    emit('print-success')
  }
}

/** 打开模板设计器 */
function handleOpenDesigner() {
  const tplId = selectedTemplateId.value || ''
  router.push({
    path: '/printing/designer',
    query: {
      pageCode: props.pageCode,
      templateId: tplId ? String(tplId) : '',
      // 从打印弹窗进设计器 = 基于当前模板另存副本；直接覆盖原模板会让一次微调影响所有用户
      mode: 'copy',
      // 设计器预览用当前单据的真实数据，而不是全示例数据
      ...(props.documentId ? { documentId: String(props.documentId) } : {}),
    },
  })
  visible.value = false
}

// appliedBehavior 供 E2E/调试断言「本次打印读到的配置」（返回值可能为 null = 未读到，走原有行为）
defineExpose({ open, appliedBehavior: () => printBehavior.value })
</script>

<style scoped>
.print-dialog-body {
  display: flex;
  gap: 16px;
  min-height: 520px;
}

.print-options {
  width: 240px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.option-group {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.option-label {
  font-size: 13px;
  font-weight: 500;
  color: var(--text-1);
}

.option-hint {
  margin-top: 8px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--warning-600);
  background: var(--warning-50);
  border: 1px solid color-mix(in srgb, var(--warning-500) 30%, transparent);
  border-radius: var(--radius-xs);
  padding: 6px 8px;
}

.option-empty {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.option-actions {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 8px;
}

/* 打印设置生效提示（读不到配置时不渲染） */
.option-hint {
  padding: 6px 8px;
  background: var(--success-50);
  border: 1px solid #bfe8cd;
  border-radius: var(--radius-xs);
  font-size: 12px;
  color: var(--success-600);
  line-height: 1.7;
}

.option-checks {
  gap: 8px;
}

.option-hint--muted {
  background: #fafafa;
  border-color: var(--border-subtle);
  color: var(--text-3);
}

.option-footer {
  margin-top: auto;
  padding-top: 12px;
  border-top: 1px solid var(--border-subtle);
}

.print-preview {
  flex: 1;
  min-width: 0;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-xs);
  background: var(--surface-sunken);
  overflow: auto;
  max-height: min(72vh, 760px);
}

.preview-pages {
  position: sticky;
  top: 0;
  z-index: 2;
  padding: 4px 10px;
  font-size: 12px;
  color: var(--text-2);
  background: rgba(255, 255, 255, 0.92);
  border-bottom: 1px solid var(--border-subtle);
}

.preview-placeholder {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  height: 100%;
  min-height: 400px;
  color: var(--text-4);
  gap: 12px;
}

.preview-placeholder p {
  font-size: 13px;
  margin: 0;
}

/*
 * 预览是一个 srcdoc iframe：样式由模板自己带（渲染结果里含完整 <style>）。
 * 这里**不要**再补 table/td 的边框样式 —— 那会盖掉模板自己的选择（如无边框模板），
 * 让预览看到的边框和真正打出来的不一样。之前用 v-html 时那几条 :deep 规则就是干这个的。
 */
/* 缩放占位：iframe 用 transform 缩小，外层按缩放后的尺寸撑开供滚动 */
.preview-stage {
  margin: 0 auto;
  overflow: hidden;
}

.preview-content {
  display: block;
  width: 100%;
  height: 60vh;
  min-height: 400px;
  border: 0;
  background: var(--surface);
}
</style>

<style>
.print-dialog-wrap .ant-modal {
  max-width: calc(100vw - 32px);
}

.print-dialog-wrap .ant-modal-header {
  background: #303030 !important;
  border-radius: var(--radius-lg) var(--radius-lg) 0 0;
  padding: 14px 24px;
  margin-bottom: 0;
}

.print-dialog-wrap .ant-modal-title {
  color: #fff !important;
  font-size: 16px;
  font-weight: 500;
}

.print-dialog-wrap .ant-modal-close {
  color: #fff !important;
  top: 14px;
}

.print-dialog-wrap .ant-modal-body {
  padding: 16px;
}
</style>
