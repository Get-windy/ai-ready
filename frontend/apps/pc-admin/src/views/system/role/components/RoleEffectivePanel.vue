<template>
  <div>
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

    <div
      v-if="showPicker"
      class="eff-toolbar"
    >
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
        共 {{ roleOptions.length }} 个可选角色；在「岗位权限」列表里<b>单击某一行的角色</b>，
        右栏第③段就是他的有效权限（含继承展开）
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
        :description="showPicker ? '先在上方选择一个角色' : '未指定角色'"
      />
    </a-spin>
  </div>
</template>

<script setup lang="ts">
/**
 * RoleEffectivePanel - 「有效权限」按角色视图（可嵌入的面板）
 *
 * <p>原 `effective.vue` 的「按角色」视图：选一个角色 → 调
 * `GET /role/{id}/effective-permission` → 6 张指标卡 + 5 个维度清单，
 * 一次拿到五个维度 + 逐条来源标注。聚合口径在后端，前端不做二次推导。</p>
 *
 * <p>抽出来的目的是被复用：角色管理列表页（`views/system/role/index.vue`）要内嵌「有效权限」区块，
 * 嵌入时由宿主页决定角色（`showPicker = false`），角色切换由宿主的 `:roleId` 驱动。</p>
 *
 * <p><b>本面板不碰 route / router</b>：URL 同步是页面级职责，由 `effective.vue` 外壳负责。
 * 面板只做两件事 —— `:roleId` 变化即重载、用户手选后把值 `update:roleId` 抛给宿主。</p>
 */
import { computed, ref, watch } from 'vue'
import { message } from 'ant-design-vue'
import { roleApi, type RoleEffectivePermission, type RoleInfo } from '@/api/role'
import EffectiveGrantList from './EffectiveGrantList.vue'
import { DATA_SCOPE_LABELS, asId, unwrap } from '../effectiveShared'

defineOptions({ name: 'RoleEffectivePanel' })

const props = withDefaults(
  defineProps<{
    /** 要看哪个角色（雪花 ID，字符串；缺省 = 未指定） */
    roleId?: string
    /** 是否渲染角色下拉：true = 面板自带选择器（独立页面用）；false = 由宿主页决定角色（嵌入用） */
    showPicker?: boolean
  }>(),
  { showPicker: false },
)

const emit = defineEmits<{
  /** 用户在下拉里手选了角色：抛给宿主（独立页面据此写回地址栏，嵌入场景不接即可） */
  (e: 'update:roleId', roleId: string): void
}>()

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
  void loadRoleEffective(id)
  // 本面板不碰路由：选中值抛给宿主（页面外壳据此写回地址栏）
  emit('update:roleId', id)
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

// 只有自带下拉时才去拉角色候选：嵌入场景由宿主页决定角色，省一次 `/role/list`
watch(() => props.showPicker, (visible) => {
  if (visible) void loadRoleOptions()
}, { immediate: true })

/**
 * `roleId` 由外部（宿主页 / 路由 query）驱动：变化即重载。
 * 自带下拉里手选也会回流到这条 watch（父级 v-model 写回同名值），
 * 故用 selectedRoleId 去重 —— 否则同一次选择会打两遍接口。
 */
watch(() => props.roleId, (id) => {
  const next = id || ''
  if (next === (selectedRoleId.value || '')) return
  if (!next) {
    selectedRoleId.value = undefined
    roleData.value = null
    return
  }
  selectedRoleId.value = next
  void loadRoleEffective(next)
}, { immediate: true })

async function reload() {
  if (props.showPicker) await loadRoleOptions()
  await loadRoleEffective()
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
  color: var(--text-2, #475569);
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
  color: var(--text-3, #64748b);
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
  background: var(--surface, #fff);
  border: 1px solid var(--border-subtle, #eef2f7);
  border-radius: 8px;
}

.eff-card__value {
  font-size: 20px;
  font-weight: 600;
  line-height: 1.4;
}

.eff-card__label {
  font-size: 13px;
  color: var(--text-1, #0f172a);
}

.eff-card__hint {
  margin-top: 2px;
  font-size: 12px;
  color: var(--text-3, #64748b);
  line-height: 1.5;
}

.eff-block {
  margin-bottom: 12px;
}

.eff-block__note {
  font-size: 12px;
  color: var(--text-3, #64748b);
}
</style>
