<template>
  <div class="page">
    <van-nav-bar title="新建销售订单" left-arrow @click-left="router.back()">
      <template #right>
        <van-icon
          v-if="canCreate"
          name="scan"
          class="nav-scan"
          role="button"
          tabindex="0"
          aria-label="扫码添加商品"
          @click="openScanner"
          @keyup.enter="openScanner"
        />
        <van-button v-if="canCreate" size="mini" plain @click="confirmReset">清空</van-button>
      </template>
    </van-nav-bar>

    <van-empty v-if="!canCreate" description="当前角色没有开单权限" />

    <template v-else>
      <van-cell-group inset title="基本信息">
        <van-field
          :model-value="customerName"
          readonly
          is-link
          required
          label="客户"
          placeholder="请选择客户"
          @click="openCustomer"
        />
        <van-field
          v-if="creditHint"
          :model-value="creditHint"
          readonly
          label="授信"
        />
        <van-field
          :model-value="warehouseName"
          readonly
          is-link
          label="发货仓库"
          placeholder="可暂不选，审批前补齐"
          @click="openWarehouse"
        />
        <van-field
          :model-value="orderDate"
          readonly
          is-link
          label="订单日期"
          @click="openDate"
        />
        <van-field
          v-model="remark"
          type="textarea"
          rows="2"
          maxlength="200"
          show-word-limit
          label="备注"
          placeholder="选填"
        />
      </van-cell-group>

      <van-cell-group inset title="收货信息">
        <van-field v-model="receiverName" label="收货人" placeholder="选填" />
        <van-field v-model="receiverPhone" label="电话" placeholder="选填" />
        <van-field v-model="shippingAddress" label="地址" placeholder="选填" />
      </van-cell-group>

      <van-cell-group inset title="商品明细">
        <div v-if="rows.length" class="item-list">
          <div v-for="(row, idx) in rows" :key="row.productId" class="item">
            <div class="item-head">
              <span class="name">{{ row.productName }}</span>
              <van-icon
                name="delete-o"
                class="del"
                role="button"
                tabindex="0"
                aria-label="移除商品"
                @click="removeRow(idx)"
                @keyup.enter="removeRow(idx)"
              />
            </div>
            <div class="item-meta">
              {{ row.spec || '—' }}<template v-if="row.unit"> · {{ row.unit }}</template>
            </div>
            <div class="item-edit">
              <span class="price">¥{{ money(priceOf(row)) }}</span>
              <van-stepper
                v-model="row.quantity"
                :min="0.01"
                :max="999999"
                :decimal-length="2"
                input-width="58"
                button-size="24"
              />
            </div>
            <div class="item-amount">小计 ¥{{ money(lineAmount(row)) }}</div>
            <div v-if="warehouseId" class="item-stock" :class="{ short: isShort(row) }">
              {{ stockText(row) }}
            </div>
          </div>
        </div>
        <van-empty v-else image-size="56" description="还没有商品" />
        <div class="add-item">
          <van-button block plain icon="plus" @click="openProduct">添加商品</van-button>
        </div>
      </van-cell-group>

      <van-cell-group inset>
        <van-cell title="商品件数" :value="String(totalQuantity)" />
        <van-cell title="订单金额" :value="`¥${money(totalAmount)}`" value-class="total-amount" />
        <van-cell
          title="说明"
          label="金额以下单后服务端按客户价格与促销规则计算为准"
        />
      </van-cell-group>

      <div class="footer">
        <van-button
          v-if="canSubmitAfterCreate"
          class="foot-btn"
          round
          plain
          type="primary"
          :loading="saving"
          :disabled="saving"
          @click="save(false)"
        >
          仅存草稿
        </van-button>
        <van-button
          class="foot-btn"
          round
          type="primary"
          :loading="saving"
          :disabled="saving"
          @click="save(canSubmitAfterCreate)"
        >
          {{ canSubmitAfterCreate ? '保存并提交' : '保存草稿' }}
        </van-button>
      </div>
    </template>

    <!-- 客户选择 -->
    <van-popup v-model:show="customerVisible" position="bottom" round :style="{ height: '78%' }">
      <div class="picker">
        <h3 class="picker-title">选择客户</h3>
        <van-search
          v-model="customerKeyword"
          placeholder="搜索客户名称/编码/电话"
          @search="resetCustomers"
          @clear="resetCustomers"
        />
        <div class="picker-body">
          <template v-if="!customerKeyword && recentCustomers.length">
            <div class="recent-title">最近客户</div>
            <van-cell
              v-for="c in recentCustomers"
              :key="`recent-${c.id}`"
              :title="c.partnerName || '—'"
              :label="customerLabel(c)"
              clickable
              @click="pickCustomer(c)"
            />
            <div class="recent-title">全部客户</div>
          </template>
          <van-list
            v-model:loading="customerLoading"
            :finished="customerFinished"
            finished-text="没有更多了"
            @load="loadCustomers"
          >
            <van-cell
              v-for="c in customerList"
              :key="c.id"
              :title="c.partnerName || '—'"
              :label="customerLabel(c)"
              clickable
              @click="pickCustomer(c)"
            />
          </van-list>
          <van-empty
            v-if="!customerLoading && !customerList.length"
            image-size="56"
            description="没有匹配的客户"
          />
        </div>
      </div>
    </van-popup>

    <!-- 商品选择 -->
    <van-popup v-model:show="productVisible" position="bottom" round :style="{ height: '78%' }">
      <div class="picker">
        <h3 class="picker-title">添加商品</h3>
        <div class="picker-search">
          <van-search
            v-model="productKeyword"
            placeholder="搜索名称/货号/条码"
            @search="resetProducts"
            @clear="resetProducts"
          />
          <van-button class="scan-btn" size="small" icon="scan" plain type="primary" @click="openScanner">
            扫码
          </van-button>
        </div>
        <div class="picker-body">
          <template v-if="!productKeyword && recentProducts.length">
            <div class="recent-title">最近使用</div>
            <van-cell
              v-for="p in recentProducts"
              :key="`recent-${p.id}`"
              :title="p.productName || '—'"
              :label="productLabel(p)"
              clickable
              @click="pickProduct(p)"
            />
            <div class="recent-title">全部商品</div>
          </template>
          <van-list
            v-model:loading="productLoading"
            :finished="productFinished"
            finished-text="没有更多了"
            @load="loadProducts"
          >
            <van-cell
              v-for="p in productList"
              :key="p.id"
              :title="p.productName || '—'"
              :label="productLabel(p)"
              clickable
              @click="pickProduct(p)"
            />
          </van-list>
          <van-empty
            v-if="!productLoading && !productList.length"
            image-size="56"
            description="没有匹配的商品"
          />
        </div>
      </div>
    </van-popup>

    <!-- 仓库选择 -->
    <van-popup v-model:show="warehouseVisible" position="bottom" round :style="{ height: '60%' }">
      <div class="picker">
        <h3 class="picker-title">选择发货仓库</h3>
        <van-loading v-if="warehouseLoading" class="picker-loading" vertical>加载仓库…</van-loading>
        <div v-else class="picker-body">
          <van-cell
            v-for="w in warehouses"
            :key="w.id"
            :title="w.name || '—'"
            :label="w.code || ''"
            clickable
            @click="pickWarehouse(w)"
          />
          <van-empty v-if="!warehouses.length" image-size="56" description="没有可用仓库，可暂不选择" />
        </div>
      </div>
    </van-popup>

    <!-- 扫码：支持 BarcodeDetector 的浏览器走摄像头，其余回退到手输/扫码枪 -->
    <van-popup v-model:show="scanVisible" position="center" round class="scan-popup" @closed="stopScan">
      <div class="scan-box">
        <div class="scan-title">扫描商品条码</div>
        <video ref="videoRef" class="scan-video" muted playsinline />
        <p class="scan-hint">将条码放入取景框内</p>
        <van-button block round @click="stopScan">取消</van-button>
      </div>
    </van-popup>

    <van-popup v-model:show="manualBarcodeVisible" position="bottom" round>
      <div class="manual-scan">
        <h3 class="picker-title">输入商品条码</h3>
        <van-field
          v-model="manualBarcode"
          label="条码"
          placeholder="扫码枪扫描或手动输入"
          clearable
          @keyup.enter="submitManualBarcode"
        />
        <div class="manual-actions">
          <van-button block round type="primary" @click="submitManualBarcode">确定</van-button>
        </div>
      </div>
    </van-popup>

    <!-- 订单日期 -->
    <van-popup v-model:show="dateVisible" position="bottom" round>
      <van-date-picker
        v-model="dateValue"
        title="订单日期"
        :min-date="minDate"
        :max-date="maxDate"
        @confirm="onDateConfirm"
        @cancel="dateVisible = false"
      />
    </van-popup>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onActivated, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import dayjs from 'dayjs'
import { showConfirmDialog, showSuccessToast, showToast } from 'vant'
import { api, unwrap, pageRecords, pageTotal } from '@/api'
import { useUserStore } from '@/stores/user'

interface OrderRow {
  productId: string
  productName: string
  productCode: string
  spec: string
  unit: string
  quantity: number
  retailPrice: number
  standardPrice: number
  taxRate: number | null
  imageUrl: string
  barcode: string
  model: string
  origin: string
  brand: string
  /** 可用库存（按发货仓库查询）；null = 未查/查询失败 */
  availableStock: number | null
}

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

/** 开单守卫：后端 SaleOrderController#create 是 sale:order:create */
const canCreate = computed(() => userStore.hasPermission('sale:order:create'))
/** 保存后可直接提交审核（后端 submit 仅接受草稿） */
const canSubmitAfterCreate = computed(() => userStore.hasPermission('sale:order:submit'))

// ── 表头 ──
const customerId = ref('')
const customerName = ref('')
const creditHint = ref('')
const warehouseId = ref('')
const warehouseName = ref('')
const orderDate = ref(dayjs().format('YYYY-MM-DD'))
const remark = ref('')
const receiverName = ref('')
const receiverPhone = ref('')
const shippingAddress = ref('')

const rows = ref<OrderRow[]>([])

// ── 客户选择 ──
const customerVisible = ref(false)
const customerKeyword = ref('')
const customerList = ref<any[]>([])
const customerLoading = ref(false)
const customerFinished = ref(false)
const customerPageNum = ref(1)
let customerSeq = 0

// ── 商品选择 ──
const productVisible = ref(false)
const productKeyword = ref('')
const productList = ref<any[]>([])
const productLoading = ref(false)
const productFinished = ref(false)
const productPageNum = ref(1)
let productSeq = 0

// ── 仓库 ──
const warehouseVisible = ref(false)
const warehouseLoading = ref(false)
const warehouses = ref<any[]>([])

// ── 日期 ──
const dateVisible = ref(false)
const dateValue = ref(orderDate.value.split('-'))
const minDate = new Date(2020, 0, 1)
const maxDate = new Date(2035, 11, 31)

const saving = ref(false)

// ── 最近使用（本机记忆，不上云） ──
const RECENT_CUSTOMERS_KEY = 'mobile-sales:recent-customers:v1'
const RECENT_PRODUCTS_KEY = 'mobile-sales:recent-products:v1'
const DRAFT_KEY = 'mobile-sales:order-draft:v1'
const DRAFT_TTL = 7 * 24 * 60 * 60 * 1000

function readRecent(key: string): any[] {
  try {
    const value = JSON.parse(localStorage.getItem(key) || '[]')
    return Array.isArray(value) ? value : []
  } catch {
    return []
  }
}

const recentCustomers = ref<any[]>(readRecent(RECENT_CUSTOMERS_KEY))
const recentProducts = ref<any[]>(readRecent(RECENT_PRODUCTS_KEY))

function pushRecent(target: typeof recentCustomers, key: string, item: any) {
  const id = String(item.id)
  if (!id) return
  const next = [item, ...target.value.filter(x => String(x.id) !== id)].slice(0, 8)
  target.value = next
  localStorage.setItem(key, JSON.stringify(next))
}

// ── 扫码 ──
const scanVisible = ref(false)
const manualBarcodeVisible = ref(false)
const manualBarcode = ref('')
const videoRef = ref<HTMLVideoElement | null>(null)
let mediaStream: MediaStream | null = null
let scanTimer: number | undefined

// ── 草稿 ──
let formReady = false
let saved = false
let draftTimer: number | undefined
let initialized = false
let lastCopyFrom = ''

const money = (v: any) => {
  const n = Number(v)
  return Number.isFinite(n)
    ? n.toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
    : '0.00'
}

const priceOf = (row: OrderRow) => Number(row.retailPrice || row.standardPrice || 0)
const lineAmount = (row: OrderRow) => Number(row.quantity || 0) * priceOf(row)
const totalQuantity = computed(() =>
  rows.value.reduce((sum, r) => sum + Number(r.quantity || 0), 0)
)
const totalAmount = computed(() => rows.value.reduce((sum, r) => sum + lineAmount(r), 0))

const nowLabel = (v: any) => (v === null || v === undefined || v === '' ? '—' : String(v))

function customerLabel(c: any) {
  const parts = [c.partnerCode, c.contactPhone || c.phone].filter(Boolean)
  return parts.length ? parts.join(' · ') : nowLabel(c.categoryName)
}

function productLabel(p: any) {
  const parts = [p.spec, p.unit].filter(Boolean).join(' · ')
  return `${parts || '—'}${parts ? ' · ' : ''}¥${money(p.retailPrice ?? p.standardPrice ?? 0)}`
}

function isShort(row: OrderRow) {
  return row.availableStock != null && Number(row.quantity || 0) > row.availableStock
}

function stockText(row: OrderRow) {
  if (row.availableStock == null) return '可用库存查询中…'
  return `可用库存 ${row.availableStock}${isShort(row) ? '（本单数量超可用）' : ''}`
}

/** 按当前发货仓库查该商品可用库存；无仓库/失败时不显示数字，避免误判为 0 */
async function refreshStock(row: OrderRow) {
  if (!warehouseId.value) {
    row.availableStock = null
    return
  }
  try {
    const res: any = await api.stock.detail(row.productId, warehouseId.value)
    const data = unwrap(res)
    row.availableStock = data ? Number(data.availableQuantity || 0) : 0
  } catch {
    row.availableStock = null
  }
}

async function refreshAllStock() {
  if (!warehouseId.value) {
    rows.value.forEach(row => {
      row.availableStock = null
    })
    return
  }
  await Promise.allSettled(rows.value.map(row => refreshStock(row)))
}

function openCustomer() {
  customerVisible.value = true
  resetCustomers()
}

function resetCustomers() {
  customerSeq += 1
  customerPageNum.value = 1
  customerFinished.value = false
  customerList.value = []
  void loadCustomers()
}

async function loadCustomers() {
  if (customerLoading.value) return
  const seq = customerSeq
  customerLoading.value = true
  try {
    const res: any = await api.mdCustomer.page({
      partnerType: 'customer',
      status: 'ENABLED',
      keyword: customerKeyword.value.trim() || undefined,
      pageNum: customerPageNum.value,
      pageSize: 20
    })
    if (seq !== customerSeq) return
    const records = pageRecords(res)
    customerList.value = customerPageNum.value === 1 ? records : [...customerList.value, ...records]
    customerFinished.value = customerList.value.length >= pageTotal(res)
    customerPageNum.value += 1
  } catch (e: any) {
    if (seq === customerSeq) {
      customerFinished.value = true
      showToast(e?.response?.data?.message || '客户加载失败')
    }
  } finally {
    if (seq === customerSeq) customerLoading.value = false
  }
}

function pickCustomer(c: any) {
  customerId.value = String(c.id)
  customerName.value = c.partnerName || ''
  receiverName.value = c.contactPerson || c.partnerShortName || ''
  receiverPhone.value = c.contactPhone || c.phone || ''
  shippingAddress.value = c.address || ''
  const limit = Number(c.creditLimit || 0)
  const available = Number(c.availableCredit ?? (limit - Number(c.currentDebt || 0)))
  creditHint.value = limit > 0 ? `额度 ¥${money(limit)} · 可用 ¥${money(available)}` : ''
  pushRecent(recentCustomers, RECENT_CUSTOMERS_KEY, c)
  customerVisible.value = false
}

function openProduct() {
  productVisible.value = true
  resetProducts()
}

function resetProducts() {
  productSeq += 1
  productPageNum.value = 1
  productFinished.value = false
  productList.value = []
  void loadProducts()
}

async function loadProducts() {
  if (productLoading.value) return
  const seq = productSeq
  productLoading.value = true
  try {
    const res: any = await api.product.page({
      status: 'ENABLED',
      keyword: productKeyword.value.trim() || undefined,
      pageNum: productPageNum.value,
      pageSize: 20
    })
    if (seq !== productSeq) return
    const records = pageRecords(res)
    productList.value = productPageNum.value === 1 ? records : [...productList.value, ...records]
    productFinished.value = productList.value.length >= pageTotal(res)
    productPageNum.value += 1
  } catch (e: any) {
    if (seq === productSeq) {
      productFinished.value = true
      showToast(e?.response?.data?.message || '商品加载失败')
    }
  } finally {
    if (seq === productSeq) productLoading.value = false
  }
}

function pickProduct(p: any, keepPickerOpen = false) {
  const id = String(p.id)
  const exists = rows.value.find(r => r.productId === id)
  if (exists) {
    exists.quantity = Number(exists.quantity || 0) + 1
    if (warehouseId.value) void refreshStock(exists)
  } else {
    const row: OrderRow = {
      productId: id,
      productName: p.productName || '',
      productCode: p.productCode || '',
      spec: p.spec || '',
      unit: p.unit || '',
      quantity: 1,
      retailPrice: Number(p.retailPrice || 0),
      standardPrice: Number(p.standardPrice || 0),
      taxRate: p.taxRate != null ? Number(p.taxRate) : null,
      imageUrl: p.imageUrl || '',
      barcode: p.barcode || '',
      model: p.model || '',
      origin: p.origin || '',
      brand: p.brand || '',
      availableStock: null
    }
    rows.value.push(row)
    if (warehouseId.value) void refreshStock(row)
  }
  pushRecent(recentProducts, RECENT_PRODUCTS_KEY, p)
  if (!keepPickerOpen) productVisible.value = false
}

function removeRow(idx: number) {
  rows.value.splice(idx, 1)
}

function openWarehouse() {
  warehouseVisible.value = true
  if (warehouses.value.length || warehouseLoading.value) return
  void loadWarehouses()
}

function normalizeWarehouses(list: any[]) {
  return list
    .map((w: any) => ({
      id: String(w.id ?? w.warehouseId ?? ''),
      name: w.warehouseName || w.name || '',
      code: w.warehouseCode || w.code || ''
    }))
    .filter(w => w.id)
}

async function loadWarehouses() {
  warehouseLoading.value = true
  try {
    // ERP 仓库档案是订单 warehouse_id 的真源；WMS 映射为空时再回退
    const res: any = await api.warehouse.list()
    warehouses.value = normalizeWarehouses(unwrap(res) || [])
  } catch {
    try {
      const res: any = await api.warehouse.listAll()
      warehouses.value = normalizeWarehouses(unwrap(res) || [])
    } catch (e: any) {
      showToast(e?.response?.data?.message || '仓库加载失败，可暂不选仓库保存')
    }
  } finally {
    warehouseLoading.value = false
  }
}

function pickWarehouse(w: any) {
  warehouseId.value = String(w.id)
  warehouseName.value = w.name || ''
  warehouseVisible.value = false
  void refreshAllStock()
}

function openDate() {
  dateValue.value = orderDate.value.split('-')
  dateVisible.value = true
}

function onDateConfirm(payload: any) {
  const values = Array.isArray(payload?.selectedValues) ? payload.selectedValues : dateValue.value
  orderDate.value = values.join('-')
  dateVisible.value = false
}

// ── 扫码 ──
function stopScan() {
  if (scanTimer) {
    window.clearInterval(scanTimer)
    scanTimer = undefined
  }
  mediaStream?.getTracks().forEach(track => track.stop())
  mediaStream = null
  if (videoRef.value) videoRef.value.srcObject = null
  scanVisible.value = false
}

async function openScanner() {
  const win = window as any
  if (!('BarcodeDetector' in win) || !navigator.mediaDevices?.getUserMedia) {
    manualBarcode.value = ''
    manualBarcodeVisible.value = true
    return
  }
  scanVisible.value = true
  try {
    mediaStream = await navigator.mediaDevices.getUserMedia({
      video: { facingMode: { ideal: 'environment' } }
    })
    await nextTick()
    if (videoRef.value) {
      videoRef.value.srcObject = mediaStream
      await videoRef.value.play()
    }
    let formats: string[] = []
    try {
      formats = await win.BarcodeDetector.getSupportedFormats()
    } catch {
      formats = []
    }
    const detector = new win.BarcodeDetector(formats.length ? { formats } : {})
    scanTimer = window.setInterval(async () => {
      const video = videoRef.value
      if (!video || video.readyState < 2) return
      try {
        const codes = await detector.detect(video)
        const raw = codes?.[0]?.rawValue
        if (raw) {
          stopScan()
          await searchByBarcode(String(raw))
        }
      } catch {
        // 单帧识别失败继续扫
      }
    }, 500)
  } catch {
    stopScan()
    manualBarcode.value = ''
    manualBarcodeVisible.value = true
  }
}

async function searchByBarcode(code: string) {
  const keyword = code.trim()
  if (!keyword) return
  try {
    const res: any = await api.product.page({
      status: 'ENABLED',
      keyword,
      pageNum: 1,
      pageSize: 20
    })
    const list = pageRecords(res)
    const hit = list.find((p: any) => String(p.barcode || '') === keyword) || list[0]
    if (!hit) {
      showToast('未找到条码对应的商品')
      return
    }
    pickProduct(hit, true)
    showToast(`已添加 ${hit.productName || ''}`)
  } catch (e: any) {
    showToast(e?.response?.data?.message || '条码查询失败')
  }
}

function submitManualBarcode() {
  const code = manualBarcode.value.trim()
  if (!code) {
    showToast('请输入条码')
    return
  }
  manualBarcodeVisible.value = false
  void searchByBarcode(code)
}

// ── 草稿自动保存/恢复 ──
function hasFormContent() {
  return !!(
    customerId.value ||
    rows.value.length ||
    remark.value.trim() ||
    receiverName.value.trim() ||
    shippingAddress.value.trim()
  )
}

function serializeDraft() {
  return {
    savedAt: Date.now(),
    customerId: customerId.value,
    customerName: customerName.value,
    creditHint: creditHint.value,
    warehouseId: warehouseId.value,
    warehouseName: warehouseName.value,
    orderDate: orderDate.value,
    remark: remark.value,
    receiverName: receiverName.value,
    receiverPhone: receiverPhone.value,
    shippingAddress: shippingAddress.value,
    rows: rows.value
  }
}

function scheduleDraftSave() {
  if (!formReady || saved) return
  if (draftTimer) window.clearTimeout(draftTimer)
  draftTimer = window.setTimeout(() => {
    if (hasFormContent()) localStorage.setItem(DRAFT_KEY, JSON.stringify(serializeDraft()))
  }, 600)
}

function clearDraft() {
  if (draftTimer) window.clearTimeout(draftTimer)
  draftTimer = undefined
  localStorage.removeItem(DRAFT_KEY)
}

function applyDraft(draft: any) {
  customerId.value = String(draft.customerId || '')
  customerName.value = draft.customerName || ''
  creditHint.value = draft.creditHint || ''
  warehouseId.value = String(draft.warehouseId || '')
  warehouseName.value = draft.warehouseName || ''
  orderDate.value = draft.orderDate || dayjs().format('YYYY-MM-DD')
  remark.value = draft.remark || ''
  receiverName.value = draft.receiverName || ''
  receiverPhone.value = draft.receiverPhone || ''
  shippingAddress.value = draft.shippingAddress || ''
  rows.value = (Array.isArray(draft.rows) ? draft.rows : []).map((row: any) => ({
    ...row,
    productId: String(row.productId || ''),
    quantity: Number(row.quantity || 0),
    retailPrice: Number(row.retailPrice || 0),
    standardPrice: Number(row.standardPrice || 0),
    availableStock: null
  }))
}

async function maybeRestoreDraft() {
  const raw = localStorage.getItem(DRAFT_KEY)
  if (!raw) return
  try {
    const draft = JSON.parse(raw)
    const expired = !draft?.savedAt || Date.now() - Number(draft.savedAt) > DRAFT_TTL
    if (expired || !draft.customerId && !(draft.rows || []).length && !draft.remark) {
      clearDraft()
      return
    }
    const ok = await showConfirmDialog({
      title: '恢复草稿',
      message: `发现 ${dayjs(Number(draft.savedAt)).format('MM-DD HH:mm')} 未提交的开单草稿，是否恢复？`,
      confirmButtonText: '恢复',
      cancelButtonText: '放弃'
    })
      .then(() => true)
      .catch(() => false)
    if (ok) applyDraft(draft)
    else clearDraft()
  } catch {
    clearDraft()
  }
}

function resetFormFields() {
  customerId.value = ''
  customerName.value = ''
  creditHint.value = ''
  warehouseId.value = ''
  warehouseName.value = ''
  orderDate.value = dayjs().format('YYYY-MM-DD')
  remark.value = ''
  receiverName.value = ''
  receiverPhone.value = ''
  shippingAddress.value = ''
  rows.value = []
}

async function confirmReset() {
  const ok = await showConfirmDialog({
    title: '清空开单',
    message: '清空当前已填内容并删除本机草稿？',
    confirmButtonText: '清空',
    cancelButtonText: '取消'
  })
    .then(() => true)
    .catch(() => false)
  if (!ok) return
  resetFormFields()
  clearDraft()
  showToast('已清空')
}

/** 再来一单：按原单填客户/仓库/收货/明细；价格由后端重新解析 */
async function loadCopyOrder(id: string) {
  try {
    const order: any = unwrap(await api.order.detail(id)) || {}
    customerId.value = String(order.customerId || '')
    customerName.value = order.customerName || ''
    warehouseId.value = order.warehouseId ? String(order.warehouseId) : ''
    warehouseName.value = order.warehouseName || ''
    receiverName.value = order.receiverName || ''
    receiverPhone.value = order.receiverPhone || ''
    shippingAddress.value = order.shippingAddress || ''
    remark.value = ''
    const items = Array.isArray(order.items) ? order.items : []
    rows.value = items
      .filter((it: any) => it.productId)
      .map((it: any) => ({
        productId: String(it.productId),
        productName: it.productName || '',
        productCode: it.productCode || it.itemCode || '',
        spec: it.specification || '',
        unit: it.unit || '',
        quantity: Number(it.quantity || 1),
        retailPrice: Number(it.unitPrice || 0),
        standardPrice: 0,
        taxRate: it.taxRate != null ? Number(it.taxRate) : null,
        imageUrl: it.image || '',
        barcode: it.barcode || '',
        model: it.model || '',
        origin: it.origin || '',
        brand: it.brand || '',
        availableStock: null
      }))
    showToast('已按原单填充，请确认后保存')
  } catch {
    showToast('原单加载失败，请重新开单')
  }
}

async function save(submitAfter = false) {
  if (!customerId.value) {
    showToast('请选择客户')
    return
  }
  const validRows = rows.value.filter(r => Number(r.quantity) > 0)
  if (!validRows.length) {
    showToast('请添加商品并填写数量')
    return
  }
  saving.value = true
  try {
    const res: any = await api.order.create({
      tenantId: userStore.tenantId || undefined,
      customerId: customerId.value,
      warehouseId: warehouseId.value || undefined,
      salesmanId: userStore.user?.id || undefined,
      salesmanName: userStore.user?.nickname || undefined,
      warehouseName: warehouseName.value || undefined,
      orderDate: orderDate.value,
      saleType: 1,
      receiverName: receiverName.value.trim() || undefined,
      receiverPhone: receiverPhone.value.trim() || undefined,
      shippingAddress: shippingAddress.value.trim() || undefined,
      remark: remark.value.trim() || undefined,
      items: validRows.map((row, index) => ({
        lineNo: index + 1,
        productId: row.productId,
        productCode: row.productCode,
        itemCode: row.productCode,
        productName: row.productName,
        image: row.imageUrl,
        barcode: row.barcode,
        specification: row.spec,
        model: row.model,
        origin: row.origin,
        brand: row.brand,
        unit: row.unit,
        quantity: Number(row.quantity),
        // 服务端 PricingService 会重新解析权威价；这里只是无价格档案时的兜底
        unitPrice: priceOf(row),
        taxRate: row.taxRate ?? undefined
      }))
    })
    const data = unwrap(res) || {}
    const newId = String(data.orderId || data.erpOrderId || '')
    saved = true
    clearDraft()

    let submitError = ''
    if (submitAfter && newId) {
      try {
        await api.order.submit(newId)
      } catch (e: any) {
        submitError = e?.response?.data?.message || e?.message || '提交审核失败'
      }
    }

    if (submitError) {
      showToast(`草稿已保存，但提交失败：${submitError}`)
    } else {
      showSuccessToast(submitAfter ? '已保存并提交审核' : '草稿已保存')
    }

    if (newId) {
      router.replace(`/order/${newId}`)
    } else {
      router.replace('/order')
    }
  } catch (e: any) {
    showToast(e?.response?.data?.message || e?.message || '保存失败')
  } finally {
    saving.value = false
  }
}

watch(
  [customerId, warehouseId, orderDate, remark, receiverName, receiverPhone, shippingAddress],
  scheduleDraftSave
)
watch(rows, scheduleDraftSave, { deep: true })

async function initPage() {
  if (canCreate.value) {
    const copyFrom = String(route.query.copyFrom || '')
    lastCopyFrom = copyFrom
    if (copyFrom) {
      await loadCopyOrder(copyFrom)
    } else {
      await maybeRestoreDraft()
    }
    await refreshAllStock()
  }
  formReady = true
}

// App.vue 对所有页面启用 keep-alive：这里处理「保存后再进来/换原单再来一单」的重置
onActivated(() => {
  const copyFrom = String(route.query.copyFrom || '')
  if (initialized && !saved && copyFrom === lastCopyFrom) return
  initialized = true
  if (saved || copyFrom !== lastCopyFrom) resetFormFields()
  saved = false
  formReady = false
  void initPage()
})

onBeforeUnmount(() => {
  stopScan()
  if (draftTimer) window.clearTimeout(draftTimer)
})
</script>

<style scoped lang="scss">
.page {
  min-height: 100vh;
  min-height: 100dvh;
  padding-bottom: calc(84px + env(safe-area-inset-bottom, 0px));
  background: var(--surface-sunken);
}

.nav-scan {
  margin-right: 12px;
  font-size: 20px;
  color: var(--text-1);
}

.item-list {
  padding: 4px 0;
}

.item {
  padding: 12px 16px;
  border-bottom: 1px solid var(--border-subtle);

  &:last-child {
    border-bottom: none;
  }
}

.item-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;

  .name {
    flex: 1;
    font-size: 14px;
    font-weight: 600;
    line-height: 1.4;
    color: var(--text-1);
  }

  .del {
    flex-shrink: 0;
    padding: 4px;
    font-size: 18px;
    color: var(--text-3);
  }
}

.item-meta {
  margin-top: 4px;
  font-size: 12px;
  color: var(--text-3);
}

.item-edit {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 10px;

  .price {
    font-size: 14px;
    font-weight: 600;
    color: var(--danger-500);
  }
}

.item-amount {
  margin-top: 8px;
  font-size: 12px;
  text-align: right;
  color: var(--text-2);
}

.item-stock {
  margin-top: 4px;
  font-size: 12px;
  text-align: right;
  color: var(--text-3);

  &.short {
    color: var(--danger-500);
  }
}

.add-item {
  padding: 10px 12px 14px;
}

.total-amount {
  font-weight: 700;
  color: var(--danger-500);
}

.footer {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: 20;
  display: flex;
  gap: 10px;
  padding: 10px 16px calc(10px + env(safe-area-inset-bottom, 0px));
  background: var(--surface);
  box-shadow: 0 -2px 12px rgba(15, 23, 42, 0.06);

  .foot-btn {
    flex: 1;
  }
}

.picker {
  display: flex;
  flex-direction: column;
  height: 100%;
}

.picker-title {
  margin: 18px 16px 6px;
  font-size: 17px;
  font-weight: 650;
  text-align: center;
  color: var(--text-1);
}

.picker-body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding-bottom: env(safe-area-inset-bottom, 0px);
}

.picker-loading {
  padding: 40px 0;
}

.picker-search {
  display: flex;
  align-items: center;
  gap: 8px;
  padding-right: 12px;

  :deep(.van-search) {
    flex: 1;
  }

  .scan-btn {
    flex-shrink: 0;
  }
}

.recent-title {
  padding: 10px 16px 4px;
  font-size: 12px;
  color: var(--text-3);
  background: var(--surface-sunken);
}

.scan-popup {
  background: transparent;
  box-shadow: none;
}

.scan-box {
  width: 78vw;
  max-width: 360px;
  padding: 16px;
  border-radius: var(--radius-lg);
  background: var(--surface);
}

.scan-title {
  margin-bottom: 10px;
  font-size: 16px;
  font-weight: 650;
  text-align: center;
  color: var(--text-1);
}

.scan-video {
  width: 100%;
  height: 240px;
  border-radius: var(--radius-md);
  background: #000;
  object-fit: cover;
}

.scan-hint {
  margin: 8px 0 12px;
  font-size: 12px;
  text-align: center;
  color: var(--text-3);
}

.manual-scan {
  padding: 20px 16px calc(20px + env(safe-area-inset-bottom, 0px));
}

.manual-actions {
  padding: 20px 8px 0;
}
</style>
