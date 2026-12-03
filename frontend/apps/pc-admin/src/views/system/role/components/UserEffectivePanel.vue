<template>
  <div>
    <a-alert
      type="info"
      show-icon
      class="section-intro"
    >
      <template #message>
        <div class="section-intro__title">
          用户的有效权限 = 它全部直接角色 ∪ 各角色的继承链
        </div>
        <div class="section-intro__body">
          这里按「逐角色聚合」的方式展示，便于定位某条权限到底是哪个角色给的（这是排查
          「他为什么能看见」最快的一条路）。权限码总数以服务端返回的权威口径为准，
          与逐角色并集不一致时会在下方提示。
        </div>
      </template>
    </a-alert>

    <div
      v-if="showPicker"
      class="eff-toolbar"
    >
      <a-select
        v-model:value="selectedUserId"
        show-search
        :filter-option="false"
        :options="userOptions"
        :loading="userOptionsLoading"
        placeholder="选择用户（可搜账号）"
        style="width: 320px"
        @search="loadUserOptions"
        @change="onUserChange"
      />
      <span class="eff-toolbar__hint">
        数据范围与字段级权限按角色逐条配置，逐角色查看更准确 —— 可切到左侧「按角色」
      </span>
    </div>

    <a-spin :spinning="userLoading">
      <template v-if="userResult">
        <a-descriptions
          bordered
          size="small"
          :column="3"
          class="eff-desc"
        >
          <a-descriptions-item label="账号">
            {{ userResult.user.username || '-' }}
          </a-descriptions-item>
          <a-descriptions-item label="姓名">
            {{ userResult.user.nickname || '-' }}
          </a-descriptions-item>
          <a-descriptions-item label="直接角色">
            {{ userResult.rows.length }} 个
          </a-descriptions-item>
        </a-descriptions>

        <div class="eff-cards">
          <div
            v-for="card in userCards"
            :key="card.key"
            class="eff-card"
          >
            <div class="eff-card__value">
              {{ card.value }}
            </div>
            <div class="eff-card__label">
              {{ card.label }}
            </div>
            <div class="eff-card__hint">
              {{ card.hint }}
            </div>
          </div>
        </div>

        <a-alert
          v-if="userResult.mismatchHint"
          type="warning"
          show-icon
          class="section-intro"
          :message="userResult.mismatchHint"
        />

        <a-card
          size="small"
          class="eff-block"
          title="角色构成（含继承展开）"
        >
          <ArVxeTable
            size="small"
            :columns="userRoleColumns"
            :data-source="userResult.rows"
            :pagination="false"
            row-key="roleId"
           :scroll="{ x: 'max-content' }">
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'status'">
                <a-tag :color="record.status === 0 ? 'green' : 'red'">
                  {{ record.status === 0 ? '启用' : '停用' }}
                </a-tag>
              </template>
              <template v-else-if="column.key === 'lineage'">
                <span v-if="record.lineageNames.length">{{ record.lineageNames.join(' → ') }}</span>
                <span
                  v-else
                  class="eff-muted"
                >无继承</span>
              </template>
              <template v-else>
                {{ rowText(asUserRoleRow(record), column.dataIndex) }}
              </template>
            </template>
          </ArVxeTable>
        </a-card>

        <a-card
          size="small"
          class="eff-block"
          :title="`有效功能权限（逐角色聚合 ${userResult.permissions.length} 项）`"
        >
          <EffectiveGrantList
            variant="permission"
            source-mode="user"
            :grants="userResult.permissions"
          />
        </a-card>

        <a-card
          size="small"
          class="eff-block"
          :title="`可见菜单（${userResult.menus?.length ?? 0} 个）`"
        >
          <EffectiveGrantList
            v-if="userResult.menus"
            variant="menu"
            :grants="userResult.menus"
          />
          <a-empty
            v-else
            :image="false"
            description="未取到（菜单接口失败，或该用户无可见菜单）"
          />
        </a-card>

        <a-card
          size="small"
          class="eff-block"
          :title="`可用单据类型（按直接角色聚合 ${userResult.billTypes.length} 类）`"
        >
          <EffectiveGrantList
            variant="billType"
            source-mode="user"
            :grants="userResult.billTypes"
          />
        </a-card>
      </template>
      <a-empty
        v-else
        :image="false"
        :description="showPicker ? '先在上方选择一个用户' : '未指定用户'"
      />
    </a-spin>
  </div>
</template>

<script setup lang="ts">
import ArVxeTable from '@/components/ArVxeTable/index.vue'
/**
 * UserEffectivePanel - 「有效权限」按用户视图（可嵌入的面板）
 *
 * <p>原 `effective.vue` 的「按用户」视图：用户 → 直接角色（`/user-permission/user/{id}/role-ids`）
 * → 逐个角色复用角色级接口 → 并集，因此每条都能追到「哪个角色给的」。
 * 权限码总数另取服务端权威口径（`/user-permission/user/{id}/permissions`，
 * 它含超管 / 租户超管的短路），两者不一致时明确提示，不假装一致。</p>
 *
 * <p><b>本面板不碰 route / router</b>：URL 同步是页面级职责，由 `effective.vue` 外壳负责。
 * 面板只做两件事 —— `:userId` 变化即重载、用户手选后把值 `update:userId` 抛给宿主。</p>
 */
import { computed, ref, watch } from 'vue'
import { message } from 'ant-design-vue'
import { roleApi, type EffectiveGrant, type RoleEffectivePermission, type RoleInfo } from '@/api/role'
import { permissionApi } from '@/api/permission'
import { userApi, type UserInfo } from '@/api/user'
import menuApi from '@/api/menu'
import EffectiveGrantList from './EffectiveGrantList.vue'
import { asId, unwrap } from '../effectiveShared'

defineOptions({ name: 'UserEffectivePanel' })

const props = withDefaults(
  defineProps<{
    /** 要看哪个用户（雪花 ID，字符串；缺省 = 未指定） */
    userId?: string
    /** 是否渲染用户下拉：true = 面板自带选择器（独立页面用）；false = 由宿主页决定用户（嵌入用） */
    showPicker?: boolean
  }>(),
  { showPicker: false },
)

const emit = defineEmits<{
  /** 用户在下拉里手选了用户（同上，是「选了哪个用户」的 id）：抛给宿主 */
  (e: 'update:userId', userId: string): void
}>()

const userOptions = ref<{ label: string; value: string }[]>([])
const userOptionsLoading = ref(false)
const selectedUserId = ref<string | undefined>(undefined)
const userLoading = ref(false)

interface UserRoleRow {
  roleId: string
  roleName: string
  roleCode: string
  status?: number
  /** 该角色继承链上的祖先角色名（不含自身） */
  lineageNames: string[]
  permissionCount: number
}

interface UserResult {
  user: UserInfo
  rows: UserRoleRow[]
  /** 逐角色聚合出的功能权限（来源已换成「来自哪个角色」） */
  permissions: EffectiveGrant[]
  /** 可见菜单（服务端按用户算，含继承展开）；取不到时为 null */
  menus: EffectiveGrant[] | null
  /** 单据类型（按运行时口径：只算直接角色） */
  billTypes: EffectiveGrant[]
  /** 服务端权威权限码条数 */
  authoritativeCodeCount: number | null
  mismatchHint: string
}

const userResult = ref<UserResult | null>(null)

const userRoleColumns = [
  { title: '角色', dataIndex: 'roleName', key: 'roleName', width: 200 },
  { title: '编码', dataIndex: 'roleCode', key: 'roleCode', width: 180 },
  { title: '状态', dataIndex: 'status', key: 'status', width: 90 },
  { title: '继承链', dataIndex: 'lineage', key: 'lineage' },
  { title: '有效权限', dataIndex: 'permissionCount', key: 'permissionCount', width: 110 },
]

/** 表格 slot 的 record 由 antdv 推断为 Record<string, any>，此处收窄回 UserRoleRow（运行时即同一对象） */
function asUserRoleRow(record: Record<string, any>): UserRoleRow {
  return record as UserRoleRow
}

/** 模板表达式不做 TS 断言，统一走取值函数；key 取 antd 列的 dataIndex（string | number | 数组），此处统一转字符串 */
function rowText(record: UserRoleRow, key?: unknown) {
  const value = key != null ? (record as unknown as Record<string, unknown>)[String(key)] : undefined
  return value === undefined || value === null || value === '' ? '-' : String(value)
}

/** 用户下拉：远程搜索（租户可能有成百上千用户，全量拉下来不划算） */
async function loadUserOptions(keyword?: string) {
  userOptionsLoading.value = true
  try {
    const page = unwrap<{ records?: UserInfo[] }>(
      await userApi.getPage({ pageNum: 1, pageSize: 50, username: (keyword || '').trim() || undefined }),
    )
    const records = page?.records || []
    userOptions.value = records.map(u => ({
      label: `${u.nickname || u.username || u.id}${u.username ? `（${u.username}）` : ''}`,
      value: asId(u.id),
    }))
  } catch (err) {
    console.warn('[有效权限总览] 加载用户列表失败', err)
    message.error('用户列表加载失败')
  } finally {
    userOptionsLoading.value = false
  }
}

/** 只用到 id/roleName/roleCode；id 兼容雪花字符串，故放宽为 number | string */
type RoleBrief = Pick<RoleInfo, 'roleName' | 'roleCode'> & { id: number | string }

/** 用户视图里「本角色」要改口径为「来自某角色」：把直接授权也标注上角色名 */
function asUserViewGrant(grant: EffectiveGrant, role: RoleBrief): EffectiveGrant {
  if (grant.sourceRoleId) {
    return { ...grant, sourceRoleName: grant.sourceRoleName || String(grant.sourceRoleId) }
  }
  return {
    ...grant,
    sourceRoleId: asId(role.id),
    sourceRoleName: role.roleName || role.roleCode || asId(role.id),
  }
}

/** 菜单树拍平成清单（来源用菜单接口的结果，不按角色反推） */
function flattenMenuGrants(nodes: unknown[] | undefined, out: EffectiveGrant[] = []): EffectiveGrant[] {
  for (const raw of nodes || []) {
    const node = raw as { id?: unknown; menuName?: string; menuCode?: string; children?: unknown[] }
    out.push({ id: asId(node.id), name: node.menuName, code: node.menuCode })
    if (node.children?.length) flattenMenuGrants(node.children, out)
  }
  return out
}

async function loadUserEffective(userId?: string) {
  const id = userId || selectedUserId.value
  if (!id) return
  userLoading.value = true
  userResult.value = null
  try {
    const [userRes, roleIdsRes, codesRes, menusRes] = await Promise.allSettled([
      userApi.getById(id as unknown as number),
      permissionApi.getUserRoleIds(id),
      permissionApi.getUserEffectivePermissions(id),
      menuApi.getUserMenus(id as unknown as number),
    ])

    if (userRes.status !== 'fulfilled' || !unwrap<UserInfo>(userRes.value)) {
      message.error('用户信息加载失败')
      return
    }
    const user = unwrap<UserInfo>(userRes.value) as UserInfo

    const roleIds = roleIdsRes.status === 'fulfilled'
      ? (unwrap<unknown[]>(roleIdsRes.value) || []).map(asId)
      : []
    if (roleIdsRes.status !== 'fulfilled') {
      message.error('用户角色加载失败，无法逐角色聚合')
    }

    // 逐角色复用「角色级有效权限」接口：这样每条权限都能追到具体角色
    const roleResults = await Promise.all(
      roleIds.map(async rid => unwrap<RoleEffectivePermission>(await roleApi.getEffectivePermission(rid))),
    )

    const permissions: EffectiveGrant[] = []
    const billTypes: EffectiveGrant[] = []
    const seenPerm = new Set<string>()
    const seenBill = new Set<string>()
    const rows: UserRoleRow[] = []
    // 角色名兜底：优先用接口返回的角色名（/role/list 的 RoleInfo）
    const allRoles = unwrap<RoleInfo[]>(await roleApi.listAll().catch(() => null)) || []
    const roleNameById = new Map(allRoles.map(r => [asId(r.id), r]))

    roleResults.forEach((data, index) => {
      const roleId = roleIds[index]
      if (!data) return
      // 只用到 id / roleName / roleCode：用 RoleBrief 表达，避免为兜底对象补齐 RoleInfo 的全部必填字段
      const roleInfo: RoleBrief =
        roleNameById.get(roleId) || { id: roleId, roleName: data.roleName, roleCode: '' }
      rows.push({
        roleId,
        roleName: data.roleName || roleInfo.roleName || roleId,
        roleCode: data.roleCode || roleInfo.roleCode || '',
        status: data.status,
        lineageNames: (data.lineage || []).filter(n => n.depth > 0).map(n => n.roleName || asId(n.roleId)),
        permissionCount: data.permissions.length,
      })
      for (const grant of data.permissions) {
        const key = String(grant.code ?? grant.id)
        if (seenPerm.has(key)) continue
        seenPerm.add(key)
        permissions.push(asUserViewGrant(grant, roleInfo))
      }
      // 单据类型运行时只按**直接角色**取（RoleBillTypeService 用的是 sys_user_role 直查）
      for (const grant of data.billTypes) {
        if (grant.sourceRoleId) continue
        const key = String(grant.code ?? grant.id)
        if (seenBill.has(key)) continue
        seenBill.add(key)
        billTypes.push(asUserViewGrant(grant, roleInfo))
      }
    })

    const menus = menusRes.status === 'fulfilled'
      ? flattenMenuGrants(unwrap<unknown[]>(menusRes.value) || [])
      : null

    const codes = codesRes.status === 'fulfilled' ? (unwrap<string[]>(codesRes.value) || []) : null
    const authoritativeCodeCount = codes ? codes.length : null
    let mismatchHint = ''
    if (authoritativeCodeCount !== null && authoritativeCodeCount !== permissions.length) {
      mismatchHint = codes?.includes('*')
        ? '该用户是超级管理员：服务端返回 *（拥有全部权限），逐角色并集只是它角色配置的可见结果。'
        : `服务端权威口径为 ${authoritativeCodeCount} 条，逐角色并集为 ${permissions.length} 条 ——`
          + '差异一般来自「已停用/已删除的角色仍挂在用户身上」或租户超管按已开通模块取码，'
          + '排查时以服务端口径为准，按角色视图定位具体来源。'
    }

    userResult.value = { user, rows, permissions, menus, billTypes, authoritativeCodeCount, mismatchHint }
  } catch (err) {
    console.warn('[有效权限总览] 加载用户有效权限失败', err)
    message.error('用户有效权限加载失败')
  } finally {
    userLoading.value = false
  }
}

function onUserChange(value: unknown) {
  const id = asId(value)
  selectedUserId.value = id
  void loadUserEffective(id)
  // 本面板不碰路由：选中值抛给宿主（页面外壳据此写回地址栏）
  emit('update:userId', id)
}

const userCards = computed(() => {
  const r = userResult.value
  if (!r) return []
  return [
    { key: 'perm', value: r.authoritativeCodeCount ?? r.permissions.length, label: '有效功能权限', hint: r.authoritativeCodeCount === null ? '服务端口径未取到，显示逐角色并集' : '服务端权威口径' },
    { key: 'menu', value: r.menus ? r.menus.length : '未取到', label: '可见菜单', hint: '服务端按用户算（含继承）' },
    { key: 'bill', value: r.billTypes.length, label: '可用单据类型', hint: '只算直接角色（运行时口径）' },
    { key: 'role', value: r.rows.length, label: '直接角色', hint: `含继承展开 ${r.rows.reduce((n, row) => n + row.lineageNames.length, 0)} 个祖先角色` },
  ]
})

/**
 * `userId` 由外部（宿主页 / 路由 query）驱动：变化即重载。
 * 自带下拉里手选也会回流到这条 watch（父级 v-model 写回同名值），
 * 故用 selectedUserId 去重 —— 否则同一次选择会打两遍接口。
 */
watch(() => props.userId, async (id) => {
  const next = id || ''
  if (next === (selectedUserId.value || '')) return
  if (!next) {
    selectedUserId.value = undefined
    userResult.value = null
    return
  }
  selectedUserId.value = next
  // 已有 userId 但候选列表里没有它时补一次候选，让下拉显示账号而不是裸 ID
  // （与原来带 ?userId= 进来时先 loadUserOptions 的行为一致）
  if (props.showPicker && !userOptions.value.some(o => o.value === next)) {
    await loadUserOptions()
  }
  await loadUserEffective(next)
}, { immediate: true })

async function reload() {
  await loadUserEffective()
}

defineExpose({ reload })
</script>

<style scoped>
.section-intro {
  margin-bottom: 12px;
}

.section-intro__title {
  font-weight: 600;
}

.section-intro__body {
  font-size: 12px;
  line-height: 1.7;
  color: var(--text-2);
}

.eff-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}

.eff-toolbar__hint {
  font-size: 12px;
  color: var(--text-3);
}

.eff-desc {
  margin-bottom: 12px;
}

/* ── 指标卡：与角色权限页「概要」同一视觉语言 ── */
.eff-cards {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
  gap: 12px;
  margin-bottom: 12px;
}

.eff-card {
  padding: 12px 14px;
  background: var(--surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-lg);
}

.eff-card__value {
  font-size: 20px;
  font-weight: 600;
  line-height: 1.4;
}

.eff-card__label {
  font-size: 13px;
  color: var(--text-1);
}

.eff-card__hint {
  margin-top: 2px;
  font-size: 12px;
  color: var(--text-3);
  line-height: 1.5;
}

.eff-block {
  margin-bottom: 12px;
}

.eff-muted {
  color: var(--text-4);
}
</style>
