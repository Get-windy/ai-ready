<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <template #header>
        <div class="eff-page-header">
          <div class="eff-page-header__left">
            <h2 class="eff-page-header__title">
              有效权限总览
            </h2>
            <span class="eff-page-header__hint">
              回答「配完之后到底生效什么」：把角色/用户最终实际拥有的权限摊开，并逐条标注来源
            </span>
          </div>
          <div class="eff-page-header__right">
            <a-button
              size="small"
              :loading="activeView === 'role' ? roleLoading : userLoading"
              @click="reload"
            >
              <template #icon>
                <ReloadOutlined />
              </template>
              刷新
            </a-button>
          </div>
        </div>
      </template>

      <SettingsLayout
        v-model="activeView"
        :items="NAV_ITEMS"
        title="查看方式"
        :side-width="190"
      >
        <!-- ══════════════ 按角色 ══════════════ -->
        <section v-show="activeView === 'role'">
          <a-alert
            type="info"
            show-icon
            class="section-intro"
          >
            <template #message>
              <div class="section-intro__title">
                「有效权限」= 本角色直接授权 ∪ 继承链上各角色的授权
              </div>
              <div class="section-intro__body">
                与运行时同一口径：停用或已删除的祖先角色不参与继承展开，停用角色的有效权限恒为空；
                同一条被多处授予时只显示最近的一处来源。功能权限与菜单<strong>会</strong>展开继承，
                单据类型 / 数据范围 / 字段级权限在运行时只按<strong>直接角色</strong>取 ——
                后三个维度里来自继承的条目会标「运行时未生效」，别把配置当成效果。
              </div>
            </template>
          </a-alert>

          <div class="eff-toolbar">
            <a-select
              v-model:value="selectedRoleId"
              show-search
              :filter-option="false"
              :options="roleOptions"
              :loading="roleOptionsLoading"
              placeholder="选择角色（可搜名称 / 编码）"
              style="width: 320px"
              @search="loadRoleOptions"
              @change="onRoleChange"
            />
            <span class="eff-toolbar__hint">
              共 {{ roleOptions.length }} 个可选角色；也可以从「角色管理」列表的「有效权限」按钮直接进来
            </span>
          </div>

          <a-spin :spinning="roleLoading">
            <template v-if="roleData">
              <a-alert
                v-if="!roleData.effective"
                type="warning"
                show-icon
                class="section-intro"
                message="该角色当前是停用状态"
                description="运行时不会给它下面的任何用户带来权限，故下面的有效权限清单为空（继承链仍列出，便于排查）。"
              />

              <a-descriptions
                bordered
                size="small"
                :column="3"
                class="eff-desc"
              >
                <a-descriptions-item label="角色名称">
                  {{ roleData.roleName || '-' }}
                </a-descriptions-item>
                <a-descriptions-item label="角色编码">
                  {{ roleData.roleCode || '-' }}
                </a-descriptions-item>
                <a-descriptions-item label="状态">
                  <a-tag :color="roleData.status === 0 ? 'green' : 'red'">
                    {{ roleData.status === 0 ? '启用' : '停用' }}
                  </a-tag>
                </a-descriptions-item>
                <a-descriptions-item
                  label="继承链"
                  :span="3"
                >
                  <template v-if="roleData.lineage.length > 1">
                    <a-tag
                      v-for="node in roleData.lineage"
                      :key="node.roleId"
                      :color="node.depth === 0 ? 'green' : 'geekblue'"
                    >
                      {{ node.depth === 0 ? '本角色：' : `继承（第${node.depth}层）：` }}{{ node.roleName || node.roleId }}
                    </a-tag>
                  </template>
                  <span v-else>
                    不继承任何角色（有效权限 = 本角色自身勾选的权限）
                  </span>
                </a-descriptions-item>
              </a-descriptions>

              <div class="eff-cards">
                <div
                  v-for="card in roleCards"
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

              <a-card
                size="small"
                class="eff-block"
                :title="`有效功能权限（${roleData.permissions.length} 项）`"
              >
                <EffectiveGrantList
                  variant="permission"
                  :grants="roleData.permissions"
                />
              </a-card>

              <a-card
                size="small"
                class="eff-block"
                :title="`可见菜单（${roleData.menus.length} 个）`"
              >
                <EffectiveGrantList
                  variant="menu"
                  :grants="roleData.menus"
                />
              </a-card>

              <a-card
                size="small"
                class="eff-block"
                :title="`单据类型权限（${roleData.billTypes.length} 类）`"
              >
                <EffectiveGrantList
                  variant="billType"
                  :grants="roleData.billTypes"
                />
              </a-card>

              <a-card
                size="small"
                class="eff-block"
                :title="`逐对象数据范围规则（${roleData.dataScopeRules.length} 条）`"
              >
                <template #extra>
                  <span class="eff-block__note">数据可见范围：{{ DATA_SCOPE_LABELS[roleData.dataScope ?? 0] || '全部数据' }}</span>
                </template>
                <EffectiveGrantList
                  variant="dataScope"
                  :grants="roleData.dataScopeRules"
                />
              </a-card>

              <a-card
                size="small"
                class="eff-block"
                :title="`字段级（敏感信息保护）规则（${roleData.fieldPermissions.length} 条）`"
              >
                <EffectiveGrantList
                  variant="field"
                  :grants="roleData.fieldPermissions"
                />
              </a-card>
            </template>
            <a-empty
              v-else
              :image="false"
              description="先在上方选择一个角色"
            />
          </a-spin>
        </section>

        <!-- ══════════════ 按用户 ══════════════ -->
        <section v-show="activeView === 'user'">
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

          <div class="eff-toolbar">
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
                <a-table
                  size="small"
                  :columns="userRoleColumns"
                  :data-source="userResult.rows"
                  :pagination="false"
                  row-key="roleId"
                >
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
                      {{ rowText(record, column.dataIndex) }}
                    </template>
                  </template>
                </a-table>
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
              description="先在上方选择一个用户"
            />
          </a-spin>
        </section>
      </SettingsLayout>
    </PageContainer>
  </ErrorBoundary>
</template>

<script setup lang="ts">
/**
 * 有效权限总览（期二）
 *
 * <p>解决「配完不知道效果」：角色权限页（`permission.vue`）管的是**怎么配**，
 * 本页回答**配完到底生效什么** —— 尤其复合角色（角色继承）配了之后，
 * 单个角色的勾选界面看不出「最终能做什么」。</p>
 *
 * <p>两条视图：</p>
 * <ul>
 *   <li><b>按角色</b>：调 `GET /role/{id}/effective-permission`，一次拿到五个维度
 *       + 逐条来源标注。聚合口径在后端，前端不做二次推导。</li>
 *   <li><b>按用户</b>：用户 → 直接角色（`/user-permission/user/{id}/role-ids`）→
 *       逐个角色复用同一个角色级接口 → 并集，因此每条都能追到「哪个角色给的」。
 *       权限码总数另取服务端权威口径（`/user-permission/user/{id}/permissions`，
 *       它含超管 / 租户超管的短路），两者不一致时明确提示，不假装一致。</li>
 * </ul>
 *
 * <p>路由走隐藏路由（`dynamicRoutes.ts` 的 `getRequiredRoutes`），不依赖后端菜单树；
 * 入口在角色管理列表的「有效权限」按钮（带 `?roleId=` 进来即预选）。</p>
 */
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import { ReloadOutlined } from '@ant-design/icons-vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import SettingsLayout from '@/components/SettingsLayout/SettingsLayout.vue'
import { roleApi, type EffectiveGrant, type RoleEffectivePermission, type RoleInfo } from '@/api/role'
import { permissionApi } from '@/api/permission'
import { userApi, type UserInfo } from '@/api/user'
import menuApi from '@/api/menu'
import EffectiveGrantList from './components/EffectiveGrantList.vue'

const route = useRoute()
const router = useRouter()

const NAV_ITEMS = [
  { key: 'role', label: '按角色' },
  { key: 'user', label: '按用户' },
]

/** 数据可见范围口径（与 permission.vue 概要一致：0 全部 / 1 本部门 / 2 本部门及以下 / 3 仅本人 / 4 自定义） */
const DATA_SCOPE_LABELS: Record<number, string> = {
  0: '全部数据',
  1: '本部门',
  2: '本部门及以下',
  3: '仅本人',
  4: '自定义',
}

const activeView = ref<'role' | 'user'>(route.query.userId ? 'user' : 'role')

/**
 * 拆包：响应拦截器在成功时已把 Result 拆成 data 本体（见 utils/request.ts），
 * 这里同时兼容尚未拆包的 { data: ... } 形态。
 */
function unwrap<T>(res: unknown): T | null {
  if (res === null || res === undefined) return null
  const wrapped = res as { data?: T }
  return wrapped.data !== undefined ? wrapped.data : (res as T)
}

/** 雪花 ID 一律按字符串处理，禁止 Number()（见 utils/request.ts 的 Long→String 序列化） */
function asId(value: unknown): string {
  return value === null || value === undefined ? '' : String(value)
}

function handleError(err: unknown) {
  console.warn('[有效权限总览]', err)
}

/* ══════════════ 按角色 ══════════════ */

const roleOptions = ref<{ label: string; value: string }[]>([])
const roleOptionsLoading = ref(false)
const selectedRoleId = ref<string | undefined>(undefined)
const roleData = ref<RoleEffectivePermission | null>(null)
const roleLoading = ref(false)

/** 角色下拉：一次拿全量后本地过滤（租户内角色是低频变化的小集合，没必要打远程搜索） */
async function loadRoleOptions(keyword?: string) {
  roleOptionsLoading.value = true
  try {
    const list = unwrap<RoleInfo[]>(await roleApi.listAll()) || []
    const kw = (keyword || '').trim().toLowerCase()
    roleOptions.value = list
      .filter(r => !kw
        || String(r.roleName || '').toLowerCase().includes(kw)
        || String(r.roleCode || '').toLowerCase().includes(kw))
      .map(r => ({
        label: `${r.roleName || r.roleCode || r.id}${r.roleCode ? `（${r.roleCode}）` : ''}${r.status === 0 ? '' : '［停用］'}`,
        value: asId(r.id),
      }))
  } catch (err) {
    console.warn('[有效权限总览] 加载角色列表失败', err)
    message.error('角色列表加载失败')
  } finally {
    roleOptionsLoading.value = false
  }
}

async function loadRoleEffective(roleId?: string) {
  const id = roleId || selectedRoleId.value
  if (!id) return
  roleLoading.value = true
  roleData.value = null
  try {
    const data = unwrap<RoleEffectivePermission>(await roleApi.getEffectivePermission(id))
    roleData.value = data || null
  } catch (err) {
    console.warn('[有效权限总览] 加载角色有效权限失败', err)
    message.error('角色有效权限加载失败')
  } finally {
    roleLoading.value = false
  }
}

function onRoleChange(value: unknown) {
  const id = asId(value)
  selectedRoleId.value = id
  // 把 roleId 同步进地址栏：刷新/分享链接后仍停在同一角色上
  router.replace({ query: { ...route.query, roleId: id, userId: undefined } })
  void loadRoleEffective(id)
}

const roleCards = computed(() => {
  const d = roleData.value
  if (!d) return []
  const inheritedPerms = d.permissions.filter(g => g.sourceRoleId).length
  return [
    { key: 'perm', value: d.permissions.length, label: '有效功能权限', hint: inheritedPerms ? `其中 ${inheritedPerms} 项来自继承` : '全部来自本角色' },
    { key: 'menu', value: d.menus.length, label: '可见菜单', hint: '运行时实际下发的菜单' },
    { key: 'bill', value: d.billTypes.length, label: '单据类型', hint: '按级别：查看 / 编辑 / 审核' },
    { key: 'scope', value: DATA_SCOPE_LABELS[d.dataScope ?? 0] || '全部数据', label: '数据可见范围', hint: `${d.dataScopeRules.length} 条逐对象规则` },
    { key: 'field', value: d.fieldPermissions.length, label: '敏感字段规则', hint: '隐藏 / 打码' },
    { key: 'inherit', value: Math.max(d.lineage.length - 1, 0), label: '继承的角色', hint: d.lineage.length > 1 ? '含间接继承' : '不继承任何角色' },
  ]
})

/* ══════════════ 按用户 ══════════════ */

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

/** 模板表达式不做 TS 断言，统一走取值函数 */
function rowText(record: UserRoleRow, key?: string) {
  const value = key ? (record as unknown as Record<string, unknown>)[key] : undefined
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

/** 用户视图里「本角色」要改口径为「来自某角色」：把直接授权也标注上角色名 */
function asUserViewGrant(grant: EffectiveGrant, role: RoleInfo): EffectiveGrant {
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
      const roleInfo: RoleInfo = roleNameById.get(roleId) || ({ id: roleId, roleName: data.roleName } as RoleInfo)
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
  router.replace({ query: { ...route.query, userId: id } })
  void loadUserEffective(id)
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

/* ══════════════ 生命周期 ══════════════ */

function reload() {
  if (activeView.value === 'role') {
    void loadRoleOptions()
    if (selectedRoleId.value) void loadRoleEffective()
  } else if (selectedUserId.value) {
    void loadUserEffective()
  }
}

onMounted(async () => {
  await loadRoleOptions()
  const roleIdFromQuery = asId(route.query.roleId)
  if (roleIdFromQuery) {
    selectedRoleId.value = roleIdFromQuery
    await loadRoleEffective(roleIdFromQuery)
  }
  if (route.query.userId) {
    selectedUserId.value = asId(route.query.userId)
    await loadUserOptions()
    await loadUserEffective(selectedUserId.value)
  }
})
</script>

<style scoped>
.eff-page-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
}

.eff-page-header__left {
  display: flex;
  align-items: baseline;
  gap: 12px;
  min-width: 0;
}

.eff-page-header__title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
}

.eff-page-header__hint {
  font-size: 12px;
  color: #8c8c8c;
}

.section-intro {
  margin-bottom: 12px;
}

.section-intro__title {
  font-weight: 600;
}

.section-intro__body {
  font-size: 12px;
  line-height: 1.7;
  color: #595959;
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
  color: #8c8c8c;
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
  background: #fff;
  border: 1px solid #f0f0f0;
  border-radius: 8px;
}

.eff-card__value {
  font-size: 20px;
  font-weight: 600;
  line-height: 1.4;
}

.eff-card__label {
  font-size: 13px;
  color: #333;
}

.eff-card__hint {
  margin-top: 2px;
  font-size: 12px;
  color: #8c8c8c;
  line-height: 1.5;
}

.eff-block {
  margin-bottom: 12px;
}

.eff-block__note {
  font-size: 12px;
  color: #8c8c8c;
}

.eff-muted {
  color: #bfbfbf;
}
</style>
