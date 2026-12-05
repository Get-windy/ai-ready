<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">我的客户</h1>
        <p class="page-subtitle">
          名称与编码已脱敏；仅展示订阅档位、到期时间与付款状态，不包含客户业务数据。
        </p>
      </div>
      <a-button :loading="loading" @click="load">刷新</a-button>
    </div>

    <div class="panel panel-pad">
      <div class="toolbar" style="margin-bottom: 14px">
        <a-input
          v-model:value="keyword"
          placeholder="搜索脱敏名称 / 编码"
          allow-clear
          style="width: 240px"
          @press-enter="reload"
        />
        <a-button type="primary" @click="reload">查询</a-button>
      </div>

      <a-table
        size="middle"
        row-key="tenantId"
        :loading="loading"
        :data-source="records"
        :pagination="pagination"
        :scroll="{ x: 960 }"
        @change="onTableChange"
      >
        <a-table-column title="客户名称" data-index="tenantName" width="200" />
        <a-table-column title="客户编码" data-index="tenantCode" width="160" />
        <a-table-column title="订阅档位" width="130">
          <template #default="{ record }">
            <a-tag color="purple">{{ levelText(record.level) }}</a-tag>
          </template>
        </a-table-column>
        <a-table-column title="付款状态" width="120">
          <template #default="{ record }">
            <a-tag :color="record.status === 1 ? 'green' : 'default'">
              {{ record.status === 1 ? '正常' : '停用' }}
            </a-tag>
          </template>
        </a-table-column>
        <a-table-column title="到期时间" width="180">
          <template #default="{ record }">
            {{ record.expireTime ? formatDateTime(record.expireTime) : '长期' }}
          </template>
        </a-table-column>
        <a-table-column title="归属来源" width="120">
          <template #default="{ record }">{{ sourceText(record.source) }}</template>
        </a-table-column>
        <a-table-column title="归属时间" width="180">
          <template #default="{ record }">{{ formatDateTime(record.boundTime) }}</template>
        </a-table-column>
      </a-table>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import dayjs from 'dayjs'
import { partnerApi } from '@/api/partner'

defineOptions({ name: 'PartnerTenants' })

const loading = ref(false)
const keyword = ref('')
const records = ref<any[]>([])
const total = ref(0)
const query = ref({ page: 1, size: 10 })

const pagination = computed(() => ({
  current: query.value.page,
  pageSize: query.value.size,
  total: total.value,
  showSizeChanger: true,
  showTotal: (t: number) => `共 ${t} 家客户`
}))

const LEVELS: Record<string, string> = {
  basic: '基础版',
  professional: '专业版',
  enterprise: '企业版'
}

function levelText(level?: string) {
  return LEVELS[level || ''] || level || '-'
}

function sourceText(source?: string) {
  const map: Record<string, string> = { CODE: '推广码', LINK: '专属链接', MANUAL: '平台绑定' }
  return map[source || ''] || source || '-'
}

function formatDateTime(value?: string) {
  return value ? dayjs(value).format('YYYY-MM-DD HH:mm') : '-'
}

async function load() {
  loading.value = true
  try {
    const res: any = await partnerApi.tenants({
      keyword: keyword.value || undefined,
      page: query.value.page,
      size: query.value.size
    })
    records.value = res?.records || []
    total.value = Number(res?.total || 0)
  } finally {
    loading.value = false
  }
}

function reload() {
  query.value.page = 1
  load()
}

function onTableChange(p: any) {
  query.value.page = p.current
  query.value.size = p.pageSize
  load()
}

onMounted(load)
</script>
