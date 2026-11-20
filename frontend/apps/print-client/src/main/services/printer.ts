import { app, BrowserWindow, ipcMain } from 'electron'
import Store from 'electron-store'
import axios from 'axios'
import { promises as fs } from 'fs'
import os from 'os'
import path from 'path'
import { print as printPdfFile, PrintOptions as PdfFilePrintOptions } from 'pdf-to-printer'
import { renderTemplateToHtml, TemplateJson } from './formatEngine'

export interface PrinterInfo {
  name: string
  displayName: string
  description: string
  status: 'ready' | 'printing' | 'error' | 'offline'
  isDefault: boolean
  options: Record<string, any>
}

interface PrintOptions {
  silent?: boolean
  printBackground?: boolean
  color?: boolean
  margins?: { top: number; bottom: number; left: number; right: number }
  pageSize?: string
  copies?: number
  duplex?: boolean
  landscape?: boolean
  printerName?: string
}

interface PrintResult {
  success: boolean
  printerName: string
  taskId: string
  error?: string
  duration?: number
}

/** PDF 打印参数（对应 pdf-to-printer 的能力，外加本客户端的默认值） */
export interface PdfPrintOptions {
  printerName?: string
  copies?: number
  paperSize?: string
  orientation?: 'portrait' | 'landscape'
  scale?: 'noscale' | 'shrink' | 'fit'
  monochrome?: boolean
}

/** 单台打印机的默认参数；与全局参数合并后使用 */
export interface PrinterSettings extends PdfPrintOptions {
  /** 文本/HTML 模式的页边距（mm） */
  marginTop?: number
  marginBottom?: number
  marginLeft?: number
  marginRight?: number
}

class PrinterService {
  private mainWindow: BrowserWindow | null = null
  private store: Store
  private defaultPrinter: string | null = null
  private printerList: PrinterInfo[] = []
  private printingTasks: Map<string, { startTime: number; printerName: string }> = new Map()

  constructor() {
    this.store = new Store()
    this.defaultPrinter = this.store.get('printer.default', null) as string | null
    this.setupIpcHandlers()
  }

  public setMainWindow(window: BrowserWindow): void {
    this.mainWindow = window
  }

  /** 供心跳上报使用的别名（语义更贴近「本机可用打印机」） */
  public async getPrinters(): Promise<PrinterInfo[]> {
    return this.getPrinterList()
  }

  public async getPrinterList(): Promise<PrinterInfo[]> {
    const webContents = this.mainWindow?.webContents
    if (!webContents) return []

    try {
      const printers: any[] = webContents.getPrintersAsync
        ? await webContents.getPrintersAsync()
        : (webContents as any).getPrinters()

      this.printerList = printers.map((p: any) => ({
        name: p.name,
        displayName: p.displayName || p.name,
        description: p.description || '',
        status: this.mapPrinterStatus(p.status),
        isDefault: p.isDefault,
        options: p.options || {}
      }))

      return this.printerList
    } catch (error: any) {
      console.error('[PrinterService] Failed to get printer list:', error.message)
      return []
    }
  }

  private mapPrinterStatus(status: number): 'ready' | 'printing' | 'error' | 'offline' {
    switch (status) {
      case 0: return 'ready'
      case 1: return 'printing'
      case 2: return 'error'
      case 3: return 'offline'
      default: return 'ready'
    }
  }

  /**
   * 使用格式化引擎渲染模板 JSON 为 HTML 并打印
   */
  public async printFromTemplate(
    taskId: string,
    templateJson: TemplateJson,
    dataJson: Record<string, any>,
    options?: PrintOptions
  ): Promise<PrintResult> {
    const html = renderTemplateToHtml(templateJson, dataJson)
    return this.printHTML(taskId, html, options)
  }

  public async print(taskId: string, content: string, options?: PrintOptions): Promise<PrintResult> {
    // 远程任务优先用服务端下发的 printerName；显式指定且本机不存在时回落默认打印机
    const printerName = (options?.printerName || options?.silent)
      ? this.resolvePrinterName(options?.printerName)
      : undefined

    const startTime = Date.now()
    this.printingTasks.set(taskId, { startTime, printerName: printerName || 'default' })

    try {
      const printOptions = {
        silent: options?.silent ?? true,
        printBackground: options?.printBackground ?? true,
        color: options?.color ?? true,
        margins: options?.margins ?? { top: 0, bottom: 0, left: 0, right: 0 },
        pageSize: options?.pageSize ?? 'A4',
        copies: options?.copies ?? 1,
        duplex: options?.duplex ?? false,
        printerName
      }

      if (this.mainWindow && !this.mainWindow.isDestroyed()) {
        await this.mainWindow.webContents.print(printOptions as any)
      }

      const duration = Date.now() - startTime
      this.printingTasks.delete(taskId)

      return { success: true, printerName: printerName || 'default', taskId, duration }
    } catch (error: any) {
      const duration = Date.now() - startTime
      this.printingTasks.delete(taskId)
      return { success: false, printerName: printerName || 'default', taskId, error: error.message, duration }
    }
  }

  public async printHTML(taskId: string, htmlContent: string, options?: PrintOptions): Promise<PrintResult> {
    const printerName = this.resolvePrinterName(options?.printerName)
    const per = this.getPrinterSettings(printerName)
    const startTime = Date.now()
    this.printingTasks.set(taskId, { startTime, printerName })

    const win = new BrowserWindow({
      show: false,
      webPreferences: { nodeIntegration: false, contextIsolation: true }
    })

    try {
      await win.loadURL(`data:text/html;charset=utf-8,${encodeURIComponent(htmlContent)}`)

      await win.webContents.print({
        silent: true,
        printerName,
        printBackground: options?.printBackground ?? true,
        color: options?.color ?? true,
        margins: options?.margins ?? {
          top: per.marginTop ?? 10,
          bottom: per.marginBottom ?? 10,
          left: per.marginLeft ?? 10,
          right: per.marginRight ?? 10
        },
        pageSize: options?.pageSize ?? per.paperSize ?? String(this.store.get('paperSize', 'A4')),
        copies: options?.copies ?? per.copies ?? 1,
        duplex: options?.duplex ?? false,
        landscape: options?.landscape
          ?? (per.orientation ?? String(this.store.get('orientation', 'portrait'))) === 'landscape'
      })

      const duration = Date.now() - startTime
      this.printingTasks.delete(taskId)
      return { success: true, printerName, taskId, duration }
    } catch (error: any) {
      const duration = Date.now() - startTime
      this.printingTasks.delete(taskId)
      return { success: false, printerName, taskId, error: error.message, duration }
    } finally {
      if (!win.isDestroyed()) {
        win.close()
      }
    }
  }

  /**
   * PDF 打印：服务端已经把模板渲染成 PDF，这里只负责把文件送到打印机。
   *
   * <p>与 HTML 打印互补：复杂分页/条码/字体在服务端 PDF 里已经定版，
   * 客户端不需要再用 Chromium 重排一次；纸张、方向、份数、单色都在这里应用。</p>
   */
  public async printPdf(
    taskId: string,
    pdf: Buffer | string,
    options?: PdfPrintOptions
  ): Promise<PrintResult> {
    const printerName = this.resolvePrinterName(options?.printerName)
    const startTime = Date.now()
    this.printingTasks.set(taskId, { startTime, printerName })

    let tempFile = ''
    let shouldDelete = false
    try {
      if (typeof pdf === 'string') {
        tempFile = pdf
      } else {
        tempFile = path.join(os.tmpdir(), `aicode-print-${taskId}-${Date.now()}.pdf`)
        await fs.writeFile(tempFile, pdf)
        shouldDelete = true
      }

      const settings = this.mergedPdfSettings(printerName, options)
      const pdfOptions: PdfFilePrintOptions = {
        printer: printerName,
        copies: settings.copies,
        paperSize: settings.paperSize,
        orientation: settings.orientation,
        scale: settings.scale,
        monochrome: settings.monochrome,
        silent: true
      }
      await printPdfFile(tempFile, pdfOptions)

      const duration = Date.now() - startTime
      this.printingTasks.delete(taskId)
      return { success: true, printerName, taskId, duration }
    } catch (error: any) {
      const duration = Date.now() - startTime
      this.printingTasks.delete(taskId)
      return { success: false, printerName, taskId, error: error.message, duration }
    } finally {
      if (shouldDelete && tempFile) {
        fs.unlink(tempFile).catch(() => undefined)
      }
    }
  }

  /** 从服务端下载任务 PDF 并打印；失败时抛错，由调用方决定是否回落 HTML。 */
  public async printPdfFromUrl(
    taskId: string,
    url: string,
    options?: PdfPrintOptions
  ): Promise<PrintResult> {
    const res = await axios.get(url, {
      responseType: 'arraybuffer',
      timeout: 30_000
    })
    return this.printPdf(taskId, Buffer.from(res.data), options)
  }

  // ── 打印机级设置 ────────────────────────────────────────

  public getPrinterSettings(printerName: string): PrinterSettings {
    const map = (this.store.get('printer.settings', {}) || {}) as Record<string, PrinterSettings>
    return map[printerName] || {}
  }

  public setPrinterSettings(printerName: string, settings: PrinterSettings): PrinterSettings {
    const map = (this.store.get('printer.settings', {}) || {}) as Record<string, PrinterSettings>
    map[printerName] = { ...(map[printerName] || {}), ...settings }
    this.store.set('printer.settings', map)
    return map[printerName]
  }

  public getAllPrinterSettings(): Record<string, PrinterSettings> {
    return (this.store.get('printer.settings', {}) || {}) as Record<string, PrinterSettings>
  }

  private mergedPdfSettings(printerName: string, options?: PdfPrintOptions): Required<Pick<PdfPrintOptions, 'copies' | 'paperSize' | 'orientation' | 'scale' | 'monochrome'>> {
    const per = this.getPrinterSettings(printerName)
    const globalPaper = String(this.store.get('paperSize', 'A4') || 'A4')
    const globalOrientation = (this.store.get('orientation', 'portrait') as 'portrait' | 'landscape')
    return {
      copies: options?.copies ?? per.copies ?? 1,
      paperSize: options?.paperSize ?? per.paperSize ?? globalPaper,
      orientation: options?.orientation ?? per.orientation ?? globalOrientation ?? 'portrait',
      scale: options?.scale ?? per.scale ?? 'fit',
      monochrome: options?.monochrome ?? per.monochrome ?? false
    }
  }

  /**
   * 截取模板 HTML 渲染截图（用于截图确认流程）
   */
  public async captureScreenshot(
    templateJson: TemplateJson,
    dataJson: Record<string, any>
  ): Promise<string> {
    const html = renderTemplateToHtml(templateJson, dataJson)

    const win = new BrowserWindow({
      show: false,
      webPreferences: { nodeIntegration: false, contextIsolation: true }
    })

    try {
      await win.loadURL(`data:text/html;charset=utf-8,${encodeURIComponent(html)}`)

      const image = await win.webContents.capturePage()
      return image.toDataURL()
    } finally {
      if (!win.isDestroyed()) {
        win.close()
      }
    }
  }

  public setDefaultPrinter(printerName: string): void {
    this.defaultPrinter = printerName
    this.store.set('printer.default', printerName)
  }

  public getDefaultPrinter(): PrinterInfo | null {
    if (this.defaultPrinter) {
      return this.printerList.find(p => p.name === this.defaultPrinter) || null
    }
    return this.printerList.find(p => p.isDefault) || null
  }

  private getDefaultPrinterName(): string {
    return this.getDefaultPrinter()?.name || ''
  }

  /**
   * 解析最终使用的打印机名。
   *
   * 任务里的 printerName 优先；本机打印机列表已知且不含该名称时，
   * 回落到客户端默认打印机并记录告警（打印结果里回传真实使用的打印机）。
   */
  private resolvePrinterName(requested?: string): string {
    const fallback = this.defaultPrinter || this.getDefaultPrinterName()
    const name = (requested || '').trim()
    if (!name) return fallback

    // 列表尚未拉取时不阻断：直接按服务端下发的名称打印
    if (this.printerList.length === 0 || this.printerList.some(p => p.name === name)) {
      return name
    }

    console.warn(
      `[PrinterService] 指定打印机 "${name}" 不在本机打印机列表，回落默认打印机 "${fallback || '系统默认'}"`
    )
    return fallback
  }

  public isPrinting(): boolean {
    return this.printingTasks.size > 0
  }

  private setupIpcHandlers(): void {
    ipcMain.handle('printer-list', async () => await this.getPrinterList())
    ipcMain.handle('printer-print-html', async (_event, taskId: string, htmlContent: string, options?: PrintOptions) =>
      await this.printHTML(taskId, htmlContent, options)
    )
    ipcMain.handle('printer-print-template', async (_event, taskId: string, templateJson: TemplateJson, dataJson: Record<string, any>, options?: PrintOptions) =>
      await this.printFromTemplate(taskId, templateJson, dataJson, options)
    )
    ipcMain.handle('printer-set-default', async (_event, printerName: string) => {
      this.setDefaultPrinter(printerName)
      return { success: true, defaultPrinter: printerName }
    })
    ipcMain.handle('printer-get-default', async () => this.getDefaultPrinter())
    ipcMain.handle('printer-is-printing', async () => ({
      isPrinting: this.isPrinting(),
      tasks: Array.from(this.printingTasks.keys())
    }))
    ipcMain.handle('printer-capture', async (_event, templateJson: TemplateJson, dataJson: Record<string, any>) =>
      await this.captureScreenshot(templateJson, dataJson)
    )
    ipcMain.handle('printer-print-pdf', async (_event, taskId: string, pdfBase64: string, options?: PdfPrintOptions) =>
      await this.printPdf(taskId, Buffer.from(pdfBase64, 'base64'), options)
    )
    ipcMain.handle('printer-print-pdf-url', async (_event, taskId: string, url: string, options?: PdfPrintOptions) =>
      await this.printPdfFromUrl(taskId, url, options)
    )
    ipcMain.handle('printer-settings-get', async (_event, printerName: string) =>
      this.getPrinterSettings(printerName)
    )
    ipcMain.handle('printer-settings-set', async (_event, printerName: string, settings: PrinterSettings) =>
      this.setPrinterSettings(printerName, settings)
    )
    ipcMain.handle('printer-settings-all', async () => this.getAllPrinterSettings())
  }
}

export default new PrinterService()
