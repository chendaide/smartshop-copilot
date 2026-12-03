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
  /** 获取系统运行状态（数据源/Redis/MaaS真实运行态，支持按需触发 Redis 复检） */
  getSystemStatus: (reprobe = false): Promise<any> =>
    http.get('/system/status', { params: reprobe ? { reprobe: true } : {} }),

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

  /** 模块1：AI 异构账单智能识别与零代码自适应清洗（Smart ETL） */
  inferMapping: (payload: {
    fileName: string
    headers: string[]
    sampleRows: string[][]
  }): Promise<any> => http.post('/data/infer-mapping', payload),
  importMappedData: (payload: {
    fileName: string
    mapping: Record<string, string>
    options: {
      alignDatesToRecent: boolean
      clearExisting: boolean
      defaultCostRatePct: number
      costMode?: 'auto' | 'total' | 'unit'
      appendBatchId?: number
      isFinalChunk?: boolean
      referenceMaxDate?: string
    }
    rows: Record<string, string>[]
  }): Promise<any> => http.post('/data/import-mapped', payload, { timeout: 120000 }),

  /** 模块1：数据接入与当前门店脱敏数据集重置 */
  importCsv: (file: File): Promise<any> => {
    const formData = new FormData()
    formData.append('file', file)
    return http.post('/data/import-csv', formData, {
      headers: { 'Content-Type': 'multipart/form-data' }
    })
  },
  initDemoData: (): Promise<any> => http.post('/data/init-demo'),

  /** 能力 A：门店级账单导入批次审计、单批次撤销与一键清空 */
  getImportBatches: (): Promise<any[]> => http.get('/data/batches'),
  rollbackImportBatch: (batchId: number): Promise<any> => http.post(`/data/batches/${batchId}/rollback`),
  clearStoreData: (): Promise<any> => http.post('/data/clear-store-data'),

  /** 能力 B：平台超级管理员治理接口（仅 ADMIN 可调用） */
  getAdminOverview: (): Promise<any> => http.get('/admin/overview'),
  getAdminUsers: (keyword = ''): Promise<any[]> =>
    http.get('/admin/users', { params: keyword ? { keyword } : {} }),
  updateAdminUserStatus: (id: number, status: number): Promise<any> =>
    http.put(`/admin/users/${id}/status`, { status }),
  resetAdminUserPassword: (id: number, newPassword: string): Promise<any> =>
    http.post(`/admin/users/${id}/reset-password`, { newPassword }),
  deleteAdminUser: (id: number): Promise<any> =>
    http.delete(`/admin/users/${id}`),
  getAdminStores: (params?: { keyword?: string; status?: number | '' }): Promise<any[]> => {
    const query: Record<string, any> = {}
    if (params?.keyword) query.keyword = params.keyword
    if (params?.status !== '' && params?.status !== undefined && params?.status !== null) {
      query.status = params.status
    }
    return http.get('/admin/stores', { params: query })
  },
  clearAdminStoreData: (storeId: number): Promise<any> =>
    http.post(`/admin/stores/${storeId}/clear-data`),
  archiveAdminStore: (storeId: number): Promise<any> =>
    http.delete(`/admin/stores/${storeId}`),
  getAdminBatches: (params?: { keyword?: string; status?: number | ''; limit?: number }): Promise<any[]> => {
    const query: Record<string, any> = {}
    if (params?.keyword) query.keyword = params.keyword
    if (params?.status !== '' && params?.status !== undefined && params?.status !== null) {
      query.status = params.status
    }
    if (params?.limit) query.limit = params.limit
    return http.get('/admin/batches', { params: query })
  },
  rollbackAdminBatch: (batchId: number): Promise<any> =>
    http.post(`/admin/batches/${batchId}/rollback`),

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
  generateMarketing: (payload: {
    skuCode: string
    campaignGoal: string
    channel: string
    anchorSkuCode?: string
  }): Promise<any> => http.post('/marketing/generate', payload),
  getMarketingList: (): Promise<any[]> => http.get('/marketing/list')
}
