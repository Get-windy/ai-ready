/**
 * 单据归属与操作权限工具
 * 用于列表操作按钮的提前置灰，避免依赖后端 403 才发现无权限。
 * 归属字段缺失时按「无归属」放行，与后端口径保持一致。
 */

import { useUserStore } from '@/stores/user'
import { hasPermission } from '@/utils/permission'

/** 归属字段候选（不同接口命名不一致） */
const OWNER_FIELDS = ['createBy', 'createdBy', 'creatorId', 'createUserId']

/**
 * 取单据归属人 ID
 * 依次尝试 createBy / createdBy / creatorId / createUserId，取第一个非空值
 * @returns 归属人 ID 字符串；无归属字段时返回 null
 */
export function rowOwnerId(row: any): string | null {
  if (!row) return null
  for (const field of OWNER_FIELDS) {
    const value = row[field]
    if (value !== null && value !== undefined && value !== '') {
      return String(value)
    }
  }
  return null
}

/**
 * 是否为他人单据（有归属且不等于当前登录用户）
 * 无归属字段视为非他人单据（放行）
 */
export function isOtherDoc(row: any): boolean {
  const ownerId = rowOwnerId(row)
  if (!ownerId) return false
  const userId = useUserStore().userId
  return String(userId) !== ownerId
}

/**
 * 是否为草稿单据
 * status / invoiceStatus 为 0、"0"、"DRAFT"（忽略大小写）均视为草稿
 */
export function isDraftRow(row: any): boolean {
  if (!row) return false
  for (const field of ['status', 'invoiceStatus']) {
    const value = row[field]
    if (value === null || value === undefined) continue
    const text = String(value).trim()
    if (text === '0' || text.toUpperCase() === 'DRAFT') return true
  }
  return false
}

/**
 * 行级「编辑 / 删除 / 提交」是否可用
 * 非草稿：放行；草稿：本人放行，他人需要 doc:draft:edit-others
 */
export function canEditRow(row: any): boolean {
  if (!isDraftRow(row)) return true
  if (!isOtherDoc(row)) return true
  return hasPermission('doc:draft:edit-others')
}

/**
 * 行级「打印」是否可用
 * 基础权限 print:format:view；草稿还需 print:draft；他人单据还需 print:others
 */
export function canPrintRow(row: any): boolean {
  if (!hasPermission('print:format:view')) return false
  if (isDraftRow(row) && !hasPermission('print:draft')) return false
  if (isOtherDoc(row) && !hasPermission('print:others')) return false
  return true
}

/** 页面级「导出」是否可用 */
export function canExportDocs(): boolean {
  return hasPermission('doc:export')
}

/**
 * 行级「导出」是否可用
 * 基础权限 doc:export；他人单据还需 doc:export-others
 */
export function canExportRow(row: any): boolean {
  if (!hasPermission('doc:export')) return false
  if (isOtherDoc(row) && !hasPermission('doc:export-others')) return false
  return true
}
