/**
 * 「价格与敏感信息」预设清单：把散落在各业务域里的敏感业务开关聚到一处，按业务语言命名。
 *
 * 为什么要有这个预设：
 *   ql361 的「角色权限设置」把「价格权限」（18 项）与「特殊权限」（27 项）做成
 *   **独立一级分组、单列「允许」**，管理员一眼就能找到「不给业务员看批发价」。
 *   我方这些码是按 `模块:子模块:动作` 命名的，散在 master-data / sale / purchase /
 *   finance / settings 五个模块的功能矩阵里 —— 「商品批发价查看」实际是
 *   `product:wholesale-price:view`，落在「资料 → product」那一行的「查看」列，
 *   业务管理员既找不到、也看不懂。
 *
 * 本文件只是**展示层的聚合**：不改权限模型、不改数据，勾选与保存走的仍是
 * 与功能矩阵完全相同的那条链路（`permCheckedIds` → `POST /role/{id}/permissions`）。
 *
 * 维护约定：
 *   ① 新增价格/敏感类权限码时在此登记。若后端没有接消费点，界面会自动标「未生效」
 *      （判定来自 `GET /permission/effectivity`，本文件不写死生效性）。
 *   ② 预设里的码若在当前权限数据里不存在（已下线 / 被僵尸码清理迁移软删），
 *      **不渲染该行**，只在面板底部汇总提示条数 —— 宁可报出来，也不要静默少一行。
 *   ③ 业务名（`label`）是给管理员看的白话；`code` 才是真正提交的值，两者都要保留，
 *      否则排查「这个开关到底改了哪条权限」时无从对应。
 */

/** 单个敏感开关 */
export interface PricePresetItem {
  /** 权限码，唯一键（提交给后端的就是它所属的 permission id） */
  code: string
  /** 业务名：面向管理员的白话，不用权限表里的技术名 */
  label: string
  /** 这个开关到底管什么（一句话，业务白话） */
  hint: string
}

/** 一组敏感开关 */
export interface PricePresetGroup {
  key: string
  label: string
  /** 分组说明：这组开关共同回答什么问题 */
  hint: string
  items: PricePresetItem[]
}

/**
 * 分组顺序即展示顺序：先「能不能看到价格」再「能不能改价格」，
 * 这两组是用户最常找的；后两组是配套的敏感动作。
 */
export const PRICE_SENSITIVE_GROUPS: PricePresetGroup[] = [
  {
    key: 'price-view',
    label: '价格查看',
    hint: '决定这个岗位能不能看到这类价格（不勾＝看不到）',
    items: [
      {
        code: 'product:cost:view',
        label: '成本价查看',
        hint: '商品成本价、单据上的成本金额；成本毛利类分析的前提',
      },
      {
        code: 'product:purchase-price:view',
        label: '进货价查看',
        hint: '商品的最近进价、预设进价',
      },
      {
        code: 'product:wholesale-price:view',
        label: '批发价查看',
        hint: '商品批发价、按客户级别取到的价格',
      },
      {
        code: 'product:retail-price:view',
        label: '零售价查看',
        hint: '商品零售价',
      },
    ],
  },
  {
    key: 'price-edit',
    label: '价格修改',
    hint: '决定这个岗位能不能改动成交价格',
    items: [
      {
        code: 'sale:price:edit',
        label: '销售单价修改',
        hint: '允许在销售单据里改动成交单价',
      },
      {
        code: 'purchase:price:edit',
        label: '采购单价修改',
        hint: '允许在采购单据里改动进货单价',
      },
    ],
  },
  {
    key: 'doc-ownership',
    label: '单据归属（他人的单据）',
    hint: '默认只能看/改/打印/导出自己经手的单据；这里放开到他人单据，按动作单独授权',
    items: [
      {
        code: 'doc:draft:view-others',
        label: '查看他人草稿',
        hint: '看到别人还没提交的草稿单',
      },
      {
        code: 'doc:draft:edit-others',
        label: '修改他人草稿',
        hint: '修改/删除/提交别人还没提交的草稿单',
      },
      {
        code: 'doc:view-others',
        label: '查看他人单据',
        hint: '查看别人已提交/已审核的单据',
      },
      {
        code: 'print:format:view',
        label: '单据打印（基础）',
        hint: '打印自己经手的单据也必须具备；不勾则完全不能打印',
      },
      {
        code: 'print:others',
        label: '打印他人单据',
        hint: '在基础打印权之上，允许打印别人的单据',
      },
      {
        code: 'doc:export',
        label: '单据导出（基础）',
        hint: '导出自己经手的单据也必须具备；不勾则完全不能导出',
      },
      {
        code: 'doc:export-others',
        label: '导出他人单据',
        hint: '在基础导出权之上，允许导出别人的单据',
      },
    ],
  },
  {
    key: 'doc-action',
    label: '单据敏感动作',
    hint: '不是增删改查的开关型权限，单个动作单独授权',
    items: [
      {
        code: 'doc:reverse',
        label: '单据红冲',
        hint: '对已审核单据做红字冲销',
      },
      {
        code: 'doc:void',
        label: '单据作废',
        hint: '作废单据',
      },
      {
        code: 'print:draft',
        label: '草稿单打印',
        hint: '打印尚未审核的草稿单据（在基础打印权之上额外需要）',
      },
    ],
  },
  {
    key: 'fund-account',
    label: '资金账户',
    hint: '决定收付款时能选到哪些账户',
    items: [
      {
        code: 'receipt:account:select',
        label: '收款账户选择',
        hint: '收款单里可选的收款账户范围',
      },
      {
        code: 'payment:account:select',
        label: '付款账户选择',
        hint: '付款单里可选的付款账户范围',
      },
    ],
  },
]

/** 预设里登记的全部权限码（扁平，供父组件做「预设 vs 库」的差集提示） */
export const PRICE_PRESET_CODES: string[] = PRICE_SENSITIVE_GROUPS
  .flatMap(g => g.items.map(i => i.code))
