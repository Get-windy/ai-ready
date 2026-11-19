/**
 * 本地打印前的文档加工：页码范围裁剪 + 打印份数。
 *
 * 浏览器的 `window.print()` 不接受份数与页码范围参数，浏览器自带打印对话框里的
 * 份数/页码又要用户再设一次。这里在交给打印机之前就把文档处理好，做到
 * 「弹窗里选什么，纸上就是什么」——与生产级打印助手的行为一致。
 *
 * 只处理分区模板输出的 `.print-page` 分页块；自由布局模板没有分页结构，
 * 页码范围会原样保留整份文档（不裁掉内容，避免打出空白纸）。
 */

export interface PreparedPrintHtml {
  html: string
  /** 页码范围是否真的生效 */
  rangeApplied: boolean
  /** 文档页数（仅分区模板能数出来） */
  pageCount: number
}

function parseDocument(html: string): Document {
  return new DOMParser().parseFromString(html, 'text/html')
}

function serialize(doc: Document): string {
  return `<!DOCTYPE html>${doc.documentElement.outerHTML}`
}

/** 重新计算分页符：选中的最后一页不再产生空白页 */
function normalizePageBreaks(doc: Document): void {
  const pages = Array.from(doc.querySelectorAll<HTMLElement>('.print-page'))
  pages.forEach((el, index) => {
    el.style.pageBreakAfter = index === pages.length - 1 ? 'auto' : 'always'
    el.style.breakAfter = index === pages.length - 1 ? 'auto' : 'page'
  })
}

export function countPrintPages(html: string): number {
  try {
    return parseDocument(html).querySelectorAll('.print-page').length
  } catch {
    return 0
  }
}

/** 按页码范围裁剪分区模板的页面；没有分页结构时原样返回 */
export function applyPageRange(html: string, pages: Set<number> | null): PreparedPrintHtml {
  if (!pages) {
    return { html, rangeApplied: false, pageCount: countPrintPages(html) }
  }
  try {
    const doc = parseDocument(html)
    const all = Array.from(doc.querySelectorAll<HTMLElement>('.print-page'))
    if (!all.length) {
      return { html, rangeApplied: false, pageCount: 0 }
    }
    const selected = all.filter((_, index) => pages.has(index + 1))
    if (!selected.length) {
      return { html, rangeApplied: false, pageCount: all.length }
    }
    all.forEach((el, index) => {
      if (!pages.has(index + 1)) el.remove()
    })
    normalizePageBreaks(doc)
    return { html: serialize(doc), rangeApplied: true, pageCount: all.length }
  } catch {
    return { html, rangeApplied: false, pageCount: 0 }
  }
}

/**
 * 把文档重复 N 份（每份之间强制分页）。
 *
 * 用途：浏览器打印无法指定份数。与其要求用户在弹出的系统对话框里再设一次，
 * 不如在文档层重复，保证「打印份数 3」就是 3 份。
 */
export function repeatCopies(html: string, copies: number): string {
  const count = Math.max(1, Math.min(Math.trunc(copies) || 1, 99))
  if (count === 1) return html
  try {
    const doc = parseDocument(html)
    const original = doc.body.innerHTML
    doc.body.innerHTML = Array.from({ length: count }, () => (
      `<div class="print-copy">${original}</div>`
    )).join('')
    const style = doc.createElement('style')
    style.textContent = [
      '.print-copy{break-after:page;page-break-after:always;}',
      '.print-copy:last-child{break-after:auto;page-break-after:auto;}',
    ].join('')
    doc.head.appendChild(style)
    doc.querySelectorAll<HTMLElement>('.print-copy').forEach((copy) => {
      const pages = Array.from(copy.querySelectorAll<HTMLElement>('.print-page'))
      pages.forEach((el, index) => {
        el.style.pageBreakAfter = index === pages.length - 1 ? 'auto' : 'always'
        el.style.breakAfter = index === pages.length - 1 ? 'auto' : 'page'
      })
    })
    return serialize(doc)
  } catch {
    return html
  }
}

export function preparePrintHtml(
  html: string,
  pages: Set<number> | null,
  copies: number,
): PreparedPrintHtml & { copies: number } {
  const ranged = applyPageRange(html, pages)
  return {
    ...ranged,
    html: repeatCopies(ranged.html, copies),
    copies: Math.max(1, Math.min(Math.trunc(copies) || 1, 99)),
  }
}
