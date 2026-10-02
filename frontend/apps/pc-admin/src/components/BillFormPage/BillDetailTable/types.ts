/**
 * BillDetailTable — 配置驱动的明细表格组件
 *
 * 根据 columnConfig 自动生成可编辑列，消除大量 slot 样板代码。
 * 支持：select / input / number / date 列类型 + 自定义插槽列 + 合计行。
 * 齿轮设置：列显示/隐藏、列宽调整、列顺序拖拽、前后冻结列。
 */

export type DetailColumnType = 'select' | 'input' | 'number' | 'date' | 'slot' | 'rowNo' | 'action' | 'checkbox' | 'button' | 'boolean'

export interface DetailColumnOption {
  label: string
  value: string | number
  /** 搜索匹配文本（默认使用 label） */
  searchText?: string
}

export interface DetailColumnConfig {
  /** 列 key，对应 record 字段名 */
  key: string
  /** 列标题 */
  title: string
  /** 列宽（px） */
  width?: number
  /**
   * 内容超宽时省略号截断的**配置态声明**（主数据列表惯用写法）。
   * 说明：BillDetailTable 当前按列宽统一 `text-overflow` 样式渲染，本字段不参与运行时分支，
   * 加它是为了让页面的列配置与表格通用列约定保持一致，不改变渲染结果。
   */
  ellipsis?: boolean
  /** 是否固定 */
  fixed?: 'left' | 'right'
  /** 列类型：默认 input（原生单元格直接输入）；select/number/date/searchable 为其它原生类型；slot=自定义插槽，rowNo=行号，action=操作列；业务页确需非默认类型才改并在列定义处注释原因 */
  type?: DetailColumnType
  /** 是否必填（显示红色星号） */
  required?: boolean
  /** 占位文本 */
  placeholder?: string
  /** 下拉选项（type=select）：静态数组 [{value,label}]，或函数 (record)=>[{value,label}] 支持行级动态 options */
  options?: DetailColumnOption[] | ((record: any) => DetailColumnOption[])
  /** 行级动态 options 字段名：读 record[optionsField] 作为该行下拉选项 */
  optionsField?: string
  /**
   * 记录自带的名称字段名（如 'productName'）。非编辑态**优先**显示它，而不是去 options 里按 value 反查 label。
   * 不配置时按 `xxxId → xxxName` 自动推断（记录上存在该字段才用）。
   * 这样单元格显示与选项池无关，池里缺该条也不会退化成显示雪花 ID。
   */
  labelField?: string
  /**
   * 点击单元格**直接弹出选择器**（而不是进入内联下拉/输入），对齐 ql361 的明细「点单元格弹选择框」。
   *
   * 弹哪个选择器按顺序决定（2026-09-30 订正：此前文档写的"必须页面监听、否则点击无反应"
   * 与实现不符 —— 当时是**无条件**弹内置商品选择器）：
   *   ① 页面监听了 `@open-select-modal` 且给的是**函数** → emit 给页面，由页面弹它自己的选择器
   *      （商品 / 科目 / 货位 / 客户…任意主数据）；
   *   ② 页面没监听（或监听器不是函数）→ 回退到组件**内置的商品选择器**（商品列的默认行为）。
   *
   * ⚠️ 只对显式配了 `modalPicker` 的列生效；商品列另有一条隐式规则：
   *    `searchable && key === 'productId'` 也弹内置商品选择器。
   */
  modalPicker?: boolean
  /** 数字精度（type=number） */
  precision?: number
  /** 最小值（type=number） */
  min?: number
  /** 最大值（type=number） */
  max?: number
  /** 日期格式（type=date） */
  format?: string
  /** 自定义插槽名（type=slot 时使用） */
  slotName?: string
  /** 是否仅查看 */
  readonly?: boolean
  /** 锁定列：不可编辑（与 readonly 等价，按业务语义二选一表达） */
  locked?: boolean
  /** 对齐方式 */
  align?: 'left' | 'center' | 'right'
  /** 商品名称列专用：是否显示扫描枪开关 */
  showScanToggle?: boolean
  /** 是否支持输入搜索（输入时弹出选项下拉，可键盘选择） */
  searchable?: boolean
  /** 按钮配置（type=button 时使用） */
  buttons?: Array<{
    label: string
    type?: 'primary' | 'link' | 'default'
    /** 是否为危险按钮（红色） */
    danger?: boolean
    onClick?: (record: any, index: number) => void
  }>
  /** 操作按钮（type=action 用）：数据驱动渲染；≤4 平铺撑大；>4 自动折叠（显示前 3 个高频按钮 + "更多"下拉），高频按钮放数组前部 */
  actionButtons?: Array<{
    key?: string
    label: string
    type?: 'primary' | 'link' | 'default'
    danger?: boolean
    onClick?: (record: any, index: number) => void
  }>
  /** 自定义格式化函数 */
  formatter?: (value: any, record: any) => string
  /** 是否可排序 */
  sortable?: boolean
  /** 自定义排序函数 */
  sorter?: (a: any, b: any) => number
  /** 列是否可隐藏 */
  hideable?: boolean
  /** 默认是否隐藏 */
  defaultHidden?: boolean
  /** 列标题提示 */
  tooltip?: string
  /** 表头标题旁的帮助说明（对标 ql361 表头 ⓘ 图标） */
  headerTip?: string
  /** 自定义类名 */
  className?: string
  /** 自定义样式 */
  style?: Record<string, string>
  /**
   * 分组表头：设置后该列作为分组标题（colspan），子列渲染为第二行表头。
   * 仅支持一层分组；分组节点自身不参与列配置（配置弹窗只暴露叶子列）。
   */
  children?: DetailColumnConfig[]
}

/** 列设置项（运行时状态） */
export interface ColumnSetting {
  key: string
  title: string
  /** 显示名（可自定义，默认同 title） */
  displayName?: string
  visible: boolean
  width: number
  fixed: 'left' | 'right' | ''
}

export interface SummaryColumnDef {
  /** 对应列 key */
  key: string
  /** 合计值 */
  value: string | number
  /** 是否红色高亮 */
  highlight?: boolean
}
