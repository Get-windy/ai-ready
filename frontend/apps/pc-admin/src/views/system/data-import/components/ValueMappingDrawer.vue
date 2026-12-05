<template>
  <a-drawer
    :open="open"
    title="值字典管理"
    width="720px"
    :body-style="{ paddingTop: '12px' }"
    @close="emit('update:open', false)"
  >
    <a-alert
      type="info"
      show-icon
      :message="`值字典用于「枚举转换 / 字典查找」：把外部平台的原始值翻译成本系统的编码或中文。当前平台：${sourceType || '-'}`"
      style="margin-bottom: 12px"
    />

    <div class="vm-toolbar">
      <a-input
        v-model:value="keyword"
        allow-clear
        placeholder="搜索编码 / 名称"
        style="width: 220px"
      />
      <a-space>
        <a-button
          size="small"
          :loading="loading"
          @click="loadList"
        >
          <template #icon>
            <ReloadOutlined />
          </template>
          刷新
        </a-button>
        <a-button
          type="primary"
          size="small"
          @click="startCreate"
        >
          <template #icon>
            <PlusOutlined />
          </template>
          新建字典
        </a-button>
      </a-space>
    </div>

    <a-spin :spinning="loading">
      <a-empty
        v-if="!loading && filtered.length === 0"
        description="暂无值字典"
        style="padding: 32px 0"
      />
      <a-table
        v-else
        size="small"
        :columns="columns"
        :data-source="filtered"
        row-key="id"
        :pagination="{ pageSize: 10, size: 'small', showSizeChanger: false }"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'code'">
            <code>{{ record.code }}</code>
          </template>
          <template v-if="column.key === 'itemCount'">
            {{ normalizeValueMapItems(record.items).length }}
          </template>
          <template v-if="column.key === 'status'">
            <a-tag :color="record.status === 0 ? 'default' : 'green'">
              {{ record.status === 0 ? '停用' : '启用' }}
            </a-tag>
          </template>
          <template v-if="column.key === 'action'">
            <a-space :size="4">
              <a-button
                type="link"
                size="small"
                @click="startEdit(record as any)"
              >
                编辑
              </a-button>
              <a-popconfirm
                title="删除后，引用该字典的转换配置将取不到值。确定删除？"
                ok-text="删除"
                cancel-text="取消"
                @confirm="onDelete(record as any)"
              >
                <a-button
                  type="link"
                  danger
                  size="small"
                >
                  删除
                </a-button>
              </a-popconfirm>
            </a-space>
          </template>
        </template>
      </a-table>
    </a-spin>

    <a-divider />

    <!-- 编辑区：键值对编辑器（支持「键值行」与「JSON 文本」两种输入方式） -->
    <div class="vm-editor">
      <div class="vm-editor-title">
        {{ editing ? `编辑字典：${form.code}` : '新建字典' }}
      </div>
      <a-form
        layout="vertical"
        size="small"
      >
        <a-row :gutter="12">
          <a-col :span="10">
            <a-form-item
              label="字典编码"
              required
            >
              <a-input
                v-model:value="form.code"
                placeholder="如 unit_map（英文/数字/下划线）"
                :disabled="!!editing"
              />
            </a-form-item>
          </a-col>
          <a-col :span="10">
            <a-form-item
              label="字典名称"
              required
            >
              <a-input
                v-model:value="form.name"
                placeholder="如 计量单位映射"
              />
            </a-form-item>
          </a-col>
          <a-col :span="4">
            <a-form-item label="状态">
              <a-switch
                :checked="form.status !== 0"
                checked-children="启用"
                un-checked-children="停用"
                @change="(v: any) => (form.status = v ? 1 : 0)"
              />
            </a-form-item>
          </a-col>
        </a-row>
        <a-form-item label="说明">
          <a-input
            v-model:value="form.description"
            placeholder="用途说明（可选）"
          />
        </a-form-item>

        <a-form-item>
          <template #label>
            <span>映射项</span>
            <a-radio-group
              v-model:value="itemMode"
              size="small"
              style="margin-left: 12px"
            >
              <a-radio-button value="rows">
                键值行
              </a-radio-button>
              <a-radio-button value="json">
                JSON 文本
              </a-radio-button>
            </a-radio-group>
          </template>

          <!-- 键值行编辑 -->
          <div
            v-if="itemMode === 'rows'"
            class="vm-items"
          >
            <div
              v-for="(it, idx) in items"
              :key="idx"
              class="vm-item-row"
            >
              <a-input
                v-model:value="it.source"
                placeholder="源值（外部平台）"
                style="width: 220px"
              />
              <span class="vm-arrow">→</span>
              <a-input
                v-model:value="it.target"
                placeholder="目标值（本系统）"
                style="width: 220px"
              />
              <a-input
                v-model:value="it.remark"
                placeholder="备注"
                style="width: 140px"
              />
              <a-button
                type="text"
                danger
                size="small"
                @click="items.splice(idx, 1)"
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
              @click="items.push({ source: '', target: '', remark: '' })"
            >
              <template #icon>
                <PlusOutlined />
              </template>
              添加映射项
            </a-button>
          </div>

          <!-- JSON 文本编辑 -->
          <template v-else>
            <a-textarea
              v-model:value="itemsJson"
              :rows="8"
              placeholder='{ "个": "PCS", "kg": "KG" }'
              style="font-family: Consolas, Menlo, monospace"
            />
            <div class="vm-tip">
              支持对象（<code>{"源值":"目标值"}</code>）或数组（<code>[{"source":"..","target":".."}]</code>）。
              切回「键值行」时会按当前文本解析。
            </div>
          </template>
        </a-form-item>
      </a-form>

      <a-space>
        <a-button
          type="primary"
          size="small"
          :loading="saving"
          :disabled="!form.code || !form.name"
          @click="onSave"
        >
          {{ editing ? '保存修改' : '创建字典' }}
        </a-button>
        <a-button
          size="small"
          @click="resetEditor"
        >
          {{ editing ? '取消编辑' : '清空' }}
        </a-button>
      </a-space>
    </div>
  </a-drawer>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { message } from 'ant-design-vue'
import { PlusOutlined, DeleteOutlined, ReloadOutlined } from '@ant-design/icons-vue'
import {
  syncValueMapApi,
  normalizeValueMapItems,
  type ValueMap,
  type ValueMapItem,
} from '@/api/syncMapping'

const props = defineProps<{
  open: boolean
  /** 值字典按源平台隔离 */
  sourceType: string
}>()

const emit = defineEmits<{
  (e: 'update:open', v: boolean): void
  /** 字典保存 / 删除后回调，父组件可刷新下拉选项 */
  (e: 'changed'): void
}>()

const loading = ref(false)
const saving = ref(false)
const keyword = ref('')
const list = ref<ValueMap[]>([])

const columns = [
  { title: '字典编码', key: 'code', dataIndex: 'code', width: 180 },
  { title: '名称', key: 'name', dataIndex: 'name', width: 160 },
  { title: '映射项', key: 'itemCount', width: 80, align: 'center' as const },
  { title: '状态', key: 'status', width: 80, align: 'center' as const },
  { title: '说明', key: 'description', dataIndex: 'description', ellipsis: true },
  { title: '操作', key: 'action', width: 120, align: 'center' as const },
]

const filtered = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return list.value
  return list.value.filter(
    v => String(v.code || '').toLowerCase().includes(kw) || String(v.name || '').toLowerCase().includes(kw),
  )
})

// ── 编辑区 ──
const editing = ref<ValueMap | null>(null)
const form = reactive<ValueMap>({
  code: '',
  name: '',
  description: '',
  sourceType: '',
  status: 1,
})
const items = ref<ValueMapItem[]>([])
const itemMode = ref<'rows' | 'json'>('rows')
const itemsJson = ref('{}')

async function loadList() {
  if (!props.sourceType) {
    list.value = []
    return
  }
  loading.value = true
  try {
    const res = await syncValueMapApi.list(props.sourceType)
    list.value = Array.isArray(res) ? res : []
  } catch (e: any) {
    list.value = []
    message.error(e?.message || '加载值字典失败')
  } finally {
    loading.value = false
  }
}

function resetEditor() {
  editing.value = null
  form.code = ''
  form.name = ''
  form.description = ''
  form.status = 1
  form.sourceType = props.sourceType
  items.value = []
  itemMode.value = 'rows'
  itemsJson.value = '{}'
}

function startCreate() {
  resetEditor()
}

function startEdit(record: ValueMap) {
  editing.value = record
  form.code = record.code
  form.name = record.name
  form.description = record.description || ''
  form.status = record.status ?? 1
  form.sourceType = record.sourceType || props.sourceType
  items.value = normalizeValueMapItems(record.items).map(it => ({ ...it }))
  itemMode.value = 'rows'
  itemsJson.value = JSON.stringify(toMappingObject(items.value), null, 2)
}

/** 键值行 → { 源值: 目标值 } */
function toMappingObject(rows: ValueMapItem[]): Record<string, string> {
  const out: Record<string, string> = {}
  for (const it of rows) {
    const k = String(it.source ?? '').trim()
    if (!k) continue
    out[k] = String(it.target ?? '')
  }
  return out
}

/** 切到 JSON 文本时，把当前键值行序列化过去 */
watch(itemMode, (mode, old) => {
  if (mode === 'json' && old === 'rows') {
    itemsJson.value = JSON.stringify(toMappingObject(items.value), null, 2)
  }
  if (mode === 'rows' && old === 'json') {
    const parsed = parseItemsJson(itemsJson.value)
    if (parsed) items.value = parsed
  }
})

function parseItemsJson(text: string): ValueMapItem[] | null {
  try {
    const parsed = JSON.parse(text || '{}')
    return normalizeValueMapItems(parsed as any)
  } catch {
    message.error('JSON 解析失败，请检查格式')
    return null
  }
}

/** 取当前要提交的映射项（按当前编辑模式解析） */
function collectItems(): ValueMapItem[] {
  if (itemMode.value === 'json') {
    const parsed = parseItemsJson(itemsJson.value)
    return parsed || []
  }
  return items.value.filter(it => String(it.source ?? '').trim() !== '')
}

async function onSave() {
  const code = String(form.code || '').trim()
  const name = String(form.name || '').trim()
  if (!code || !name) {
    message.warning('字典编码与名称必填')
    return
  }
  if (!/^[A-Za-z0-9_-]+$/.test(code)) {
    message.warning('字典编码只能包含英文、数字、下划线与连字符')
    return
  }
  const collected = collectItems()
  if (collected.length === 0) {
    message.warning('请至少配置一条映射项')
    return
  }
  saving.value = true
  try {
    const payload: Partial<ValueMap> = {
      sourceType: form.sourceType || props.sourceType,
      code,
      name,
      description: form.description || '',
      items: collected,
      status: form.status ?? 1,
    }
    if (editing.value?.id != null) {
      await syncValueMapApi.update(editing.value.id, payload)
      message.success('已保存')
    } else {
      await syncValueMapApi.create(payload)
      message.success('已创建')
    }
    resetEditor()
    await loadList()
    emit('changed')
  } catch (e: any) {
    message.error(e?.message || '保存失败')
  } finally {
    saving.value = false
  }
}

async function onDelete(record: ValueMap) {
  if (record.id == null) return
  try {
    await syncValueMapApi.remove(record.id)
    message.success('已删除')
    if (editing.value?.id === record.id) resetEditor()
    await loadList()
    emit('changed')
  } catch (e: any) {
    message.error(e?.message || '删除失败')
  }
}

watch(
  () => [props.open, props.sourceType] as const,
  ([open, st]) => {
    if (open && st) {
      resetEditor()
      loadList()
    }
  },
  { immediate: true },
)
</script>

<style scoped>
.vm-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
}
.vm-editor {
  padding: 12px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--surface-sunken);
}
.vm-editor-title {
  margin-bottom: 12px;
  font-size: 14px;
  font-weight: 600;
  color: var(--text-1);
}
.vm-items {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.vm-item-row {
  display: flex;
  align-items: center;
  gap: 8px;
}
.vm-arrow {
  color: var(--text-3);
}
.vm-tip {
  margin-top: 6px;
  font-size: 12px;
  color: var(--text-3);
  line-height: 1.6;
}
</style>
