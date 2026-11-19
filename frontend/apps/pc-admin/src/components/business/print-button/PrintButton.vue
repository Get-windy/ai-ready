<template>
  <a-tooltip :title="tooltip">
    <a-button
      :type="buttonType"
      :size="buttonSize"
      :loading="printing"
      :disabled="disabled || printing"
      @click="handlePrint"
    >
      <template #icon>
        <PrinterOutlined />
      </template>
      {{ buttonText }}
    </a-button>
  </a-tooltip>

  <!--
    系统级打印入口：业务页面统一用本组件，点开即是完整的模板选择 / 预览 / 份数 /
    本地与远程打印弹窗。页面不再各自实现打印流程，也不各写一套模板选择 UI。
    弹窗首次点击才挂载：列表里每行一个打印按钮时，避免成百上千个空 Modal 实例。
  -->
  <PrintDialog
    v-if="dialogMounted"
    ref="dialogRef"
    :page-code="resolvedPageCode"
    :document-id="businessId"
    :print-data="printPayload"
    :document-type="documentType"
    @print-success="onPrintSuccess"
  />
</template>

<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import { message } from 'ant-design-vue'
import { PrinterOutlined } from '@ant-design/icons-vue'
import { useRoute } from 'vue-router'
import { printingApi } from '@/api/printing'
import PrintDialog from '@/components/PrintDialog/index.vue'

interface Props {
  /** 打印链 ID（仅当页面没有 pageCode/单据信息时，作为兼容快路径直接提交） */
  chainId?: number
  /** 页面编码，用于查找打印模板；不传时从当前路由推断 */
  pageCode?: string
  /** 业务记录 ID（走后端装配数据的系统级路径） */
  businessId?: number | string
  /** 业务类型（仅用于远程打印任务留痕） */
  businessType?: string
  /** 模板类型（兼容旧 prop，仅参与文档类型推断） */
  templateType?: string
  /** 业务数据对象（优先级高于 businessId，避免额外请求） */
  record?: Record<string, any>
  /** 按钮文字 */
  buttonText?: string
  /** 按钮大小 */
  buttonSize?: 'small' | 'middle' | 'large'
  /** 按钮类型 */
  buttonType?: 'primary' | 'default' | 'link'
  /** 是否禁用 */
  disabled?: boolean
  /** 悬浮提示 */
  tooltip?: string
}

const props = withDefaults(defineProps<Props>(), {
  buttonText: '打印',
  buttonSize: 'middle',
  buttonType: 'primary',
  disabled: false,
  tooltip: '打印（按住 Shift 点击可重新选择模板）',
})

const emit = defineEmits<{
  'print-success': [result: any]
  'print-error': [error: Error]
}>()

const route = useRoute()
const printing = ref(false)
const dialogMounted = ref(false)
const dialogRef = ref<InstanceType<typeof PrintDialog> | null>(null)

/**
 * 页面编码：优先显式传入；否则用**完整路由路径**去掉动态 ID 段 ——
 * 内置模板的 pageCodes 就是这种形态（`erp/sale`、`finance/receipt-doc`、`fixed-asset/asset`）。
 * 例：`/erp/sale/123` → `erp/sale`。
 */
const resolvedPageCode = computed(() => {
  if (props.pageCode) return props.pageCode
  return route.path
    .replace(/^\/+/, '')
    .replace(/\/+$/, '')
    .replace(/\/\d+/g, '')
    .replace(/\/:[^/]+/g, '')
})

/** 打印数据：页面给了 record 就随弹窗一起带去；只给 businessId 时由后端装配 */
const printPayload = computed<Record<string, any>>(() => {
  if (props.record && typeof props.record === 'object') return props.record
  return {}
})

const documentType = computed(() => {
  if (props.businessType) return props.businessType
  if (!props.templateType) return ''
  const map: Record<string, string> = {
    order: 'ORDER',
    invoice: 'INVOICE',
    inbound: 'INBOUND',
    inquiry: 'INQUIRY',
    stock: 'STOCK',
    customer: 'CUSTOMER',
  }
  return map[props.templateType] || props.templateType.toUpperCase()
})

function onPrintSuccess() {
  emit('print-success', null)
}

/** 只有「单独给 chainId」的旧调用方保留直接提交；其余一律进入统一打印弹窗 */
async function handlePrint(event?: MouseEvent) {
  const hasDocumentContext = !!(props.pageCode || props.businessId || props.record)
  if (props.chainId && !hasDocumentContext) {
    await executeChainDirectly()
    return
  }
  if (!dialogMounted.value) {
    dialogMounted.value = true
    await nextTick()
  }
  dialogRef.value?.open({ forceDialog: event?.shiftKey === true })
}

/** 旧快路径：直接提交打印链（无模板选择，保留给只配了链的调用方） */
async function executeChainDirectly() {
  if (printing.value || !props.chainId) return
  printing.value = true
  try {
    const businessData = props.record || {}
    const result = await printingApi.executeChain({
      chainId: props.chainId,
      dataJson: JSON.stringify(businessData),
      pageCode: resolvedPageCode.value,
      documentType: documentType.value || undefined,
      documentId: props.businessId ? Number(props.businessId) : undefined,
      documentNo: getDocumentNo(businessData) || undefined,
    })
    message.success('打印任务已提交')
    emit('print-success', result)
  } catch (err: any) {
    const error = err instanceof Error ? err : new Error(err?.message || '打印失败')
    message.error(error.message)
    emit('print-error', error)
  } finally {
    printing.value = false
  }
}

function getDocumentNo(record: Record<string, any>): string {
  const keys = [
    'orderNo', 'invoiceNo', 'inboundNo', 'outboundNo', 'stocktakeNo', 'returnNo',
    'documentNo', 'applicationNo', 'reimbursementNo', 'paymentNo', 'voucherNo',
    'contractNo', 'assetCode', 'disposalNo', 'transferNo', 'quotationNo', 'shipmentNo',
  ]
  for (const key of keys) {
    if (record[key]) return String(record[key])
  }
  return ''
}

defineExpose({
  /** 供业务页面编程式打开统一打印弹窗 */
  open: async (options?: { forceDialog?: boolean }) => {
    if (!dialogMounted.value) {
      dialogMounted.value = true
      await nextTick()
    }
    dialogRef.value?.open(options)
  },
})
</script>
