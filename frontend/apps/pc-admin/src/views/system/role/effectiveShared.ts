/**
 * 「有效权限」相关视图的共享工具与常量
 *
 * <p>角色视图 / 用户视图抽成面板组件后，两处都要「拆 Result 包装」、都要把雪花 ID 按字符串处理，
 * 数据可见范围的中文口径也必须与角色权限页一致 —— 集中放这里各 import 一次，
 * 避免同一个口径抄成三份（`effective.vue` 的「按字段」视图同样用这里的 unwrap）。</p>
 */

/**
 * 拆包：响应拦截器在成功时已把 Result 拆成 data 本体（见 utils/request.ts），
 * 这里同时兼容尚未拆包的 { data: ... } 形态。
 */
export function unwrap<T>(res: unknown): T | null {
  if (res === null || res === undefined) return null
  const wrapped = res as { data?: T }
  return wrapped.data !== undefined ? wrapped.data : (res as T)
}

/** 雪花 ID 一律按字符串处理，禁止 Number()（见 utils/request.ts 的 Long→String 序列化） */
export function asId(value: unknown): string {
  return value === null || value === undefined ? '' : String(value)
}

/** 数据可见范围口径（与 permission.vue 概要一致：0 全部 / 1 本部门 / 2 本部门及以下 / 3 仅本人 / 4 自定义） */
export const DATA_SCOPE_LABELS: Record<number, string> = {
  0: '全部数据',
  1: '本部门',
  2: '本部门及以下',
  3: '仅本人',
  4: '自定义',
}
