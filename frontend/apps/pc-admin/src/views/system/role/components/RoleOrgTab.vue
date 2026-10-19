<template>
  <div class="role-org-tab">
    <!-- 白话说明：讲清「能在哪些组织/法人下作业」，与「数据可见范围」页签的区别 -->
    <a-alert
      type="info"
      show-icon
      class="tab-hint"
    >
      <template #message>
        <div class="hint-title">
          决定这个岗位能在<b>哪些组织/法人</b>下作业。
        </div>
        <div class="hint-body">
          勾选多个 = 多法人角色（业务单据页内可切换法人）；只勾选 1 个 = 单法人角色
          （页内法人字段锁定，只能在该法人下开单/过账）。
          不勾选任何组织 = 不对该角色做组织限制。
        </div>
      </template>
    </a-alert>

    <div class="tab-toolbar">
      <a-space :size="8">
        <a-button
          size="small"
          type="primary"
          :loading="saving"
          :disabled="readonly || !dirty"
          @click="handleSave"
        >
          保存
        </a-button>
        <a-button
          size="small"
          :disabled="readonly || !dirty"
          @click="load"
        >
          重置
        </a-button>
      </a-space>
      <span class="tab-toolbar__count">
        已选 <b>{{ orgIds.length }}</b> 个组织
        <span
          v-if="dirty"
          class="tab-toolbar__dirty"
        >（有未保存修改）</span>
      </span>
    </div>

    <a-spin :spinning="loading">
      <a-tree-select
        v-model:value="orgIds"
        :tree-data="orgTree"
        :field-names="{ label: 'name', value: 'id', children: 'children' }"
        tree-checkable
        :show-checked-strategy="SHOW_PARENT"
        tree-default-expand-all
        allow-clear
        placeholder="选择该角色可作业的组织 / 法人"
        style="width: 100%"
        :disabled="readonly"
        @change="markDirty"
      />
      <a-empty
        v-if="!loading && !orgTree.length"
        description="还没有组织数据，请先在「组织架构」里建立组织"
      />
    </a-spin>

    <div class="tab-footnote">
      说明：保存后以当前勾选为准（全量覆盖）。该配置是「<b>减权</b>」——
      不勾就不给，绝不因为配置而让用户看到授权外的法人；租户维度优先于组织维度，绝不跨租户。
    </div>
  </div>
</template>

<script setup lang="ts">
/**
 * 角色组织/法人授权 Tab（sys_role_org，B7-3）
 *
 * 挂在「岗位权限」弹窗下，与「数据可见范围」（sys_data_scope，部门轴）页签**并列**。
 * 两条轴互不替代：本页签管「能在哪些组织/法人下作业」，那一页管「能看谁的数据」。
 */
import { ref, watch, computed } from 'vue'
import { message } from 'ant-design-vue'
import { TreeSelect } from 'ant-design-vue'
import { roleOrgApi } from '@/api/roleOrg'
import { orgApi, type OrgInfo } from '@/api/org'

const SHOW_PARENT = TreeSelect.SHOW_PARENT

const props = defineProps<{
  roleId: string
  readonly?: boolean
}>()

const orgIds = ref<number[]>([])
const orgTree = ref<OrgInfo[]>([])
const loading = ref(false)
const saving = ref(false)
const dirty = ref(false)

function markDirty() {
  dirty.value = true
}

async function loadOrgTree() {
  if (orgTree.value.length) return
  try {
    const tree = await orgApi.getTree({ status: 1 })
    orgTree.value = Array.isArray(tree) ? tree : []
  } catch (err) {
    console.warn('[岗位权限] 加载组织树失败', err)
  }
}

async function load() {
  if (!props.roleId) {
    orgIds.value = []
    dirty.value = false
    return
  }
  loading.value = true
  try {
    const res = await roleOrgApi.list(props.roleId)
    const list = (res as unknown as Array<{ orgId?: number }>) || []
    orgIds.value = (Array.isArray(list) ? list : [])
      .map(r => r.orgId)
      .filter((v): v is number => typeof v === 'number')
    dirty.value = false
  } catch (err) {
    console.warn('[岗位权限] 加载角色组织授权失败', err)
    orgIds.value = []
  } finally {
    loading.value = false
  }
}

/**
 * 保存。返回是否成功 —— 父弹窗的「保存」按钮会调用本方法并据此汇总失败维度；
 * 无改动时直接返回 true 且不发请求（本就是全量覆盖，没改不必重提）。
 */
async function handleSave(): Promise<boolean> {
  if (!props.roleId) return false
  if (!dirty.value) return true
  saving.value = true
  try {
    await roleOrgApi.save(props.roleId, orgIds.value)
    message.success('组织/法人授权已保存')
    dirty.value = false
    await load()
    return true
  } catch (err: any) {
    message.error(err?.message || '保存失败')
    return false
  } finally {
    saving.value = false
  }
}

defineExpose({ load, save: handleSave, hasChanges: computed(() => dirty.value) })

watch(() => props.roleId, () => {
  void load()
  void loadOrgTree()
}, { immediate: true })
</script>

<style scoped>
.role-org-tab {
  padding: 2px;
}
.tab-hint {
  margin-bottom: 12px;
}
.hint-title {
  font-weight: 600;
}
.hint-body {
  margin-top: 2px;
  color: var(--text-2, #475569);
}
.tab-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}
.tab-toolbar__count {
  color: var(--text-2, #475569);
}
.tab-toolbar__dirty {
  color: #d4380d;
}
.tab-footnote {
  margin-top: 12px;
  color: var(--text-3, #64748b);
  font-size: 12px;
  line-height: 1.6;
}
</style>
