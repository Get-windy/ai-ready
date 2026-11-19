<template>
  <a-modal
    v-model:open="visible"
    :title="dialogTitle"
    :width="1080"
    :footer="null"
    :mask-closable="false"
    wrap-class-name="label-print-dialog"
    destroy-on-close
    @cancel="handleClose"
  >
    <div class="lp-body">
      <!-- ═══════════════ 左侧：模板 / 模式 / 排版 ═══════════════ -->
      <aside class="lp-options">
        <div class="lp-scene">
          <a-tag color="blue">
            {{ sceneMeta.label }}
          </a-tag>
          <span class="lp-scene-desc">{{ sceneMeta.description }}</span>
          <div class="lp-scene-fields">
            常用字段：
            <code
              v-for="field in sceneMeta.fields"
              :key="field"
            >{{ field }}</code>
          </div>
        </div>

        <div class="lp-group">
          <label class="lp-label">标签模板</label>
          <a-select
            v-model:value="selectedTemplateId"
            placeholder="选择该场景的已发布模板"
            size="small"
            style="width: 100%"
            :loading="loadingTemplates"
            :disabled="!templates.length"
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
          <div
            v-if="selectedTemplate"
            class="lp-hint"
          >
            {{ templatePaperText }} · 模板 v{{ selectedTemplate.version }}
          </div>
          <div
            v-if="templateError"
            class="lp-hint lp-hint-warn"
          >
            {{ templateError }}
          </div>
        </div>

        <div class="lp-group">
          <label class="lp-label">打印方式</label>
          <a-radio-group
            v-model:value="printMode"
            button-style="solid"
            size="small"
            style="width: 100%"
          >
            <a-radio-button value="local">
              本地打印
            </a-radio-button>
            <a-radio-button
              value="remote"
              :disabled="remoteDisabled"
            >
              远程打印
            </a-radio-button>
          </a-radio-group>
          <div
            v-if="remoteDisabled"
            class="lp-hint lp-hint-warn"
          >
            远程打印已在「打印设置」中关闭
          </div>
          <div
            v-else
            class="lp-hint"
          >
            本地打印用浏览器打印，PC / PDA / 移动端均可；远程打印由打印客户端执行。
          </div>
        </div>

        <div class="lp-group">
          <label class="lp-label">份数</label>
          <a-input-number
            v-model:value="copies"
            :min="1"
            :max="99"
            size="small"
            style="width: 100%"
          />
        </div>

        <!-- 本地排版：份数已在上面，这里只放标签纸相关项 -->
        <template v-if="printMode === 'local'">
          <div class="lp-group">
            <label class="lp-label">每行张数</label>
            <a-input-number
              v-model:value="columns"
              :min="1"
              :max="6"
              size="small"
              style="width: 100%"
            />
            <div class="lp-hint">
              1 = 按模板标签纸尺寸逐张输出；&gt;1 = 同一行并排多张（纸宽 = N × 标签宽 + 间距）。
            </div>
          </div>

          <div class="lp-group">
            <label class="lp-label">标签间距（mm）</label>
            <a-input-number
              v-model:value="gap"
              :min="0"
              :max="20"
              :step="0.5"
              size="small"
              style="width: 100%"
            />
          </div>

          <div class="lp-group">
            <a-checkbox v-model:checked="showTitle">
              打印标题/表头
            </a-checkbox>
            <div class="lp-hint">
              勾选后每页顶部打印一行标题与打印时间，占用 8mm 页高。
            </div>
          </div>

          <a-alert
            v-if="!useBackendRender && rowsSnapshot.length === 0"
            type="warning"
            show-icon
            message="请先在列表勾选需要打印的数据行"
          />

          <div class="lp-actions">
            <a-button
              size="small"
              :loading="rendering"
              @click="renderLabels"
            >
              <template #icon>
                <EyeOutlined />
              </template>
              预览
            </a-button>
            <a-button
              type="primary"
              size="small"
              :loading="printing"
              :disabled="!templates.length || (!useBackendRender && rowsSnapshot.length === 0)"
              @click="handleLocalPrint"
            >
              <template #icon>
                <PrinterOutlined />
              </template>
              本地打印
            </a-button>
          </div>
          <div class="lp-hint">
            共 {{ totalLabels }} 张标签（{{ labelFragments.length }} 条数据 × {{ copies }} 份）。
          </div>
        </template>

        <!-- 远程打印：打印链 + 节点 -->
        <template v-else>
          <div class="lp-group lp-remote-head">
            <label class="lp-label">打印链目标（可多选）</label>
            <a-button
              type="link"
              size="small"
              :loading="chainsLoading"
              @click="loadChains"
            >
              <ReloadOutlined /> 刷新打印链
            </a-button>
          </div>

          <div
            v-if="chainsLoading"
            class="lp-remote-loading"
          >
            <a-spin size="small" /> 正在读取本页打印链…
          </div>

          <a-alert
            v-else-if="chainError"
            type="warning"
            show-icon
            :message="chainError"
          />

          <a-empty
            v-else-if="chainsLoaded && !chains.length"
            :description="`本页（${pageCode}）暂无已启用的打印链`"
          >
            <a-button
              size="small"
              @click="goChainPage"
            >
              去打印链路配置
            </a-button>
          </a-empty>

          <div
            v-else
            class="lp-chain-list"
          >
            <div
              v-for="view in chains"
              :key="view.chain.chainId"
              class="lp-chain"
            >
              <div class="lp-chain-head">
                <a-checkbox
                  :checked="chainAllSelected(view)"
                  :indeterminate="chainPartSelected(view)"
                  :disabled="!view.items.length"
                  @change="(e: any) => toggleChain(view, e.target.checked)"
                >
                  {{ view.chain.chainName }}
                </a-checkbox>
                <span class="lp-chain-count">{{ view.items.length }} 个节点</span>
              </div>
              <div
                v-if="view.chain.description"
                class="lp-chain-desc"
              >
                {{ view.chain.description }}
              </div>

              <div
                v-for="item in view.items"
                :key="item.itemId"
                class="lp-node"
              >
                <a-checkbox
                  :checked="isStepSelected(view, item)"
                  @change="(e: any) => toggleStep(view, item, e.target.checked)"
                >
                  <span class="lp-node-order">#{{ item.stepOrder }}</span>
                  {{ item.clientName || `客户端 ${item.clientId}` }}
                  <!-- 节点只展示链路里写死的 printerName；客户端实时可用打印机列表
                       由 GET /api/v2/print/clients/{id} 的 printers 字段提供，此处不改分发逻辑 -->
                  <span class="lp-node-printer">/ {{ item.printerName || '默认打印机' }}</span>
                </a-checkbox>
                <span
                  v-if="item.templateName"
                  class="lp-node-tpl"
                >{{ item.templateName }}</span>
              </div>

              <div
                v-if="!view.items.length"
                class="lp-hint lp-hint-warn"
              >
                未读取到链节点（可能缺少打印链详情权限），请到「打印链路」查看。
              </div>
            </div>
          </div>

          <div class="lp-dispatch">
            已选 <b>{{ selectedUnits }}</b> 个节点 ×
            <b>{{ dataCount }}</b> 份数据 ×
            <b>{{ copies }}</b> 份 =
            约 <b>{{ submitCount }}</b> 个打印任务
          </div>
          <div class="lp-hint">
            提交按链执行：同一链内选中的连续步骤会合并为一次提交（startStep/endStep），
            非连续步骤会拆成多次提交。远程打印使用各节点上配置的模板，左侧模板选择只作用于本地预览/打印。
          </div>

          <div class="lp-actions">
            <a-button
              type="primary"
              size="small"
              :loading="submitting"
              :disabled="!selectedUnits || (!useBackendRender && rowsSnapshot.length === 0)"
              @click="handleRemotePrint"
            >
              <template #icon>
                <CloudServerOutlined />
              </template>
              远程打印
            </a-button>
          </div>
        </template>

        <div class="lp-tip">
          <a-tag color="default">
            租户共享
          </a-tag>
          模板与打印链按租户保存：在本租户任一用户端配置后，其它用户端可直接复用。
        </div>

        <div
          v-if="sceneMeta.tip"
          class="lp-hint lp-hint-warn"
        >
          {{ sceneMeta.tip }}
        </div>
      </aside>

      <!-- ═══════════════ 右侧：预览 ═══════════════ -->
      <section class="lp-preview">
        <!-- 无模板空态：指到真实的模板管理入口 -->
        <div
          v-if="!loadingTemplates && !templates.length"
          class="lp-placeholder"
        >
          <a-empty
            :description="`该页面（${pageCode}）还没有 ${sceneMeta.label} 场景的已发布标签模板`"
          >
            <template #description>
              <div class="lp-empty-desc">
                <p>该页面（{{ pageCode }}）还没有「{{ sceneMeta.label }}」场景的已发布标签模板。</p>
                <p>请到「设置 → 打印管理 → 打印模板」新建标签模板：</p>
                <p class="lp-empty-meta">
                  页面编码填 <code>{{ pageCode }}</code>，场景选 <code>{{ scene }}</code>，
                  模板模式选 <code>LABEL</code>，发布后回到本页即可打印。
                </p>
              </div>
            </template>
            <a-space>
              <a-button
                type="primary"
                size="small"
                @click="goTemplatePage"
              >
                去打印模板
              </a-button>
              <a-button
                size="small"
                :loading="loadingTemplates"
                @click="reloadTemplates"
              >
                重新加载
              </a-button>
            </a-space>
          </a-empty>
        </div>

        <div
          v-else-if="rendering"
          class="lp-placeholder"
        >
          <a-spin />
          <p>正在渲染标签…</p>
        </div>

        <template v-else-if="previewHtml">
          <div class="lp-preview-head">
            <span>{{ selectedTemplate?.templateName || '标签预览' }}</span>
            <span class="lp-preview-meta">
              {{ templatePaperText }} · {{ totalLabels }} 张 · 每行 {{ columns }} 张
            </span>
          </div>
          <div class="lp-preview-scroll">
            <iframe
              class="lp-preview-frame"
              :srcdoc="previewHtml"
              title="标签打印预览"
            />
          </div>
        </template>

        <div
          v-else
          class="lp-placeholder"
        >
          <FileTextOutlined style="font-size: 42px; color: #d9d9d9;" />
          <p>{{ !useBackendRender && rowsSnapshot.length === 0 ? '请先勾选数据行' : '点击「预览」查看标签排版' }}</p>
        </div>
      </section>
    </div>
  </a-modal>
</template>

<script setup lang="ts">
/**
 * 标签打印弹窗（六类标签场景共用）。
 *
 * 职责边界：
 * · 模板：只读 `GET /v2/print/documents/{pageCode}/templates?scene=...`（已发布规则在服务端）；
 * · 渲染：优先 `renderDocument`（给了 documentId 且后端支持装配），否则逐行 `renderTemplate`；
 * · 排版：客户端把「一行 = 一个标签 HTML 片段」重新拼成可打印的整页 HTML，
 *   用 `@page size` 指定标签纸（mm），支持份数 / 每行张数 / 间距 / 标题；
 * · 本地打印：隐藏 iframe + `window.print()`，PC/PDA/移动端浏览器同一条路径；
 * · 远程打印：读本页已启用打印链，按节点（步骤）多选，`POST /v2/print/tasks/by-chain`；
 *   连续步骤合并为一次提交（startStep/endStep），从而支持「只打链里的某个客户端」。
 *
 * 不修改 api/printing/index.ts，也不重复实现打印链编排。
 */
import { ref, computed, watch } from 'vue'
import { useRouter } from 'vue-router'
import { message, Modal } from 'ant-design-vue'
import dayjs from 'dayjs'
import {
  PrinterOutlined,
  EyeOutlined,
  ReloadOutlined,
  CloudServerOutlined,
  FileTextOutlined,
} from '@ant-design/icons-vue'
import { printingApi } from '@/api/printing'
import type {
  ChainItemVO,
  DocumentPrintResultVO,
  DocumentTemplatesVO,
  PrintChainVO,
} from '@/api/printing'
import request from '@/utils/request'
import { useUserStore } from '@/stores/user'
import { loadPrintBehaviorConfig } from '@/components/PrintDialog/printBehavior'
import type { PrintBehaviorConfig } from '@/api/set/print-config'
import {
  LABEL_SCENE_META,
  buildLabelData,
  resolveLabelDocumentNo,
  type LabelScene,
} from './scenes'

defineOptions({ name: 'LabelPrintDialog' })

interface LabelPrintRow {
  [key: string]: any
}

const props = withDefaults(defineProps<{
  /** 页面编码（与打印模板/打印链上的 pageCode 一致） */
  pageCode: string
  /** 标签场景（DOC 不适用） */
  scene: LabelScene
  /** 当前勾选的数据行；也可在 open(rows) 时传入 */
  rows?: LabelPrintRow[]
  /** 单据主键：给了且后端支持装配时走 renderDocument */
  documentId?: number | string | null
  /** 单据类型，仅用于远程打印任务留痕 */
  documentType?: string
  /** 弹窗标题 / 打印标题，缺省用场景默认名 */
  title?: string
}>(), {
  rows: () => [],
  documentId: null,
  documentType: '',
  title: '',
})

const emit = defineEmits<{
  'print-success': []
}>()

const router = useRouter()
const userStore = useUserStore()

const visible = ref(false)
const sceneMeta = computed(() => LABEL_SCENE_META[props.scene])
const dialogTitle = computed(() => props.title || sceneMeta.value.defaultTitle)

// ── 数据行快照 ──────────────────────────────────────────
const rowsSnapshot = ref<LabelPrintRow[]>([])

// ── 模板 ────────────────────────────────────────────────
const templates = ref<DocumentTemplatesVO['templates']>([])
const loadingTemplates = ref(false)
const templateError = ref('')
const backendAssemble = ref(false)
const selectedTemplateId = ref<number | null>(null)
const selectedTemplate = computed(() =>
  templates.value.find(t => t.templateId === selectedTemplateId.value) || null,
)

const templateJsonObj = computed<Record<string, any>>(() => {
  const raw: any = selectedTemplate.value?.templateJson
  if (!raw) return {}
  if (typeof raw === 'object') return raw
  try {
    const parsed = JSON.parse(raw)
    return parsed && typeof parsed === 'object' ? parsed : {}
  } catch {
    return {}
  }
})

/** renderDocument 返回的纸型（优先于模板 JSON，因为后端装配时以模板记录为准） */
const docPaper = ref<{ width: number; height: number } | null>(null)

function positiveNumber(value: unknown): number | null {
  const n = Number(value)
  return Number.isFinite(n) && n > 0 ? n : null
}

const paperWidth = computed(() =>
  docPaper.value?.width
  ?? positiveNumber(templateJsonObj.value.paperWidth)
  ?? sceneMeta.value.paper.width,
)
const paperHeight = computed(() =>
  docPaper.value?.height
  ?? positiveNumber(templateJsonObj.value.paperHeight)
  ?? sceneMeta.value.paper.height,
)
const templatePaperText = computed(() => `${fmtMm(paperWidth.value)} × ${fmtMm(paperHeight.value)} mm`)

// ── 打印方式 / 打印设置 ─────────────────────────────────
const printMode = ref<'local' | 'remote'>('local')
const behavior = ref<PrintBehaviorConfig | null>(null)
const remoteDisabled = computed(() => behavior.value?.remoteEnabled === false)

// ── 本地排版 ────────────────────────────────────────────
const copies = ref(1)
const columns = ref(1)
const gap = ref(2)
const showTitle = ref(false)

// ── 渲染结果 ────────────────────────────────────────────
const rendering = ref(false)
const printing = ref(false)
const labelFragments = ref<string[]>([])
const renderedStyles = ref('')

/** documentId + 后端已注册装配器时，一次渲染一整张单据标签 */
const useBackendRender = computed(() =>
  props.documentId !== null
  && props.documentId !== undefined
  && props.documentId !== ''
  && backendAssemble.value,
)

const totalLabels = computed(() => labelFragments.value.length * Math.max(1, copies.value))

// ── 远程打印链 ──────────────────────────────────────────
interface RemoteChainView {
  chain: PrintChainVO
  items: ChainItemVO[]
}

const chains = ref<RemoteChainView[]>([])
const chainsLoading = ref(false)
const chainsLoaded = ref(false)
const chainError = ref('')
const selectedStepKeys = ref<string[]>([])
const submitting = ref(false)

const selectedUnits = computed(() => {
  let count = 0
  for (const view of chains.value) {
    for (const item of view.items) {
      if (selectedStepKeys.value.includes(stepKey(view.chain.chainId, item.stepOrder))) count++
    }
  }
  return count
})

/** 需要提交的数据份数：后端装配时 1 份单据，否则每行 1 份 */
const dataCount = computed(() => (useBackendRender.value ? 1 : rowsSnapshot.value.length))
const submitCount = computed(() => selectedUnits.value * Math.max(1, copies.value) * dataCount.value)

// ═══════════════════════════════════════════════════════
// 对外：打开
// ═══════════════════════════════════════════════════════
async function open(rows?: LabelPrintRow[]): Promise<void> {
  rowsSnapshot.value = [...(rows ?? props.rows ?? [])]
  visible.value = true
  printMode.value = 'local'
  labelFragments.value = []
  renderedStyles.value = ''
  docPaper.value = null
  templateError.value = ''
  chains.value = []
  chainsLoaded.value = false
  chainError.value = ''
  selectedStepKeys.value = []
  copies.value = 1
  columns.value = 1
  gap.value = 2
  showTitle.value = false

  const [cfg] = await Promise.all([
    loadPrintBehaviorConfig(),
    loadTemplates(),
  ])
  behavior.value = cfg
  if (remoteDisabled.value) printMode.value = 'local'

  if (templates.value.length) await renderLabels()
}

function handleClose(): void {
  visible.value = false
  labelFragments.value = []
  renderedStyles.value = ''
}

// ═══════════════════════════════════════════════════════
// 模板
// ═══════════════════════════════════════════════════════
async function loadTemplates(): Promise<void> {
  loadingTemplates.value = true
  templateError.value = ''
  try {
    const res: any = await printingApi.getDocumentTemplates(props.pageCode, props.scene)
    const body = unwrap<any>(res)
    const list: DocumentTemplatesVO['templates'] = Array.isArray(body?.templates) ? body.templates : []
    // 场景过滤已由服务端完成；这里再兜一层模式过滤，避免把整页模板当标签模板打
    templates.value = list.filter(t => !t.templateMode || t.templateMode === 'LABEL')
    backendAssemble.value = body?.supported === true

    const picked = templates.value.find(t => t.isDefault) || templates.value[0]
    selectedTemplateId.value = picked?.templateId ?? null
  } catch (e: any) {
    templates.value = []
    selectedTemplateId.value = null
    backendAssemble.value = false
    templateError.value = `加载标签模板失败：${e?.message || '未知错误'}`
  } finally {
    loadingTemplates.value = false
  }
}

/** 空态里的「重新加载」：加载完模板后顺手渲染，避免用户还要再点一次预览 */
async function reloadTemplates(): Promise<void> {
  await loadTemplates()
  if (templates.value.length) await renderLabels()
}

function handleTemplateChange(): void {
  docPaper.value = null
  serverSheetHtml.value = ''
  labelFragments.value = []
  renderedStyles.value = ''
  renderLabels()
}

// ═══════════════════════════════════════════════════════
// 渲染
// ═══════════════════════════════════════════════════════
async function renderLabels(): Promise<void> {
  if (!selectedTemplateId.value) return
  if (!useBackendRender.value && rowsSnapshot.value.length === 0) return

  rendering.value = true
  try {
    // 路径 ①：后端装配 —— 页面只给 documentId，服务端自己取数、挑模板
    if (useBackendRender.value) {
      serverSheetHtml.value = ''
      const res: any = await printingApi.renderDocument(
        props.pageCode,
        props.documentId as number | string,
        selectedTemplateId.value,
      )
      const body = unwrap<DocumentPrintResultVO>(res)
      const html = body?.html || ''
      if (!html) throw new Error('渲染结果为空')

      const parts = extractHtmlParts(html)
      labelFragments.value = [parts.body]
      renderedStyles.value = parts.styles
      const width = positiveNumber(body?.paperWidth)
      const height = positiveNumber(body?.paperHeight)
      if (width && height) docPaper.value = { width, height }
      return
    }

    // 路径 ②：页面给数据 —— 每条行数据渲染成一张标签
    const tpl = selectedTemplate.value
    if (!tpl?.templateJson) throw new Error('模板正文为空')
    const templateJson = typeof tpl.templateJson === 'string'
      ? tpl.templateJson
      : JSON.stringify(tpl.templateJson)

    // 路径 ②a：模板声明了「每行多张」——一次请求渲染整张纸，服务端负责换行与分页
    const tplConfig = typeof tpl.templateJson === 'string'
      ? JSON.parse(tpl.templateJson)
      : tpl.templateJson
    if (Number(tplConfig?.labelsPerRow) > 1) {
      const copiesCount = Math.max(1, Number(copies.value) || 1)
      const rowData = rowsSnapshot.value.map(row => buildLabelData(props.scene, row))
      const sheetRows = copiesCount > 1
        ? Array.from({ length: copiesCount }, () => rowData).flat()
        : rowData
      const res: any = await printingApi.renderTemplate({
        templateJson,
        dataJson: JSON.stringify({ rows: sheetRows }),
      })
      const body = unwrap<any>(res)
      const html = body?.html || ''
      if (!html) throw new Error('渲染结果为空')
      serverSheetHtml.value = html
      labelFragments.value = []
      renderedStyles.value = ''
      return
    }
    serverSheetHtml.value = ''

    const partsList = await mapWithConcurrency(rowsSnapshot.value, 4, async (row) => {
      const data = buildLabelData(props.scene, row)
      const res: any = await printingApi.renderTemplate({
        templateJson,
        dataJson: JSON.stringify(data),
      })
      const body = unwrap<any>(res)
      return extractHtmlParts(body?.html || '')
    })

    labelFragments.value = partsList.map(p => p.body)
    renderedStyles.value = partsList[0]?.styles || ''
  } catch (e: any) {
    labelFragments.value = []
    renderedStyles.value = ''
    message.error('标签渲染失败：' + (e?.message || '未知错误'))
  } finally {
    rendering.value = false
  }
}

/**
 * 从渲染结果里取 body 片段与样式。
 *
 * 渲染接口返回完整 HTML（含 @page 与 body 样式）；多张标签拼到同一张纸时，
 * 必须去掉各自的 @page（否则多份规则叠加），保留其余样式（字体、条码占位样式等）。
 * 同时剔除 script：模板是管理员配置的，但没有理由让它在前台执行脚本。
 */
function extractHtmlParts(html: string): { body: string; styles: string } {
  if (!html) return { body: '', styles: '' }

  const styles: string[] = []
  const styleRe = /<style[^>]*>([\s\S]*?)<\/style>/gi
  let match: RegExpExecArray | null
  while ((match = styleRe.exec(html)) !== null) {
    styles.push(match[1] || '')
  }

  const bodyMatch = html.match(/<body[^>]*>([\s\S]*?)<\/body>/i)
  let body = bodyMatch ? bodyMatch[1] : html
  body = body.replace(/<script[\s\S]*?<\/script>/gi, '')

  const css = styles.join('\n').replace(/@page[^{]*\{[^}]*\}/gi, '')
  return { body, styles: css }
}

async function mapWithConcurrency<T, R>(
  items: T[],
  limit: number,
  worker: (item: T, index: number) => Promise<R>,
): Promise<R[]> {
  const results: R[] = new Array(items.length)
  let cursor = 0
  async function run(): Promise<void> {
    let index = cursor++
    while (index < items.length) {
      results[index] = await worker(items[index], index)
      index = cursor++
    }
  }
  await Promise.all(Array.from({ length: Math.min(limit, items.length) }, () => run()))
  return results
}

// ═══════════════════════════════════════════════════════
// 排版：拼成可打印的整页 HTML
// ═══════════════════════════════════════════════════════
/** 服务端多标签排版的整页 HTML（模板 labelsPerRow>1 时使用）；为空时走前端拼版 */
const serverSheetHtml = ref('')
const previewHtml = computed(() => serverSheetHtml.value || buildSheetHtml())

function buildSheetHtml(): string {
  if (!labelFragments.value.length) return ''

  const labelW = paperWidth.value
  const labelH = paperHeight.value
  const cols = clamp(Math.round(columns.value), 1, 6)
  const spacing = clamp(Number(gap.value) || 0, 0, 20)
  const titleH = showTitle.value ? 8 : 0
  const pageW = cols * labelW + (cols - 1) * spacing
  const pageH = labelH + titleH

  // 先按「份数」展开：每份包含当前全部数据行
  const units: string[] = []
  for (let copy = 0; copy < Math.max(1, copies.value); copy++) {
    for (const fragment of labelFragments.value) units.push(fragment)
  }

  const pages: string[] = []
  for (let start = 0; start < units.length; start += cols) {
    const pageUnits = units.slice(start, start + cols)
    const cells = pageUnits
      .map(fragment => `<div class="label-cell">${fragment}</div>`)
      .join('')
    pages.push(
      `<div class="label-page">`
      + (showTitle.value
        ? `<div class="sheet-title">${escapeHtml(sheetTitleText())}</div>`
        : '')
      + `<div class="label-row">${cells}</div>`
      + `</div>`,
    )
  }

  // 模板样式在前，排版样式在后：排版只覆盖页面结构，不碰模板组件的 inline style
  return `<!DOCTYPE html><html><head><meta charset="utf-8"><title>${escapeHtml(sheetTitleText())}</title>`
    + `<style>${renderedStyles.value}</style>`
    + `<style>`
    + `@page { size: ${fmtMm(pageW)}mm ${fmtMm(pageH)}mm; margin: 0; }`
    + `html, body { margin: 0; padding: 0; }`
    + `body { -webkit-print-color-adjust: exact; print-color-adjust: exact; }`
    + `.label-page { width: ${fmtMm(pageW)}mm; height: ${fmtMm(pageH)}mm; overflow: hidden;`
    + ` page-break-after: always; break-after: page; }`
    + `.label-page:last-child { page-break-after: auto; break-after: auto; }`
    + `.sheet-title { height: ${titleH}mm; line-height: ${titleH}mm; padding: 0 2mm;`
    + ` font: 12px "Microsoft YaHei", Arial, sans-serif; color: #333;`
    + ` white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }`
    + `.label-row { display: flex; align-items: flex-start; gap: ${fmtMm(spacing)}mm; }`
    + `.label-cell { width: ${fmtMm(labelW)}mm; height: ${fmtMm(labelH)}mm; overflow: hidden;`
    + ` page-break-inside: avoid; break-inside: avoid; }`
    + `</style></head><body>${pages.join('')}</body></html>`
}

function sheetTitleText(): string {
  const title = props.title || sceneMeta.value.defaultTitle
  return `${title}  ${totalLabels.value} 张  ${dayjs().format('YYYY-MM-DD HH:mm')}`
}

// ═══════════════════════════════════════════════════════
// 本地打印
// ═══════════════════════════════════════════════════════
async function handleLocalPrint(): Promise<void> {
  if (!previewHtml.value) {
    await renderLabels()
  }
  if (!previewHtml.value) {
    message.warning('没有可打印的标签内容')
    return
  }

  printing.value = true
  try {
    // 用隐藏 iframe 打印：PC / PDA / 移动端浏览器都走同一条路径，不依赖桌面客户端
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
      document.body.removeChild(iframe)
      message.error('无法创建打印文档')
      return
    }
    doc.open()
    doc.write(previewHtml.value)
    doc.close()

    // 等样式 / 条码图片落位，再调起浏览器打印
    await new Promise(resolve => setTimeout(resolve, 400))

    iframe.contentWindow?.focus()
    iframe.contentWindow?.print()

    setTimeout(() => {
      if (iframe.parentNode) iframe.parentNode.removeChild(iframe)
    }, 1500)

    message.success(`已发送到本地打印机（${totalLabels.value} 张标签）`)
    emit('print-success')
  } catch (e: any) {
    message.error('本地打印失败：' + (e?.message || '未知错误'))
  } finally {
    printing.value = false
  }
}

// ═══════════════════════════════════════════════════════
// 远程打印
// ═══════════════════════════════════════════════════════
watch(printMode, (mode) => {
  if (mode === 'remote' && !chainsLoaded.value && !chainsLoading.value) {
    loadChains()
  }
})

async function loadChains(): Promise<void> {
  chainsLoading.value = true
  chainError.value = ''
  try {
    const res: any = await printingApi.getChains({
      page: 1,
      size: 100,
      pageCode: props.pageCode,
    })
    const body = unwrap<any>(res)
    const records: PrintChainVO[] = Array.isArray(body?.records) ? body.records : []
    // 「已启用」规则：后端 status='ACTIVE'
    const active = records.filter(c => String(c.status || '').toUpperCase() === 'ACTIVE')

    const views: RemoteChainView[] = []
    for (const chain of active) {
      let items: ChainItemVO[] = Array.isArray(chain.items) ? [...chain.items] : []
      // 列表接口可能不带 items；详情读取失败时如实提示（不伪造节点）
      if (!items.length) {
        try {
          const detailRes: any = await printingApi.getChain(chain.chainId)
          const detail = unwrap<any>(detailRes)
          items = Array.isArray(detail?.items) ? detail.items : []
        } catch {
          items = []
        }
      }
      items = items
        .slice()
        .sort((a, b) => Number(a.stepOrder) - Number(b.stepOrder))
      views.push({ chain, items })
    }

    chains.value = views
    chainsLoaded.value = true
    selectedStepKeys.value = []
  } catch (e: any) {
    chains.value = []
    chainsLoaded.value = false
    chainError.value = `读取打印链失败：${e?.message || '未知错误'}`
  } finally {
    chainsLoading.value = false
  }
}

function stepKey(chainId: number, stepOrder: number): string {
  return `${chainId}:${stepOrder}`
}

function isStepSelected(view: RemoteChainView, item: ChainItemVO): boolean {
  return selectedStepKeys.value.includes(stepKey(view.chain.chainId, item.stepOrder))
}

function chainAllSelected(view: RemoteChainView): boolean {
  return view.items.length > 0
    && view.items.every(item => isStepSelected(view, item))
}

function chainPartSelected(view: RemoteChainView): boolean {
  return view.items.some(item => isStepSelected(view, item)) && !chainAllSelected(view)
}

function toggleStep(view: RemoteChainView, item: ChainItemVO, checked: boolean): void {
  const key = stepKey(view.chain.chainId, item.stepOrder)
  if (checked) {
    if (!selectedStepKeys.value.includes(key)) selectedStepKeys.value = [...selectedStepKeys.value, key]
  } else {
    selectedStepKeys.value = selectedStepKeys.value.filter(k => k !== key)
  }
}

function toggleChain(view: RemoteChainView, checked: boolean): void {
  const keys = view.items.map(item => stepKey(view.chain.chainId, item.stepOrder))
  const others = selectedStepKeys.value.filter(k => !keys.includes(k))
  selectedStepKeys.value = checked ? [...others, ...keys] : others
}

/** 连续步骤合并为 [startStep, endStep]，一次请求只打这一段 */
function groupContiguous(steps: number[]): Array<[number, number]> {
  const sorted = Array.from(new Set(steps)).sort((a, b) => a - b)
  const groups: Array<[number, number]> = []
  for (const step of sorted) {
    const last = groups[groups.length - 1]
    if (last && step === last[1] + 1) last[1] = step
    else groups.push([step, step])
  }
  return groups
}

function buildRemoteDataList(): Record<string, any>[] {
  const base: Record<string, any>[] = useBackendRender.value
    ? [{}]
    : rowsSnapshot.value.map(row => buildLabelData(props.scene, row))
  const list: Record<string, any>[] = []
  for (let copy = 0; copy < Math.max(1, copies.value); copy++) {
    list.push(...base)
  }
  return list
}

async function handleRemotePrint(): Promise<void> {
  if (remoteDisabled.value) {
    message.warning('远程打印已在「打印设置」中关闭，请改用本地打印')
    return
  }
  if (!selectedUnits.value) {
    message.warning('请先勾选远程打印目标节点')
    return
  }
  if (!useBackendRender.value && rowsSnapshot.value.length === 0) {
    message.warning('没有可打印的标签数据')
    return
  }

  const confirmed = await new Promise<boolean>((resolve) => {
    Modal.confirm({
      title: '确认远程打印',
      content:
        `将向 ${selectedUnits.value} 个节点提交约 ${submitCount.value} 个打印任务`
        + `（${dataCount.value} 份数据 × ${copies.value} 份）。`
        + '每个节点使用打印链上配置的模板，确定继续？',
      okText: '提交打印',
      cancelText: '取消',
      onOk: () => resolve(true),
      onCancel: () => resolve(false),
    })
  })
  if (!confirmed) return

  submitting.value = true
  let created = 0
  try {
    const dataList = buildRemoteDataList()
    const docId = useBackendRender.value ? props.documentId : null
    const documentNo = resolveLabelDocumentNo(props.scene, rowsSnapshot.value[0])

    for (const data of dataList) {
      for (const view of chains.value) {
        const steps = view.items
          .filter(item => isStepSelected(view, item))
          .map(item => Number(item.stepOrder))
          .filter(step => Number.isFinite(step))
        if (!steps.length) continue

        for (const [startStep, endStep] of groupContiguous(steps)) {
          await request.post(
            '/v2/print/tasks/by-chain',
            {
              chainId: view.chain.chainId,
              // dataJson 是对象（后端 ChainTaskExecuteRequest.dataJson 为 Map）
              dataJson: data,
              pageCode: props.pageCode,
              documentType: props.documentType || props.pageCode,
              documentId: docId !== null && docId !== undefined && docId !== '' ? docId : undefined,
              documentNo: documentNo || undefined,
              startStep,
              endStep,
            },
            // userId 走请求头（打印任务接口要求 tenantId/userId；tenantId 由拦截器统一注入）
            { headers: { userId: String(userStore.userId || 0) } },
          )
          created += endStep - startStep + 1
        }
      }
    }

    message.success(`已提交远程打印：${created} 个任务，分发到 ${selectedUnits.value} 个节点`)
    emit('print-success')
  } catch (e: any) {
    message.error('远程打印提交失败：' + (e?.message || '未知错误'))
  } finally {
    submitting.value = false
  }
}

// ═══════════════════════════════════════════════════════
// 空态跳转（真实路由，不做假入口）
// ═══════════════════════════════════════════════════════
function goTemplatePage(): void {
  router.push('/printing/template')
  visible.value = false
}

function goChainPage(): void {
  router.push('/printing/chain')
}

// ═══════════════════════════════════════════════════════
// 工具
// ═══════════════════════════════════════════════════════
function unwrap<T = any>(res: any): T {
  if (res && typeof res === 'object' && 'data' in res) return res.data as T
  return res as T
}

function clamp(value: number, min: number, max: number): number {
  if (!Number.isFinite(value)) return min
  return Math.min(max, Math.max(min, value))
}

/** 毫米数值：去掉多余的 .0，避免 60.0mm 这种输出 */
function fmtMm(value: number): string {
  return String(Math.round(value * 100) / 100)
}

const HTML_ESCAPES: Record<string, string> = {
  '&': '&amp;',
  '<': '&lt;',
  '>': '&gt;',
  '"': '&quot;',
  "'": '&#39;',
}

function escapeHtml(text: string): string {
  return (text || '').replace(/[&<>"']/g, ch => HTML_ESCAPES[ch] ?? ch)
}

defineExpose({ open })
</script>

<style scoped>
.lp-body {
  display: flex;
  gap: 16px;
  min-height: 560px;
}

.lp-options {
  width: 320px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  gap: 14px;
  max-height: 70vh;
  overflow-y: auto;
  padding-right: 4px;
}

.lp-scene {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.lp-scene-desc {
  font-size: 12px;
  color: var(--text-3, #64748b);
  line-height: 1.6;
}

.lp-scene-fields {
  font-size: 12px;
  line-height: 1.8;
  color: var(--text-3, #64748b);
}

.lp-scene-fields code {
  display: inline-block;
  margin: 1px 2px;
  padding: 0 4px;
  font-family: 'SFMono-Regular', Consolas, monospace;
  font-size: 11px;
  color: var(--text-2, #475569);
  background: var(--surface-sunken, #f1f5f9);
  border-radius: 3px;
}

.lp-group {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.lp-label {
  font-size: 13px;
  font-weight: 500;
  color: var(--text-1, #262626);
}

.lp-hint {
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-3, #64748b);
}

.lp-hint-warn {
  padding: 6px 8px;
  color: #ad6800;
  background: #fffbe6;
  border: 1px solid #ffe58f;
  border-radius: 4px;
}

.lp-actions {
  display: flex;
  gap: 8px;
  margin-top: 4px;
}

.lp-tip {
  margin-top: auto;
  padding-top: 10px;
  border-top: 1px solid var(--border-subtle, #eef2f7);
  font-size: 12px;
  line-height: 1.7;
  color: var(--text-3, #64748b);
}

.lp-remote-head {
  flex-direction: row;
  align-items: center;
  justify-content: space-between;
}

.lp-remote-loading {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: var(--text-3, #64748b);
}

.lp-chain-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-height: 300px;
  overflow-y: auto;
}

.lp-chain {
  border: 1px solid var(--border-subtle, #eef2f7);
  border-radius: 6px;
  padding: 8px 10px;
  background: var(--surface-sunken, #fafbfc);
}

.lp-chain-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.lp-chain-count {
  font-size: 12px;
  color: var(--text-3, #64748b);
  white-space: nowrap;
}

.lp-chain-desc {
  margin: 4px 0 2px;
  font-size: 12px;
  color: var(--text-3, #64748b);
}

.lp-node {
  display: flex;
  flex-direction: column;
  gap: 2px;
  margin-top: 6px;
  padding-left: 8px;
  border-left: 2px solid var(--border-subtle, #e2e8f0);
}

.lp-node-order {
  display: inline-block;
  min-width: 22px;
  color: var(--brand-500, #2f6bff);
  font-family: 'SFMono-Regular', Consolas, monospace;
}

.lp-node-printer {
  color: var(--text-3, #64748b);
}

.lp-node-tpl {
  padding-left: 22px;
  font-size: 11px;
  color: var(--text-4, #94a3b8);
}

.lp-dispatch {
  padding: 8px 10px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--text-2, #475569);
  background: #f0f7ff;
  border: 1px solid #bae0ff;
  border-radius: 4px;
}

.lp-preview {
  flex: 1;
  min-width: 0;
  border: 1px solid var(--border-subtle, #eef2f7);
  border-radius: 6px;
  background: var(--surface-sunken, #f5f7fb);
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.lp-preview-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 8px 12px;
  font-size: 13px;
  color: var(--text-1, #0f172a);
  background: var(--surface, #fff);
  border-bottom: 1px solid var(--border-subtle, #eef2f7);
}

.lp-preview-meta {
  font-size: 12px;
  color: var(--text-3, #64748b);
}

.lp-preview-scroll {
  flex: 1;
  overflow: auto;
  padding: 12px;
  min-height: 480px;
}

.lp-preview-frame {
  display: block;
  width: 100%;
  height: 58vh;
  min-height: 480px;
  border: 0;
  background: #fff;
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.08);
}

.lp-placeholder {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  padding: 24px;
  min-height: 480px;
  color: var(--text-4, #94a3b8);
  font-size: 13px;
}

.lp-empty-desc {
  font-size: 13px;
  line-height: 1.8;
  color: var(--text-2, #475569);
}

.lp-empty-desc p {
  margin: 0;
}

.lp-empty-meta {
  color: var(--text-3, #64748b);
  font-size: 12px;
}

.lp-empty-meta code {
  padding: 1px 4px;
  font-family: 'SFMono-Regular', Consolas, monospace;
  background: var(--surface-sunken, #f1f5f9);
  border-radius: 3px;
}
</style>
