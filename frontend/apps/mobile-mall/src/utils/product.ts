/**
 * 商品字段映射（统一入口）。
 *
 * 后端真实字段：`id(视图主键) / productId(商品编码) / productName / salePrice /
 * marketPrice / imageUrl / stockQuantity`。页面与商品卡历史上读的是
 * `name / price / originalPrice / image`，各处自己写 `||` 兜底迟早漏。
 *
 * 这里统一映射成组件消费的形状：
 * `{ id, productId, name: productName, price: salePrice, originalPrice: marketPrice, image: imageUrl }`
 * `id` 保留视图主键用于详情路由；`productId` 是加购/下单必须用的商品编码。
 */

export interface CardProduct {
  id: string | number
  productId: string
  name: string
  price: number | null
  originalPrice: number | null
  image: string
  stock?: number
  salesCount?: number
  spec?: string
  categoryTag?: string
  minOrderQty?: number
  sellingPoint?: string
}

function numOrNull(v: unknown): number | null {
  if (v === null || v === undefined || v === '') return null
  const n = Number(v)
  return Number.isFinite(n) ? n : null
}

function numOrUndefined(v: unknown): number | undefined {
  const n = numOrNull(v)
  return n === null ? undefined : n
}

export function mapProduct(raw: any): CardProduct {
  return {
    id: raw?.id ?? raw?.productId ?? '',
    productId: String(raw?.productId ?? ''),
    name: raw?.productName ?? raw?.name ?? '',
    price: numOrNull(raw?.salePrice ?? raw?.price),
    originalPrice: numOrNull(raw?.marketPrice ?? raw?.originalPrice),
    image: raw?.imageUrl ?? raw?.image ?? '',
    stock: numOrUndefined(raw?.stockQuantity ?? raw?.stock),
    salesCount: numOrUndefined(raw?.salesCount ?? raw?.sales),
    spec: raw?.specification ?? raw?.spec,
    categoryTag: raw?.industryCategory || raw?.categoryName,
    minOrderQty: numOrUndefined(raw?.minOrderQuantity),
    sellingPoint: raw?.description
  }
}

/** 分页响应归一：后端是 PageResult({ records, total, page, size }) */
export function pageRecords(payload: any): any[] {
  const body = payload?.data ?? payload
  if (Array.isArray(body)) return body
  return Array.isArray(body?.records) ? body.records : []
}

export default mapProduct
