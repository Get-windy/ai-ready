<template>
  <a-popover
    trigger="click"
    placement="bottomRight"
    :overlay-style="{ width: `${width}px` }"
    @open-change="onOpenChange"
  >
    <template #content>
      <div class="tce">
        <div class="tce-title">
          转换配置 · {{ typeLabel }}
        </div>

        <!-- direct：无需配置 -->
        <div
          v-if="type === 'direct'"
          class="tce-tip"
        >
          直接映射，不需要额外配置。
        </div>

        <!-- to_int / to_bool：无需配置 -->
        <div
          v-else-if="type === 'to_int' || type === 'to_bool'"
          class="tce-tip"
        >
          按标准规则转换，不需要额外配置。
        </div>

        <!-- default：固定填充值 -->
        <template v-else-if="type === 'default'">
          <div class="tce-label">
            固定值（源字段为空时也用它）
          </div>
          <a-input
            v-model:value="draftText"
            size="small"
            placeholder="如 0 / 未知 / 0000-00-00"
          />
        </template>

        <!-- enum / lookup：字典映射 -->
        <template v-else-if="type === 'enum' || type === 'lookup'">
          <div class="tce-label">
            方式
          </div>
          <a-radio-group
            v-model:value="enumMode"
            size="small"
            style="margin-bottom: 8px"
          >
            <a-radio-button value="dict">
              引用值字典
            </a-radio-button>
            <a-radio-button value="inline">
              内联键值对
            </a-radio-button>
          </a-radio-group>

          <template v-if="enumMode === 'dict'">
            <a-select
              v-model:value="draftValueMapCode"
              size="small"
              style="width: 100%"
              allow-clear
              show-search
              :options="valueMapOptions"
              placeholder="选择一个值字典（可在「值字典」抽屉里维护）"
              option-filter-prop="label"
            />
            <div
              v-if="valueMapOptions.length === 0"
              class="tce-tip"
            >
              该平台还没有值字典，可先切到「内联键值对」或到值字典抽屉里新建。
            </div>
          </template>

          <template v-else>
            <div
              v-for="(pair, idx) in inlinePairs"
              :key="idx"
              class="tce-pair"
            >
              <a-input
                v-model:value="pair.source"
                size="small"
                placeholder="源值"
                style="width: 110px"
              />
              <span class="tce-arrow">→</span>
              <a-input
                v-model:value="pair.target"
                size="small"
                placeholder="目标值"
                style="width: 110px"
              />
              <a-button
                type="text"
                danger
                size="small"
                @click="inlinePairs.splice(idx, 1)"
              >
                <template #icon>
                  <DeleteOutlined />
                </template>
              </a-button>
            </div>
            <a-button
              type="dashed"
              size="small"
              block
              @click="inlinePairs.push({ source: '', target: '' })"
            >
              <template #icon>
                <PlusOutlined />
              </template>
              添加键值对
            </a-button>
          </template>
        </template>

        <!-- to_date：输入格式 -->
        <template v-else-if="type === 'to_date'">
          <div class="tce-label">
            源日期格式（留空按后端默认识别）
          </div>
          <a-auto-complete
            v-model:value="draftText"
            size="small"
            style="width: 100%"
            :options="DATE_FORMAT_OPTIONS"
            placeholder="yyyy-MM-dd"
          />
          <div class="tce-tip">
            常见：<code>yyyy-MM-dd</code>、<code>yyyy/MM/dd</code>、<code>yyyyMMdd</code>、
            <code>yyyy-MM-dd HH:mm:ss</code>
          </div>
        </template>

        <!-- to_float：小数位 -->
        <template v-else-if="type === 'to_float'">
          <div class="tce-label">
            小数位数
          </div>
          <a-input-number
            v-model:value="draftScale"
            size="small"
            :min="0"
            :max="8"
            :step="1"
            style="width: 120px"
          />
        </template>

        <!-- to_str：去空格 -->
        <template v-else-if="type === 'to_str'">
          <div class="tce-label">
            选项
          </div>
          <a-checkbox v-model:checked="draftTrim">
            去除首尾空格
          </a-checkbox>
        </template>

        <div class="tce-footer">
          <a-space>
            <a-button
              size="small"
              @click="resetToDefault"
            >
              重置
            </a-button>
            <a-button
              size="small"
              type="primary"
              @click="onConfirm"
            >
              确定
            </a-button>
          </a-space>
        </div>
      </div>
    </template>

    <a-button
      size="small"
      :disabled="disabled"
      :title="summaryTooltip"
      class="tce-trigger"
      :class="{ 'tce-trigger--empty': !configured }"
    >
      <span class="tce-summary">{{ summary }}</span>
      <EditOutlined class="tce-icon" />
    </a-button>
  </a-popover>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { message } from 'ant-design-vue'
import { PlusOutlined, DeleteOutlined, EditOutlined } from '@ant-design/icons-vue'
import {
  TRANSFORM_TYPE_LABELS,
  type TransformConfig,
  type ValueMap,
} from '@/api/syncMapping'

const props = defineProps<{
  /** 当前转换类型 */
  type: string
  /** 当前转换配置（形如 { value } / { mapping } / { valueMapCode } / { format } / { scale } / { trim }） */
  config?: TransformConfig | null
  /** 可选值字典（由父组件按源平台加载） */
  valueMaps?: ValueMap[]
  disabled?: boolean
  width?: number
}>()

const emit = defineEmits<{
  (e: 'update:config', v: TransformConfig | null): void
}>()

const DATE_FORMAT_OPTIONS = [
  { value: 'yyyy-MM-dd' },
  { value: 'yyyy/MM/dd' },
  { value: 'yyyyMMdd' },
  { value: 'yyyy-MM-dd HH:mm:ss' },
  { value: 'yyyy/MM/dd HH:mm:ss' },
  { value: 'dd/MM/yyyy' },
  { value: 'MM/dd/yyyy' },
]

const typeLabel = computed(() => TRANSFORM_TYPE_LABELS[props.type] || props.type || '未设置')

/** 是否需要配置（其余类型只展示「无需配置」） */
const needsConfig = computed(() =>
  ['default', 'enum', 'lookup', 'to_date', 'to_float', 'to_str'].includes(props.type),
)

// ── 本地草稿（点「确定」才回写，避免边输边污染表格数据）──
const draftText = ref('')
const draftScale = ref<number | undefined>(undefined)
const draftTrim = ref(false)
const draftValueMapCode = ref<string | undefined>(undefined)
const inlinePairs = ref<Array<{ source: string; target: string }>>([])
const enumMode = ref<'dict' | 'inline'>('inline')

const valueMapOptions = computed(() =>
  (props.valueMaps || []).map(v => ({
    value: v.code,
    label: `${v.name || v.code}（${v.code}）`,
  })),
)

/** 把「当前配置」灌进草稿 */
function syncDraft() {
  const cfg = props.config || {}
  draftText.value = cfg.value != null ? String(cfg.value) : ''
  draftScale.value = cfg.scale != null ? Number(cfg.scale) : undefined
  draftTrim.value = cfg.trim === true
  draftValueMapCode.value = cfg.valueMapCode || undefined
  const mapping = cfg.mapping && typeof cfg.mapping === 'object' ? cfg.mapping : null
  inlinePairs.value = mapping
    ? Object.entries(mapping).map(([source, target]) => ({ source, target: String(target ?? '') }))
    : []
  enumMode.value = cfg.valueMapCode ? 'dict' : (mapping ? 'inline' : 'dict')
}

watch(
  () => [props.type, props.config] as const,
  () => syncDraft(),
  { immediate: true, deep: true },
)

function onOpenChange(open: boolean) {
  if (open) syncDraft()
}

/** 触发按钮上的摘要文案 */
const summary = computed(() => {
  const cfg = props.config || {}
  switch (props.type) {
    case 'default':
      return cfg.value != null && String(cfg.value) !== '' ? `= ${cfg.value}` : '未设置'
    case 'enum':
    case 'lookup':
      if (cfg.valueMapCode) return `字典 ${cfg.valueMapCode}`
      if (cfg.mapping && Object.keys(cfg.mapping).length) return `${Object.keys(cfg.mapping).length} 条键值`
      return '未设置'
    case 'to_date':
      return cfg.format ? String(cfg.format) : '默认格式'
    case 'to_float':
      return cfg.scale != null ? `${cfg.scale} 位小数` : '默认精度'
    case 'to_str':
      return cfg.trim ? '去空格' : '原样'
    default:
      return '无需配置'
  }
})

const configured = computed(() => {
  const cfg = props.config || {}
  switch (props.type) {
    case 'default': return cfg.value != null && String(cfg.value) !== ''
    case 'enum':
    case 'lookup': return !!cfg.valueMapCode || !!(cfg.mapping && Object.keys(cfg.mapping).length)
    case 'to_date': return !!cfg.format
    case 'to_float': return cfg.scale != null
    case 'to_str': return cfg.trim === true
    default: return true
  }
})

const summaryTooltip = computed(() => {
  if (props.disabled) return '当前方案只读，无法修改转换配置'
  if (!needsConfig.value) return `${typeLabel.value} 不需要额外配置`
  return `点击配置（${summary.value}）`
})

/** 清掉与当前类型无关的键，保证 transformConfig 形状干净 */
function normalizeConfig(type: string, cfg: TransformConfig): TransformConfig {
  switch (type) {
    case 'default': return { value: cfg.value }
    case 'enum':
    case 'lookup':
      return cfg.valueMapCode
        ? { valueMapCode: cfg.valueMapCode }
        : { mapping: cfg.mapping || {} }
    case 'to_date': return { format: cfg.format || '' }
    case 'to_float': return { scale: cfg.scale ?? 0 }
    case 'to_str': return { trim: !!cfg.trim }
    default: return {}
  }
}

function onConfirm() {
  const type = props.type
  if (type === 'default') {
    if (!String(draftText.value).trim()) {
      message.warning('默认值不能为空')
      return
    }
    emit('update:config', { value: draftText.value })
  } else if (type === 'enum' || type === 'lookup') {
    if (enumMode.value === 'dict') {
      if (!draftValueMapCode.value) {
        message.warning('请选择值字典，或切换到「内联键值对」')
        return
      }
      emit('update:config', { valueMapCode: draftValueMapCode.value })
    } else {
      const mapping: Record<string, string> = {}
      for (const p of inlinePairs.value) {
        const k = String(p.source ?? '').trim()
        if (!k) continue
        mapping[k] = p.target
      }
      if (!Object.keys(mapping).length) {
        message.warning('请至少填写一条键值对')
        return
      }
      emit('update:config', normalizeConfig(type, { mapping }))
    }
  } else if (type === 'to_date') {
    emit('update:config', { format: String(draftText.value || '').trim() })
  } else if (type === 'to_float') {
    emit('update:config', { scale: Number(draftScale.value ?? 0) })
  } else if (type === 'to_str') {
    emit('update:config', { trim: draftTrim.value })
  } else {
    emit('update:config', null)
  }
}

/** 局部重置：按当前类型给一个合理的默认配置 */
function resetToDefault() {
  const type = props.type
  if (type === 'default') {
    // default 类型必须有值：只清输入框，让用户自己填
    draftText.value = ''
  } else {
    emit('update:config', normalizeConfig(type, {}))
    message.info('已重置为默认配置')
    return
  }
  draftScale.value = undefined
  draftTrim.value = false
  draftValueMapCode.value = undefined
  inlinePairs.value = []
}
</script>

<style scoped>
.tce {
  min-width: 220px;
}
.tce-title {
  margin-bottom: 8px;
  font-size: 13px;
  font-weight: 600;
  color: var(--text-1);
}
.tce-label {
  margin-bottom: 4px;
  font-size: 12px;
  color: var(--text-2);
}
.tce-tip {
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-3);
}
.tce-pair {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-bottom: 6px;
}
.tce-arrow {
  color: var(--text-3);
}
.tce-footer {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}
.tce-trigger {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  max-width: 100%;
}
.tce-trigger--empty {
  color: var(--text-3);
}
.tce-summary {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 96px;
}
.tce-icon {
  font-size: 12px;
  color: var(--text-3);
}
</style>
