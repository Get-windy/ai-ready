/**
 * 通用下拉选项 API
 * 统一管理所有业务字典/下拉选项的加载
 */
import request from '@/utils/request'

export interface OptionItem {
  id: number
  name: string
  code?: string
  unit?: string
  purchasePrice?: number
  salePrice?: number
  [key: string]: any
}

export interface DictOption {
  dictCode: string
  dictName: string
  items: { value: string; label: string }[]
}

/**
 * 往来单位（biz_party）VO → 下拉项
 *
 * 除 id / 名称 / 编码外，把各单据表单 `onFieldChange` 要回填的字段一并带出
 * （客户级别、电话、地址、开户行、税号、联系人…）。
 * 只给 id+name 时「选了客户，客户级别/电话/地址永远是空的」。
 */
function mapPartyOption(p: any): OptionItem {
  return {
    id: p.id,
    name: p.partnerName || p.partyName || '',
    code: p.partnerCode || p.partyCode || '',
    level: p.gradeName || p.partyLevel || '',        // 客户级别（biz_party.party_level 存等级名）
    phone: p.phone || '',
    address: p.address || '',
    contactName: p.contactPerson || '',
    contactPhone: p.contactPhone || p.phone || '',
    contactAddress: p.address || '',
    bankName: p.bankName || '',
    bankAccount: p.bankAccount || '',
    taxNo: p.taxNumber || '',
    remark: p.remark || '',
    currentDebt: p.currentDebt ?? 0,
    creditLimit: p.creditLimit ?? 0,
  }
}

/**
 * 往来单位分页取全。
 *
 * ⚠️ 不能只取「最新 N 条」：单据详情里的 `customerId` 必须在选项里能找到匹配项，
 *    否则 `<a-select>` 会退化成直接显示那串雪花 ID（用户看到的就是「客户是一串数字」）。
 *    分页取全后，任一条被引用的档案都能解析出名称。
 */
async function fetchAllParties(partnerType: 'customer' | 'supplier'): Promise<OptionItem[]> {
  const PAGE_SIZE = 500
  const MAX_PAGES = 40        // 防御性上限（2 万条），正常租户远达不到
  const params = (pageNum: number) => ({ partnerType, status: 'ENABLED', pageNum, pageSize: PAGE_SIZE })
  const pageOf = (res: any): any[] => res?.records || res?.data?.records || []

  const first = await request.get('/erp/md/customer/page', params(1))
  const out: OptionItem[] = pageOf(first).map(mapPartyOption)
  const total = Number(first?.total ?? first?.data?.total ?? 0)
  const pages = Math.min(Math.ceil(total / PAGE_SIZE), MAX_PAGES)
  if (pages <= 1) return out

  const rest = await Promise.all(
    Array.from({ length: pages - 1 }, (_, i) =>
      request.get('/erp/md/customer/page', params(i + 2))
        .then((res: any) => pageOf(res).map(mapPartyOption))
        .catch(() => [] as OptionItem[]),
    ),
  )
  return out.concat(...rest)
}

/** 商品 VO → 下拉项（商品编码/名称 + 成本/品牌/产地/型号/图片/重量/体积/保质期等） */
function mapProductOption(p: any): OptionItem {
  return {
    id: p.id,
    name: p.productName || p.name || '',
    code: p.productCode || p.code || '',
    barcode: p.barcode || '',
    unit: p.unit || '',
    specification: p.spec || p.specification || '',
    model: p.model || '',
    origin: p.origin || '',
    brand: p.brand || '',
    image: p.imageUrl || '',
    costPrice: p.costPrice ?? p.purchasePrice ?? 0,
    purchasePrice: p.costPrice || p.purchasePrice || 0,
    salePrice: p.wholesalePrice || p.standardPrice || p.salePrice || 0,
    wholesalePrice: p.wholesalePrice || 0,
    retailPrice: p.retailPrice || 0,
    weight: p.weight ?? 0,
    volume: p.volume ?? 0,
    shelfLifeDays: p.shelfLifeDays ?? 0,
    shelfLife: p.shelfLifeDays ? `${p.shelfLifeDays}天` : '',
  }
}

/**
 * 商品分页取全。
 *
 * ⚠️ 与往来单位同一个坑：只取前 N 条时，明细里引用的商品不在池内，
 *    `<a-select>` 找不到匹配项就会直接显示那串雪花 ID（用户看到「商品名称是一串数字」）。
 *    取全后任一条被引用的商品都能解析出名称，同时下拉输入关键字也能筛到全部商品。
 */
async function fetchAllProducts(): Promise<OptionItem[]> {
  const PAGE_SIZE = 500
  const MAX_PAGES = 40        // 防御性上限（2 万条），正常租户远达不到
  const params = (pageNum: number) => ({ pageNum, pageSize: PAGE_SIZE })
  const pageOf = (res: any): any[] => res?.records || res?.data?.records || []

  const first = await request.get('/erp/product/page', { params: params(1) })
  const out: OptionItem[] = pageOf(first).map(mapProductOption)
  const total = Number(first?.total ?? first?.data?.total ?? 0)
  const pages = Math.min(Math.ceil(total / PAGE_SIZE), MAX_PAGES)
  if (pages <= 1) return out

  const rest = await Promise.all(
    Array.from({ length: pages - 1 }, (_, i) =>
      request.get('/erp/product/page', { params: params(i + 2) })
        .then((res: any) => pageOf(res).map(mapProductOption))
        .catch(() => [] as OptionItem[]),
    ),
  )
  return out.concat(...rest)
}

export const optionsApi = {
  /**
   * 获取供应商下拉列表
   * 数据源＝往来单位（biz_party, partyType=supplier），与「资料 → 供应商」档案页同一口径。
   * 旧实现走 `/supplier/list`（供应商门户模块）返回恒为空，导致采购订单等页面供应商下拉无数据。
   */
  getSuppliers(): Promise<OptionItem[]> {
    return fetchAllParties('supplier')
  },

  /** 获取产品下拉列表（分页取全，理由同往来单位：漏条会让明细里的商品回显成雪花 ID） */
  getProducts(): Promise<OptionItem[]> {
    return fetchAllProducts()
  },

  /** 获取用户下拉列表（采购员/销售员等） */
  getUsers(role?: string): Promise<OptionItem[]> {
    return request.get('/user/list', { role })
  },

  /**
   * 获取客户下拉列表（来源：ERP往来单位 biz_party，仅 partyType=customer）。
   * 必须带 partnerType —— 不带时该接口会按 create_time 倒序返回「所有类型」的前 N 条，
   * 同步进来的供应商/物流晚于客户落库，会把客户整批挤出（下拉里只剩物流和供应商）。
   */
  getCustomers(): Promise<OptionItem[]> {
    return fetchAllParties('customer')
  },

  /** 获取字典选项（如付款方式、币种等） */
  getDict(dictCode: string): Promise<DictOption> {
    return request.get(`/dict/${dictCode}`)
  },

  /** 获取仓库下拉列表 */
  getWarehouses(): Promise<OptionItem[]> {
    return request.get('/wms/warehouse/list-all')
  },

  /** 获取部门下拉列表 */
  getDepartments(): Promise<OptionItem[]> {
    return request.get('/department/list').then((res: any) => {
      const list = res?.data || res || []
      return list.map((d: any) => ({
        id: d.id,
        name: d.departmentName || d.name || '',
        code: d.departmentCode || d.code || '',
      }))
    })
  },

  /** 获取财务账户下拉列表（订金账户等） */
  getAccounts(): Promise<OptionItem[]> {
    return request.get('/erp/finance/account/list').then((res: any) => {
      const list = res?.data || res || []
      return list.map((a: any) => ({
        id: a.id,
        name: a.accountName || a.name || '',
        code: a.bankAccount || a.code || '',
      }))
    })
  },

  /** 批量获取字典选项 */
  getDicts(dictCodes: string[]): Promise<DictOption[]> {
    return request.post('/dict/batch', { dictCodes })
  }
}

export default optionsApi
