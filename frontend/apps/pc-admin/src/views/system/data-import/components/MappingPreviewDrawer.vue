<template>
  <a-drawer
    :open="open"
    title="映射预览"
    width="880px"
    :body-style="{ paddingTop: '12px' }"
    @close="emit('update:open', false)"
  >
    <a-alert
      type="info"
      show-icon
      message="把外部平台返回的一条原始 JSON 粘进来，按当前映射方案（草稿优先）走一遍转换，验证字段与转换规则是否写对。预览不会写库，也不会发布。"
      style="margin-bottom: 12px"
    />

    <div class="preview-toolbar">
      <span class="preview-label">样例 JSON</span>
      <a-space>
        <a-button
          size="small"
          :disabled="busy"
          @click="loadExportSample"
        >
          从方案导出取样例
        </a-button>
        <a-button
          size="small"
          :disabled="busy"
          @click="sampleText = ''"
        >
          清空
        </a-button>
      </a-space>
    </div>
    <a-textarea
      v-model:value="sampleText"
      :rows="10"
      placeholder='{ "customer_code": "C001", "customer_name": "张三", "detail": [ { "product_code": "P01", "qty": 2 } ] }'
      class="preview-input"
    />
    <div class="preview-actions">
      <a-button
        type="primary"
        size="small"
        :loading="busy"
        @click="runPreview"
      >
        执行预览
      </a-button>
      <span
        v-if="parseError"
        class="preview-error"
      >{{ parseError }}</span>
    </div>

    <a-divider style="margin: 16px 0" />

    <a-spin :spinning="busy">
      <template v-if="result">
        <div class="preview-section">
          <div class="preview-section-title">
            表头（header）
          </div>
          <pre class="preview-pre">{{ formatJson(result.header) }}</pre>
        </div>

        <div class="preview-section">
          <div class="preview-section-title">
            明细（details）<span class="preview-count">{{ (result.details || []).length }} 条</span>
          </div>
          <!-- 明细行的字段集合是动态的：列由数据里出现过的键实时推导 -->
          <a-table
            v-if="(result.details || []).length"
            size="small"
            :columns="detailColumns"
            :data-source="detailRows"
            :pagination="{ pageSize: 10, size: 'small', showSizeChanger: false }"
            row-key="_rowKey"
            :scroll="{ x: 'max-content' }"
          />
          <a-empty
            v-else
            description="没有明细行（或该单据类型无明细）"
            :image="null"
          />
        </div>

        <div
          v-if="(result.issues || []).length"
          class="preview-section"
        >
          <div class="preview-section-title">
            问题（issues）
          </div>
          <a-table
            size="small"
            :columns="issueColumns"
            :data-source="result.issues"
            :pagination="false"
          >
            <template #bodyCell="{ column, record, index }">
              <template v-if="column.key === 'level'">
                <a-tag :color="record.level === 'ERROR' ? 'red' : 'orange'">
                  {{ record.level === 'ERROR' ? '错误' : '警告' }}
                </a-tag>
              </template>
              <template v-if="column.key === 'rowIndex'">
                {{ record.rowIndex ?? index }}
              </template>
            </template>
          </a-table>
        </div>
      </template>
      <a-empty
        v-else-if="!busy"
        description="尚未执行预览"
        style="padding: 48px 0"
      />
    </a-spin>
  </a-drawer>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { message } from 'ant-design-vue'
import {
  syncMappingRowApi,
  type PreviewResult,
  type ValidateIssue,
} from '@/api/syncMapping'

const props = defineProps<{
  open: boolean
  profileId: number | string | null
  billType: string
}>()

const emit = defineEmits<{ (e: 'update:open', v: boolean): void }>()

const busy = ref(false)
const sampleText = ref('')
const parseError = ref('')
const result = ref<PreviewResult | null>(null)

/** 明细行数据（补一个稳定的行号列，避免 row-key 重复告警） */
const detailRows = computed(() => {
  const details = result.value?.details || []
  return details.map((d, idx) => ({ ...d, _rowKey: idx + 1 }))
})

/** 明细列：取所有行出现过的字段并集（保持首次出现顺序，最多 12 列，防止表宽爆炸） */
const detailColumns = computed(() => {
  const seen: string[] = []
  for (const row of detailRows.value) {
    for (const k of Object.keys(row)) {
      if (k === '_rowKey' || k.startsWith('__')) continue
      if (!seen.includes(k)) seen.push(k)
    }
  }
  const cols: any[] = [
    { title: '行号', key: '_rowKey', dataIndex: '_rowKey', width: 70, align: 'center' },
  ]
  for (const key of seen.slice(0, 12)) {
    cols.push({
      title: key,
      key,
      dataIndex: key,
      width: 160,
      ellipsis: true,
      customRender: ({ text }: any) => (text == null ? '' : typeof text === 'object' ? JSON.stringify(text) : String(text)),
    })
  }
  return cols
})

const issueColumns = [
  { title: '层级', key: 'level', width: 80, align: 'center' as const },
  { title: '行号', key: 'rowIndex', width: 70, align: 'center' as const },
  { title: '字段', key: 'field', dataIndex: 'field', width: 160 },
  { title: '说明', key: 'message', dataIndex: 'message' },
]

function formatJson(v: any): string {
  if (v == null) return '（空）'
  try {
    return JSON.stringify(v, null, 2)
  } catch {
    return String(v)
  }
}

/** 用导出接口拿到一条真实样例（后端 export 通常带 sample 或第一条样例行） */
async function loadExportSample() {
  if (!props.profileId) {
    message.warning('请先选择映射方案')
    return
  }
  busy.value = true
  try {
    const res: any = await syncMappingRowApi.exportJson(props.profileId, props.billType)
    const sample = res?.sample ?? res?.samples?.[0] ?? res?.data?.sample
    if (sample) {
      sampleText.value = formatJson(sample)
      message.success('已填入样例')
    } else {
      message.info('导出结果里没有样例数据，请手工粘贴一条原始 JSON')
    }
  } catch (e: any) {
    message.error(e?.message || '获取样例失败')
  } finally {
    busy.value = false
  }
}

async function runPreview() {
  parseError.value = ''
  if (!props.profileId) {
    message.warning('请先选择映射方案')
    return
  }
  const text = sampleText.value.trim()
  if (!text) {
    message.warning('请先粘贴样例 JSON')
    return
  }
  let sample: any
  try {
    sample = JSON.parse(text)
  } catch (e: any) {
    parseError.value = `JSON 解析失败：${e?.message || '格式不正确'}`
    return
  }
  busy.value = true
  try {
    const res = await syncMappingRowApi.preview(props.profileId, props.billType, sample)
    result.value = normalizeResult(res)
    const issues: ValidateIssue[] = result.value.issues || []
    const errCount = issues.filter(i => i.level === 'ERROR').length
    if (errCount > 0) message.warning(`预览完成，存在 ${errCount} 条错误`)
    else message.success('预览完成')
  } catch (e: any) {
    result.value = null
    message.error(e?.message || '预览失败')
  } finally {
    busy.value = false
  }
}

/** 后端可能把 issues 放在 data.issues，这里做一层兜底 */
function normalizeResult(res: any): PreviewResult {
  return {
    header: res?.header ?? {},
    details: Array.isArray(res?.details) ? res.details : [],
    issues: Array.isArray(res?.issues) ? res.issues : [],
  }
}

watch(
  () => props.open,
  (open) => {
    if (!open) {
      result.value = null
      parseError.value = ''
    }
  },
)
</script>

<style scoped>
.preview-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 8px;
}
.preview-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--text-1);
}
.preview-input :deep(textarea) {
  font-family: Consolas, Menlo, monospace;
  font-size: 12px;
}
.preview-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 8px;
}
.preview-error {
  color: var(--danger-500);
  font-size: 12px;
}
.preview-section {
  margin-bottom: 16px;
}
.preview-section-title {
  margin-bottom: 6px;
  font-size: 13px;
  font-weight: 600;
  color: var(--text-1);
}
.preview-count {
  margin-left: 8px;
  font-weight: 400;
  color: var(--text-3);
}
.preview-pre {
  max-height: 240px;
  margin: 0;
  padding: 8px 12px;
  overflow: auto;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-2);
  white-space: pre-wrap;
  word-break: break-all;
  background: var(--surface-sunken);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-xs);
}
</style>
