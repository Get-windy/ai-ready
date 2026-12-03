<script setup lang="ts">
import ArVxeTable from '@/components/ArVxeTable/index.vue'
/**
 * 跨租户协作（商城管理 → 跨租户协作）。
 *
 * 六个页签共同构成双向协作管道：
 *   共享协议（双边同意）→ 协同管道（沟通）→ 检测报告（随货通行）
 *   → 渠道授权 / 订单路由（下行）→ 串货告警（管控，只留证）
 *
 * 所有写作动作都由后端按「协议 ACTIVE + 能力开关」二次校验，前端只做展示与录入。
 */
import { computed, h, onMounted, reactive, ref } from 'vue'
import { message, Modal, Button, Space, Tag } from 'ant-design-vue'
import {
  collaborationApi,
  type Authorization,
  type ChannelMessage,
  type Certificate,
  type DiversionAlert,
  type OrderRoute,
  type TenantLink,
  type Territory
} from '@/api/collaboration'

const activeTab = ref('links')
const loading = ref(false)

// ───────── 协议 ─────────
const links = ref<TenantLink[]>([])
const activeLinks = computed(() => links.value.filter(l => l.status === 'ACTIVE'))
const propose = reactive<Record<string, any>>({
  partnerTenantId: '',
  shareOrders: false,
  shareReconciliation: false,
  shareInventory: false,
  sharePrices: false,
  shareProducts: false,
  shareCertificates: false,
  shareChannel: true,
  shareRoute: false,
  shareDiversion: false,
  orderSince: undefined,
  orderStatuses: undefined,
  productIds: undefined,
  remark: ''
})

async function loadLinks() {
  loading.value = true
  try {
    const res = await collaborationApi.links()
    links.value = (res.data as any) || []
  } catch (e: any) {
    message.error(e?.response?.data?.message || '协议加载失败')
  } finally {
    loading.value = false
  }
}

function productIdList(raw?: string): (string | number)[] {
  return (raw || '')
    .split(/[,，\s]+/)
    .map(s => s.trim())
    .filter(Boolean)
}

async function submitPropose() {
  if (!propose.partnerTenantId) {
    message.warning('请填写对方租户 ID')
    return
  }
  try {
    await collaborationApi.propose({
      ...propose,
      partnerTenantId: propose.partnerTenantId,
      productIds: productIdList(propose.productIds)
    })
    message.success('提案已发送，等待对方批准')
    await loadLinks()
  } catch (e: any) {
    message.error(e?.response?.data?.message || '提案失败')
  }
}

async function act(id: string, action: 'approve' | 'reject' | 'revoke') {
  try {
    await collaborationApi[action](id)
    message.success('已处理')
    await loadLinks()
  } catch (e: any) {
    message.error(e?.response?.data?.message || '操作失败')
  }
}

async function setProducts(id: string) {
  const ids = productIdList(propose.productIds)
  if (!ids.length) {
    message.warning('先在上方“共享商品 ID”里填写本方拥有的商品')
    return
  }
  try {
    await collaborationApi.setProducts(id, ids)
    message.success('共享商品范围已更新')
  } catch (e: any) {
    message.error(e?.response?.data?.message || '设置失败')
  }
}

// ───────── 协同管道 ─────────
const partner = ref('')
const messages = ref<ChannelMessage[]>([])
const draft = reactive<Record<string, any>>({ msgType: 'TEXT', content: '', productId: '', orderNo: '', batchNo: '', attachmentUrl: '' })

async function loadChannel() {
  if (!partner.value) {
    message.warning('请选择协作方')
    return
  }
  try {
    await collaborationApi.channel(partner.value)
    const res = await collaborationApi.channelMessages(partner.value)
    messages.value = ((res.data as any) || []).slice().reverse()
    activeTab.value = 'channel'
  } catch (e: any) {
    message.error(e?.response?.data?.message || '管道不可用（需双方同意）')
  }
}

async function sendMessage() {
  if (!partner.value || !draft.content) return
  try {
    await collaborationApi.sendChannelMessage({ partnerTenantId: partner.value, ...draft })
    draft.content = ''
    const res = await collaborationApi.channelMessages(partner.value)
    messages.value = ((res.data as any) || []).slice().reverse()
  } catch (e: any) {
    message.error(e?.response?.data?.message || '发送失败')
  }
}

// ───────── 检测报告 ─────────
const certificates = ref<Certificate[]>([])
const certForm = reactive<Partial<Certificate>>({ productId: '', title: '', certType: 'INSPECTION', issuer: '', fileUrl: '', batchNo: '' })

async function loadCertificates() {
  try {
    const res = await collaborationApi.certificates()
    certificates.value = (res.data as any) || []
  } catch (e: any) {
    message.error(e?.response?.data?.message || '报告加载失败')
  }
}

async function createCertificate() {
  if (!certForm.productId || !certForm.title || !certForm.fileUrl) {
    message.warning('商品、标题、文件地址必填')
    return
  }
  try {
    await collaborationApi.createCertificate(certForm)
    message.success('已登记')
    Object.assign(certForm, { productId: '', title: '', issuer: '', fileUrl: '', batchNo: '' })
    await loadCertificates()
  } catch (e: any) {
    message.error(e?.response?.data?.message || '登记失败')
  }
}

// ───────── 渠道授权 ─────────
const territories = ref<Territory[]>([])
const authorizations = ref<Authorization[]>([])
const territoryForm = reactive<Territory>({ code: '', name: '', regionNames: '' })
const authForm = reactive<Authorization>({ dealerTenantId: '', productId: '', territoryCode: '', pricePolicy: '' })

async function loadRouting() {
  const [t, a] = await Promise.all([
    collaborationApi.territories().catch(() => ({ data: [] } as any)),
    collaborationApi.authorizations().catch(() => ({ data: [] } as any))
  ])
  territories.value = (t.data as any) || []
  authorizations.value = (a.data as any) || []
}

async function saveTerritory() {
  if (!territoryForm.code || !territoryForm.name) return
  try {
    await collaborationApi.saveTerritory({ ...territoryForm })
    message.success('区域已保存')
    await loadRouting()
  } catch (e: any) {
    message.error(e?.response?.data?.message || '保存失败')
  }
}

async function saveAuthorization() {
  if (!authForm.dealerTenantId || !authForm.productId) {
    message.warning('经销商与商品必填')
    return
  }
  try {
    await collaborationApi.saveAuthorization({ ...authForm })
    message.success('授权已保存')
    await loadRouting()
  } catch (e: any) {
    message.error(e?.response?.data?.message || '授权失败（需路由协作已同意）')
  }
}

// ───────── 订单路由 ─────────
const incoming = ref<OrderRoute[]>([])
const outgoing = ref<OrderRoute[]>([])
const routeForm = reactive<Partial<OrderRoute>>({ dealerTenantId: '', productId: '', customerName: '', shipToRegion: '', territoryCode: '', quantity: 1, amount: 0 })

async function loadRoutes() {
  const [i, o] = await Promise.all([
    collaborationApi.routes('incoming').catch(() => ({ data: [] } as any)),
    collaborationApi.routes('outgoing').catch(() => ({ data: [] } as any))
  ])
  incoming.value = (i.data as any) || []
  outgoing.value = (o.data as any) || []
}

async function createRoute() {
  if (!routeForm.dealerTenantId || !routeForm.productId) {
    message.warning('经销商与商品必填')
    return
  }
  try {
    await collaborationApi.createRoute({ ...routeForm })
    message.success('路由单已发送给经销商')
    await loadRoutes()
  } catch (e: any) {
    message.error(e?.response?.data?.message || '路由失败（检查授权与协议）')
  }
}

async function routeAction(id: string, action: 'accept' | 'reject' | 'deliver') {
  try {
    if (action === 'reject') await collaborationApi.rejectRoute(id, '经销商拒绝')
    else if (action === 'accept') await collaborationApi.acceptRoute(id)
    else await collaborationApi.deliverRoute(id)
    message.success('已处理')
    await loadRoutes()
  } catch (e: any) {
    message.error(e?.response?.data?.message || '操作失败')
  }
}

// ───────── 串货 ─────────
const alerts = ref<DiversionAlert[]>([])
const reportForm = reactive<Record<string, any>>({
  targetTenantId: '',
  sellerTenantId: '',
  productId: '',
  orderNo: '',
  shipToRegion: '',
  territoryCode: '',
  reporterNote: '',
  evidence: ''
})

async function loadAlerts() {
  try {
    const res = await collaborationApi.alerts()
    alerts.value = (res.data as any) || []
  } catch (e: any) {
    message.error(e?.response?.data?.message || '上报记录加载失败')
  }
}

/** 发现方上报线索给上游/厂家；平台只记录，不判定。 */
async function reportDiversion() {
  if (!reportForm.targetTenantId || !reportForm.sellerTenantId) {
    message.warning('上报对象与被疑销售方必填')
    return
  }
  try {
    await collaborationApi.reportDiversion({ ...reportForm })
    message.success('已上报，等待上游/厂家核查')
    await loadAlerts()
  } catch (e: any) {
    message.error(e?.response?.data?.message || '上报失败（需与上游已同意串货协作）')
  }
}

/** 上游/厂家填写核查结论。 */
async function determine(row: DiversionAlert, value: string) {
  try {
    await collaborationApi.determine(row.id, value, `由租户 ${row.targetTenantId || ''} 核查`)
    message.success('结论已记录')
    await loadAlerts()
  } catch (e: any) {
    message.error(e?.response?.data?.message || '记录失败（只有上报对象可以判定）')
  }
}

// ───────── 各页签表格列定义 ─────────
// 全部改用 `:columns="..."` 数组（原 `#default` 单元格插槽 → `customRender` 返回 VNode）。
// 每个表格用各自的 columns 变量，避免不同表格互相覆盖。

/** 我的协议 */
const linkColumns: any[] = [
  { title: '对方租户', dataIndex: 'partnerTenantId', key: 'partnerTenantId' },
  { title: '状态', dataIndex: 'status', key: 'status' },
  {
    title: '同意方',
    key: 'agree',
    customRender: ({ record }: any) =>
      [
        record.initiatorAgreed ? '发起方✓' : '',
        record.partnerAgreed ? '对方✓' : ''
      ].filter(Boolean).join(' ') || ''
  },
  {
    title: '能力',
    key: 'flags',
    customRender: ({ record }: any) => {
      const flags: [boolean, string][] = [
        [record.shareOrders, '订单'],
        [record.shareInventory, '库存'],
        [record.sharePrices, '价格'],
        [record.shareProducts, '商品'],
        [record.shareCertificates, '报告'],
        [record.shareChannel, '管道'],
        [record.shareRoute, '路由'],
        [record.shareDiversion, '串货']
      ]
      // 与原模板一致：只有为真的能力才渲染 a-tag
      return flags.filter(([on]) => !!on).map(([, label]) => h(Tag, {}, () => label))
    }
  },
  {
    title: '操作',
    key: 'ops',
    width: 240,
    customRender: ({ record }: any) =>
      h(Space, {}, () => [
        record.status === 'PENDING' && !record.partnerAgreed
          ? h(Button, { size: 'small', type: 'link', onClick: () => act(record.id, 'approve') }, () => '批准')
          : null,
        record.status === 'PENDING' && !record.partnerAgreed
          ? h(Button, { size: 'small', type: 'link', danger: true, onClick: () => act(record.id, 'reject') }, () => '拒绝')
          : null,
        record.status === 'ACTIVE'
          ? h(Button, { size: 'small', type: 'link', danger: true, onClick: () => act(record.id, 'revoke') }, () => '撤销')
          : null,
        h(Button, { size: 'small', type: 'link', onClick: () => setProducts(record.id) }, () => '设商品范围')
      ])
  }
]

/** 本方检测报告 */
const certificateColumns: any[] = [
  { title: '商品', dataIndex: 'productId', key: 'productId' },
  { title: '标题', dataIndex: 'title', key: 'title' },
  { title: '签发方', dataIndex: 'issuer', key: 'issuer' },
  {
    title: '文件',
    key: 'file',
    // 原 `#default` 固定输出 <a>：即使 fileUrl 为空也渲染（保持与迁移前一致）
    customRender: ({ record }: any) => h('a', { href: record.fileUrl, target: '_blank' }, () => '查看')
  }
]

/** 区域定义 */
const territoryColumns: any[] = [
  { title: '编码', dataIndex: 'code', key: 'code' },
  { title: '名称', dataIndex: 'name', key: 'name' },
  { title: '覆盖', dataIndex: 'regionNames', key: 'regionNames' }
]

/** 商品/区域授权 */
const authorizationColumns: any[] = [
  { title: '经销商', dataIndex: 'dealerTenantId', key: 'dealerTenantId' },
  { title: '商品', dataIndex: 'productId', key: 'productId' },
  { title: '区域', dataIndex: 'territoryCode', key: 'territoryCode' },
  { title: '政策', dataIndex: 'pricePolicy', key: 'pricePolicy' }
]

/** 发给我的路由单（操作按钮按状态切换） */
const incomingRouteColumns: any[] = [
  { title: '来源租户', dataIndex: 'sourceTenantId', key: 'sourceTenantId' },
  { title: '商品', dataIndex: 'productId', key: 'productId' },
  { title: '客户', dataIndex: 'customerName', key: 'customerName' },
  { title: '区域', dataIndex: 'territoryCode', key: 'territoryCode' },
  { title: '状态', dataIndex: 'status', key: 'status' },
  { title: '生成订单', dataIndex: 'resultOrderNo', key: 'resultOrderNo' },
  {
    title: '操作',
    key: 'ops',
    width: 240,
    customRender: ({ record }: any) => {
      if (record.status === 'PENDING') {
        return h(Space, {}, () => [
          h(Button, { size: 'small', type: 'link', onClick: () => routeAction(record.id, 'accept') }, () => '接受并生成订单'),
          h(Button, { size: 'small', type: 'link', danger: true, onClick: () => routeAction(record.id, 'reject') }, () => '拒绝（回复厂家）')
        ])
      }
      if (record.status === 'ACCEPTED') {
        return h(Button, { size: 'small', type: 'link', onClick: () => routeAction(record.id, 'deliver') }, () => '完成交付')
      }
      return null
    }
  }
]

/** 我发起的路由单 */
const outgoingRouteColumns: any[] = [
  { title: '经销商', dataIndex: 'dealerTenantId', key: 'dealerTenantId' },
  { title: '商品', dataIndex: 'productId', key: 'productId' },
  { title: '区域', dataIndex: 'territoryCode', key: 'territoryCode' },
  { title: '状态', dataIndex: 'status', key: 'status' }
]

/** 上报与核查记录（平台不判定） */
const alertColumns: any[] = [
  { title: '上报方', dataIndex: 'reporterTenantId', key: 'reporterTenantId' },
  { title: '上报对象', dataIndex: 'targetTenantId', key: 'targetTenantId' },
  { title: '被疑销售方', dataIndex: 'sellerTenantId', key: 'sellerTenantId' },
  { title: '商品', dataIndex: 'productId', key: 'productId' },
  { title: '地区', dataIndex: 'shipToRegion', key: 'shipToRegion' },
  { title: '状态', dataIndex: 'status', key: 'status' },
  { title: '上报对象处理记录（平台不判定）', dataIndex: 'determination', key: 'determination' },
  {
    title: '操作',
    key: 'ops',
    width: 260,
    customRender: ({ record }: any) => {
      if (record.status !== 'REPORTED') return null
      return h(Space, {}, () => [
        h(Button, { size: 'small', type: 'link', onClick: () => determine(record, 'CONFIRMED') }, () => '属实'),
        h(Button, { size: 'small', type: 'link', onClick: () => determine(record, 'NOT_DIVERSION') }, () => '不属实'),
        h(Button, { size: 'small', type: 'link', onClick: () => determine(record, 'INCONCLUSIVE') }, () => '无法判断')
      ])
    }
  }
]

onMounted(async () => {
  await loadLinks()
})
</script>

<template>
  <div class="collab-page">
    <a-tabs v-model:activeKey="activeTab">
      <!-- 协议 -->
      <a-tab-pane key="links" tab="共享协议">
        <a-card size="small" title="发起/变更协议（需对方批准才生效）">
          <a-form layout="inline" class="form-row">
            <a-form-item label="对方租户ID">
              <a-input v-model:value="propose.partnerTenantId" style="width: 180px" />
            </a-form-item>
            <a-form-item label="订单起始日">
              <a-date-picker v-model:value="propose.orderSince" value-format="YYYY-MM-DD" />
            </a-form-item>
            <a-form-item label="订单状态">
              <a-input v-model:value="propose.orderStatuses" placeholder="如 1,2,5" style="width: 120px" />
            </a-form-item>
            <a-form-item label="共享商品ID">
              <a-input v-model:value="propose.productIds" placeholder="逗号分隔（本方拥有）" style="width: 220px" />
            </a-form-item>
          </a-form>
          <div class="flags">
            <a-checkbox v-model:checked="propose.shareOrders">订单</a-checkbox>
            <a-checkbox v-model:checked="propose.shareReconciliation">对账</a-checkbox>
            <a-checkbox v-model:checked="propose.shareInventory">库存</a-checkbox>
            <a-checkbox v-model:checked="propose.sharePrices">价格</a-checkbox>
            <a-checkbox v-model:checked="propose.shareProducts">商品信息</a-checkbox>
            <a-checkbox v-model:checked="propose.shareCertificates">检测报告</a-checkbox>
            <a-checkbox v-model:checked="propose.shareChannel">协同管道</a-checkbox>
            <a-checkbox v-model:checked="propose.shareRoute">订单路由</a-checkbox>
            <a-checkbox v-model:checked="propose.shareDiversion">串货管控</a-checkbox>
          </div>
          <a-button type="primary" size="small" style="margin-top: 8px" @click="submitPropose">提交提案</a-button>
        </a-card>

        <a-card size="small" title="我的协议" style="margin-top: 12px">
          <ArVxeTable :columns="linkColumns" :data-source="links" :pagination="false" size="small" row-key="id" :scroll="{ x: 'max-content' }" />
        </a-card>
      </a-tab-pane>

      <!-- 管道 -->
      <a-tab-pane key="channel" tab="协同管道">
        <a-space style="margin-bottom: 8px">
          <a-select v-model:value="partner" placeholder="选择已同意的协作方" style="width: 240px">
            <a-select-option v-for="l in activeLinks" :key="l.partnerTenantId" :value="l.partnerTenantId">
              {{ l.partnerTenantId }}
            </a-select-option>
          </a-select>
          <a-button size="small" @click="loadChannel">打开管道</a-button>
        </a-space>

        <div class="channel-box">
          <div v-for="m in messages" :key="m.id" class="channel-msg">
            <div class="channel-meta">{{ m.senderName || m.senderTenantId }} · {{ m.msgType }} · {{ m.createTime }}</div>
            <div>{{ m.content }}</div>
          </div>
          <a-empty v-if="!messages.length" description="还没有消息" />
        </div>

        <div class="channel-compose">
          <a-select v-model:value="draft.msgType" style="width: 140px">
            <a-select-option value="TEXT">普通消息</a-select-option>
            <a-select-option value="QUALITY_ISSUE">质量/客诉</a-select-option>
            <a-select-option value="ORDER_ISSUE">订单异常</a-select-option>
            <a-select-option value="CERTIFICATE">报告/资质</a-select-option>
          </a-select>
          <a-input v-model:value="draft.productId" placeholder="商品ID（可选）" style="width: 150px" />
          <a-input v-model:value="draft.orderNo" placeholder="订单号（可选）" style="width: 150px" />
          <a-input v-model:value="draft.content" placeholder="输入消息" @press-enter="sendMessage" />
          <a-button type="primary" @click="sendMessage">发送</a-button>
        </div>
      </a-tab-pane>

      <!-- 报告 -->
      <a-tab-pane key="cert" tab="检测报告">
        <a-card size="small" title="登记本方检测报告">
          <a-form layout="inline">
            <a-form-item label="商品ID"><a-input v-model:value="certForm.productId" style="width: 160px" /></a-form-item>
            <a-form-item label="标题"><a-input v-model:value="certForm.title" style="width: 180px" /></a-form-item>
            <a-form-item label="文件地址"><a-input v-model:value="certForm.fileUrl" style="width: 260px" /></a-form-item>
            <a-form-item label="签发方"><a-input v-model:value="certForm.issuer" style="width: 160px" /></a-form-item>
            <a-button type="primary" size="small" @click="createCertificate">登记</a-button>
          </a-form>
        </a-card>
        <a-card size="small" title="本方报告" style="margin-top: 12px">
          <a-button size="small" @click="loadCertificates">刷新</a-button>
          <ArVxeTable :columns="certificateColumns" :data-source="certificates" :pagination="false" size="small" row-key="id" style="margin-top: 8px" :scroll="{ x: 'max-content' }" />
        </a-card>
      </a-tab-pane>

      <!-- 授权 -->
      <a-tab-pane key="routing" tab="渠道授权">
        <a-card size="small" title="区域定义">
          <a-form layout="inline">
            <a-form-item label="编码"><a-input v-model:value="territoryForm.code" placeholder="如 NORTH" style="width: 140px" /></a-form-item>
            <a-form-item label="名称"><a-input v-model:value="territoryForm.name" placeholder="华北" style="width: 160px" /></a-form-item>
            <a-form-item label="覆盖地区"><a-input v-model:value="territoryForm.regionNames" placeholder="北京,天津" style="width: 200px" /></a-form-item>
            <a-button size="small" type="primary" @click="saveTerritory">保存</a-button>
            <a-button size="small" style="margin-left: 8px" @click="loadRouting">刷新</a-button>
          </a-form>
          <ArVxeTable :columns="territoryColumns" :data-source="territories" :pagination="false" size="small" row-key="id" style="margin-top: 8px" :scroll="{ x: 'max-content' }" />
        </a-card>

        <a-card size="small" title="商品/区域授权（厂家 → 经销商）" style="margin-top: 12px">
          <a-form layout="inline">
            <a-form-item label="经销商租户"><a-input v-model:value="authForm.dealerTenantId" style="width: 200px" /></a-form-item>
            <a-form-item label="商品ID"><a-input v-model:value="authForm.productId" style="width: 160px" /></a-form-item>
            <a-form-item label="区域编码"><a-input v-model:value="authForm.territoryCode" style="width: 120px" /></a-form-item>
            <a-form-item label="价格政策"><a-input v-model:value="authForm.pricePolicy" style="width: 180px" /></a-form-item>
            <a-button size="small" type="primary" @click="saveAuthorization">授权</a-button>
          </a-form>
          <ArVxeTable :columns="authorizationColumns" :data-source="authorizations" :pagination="false" size="small" row-key="id" style="margin-top: 8px" :scroll="{ x: 'max-content' }" />
        </a-card>
      </a-tab-pane>

      <!-- 路由 -->
      <a-tab-pane key="routes" tab="订单路由">
        <a-card size="small" title="发给经销商">
          <a-form layout="inline">
            <a-form-item label="经销商租户"><a-input v-model:value="routeForm.dealerTenantId" style="width: 200px" /></a-form-item>
            <a-form-item label="商品ID"><a-input v-model:value="routeForm.productId" style="width: 160px" /></a-form-item>
            <a-form-item label="客户"><a-input v-model:value="routeForm.customerName" style="width: 150px" /></a-form-item>
            <a-form-item label="收货地区"><a-input v-model:value="routeForm.shipToRegion" style="width: 180px" /></a-form-item>
            <a-form-item label="区域编码"><a-input v-model:value="routeForm.territoryCode" style="width: 120px" /></a-form-item>
            <a-button size="small" type="primary" @click="createRoute">发起路由</a-button>
            <a-button size="small" style="margin-left: 8px" @click="loadRoutes">刷新</a-button>
          </a-form>
        </a-card>

        <a-card size="small" title="发给我的路由单" style="margin-top: 12px">
          <ArVxeTable :columns="incomingRouteColumns" :data-source="incoming" :pagination="false" size="small" row-key="id" :scroll="{ x: 'max-content' }" />
        </a-card>

        <a-card size="small" title="我发起的路由单" style="margin-top: 12px">
          <ArVxeTable :columns="outgoingRouteColumns" :data-source="outgoing" :pagination="false" size="small" row-key="id" :scroll="{ x: 'max-content' }" />
        </a-card>
      </a-tab-pane>

      <!-- 串货：上报与核查（平台不判定） -->
      <a-tab-pane key="diversion" tab="串货上报">
        <a-card size="small" title="上报串货线索给上游/厂家（平台只记录，不判定）">
          <a-form layout="inline">
            <a-form-item label="上报对象"><a-input v-model:value="reportForm.targetTenantId" placeholder="上游/厂家租户ID" style="width: 200px" /></a-form-item>
            <a-form-item label="被疑销售方"><a-input v-model:value="reportForm.sellerTenantId" placeholder="销售方租户ID" style="width: 200px" /></a-form-item>
            <a-form-item label="商品ID"><a-input v-model:value="reportForm.productId" style="width: 150px" /></a-form-item>
            <a-form-item label="订单号"><a-input v-model:value="reportForm.orderNo" style="width: 160px" /></a-form-item>
            <a-form-item label="收货地区"><a-input v-model:value="reportForm.shipToRegion" style="width: 180px" /></a-form-item>
            <a-form-item label="线索说明"><a-input v-model:value="reportForm.reporterNote" style="width: 220px" /></a-form-item>
            <a-button size="small" type="primary" @click="reportDiversion">上报</a-button>
            <a-button size="small" style="margin-left: 8px" @click="loadAlerts">刷新</a-button>
          </a-form>
        </a-card>
        <a-card size="small" title="上报与核查记录" style="margin-top: 12px">
          <ArVxeTable :columns="alertColumns" :data-source="alerts" :pagination="false" size="small" row-key="id" :scroll="{ x: 'max-content' }" />
        </a-card>
      </a-tab-pane>
    </a-tabs>
  </div>
</template>

<style scoped>
.collab-page {
  padding: 12px;
  background: var(--surface);
  border-radius: var(--radius-sm);
}

.form-row :deep(.ant-form-item) {
  margin-bottom: 8px;
}

.flags {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
}

.channel-box {
  height: 320px;
  overflow-y: auto;
  padding: 8px 12px;
  background: #fafbfc;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
}

.channel-msg {
  padding: 6px 0;
  border-bottom: 1px dashed #eef0f3;
}

.channel-meta {
  font-size: 11px;
  color: var(--text-4);
  margin-bottom: 2px;
}

.channel-compose {
  display: flex;
  gap: 8px;
  margin-top: 8px;
}
</style>
