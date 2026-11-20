import { app } from 'electron'
import http from 'http'
import https from 'https'
import fs from 'fs'
import crypto from 'crypto'
import { WebSocketServer, WebSocket } from 'ws'
import Store from 'electron-store'
import ElectronLog from 'electron-log'
import PrinterService from './printer'

/**
 * 本地打印服务（对标生产级打印助手的本地 Web 服务）。
 *
 * 浏览器页面不需要经过云端任务队列，直接对本机发起：
 *   GET  http://127.0.0.1:17901/health
 *   GET  http://127.0.0.1:17901/printers      （需要 token）
 *   POST http://127.0.0.1:17901/print         （需要 token）
 *   WS   ws://127.0.0.1:17901/ws?token=...    （需要 token）
 *
 * 安全边界：
 *   - 默认只绑定 127.0.0.1，不对局域网开放；
 *   - 除 /health 外都要求 token；
 *   - token 由客户端生成并保存在本机 electron-store，可在设置页复制；
 *   - 配置了 localCertPath/localKeyPath 时自动升级为 HTTPS/WSS，解决 HTTPS 页面混合内容限制。
 */
class LocalPrintServer {
  private store = new Store()
  private server: http.Server | https.Server | null = null
  private wss: WebSocketServer | null = null
  private clients = new Set<WebSocket>()
  private running = false
  private lastError = ''
  private actualPort = 0
  private secure = false

  public getConfig() {
    // 环境变量只用于本机联调/运维排障；正常使用仍以设置页保存的配置为准
    const envEnabled = process.env.LOCAL_PRINT_ENABLED
    return {
      enabled: envEnabled === '1' || envEnabled === 'true'
        || Boolean(this.store.get('localPrintEnabled', false)),
      host: '127.0.0.1',
      port: Number(process.env.LOCAL_PRINT_PORT) || Number(this.store.get('localPrintPort', 17901)) || 17901,
      token: process.env.LOCAL_PRINT_TOKEN || this.ensureToken(),
      certPath: String(this.store.get('localCertPath', '') || ''),
      keyPath: String(this.store.get('localKeyPath', '') || '')
    }
  }

  public ensureToken(): string {
    let token = this.store.get('localPrintToken') as string
    if (!token) {
      token = crypto.randomBytes(18).toString('hex')
      this.store.set('localPrintToken', token)
    }
    return token
  }

  public setToken(token: string): void {
    if (token && token.trim()) {
      this.store.set('localPrintToken', token.trim())
    }
  }

  public getStatus() {
    const cfg = this.getConfig()
    const protocol = this.secure ? 'https' : 'http'
    const wsProtocol = this.secure ? 'wss' : 'ws'
    const port = this.actualPort || cfg.port
    return {
      running: this.running,
      secure: this.secure,
      host: cfg.host,
      port,
      httpUrl: `${protocol}://${cfg.host}:${port}`,
      wsUrl: `${wsProtocol}://${cfg.host}:${port}/ws`,
      token: cfg.token,
      clients: this.clients.size,
      lastError: this.lastError
    }
  }

  public async start(): Promise<void> {
    if (this.running) return
    const cfg = this.getConfig()
    this.lastError = ''
    if (!cfg.enabled) {
      this.running = false
      return
    }

    const handler = (req: http.IncomingMessage, res: http.ServerResponse) =>
      void this.handleRequest(req, res)

    try {
      const useTls = this.canUseTls(cfg.certPath, cfg.keyPath)
      if (useTls) {
        this.server = https.createServer({
          cert: fs.readFileSync(cfg.certPath),
          key: fs.readFileSync(cfg.keyPath)
        }, handler)
      } else {
        this.server = http.createServer(handler)
      }
      this.secure = useTls
      this.wss = new WebSocketServer({ noServer: true })
      this.setupWebSocketUpgrade(this.wss, cfg.token)

      await new Promise<void>((resolve, reject) => {
        const srv = this.server!
        const onError = (err: Error) => {
          srv.off('listening', onListening)
          reject(err)
        }
        const onListening = () => {
          srv.off('error', onError)
          resolve()
        }
        srv.once('error', onError)
        srv.once('listening', onListening)
        srv.listen(cfg.port, cfg.host)
      })

      const addr = this.server.address()
      this.actualPort = typeof addr === 'object' && addr ? addr.port : cfg.port
      this.running = true
      ElectronLog.info(`[LocalPrintServer] 已启动 ${this.getStatus().httpUrl}（secure=${this.secure}）`)
    } catch (error: any) {
      this.lastError = error?.message || String(error)
      this.running = false
      await this.stop()
      ElectronLog.error('[LocalPrintServer] 启动失败', error)
    }
  }

  public async stop(): Promise<void> {
    for (const client of this.clients) {
      try { client.close() } catch { /* ignore */ }
    }
    this.clients.clear()
    if (this.wss) {
      try { this.wss.close() } catch { /* ignore */ }
      this.wss = null
    }
    if (this.server) {
      await new Promise<void>((resolve) => {
        try { this.server!.close(() => resolve()) } catch { resolve() }
      })
      this.server = null
    }
    this.running = false
  }

  public async restart(): Promise<void> {
    await this.stop()
    await this.start()
  }

  private canUseTls(certPath: string, keyPath: string): boolean {
    try {
      return Boolean(certPath && keyPath && fs.existsSync(certPath) && fs.existsSync(keyPath))
    } catch {
      return false
    }
  }

  private setupWebSocketUpgrade(wss: WebSocketServer, token: string): void {
    this.server!.on('upgrade', (req, socket, head) => {
      try {
        const url = new URL(req.url || '/', 'http://127.0.0.1')
        if (url.pathname !== '/ws' || url.searchParams.get('token') !== token) {
          socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n')
          socket.destroy()
          return
        }
        wss.handleUpgrade(req, socket, head, (ws) => {
          wss.emit('connection', ws, req)
        })
      } catch {
        socket.destroy()
      }
    })

    wss.on('connection', (ws: WebSocket) => {
      this.clients.add(ws)
      ws.on('close', () => this.clients.delete(ws))
      ws.on('error', () => this.clients.delete(ws))
      void this.sendWs(ws, { type: 'hello', version: app.getVersion() })
      ws.on('message', (raw) => void this.handleWsMessage(ws, raw.toString()))
    })
  }

  private async handleWsMessage(ws: WebSocket, raw: string): Promise<void> {
    let msg: any
    try {
      msg = JSON.parse(raw)
    } catch {
      await this.sendWs(ws, { type: 'error', message: '消息不是合法 JSON' })
      return
    }
    const type = String(msg.type || msg.eventname || msg.event || '')
    try {
      if (type === 'search_printer' || type === 'get_printers') {
        const printers = await PrinterService.getPrinters()
        const defaultPrinter = printers.find(p => p.isDefault)?.name || null
        await this.sendWs(ws, {
          type: 'printers',
          success: true,
          printers,
          defaultPrinter,
          deviceId: this.store.get('machineId', '') || ''
        })
        return
      }
      if (type === 'webprint_bill' || type === 'print') {
        const payload = msg.data || msg.payload || msg.message || msg
        const result = await this.printPayload(payload)
        await this.sendWs(ws, { type: 'print_result', ...result })
        return
      }
      await this.sendWs(ws, { type: 'error', message: `不支持的消息类型: ${type || '(空)'}` })
    } catch (error: any) {
      await this.sendWs(ws, { type: 'print_result', success: false, error: error?.message || String(error) })
    }
  }

  private sendWs(ws: WebSocket, payload: any): Promise<void> {
    return new Promise((resolve) => {
      if (ws.readyState !== WebSocket.OPEN) return resolve()
      ws.send(JSON.stringify(payload), () => resolve())
    })
  }

  private async handleRequest(req: http.IncomingMessage, res: http.ServerResponse): Promise<void> {
    this.setCors(req, res)
    if (req.method === 'OPTIONS') {
      res.writeHead(204)
      res.end()
      return
    }

    const url = new URL(req.url || '/', 'http://127.0.0.1')
    const token = this.getConfig().token

    if (req.method === 'GET' && url.pathname === '/health') {
      this.sendJson(res, 200, {
        ok: true,
        version: app.getVersion(),
        secure: this.secure,
        clients: this.clients.size
      })
      return
    }

    if (!this.authorized(req, url, token)) {
      this.sendJson(res, 401, { success: false, error: 'invalid token' })
      return
    }

    if (req.method === 'GET' && url.pathname === '/printers') {
      const printers = await PrinterService.getPrinters()
      this.sendJson(res, 200, {
        success: true,
        printers,
        defaultPrinter: printers.find(p => p.isDefault)?.name || null
      })
      return
    }

    if (req.method === 'POST' && url.pathname === '/print') {
      try {
        const body = await this.readJsonBody(req)
        const result = await this.printPayload(body)
        this.sendJson(res, result.success ? 200 : 500, result)
      } catch (error: any) {
        this.sendJson(res, 400, { success: false, error: error?.message || '请求体不合法' })
      }
      return
    }

    this.sendJson(res, 404, { success: false, error: 'not found' })
  }

  private authorized(req: http.IncomingMessage, url: URL, token: string): boolean {
    const headerToken = req.headers['x-print-token']
    const auth = String(req.headers.authorization || '')
    const queryToken = url.searchParams.get('token') || ''
    const bearer = auth.toLowerCase().startsWith('bearer ') ? auth.slice(7).trim() : ''
    return headerToken === token || bearer === token || queryToken === token
  }

  private setCors(req: http.IncomingMessage, res: http.ServerResponse): void {
    res.setHeader('Access-Control-Allow-Origin', req.headers.origin || '*')
    res.setHeader('Access-Control-Allow-Methods', 'GET,POST,OPTIONS')
    res.setHeader('Access-Control-Allow-Headers', 'Content-Type,X-Print-Token,Authorization')
    res.setHeader('Access-Control-Max-Age', '600')
  }

  private readJsonBody(req: http.IncomingMessage, limit = 25 * 1024 * 1024): Promise<any> {
    return new Promise((resolve, reject) => {
      const chunks: Buffer[] = []
      let size = 0
      req.on('data', (chunk: Buffer) => {
        size += chunk.length
        if (size > limit) {
          reject(new Error('请求体过大'))
          req.destroy()
          return
        }
        chunks.push(chunk)
      })
      req.on('end', () => {
        try {
          const text = Buffer.concat(chunks).toString('utf8')
          resolve(text ? JSON.parse(text) : {})
        } catch {
          reject(new Error('请求体不是合法 JSON'))
        }
      })
      req.on('error', reject)
    })
  }

  private sendJson(res: http.ServerResponse, status: number, body: any): void {
    const text = JSON.stringify(body)
    res.writeHead(status, {
      'Content-Type': 'application/json; charset=utf-8',
      'Content-Length': Buffer.byteLength(text)
    })
    res.end(text)
  }

  /** 打印一份本地请求：html / pdfBase64 / pdfUrl 三选一 */
  private async printPayload(payload: any): Promise<{ success: boolean; taskId: string; printerName?: string; error?: string }> {
    const taskId = String(payload?.taskId || payload?.taskid || `local-${Date.now()}`)
    const options = {
      printerName: payload?.printerName || payload?.printername,
      copies: Number(payload?.copies) || 1,
      paperSize: payload?.paperSize || payload?.papertype,
      orientation: payload?.orientation === 'landscape' || payload?.landscape === 1 || payload?.landscape === true
        ? 'landscape' as const
        : 'portrait' as const,
      scale: payload?.scale,
      monochrome: Boolean(payload?.monochrome)
    }

    if (payload?.pdfBase64) {
      const result = await PrinterService.printPdf(taskId, Buffer.from(payload.pdfBase64, 'base64'), options)
      return { success: result.success, taskId, printerName: result.printerName, error: result.error }
    }
    if (payload?.pdfUrl) {
      const result = await PrinterService.printPdfFromUrl(taskId, payload.pdfUrl, options)
      return { success: result.success, taskId, printerName: result.printerName, error: result.error }
    }
    if (payload?.html) {
      const result = await PrinterService.printHTML(taskId, payload.html, {
        copies: options.copies,
        printerName: options.printerName,
        pageSize: options.paperSize,
        landscape: options.orientation === 'landscape'
      })
      return { success: result.success, taskId, printerName: result.printerName, error: result.error }
    }
    return { success: false, taskId, error: '缺少 html / pdfBase64 / pdfUrl' }
  }
}

const instance = new LocalPrintServer()
export default instance
