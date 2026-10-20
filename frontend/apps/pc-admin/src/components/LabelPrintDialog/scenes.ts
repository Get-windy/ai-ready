/**
 * 标签打印 —— 场景元数据与行数据映射。
 *
 * 这里只做「业务行 → 模板可引用字段」的**改名/补别名**，不造数据：
 * · 某个字段在真实接口里不存在时就不写入（模板引用它会得到空值）；
 * · 每个映射都先展开原始行（`...row`），再覆盖成标签场景约定的字段名，
 *   这样模板作者既能用规范字段（productName / barcode…），也能直接引用接口原字段。
 *
 * 字段来源（读页面/API 类型确认，不是猜的）：
 * · BARCODE          ProductBarcodeRow（api/erp/product.ts）
 * · BATCH_BARCODE    BatchNumber（api/erp/batch.ts）
 * · LOCATION_BARCODE ProductLocationRow（api/erp/product.ts）
 * · LOGISTICS        Shipment（views/erp/shipment/index.vue）
 * · COMBO_BARCODE    ProductKit（api/erp/mall.ts；后端 ProductKit 实体另有 barcode/imageUrl 字段）
 * · BOX              order/outbound item 上的 boxNo，以及销售物流包裹的 packageNo；
 *                    没有独立的「箱号档案」数据模型（缺口，见 LABEL_SCENE_META.BOX.tip）
 */

import type { PrintScene } from '@/api/printing'

/** 标签场景（DOC 是整页单据，不参与标签打印） */
export type LabelScene = Exclude<PrintScene, 'DOC'>

export interface LabelSceneMeta {
  /** 场景中文名 */
  label: string
  /** 一句话说明，弹窗顶部展示 */
  description: string
  /** 未显式传 title 时的默认标题 */
  defaultTitle: string
  /** 模板没有 paperWidth/paperHeight 时的兜底纸型（mm），与设计器标签预设同口径 */
  paper: { width: number; height: number }
  /** 模板可引用的常用字段（与 buildLabelData 的规范字段一致） */
  fields: string[]
  /** 数据模型缺口说明（有缺口时必须如实展示） */
  tip?: string
}

export const LABEL_SCENE_META: Record<LabelScene, LabelSceneMeta> = {
  BARCODE: {
    label: '商品条码',
    description: '商品单位条码标签：商品名称、货号、条码、单位、规格',
    defaultTitle: '商品条码标签',
    paper: { width: 60, height: 40 },
    fields: ['productName', 'productCode', 'barcode', 'unitName', 'spec'],
  },
  BATCH_BARCODE: {
    label: '批次条码',
    description: '批次标签：批次号、商品、数量、生产日期、到期日期',
    defaultTitle: '批次条码标签',
    paper: { width: 60, height: 40 },
    fields: ['batchNo', 'productName', 'quantity', 'productionDate', 'expiryDate'],
  },
  LOCATION_BARCODE: {
    label: '货位码',
    description: '货位标签：货位编码、仓库、库区/巷道（字段存在时）',
    defaultTitle: '货位码标签',
    paper: { width: 60, height: 30 },
    fields: ['locationCode', 'warehouseName', 'area', 'zone'],
    tip: '「商品货位设置」行只有货位编码/仓库；库区（area/zone）需接口返回同名字段才可打印。',
  },
  LOGISTICS: {
    label: '物流面单',
    description: '物流面单：物流单号、收件人、电话、地址、物流公司',
    defaultTitle: '物流面单',
    paper: { width: 100, height: 100 },
    fields: ['trackingNo', 'receiverName', 'receiverPhone', 'shippingAddress', 'logisticsCompany'],
    tip: '发货单列表未返回物流公司名称时，面单上的物流公司会留空（carrier 字段由「填写物流单号」写入）。',
  },
  COMBO_BARCODE: {
    label: '套餐条码',
    description: '套餐标签：套餐编码、套餐名称、套餐条码',
    defaultTitle: '套餐条码标签',
    paper: { width: 80, height: 50 },
    fields: ['kitCode', 'kitName', 'barcode'],
  },
  BOX: {
    label: '箱号',
    description: '箱号标签：箱号/包裹号、商品、数量',
    defaultTitle: '箱号标签',
    paper: { width: 100, height: 80 },
    fields: ['boxNo', 'productName', 'quantity'],
    tip:
      '当前没有独立的箱号/包装档案数据模型，也没有按箱查询的接口：'
      + '箱号只作为销售/出库明细上的 boxNo 字段、销售物流包裹上的 packageNo 存在。'
      + '本场景可配置模板，但需要业务页面先把「箱号 + 商品 + 数量」组装成行后再调用标签打印。',
  },
}

/** 空值判断（0 / false 是有效值，不能丢） */
function hasValue(value: unknown): boolean {
  return value !== undefined && value !== null && value !== ''
}

/** 只在有值时写入，避免用空串覆盖原始行里的同名字段 */
function put(target: Record<string, any>, key: string, value: unknown): void {
  if (hasValue(value)) target[key] = value
}

/** 取第一个有值的字段（别名收敛用） */
function pick(row: Record<string, any>, keys: string[]): unknown {
  for (const key of keys) {
    if (hasValue(row[key])) return row[key]
  }
  return undefined
}

/**
 * 把业务行映射成标签模板数据。
 *
 * 返回值 = 原始行 + 场景规范字段。份数/排版不在这里处理（由弹窗控制）。
 */
export function buildLabelData(scene: LabelScene, row: Record<string, any>): Record<string, any> {
  const source = row || {}
  const data: Record<string, any> = { ...source }

  switch (scene) {
    case 'BARCODE': {
      put(data, 'productName', pick(source, ['productName', 'name']))
      put(data, 'productCode', pick(source, ['productCode', 'code']))
      put(data, 'barcode', pick(source, ['barcode', 'barCode']))
      put(data, 'unitName', pick(source, ['unitName', 'unit', 'baseUnitName']))
      put(data, 'spec', pick(source, ['spec', 'specification', 'productSpec']))
      put(data, 'conversionRelation', source.conversionRelation)
      put(data, 'imageUrl', source.imageUrl)
      break
    }

    case 'BATCH_BARCODE': {
      put(data, 'batchNo', pick(source, ['batchNo', 'batchCode', 'lotNo']))
      put(data, 'productName', pick(source, ['productName', 'name']))
      put(data, 'productCode', pick(source, ['productCode', 'code']))
      // 标签上的「数量」默认取批次总量；可用数量另给字段，模板需要时自己选
      put(data, 'quantity', pick(source, ['totalQuantity', 'availableQuantity', 'quantity']))
      put(data, 'totalQuantity', source.totalQuantity)
      put(data, 'availableQuantity', source.availableQuantity)
      put(data, 'expiryDate', pick(source, ['expirationDate', 'expiryDate', 'expireDate']))
      put(data, 'productionDate', pick(source, ['productionDate', 'produceDate']))
      put(data, 'unitName', pick(source, ['unit', 'unitName']))
      put(data, 'spec', pick(source, ['specification', 'spec', 'productSpec']))
      put(data, 'warehouseName', source.warehouseName)
      put(data, 'batchStatus', source.batchStatus)
      put(data, 'sourceRefNo', source.sourceRefNo)
      break
    }

    case 'LOCATION_BARCODE': {
      put(data, 'locationCode', pick(source, ['locationCode', 'locationNo', 'code']))
      put(data, 'locationName', source.locationName)
      put(data, 'warehouseName', pick(source, ['warehouseName', 'warehouse']))
      // 真实接口没有 area/zone 时不写入（模板留空，不伪造）
      put(data, 'area', pick(source, ['area', 'areaName']))
      put(data, 'zone', pick(source, ['zone', 'zoneName']))
      put(data, 'path', source.path)
      put(data, 'productName', source.productName)
      put(data, 'productCode', source.productCode)
      put(data, 'spec', pick(source, ['spec', 'specification']))
      put(data, 'unitName', pick(source, ['unit', 'unitName']))
      put(data, 'barcode', source.barcode)
      break
    }

    case 'LOGISTICS': {
      put(data, 'trackingNo', pick(source, ['trackingNo', 'waybillNo', 'logisticsNo']))
      put(data, 'receiverName', pick(source, ['receiverName', 'consignee', 'contactName']))
      put(data, 'receiverPhone', pick(source, ['receiverPhone', 'consigneePhone', 'contactPhone']))
      put(data, 'shippingAddress', pick(source, ['shippingAddress', 'address', 'receiverAddress']))
      put(data, 'logisticsCompany', pick(source, ['carrierName', 'carrier', 'logisticsCompany', 'logisticsName']))
      put(data, 'shipmentNo', pick(source, ['shipmentNo', 'outboundNo']))
      put(data, 'orderNo', source.orderNo)
      put(data, 'customerName', source.customerName)
      put(data, 'warehouseName', source.warehouseName)
      put(data, 'totalAmount', source.totalAmount)
      break
    }

    case 'COMBO_BARCODE': {
      put(data, 'kitCode', pick(source, ['kitCode', 'comboCode', 'code']))
      put(data, 'kitName', pick(source, ['kitName', 'comboName', 'name']))
      // 后端 ProductKit 实体有 barcode 字段；类型未声明时用 any 读取，读到才写入
      put(data, 'barcode', pick(source, ['barcode', 'barCode']))
      put(data, 'productCode', source.productCode)
      put(data, 'productName', source.productName)
      put(data, 'unitName', pick(source, ['productUnit', 'unit', 'unitName']))
      put(data, 'kitPrice', source.kitPrice)
      put(data, 'kitType', source.kitType)
      break
    }

    case 'BOX': {
      put(data, 'boxNo', pick(source, ['boxNo', 'cartonNo', 'packageNo']))
      put(data, 'packageNo', source.packageNo)
      put(data, 'productName', source.productName)
      put(data, 'productCode', source.productCode)
      put(data, 'quantity', pick(source, ['quantity', 'qty']))
      put(data, 'spec', pick(source, ['spec', 'specification']))
      break
    }

    default:
      break
  }

  return data
}

/** 取一行数据的「单据号/主标识」，远程打印任务留痕用；取不到就留空，不阻断 */
export function resolveLabelDocumentNo(scene: LabelScene, row: Record<string, any> | undefined): string {
  if (!row) return ''
  const candidates: Record<LabelScene, string[]> = {
    BARCODE: ['barcode', 'productCode'],
    BATCH_BARCODE: ['batchNo'],
    LOCATION_BARCODE: ['locationCode'],
    LOGISTICS: ['trackingNo', 'shipmentNo'],
    COMBO_BARCODE: ['kitCode', 'barcode'],
    BOX: ['boxNo', 'packageNo'],
  }
  const value = pick(row, candidates[scene] || [])
  return hasValue(value) ? String(value) : ''
}
