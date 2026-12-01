import axios from 'axios'
import { authState, clearAuthSession } from '../stores/auth'

// 统一 Axios 实例（经 Vite 代理或云端网关访问 /api）
const http = axios.create({
  baseURL: '/api',
  timeout: 45000
})

// 请求拦截器：自动注入 JWT Token 与当前多租户门店 ID
http.interceptors.request.use((config) => {
  if (authState.token) {
    config.headers.Authorization = `Bearer ${authState.token}`
  }
  if (authState.currentStoreId) {
    config.headers['X-Store-Id'] = String(authState.currentStoreId)
  }
  return config
})

// 响应拦截器：统一解包 ApiResponse，遇到 401 自动清空登录态并跳转登录页
http.interceptors.response.use(
  (res) => {
    // 二进制文件流下载直接返回完整响应
    if (res.config.responseType === 'blob') {
      return res.data
    }
    const body = res.data
    if (body && typeof body === 'object' && 'code' in body && 'data' in body) {
      if (body.code === 401) {
        handleUnauthorized()
        return Promise.reject(new Error(body.message || '登录已过期，请重新登录'))
      }
      if (body.code !== 200) {
        return Promise.reject(new Error(body.message || '请求处理失败'))
      }
      return body.data
    }
    return body
  },
  (err) => {
    if (err?.response?.status === 401) {
      handleUnauthorized()
      return Promise.reject(new Error(err?.response?.data?.message || '登录态已过期，请重新登录'))
    }
    const msg = err?.response?.data?.message || err.message || '网络异常，请检查后端 8080 端口是否启动'
    return Promise.reject(new Error(msg))
  }
)

function handleUnauthorized() {
  clearAuthSession()
  if (typeof window !== 'undefined' && !window.location.pathname.startsWith('/login')) {
    window.location.href = '/login'
  }
}

export const api = {
  /** 获取系统运行状态（数据源/Redis/MaaS模式） */
  getSystemStatus: (): Promise<any> => http.get('/system/status'),

  /** 认证接口：注册、登录、一键演示登录 */
  register: (payload: Record<string, any>): Promise<any> => http.post('/auth/register', payload),
  login: (payload: { username: string; password: string }): Promise<any> => http.post('/auth/login', payload),
  demoLogin: (): Promise<any> => http.post('/auth/demo-login'),

  /** 个人中心接口：资料查询/编辑、修改密码 */
  getUserProfile: (): Promise<any> => http.get('/user/profile'),
  updateUserProfile: (payload: Record<string, any>): Promise<any> => http.put('/user/profile', payload),
  changePassword: (payload: { oldPassword: string; newPassword: string }): Promise<any> =>
    http.put('/user/password', payload),

  /** 多门店管理接口 */
  getStores: (): Promise<any[]> => http.get('/stores'),
  createStore: (payload: Record<string, any>): Promise<any> => http.post('/stores', payload),
  updateStore: (id: number, payload: Record<string, any>): Promise<any> => http.put(`/stores/${id}`, payload),
  deleteStore: (id: number): Promise<any> => http.delete(`/stores/${id}`),

  /** 模块1：经营诊断看板总览 */
  getDashboardOverview: (days = 30, forceRefresh = false): Promise<any> =>
    http.get('/dashboard/overview', { params: { days, forceRefresh } }),
  getAlerts: (marginThreshold = 25, forceRescan = false): Promise<any[]> =>
    http.get('/dashboard/alerts', { params: { marginThreshold, forceRescan } }),
  resolveAlert: (id: number): Promise<any> => http.post(`/dashboard/alerts/${id}/resolve`),
  getProducts: (): Promise<any[]> => http.get('/dashboard/products'),
  saveProduct: (payload: any): Promise<any> => http.post('/dashboard/products', payload),
  clearDashboardCache: (): Promise<any> => http.post('/dashboard/cache/clear'),
  exportDiagnosisReport: (days = 30, marginThreshold = 25): Promise<Blob> =>
    http.get('/dashboard/report', { params: { days, marginThreshold }, responseType: 'blob' }),

  /** 模块1：数据接入与当前门店脱敏数据集重置 */
  importCsv: (file: File): Promise<any> => {
    const formData = new FormData()
    formData.append('file', file)
    return http.post('/data/import-csv', formData, {
      headers: { 'Content-Type': 'multipart/form-data' }
    })
  },
  initDemoData: (): Promise<any> => http.post('/data/init-demo'),

  /** 模块2：安全可控 Text-to-SQL 对话分析 */
  askAi: (question: string, sessionId: string): Promise<any> =>
    http.post('/ai/ask', { question, sessionId }),
  getAiLogs: (): Promise<any[]> => http.get('/ai/logs'),
  getAiMetrics: (): Promise<any> => http.get('/ai/metrics'),

  /** 模块3：多因子智能备货 */
  generateRestock: (payload: { planDate: string; weatherFactor: string; isHoliday: boolean }): Promise<any> =>
    http.post('/restock/generate', payload),
  getRestockHistory: (): Promise<any[]> => http.get('/restock/history'),

  /** 模块3：一键 AI 营销方案 */
  generateMarketing: (payload: { skuCode: string; campaignGoal: string; channel: string }): Promise<any> =>
    http.post('/marketing/generate', payload),
  getMarketingList: (): Promise<any[]> => http.get('/marketing/list')
}
