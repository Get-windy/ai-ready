<template>
  <a-drawer
    :open="open"
    title="记账科目设置"
    width="760"
    :body-style="{ paddingBottom: '64px' }"
    @close="handleClose"
  >
    <a-alert
      type="info"
      show-icon
      class="map-tip"
    >
      <template #message>业务动作发生时，各记账位置该挂哪个会计科目</template>
      <template #description>
        没配的按「默认」走；配过的显示为「自定义」。改完保存即生效，之后新产生的凭证按新科目记。
      </template>
    </a-alert>

    <a-spin :spinning="loading">
      <ArVxeTable
        :data-source="rows"
        :columns="columns"
        :pagination="false"
        row-key="roleKey"
        size="small"
        bordered
       :scroll="{ x: 'max-content' }">
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'role'">
            <div class="role-cell">
              <span class="role-label">{{ record.roleLabel }}</span>
              <span class="role-desc">{{ record.roleDesc }}</span>
            </div>
          </template>
          <template v-else-if="column.key === 'subject'">
            <a-select
              v-model:value="record.effectiveCode"
              show-search
              allow-clear
              option-filter-prop="label"
              placeholder="选择科目"
              style="width: 100%"
              :options="subjectOptions"
              @change="() => (record.dirty = true)"
            />
          </template>
          <template v-else-if="column.key === 'source'">
            <a-tag :color="record.overridden ? 'blue' : 'default'">
              {{ record.overridden ? '自定义' : '默认' }}
            </a-tag>
          </template>
          <template v-else-if="column.key === 'action'">
            <a-button
              type="link"
              size="small"
              :disabled="!record.overridden"
              @click="handleReset(record)"
            >
              恢复默认
            </a-button>
          </template>
        </template>
      </ArVxeTable>
    </a-spin>

    <div class="drawer-footer">
      <a-button @click="handleClose">取消</a-button>
      <a-button
        type="primary"
        :loading="saving"
        @click="handleSave"
      >
        保存
      </a-button>
    </div>
  </a-drawer>
</template>

<script setup lang="ts">
import ArVxeTable from '@/components/ArVxeTable/index.vue'
import { ref, watch } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { accountingSubjectMapApi, accountSubjectApi } from '@/api/finance'

const props = defineProps<{ open: boolean }>()
const emit = defineEmits<{ (e: 'update:open', v: boolean): void }>()

// align 必须写成字面量类型（as const）：直接给 'center' 会被推断成 string，
// 与 a-table 的 AlignType 联合类型不兼容（vue-tsc 会报 TS2322）
const columns = [
  { key: 'role', title: '记账位置', width: 220 },
  { key: 'subject', title: '会计科目', width: 260 },
  { key: 'source', title: '来源', width: 80, align: 'center' as const },
  { key: 'action', title: '操作', width: 100, align: 'center' as const }
]

const loading = ref(false)
const saving = ref(false)
const rows = ref<any[]>([])
const subjectOptions = ref<{ value: string, label: string }[]>([])

/** 科目下拉：全量科目档案（value 用科目编码，与后端映射表口径一致） */
async function loadSubjects() {
  if (subjectOptions.value.length) return
  const res: any = await accountSubjectApi.getList()
  const list = Array.isArray(res) ? res : (res?.records || [])
  subjectOptions.value = list.map((s: any) => ({
    value: s.subjectCode,
    label: `${s.subjectCode} ${s.subjectName ?? ''}`.trim()
  }))
}

async function loadRows() {
  loading.value = true
  try {
    const res: any = await accountingSubjectMapApi.list()
    const list = Array.isArray(res) ? res : (res?.records || [])
    rows.value = list.map((r: any) => ({ ...r, dirty: false }))
  } finally {
    loading.value = false
  }
}

// 每次打开都重取：别的地方改过（或另一台机器改过）时要看到最新的
watch(
  () => props.open,
  (v) => {
    if (!v) return
    loadSubjects()
    loadRows()
  }
)

function handleClose() {
  emit('update:open', false)
}

async function handleSave() {
  const changed = rows.value.filter((r) => r.dirty)
  if (!changed.length) {
    message.info('没有需要保存的改动')
    return
  }
  const blank = changed.find((r) => !r.effectiveCode)
  if (blank) {
    message.warning(`「${blank.roleLabel}」还没有选科目`)
    return
  }
  saving.value = true
  try {
    await accountingSubjectMapApi.save(
      changed.map((r) => ({
        roleKey: r.roleKey,
        effectiveCode: r.effectiveCode,
        remark: r.remark
      }))
    )
    message.success('已保存，之后新产生的凭证按新科目记账')
    await loadRows()
  } finally {
    saving.value = false
  }
}

function handleReset(record: any) {
  Modal.confirm({
    title: `恢复「${record.roleLabel}」的默认科目？`,
    content: `默认是 ${record.defaultCode} ${record.defaultCodeName ?? ''}`.trim(),
    okText: '恢复默认',
    cancelText: '取消',
    onOk: async () => {
      await accountingSubjectMapApi.reset(record.roleKey)
      message.success('已恢复默认')
      await loadRows()
    }
  })
}
</script>

<style scoped>
.map-tip {
  margin-bottom: 12px;
}

.role-cell {
  display: flex;
  flex-direction: column;
}

.role-label {
  font-weight: 500;
}

.role-desc {
  color: var(--text-3);
  font-size: 12px;
  line-height: 1.4;
}

.drawer-footer {
  position: absolute;
  right: 0;
  bottom: 0;
  left: 0;
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  padding: 10px 16px;
  background: var(--surface);
  border-top: 1px solid var(--border-subtle);
}
</style>
