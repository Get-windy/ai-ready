<template>
  <ErrorBoundary @error="handleError">
    <PageContainer title="套餐与续费" full-height>
      <template #headerExtra>
        <a-button size="small" :loading="loading" @click="loadAll">
          <template #icon><ReloadOutlined /></template>
          刷新
        </a-button>
      </template>

      <a-spin :spinning="loading">
        <a-row :gutter="16">
          <a-col :xs="24" :md="10">
            <a-card title="当前档位" size="small">
              <div class="plan-head">
                <a-tag :color="levelColor" class="plan-tag">{{ levelLabel }}</a-tag>
                <a-tag v-if="overview?.trial" color="cyan">
                  试用中 · 剩余 {{ overview?.trialRemainingDays ?? 0 }} 天
                </a-tag>
                <span v-else-if="overview?.remainingDays !== null && overview?.remainingDays !== undefined" class="plan-expire">
                  剩余 {{ overview.remainingDays }} 天
                </span>
                <span v-else class="plan-expire">永久有效</span>
              </div>
              <a-descriptions :column="1" size="small">
                <a-descriptions-item label="到期时间">
                  {{ overview?.expireTime ? formatDateTime(overview.expireTime) : '永久' }}
                </a-descriptions-item>
                <a-descriptions-item v-if="overview?.trial" label="试用结束">
                  {{ formatDateTime(overview.trialEndTime) }}
                </a-descriptions-item>
                <a-descriptions-item label="操作员席位">
                  含 {{ currentPackage?.maxUsers ?? '-' }} 人
                  <span v-if="currentExtraUsers > 0"> + 额外 {{ currentExtraUsers }} 人</span>
                </a-descriptions-item>
                <a-descriptions-item label="租户名称">
                  {{ overview?.tenantName || '-' }}
                </a-descriptions-item>
              </a-descriptions>
              <a-alert
                v-if="overview?.trial"
                type="info"
                show-icon
                class="mt-sm"
                message="试用期内可免费体验；购买后从试用结束日起算首年，不浪费试用时间。"
              />
              <a-alert
                v-else-if="expiringSoon"
                type="warning"
                show-icon
                class="mt-sm"
                :message="`档位将在 ${overview?.remainingDays} 天后到期，请及时续费`"
              />
            </a-card>
          </a-col>

          <a-col :xs="24" :md="14">
            <a-card title="当前用量" size="small">
              <div class="usage-row">
                <span>用户数</span>
                <span>{{ quota?.usedUsers || 0 }} / {{ quota?.maxUsers ?? '不限' }}</span>
              </div>
              <a-progress
                :percent="percent(quota?.usedUsers, quota?.maxUsers)"
                :show-info="false"
                size="small"
              />
              <div class="usage-row mt-sm">
                <span>存储空间</span>
                <span>{{ quota?.usedStorage || '0GB' }} / {{ quota?.maxStorage || '不限' }}</span>
              </div>
              <div class="usage-row mt-sm">
                <span>API 调用（月）</span>
                <span>{{ quota?.usedApiCalls || 0 }} / {{ quota?.maxApiCalls ?? '不限' }}</span>
              </div>
              <a-progress
                :percent="percent(quota?.usedApiCalls, quota?.maxApiCalls)"
                :show-info="false"
                size="small"
              />
              <div class="seat-line">
                <span>额外操作员：{{ currentExtraUsers }} 人</span>
                <a-button type="link" size="small" :disabled="!canPurchase" @click="openSeatPurchase">
                  购买席位（100 元/人/年，年中折算）
                </a-button>
              </div>
            </a-card>
          </a-col>
        </a-row>

        <a-card title="档位介绍与购买" size="small" class="mt">
          <a-row :gutter="16">
            <a-col
              v-for="pkg in overview?.packages || []"
              :key="pkg.id"
              :xs="24"
              :md="8"
            >
              <a-card :bordered="true" size="small" class="plan-card">
                <div class="plan-card-head">
                  <span class="plan-card-name">{{ pkg.packageName }}</span>
                  <a-tag v-if="pkg.packageCode === overview?.level" color="green">当前</a-tag>
                </div>
                <div class="plan-card-price">
                  <template v-if="firstYearEligible && pkg.firstYearPrice != null">
                    ¥{{ yuan(pkg.firstYearPrice) }}
                    <span class="plan-card-unit">首年</span>
                    <div class="plan-card-renew">续费 ¥{{ yuan(pkg.price) }} / 年</div>
                  </template>
                  <template v-else>
                    ¥{{ yuan(pkg.price) }}
                    <span class="plan-card-unit">{{ priceUnit(pkg.purchaseType) }}</span>
                  </template>
                </div>
                <div class="plan-card-desc">
                  {{ pkg.description || '-' }}
                </div>
                <div class="plan-card-seats">
                  含 {{ pkg.maxUsers ?? '-' }} 个操作员；超出 ¥{{ yuan(pkg.extraUserPrice) }}/人/年
                </div>
                <ul class="plan-card-features">
                  <li v-for="f in features(pkg.packageCode)" :key="f">{{ f }}</li>
                </ul>
                <a-button
                  type="primary"
                  block
                  :disabled="!canPurchase"
                  @click="openPurchase(pkg)"
                >
                  {{ pkg.packageCode === overview?.level ? '续费' : '购买 / 换挡' }}
                </a-button>
              </a-card>
            </a-col>
          </a-row>
          <a-empty v-if="!overview?.packages?.length" description="暂无可购买套餐" />
        </a-card>

        <a-card title="专业服务 · 上门一对一" size="small" class="mt">
          <a-row :gutter="16">
            <a-col v-for="svc in services" :key="svc.id" :xs="24" :md="8">
              <a-card size="small" class="plan-card">
                <div class="plan-card-head">
                  <span class="plan-card-name">{{ svc.serviceName }}</span>
                  <a-tag v-if="svc.durationDays">{{ svc.durationDays }} 天</a-tag>
                </div>
                <div class="plan-card-price">¥{{ yuan(svc.price) }}</div>
                <div class="plan-card-desc">{{ svc.description || '-' }}</div>
                <a-space>
                  <a-button type="primary" size="small" :disabled="!canPurchase" @click="openServicePurchase(svc)">
                    购买
                  </a-button>
                  <a-button v-if="canConfirm" size="small" @click="openServiceGrant(svc)">平台授予</a-button>
                </a-space>
              </a-card>
            </a-col>
          </a-row>
          <a-empty v-if="!services.length" description="暂无可购买的专业服务" />
          <a-table
            v-if="serviceOrders.length"
            class="mt-sm"
            :data-source="serviceOrders"
            :columns="serviceOrderColumns"
            row-key="id"
            size="small"
            :pagination="false"
            :scroll="{ x: 900 }"
          >
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'price'">¥{{ yuan(record.price) }}</template>
              <template v-else-if="column.key === 'payMode'">{{ payModeText(record.payMode) }}</template>
              <template v-else-if="column.key === 'status'">
                <a-tag :color="orderStatusColor(record.status)">{{ serviceStatusText(record.status) }}</a-tag>
              </template>
              <template v-else-if="column.key === 'createTime'">{{ formatDateTime(record.createTime) }}</template>
            </template>
          </a-table>
        </a-card>

        <a-card title="AI Token 预存" size="small" class="mt">
          <a-descriptions :column="3" size="small">
            <a-descriptions-item label="余额">{{ formatNumber(aiWallet?.balanceTokens) }} tokens</a-descriptions-item>
            <a-descriptions-item label="估值">¥{{ yuan(aiOverview?.balanceValueFen) }}</a-descriptions-item>
            <a-descriptions-item label="市场价">
              ¥{{ aiOverview?.pricePerMillionYuan ?? '-' }} / 百万 tokens
            </a-descriptions-item>
            <a-descriptions-item label="预警线">{{ formatNumber(aiWallet?.alertThresholdTokens) }} tokens</a-descriptions-item>
            <a-descriptions-item label="状态">
              <a-tag :color="aiOverview?.exhausted ? 'red' : aiOverview?.lowBalance ? 'orange' : 'green'">
                {{ aiOverview?.exhausted ? '已用尽，AI 已停止' : aiOverview?.lowBalance ? '余额偏低' : '正常' }}
              </a-tag>
            </a-descriptions-item>
          </a-descriptions>
          <a-alert
            v-if="aiOverview?.exhausted"
            type="error"
            show-icon
            class="mt-sm"
            message="Token 已用尽，AI 能力已自动停止；预存后立即恢复。"
          />
          <a-alert
            v-else-if="aiOverview?.lowBalance"
            type="warning"
            show-icon
            class="mt-sm"
            message="Token 余额低于预警线，用尽后 AI 能力将停止，请及时预存。"
          />
          <a-space class="mt-sm">
            <a-button type="primary" :disabled="!canPurchase" @click="openAiRecharge">预存</a-button>
            <a-button v-if="canConfirm" @click="openAiGrant">平台赠送</a-button>
          </a-space>
          <a-table
            v-if="aiOverview?.transactions?.length"
            class="mt-sm"
            :data-source="aiOverview.transactions.slice(0, 10)"
            :columns="aiTxColumns"
            row-key="id"
            size="small"
            :pagination="false"
            :scroll="{ x: 800 }"
          >
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'txType'">{{ aiTxTypeText(record.txType) }}</template>
              <template v-else-if="column.key === 'tokens'">{{ formatNumber(record.tokens) }}</template>
              <template v-else-if="column.key === 'amount'">¥{{ yuan(record.amount) }}</template>
              <template v-else-if="column.key === 'balance'">{{ formatNumber(record.balanceTokensAfter) }}</template>
              <template v-else-if="column.key === 'createTime'">{{ formatDateTime(record.createTime) }}</template>
            </template>
          </a-table>
        </a-card>

        <a-card v-if="canConfirm" title="平台手动授予" size="small" class="mt">
          <a-space>
            <a-button type="primary" @click="openGrant">授予租户套餐</a-button>
            <span class="hint">不经过支付，直接开通/续期；用于线下签约、赠送、补偿。</span>
          </a-space>
        </a-card>

        <a-card title="我的套餐订单" size="small" class="mt">
          <a-table
            :data-source="orders"
            :columns="orderColumns"
            row-key="id"
            size="small"
            :pagination="false"
            :scroll="{ x: 900 }"
          >
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'price'">¥{{ yuan(record.price) }}</template>
              <template v-else-if="column.key === 'fromTo'">
                {{ levelText(record.fromLevel) }} → {{ levelText(record.toLevel) }}
              </template>
              <template v-else-if="column.key === 'payMode'">
                {{ record.payMode === 'ONLINE' ? `在线(${record.channel || '-'})` : payModeText(record.payMode) }}
              </template>
              <template v-else-if="column.key === 'status'">
                <a-tag :color="orderStatusColor(record.status)">{{ orderStatusText(record.status) }}</a-tag>
              </template>
              <template v-else-if="column.key === 'createTime'">
                {{ formatDateTime(record.createTime) }}
              </template>
            </template>
          </a-table>
        </a-card>

        <a-card v-if="canConfirm" title="平台待确认套餐订单" size="small" class="mt">
          <a-table
            :data-source="pendingOrders"
            :columns="pendingColumns"
            row-key="id"
            size="small"
            :pagination="false"
            :scroll="{ x: 1000 }"
          >
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'price'">¥{{ yuan(record.price) }}</template>
              <template v-else-if="column.key === 'fromTo'">
                {{ levelText(record.fromLevel) }} → {{ levelText(record.toLevel) }}
              </template>
              <template v-else-if="column.key === 'action'">
                <a-space>
                  <a-button type="link" size="small" @click="handleConfirm(record as TenantPlanOrder)">确认</a-button>
                  <a-button type="link" danger size="small" @click="handleReject(record as TenantPlanOrder)">拒绝</a-button>
                  <a-button type="link" danger size="small" @click="handleRefund(record as TenantPlanOrder)">退款</a-button>
                </a-space>
              </template>
            </template>
          </a-table>
        </a-card>
      </a-spin>

      <a-modal
        v-model:open="purchaseOpen"
        :title="`购买 / 换挡 · ${selectedPackage?.packageName || ''}`"
        :confirm-loading="purchasing"
        @ok="submitPurchase"
      >
        <a-form layout="vertical">
          <a-form-item label="购买方式">
            <a-radio-group v-model:value="purchaseForm.payMode">
              <a-radio value="OFFLINE">线下购买（平台确认后生效）</a-radio>
              <a-radio value="ONLINE">在线支付</a-radio>
            </a-radio-group>
          </a-form-item>
          <a-form-item v-if="purchaseForm.payMode === 'ONLINE'" label="支付渠道">
            <a-select v-model:value="purchaseForm.channel" class="full">
              <a-select-option value="WECHAT">微信支付</a-select-option>
              <a-select-option value="ALIPAY">支付宝</a-select-option>
            </a-select>
          </a-form-item>
          <a-form-item label="额外操作员（可选）">
            <a-input-number
              v-model:value="purchaseForm.extraUsers"
              :min="0"
              :max="500"
              style="width:100%"
            />
            <div class="hint">
              套餐含 {{ selectedPackage?.maxUsers ?? '-' }} 人；每增加 1 人
              ¥{{ yuan(selectedPackage?.extraUserPrice) }}/年。年中追加按剩余时间折算。
            </div>
          </a-form-item>
          <a-alert
            type="info"
            show-icon
            :message="`档位：${selectedPackage?.packageName || ''}；基础价 ¥${yuan(purchaseBasePrice)}；额外席位 ¥${yuan(purchaseExtraAmount)}；合计 ¥${yuan(purchaseTotal)}`"
          />
        </a-form>
      </a-modal>
      <a-modal
        v-model:open="seatOpen"
        title="购买额外操作员"
        :confirm-loading="seatPurchasing"
        @ok="submitSeatPurchase"
      >
        <a-form layout="vertical">
          <a-form-item label="追加人数">
            <a-input-number v-model:value="seatForm.extraUsers" :min="1" :max="500" style="width:100%" />
          </a-form-item>
          <a-form-item label="购买方式">
            <a-radio-group v-model:value="seatForm.payMode">
              <a-radio value="OFFLINE">线下购买（平台确认后生效）</a-radio>
              <a-radio value="ONLINE">在线支付</a-radio>
            </a-radio-group>
          </a-form-item>
          <a-form-item v-if="seatForm.payMode === 'ONLINE'" label="支付渠道">
            <a-select v-model:value="seatForm.channel" class="full">
              <a-select-option value="WECHAT">微信支付</a-select-option>
              <a-select-option value="ALIPAY">支付宝</a-select-option>
            </a-select>
          </a-form-item>
          <a-alert
            type="info"
            show-icon
            :message="`单价 ¥${yuan(seatUnit)}/人/年；当前套餐剩余 ${seatDays} 天；预计应付 ¥${yuan(seatTotal)}`"
          />
        </a-form>
      </a-modal>

      <a-modal
        v-model:open="serviceOpen"
        :title="`购买专业服务 · ${selectedService?.serviceName || ''}`"
        :confirm-loading="servicePurchasing"
        @ok="submitServicePurchase"
      >
        <a-form layout="vertical">
          <a-form-item label="联系人">
            <a-input v-model:value="serviceForm.contactName" placeholder="姓名" />
          </a-form-item>
          <a-form-item label="联系电话">
            <a-input v-model:value="serviceForm.contactPhone" placeholder="手机号" />
          </a-form-item>
          <a-form-item label="期望上门日期">
            <a-input v-model:value="serviceForm.scheduledDate" placeholder="yyyy-MM-dd（可留空）" />
          </a-form-item>
          <a-form-item label="购买方式">
            <a-radio-group v-model:value="serviceForm.payMode">
              <a-radio value="OFFLINE">线下购买（平台确认后安排）</a-radio>
              <a-radio value="ONLINE">在线支付</a-radio>
            </a-radio-group>
          </a-form-item>
          <a-form-item v-if="serviceForm.payMode === 'ONLINE'" label="支付渠道">
            <a-select v-model:value="serviceForm.channel" class="full">
              <a-select-option value="WECHAT">微信支付</a-select-option>
              <a-select-option value="ALIPAY">支付宝</a-select-option>
            </a-select>
          </a-form-item>
          <a-form-item label="备注">
            <a-textarea v-model:value="serviceForm.remark" :rows="2" />
          </a-form-item>
          <a-alert
            type="info"
            show-icon
            :message="`${selectedService?.serviceName || ''}：¥${yuan(selectedService?.price)}`"
          />
        </a-form>
      </a-modal>

      <a-modal
        v-model:open="serviceGrantOpen"
        :title="`平台授予专业服务 · ${selectedService?.serviceName || ''}`"
        :confirm-loading="serviceGranting"
        @ok="submitServiceGrant"
      >
        <a-form layout="vertical">
          <a-form-item label="租户 ID">
            <a-input v-model:value="serviceGrantForm.tenantId" placeholder="目标租户 ID" />
          </a-form-item>
          <a-form-item label="联系人">
            <a-input v-model:value="serviceGrantForm.contactName" />
          </a-form-item>
          <a-form-item label="联系电话">
            <a-input v-model:value="serviceGrantForm.contactPhone" />
          </a-form-item>
          <a-form-item label="期望上门日期">
            <a-input v-model:value="serviceGrantForm.scheduledDate" placeholder="yyyy-MM-dd（可留空）" />
          </a-form-item>
          <a-form-item label="备注">
            <a-textarea v-model:value="serviceGrantForm.remark" :rows="2" />
          </a-form-item>
        </a-form>
      </a-modal>

      <a-modal
        v-model:open="aiRechargeOpen"
        title="预存 AI Token"
        :confirm-loading="aiRecharging"
        @ok="submitAiRecharge"
      >
        <a-form layout="vertical">
          <a-form-item label="预存金额（元）">
            <a-input-number v-model:value="aiRechargeForm.amountYuan" :min="1" :precision="2" style="width:100%" />
          </a-form-item>
          <a-form-item label="购买方式">
            <a-radio-group v-model:value="aiRechargeForm.payMode">
              <a-radio value="OFFLINE">线下预存（平台确认到账）</a-radio>
              <a-radio value="ONLINE">在线支付</a-radio>
            </a-radio-group>
          </a-form-item>
          <a-form-item v-if="aiRechargeForm.payMode === 'ONLINE'" label="支付渠道">
            <a-select v-model:value="aiRechargeForm.channel" class="full">
              <a-select-option value="WECHAT">微信支付</a-select-option>
              <a-select-option value="ALIPAY">支付宝</a-select-option>
            </a-select>
          </a-form-item>
          <a-alert
            type="info"
            show-icon
            :message="`按当前市场价，预计到账 ${formatNumber(aiRechargeTokens)} tokens；余额不足时 AI 自动停止。`"
          />
        </a-form>
      </a-modal>

      <a-modal
        v-model:open="aiGrantOpen"
        title="平台赠送 AI Token"
        :confirm-loading="aiGranting"
        @ok="submitAiGrant"
      >
        <a-form layout="vertical">
          <a-form-item label="租户 ID">
            <a-input v-model:value="aiGrantForm.tenantId" placeholder="目标租户 ID" />
          </a-form-item>
          <a-form-item label="赠送 token 数">
            <a-input-number v-model:value="aiGrantForm.tokens" :min="1000" :step="1000" style="width:100%" />
          </a-form-item>
          <a-form-item label="备注">
            <a-textarea v-model:value="aiGrantForm.remark" :rows="2" />
          </a-form-item>
        </a-form>
      </a-modal>

      <a-modal
        v-model:open="grantOpen"
        title="平台手动授予租户套餐"
        :confirm-loading="granting"
        @ok="submitGrant"
      >
        <a-form layout="vertical">
          <a-form-item label="租户 ID">
            <a-input v-model:value="grantForm.tenantId" placeholder="目标租户 ID" />
          </a-form-item>
          <a-form-item label="档位">
            <a-select v-model:value="grantForm.packageCode" class="full">
              <a-select-option v-for="pkg in overview?.packages || []" :key="pkg.id" :value="pkg.packageCode">
                {{ pkg.packageName }}
              </a-select-option>
            </a-select>
          </a-form-item>
          <a-form-item label="授予月数">
            <a-input-number v-model:value="grantForm.months" :min="1" :max="120" style="width:100%" />
          </a-form-item>
          <a-form-item label="额外操作员（不填则保留现有）">
            <a-input-number v-model:value="grantForm.extraUsers" :min="0" :max="500" style="width:100%" />
          </a-form-item>
          <a-form-item label="备注">
            <a-textarea v-model:value="grantForm.remark" :rows="2" />
          </a-form-item>
          <a-alert type="warning" show-icon message="授予不产生支付订单，直接切换档位并延长到期时间，请谨慎操作。" />
        </a-form>
      </a-modal>
    </PageContainer>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { ReloadOutlined } from '@ant-design/icons-vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import {
  tenantPlanApi,
  type TenantPackage,
  type TenantPlanOrder,
  type TenantPlanOverview
} from '@/api/tenant-plan'
import {
  professionalServiceApi,
  type ProfessionalService,
  type TenantServiceOrder
} from '@/api/professional-service'
import {
  aiTokenApi,
  type AiTokenOverview
} from '@/api/ai-token'
import { useUserStore } from '@/stores/user'

const userStore = useUserStore()

const loading = ref(false)
const purchasing = ref(false)
const overview = ref<TenantPlanOverview | null>(null)
const orders = ref<TenantPlanOrder[]>([])
const pendingOrders = ref<TenantPlanOrder[]>([])
const purchaseOpen = ref(false)
const selectedPackage = ref<TenantPackage | null>(null)
const purchaseForm = ref<{ payMode: 'OFFLINE' | 'ONLINE'; channel?: string; extraUsers: number }>({
  payMode: 'OFFLINE',
  channel: 'WECHAT',
  extraUsers: 0
})

const seatOpen = ref(false)
const seatPurchasing = ref(false)
const seatForm = ref<{ extraUsers: number; payMode: 'OFFLINE' | 'ONLINE'; channel?: string }>({
  extraUsers: 1,
  payMode: 'OFFLINE',
  channel: 'WECHAT'
})

const services = ref<ProfessionalService[]>([])
const serviceOrders = ref<TenantServiceOrder[]>([])
const serviceOpen = ref(false)
const servicePurchasing = ref(false)
const selectedService = ref<ProfessionalService | null>(null)
const serviceForm = ref({
  contactName: '',
  contactPhone: '',
  scheduledDate: '',
  payMode: 'OFFLINE' as 'OFFLINE' | 'ONLINE',
  channel: 'WECHAT',
  remark: ''
})
const serviceGrantOpen = ref(false)
const serviceGranting = ref(false)
const serviceGrantForm = ref({
  tenantId: '',
  contactName: '',
  contactPhone: '',
  scheduledDate: '',
  remark: ''
})

const aiOverview = ref<AiTokenOverview | null>(null)
const aiRechargeOpen = ref(false)
const aiRecharging = ref(false)
const aiRechargeForm = ref({
  amountYuan: 100,
  payMode: 'OFFLINE' as 'OFFLINE' | 'ONLINE',
  channel: 'WECHAT'
})
const aiGrantOpen = ref(false)
const aiGranting = ref(false)
const aiGrantForm = ref({ tenantId: '', tokens: 100000, remark: '' })

const grantOpen = ref(false)
const granting = ref(false)
const grantForm = ref({
  tenantId: '',
  packageCode: 'basic',
  months: 12,
  extraUsers: undefined as number | undefined,
  remark: ''
})

const quota = computed(() => overview.value?.quota || null)
const currentPackage = computed(() => overview.value?.currentPackage || null)
const currentExtraUsers = computed(() =>
  Number(overview.value?.currentExtraUsers ?? overview.value?.quota?.extraUsers ?? 0)
)
const aiWallet = computed(() => aiOverview.value?.wallet || null)
const firstYearEligible = computed(() =>
  !orders.value.some(o => o.status === 1 && o.orderType !== 'GRANT')
)
const purchaseBasePrice = computed(() => {
  const pkg = selectedPackage.value
  if (!pkg) return 0
  return firstYearEligible.value && pkg.firstYearPrice != null ? pkg.firstYearPrice : (pkg.price || 0)
})
const purchaseExtraAmount = computed(() =>
  Number(purchaseForm.value.extraUsers || 0) * Number(selectedPackage.value?.extraUserPrice || 0)
)
const purchaseTotal = computed(() => purchaseBasePrice.value + purchaseExtraAmount.value)
const seatUnit = computed(() => Number(currentPackage.value?.extraUserPrice || 10000))
const seatDays = computed(() => {
  const d = Number(overview.value?.remainingDays ?? 0)
  return Math.max(1, Math.min(365, d))
})
const seatTotal = computed(() =>
  Math.round(seatUnit.value * Number(seatForm.value.extraUsers || 0) * seatDays.value / 365)
)
const aiRechargeTokens = computed(() => {
  const price = Number(aiOverview.value?.pricePer1kFen || 2)
  return Math.floor(Number(aiRechargeForm.value.amountYuan || 0) * 100 * 1000 / price)
})
const canPurchase = computed(() =>
  !!overview.value?.level && userStore.hasPermission('set:tenant-plan:purchase')
)
const canConfirm = computed(() => userStore.hasPermission('set:tenant-plan:confirm'))
const expiringSoon = computed(() => {
  const d = overview.value?.remainingDays
  return d !== null && d !== undefined && d >= 0 && d <= 30
})

const levelLabel = computed(() => levelText(overview.value?.level))
const levelColor = computed(() => levelColorOf(overview.value?.level))

const orderColumns = [
  { title: '订单号', dataIndex: 'orderNo', key: 'orderNo', width: 220 },
  { title: '档位', key: 'fromTo', width: 180 },
  { title: '价格', key: 'price', width: 100 },
  { title: '购买方式', key: 'payMode', width: 120 },
  { title: '状态', key: 'status', width: 100 },
  { title: '创建时间', key: 'createTime', width: 180 }
]

const pendingColumns = [
  { title: '租户', dataIndex: 'tenantId', key: 'tenantId', width: 200 },
  { title: '订单号', dataIndex: 'orderNo', key: 'orderNo', width: 220 },
  { title: '档位', key: 'fromTo', width: 180 },
  { title: '价格', key: 'price', width: 100 },
  { title: '操作', key: 'action', width: 180 }
]

const serviceOrderColumns = [
  { title: '订单号', dataIndex: 'orderNo', key: 'orderNo', width: 220 },
  { title: '服务', dataIndex: 'serviceName', key: 'serviceName', width: 180 },
  { title: '价格', key: 'price', width: 100 },
  { title: '购买方式', key: 'payMode', width: 100 },
  { title: '状态', key: 'status', width: 90 },
  { title: '创建时间', key: 'createTime', width: 170 }
]

const aiTxColumns = [
  { title: '流水号', dataIndex: 'txNo', key: 'txNo', width: 220 },
  { title: '类型', key: 'txType', width: 90 },
  { title: 'Tokens', key: 'tokens', width: 120 },
  { title: '金额', key: 'amount', width: 90 },
  { title: '余额', key: 'balance', width: 120 },
  { title: '时间', key: 'createTime', width: 170 }
]

function levelText(level?: string) {
  switch ((level || '').toLowerCase()) {
    case 'basic': return '基础版'
    case 'professional': return '专业版'
    case 'enterprise': return '企业版'
    default: return '平台版'
  }
}
function levelColorOf(level?: string) {
  switch ((level || '').toLowerCase()) {
    case 'basic': return 'blue'
    case 'professional': return 'purple'
    case 'enterprise': return 'gold'
    default: return 'default'
  }
}
function features(code?: string) {
  switch ((code || '').toLowerCase()) {
    case 'basic':
      return ['销售 / 采购 / 仓储 / 财务 / 资料 / 设置', '商城可用（按商城订阅 SKU 额度）']
    case 'professional':
      return ['基础版全部能力', '配送 / 客户服务 / 库内库位（WMS） / 外链同步', '不含 AI 能力']
    case 'enterprise':
      return ['全部业务模块', 'AI 员工与 AI 能力', '商城无限量免费']
    default:
      return []
  }
}
function priceUnit(type?: string) {
  if (type === 'perpetual') return '永久'
  if (type === 'monthly') return '/ 月'
  return '/ 年'
}
function yuan(cents?: number) {
  return (Number(cents || 0) / 100).toFixed(2)
}
function percent(used?: number, max?: number | null) {
  if (!max || max <= 0) return 0
  return Math.min(100, Math.round(((used || 0) / max) * 100))
}
function formatDateTime(value?: string) {
  if (!value) return '-'
  return String(value).replace('T', ' ').slice(0, 19)
}
function orderStatusText(value: number) {
  return ({ 0: '待支付', 1: '已支付', 2: '已取消', 3: '已拒绝', 4: '退款中', 5: '已退款' } as Record<number, string>)[value] || '未知'
}
function orderStatusColor(value: number) {
  return ({ 0: 'orange', 1: 'green', 2: 'default', 3: 'red', 4: 'purple', 5: 'default' } as Record<number, string>)[value] || 'default'
}
function serviceStatusText(value: number) {
  return ({ 0: '待支付', 1: '已确认', 2: '已取消', 3: '已拒绝', 4: '退款中', 5: '已退款' } as Record<number, string>)[value] || '未知'
}
function payModeText(mode?: string) {
  if (mode === 'GRANT') return '平台授予'
  if (mode === 'ONLINE') return '在线'
  return '线下'
}
function aiTxTypeText(type?: string) {
  return ({
    RECHARGE: '预存',
    CONSUME: '消费',
    GRANT: '赠送',
    REFUND: '退款'
  } as Record<string, string>)[type || ''] || type || '-'
}
function formatNumber(value?: number | null) {
  return Number(value || 0).toLocaleString()
}

async function loadAll() {
  loading.value = true
  try {
    overview.value = await tenantPlanApi.overview()
    orders.value = await tenantPlanApi.orders()
    services.value = await professionalServiceApi.catalog()
    serviceOrders.value = await professionalServiceApi.orders()
    aiOverview.value = await aiTokenApi.overview()
    if (canConfirm.value) {
      pendingOrders.value = await tenantPlanApi.pendingOrders()
    }
  } catch (e: any) {
    message.error(e?.message || '加载套餐信息失败')
  } finally {
    loading.value = false
  }
}

function openPurchase(pkg: TenantPackage) {
  selectedPackage.value = pkg
  purchaseForm.value = { payMode: 'OFFLINE', channel: 'WECHAT', extraUsers: 0 }
  purchaseOpen.value = true
}

async function submitPurchase() {
  if (!selectedPackage.value) return
  if (purchaseForm.value.payMode === 'ONLINE' && !purchaseForm.value.channel) {
    message.warning('请选择支付渠道')
    return
  }
  purchasing.value = true
  try {
    const order = await tenantPlanApi.purchase({
      packageCode: selectedPackage.value.packageCode,
      payMode: purchaseForm.value.payMode,
      channel: purchaseForm.value.channel,
      extraUsers: Number(purchaseForm.value.extraUsers || 0)
    })
    if (order.payUrl) {
      window.open(order.payUrl, '_blank', 'noopener')
    }
    message.success(order.payUrl ? '支付单已创建，请在新窗口完成支付' : '购买申请已提交，等待平台确认')
    purchaseOpen.value = false
    await loadAll()
  } catch (e: any) {
    message.error(e?.message || '购买失败')
  } finally {
    purchasing.value = false
  }
}

function openSeatPurchase() {
  if (!canPurchase.value) return
  seatForm.value = { extraUsers: 1, payMode: 'OFFLINE', channel: 'WECHAT' }
  seatOpen.value = true
}

async function submitSeatPurchase() {
  if (seatForm.value.payMode === 'ONLINE' && !seatForm.value.channel) {
    message.warning('请选择支付渠道')
    return
  }
  seatPurchasing.value = true
  try {
    const order = await tenantPlanApi.purchaseSeats({
      extraUsers: Number(seatForm.value.extraUsers || 0),
      payMode: seatForm.value.payMode,
      channel: seatForm.value.channel
    })
    if (order.payUrl) {
      window.open(order.payUrl, '_blank', 'noopener')
    }
    message.success(order.payUrl ? '支付单已创建，请完成支付' : '席位购买申请已提交，等待平台确认')
    seatOpen.value = false
    await loadAll()
  } catch (e: any) {
    message.error(e?.message || '席位购买失败')
  } finally {
    seatPurchasing.value = false
  }
}

function openServicePurchase(svc: ProfessionalService) {
  selectedService.value = svc
  serviceForm.value = {
    contactName: '',
    contactPhone: '',
    scheduledDate: '',
    payMode: 'OFFLINE',
    channel: 'WECHAT',
    remark: ''
  }
  serviceOpen.value = true
}

async function submitServicePurchase() {
  if (!selectedService.value) return
  if (serviceForm.value.payMode === 'ONLINE' && !serviceForm.value.channel) {
    message.warning('请选择支付渠道')
    return
  }
  servicePurchasing.value = true
  try {
    const order = await professionalServiceApi.purchase({
      serviceId: selectedService.value.id,
      payMode: serviceForm.value.payMode,
      channel: serviceForm.value.channel,
      contactName: serviceForm.value.contactName || undefined,
      contactPhone: serviceForm.value.contactPhone || undefined,
      scheduledDate: serviceForm.value.scheduledDate || undefined,
      remark: serviceForm.value.remark || undefined
    })
    if (order.payUrl) {
      window.open(order.payUrl, '_blank', 'noopener')
    }
    message.success(order.payUrl ? '支付单已创建，请完成支付' : '专业服务申请已提交，平台会安排人员联系')
    serviceOpen.value = false
    await loadAll()
  } catch (e: any) {
    message.error(e?.message || '购买失败')
  } finally {
    servicePurchasing.value = false
  }
}

function openServiceGrant(svc: ProfessionalService) {
  selectedService.value = svc
  serviceGrantForm.value = {
    tenantId: '',
    contactName: '',
    contactPhone: '',
    scheduledDate: '',
    remark: ''
  }
  serviceGrantOpen.value = true
}

async function submitServiceGrant() {
  if (!serviceGrantForm.value.tenantId) {
    message.warning('请输入租户 ID')
    return
  }
  serviceGranting.value = true
  try {
    await professionalServiceApi.grant({
      tenantId: serviceGrantForm.value.tenantId,
      serviceId: selectedService.value?.id || '',
      contactName: serviceGrantForm.value.contactName || undefined,
      contactPhone: serviceGrantForm.value.contactPhone || undefined,
      scheduledDate: serviceGrantForm.value.scheduledDate || undefined,
      remark: serviceGrantForm.value.remark || undefined
    })
    message.success('已授予专业服务')
    serviceGrantOpen.value = false
    await loadAll()
  } catch (e: any) {
    message.error(e?.message || '授予失败')
  } finally {
    serviceGranting.value = false
  }
}

function openAiRecharge() {
  aiRechargeForm.value = { amountYuan: 100, payMode: 'OFFLINE', channel: 'WECHAT' }
  aiRechargeOpen.value = true
}

async function submitAiRecharge() {
  if (aiRechargeForm.value.payMode === 'ONLINE' && !aiRechargeForm.value.channel) {
    message.warning('请选择支付渠道')
    return
  }
  aiRecharging.value = true
  try {
    const order = await aiTokenApi.recharge({
      amountFen: Math.round(Number(aiRechargeForm.value.amountYuan || 0) * 100),
      payMode: aiRechargeForm.value.payMode,
      channel: aiRechargeForm.value.channel
    })
    if (order.payUrl) {
      window.open(order.payUrl, '_blank', 'noopener')
    }
    message.success(order.payUrl ? '支付单已创建，请完成支付' : '预存申请已提交，等待平台确认到账')
    aiRechargeOpen.value = false
    await loadAll()
  } catch (e: any) {
    message.error(e?.message || '预存失败')
  } finally {
    aiRecharging.value = false
  }
}

function openAiGrant() {
  aiGrantForm.value = { tenantId: '', tokens: 100000, remark: '' }
  aiGrantOpen.value = true
}

async function submitAiGrant() {
  if (!aiGrantForm.value.tenantId) {
    message.warning('请输入租户 ID')
    return
  }
  aiGranting.value = true
  try {
    await aiTokenApi.grant({
      tenantId: aiGrantForm.value.tenantId,
      tokens: Number(aiGrantForm.value.tokens || 0),
      remark: aiGrantForm.value.remark || undefined
    })
    message.success('已赠送 AI Token')
    aiGrantOpen.value = false
    await loadAll()
  } catch (e: any) {
    message.error(e?.message || '赠送失败')
  } finally {
    aiGranting.value = false
  }
}

function openGrant() {
  grantForm.value = {
    tenantId: '',
    packageCode: overview.value?.packages?.[0]?.packageCode || 'basic',
    months: 12,
    extraUsers: undefined,
    remark: ''
  }
  grantOpen.value = true
}

async function submitGrant() {
  if (!grantForm.value.tenantId) {
    message.warning('请输入租户 ID')
    return
  }
  granting.value = true
  try {
    await tenantPlanApi.grant({
      tenantId: grantForm.value.tenantId,
      packageCode: grantForm.value.packageCode,
      months: Number(grantForm.value.months || 12),
      extraUsers: grantForm.value.extraUsers == null
        ? undefined : Number(grantForm.value.extraUsers),
      remark: grantForm.value.remark || undefined
    })
    message.success('已授予套餐')
    grantOpen.value = false
    await loadAll()
  } catch (e: any) {
    message.error(e?.message || '授予失败')
  } finally {
    granting.value = false
  }
}

function handleConfirm(record: TenantPlanOrder) {
  Modal.confirm({
    title: '确认套餐订单',
    content: `确认租户 ${record.tenantId} 的订单 ${record.orderNo} 已收款并切换档位？`,
    onOk: async () => {
      try {
        await tenantPlanApi.confirm(record.id)
        message.success('已确认并切换档位')
        await loadAll()
      } catch (e: any) {
        message.error(e?.message || '确认失败')
      }
    }
  })
}

function handleReject(record: TenantPlanOrder) {
  Modal.confirm({
    title: '拒绝套餐订单',
    content: `确认拒绝订单 ${record.orderNo}？`,
    okType: 'danger',
    onOk: async () => {
      try {
        await tenantPlanApi.reject(record.id, '平台拒绝')
        message.success('已拒绝')
        await loadAll()
      } catch (e: any) {
        message.error(e?.message || '操作失败')
      }
    }
  })
}

function handleRefund(record: TenantPlanOrder) {
  Modal.confirm({
    title: '申请退款',
    content: `订单 ${record.orderNo} 将提交到 core-payment 退款审批，确认继续？`,
    okType: 'danger',
    onOk: async () => {
      try {
        await tenantPlanApi.refund(record.id, '租户套餐退款')
        message.success('退款申请已提交')
        await loadAll()
      } catch (e: any) {
        message.error(e?.message || '退款失败')
      }
    }
  })
}

function handleError(err: unknown) {
  console.error('套餐与续费页面异常', err)
}

onMounted(loadAll)
</script>

<style scoped>
.mt {
  margin-top: 16px;
}
.mt-sm {
  margin-top: 12px;
}
.plan-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}
.plan-tag {
  font-size: 14px;
  padding: 2px 12px;
  border-radius: 12px;
}
.plan-expire {
  color: var(--text-3);
  font-size: 12px;
}
.usage-row {
  display: flex;
  justify-content: space-between;
  font-size: 13px;
  color: var(--text-2);
}
.plan-card {
  height: 100%;
}
.plan-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.plan-card-name {
  font-size: 16px;
  font-weight: 600;
}
.plan-card-price {
  margin: 10px 0 6px;
  font-size: 24px;
  font-weight: 700;
  color: var(--brand-500);
}
.plan-card-unit {
  font-size: 12px;
  font-weight: 400;
  color: var(--text-3);
  margin-left: 2px;
}
.plan-card-renew {
  font-size: 12px;
  font-weight: 400;
  color: var(--text-3);
  margin-top: 2px;
}
.plan-card-seats {
  color: var(--text-2);
  font-size: 12px;
  margin-bottom: 8px;
}
.plan-card-desc {
  min-height: 38px;
  color: var(--text-3);
  font-size: 12px;
  margin-bottom: 8px;
}
.seat-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 10px;
  font-size: 13px;
  color: var(--text-2);
}
.hint {
  color: var(--text-3);
  font-size: 12px;
  margin-top: 4px;
}
.plan-card-features {
  padding-left: 18px;
  margin: 0 0 14px;
  color: var(--text-2);
  font-size: 12px;
  line-height: 1.8;
}
.full {
  width: 100%;
}
</style>
