import { reactive, computed } from 'vue'

/** 用户基础资料类型 */
export interface UserProfile {
  id: number
  username: string
  nickname: string
  phone?: string
  email?: string
  role?: string
  /** RBAC 权限角色编码（ADMIN 平台管理员 / OWNER 门店主理人） */
  roleCode?: 'ADMIN' | 'OWNER' | string
  avatarKey?: string
  bio?: string
  status?: number
  storeCount?: number
  totalAiQuestions?: number
  createdAt?: string
}

/** 门店信息类型 */
export interface StoreItem {
  id: number
  ownerUserId: number
  storeName: string
  industryType: string
  city?: string
  address?: string
  contactPhone?: string
  businessHours?: string
  marginThreshold?: number
  status?: number
}

const STORAGE_TOKEN = 'smartshop_token'
const STORAGE_USER = 'smartshop_user'
const STORAGE_STORES = 'smartshop_stores'
const STORAGE_STORE_ID = 'smartshop_current_store_id'

function readJson<T>(key: string, fallback: T): T {
  try {
    const raw = localStorage.getItem(key)
    return raw ? (JSON.parse(raw) as T) : fallback
  } catch {
    return fallback
  }
}

function readStoreId(): number | null {
  const raw = localStorage.getItem(STORAGE_STORE_ID)
  if (!raw) return null
  const num = Number(raw)
  return Number.isFinite(num) && num > 0 ? num : null
}

/**
 * 全局轻量响应式认证与多门店状态管理（持久化到 localStorage）。
 */
export const authState = reactive({
  token: localStorage.getItem(STORAGE_TOKEN) || '',
  user: readJson<UserProfile | null>(STORAGE_USER, null),
  stores: readJson<StoreItem[]>(STORAGE_STORES, []),
  currentStoreId: readStoreId() as number | null,
  /** 门店切换版本号，用于驱动当前视图重新拉取数据 */
  storeVersion: 0,
  /** 当前门店待处理经营异常告警数（全应用实时同步角标） */
  alertCount: 0,
  /** 告警状态变更版本号（通知弹窗与诊断大屏双向实时同步） */
  alertSyncVersion: 0
})

export function setAlertCount(count: number) {
  authState.alertCount = Math.max(0, Number.isFinite(count) ? count : 0)
}

export function bumpAlertSync() {
  authState.alertSyncVersion += 1
}

export const isAuthenticated = computed(() => Boolean(authState.token))

/** 当前登录用户是否为平台超级管理员（ADMIN） */
export const isAdmin = computed(() => authState.user?.roleCode === 'ADMIN')

export const currentStore = computed<StoreItem | null>(() => {
  if (!authState.stores.length) return null
  return authState.stores.find((s) => s.id === authState.currentStoreId) || authState.stores[0]
})

/** 写入完整登录会话（登录/注册/演示登录后调用） */
export function setAuthSession(payload: {
  token: string
  user: UserProfile
  stores: StoreItem[]
  currentStoreId?: number | null
}) {
  authState.token = payload.token || ''
  authState.user = payload.user || null
  authState.stores = Array.isArray(payload.stores) ? payload.stores : []
  const targetId =
    payload.currentStoreId ??
    (authState.stores.length > 0 ? authState.stores[0].id : null)
  authState.currentStoreId = targetId
  authState.storeVersion += 1

  localStorage.setItem(STORAGE_TOKEN, authState.token)
  localStorage.setItem(STORAGE_USER, JSON.stringify(authState.user))
  localStorage.setItem(STORAGE_STORES, JSON.stringify(authState.stores))
  if (targetId != null) {
    localStorage.setItem(STORAGE_STORE_ID, String(targetId))
  } else {
    localStorage.removeItem(STORAGE_STORE_ID)
  }
}

/** 切换当前操作门店 */
export function setCurrentStore(storeId: number) {
  if (authState.currentStoreId === storeId) return
  authState.currentStoreId = storeId
  authState.storeVersion += 1
  localStorage.setItem(STORAGE_STORE_ID, String(storeId))
}

/** 更新用户个人资料缓存 */
export function updateUserProfileCache(user: UserProfile) {
  authState.user = user
  localStorage.setItem(STORAGE_USER, JSON.stringify(user))
}

/** 更新名下门店列表缓存 */
export function setStoresCache(stores: StoreItem[], preferredStoreId?: number | null) {
  authState.stores = Array.isArray(stores) ? stores : []
  localStorage.setItem(STORAGE_STORES, JSON.stringify(authState.stores))

  const exists = authState.stores.some((s) => s.id === authState.currentStoreId)
  if (preferredStoreId && authState.stores.some((s) => s.id === preferredStoreId)) {
    authState.currentStoreId = preferredStoreId
    authState.storeVersion += 1
    localStorage.setItem(STORAGE_STORE_ID, String(preferredStoreId))
  } else if (!exists) {
    const fallbackId = authState.stores.length > 0 ? authState.stores[0].id : null
    authState.currentStoreId = fallbackId
    authState.storeVersion += 1
    if (fallbackId != null) {
      localStorage.setItem(STORAGE_STORE_ID, String(fallbackId))
    } else {
      localStorage.removeItem(STORAGE_STORE_ID)
    }
  }
}

/** 退出登录并清理本地持久化状态（不递增 storeVersion，避免已退出时触发原页面重挂载报错） */
export function clearAuthSession() {
  authState.token = ''
  authState.user = null
  authState.stores = []
  authState.currentStoreId = null
  authState.alertCount = 0

  localStorage.removeItem(STORAGE_TOKEN)
  localStorage.removeItem(STORAGE_USER)
  localStorage.removeItem(STORAGE_STORES)
  localStorage.removeItem(STORAGE_STORE_ID)
}
