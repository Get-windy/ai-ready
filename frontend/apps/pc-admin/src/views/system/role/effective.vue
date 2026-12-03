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
              :loading="refreshing"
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
        <!-- ══════════════ 按角色（内容见 components/RoleEffectivePanel.vue） ══════════════ -->
        <section v-show="activeView === 'role'">
          <RoleEffectivePanel
            ref="rolePanelRef"
            v-model:role-id="roleIdModel"
            show-picker
          />
        </section>

        <!-- ══════════════ 按用户（内容见 components/UserEffectivePanel.vue） ══════════════ -->
        <section v-show="activeView === 'user'">
          <UserEffectivePanel
            ref="userPanelRef"
            v-model:user-id="userIdModel"
            show-picker
          />
        </section>

        <!-- ══════════════ 字段可见性（期四：从字段看授权） ══════════════ -->
        <section v-show="activeView === 'field'">
          <a-alert
            type="info"
            show-icon
            class="section-intro"
          >
            <template #message>
              <div class="section-intro__title">
                行 = 字段，列 = 角色；「未配置」= 该角色看得到原文（<strong>不脱敏</strong>）
              </div>
              <div class="section-intro__body">
                这里只列<strong>能被脱敏</strong>的字段 —— 即后端实体上打了 <code>@DataMask</code> 的字段
                （清单见 <code>utils/businessObjects.ts</code>）。没打注解的字段即使配了规则也不会生效，
                所以不列出来，免得看着像"配了就行"。
                本页<strong>只读</strong>：点格子跳到该角色的权限页「高级 → 敏感信息保护」去改
                —— 那边的保存是<strong>全量覆盖</strong>该角色的全部字段规则，在这里直改很容易误删其它格。
              </div>
            </template>
          </a-alert>

          <div class="eff-toolbar">
            <a-select
              v-model:value="fieldTable"
              :options="fieldObjectOptions"
              style="width: 300px"
              placeholder="选择业务对象"
              @change="loadFieldMatrix"
            />
            <a-button
              size="small"
              :loading="fieldLoading"
              @click="loadFieldMatrix"
            >
              刷新
            </a-button>
            <span class="eff-toolbar__hint">
              共 {{ fieldRoles.length }} 个角色 × {{ fieldOptions.length }} 个可脱敏字段
            </span>
          </div>

          <a-spin :spinning="fieldLoading">
            <div class="eff-cards">
              <div
                v-for="card in fieldCards"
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
              v-if="fieldOrphanRules.length"
              type="warning"
              show-icon
              class="section-intro"
              :message="`另有 ${fieldOrphanRules.length} 条规则指向未登记的字段（本页列不出来）：${fieldOrphanRules.join('、')}`"
            />

            <ArVxeTable
              v-if="fieldOptions.length"
              size="small"
              :columns="fieldMatrixColumns"
              :data-source="fieldMatrixRows"
              :pagination="false"
              :scroll="{ x: 'max-content' }"
              row-key="field"
            >
              <template #bodyCell="{ column, record }">
                <template v-if="column.dataIndex === 'field'">
                  <div class="field-cell">
                    <span>{{ record.fieldLabel }}</span>
                    <code class="field-cell__code">{{ record.field }}</code>
                  </div>
                </template>
                <template v-else>
                  <span
                    class="field-cell__value"
                    :title="'点击去该角色的权限页修改'"
                    @click="goRoleFieldRule(asFieldColumn(column).roleId)"
                  >
                    <template v-if="!record[asFieldColumn(column).dataIndex]">
                      <a-tag>未配置</a-tag>
                    </template>
                    <template v-else-if="record[asFieldColumn(column).dataIndex].visible === 0">
                      <a-tag color="red">
                        隐藏
                      </a-tag>
                    </template>
                    <template v-else-if="record[asFieldColumn(column).dataIndex].maskType && record[asFieldColumn(column).dataIndex].maskType !== 'NONE'">
                      <a-tag color="orange">
                        {{ maskLabel(record[asFieldColumn(column).dataIndex].maskType) }}
                      </a-tag>
                    </template>
                    <template v-else>
                      <a-tag color="green">
                        可见
                      </a-tag>
                    </template>
                  </span>
                </template>
              </template>
            </ArVxeTable>
            <a-empty
              v-else
              :image="false"
              description="该业务对象没有登记可脱敏字段（需先给实体字段打 @DataMask）"
            />
          </a-spin>
        </section>
      </SettingsLayout>
    </PageContainer>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import ArVxeTable from '@/components/ArVxeTable/index.vue'
/**
 * 有效权限总览（期二）
 *
 * <p>解决「配完不知道效果」：角色权限页（`permission.vue`）管的是**怎么配**，
 * 本页回答**配完到底生效什么** —— 尤其复合角色（角色继承）配了之后，
 * 单个角色的勾选界面看不出「最终能做什么」。</p>
 *
 * <p>三条视图（按角色 / 按用户 / 字段可见性）。其中前两条已抽成可复用面板
 * （`components/RoleEffectivePanel.vue` / `components/UserEffectivePanel.vue`），
 * 角色管理列表页要内嵌「有效权限」区块时直接用那两个面板；本页退化成**外壳**：
 * 只负责左导航、头部刷新，以及把 `route.query` 与面板 props 互相同步（含地址栏回写）——
 * 面板自身不碰 route / router，故嵌入他处时不会带着页面的路由副作用。</p>
 *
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
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import { ReloadOutlined } from '@ant-design/icons-vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import SettingsLayout from '@/components/SettingsLayout/SettingsLayout.vue'
import { roleApi, type RoleInfo } from '@/api/role'
import { fieldPermissionApi, MASK_TYPE_OPTIONS, type FieldPermissionRule } from '@/api/fieldPermission'
import { objectSelectOptions, fieldSelectOptions } from '@/utils/businessObjects'
import RoleEffectivePanel from './components/RoleEffectivePanel.vue'
import UserEffectivePanel from './components/UserEffectivePanel.vue'
import { asId, unwrap } from './effectiveShared'

const route = useRoute()
const router = useRouter()

const NAV_ITEMS = [
  { key: 'role', label: '按角色' },
  { key: 'user', label: '按用户' },
  { key: 'field', label: '字段可见性' },
]

/** 视图：按角色 / 按用户 / 字段可见性。可用 `?view=field` 深链 */
const activeView = ref<'role' | 'user' | 'field'>(
  route.query.view === 'field' ? 'field' : (route.query.userId ? 'user' : 'role'),
)

function handleError(err: unknown) {
  console.warn('[有效权限总览]', err)
}

/* ══════════════ 地址栏 ↔ 面板 props ══════════════ */

const rolePanelRef = ref<InstanceType<typeof RoleEffectivePanel> | null>(null)
const userPanelRef = ref<InstanceType<typeof UserEffectivePanel> | null>(null)

/** 地址栏里的 roleId / userId：雪花 ID 一律按字符串读（asId 见 effectiveShared） */
const roleIdInQuery = computed(() => asId(route.query.roleId))
const userIdInQuery = computed(() => asId(route.query.userId))

/**
 * v-model:role-id —— 面板只抛「用户选了哪个角色」，回写地址栏是本页的职责：
 * 刷新/分享链接后仍停在同一角色上（与抽组件前的行为一致，换角色时清掉 userId）。
 */
const roleIdModel = computed({
  get: () => roleIdInQuery.value,
  set: (id: string) => {
    router.replace({ query: { ...route.query, roleId: id, userId: undefined } })
  },
})

/** v-model:user-id —— 同理，选用户时保留 roleId（与抽组件前一致） */
const userIdModel = computed({
  get: () => userIdInQuery.value,
  set: (id: string) => {
    router.replace({ query: { ...route.query, userId: id } })
  },
})

/* ══════════════ 字段可见性（期四：从字段看授权） ══════════════ */

/** 业务对象下拉（来自 utils/businessObjects.ts，与后端 @DataMask 字段一一对应） */
const fieldObjectOptions = objectSelectOptions()
const fieldTable = ref<string>(String(fieldObjectOptions[0]?.value || ''))
const fieldOptions = ref(fieldSelectOptions(fieldTable.value))
const fieldRoles = ref<RoleInfo[]>([])
const fieldRules = ref<FieldPermissionRule[]>([])
const fieldLoading = ref(false)
const fieldLoaded = ref(false)

/** 只列能被脱敏的字段：即该对象的已登记字段（对应后端 @DataMask） */
const fieldOrphanRules = computed(() => {
  const known = new Set(fieldOptions.value.map(f => f.value))
  return fieldRules.value
    .filter(r => r.targetField && !known.has(r.targetField))
    .map(r => r.targetField as string)
})

/** `roleId:field` → 规则，供矩阵查格子 */
const fieldRuleMap = computed(() => {
  const map = new Map<string, FieldPermissionRule>()
  for (const rule of fieldRules.value) {
    if (rule.roleId !== undefined && rule.targetField) {
      map.set(`${rule.roleId}:${rule.targetField}`, rule)
    }
  }
  return map
})

/** 矩阵行：一行一个字段，每个角色一个键（值为规则或 null） */
const fieldMatrixRows = computed(() =>
  fieldOptions.value.map(f => {
    const row: Record<string, unknown> = { field: f.value, fieldLabel: f.label }
    for (const role of fieldRoles.value) {
      row[`role_${role.id}`] = fieldRuleMap.value.get(`${role.id}:${f.value}`) || null
    }
    return row
  }),
)

/** 矩阵列：字段列 + 每个角色一列（列上挂 roleId，供单元格跳转用） */
const fieldMatrixColumns = computed(() => {
  const cols: Record<string, unknown>[] = [
    { title: '字段', dataIndex: 'field', key: 'field', width: 200, fixed: 'left' },
  ]
  for (const role of fieldRoles.value) {
    cols.push({
      title: `${role.roleName || role.roleCode || role.id}${role.status === 0 ? '' : '（停用）'}`,
      dataIndex: `role_${role.id}`,
      key: `role_${role.id}`,
      roleId: String(role.id),
      width: 130,
    })
  }
  return cols
})

const fieldCards = computed(() => {
  const total = fieldOptions.value.length * fieldRoles.value.length
  const configured = fieldRules.value.length - fieldOrphanRules.value.length
  return [
    { key: 'obj', value: fieldTable.value || '-', label: '业务对象', hint: '只列可脱敏字段' },
    { key: 'field', value: fieldOptions.value.length, label: '可脱敏字段', hint: '= 打了 @DataMask 的字段' },
    { key: 'role', value: fieldRoles.value.length, label: '角色', hint: '矩阵列数' },
    { key: 'cfg', value: configured, label: '已配置', hint: `共 ${total} 个格子` },
    { key: 'empty', value: Math.max(total - configured, 0), label: '未配置', hint: '= 看得到原文' },
  ]
})

function maskLabel(maskType?: string) {
  if (!maskType) return '打码'
  return MASK_TYPE_OPTIONS.find(o => o.value === maskType)?.label || maskType
}

async function loadFieldMatrix() {
  if (!fieldTable.value) return
  fieldLoading.value = true
  fieldOptions.value = fieldSelectOptions(fieldTable.value)
  try {
    const [rolesRes, rulesRes] = await Promise.allSettled([
      roleApi.listAll(),
      fieldPermissionApi.listByTable(fieldTable.value),
    ])
    fieldRoles.value = rolesRes.status === 'fulfilled' ? (unwrap<RoleInfo[]>(rolesRes.value) || []) : []
    if (rulesRes.status === 'fulfilled') {
      fieldRules.value = unwrap<FieldPermissionRule[]>(rulesRes.value) || []
    } else {
      console.warn('[有效权限总览] 字段规则加载失败', rulesRes.reason)
      message.error('字段规则加载失败')
      fieldRules.value = []
    }
    fieldLoaded.value = true
  } finally {
    fieldLoading.value = false
  }
}

/**
 * a-table 插槽的 column 被 antd 推断为 ColumnType（dataIndex 为联合类型、且不认识本页额外挂的 roleId），
 * 本页列定义必为字符串 dataIndex + roleId，此处收窄（运行时即同一对象）
 */
function asFieldColumn(column: any): { dataIndex: string; roleId?: string } {
  return column as { dataIndex: string; roleId?: string }
}

/** 点格子 → 该角色的权限页「高级」分组（保存是全量覆盖，故不在矩阵里直改） */
function goRoleFieldRule(roleId?: string) {
  if (!roleId) return
  router.push({
    path: `/system/role/permission/${roleId}`,
    query: { section: 'advanced', from: route.fullPath },
  })
}

// 懒加载：首次切到该视图才取数，避免进页面就多发两个请求
watch(activeView, (view) => {
  if (view === 'field' && !fieldLoaded.value) void loadFieldMatrix()
})

/* ══════════════ 生命周期 ══════════════ */

/** 头部刷新按钮的 loading：按角色/按用户时等对应面板重载完，字段视图等矩阵取完 */
const refreshing = ref(false)

async function reload() {
  refreshing.value = true
  try {
    if (activeView.value === 'field') {
      await loadFieldMatrix()
    } else if (activeView.value === 'role') {
      await rolePanelRef.value?.reload()
    } else {
      await userPanelRef.value?.reload()
    }
  } finally {
    refreshing.value = false
  }
}

onMounted(() => {
  // 按角色 / 按用户两块的取数由各自面板的 `watch(:id, { immediate: true })` 负责
  if (activeView.value === 'field') void loadFieldMatrix()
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
  color: var(--text-3);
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
</style>
