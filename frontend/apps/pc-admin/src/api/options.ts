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
export function mapPartyOption(p: any): OptionItem {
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
 * 往来单位下拉候选（**只取首屏一页**）。
 *
 * 选项池的用途仅剩两个：① 在输入框里本地筛选；② 选中后带出等级/电话/地址等字段。
 * **回显不再依赖它** —— 显示层会按 `xxxId → xxxName`（或字段声明的 nameKey）从单据数据里取名称，
 * 所以池里没有该条也不会退化成雪花 ID。
 *
 * 为什么不做分页取全：客户 3k+ / 供应商 / 商品 3k+ 全量拉取约 11MB、14 个并发请求，
 * 实测会把 dev proxy 堵住 —— 同时打开的「往来单位选择」弹窗请求要等 38 秒才回来。
 */
function fetchParties(partnerType: 'customer' | 'supplier', pageSize = 500): Promise<OptionItem[]> {
  return request.get('/erp/md/customer/page', { params: { partnerType, status: 'ENABLED', pageNum: 1, pageSize } })
    .then((res: any) => (res?.records || res?.data?.records || []).map(mapPartyOption))
}

/**
 * 往来单位下拉候选（**不区分客户/供应商**，全部类型）。
 * 供「其他出库单」等只需要一个通用「往来单位」选择的页面使用；
 * 不传 partnerType 时后端按创建时间倒序返回各类型往来单位。
 */
function fetchAllParties(pageSize = 500): Promise<OptionItem[]> {
  return request.get('/erp/md/customer/page', { params: { status: 'ENABLED', pageNum: 1, pageSize } })
    .then((res: any) => (res?.records || res?.data?.records || []).map(mapPartyOption))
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
    taste: p.taste || '',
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
 * 商品下拉候选（**只取首屏一页**，理由同 fetchParties）。
 * 明细单元格显示的是记录自带的 `productName`，选商品走「商品选择」弹窗（服务端分页搜索），
 * 所以这里不需要把 3000+ 商品全量拉进池。
 */
// 首屏候选只取 100 条：商品选择走服务端分页搜索，候选池不需要全量。
// 500 条时后端要为 500 行做库存汇总 / 等级价 / 单位 / 图片文件校验，实测 4s+。
let productsCache: Promise<OptionItem[]> | null = null

function fetchProducts(pageSize = 100): Promise<OptionItem[]> {
  if (!productsCache) {
    productsCache = request.get('/erp/product/page', { params: { pageNum: 1, pageSize } })
      .then((res: any) => (res?.records || res?.data?.records || []).map(mapProductOption))
      .catch((e) => {
        // 失败不缓存，下次进入页面还能重试
        productsCache = null
        throw e
      })
  }
  return productsCache
}

export const optionsApi = {
  /**
   * 获取供应商下拉列表
   * 数据源＝往来单位（biz_party, partyType=supplier），与「资料 → 供应商」档案页同一口径。
   * 旧实现走 `/supplier/list`（供应商门户模块）返回恒为空，导致采购订单等页面供应商下拉无数据。
   */
  getSuppliers(): Promise<OptionItem[]> {
    return fetchParties('supplier')
  },

  /** 获取产品下拉列表（首屏候选，回显不依赖它：明细显示记录自带的 productName） */
  getProducts(): Promise<OptionItem[]> {
    return fetchProducts()
  },

  /** 获取用户下拉列表（采购员/销售员等）。后端 /user/list 不支持按角色过滤，故无参数、取全量 */
  getUsers(): Promise<OptionItem[]> {
    return request.get('/user/list')
  },

  /**
   * 获取客户下拉列表（来源：ERP往来单位 biz_party，仅 partyType=customer）。
   * 必须带 partnerType —— 不带时该接口会按 create_time 倒序返回「所有类型」的前 N 条，
   * 同步进来的供应商/物流晚于客户落库，会把客户整批挤出（下拉里只剩物流和供应商）。
   */
  getCustomers(): Promise<OptionItem[]> {
    return fetchParties('customer')
  },

  /** 获取往来单位下拉列表（不区分客户/供应商，供「其他出库单」等通用往来单位场景） */
  getPartners(): Promise<OptionItem[]> {
    return fetchAllParties()
  },

  /** 获取字典选项（如付款方式、币种等） */
  getDict(dictCode: string): Promise<DictOption> {
    return request.get(`/dict/${dictCode}`)
  },

  /**
   * 获取仓库下拉列表。
   *
   * <p>2026-10-02 改端点：原先打 `/wms/warehouse/list-all`（WMS 库内仓库，3 行），
   * 而仓库**主数据**其实在 ERP 的 `erp_warehouse`（14 行活数据），由
   * `GET /erp/stock/warehouses`（`stock:view` → 模块 warehouse）提供 —— 站内其它页面
   * （分析域 5 个页、批次页）本来就用的是这一个。
   * 两个问题一起解决了：① 下拉里少了 11 个仓库；② 模块拆分后 `wms:` 归新模块，
   * 未购买 WMS 的租户调这个下拉会 **403**，而出库单/组装单/拆分单的表单都要用它。</p>
   */
  getWarehouses(): Promise<OptionItem[]> {
    return request.get('/erp/stock/warehouses')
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
