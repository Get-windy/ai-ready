<template>
  <!--
    往来单位等级维护面板（供应商 / 物流 / 其他三类共用）

    2026-09-28 等级体系重构（docs/往来单位与配送模块合并方案-20260928.md §1）：
    客户/供应商/物流各自独立建表（侧重点不同），其余类型混用 biz_party_grade（靠 gradeScope 区分）。
    客户等级沿用「资料 → 往来单位 → 客户 → 客户级别」子标签，本组件承载其余三类：
      · kind = 'supplier'  → /api/erp/partner/supplier-grades（biz_supplier_grade）
      · kind = 'logistics' → /api/erp/partner/logistics-grades（biz_logistics_grade）
      · kind = 'other'     → /api/erp/partner/other-grades（biz_party_grade，必须带 gradeScope）
  -->
  <div class="grade-panel">
    <div class="grade-toolbar">
      <a-space :size="8">
        <a-button
          type="primary"
          size="small"
          @click="openCreate"
        >
          <PlusOutlined /> 新增{{ kindLabel }}等级
        </a-button>
        <a-input
          v-model:value="keyword"
          size="small"
          style="width: 200px"
          placeholder="等级名称 / 编码"
          allow-clear
          @press-enter="loadData"
        />
        <a-checkbox
          v-model:checked="includeDisabled"
          @change="loadData"
        >
          显示停用
        </a-checkbox>
      </a-space>
      <a-button
        size="small"
        :loading="loading"
        @click="loadData"
      >
        <ReloadOutlined /> 刷新
      </a-button>
    </div>

    <ArVxeTable
      :columns="columns"
      :data-source="rows"
      :loading="loading"
      :pagination="false"
      row-key="id"
      size="small"
      :scroll="{ x: 'max-content', y: 420 }"
    >
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'status'">
          <a-tag :color="record.status === 1 ? 'green' : 'default'">
            {{ record.status === 1 ? '启用' : '停用' }}
          </a-tag>
        </template>
        <template v-else-if="column.key === 'action'">
          <a-space :size="0">
            <a-button
              type="link"
              size="small"
              @click="openEdit(asGrade(record))"
            >
              修改
            </a-button>
            <a-button
              type="link"
              size="small"
              @click="toggleStatus(asGrade(record))"
            >
              {{ record.status === 1 ? '停用' : '启用' }}
            </a-button>
            <a-popconfirm
              title="确定删除该等级吗？已被往来单位使用时不允许删除。"
              ok-text="删除"
              cancel-text="取消"
              @confirm="removeGrade(asGrade(record))"
            >
              <a-button
                type="link"
                size="small"
                danger
              >
                删除
              </a-button>
            </a-popconfirm>
          </a-space>
        </template>
      </template>
    </ArVxeTable>

    <a-modal
      v-model:open="modalVisible"
      :title="form.id ? `编辑${kindLabel}等级` : `新增${kindLabel}等级`"
      :confirm-loading="saving"
      width="560px"
      @ok="handleSave"
    >
      <a-form
        :label-col="{ span: 7 }"
        :wrapper-col="{ span: 15 }"
      >
        <a-form-item
          label="等级编码"
          required
        >
          <a-input
            v-model:value="form.gradeCode"
            size="small"
            placeholder="同一类型内唯一"
          />
        </a-form-item>
        <a-form-item
          label="等级名称"
          required
        >
          <a-input
            v-model:value="form.gradeName"
            size="small"
          />
        </a-form-item>
        <a-form-item label="级别序号">
          <a-input-number
            v-model:value="form.gradeLevel"
            :min="0"
            size="small"
            style="width: 100%"
          />
        </a-form-item>

        <!-- 供应商侧重维度 -->
        <template v-if="kind === 'supplier'">
          <a-form-item label="准时交付率">
            <a-input-number
              v-model:value="form.onTimeDeliveryRate"
              :min="0"
              :max="100"
              :precision="2"
              addon-after="%"
              size="small"
              style="width: 100%"
            />
          </a-form-item>
          <a-form-item label="质量合格率">
            <a-input-number
              v-model:value="form.qualityPassRate"
              :min="0"
              :max="100"
              :precision="2"
              addon-after="%"
              size="small"
              style="width: 100%"
            />
          </a-form-item>
          <a-form-item label="价格竞争力">
            <a-input-number
              v-model:value="form.priceCompetitiveness"
              :min="0"
              :precision="2"
              size="small"
              style="width: 100%"
            />
          </a-form-item>
          <a-form-item label="合作年限">
            <a-input-number
              v-model:value="form.cooperationYears"
              :min="0"
              :precision="2"
              size="small"
              style="width: 100%"
            />
          </a-form-item>
          <a-form-item label="考核总分">
            <a-input-number
              v-model:value="form.assessmentScore"
              :min="0"
              :precision="2"
              size="small"
              style="width: 100%"
            />
          </a-form-item>
          <a-form-item label="评分区间">
            <a-input-number
              v-model:value="form.minScore"
              :precision="2"
              size="small"
              placeholder="下界"
              style="width: 45%"
            />
            <span class="range-sep">~</span>
            <a-input-number
              v-model:value="form.maxScore"
              :precision="2"
              size="small"
              placeholder="上界"
              style="width: 45%"
            />
          </a-form-item>
        </template>

        <!-- 物流侧重维度 -->
        <template v-else-if="kind === 'logistics'">
          <a-form-item label="时效达成率">
            <a-input-number
              v-model:value="form.onTimeRate"
              :min="0"
              :max="100"
              :precision="2"
              addon-after="%"
              size="small"
              style="width: 100%"
            />
          </a-form-item>
          <a-form-item label="破损率">
            <a-input-number
              v-model:value="form.damageRate"
              :min="0"
              :max="100"
              :precision="2"
              addon-after="%"
              size="small"
              style="width: 100%"
            />
          </a-form-item>
          <a-form-item label="平均成本">
            <a-input-number
              v-model:value="form.avgCost"
              :min="0"
              :precision="2"
              size="small"
              style="width: 100%"
            />
          </a-form-item>
          <a-form-item label="覆盖区域">
            <a-input
              v-model:value="form.coverageArea"
              size="small"
            />
          </a-form-item>
          <a-form-item label="响应时长">
            <a-input-number
              v-model:value="form.responseHours"
              :min="0"
              :precision="2"
              addon-after="小时"
              size="small"
              style="width: 100%"
            />
          </a-form-item>
          <a-form-item label="评分区间">
            <a-input-number
              v-model:value="form.minScore"
              :precision="2"
              size="small"
              placeholder="下界"
              style="width: 45%"
            />
            <span class="range-sep">~</span>
            <a-input-number
              v-model:value="form.maxScore"
              :precision="2"
              size="small"
              placeholder="上界"
              style="width: 45%"
            />
          </a-form-item>
        </template>

        <!-- 其他类型：混用表只放共性字段，差异字段留 extInfo(JSON) -->
        <template v-else>
          <a-form-item label="适用类型">
            <a-input
              :value="gradeScope"
              size="small"
              disabled
            />
          </a-form-item>
          <a-form-item label="扩展属性(JSON)">
            <a-textarea
              v-model:value="form.extInfo"
              :rows="3"
              size="small"
              placeholder='差异字段兜底，如 {"creditDays": 30}'
            />
          </a-form-item>
        </template>

        <a-form-item label="排序">
          <a-input-number
            v-model:value="form.sortOrder"
            :min="0"
            size="small"
            style="width: 100%"
          />
        </a-form-item>
        <a-form-item label="说明">
          <a-textarea
            v-model:value="form.description"
            :rows="2"
            size="small"
          />
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { message } from 'ant-design-vue'
// 表格兼容层（AntD a-table API → vxe-table；不支持的特性会自动回退 a-table）
import ArVxeTable from '@/components/ArVxeTable/index.vue'
import { PlusOutlined, ReloadOutlined } from '@ant-design/icons-vue'
import {
  logisticsGradeApi,
  otherGradeApi,
  supplierGradeApi,
  type LogisticsGrade,
  type PartyGradeOther,
  type SupplierGrade
} from '@/api/erp/partner'

type GradeKind = 'supplier' | 'logistics' | 'other'
type AnyGrade = SupplierGrade | LogisticsGrade | PartyGradeOther

const props = withDefaults(defineProps<{
  /** 等级类型：客户等级不在此组件（走客户页「客户级别」子标签） */
  kind: GradeKind
  /** kind='other' 时必填：等级所属往来单位类型（值域同 party.roles） */
  gradeScope?: string
}>(), { gradeScope: 'OTHER' })

const kindLabel = computed(() => {
  switch (props.kind) {
    case 'supplier': return '供应商'
    case 'logistics': return '物流'
    default: return '其他往来单位'
  }
})

const loading = ref(false)
const saving = ref(false)
const rows = ref<AnyGrade[]>([])
const keyword = ref('')
const includeDisabled = ref(false)

const modalVisible = ref(false)
const form = reactive<Record<string, any>>({})

const api = computed(() => {
  switch (props.kind) {
    case 'supplier': return supplierGradeApi
    case 'logistics': return logisticsGradeApi
    default: return otherGradeApi
  }
})

const columns = computed(() => {
  const base: any[] = [
    { title: '等级编码', dataIndex: 'gradeCode', key: 'gradeCode', width: 130 },
    { title: '等级名称', dataIndex: 'gradeName', key: 'gradeName', width: 150 },
    { title: '级别', dataIndex: 'gradeLevel', key: 'gradeLevel', width: 70 }
  ]
  if (props.kind === 'supplier') {
    base.push(
      { title: '准时交付率(%)', dataIndex: 'onTimeDeliveryRate', key: 'onTimeDeliveryRate', width: 120 },
      { title: '质量合格率(%)', dataIndex: 'qualityPassRate', key: 'qualityPassRate', width: 120 },
      { title: '价格竞争力', dataIndex: 'priceCompetitiveness', key: 'priceCompetitiveness', width: 100 },
      { title: '考核总分', dataIndex: 'assessmentScore', key: 'assessmentScore', width: 100 }
    )
  } else if (props.kind === 'logistics') {
    base.push(
      { title: '时效达成率(%)', dataIndex: 'onTimeRate', key: 'onTimeRate', width: 120 },
      { title: '破损率(%)', dataIndex: 'damageRate', key: 'damageRate', width: 100 },
      { title: '平均成本', dataIndex: 'avgCost', key: 'avgCost', width: 100 },
      { title: '覆盖区域', dataIndex: 'coverageArea', key: 'coverageArea', width: 140 },
      { title: '响应时长(小时)', dataIndex: 'responseHours', key: 'responseHours', width: 120 }
    )
  }
  base.push(
    { title: '状态', dataIndex: 'status', key: 'status', width: 80 },
    { title: '排序', dataIndex: 'sortOrder', key: 'sortOrder', width: 70 },
    { title: '操作', key: 'action', width: 200, fixed: 'right' }
  )
  return base
})

async function loadData() {
  loading.value = true
  try {
    const params: any = {
      keyword: keyword.value || undefined,
      status: includeDisabled.value ? undefined : 1,
      pageNum: 1,
      pageSize: 200
    }
    let res: any
    if (props.kind === 'other') {
      res = await otherGradeApi.page({ ...params, gradeScope: props.gradeScope })
    } else {
      res = await (api.value as any).page(params)
    }
    rows.value = res?.records ?? res?.list ?? []
  } catch (e: any) {
    console.warn(`[${kindLabel.value}等级] 加载失败`, e)
    rows.value = []
  } finally {
    loading.value = false
  }
}

function resetForm() {
  Object.keys(form).forEach((k) => delete form[k])
  form.id = undefined
  form.gradeCode = undefined
  form.gradeName = undefined
  form.gradeLevel = 0
  form.sortOrder = 0
  form.description = undefined
  form.extInfo = undefined
  if (props.kind === 'other') {
    form.gradeScope = props.gradeScope
  }
}

function openCreate() {
  resetForm()
  modalVisible.value = true
}

/** 表格 slot 的 record 由 antdv 推断为 Record<string, any>，此处收窄回 AnyGrade（运行时即同一对象） */
function asGrade(record: Record<string, any>): AnyGrade {
  return record as AnyGrade
}

function openEdit(record: AnyGrade) {
  resetForm()
  Object.assign(form, record)
  modalVisible.value = true
}

async function handleSave() {
  if (!form.gradeCode || !form.gradeName) {
    message.warning('等级编码与名称必填')
    return
  }
  saving.value = true
  try {
    if (form.id) {
      if (props.kind === 'other') {
        await otherGradeApi.update(form.id, { ...form, gradeScope: props.gradeScope })
      } else {
        await (api.value as any).update(form.id, form)
      }
    } else if (props.kind === 'other') {
      await otherGradeApi.create({ ...form, gradeScope: props.gradeScope })
    } else {
      await (api.value as any).create(form)
    }
    message.success('保存成功')
    modalVisible.value = false
    await loadData()
  } catch (e: any) {
    message.error(e?.message || '保存失败')
  } finally {
    saving.value = false
  }
}

async function toggleStatus(record: AnyGrade) {
  const next = record.status === 1 ? 0 : 1
  try {
    if (props.kind === 'other') {
      await otherGradeApi.update(record.id, { status: next, gradeScope: props.gradeScope } as any)
    } else {
      await (api.value as any).update(record.id, { status: next })
    }
    message.success(next === 1 ? '已启用' : '已停用')
    await loadData()
  } catch (e: any) {
    message.error(e?.message || '操作失败')
  }
}

async function removeGrade(record: AnyGrade) {
  try {
    if (props.kind === 'other') {
      await otherGradeApi.delete(record.id, props.gradeScope)
    } else {
      await (api.value as any).delete(record.id)
    }
    message.success('已删除')
    await loadData()
  } catch (e: any) {
    message.error(e?.message || '删除失败')
  }
}

watch(() => [props.kind, props.gradeScope], () => loadData())
onMounted(loadData)

defineExpose({ loadData })
</script>

<style scoped>
.grade-panel {
  padding: 8px 12px;
}
.grade-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}
.range-sep {
  display: inline-block;
  width: 10%;
  text-align: center;
}
</style>
