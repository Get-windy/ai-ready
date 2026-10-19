<template>
  <a-modal
    :open="open"
    :title="`复制权限到「${targetRole?.roleName || targetRole?.roleCode || ''}」`"
    width="560px"
    :confirm-loading="saving"
    ok-text="确认复制"
    cancel-text="取消"
    @update:open="(v: boolean) => emit('update:open', v)"
    @ok="handleOk"
  >
    <a-alert
      type="warning"
      show-icon
      class="copy-modal__alert"
    >
      <template #message>
        会<b>整体覆盖</b>目标角色现有的功能权限与菜单权限
      </template>
      <template #description>
        <div class="copy-modal__desc">
          复制内容：<b>功能权限 + 菜单权限</b>（只取源角色<u>自身勾选</u>的部分，不含它继承来的）。<br>
          不复制：单据类型权限、数据范围、字段级权限、继承关系、角色基本信息。<br>
          这几项需要复制后单独配置 —— 复制完建议到「有效权限总览」核对一遍。
        </div>
      </template>
    </a-alert>

    <a-form
      layout="vertical"
      class="copy-modal__form"
    >
      <a-form-item label="源角色（从这里复制）">
        <a-select
          v-model:value="sourceRoleId"
          show-search
          :filter-option="false"
          :options="options"
          :loading="rolesLoading"
          placeholder="选择要参考的角色"
          @search="loadRoles"
          @change="loadSourceSummary"
        />
      </a-form-item>
    </a-form>

    <a-spin :spinning="summaryLoading">
      <div
        v-if="summary"
        class="copy-modal__summary"
      >
        源角色当前：有效功能权限 <b>{{ summary.permissionCount }}</b> 项
        （其中继承来的 {{ summary.inheritedCount }} 项，<u>不会被复制</u>）、
        自有菜单 <b>{{ summary.menuCount }}</b> 个。
        <br>
        ⇒ 本次实际复制：功能权限 <b>{{ summary.permissionCount - summary.inheritedCount }}</b> 项 +
        菜单 {{ summary.menuCount }} 个。
      </div>
    </a-spin>
  </a-modal>
</template>

<script setup lang="ts">
/**
 * 「复制权限」弹窗（2026-09-28 期三）
 *
 * <p>后端 `POST /api/role/{id}/copy-from/{sourceRoleId}` 早已存在（先删后插、可重复执行），
 * 但前端零入口，导致「照着一个已有角色配新角色」只能靠人工逐个勾 —— 这正是分析里说的
 * 「配置麻烦」的第三层。</p>
 *
 * <p>本组件把三件容易踩坑的事说清楚（而不是只放一个下拉）：
 * ① 复制是**全量覆盖**目标角色的功能权限与菜单权限，不是合并；
 * ② 只复制源角色**自身勾选**的权限，继承来的不复制（后端取的是直接授权）；
 * ③ 单据类型 / 数据范围 / 字段级权限 / 继承关系**不在复制范围内**。</p>
 */
import { computed, ref, watch } from 'vue'
import { message } from 'ant-design-vue'
import { roleApi, type RoleInfo } from '@/api/role'

defineOptions({ name: 'RoleCopyPermissionModal' })

const props = defineProps<{
  open: boolean
  /** 复制目标（当前行选中的角色） */
  targetRole: RoleInfo | null
}>()

const emit = defineEmits<{
  (e: 'update:open', value: boolean): void
  (e: 'done'): void
}>()

const roles = ref<RoleInfo[]>([])
const rolesLoading = ref(false)
const sourceRoleId = ref<string | undefined>(undefined)
const saving = ref(false)

interface SourceSummary {
  permissionCount: number
  inheritedCount: number
  menuCount: number
}
const summary = ref<SourceSummary | null>(null)
const summaryLoading = ref(false)

const options = computed(() =>
  roles.value
    .filter(r => String(r.id) !== String(props.targetRole?.id ?? ''))
    .map(r => ({
      label: `${r.roleName || r.roleCode || r.id}${r.roleCode ? `（${r.roleCode}）` : ''}`,
      value: String(r.id),
    })),
)

watch(
  () => props.open,
  (visible) => {
    if (!visible) return
    sourceRoleId.value = undefined
    summary.value = null
    void loadRoles()
  },
)

async function loadRoles(keyword?: string) {
  rolesLoading.value = true
  try {
    const list = unwrapRoles(await roleApi.listAll())
    const kw = (keyword || '').trim().toLowerCase()
    roles.value = kw
      ? list.filter(r => String(r.roleName || '').toLowerCase().includes(kw)
        || String(r.roleCode || '').toLowerCase().includes(kw))
      : list
  } catch (err) {
    console.warn('[角色管理] 加载角色列表失败', err)
    message.error('角色列表加载失败')
  } finally {
    rolesLoading.value = false
  }
}

/** 响应拦截器已拆包，这里兼容尚未拆包的形态 */
function unwrapRoles(res: unknown): RoleInfo[] {
  if (!res) return []
  const wrapped = res as { data?: RoleInfo[] }
  const list = Array.isArray(res) ? res : (wrapped.data ?? [])
  return Array.isArray(list) ? list : []
}

/** 选中源角色后给出「本次到底会复制多少」的量化预览 */
async function loadSourceSummary(value: unknown) {
  const id = value === undefined || value === null ? '' : String(value)
  summary.value = null
  if (!id) return
  summaryLoading.value = true
  try {
    const res = await roleApi.getEffectivePermission(id)
    const data = (res && (res as { data?: unknown }).data !== undefined)
      ? (res as { data?: { permissions?: unknown[]; menus?: unknown[] } }).data
      : (res as unknown as { permissions?: unknown[]; menus?: unknown[] })
    const permissions = data?.permissions || []
    const menus = data?.menus || []
    summary.value = {
      permissionCount: permissions.length,
      inheritedCount: permissions.filter(g => (g as { sourceRoleId?: string }).sourceRoleId).length,
      menuCount: menus.length,
    }
  } catch (err) {
    console.warn('[角色管理] 加载源角色有效权限失败', err)
    summary.value = null
  } finally {
    summaryLoading.value = false
  }
}

async function handleOk() {
  const targetId = props.targetRole?.id
  if (targetId === undefined || targetId === null) {
    message.error('缺少目标角色')
    return
  }
  if (!sourceRoleId.value) {
    message.warning('请先选择要复制的源角色')
    return
  }
  saving.value = true
  try {
    await roleApi.copyFromRole(targetId as unknown as number, sourceRoleId.value as unknown as number)
    message.success('复制成功（功能权限与菜单权限已整体覆盖）')
    emit('done')
    emit('update:open', false)
  } catch (err) {
    console.warn('[角色管理] 复制权限失败', err)
    // 失败原因（权限不足 / 源角色不存在等）由请求层的错误提示呈现，这里不吞
  } finally {
    saving.value = false
  }
}
</script>

<style scoped>
.copy-modal__alert {
  margin-bottom: 12px;
}

.copy-modal__desc {
  font-size: 12px;
  line-height: 1.8;
}

.copy-modal__form {
  margin-bottom: 4px;
}

.copy-modal__summary {
  font-size: 12px;
  line-height: 1.8;
  color: var(--text-2, #475569);
  background: var(--surface-sunken, #f5f7fb);
  border-radius: 6px;
  padding: 8px 12px;
}
</style>
