<template>
  <ErrorBoundary>
    <PageContainer full-height>
      <template #header>
        <div class="dept-page-header">
          <div class="dept-page-header-left">
            <a-breadcrumb>
              <a-breadcrumb-item>
                <router-link to="/">
                  首页
                </router-link>
              </a-breadcrumb-item>
              <a-breadcrumb-item>组织架构</a-breadcrumb-item>
            </a-breadcrumb>
            <h2 class="dept-page-header-title">
              组织架构
            </h2>
          </div>
          <div class="dept-page-header-right">
            <a-space :size="8">
              <a-button @click="toggleExpandAll">
                {{ expandAll ? '全部折叠' : '全部展开' }}
              </a-button>
              <a-button
                :loading="loading"
                @click="load"
              >
                <template #icon>
                  <ReloadOutlined />
                </template>
                刷新
              </a-button>
              <a-button
                v-if="canCreate"
                type="primary"
                @click="openCreate(null)"
              >
                <template #icon>
                  <PlusOutlined />
                </template>
                新增部门
              </a-button>
            </a-space>
          </div>
        </div>
      </template>

      <a-alert
        type="info"
        show-icon
        class="dept-hint"
      >
        <template #message>
          部门层级是「数据可见范围」判定的基础
        </template>
        <template #description>
          角色的数据范围设为「本部门 / 本部门及以下」时，系统按这里的父子关系与祖级路径过滤数据；
          改了上级部门，该角色的数据范围随之变化。新租户开通时会自动复制一套标准组织架构。
        </template>
      </a-alert>

      <a-table
        v-model:expanded-row-keys="expandedKeys"
        :columns="columns"
        :data-source="tree"
        :loading="loading"
        :pagination="false"
        :scroll="{ x: 1100 }"
        row-key="id"
        size="middle"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'departmentName'">
            <span class="dept-name">{{ record.departmentName }}</span>
            <a-tag
              v-if="record.status === 1"
              color="red"
              class="dept-tag"
            >
              停用
            </a-tag>
          </template>

          <template v-else-if="column.key === 'departmentCode'">
            <span class="dept-code">{{ record.departmentCode || '—' }}</span>
          </template>

          <template v-else-if="column.key === 'status'">
            <a-switch
              :checked="record.status === 0"
              :disabled="!canEdit"
              checked-children="启用"
              un-checked-children="停用"
              @change="(v: any) => onToggleStatus(asDept(record), v)"
            />
          </template>

          <template v-else-if="column.key === 'action'">
            <a-space :size="8">
              <a
                v-if="canCreate"
                @click="openCreate(asDept(record))"
              >新增下级</a>
              <a
                v-if="canEdit"
                @click="openEdit(asDept(record))"
              >编辑</a>
              <a-popconfirm
                v-if="canDelete"
                title="确定删除该部门吗？（有下级部门或已挂员工时会被拒绝）"
                ok-text="删除"
                cancel-text="取消"
                @confirm="onDelete(asDept(record))"
              >
                <a class="dept-danger">删除</a>
              </a-popconfirm>
            </a-space>
          </template>
        </template>
      </a-table>

      <a-modal
        v-model:open="formVisible"
        :title="editingId ? '编辑部门' : '新增部门'"
        :confirm-loading="saving"
        :width="620"
        @ok="onSubmit"
      >
        <a-form
          ref="formRef"
          :model="form"
          :rules="rules"
          :label-col="{ span: 5 }"
          :wrapper-col="{ span: 18 }"
        >
          <a-form-item
            label="上级部门"
            name="parentId"
          >
            <a-tree-select
              v-model:value="form.parentId"
              :tree-data="parentOptions"
              :dropdown-style="{ maxHeight: '320px', overflow: 'auto' }"
              placeholder="不选则为顶级部门"
              allow-clear
              tree-default-expand-all
            />
          </a-form-item>
          <a-form-item
            label="部门名称"
            name="departmentName"
          >
            <a-input
              v-model:value="form.departmentName"
              placeholder="如：财务部"
              :maxlength="50"
            />
          </a-form-item>
          <a-form-item
            label="部门编码"
            name="departmentCode"
          >
            <a-input
              v-model:value="form.departmentCode"
              placeholder="分级编码，如 10（一级）、1001（二级）"
              :maxlength="30"
            />
            <span class="dept-form-hint">对齐用友/金蝶的分级编码惯例；留空亦可，但填了便于与外部系统对账</span>
          </a-form-item>
          <a-form-item
            label="负责人"
            name="leaderName"
          >
            <a-input
              v-model:value="form.leaderName"
              placeholder="选填"
              :maxlength="50"
            />
          </a-form-item>
          <a-row :gutter="12">
            <a-col :span="12">
              <a-form-item
                label="联系电话"
                name="phone"
                :label-col="{ span: 10 }"
                :wrapper-col="{ span: 13 }"
              >
                <a-input
                  v-model:value="form.phone"
                  :maxlength="20"
                />
              </a-form-item>
            </a-col>
            <a-col :span="12">
              <a-form-item
                label="邮箱"
                name="email"
                :label-col="{ span: 6 }"
                :wrapper-col="{ span: 17 }"
              >
                <a-input
                  v-model:value="form.email"
                  :maxlength="64"
                />
              </a-form-item>
            </a-col>
          </a-row>
          <a-form-item
            label="排序号"
            name="sort"
          >
            <a-input-number
              v-model:value="form.sort"
              :min="0"
              :max="9999"
              style="width: 160px"
            />
            <span class="dept-form-hint">同级内从小到大</span>
          </a-form-item>
          <a-form-item
            label="状态"
            name="status"
          >
            <a-radio-group v-model:value="form.status">
              <a-radio :value="0">
                启用
              </a-radio>
              <a-radio :value="1">
                停用
              </a-radio>
            </a-radio-group>
          </a-form-item>
          <a-form-item
            label="备注"
            name="description"
          >
            <a-textarea
              v-model:value="form.description"
              :rows="2"
              :maxlength="200"
            />
          </a-form-item>
        </a-form>
      </a-modal>
    </PageContainer>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { message, type FormInstance } from 'ant-design-vue'
import type { RuleObject } from 'ant-design-vue/es/form'
import { PlusOutlined, ReloadOutlined } from '@ant-design/icons-vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import departmentApi, { type DepartmentInfo } from '@/api/department'
import { useUserStore } from '@/stores/user'

const userStore = useUserStore()
const canCreate = computed(() => userStore.hasPermission('tenant-admin:department:create'))
const canEdit = computed(() => userStore.hasPermission('tenant-admin:department:edit'))
const canDelete = computed(() => userStore.hasPermission('tenant-admin:department:delete'))

const loading = ref(false)
const saving = ref(false)
const tree = ref<DepartmentInfo[]>([])
const expandedKeys = ref<Array<string | number>>([])
const expandAll = ref(true)

const columns = [
  { title: '部门名称', key: 'departmentName', dataIndex: 'departmentName', width: 260 },
  { title: '部门编码', key: 'departmentCode', dataIndex: 'departmentCode', width: 120 },
  { title: '负责人', key: 'leaderName', dataIndex: 'leaderName', width: 110 },
  { title: '联系电话', key: 'phone', dataIndex: 'phone', width: 140 },
  { title: '排序', key: 'sort', dataIndex: 'sort', width: 80 },
  { title: '状态', key: 'status', width: 110 },
  { title: '操作', key: 'action', width: 200, fixed: 'right' as const },
]

/**
 * 后端统一响应经拦截器拆包后可能直接是数组，也可能是 `{ data: [...] }`。
 * 两种都兼容，避免「字段名对不上就静默空白」这类难排查的故障。
 */
function unwrapList(res: unknown): DepartmentInfo[] {
  if (Array.isArray(res)) return res as DepartmentInfo[]
  const anyRes = res as Record<string, unknown> | null
  if (anyRes && Array.isArray(anyRes.data)) return anyRes.data as DepartmentInfo[]
  return []
}

function collectIds(list: DepartmentInfo[], out: Array<string | number> = []) {
  for (const node of list) {
    out.push(node.id)
    if (node.children?.length) collectIds(node.children, out)
  }
  return out
}

async function load() {
  loading.value = true
  try {
    const res = await departmentApi.getTree()
    tree.value = unwrapList(res)
    if (expandAll.value) {
      expandedKeys.value = collectIds(tree.value)
    }
  } catch (err) {
    console.warn('[组织架构] 加载失败', err)
    message.error('组织架构加载失败')
    tree.value = []
  } finally {
    loading.value = false
  }
}

function toggleExpandAll() {
  expandAll.value = !expandAll.value
  expandedKeys.value = expandAll.value ? collectIds(tree.value) : []
}

/* ── 表单 ── */
const formVisible = ref(false)
const editingId = ref<string | number | null>(null)
const formRef = ref<FormInstance>()
const form = reactive({
  parentId: undefined as number | undefined,
  departmentName: '',
  departmentCode: '',
  leaderName: '',
  phone: '',
  email: '',
  sort: 0,
  status: 0,
  description: '',
})

// 显式标注为 antd 规则表类型：否则 `trigger: 'blur'` 会被推断成 string，与 RuleObject 的字面量联合不兼容
const rules: Record<string, RuleObject | RuleObject[]> = {
  departmentName: [{ required: true, message: '请填写部门名称', trigger: 'blur' }],
}

/**
 * 上级部门候选。编辑时排除自身 —— 把自己设成自己的上级会形成环，
 * 而部门环会让「本部门及以下」的祖先链计算无限展开。
 */
const parentOptions = computed(() => toSelectNodes(tree.value, editingId.value))

function toSelectNodes(list: DepartmentInfo[], excludeId: string | number | null): any[] {
  return list
    .filter(node => node.id !== excludeId)
    .map(node => ({
      label: node.departmentName,
      value: node.id,
      children: node.children?.length ? toSelectNodes(node.children, excludeId) : undefined,
    }))
}

function resetForm() {
  form.parentId = undefined
  form.departmentName = ''
  form.departmentCode = ''
  form.leaderName = ''
  form.phone = ''
  form.email = ''
  form.sort = 0
  form.status = 0
  form.description = ''
}

/** 表格 slot 的 record 由 antdv 推断为 Record<string, any>，此处收窄回 DepartmentInfo（运行时即同一对象） */
function asDept(record: Record<string, any>): DepartmentInfo {
  return record as DepartmentInfo
}

function openCreate(parent: DepartmentInfo | null) {
  editingId.value = null
  resetForm()
  if (parent) form.parentId = parent.id
  formVisible.value = true
}

function openEdit(record: DepartmentInfo) {
  editingId.value = record.id
  resetForm()
  form.parentId = record.parentId && record.parentId !== 0 ? record.parentId : undefined
  form.departmentName = record.departmentName || ''
  form.departmentCode = record.departmentCode || ''
  form.leaderName = record.leaderName || ''
  form.phone = record.phone || ''
  form.email = record.email || ''
  form.sort = record.sort ?? 0
  form.status = record.status ?? 0
  form.description = record.description || ''
  formVisible.value = true
}

async function onSubmit() {
  try {
    await formRef.value?.validate()
  } catch {
    return
  }
  saving.value = true
  try {
    const payload = {
      parentId: form.parentId ?? 0,
      departmentName: form.departmentName.trim(),
      departmentCode: form.departmentCode.trim() || undefined,
      leaderName: form.leaderName.trim() || undefined,
      phone: form.phone.trim() || undefined,
      email: form.email.trim() || undefined,
      sort: form.sort,
      status: form.status,
      description: form.description.trim() || undefined,
    }
    if (editingId.value !== null) {
      await departmentApi.update(editingId.value as number, payload)
      message.success('部门已更新')
    } else {
      await departmentApi.create(payload)
      message.success('部门已创建')
    }
    formVisible.value = false
    await load()
  } catch (err) {
    message.error((err as Error)?.message || '保存失败')
  } finally {
    saving.value = false
  }
}

async function onDelete(record: DepartmentInfo) {
  try {
    await departmentApi.delete(record.id)
    message.success('部门已删除')
    await load()
  } catch (err) {
    // 有下级 / 有员工时后端会拒绝，这里把它的话原样给用户（比「删除失败」有用）
    message.error((err as Error)?.message || '删除失败')
  }
}

async function onToggleStatus(record: DepartmentInfo, checked: boolean) {
  const next = checked ? 0 : 1
  try {
    await departmentApi.updateStatus(record.id, next)
    record.status = next
    message.success(next === 0 ? '部门已启用' : '部门已停用')
  } catch (err) {
    message.error((err as Error)?.message || '状态更新失败')
  }
}

onMounted(load)
</script>

<style scoped>
.dept-page-header {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
}

.dept-page-header-title {
  margin: 6px 0 0;
  font-size: 18px;
  font-weight: 600;
}

.dept-hint {
  margin-bottom: 12px;
}

.dept-name {
  font-weight: 500;
}

.dept-tag {
  margin-left: 8px;
}

.dept-code {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  color: #595959;
}

.dept-danger {
  color: #ff4d4f;
}

.dept-form-hint {
  margin-left: 8px;
  color: #8c8c8c;
  font-size: 12px;
}
</style>
