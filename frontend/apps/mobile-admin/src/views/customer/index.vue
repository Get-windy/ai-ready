<template>
  <div class="customer-page">
    <van-search
      v-model="searchText"
      placeholder="搜索客户名称/编号/电话"
      show-action
      @search="onSearch"
      @cancel="onCancel"
    />

    <van-dropdown-menu>
      <van-dropdown-item v-model="filter.level" :options="levelOptions" title="客户等级" @change="reload" />
      <van-dropdown-item v-model="filter.type" :options="typeOptions" title="客户类型" @change="reload" />
      <van-dropdown-item v-model="filter.status" :options="statusOptions" title="状态" @change="reload" />
    </van-dropdown-menu>

    <van-pull-refresh v-model="refreshing" @refresh="onRefresh">
      <van-list
        v-model:loading="loading"
        :finished="finished"
        :finished-text="customerList.length ? '没有更多了' : ''"
        @load="onLoad"
      >
        <van-empty v-if="!loading && !customerList.length" description="没有符合条件的客户" />
        <van-cell-group v-else inset>
          <van-cell
            v-for="customer in customerList"
            :key="customer.id"
            is-link
            @click="goDetail(customer)"
          >
            <template #icon>
              <van-image
                round
                width="40"
                height="40"
                :src="customer.avatar || defaultAvatar"
              />
            </template>
            <template #title>
              <div class="customer-title">
                <span class="customer-name">{{ customer.name }}</span>
                <van-tag v-if="customer.level" :type="getLevelType(customer.level)">
                  {{ customer.levelLabel }}
                </van-tag>
                <van-tag v-if="customer.status === 0" type="default">停用</van-tag>
              </div>
            </template>
            <template #label>
              <div class="customer-info">
                <div class="info-row">
                  <van-icon name="phone-o" />
                  <span>{{ customer.phone }}</span>
                </div>
                <div class="info-row">
                  <van-icon name="location-o" />
                  <span>{{ customer.address }}</span>
                </div>
              </div>
            </template>
            <template #value>
              <div class="customer-stats">
                <div class="stat-item">
                  <span class="stat-value">{{ customer.orderCount }}</span>
                  <span class="stat-label">订单</span>
                </div>
                <div class="stat-item">
                  <span class="stat-value">{{ customer.totalAmount }}</span>
                  <span class="stat-label">金额</span>
                </div>
              </div>
            </template>
          </van-cell>
        </van-cell-group>
      </van-list>
    </van-pull-refresh>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive } from 'vue'
import { useRouter } from 'vue-router'
import { api, unwrap } from '@/api'

const router = useRouter()

const defaultAvatar = 'https://fastly.jsdelivr.net/npm/@vant/assets/cat.jpeg'
const searchText = ref('')
const refreshing = ref(false)
const loading = ref(false)
const finished = ref(false)
const pageNum = ref(1)

/**
 * 2026-10-02 T5 接线：本页原先的 `loadData()` 是**五条写死的假客户**
 * （北京科技有限公司 ¥258万 …），筛选下拉也是自造的。现改读真实端点
 * `GET /api/crm/customer/page`（CustomerController:37）。
 *
 * 下拉值域**不再是猜的**，逐项对齐 pc-admin 同页（`views/crm/customer/index.vue` 的
 * LEVEL_OPTIONS / STATUS_OPTIONS / CUSTOMER_TYPE_OPTIONS）：
 *   · 等级 customerLevel：1=VIP客户 2=重要客户 3=普通客户 4=潜在客户
 *   · 状态 status：1=正常 0=停用（与 crm_customer.status 列默认值一致）
 *   · 类型 customerType：1=经销商 2=零售商 3=餐饮店 4=其他
 * 原先的第三个下拉是「客户来源」（线上推广/线下活动/客户转介/主动咨询）——
 * **后端 `/crm/customer/page` 根本不接受 source 参数**，pc-admin 也没有这个筛选项，
 * 属自造值域 ⇒ 删除（留着就是"选了必然查空"的静默筛选错）。
 */
const filter = reactive({
  level: -1,
  type: -1,
  status: -1
})

/** 全部 = -1（后端 required=false，不传即不过滤；不能用 0，0 在 status 上是"停用"） */
const ALL = { text: '全部', value: -1 }

const levelOptions = [
  ALL,
  { text: 'VIP客户', value: 1 },
  { text: '重要客户', value: 2 },
  { text: '普通客户', value: 3 },
  { text: '潜在客户', value: 4 }
]

const typeOptions = [
  ALL,
  { text: '经销商', value: 1 },
  { text: '零售商', value: 2 },
  { text: '餐饮店', value: 3 },
  { text: '其他', value: 4 }
]

const statusOptions = [
  ALL,
  { text: '正常', value: 1 },
  { text: '停用', value: 0 }
]

type TagType = 'primary' | 'success' | 'danger' | 'warning' | 'default'

const LEVEL_LABEL: Record<number, string> = { 1: 'VIP', 2: '重要', 3: '普通', 4: '潜在' }
const LEVEL_COLOR: Record<number, TagType> = { 1: 'danger', 2: 'warning', 3: 'primary', 4: 'default' }

const customerList = ref<any[]>([])

/** 空值统一显示 `—`（不拿 0 或空串冒充「有值」） */
const dash = (v: any) => (v === null || v === undefined || v === '' ? '—' : String(v))

const formatMoney = (v: any) => {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v)
  return Number.isFinite(n) ? `¥${n.toLocaleString()}` : '—'
}

const loadData = async (reset = false) => {
  if (reset) {
    pageNum.value = 1
    finished.value = false
  }
  loading.value = true
  try {
    const res: any = unwrap(await api.customer.getList({
      pageNum: pageNum.value,
      pageSize: 20,
      keyword: searchText.value || undefined,
      customerLevel: filter.level >= 0 ? filter.level : undefined,
      customerType: filter.type >= 0 ? filter.type : undefined,
      status: filter.status >= 0 ? filter.status : undefined
    }))
    const records = res?.records ?? []
    const rows = records.map((c: any) => ({
      // 雪花 ID 必须以字符串承载（本仓有 JS 大整数丢精度的前车之鉴）
      id: c.id,
      name: dash(c.customerName),
      phone: dash(c.phone),
      address: dash(c.address),
      level: c.customerLevel ?? null,
      levelLabel: dash(c.customerLevelDesc) !== '—'
        ? c.customerLevelDesc
        : (LEVEL_LABEL[c.customerLevel as number] || ''),
      status: c.status ?? null,
      orderCount: c.tradeCount ?? 0,
      totalAmount: formatMoney(c.tradeAmount),
      avatar: ''
    }))
    customerList.value = reset ? rows : customerList.value.concat(rows)
    const total = Number(res?.total ?? rows.length)
    finished.value = customerList.value.length >= total || rows.length === 0
    if (!finished.value) pageNum.value += 1
  } catch (e) {
    console.warn('[移动端客户] 加载失败', e)
    if (reset) customerList.value = []
    finished.value = true
  } finally {
    loading.value = false
  }
}

const reload = () => loadData(true)

const onRefresh = async () => {
  await loadData(true)
  refreshing.value = false
}

const onLoad = () => {
  if (finished.value) {
    loading.value = false
    return
  }
  loadData()
}

const onSearch = () => loadData(true)

const onCancel = () => {
  searchText.value = ''
  loadData(true)
}

const getLevelType = (level: number): TagType => LEVEL_COLOR[level] || 'default'

const goDetail = (customer: any) => {
  router.push(`/customer/${customer.id}`)
}
</script>

<style scoped lang="scss">
.customer-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
  padding-bottom: 20px;
}

.customer-title {
  display: flex;
  align-items: center;
  gap: 8px;

  .customer-name {
    font-size: 15px;
    font-weight: 500;
  }
}

.customer-info {
  margin-top: 4px;

  .info-row {
    display: flex;
    align-items: center;
    gap: 4px;
    font-size: 12px;
    color: var(--text-3, #64748b);
    margin-top: 2px;
    overflow: hidden;

    span {
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }
  }
}

.customer-stats {
  display: flex;
  gap: 12px;
  text-align: center;

  .stat-item {
    display: flex;
    flex-direction: column;

    .stat-value {
      font-size: 14px;
      font-weight: 500;
      color: var(--text-1, #0f172a);
    }

    .stat-label {
      font-size: 10px;
      color: var(--text-3, #64748b);
    }
  }
}
</style>
