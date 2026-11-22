import { app, BrowserWindow, ipcMain } from 'electron'
import Store from 'electron-store'
import PrinterService from './printer'
import WebSocketService from './websocket'
import { renderTemplateToHtml, TemplateJson } from './formatEngine'

interface PrintTask {
  id: string
  taskId?: number
  taskCode?: string
  templateId?: string
  templateName?: string
  templateJson?: TemplateJson
  renderedHtml?: string
  printerId?: string
  printerName?: string
  documentId?: string
  documentNo?: string
  documentType?: string
  dataJson?: Record<string, any>
  content?: string
  status: 'pending' | 'queued' | 'printing' | 'completed' | 'failed' | 'cancelled' | 'waiting_confirm'
  priority: number
  copies: number
  retryCount: number
  maxRetry: number
  createTime: number
  startTime?: number
  completeTime?: number
  error?: string
  screenshotMode?: string
  screenshotId?: number
  chainId?: number
  stepOrder?: number
  /** 服务端任务 PDF（相对路径）；有则优先走 PDF 打印 */
  pdfUrl?: string
  /** 批量打印批次 */
  batchNo?: string
  batchIndex?: number
  batchCount?: number
}

interface TaskQueueConfig {
  maxConcurrent: number
  retryInterval: number
  autoPrint: boolean
  notifyOnComplete: boolean
  notifyOnError: boolean
  /** pdf = 服务端任务 PDF；html = 客户端用 renderedHtml */
  outputMode: 'pdf' | 'html'
  /** 防重打窗口（秒），0 表示关闭 */
  repeatSpan: number
}

class TaskService {
  private mainWindow: BrowserWindow | null = null
  private store: Store
  private taskQueue: PrintTask[] = []
  private currentTask: PrintTask | null = null
  private completedTasks: PrintTask[] = []
  /** 等待用户确认截图的的任务（不占用 currentTask，允许队列继续处理） */
  private waitingConfirmTasks: PrintTask[] = []
  private config: TaskQueueConfig
  private isProcessing: boolean = false
  private retryTimers: Map<string, NodeJS.Timeout> = new Map()
  /** 防重打：key -> 最近一次成功打印时间 */
  private recentPrints: Map<string, number> = new Map()

  constructor() {
    this.store = new Store()
    this.config = this.loadConfig()
    this.loadPersistedTasks()
    this.setupIpcHandlers()
  }

  private loadConfig(): TaskQueueConfig {
    return {
      maxConcurrent: this.store.get('task.maxConcurrent', 1) as number,
      retryInterval: this.store.get('task.retryInterval', 5000) as number,
      autoPrint: this.store.get('task.autoPrint', true) as boolean,
      notifyOnComplete: this.store.get('task.notifyOnComplete', true) as boolean,
      notifyOnError: this.store.get('task.notifyOnError', true) as boolean,
      outputMode: (this.store.get('printOutputMode', 'pdf') as 'pdf' | 'html') || 'pdf',
      repeatSpan: Number(this.store.get('repeatSpan', 30)) || 0
    }
  }

  /** 设置页保存后立即生效，不需要重启客户端 */
  public reloadConfig(): void {
    this.config = this.loadConfig()
  }

  private loadPersistedTasks(): void {
    const persistedQueue = this.store.get('task.queue', []) as PrintTask[]
    const persistedCompleted = this.store.get('task.completed', []) as PrintTask[]
    const persistedWaiting = this.store.get('task.waitingConfirm', []) as PrintTask[]
    this.taskQueue = persistedQueue.filter(t => t.status === 'pending' || t.status === 'queued')
    this.completedTasks = persistedCompleted.slice(-100)
    this.waitingConfirmTasks = persistedWaiting.filter(t => t.status === 'waiting_confirm')
  }

  private persistTasks(): void {
    this.store.set('task.queue', this.taskQueue)
    this.store.set('task.completed', this.completedTasks.slice(-100))
    this.store.set('task.waitingConfirm', this.waitingConfirmTasks)
  }

  public setMainWindow(window: BrowserWindow): void {
    this.mainWindow = window
  }

  public addTask(task: PrintTask): void {
    task.status = 'pending'
    task.retryCount = 0
    task.createTime = Date.now()
    this.taskQueue.push(task)
    this.sortQueue()
    this.persistTasks()
    this.sendToRenderer('task-added', task)

    if (this.config.autoPrint && !this.isProcessing) {
      this.processNextTask()
    }
  }

  public addTasks(tasks: PrintTask[]): void {
    tasks.forEach(task => {
      task.status = 'pending'
      task.retryCount = 0
      task.createTime = Date.now()
      this.taskQueue.push(task)
    })
    this.sortQueue()
    this.persistTasks()
    this.sendToRenderer('tasks-added', { count: tasks.length })

    if (this.config.autoPrint && !this.isProcessing) {
      this.processNextTask()
    }
  }

  /**
   * 接收服务端分发的任务（新格式）
   */
  public handleServerTask(serverTask: any): void {
    // MQ 直接推实体时 templateJson/dataJson 是 JSON 字符串；轮询接口给的是对象。
    // 两种都接：templateJson 有快照就本地渲染兜底，renderedHtml 存在时优先直接打印。
    let templateJson = serverTask.templateJson
    if (typeof templateJson === 'string') {
      try {
        templateJson = JSON.parse(templateJson)
      } catch {
        templateJson = undefined
      }
    }
    let dataJson = serverTask.dataJson
    if (typeof dataJson === 'string') {
      try {
        dataJson = JSON.parse(dataJson)
      } catch {
        dataJson = undefined
      }
    }

    const task: PrintTask = {
      id: serverTask.taskCode || `task-${Date.now()}`,
      taskId: serverTask.taskId,
      taskCode: serverTask.taskCode,
      templateJson,
      renderedHtml: serverTask.renderedHtml,
      dataJson,
      printerName: serverTask.printerName,
      copies: serverTask.copies || 1,
      status: 'pending',
      priority: serverTask.priority || 5,
      retryCount: 0,
      maxRetry: 3,
      createTime: Date.now(),
      screenshotMode: serverTask.screenshotMode,
      screenshotId: serverTask.screenshotId,
      chainId: serverTask.chainId,
      stepOrder: serverTask.stepOrder,
      pdfUrl: serverTask.pdfUrl,
      batchNo: serverTask.batchNo,
      batchIndex: serverTask.batchIndex,
      batchCount: serverTask.batchCount
    }

    if (serverTask.renderedHtml) {
      task.content = serverTask.renderedHtml
    }

    this.addTask(task)
  }

  /**
   * 排序：同一批次的任务必须连续打印，中间不插入其他任务。
   * 批次组之间按组内第一张的优先级/到达时间排序；组内按 batchIndex。
   */
  private sortQueue(): void {
    const groupKey = (t: PrintTask) => (t.batchNo ? `batch:${t.batchNo}` : `task:${t.id}`)
    const firstOfGroup = new Map<string, PrintTask>()
    for (const task of this.taskQueue) {
      const key = groupKey(task)
      if (!firstOfGroup.has(key)) firstOfGroup.set(key, task)
    }

    this.taskQueue.sort((a, b) => {
      const ka = groupKey(a)
      const kb = groupKey(b)
      if (ka !== kb) {
        const fa = firstOfGroup.get(ka)!
        const fb = firstOfGroup.get(kb)!
        if (fa.priority !== fb.priority) return fb.priority - fa.priority
        return fa.createTime - fb.createTime
      }
      if (a.batchNo && b.batchNo && a.batchNo === b.batchNo) {
        return (a.batchIndex || 0) - (b.batchIndex || 0)
      }
      if (a.priority !== b.priority) return b.priority - a.priority
      return a.createTime - b.createTime
    })
  }

  public async processNextTask(): Promise<void> {
    if (this.isProcessing || this.taskQueue.length === 0) return

    this.isProcessing = true
    this.currentTask = this.taskQueue.shift()!
    this.currentTask.status = 'printing'
    this.currentTask.startTime = Date.now()
    this.persistTasks()
    this.sendToRenderer('task-started', this.currentTask)

    try {
      // 使用模板渲染或已渲染的 HTML
      let htmlContent = this.currentTask.content || ''

      if (!htmlContent && this.currentTask.templateJson && this.currentTask.dataJson) {
        htmlContent = renderTemplateToHtml(
          this.currentTask.templateJson,
          this.currentTask.dataJson
        )
      }

      // 截图确认模式 —— 移到等待队列，继续处理下一个任务
      if (this.currentTask.screenshotMode === 'MANUAL_CONFIRM' ||
          this.currentTask.screenshotMode === 'AUTO_CONFIRM') {
        this.currentTask.status = 'waiting_confirm'
        this.sendToRenderer('task-waiting-confirm', this.currentTask)

        // 保存到等待队列，释放 currentTask 以便继续处理其他任务
        this.waitingConfirmTasks.push(this.currentTask)
        this.currentTask = null
        this.isProcessing = false
        this.persistTasks()

        // 继续处理下一个任务
        if (this.taskQueue.length > 0) {
          setTimeout(() => this.processNextTask(), 100)
        }
        return
      }

      // 防重打：同一单据在时间窗内重复进入队列时直接跳过（避免网络重试造成重复出纸）
      const duplicateKey = this.duplicateKey(this.currentTask)
      if (duplicateKey && this.isDuplicate(duplicateKey)) {
        this.completeTask(this.currentTask, '重复打印已跳过')
        this.currentTask = null
        this.isProcessing = false
        this.persistTasks()
        if (this.config.autoPrint && this.taskQueue.length > 0) {
          setTimeout(() => this.processNextTask(), 1000)
        }
        return
      }

      let result: { success: boolean; printerName: string; error?: string } | null = null

      // PDF 模式：服务端已定版，客户端只负责送打印机；失败时回落 HTML
      if (this.config.outputMode === 'pdf' && this.currentTask.taskId && this.currentTask.pdfUrl) {
        const pdfUrl = this.buildTaskPdfUrl(this.currentTask)
        if (pdfUrl) {
          try {
            result = await PrinterService.printPdfFromUrl(
              this.currentTask.id,
              pdfUrl,
              {
                copies: this.currentTask.copies,
                printerName: this.currentTask.printerName
              }
            )
            if (!result.success) {
              console.warn('[TaskService] PDF 打印失败，回落到 HTML:', result.error)
              result = null
            }
          } catch (error: any) {
            console.warn('[TaskService] PDF 下载/打印失败，回落到 HTML:', error?.message || error)
            result = null
          }
        }
      }

      if (!result) {
        if (!htmlContent) {
          throw new Error('没有可打印的内容')
        }
        result = await PrinterService.printHTML(
          this.currentTask.id,
          htmlContent,
          {
            copies: this.currentTask.copies,
            silent: true,
            // 远程打印指定目标打印机；找不到时 PrinterService 回落默认并回传真实名称
            printerName: this.currentTask.printerName
          }
        )
      }

      // 记录实际使用的打印机（可能是回落后的默认打印机）
      this.currentTask.printerName = result.printerName

      if (result.success) {
        this.rememberPrint(duplicateKey)
        this.completeTask(this.currentTask, '打印完成')
      } else {
        this.handleTaskError(this.currentTask, result.error || '打印失败')
      }
    } catch (error: any) {
      this.handleTaskError(this.currentTask, error.message)
    }

    this.currentTask = null
    this.isProcessing = false
    this.persistTasks()

    if (this.config.autoPrint && this.taskQueue.length > 0) {
      setTimeout(() => this.processNextTask(), 1000)
    }
  }

  /**
   * 确认截图并继续打印
   */
  public async confirmScreenshotAndPrint(taskId: string): Promise<boolean> {
    const idx = this.waitingConfirmTasks.findIndex(t => t.id === taskId)
    if (idx === -1) return false

    const task = this.waitingConfirmTasks[idx]
    this.waitingConfirmTasks.splice(idx, 1)
    this.currentTask = task
    this.currentTask.status = 'printing'
    this.sendToRenderer('task-started', this.currentTask)

    try {
      let htmlContent = this.currentTask.content || ''
      if (!htmlContent && this.currentTask.templateJson && this.currentTask.dataJson) {
        htmlContent = renderTemplateToHtml(
          this.currentTask.templateJson,
          this.currentTask.dataJson
        )
      }

      let result: { success: boolean; printerName: string; error?: string } | null = null
      if (this.config.outputMode === 'pdf' && this.currentTask.taskId && this.currentTask.pdfUrl) {
        const pdfUrl = this.buildTaskPdfUrl(this.currentTask)
        if (pdfUrl) {
          try {
            result = await PrinterService.printPdfFromUrl(
              this.currentTask.id,
              pdfUrl,
              { copies: this.currentTask.copies, printerName: this.currentTask.printerName }
            )
            if (!result.success) result = null
          } catch {
            result = null
          }
        }
      }
      if (!result) {
        result = await PrinterService.printHTML(
          this.currentTask.id,
          htmlContent,
          {
            copies: this.currentTask.copies,
            silent: true,
            printerName: this.currentTask.printerName
          }
        )
      }
      this.currentTask.printerName = result.printerName

      if (result.success) {
        this.completeTask(this.currentTask, '截图已确认，打印完成')
      } else {
        this.handleTaskError(this.currentTask, result.error || '打印失败')
      }
    } catch (error: any) {
      this.handleTaskError(this.currentTask, error.message)
    }

    this.currentTask = null
    this.isProcessing = false
    this.persistTasks()

    if (this.config.autoPrint && this.taskQueue.length > 0) {
      setTimeout(() => this.processNextTask(), 1000)
    }

    return true
  }

  // ── 防重打 / PDF 任务 ───────────────────────────────────

  private duplicateKey(task: PrintTask): string {
    if (!this.config.repeatSpan || this.config.repeatSpan <= 0) return ''
    return String(task.documentNo || task.taskCode || task.id || '')
  }

  private isDuplicate(key: string): boolean {
    if (!key) return false
    const last = this.recentPrints.get(key)
    if (!last) return false
    return Date.now() - last < this.config.repeatSpan * 1000
  }

  private rememberPrint(key: string): void {
    if (!key) return
    this.recentPrints.set(key, Date.now())
    // 只保留最近 500 个键，避免长期运行膨胀
    if (this.recentPrints.size > 500) {
      const cutoff = Date.now() - 24 * 3600 * 1000
      for (const [k, ts] of this.recentPrints) {
        if (ts < cutoff) this.recentPrints.delete(k)
      }
    }
  }

  private getServerBaseUrl(): string {
    const raw = (this.store.get('serverUrl') as string)
      || (this.store.get('websocket.serverUrl') as string)
      || ''
    if (!raw) return ''
    return raw
      .replace(/^wss:/i, 'https:')
      .replace(/^ws:/i, 'http:')
      .replace(/\/ws(\/.*)?$/i, '')
      .replace(/\/+$/, '')
  }

  private buildTaskPdfUrl(task: PrintTask): string {
    if (!task.pdfUrl || !task.taskId) return ''
    const base = this.getServerBaseUrl()
    const clientId = this.store.get('auth.clientId') as number | undefined
    const authKey = this.store.get('auth.authKey') as string | undefined
    if (!base || !clientId || !authKey) return ''
    const sep = task.pdfUrl.includes('?') ? '&' : '?'
    return `${base}${task.pdfUrl}${sep}clientId=${clientId}&authKey=${encodeURIComponent(authKey)}`
  }

  private completeTask(task: PrintTask, message: string): void {
    task.status = 'completed'
    task.completeTime = Date.now()
    task.error = undefined
    this.completedTasks.push(task)
    this.sendToRenderer('task-completed', task)

    // 回传服务端：任务成功（含实际使用的打印机）
    void WebSocketService.reportTaskStatus(
      task.taskId,
      'COMPLETED',
      task.printerName
    )

    if (this.config.notifyOnComplete) {
      this.showNotification('打印完成', `${task.documentNo || task.taskCode} 已成功打印`)
    }
  }

  private handleTaskError(task: PrintTask, error: string): void {
    task.error = error

    if (task.retryCount < task.maxRetry) {
      task.retryCount++
      task.status = 'queued'
      this.sendToRenderer('task-retrying', { task, retryCount: task.retryCount })

      const timer = setTimeout(() => {
        this.retryTimers.delete(task.id)
        this.taskQueue.unshift(task)
        this.sortQueue()
        this.persistTasks()
        if (!this.isProcessing) this.processNextTask()
      }, this.config.retryInterval)

      this.retryTimers.set(task.id, timer)
    } else {
      task.status = 'failed'
      task.completeTime = Date.now()
      this.completedTasks.push(task)
      this.sendToRenderer('task-failed', task)

      // 只在本地重试耗尽后回报失败，避免与服务端自动重试叠加
      void WebSocketService.reportTaskStatus(
        task.taskId,
        'FAILED',
        task.printerName,
        error
      )

      if (this.config.notifyOnError) {
        this.showNotification('打印失败', `${task.documentNo || task.taskCode} 打印失败: ${error}`)
      }
    }
  }

  public cancelTask(taskId: string): boolean {
    const timer = this.retryTimers.get(taskId)
    if (timer) {
      clearTimeout(timer)
      this.retryTimers.delete(taskId)
    }

    const queueIndex = this.taskQueue.findIndex(t => t.id === taskId)
    if (queueIndex !== -1) {
      const task = this.taskQueue[queueIndex]
      task.status = 'cancelled'
      task.completeTime = Date.now()
      this.completedTasks.push(task)
      this.taskQueue.splice(queueIndex, 1)
      this.persistTasks()
      this.sendToRenderer('task-cancelled', task)
      return true
    }

    // 检查等待确认的任务
    const waitIdx = this.waitingConfirmTasks.findIndex(t => t.id === taskId)
    if (waitIdx !== -1) {
      const task = this.waitingConfirmTasks[waitIdx]
      task.status = 'cancelled'
      task.completeTime = Date.now()
      this.completedTasks.push(task)
      this.waitingConfirmTasks.splice(waitIdx, 1)
      this.persistTasks()
      this.sendToRenderer('task-cancelled', task)
      return true
    }

    if (this.currentTask && this.currentTask.id === taskId) {
      const task = this.currentTask
      task.status = 'cancelled'
      task.completeTime = Date.now()
      this.completedTasks.push(task)
      this.currentTask = null
      this.isProcessing = false
      this.persistTasks()
      this.sendToRenderer('task-cancelled', task)
      if (this.config.autoPrint && this.taskQueue.length > 0) {
        setTimeout(() => this.processNextTask(), 100)
      }
      return true
    }

    return false
  }

  public retryTask(taskId: string): boolean {
    const completedIndex = this.completedTasks.findIndex(t => t.id === taskId)
    if (completedIndex !== -1) {
      const task = this.completedTasks[completedIndex]
      if (task.status === 'failed' || task.status === 'cancelled') {
        task.status = 'pending'
        task.retryCount = 0
        task.error = undefined
        task.startTime = undefined
        task.completeTime = undefined
        this.completedTasks.splice(completedIndex, 1)
        this.taskQueue.push(task)
        this.sortQueue()
        this.persistTasks()
        this.sendToRenderer('task-retried', task)
        if (this.config.autoPrint && !this.isProcessing) this.processNextTask()
        return true
      }
    }
    return false
  }

  public getQueue(): PrintTask[] {
    return [...this.taskQueue]
  }

  public getCompletedTasks(): PrintTask[] {
    return [...this.completedTasks]
  }

  public getTask(taskId: string): PrintTask | null {
    return this.taskQueue.find(t => t.id === taskId)
      || this.waitingConfirmTasks.find(t => t.id === taskId)
      || this.completedTasks.find(t => t.id === taskId)
      || (this.currentTask && this.currentTask.id === taskId ? this.currentTask : null)
  }

  public getQueueLength(): number { return this.taskQueue.length }
  public clearCompleted(): void {
    this.completedTasks = []
    this.persistTasks()
    this.sendToRenderer('completed-cleared')
  }
  public pauseQueue(): void {
    this.config.autoPrint = false
    this.store.set('task.autoPrint', false)
    this.sendToRenderer('queue-paused')
  }
  public resumeQueue(): void {
    this.config.autoPrint = true
    this.store.set('task.autoPrint', true)
    this.sendToRenderer('queue-resumed')
    if (!this.isProcessing && this.taskQueue.length > 0) this.processNextTask()
  }

  private showNotification(title: string, body: string): void {
    if (this.mainWindow && !this.mainWindow.isDestroyed()) {
      this.mainWindow.webContents.send('show-notification', { title, body })
    }
  }

  private sendToRenderer(channel: string, data: any): void {
    if (this.mainWindow && !this.mainWindow.isDestroyed()) {
      this.mainWindow.webContents.send(channel, data)
    }
  }

  private setupIpcHandlers(): void {
    ipcMain.handle('task-add', async (_event, task: PrintTask) => {
      this.addTask(task)
      return { success: true, taskId: task.id }
    })
    ipcMain.handle('task-add-batch', async (_event, tasks: PrintTask[]) => {
      this.addTasks(tasks)
      return { success: true, count: tasks.length }
    })
    ipcMain.handle('task-server-push', async (_event, serverTask: any) => {
      this.handleServerTask(serverTask)
      return { success: true }
    })
    ipcMain.handle('task-cancel', async (_event, taskId: string) => ({ success: this.cancelTask(taskId) }))
    ipcMain.handle('task-retry', async (_event, taskId: string) => ({ success: this.retryTask(taskId) }))
    ipcMain.handle('task-get', async (_event, taskId: string) => this.getTask(taskId))
    ipcMain.handle('task-queue', async () => this.getQueue())
    ipcMain.handle('task-completed', async () => this.getCompletedTasks())
    ipcMain.handle('task-queue-length', async () => this.getQueueLength())
    ipcMain.handle('task-clear-completed', async () => { this.clearCompleted(); return { success: true } })
    ipcMain.handle('task-pause', async () => { this.pauseQueue(); return { success: true } })
    ipcMain.handle('task-resume', async () => { this.resumeQueue(); return { success: true } })
    ipcMain.handle('task-confirm-screenshot', async (_event, taskId: string) => ({
      success: await this.confirmScreenshotAndPrint(taskId)
    }))
    ipcMain.handle('task-config-update', async (_event, config: Partial<TaskQueueConfig>) => {
      Object.entries(config).forEach(([key, value]) => {
        const storeKey = key === 'outputMode'
          ? 'printOutputMode'
          : key === 'repeatSpan'
            ? 'repeatSpan'
            : `task.${key}`
        this.store.set(storeKey, value)
      })
      this.reloadConfig()
      return { success: true, config: this.config }
    })
    ipcMain.handle('task-config', async () => this.config)
    ipcMain.handle('task-status', async () => ({
      isProcessing: this.isProcessing,
      queueLength: this.taskQueue.length,
      completedCount: this.completedTasks.length,
      currentTask: this.currentTask
    }))
  }
}

export default new TaskService()
