<template>
  <div
    v-if="platformAdmin"
    class="tenant-scope-bar"
  >
    <a-tag
      v-if="effectiveTenantId"
      :color="activeTenantId ? 'orange' : 'default'"
      class="tenant-scope-tag"
    >
      {{ t('tenantScope.viewing') }}：{{ effectiveTenantName || effectiveTenantId }}
    </a-tag>
    <a-select
      :value="activeTenantId ?? undefined"
      :options="tenantOptions"
      :loading="loading"
      :placeholder="t('tenantScope.selectPlaceholder')"
      show-search
      :filter-option="filterOption"
      size="small"
      class="tenant-scope-select"
      :aria-label="t('tenantScope.label')"
      @change="handleSwitch"
    />
    <a-button
      v-if="activeTenantId"
      size="small"
      @click="handleExit"
    >
      {{ t('tenantScope.exit') }}
    </a-button>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { message } from 'ant-design-vue'
import { tenantContextApi } from '@/api/tenantContext'
import { tenantApi } from '@/api/tenant'

/**
 * 平台超管的「当前租户」作用域条。
 *
 * 只有平台超管可见（普通租户用户不渲染任何东西）。超管必须先在这里选定一个租户，
 * 之后的业务列表才按该租户收敛 —— 后端侧对应 MyBatisPlusConfig 的 activeTenantId。
 *
 * 切换后整页 reload：列表、字典、菜单缓存都可能是上一个租户的，逐个失效不现实，
 * 刷新是最不容易出错的做法（与后端「换租户即换上下文」的语义对齐）。
 */

const { t } = useI18n()

const platformAdmin = ref(false)
const activeTenantId = ref<number | null>(null)
const activeTenantName = ref<string | null>(null)
/** 实际生效的租户（未显式选定时 = 会话租户），用于横幅显示 */
const effectiveTenantId = ref<number | null>(null)
const effectiveTenantName = ref<string | null>(null)
const loading = ref(false)
const tenantOptions = ref<Array<{ label: string; value: number }>>([])

/** 拉取可切换的租户清单（停用的不给选） */
async function loadTenants() {
  loading.value = true
  try {
    const res = await tenantApi.getPage({ pageNum: 1, pageSize: 200 })
    const records = res?.data?.records ?? []
    tenantOptions.value = records
      .filter((item) => item.status !== 0)
      .map((item) => ({ label: item.tenantName, value: item.id }))
  } catch {
    // 列表拉不到不阻塞页面：选择器为空即可，不弹错
  } finally {
    loading.value = false
  }
}

function filterOption(input: string, option: { label?: string }) {
  return String(option?.label ?? '')
    .toLowerCase()
    .includes(input.toLowerCase())
}

async function handleSwitch(tenantId: number) {
  if (tenantId === activeTenantId.value) return
  try {
    await tenantContextApi.switchTo(tenantId)
    const name = tenantOptions.value.find((item) => item.value === tenantId)?.label ?? tenantId
    message.success(`${t('tenantScope.switched')} ${name}`)
    window.location.reload()
  } catch {
    message.error(t('tenantScope.switchFailed'))
  }
}

async function handleExit() {
  try {
    await tenantContextApi.exit()
    message.success(t('tenantScope.exited'))
    window.location.reload()
  } catch {
    message.error(t('tenantScope.switchFailed'))
  }
}

onMounted(async () => {
  try {
    const res = await tenantContextApi.get()
    const data = res?.data
    if (!data?.platformAdmin) return
    platformAdmin.value = true
    activeTenantId.value = data.activeTenantId ?? null
    activeTenantName.value = data.activeTenantName ?? null
    effectiveTenantId.value = data.effectiveTenantId ?? null
    effectiveTenantName.value = data.effectiveTenantName ?? null
    await loadTenants()
  } catch {
    // 非超管 / 接口不可用：本组件对普通用户完全不可见，静默即可
  }
})
</script>

<style scoped>
.tenant-scope-bar {
  display: flex;
  align-items: center;
  gap: 8px;
}

.tenant-scope-tag {
  font-weight: 600;
  margin-inline-end: 0;
}

.tenant-scope-select {
  min-width: 180px;
}
</style>
