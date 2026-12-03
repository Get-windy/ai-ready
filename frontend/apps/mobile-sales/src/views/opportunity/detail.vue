<template>
  <div class="page">
    <van-nav-bar title="商机详情" left-arrow @click-left="router.back()" />

    <van-loading v-if="loading && !detail" class="center-loading" vertical>加载中...</van-loading>

    <van-empty
      v-else-if="!detail"
      description="商机加载失败"
    >
      <van-button type="primary" size="small" @click="load">重新加载</van-button>
    </van-empty>

    <template v-else>
      <div class="header-card">
        <div class="header-top">
          <span class="title">{{ detail.opportunityName || '未命名商机' }}</span>
          <van-tag :type="stageType" size="medium">
            {{ detail.opportunityStageDesc || stageText(detail.opportunityStage) }}
          </van-tag>
        </div>
        <p class="code">{{ detail.opportunityCode || '—' }}</p>
        <div class="header-foot">
          <span class="amount">预估 ¥{{ money(detail.estimatedAmount) }}</span>
          <span class="probability">
            概率 {{ detail.probability != null ? `${detail.probability}%` : '—' }}
          </span>
          <van-tag v-if="detail.statusDesc" plain type="warning">{{ detail.statusDesc }}</van-tag>
        </div>
      </div>

      <van-cell-group inset title="基本信息">
        <van-cell title="商机名称" :value="detail.opportunityName || '—'" />
        <van-cell title="商机编号" :value="detail.opportunityCode || '—'" />
        <van-cell
          title="客户"
          :value="detail.customerName || '—'"
          :is-link="!!detail.customerId"
          @click="openCustomer"
        />
        <van-cell
          title="当前阶段"
          :value="detail.opportunityStageDesc || stageText(detail.opportunityStage)"
        />
        <van-cell title="成交概率" :value="detail.probability != null ? `${detail.probability}%` : '—'" />
        <van-cell title="预估金额" :value="`¥${money(detail.estimatedAmount)}`" />
        <van-cell title="实际成交金额" :value="`¥${money(detail.actualAmount)}`" />
        <van-cell title="预计成交日期" :value="fmtDate(detail.expectedCloseDate)" />
        <van-cell v-if="detail.actualCloseDate" title="实际结单日期" :value="fmtDate(detail.actualCloseDate)" />
        <van-cell v-if="detail.salesPersonName" title="负责人" :value="detail.salesPersonName" />
        <van-cell title="需求描述" :value="detail.requirement || '—'" />
        <van-cell title="竞争对手" :value="detail.competitor || '—'" />
        <van-cell v-if="detail.loseReason" title="输单原因" :value="detail.loseReason" />
        <van-cell title="备注" :value="detail.remark || '—'" />
      </van-cell-group>

      <div v-if="!isClosed" class="action-panel">
        <div class="action-title">商机操作</div>
        <div class="action-grid">
          <van-button
            v-if="canAdvance"
            type="primary"
            size="small"
            :loading="acting"
            @click="doAdvance"
          >
            推进阶段
          </van-button>
          <van-button
            plain
            type="primary"
            size="small"
            :loading="acting"
            @click="stageSheetVisible = true"
          >
            指定阶段
          </van-button>
          <van-button plain type="success" size="small" @click="openWin">赢单</van-button>
          <van-button plain type="danger" size="small" @click="openLose">输单</van-button>
        </div>
      </div>
      <div v-else class="closed-tip">
        {{ Number(detail.status) === 3 ? '该商机已输单，不可再变更阶段。' : '该商机已成交，不可再变更阶段。' }}
      </div>
    </template>

    <van-action-sheet
      v-model:show="stageSheetVisible"
      :actions="stageActions"
      cancel-text="取消"
      close-on-click-action
      @select="onSelectStage"
    />

    <van-dialog
      v-model:show="winVisible"
      title="赢单确认"
      show-cancel-button
      :before-close="beforeWinClose"
    >
      <div class="dialog-body">
        <van-field
          v-model="winAmount"
          type="number"
          label="实际金额"
          placeholder="请输入实际成交金额"
        />
      </div>
    </van-dialog>

    <van-dialog
      v-model:show="loseVisible"
      title="输单确认"
      show-cancel-button
      :before-close="beforeLoseClose"
    >
      <div class="dialog-body">
        <van-field
          v-model="loseReason"
          rows="2"
          autosize
          label="输单原因"
          type="textarea"
          maxlength="200"
          show-word-limit
          placeholder="请填写输单原因（必填）"
        />
      </div>
    </van-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onActivated } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showToast } from 'vant'
import { api, unwrap } from '@/api'

const route = useRoute()
const router = useRouter()
const id = computed(() => String(route.params.id ?? ''))

const STAGE_TEXT: Record<number, string> = {
  1: '初步接触',
  2: '需求确认',
  3: '方案报价',
  4: '商务谈判',
  5: '成交'
}

const stageText = (s: any) => STAGE_TEXT[Number(s)] || '—'

const detail = ref<any>(null)
const loading = ref(false)
const acting = ref(false)

const errMsg = (e: any) =>
  e?.response?.data?.message || e?.message || '操作失败'

const money = (v: any) =>
  v === null || v === undefined || v === ''
    ? '0.00'
    : Number(v).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
const fmtDate = (v: any) => (v ? String(v).slice(0, 10) : '—')

const stageType = computed<any>(() => {
  const n = Number(detail.value?.opportunityStage)
  if (n === 5) return 'success'
  if (n === 4) return 'warning'
  if (n === 3) return 'primary'
  return 'default'
})

// 后端 CustomerOpportunityServiceImpl:167/197/221：status 1=进行中、2=赢单、3=输单。
// 阶段 5（成交）不等于已赢单——advance 推到 5 不会写 status/actualAmount，
// 因此仍需保留「赢单」按钮让业务员补录实际成交金额。
const isClosed = computed(() => {
  const s = Number(detail.value?.status)
  return s === 2 || s === 3
})

const canAdvance = computed(
  () => !isClosed.value && Number(detail.value?.opportunityStage || 0) < 5
)

const load = async () => {
  if (!id.value) return
  loading.value = true
  try {
    const res = await api.opportunity.detail(id.value)
    detail.value = unwrap(res) || null
  } catch (e: any) {
    detail.value = null
    showToast(errMsg(e) || '商机加载失败')
  } finally {
    loading.value = false
  }
}

const openCustomer = () => {
  if (detail.value?.customerId) {
    router.push(`/customer/${detail.value.customerId}`)
  }
}

/** 推进阶段 */
const doAdvance = async () => {
  if (acting.value) return
  acting.value = true
  try {
    await api.opportunity.advance(id.value)
    showToast('阶段已推进')
    await load()
  } catch (e: any) {
    showToast(errMsg(e))
  } finally {
    acting.value = false
  }
}

/** 指定阶段 */
const stageSheetVisible = ref(false)
const stageActions = [
  { name: '1 初步接触', value: 1 },
  { name: '2 需求确认', value: 2 },
  { name: '3 方案报价', value: 3 },
  { name: '4 商务谈判', value: 4 },
  { name: '5 成交', value: 5 }
]

const onSelectStage = async (action: any) => {
  const stage = Number(action?.value)
  if (!stage || acting.value) return
  if (stage === Number(detail.value?.opportunityStage)) {
    showToast('当前已是该阶段')
    return
  }
  acting.value = true
  try {
    await api.opportunity.changeStage(id.value, String(stage))
    showToast('阶段已更新')
    await load()
  } catch (e: any) {
    showToast(errMsg(e))
  } finally {
    acting.value = false
  }
}

/** 赢单 */
const winVisible = ref(false)
const winAmount = ref('')

const openWin = () => {
  winAmount.value =
    detail.value?.estimatedAmount != null ? String(detail.value.estimatedAmount) : ''
  winVisible.value = true
}

const beforeWinClose = async (action: string) => {
  if (action !== 'confirm') return true
  const amount = Number(winAmount.value)
  if (winAmount.value === '' || Number.isNaN(amount) || amount < 0) {
    showToast('请输入有效的实际成交金额')
    return false
  }
  try {
    await api.opportunity.win(id.value, amount)
    showToast('赢单成功')
    await load()
    return true
  } catch (e: any) {
    showToast(errMsg(e))
    return false
  }
}

/** 输单 */
const loseVisible = ref(false)
const loseReason = ref('')

const openLose = () => {
  loseReason.value = ''
  loseVisible.value = true
}

const beforeLoseClose = async (action: string) => {
  if (action !== 'confirm') return true
  const reason = loseReason.value.trim()
  if (!reason) {
    showToast('请填写输单原因')
    return false
  }
  try {
    await api.opportunity.lose(id.value, reason)
    showToast('已标记输单')
    await load()
    return true
  } catch (e: any) {
    showToast(errMsg(e))
    return false
  }
}

// keep-alive 下二次进入 onMounted 不会执行，用 onActivated 保证每次进入/切换商机都刷新
onActivated(load)
</script>

<style scoped lang="scss">
.page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
  padding-bottom: 28px;
}

.center-loading {
  padding: 60px 0;
}

.header-card {
  margin: 12px;
  background: var(--surface);
  border-radius: var(--radius-lg);
  padding: 16px;
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.04);

  .header-top {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
  }

  .title {
    flex: 1;
    font-size: 17px;
    font-weight: 600;
    color: var(--text-1);
  }

  .code {
    margin: 6px 0 0;
    font-size: 12px;
    color: var(--text-2);
  }

  .header-foot {
    display: flex;
    align-items: center;
    gap: 12px;
    margin-top: 12px;

    .amount {
      font-size: 16px;
      font-weight: 600;
      color: var(--brand-500);
    }

    .probability {
      font-size: 13px;
      color: var(--text-2);
    }
  }
}

.action-panel {
  margin: 16px 12px 0;
  background: var(--surface);
  border-radius: var(--radius-lg);
  padding: 14px;
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.04);

  .action-title {
    font-size: 14px;
    font-weight: 600;
    color: var(--text-1);
    margin-bottom: 12px;
  }

  .action-grid {
    display: flex;
    flex-wrap: wrap;
    gap: 10px;
  }
}

.closed-tip {
  margin: 16px 12px 0;
  padding: 12px 14px;
  border-radius: var(--radius-md);
  background: rgba(47, 107, 255, 0.06);
  font-size: 13px;
  color: var(--text-2);
}

.dialog-body {
  padding: 8px 0;
}
</style>
