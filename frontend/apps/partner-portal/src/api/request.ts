import axios from 'axios'
import { message } from 'ant-design-vue'

const TOKEN_KEY = 'partner_token'

export function getPartnerToken(): string {
  return localStorage.getItem(TOKEN_KEY) || ''
}

export function setPartnerToken(token: string) {
  if (token) localStorage.setItem(TOKEN_KEY, token)
  else localStorage.removeItem(TOKEN_KEY)
}

function redirectToLogin() {
  setPartnerToken('')
  localStorage.removeItem('partner_profile')
  // 门户可能挂在 /partner/ 子路径下，必须基于 Vite base 计算登录地址
  const base = import.meta.env.BASE_URL || '/'
  const loginPath = `${base.replace(/\/$/, '')}/login`
  if (window.location.pathname !== loginPath) {
    window.location.href = loginPath
  }
}

const service = axios.create({
  baseURL: '/api/partner',
  timeout: 30000,
  headers: { 'Content-Type': 'application/json' }
})

service.interceptors.request.use((config) => {
  const token = getPartnerToken()
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

service.interceptors.response.use(
  (response) => {
    const body = response.data
    if (Array.isArray(body)) return body
    if (body && typeof body === 'object' && 'records' in body && 'total' in body) return body
    const { code, message: msg, data } = body || {}
    if (code === 200 || code === '200' || code === 0) return data
    if (code === 401) {
      message.error(msg || '登录已过期，请重新登录')
      redirectToLogin()
      return Promise.reject(new Error(msg || '登录已过期'))
    }
    message.error(msg || '请求失败')
    return Promise.reject(new Error(msg || '请求失败'))
  },
  (error) => {
    const status = error.response?.status
    const serverMsg = error.response?.data?.message || error.message
    if (status === 401) {
      message.error(serverMsg || '登录已过期，请重新登录')
      redirectToLogin()
    } else {
      message.error(serverMsg || '网络异常，请稍后重试')
    }
    return Promise.reject(error)
  }
)

export const portalRequest = {
  get<T = any>(url: string, params?: any): Promise<T> {
    return service.get(url, { params }) as Promise<T>
  },
  post<T = any>(url: string, data?: any): Promise<T> {
    return service.post(url, data) as Promise<T>
  }
}

export default service
