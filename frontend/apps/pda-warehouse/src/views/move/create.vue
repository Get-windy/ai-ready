<script setup lang="ts">
/**
 * 创建移库（PDA）。
 *
 * <p>后端 `POST /api/v1/warehouse/move` 支持「单头 + 明细」一次提交：
 * 货位编码由后端换算成货位 ID，这里只需要选源/目标货位、商品与数量。</p>
 */
import { ref, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import {
  NavBar, Field, Button, Cell, Stepper, Picker, Popup, Dialog,
  showLoadingToast, closeToast, showToast
} from 'vant'
import { api } from '@/api'

interface LocationOption {
  id: number
  warehouseId: number
  warehouseName?: string
  locationCode: string
  locationName?: string
}

interface InventoryRow {
  productId: number
  productCode: string
  productName: string
  productSpec?: string
  productUnit?: string
  batchNo?: string
  quantity?: number
  availableQuantity?: number
  locationId?: number
  locationCode?: string
}

const router = useRouter()

const locations = ref<LocationOption[]>([])
const products = ref<InventoryRow[]>([])

const fromLocation = ref<LocationOption | null>(null)
const toLocation = ref<LocationOption | null>(null)
const product = ref<InventoryRow | null>(null)
const quantity = ref(1)
const remark = ref('')
const submitting = ref(false)

const showFromPicker = ref(false)
const showToPicker = ref(false)
const showProductPicker = ref(false)

const locationColumns = computed(() =>
  locations.value.map((l) => ({
    text: `${l.locationCode}${l.warehouseName ? `（${l.warehouseName}）` : ''}`,
    value: l.id
  }))
)

const productColumns = computed(() =>
  products.value.map((p, index) => ({
    text: `${p.productName}（${p.productCode}${p.batchNo ? ` / ${p.batchNo}` : ''}）`,
    value: index
  }))
)

const available = computed(() => {
  const p = product.value
  if (!p) return 0
  return Number(p.availableQuantity ?? p.quantity ?? 0)
})

onMounted(async () => {
  showLoadingToast({ message: '加载库位...', forbidClick: true })
  try {
    const res: any = await api.location.getList()
    locations.value = Array.isArray(res) ? res : (res?.records || [])
  } catch (err: any) {
    console.error('[移库] 加载库位失败', err)
    showToast(err?.message || '加载库位失败')
  } finally {
    closeToast()
  }
})

const loadProducts = async (location: LocationOption) => {
  products.value = []
  product.value = null
  if (!location?.locationCode) return
  showLoadingToast({ message: '加载库位商品...', forbidClick: true })
  try {
    const res: any = await api.location.getProducts(location.locationCode)
    const rows: InventoryRow[] = Array.isArray(res) ? res : (res?.records || [])
    // 同一个商品可能多批次，按批次保留
    products.value = rows.filter((r) => r.productId && Number(r.availableQuantity ?? r.quantity ?? 0) > 0)
    if (products.value.length === 0) {
      showToast('该货位暂无可移库商品')
    }
  } catch (err: any) {
    console.error('[移库] 加载商品失败', err)
    showToast(err?.message || '加载商品失败')
  } finally {
    closeToast()
  }
}

const onFromConfirm = ({ selectedOptions }: any) => {
  const id = Number(selectedOptions[0]?.value)
  fromLocation.value = locations.value.find((l) => l.id === id) || null
  showFromPicker.value = false
  if (fromLocation.value) {
    loadProducts(fromLocation.value)
  }
}

const onToConfirm = ({ selectedOptions }: any) => {
  const id = Number(selectedOptions[0]?.value)
  toLocation.value = locations.value.find((l) => l.id === id) || null
  showToPicker.value = false
}

const onProductConfirm = ({ selectedOptions }: any) => {
  const index = Number(selectedOptions[0]?.value)
  product.value = products.value[index] || null
  showProductPicker.value = false
  quantity.value = 1
}

const handleSubmit = async () => {
  if (!fromLocation.value) {
    Dialog.alert({ message: '请选择源货位' })
    return
  }
  if (!toLocation.value) {
    Dialog.alert({ message: '请选择目标货位' })
    return
  }
  if (fromLocation.value.id === toLocation.value.id) {
    Dialog.alert({ message: '源货位与目标货位不能相同' })
    return
  }
  if (fromLocation.value.warehouseId !== toLocation.value.warehouseId) {
    Dialog.alert({ message: '源货位与目标货位必须属于同一仓库' })
    return
  }
  if (!product.value) {
    Dialog.alert({ message: '请选择移库商品' })
    return
  }
  if (!quantity.value || quantity.value <= 0) {
    Dialog.alert({ message: '移库数量必须大于 0' })
    return
  }
  if (quantity.value > available.value) {
    Dialog.alert({ message: `移库数量不能超过可用库存 ${available.value}` })
    return
  }

  submitting.value = true
  showLoadingToast({ message: '提交中...', forbidClick: true })
  try {
    await api.move.create({
      task: {
        warehouseId: fromLocation.value.warehouseId,
        warehouseName: fromLocation.value.warehouseName || '',
        fromLocationCode: fromLocation.value.locationCode,
        toLocationCode: toLocation.value.locationCode,
        remark: remark.value
      },
      items: [
        {
          productId: product.value.productId,
          productCode: product.value.productCode,
          productName: product.value.productName,
          productSpec: product.value.productSpec,
          productUnit: product.value.productUnit,
          batchNo: product.value.batchNo,
          quantity: quantity.value,
          fromLocationId: fromLocation.value.id,
          fromLocationCode: fromLocation.value.locationCode,
          toLocationId: toLocation.value.id,
          toLocationCode: toLocation.value.locationCode
        }
      ]
    })
    showToast('移库任务已创建')
    router.push('/move')
  } catch (err: any) {
    console.error('[移库] 创建失败', err)
    showToast(err?.message || '创建移库任务失败')
  } finally {
    submitting.value = false
    closeToast()
  }
}
</script>

<template>
  <div class="move-create-page">
    <NavBar title="创建移库" left-arrow @click-left="router.back()" />

    <div class="form-container">
      <Cell
        title="源货位"
        :value="fromLocation?.locationCode || '请选择'"
        is-link
        @click="showFromPicker = true"
      />
      <Cell
        title="目标货位"
        :value="toLocation?.locationCode || '请选择'"
        is-link
        @click="showToPicker = true"
      />
      <Cell
        title="商品"
        :value="product ? product.productName : (fromLocation ? '请选择' : '请先选择源货位')"
        is-link
        :clickable="!!fromLocation"
        @click="fromLocation && (showProductPicker = true)"
      />
      <Cell v-if="product" title="商品编码" :value="product.productCode" />
      <Cell v-if="product?.batchNo" title="批次" :value="product.batchNo" />
      <Cell v-if="product" title="可用库存" :value="String(available)" />

      <div class="quantity-row">
        <span class="label">移库数量</span>
        <Stepper v-model="quantity" :min="1" :max="available || 1" />
      </div>

      <Field
        v-model="remark"
        label="备注"
        placeholder="请输入备注（可选）"
        type="textarea"
        rows="2"
      />

      <div class="submit-btn">
        <Button
          type="primary"
          size="large"
          :loading="submitting"
          @click="handleSubmit"
        >
          提交移库
        </Button>
      </div>
    </div>

    <Popup v-model:show="showFromPicker" position="bottom" round>
      <Picker
        :columns="locationColumns"
        title="选择源货位"
        @confirm="onFromConfirm"
        @cancel="showFromPicker = false"
      />
    </Popup>

    <Popup v-model:show="showToPicker" position="bottom" round>
      <Picker
        :columns="locationColumns"
        title="选择目标货位"
        @confirm="onToConfirm"
        @cancel="showToPicker = false"
      />
    </Popup>

    <Popup v-model:show="showProductPicker" position="bottom" round>
      <Picker
        :columns="productColumns"
        title="选择商品"
        @confirm="onProductConfirm"
        @cancel="showProductPicker = false"
      />
    </Popup>
  </div>
</template>

<style lang="scss" scoped>
.move-create-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
}

.form-container {
  padding: 12px 0 24px;
  background: var(--surface);
}

.quantity-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 16px;
  border-top: 1px solid var(--border-subtle);

  .label {
    font-size: 14px;
    color: var(--text-1);
  }
}

.submit-btn {
  padding: 24px 16px 0;
}
</style>
