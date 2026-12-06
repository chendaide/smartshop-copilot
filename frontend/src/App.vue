<template>
  <!-- 独立全屏页面模式（登录/注册页）：仅渲染极光背景与页面内容 -->
  <div v-if="isStandalonePage" class="standalone-shell">
    <div class="aurora-bg" aria-hidden="true">
      <span class="orb orb-blue"></span>
      <span class="orb orb-lavender"></span>
      <span class="orb orb-cyan"></span>
      <span class="orb orb-pink"></span>
      <span class="grain"></span>
    </div>
    <router-view />
  </div>

  <!-- 主应用工作台布局 -->
  <div v-else class="app-shell">
    <!-- 毛玻璃所需的炫彩柔光背景层（固定定位，不参与交互） -->
    <div class="aurora-bg" aria-hidden="true">
      <span class="orb orb-blue"></span>
      <span class="orb orb-lavender"></span>
      <span class="orb orb-cyan"></span>
      <span class="orb orb-pink"></span>
      <span class="grain"></span>
    </div>

    <!-- 移动端抽屉遮罩 -->
    <div v-if="mobileMenuOpen" class="mobile-mask" @click="mobileMenuOpen = false"></div>

    <!-- 左侧极简纯白导航栏（复刻参考图留白与薰衣草紫高亮风格） -->
    <aside class="sidebar" :class="{ open: mobileMenuOpen }">
      <div class="brand-header" @click="router.push('/dashboard')">
        <div class="brand-mark">
          <img :src="brandLogo" alt="智店副驾 Logo" class="brand-logo-img" />
        </div>
        <div class="brand-meta">
          <div class="brand-name">智店副驾</div>
          <div class="brand-tagline">Retail AI Copilot</div>
        </div>
      </div>

      <nav class="nav-menu" aria-label="主导航">
        <router-link
          v-for="item in menus"
          :key="item.path"
          :to="item.path"
          class="nav-link"
          active-class="is-active"
          @click="mobileMenuOpen = false"
        >
          <span class="nav-icon" aria-hidden="true" v-html="item.svg"></span>
          <span class="nav-text">{{ item.label }}</span>
          <span v-if="item.path === '/dashboard' && authState.alertCount > 0" class="nav-badge num-tabular">
            {{ authState.alertCount }}
          </span>
        </router-link>
      </nav>

      <!-- 底部云底座健康度 + 多门店快速切换卡 -->
      <div class="sidebar-footer">
        <div
          class="cloud-widget"
          @click="refreshStatus(true)"
          :title="cloudWidgetTooltip"
        >
          <div class="cloud-head">
            <span class="cloud-label">华为云底座</span>
            <span class="cloud-refresh">复检</span>
          </div>
          <div class="cloud-metric num-tabular">
            <strong>{{ onlineNodes }} / 3</strong>
            <span>{{ cloudHealthPct }}% 在线</span>
          </div>
          <div class="cloud-progress">
            <div class="cloud-progress-fill" :style="{ width: cloudHealthPct + '%' }"></div>
          </div>
          <div class="cloud-dots">
            <span class="dot-item">
              <i class="status-dot" :class="status.datasourceMode === 'RDS' ? 'dot-green' : 'dot-blue'"></i>
              {{ status.datasourceMode === 'RDS' ? 'RDS' : 'MySQL' }}
            </span>
            <span class="dot-item">
              <i
                class="status-dot"
                :class="
                  status.redisState === 'AVAILABLE'
                    ? 'dot-green'
                    : status.redisState === 'DEGRADED'
                      ? 'dot-red'
                      : 'dot-amber'
                "
              ></i>
              {{ status.redisState === 'AVAILABLE' ? 'Redis' : status.redisState === 'DEGRADED' ? 'Redis降级' : '直查' }}
            </span>
            <span class="dot-item">
              <i class="status-dot" :class="maasDotClass"></i>
              {{ maasDotLabel }}
            </span>
          </div>
          <div v-if="effectiveMaasRuntimeState === 'DEGRADED'" class="cloud-warn" :title="status.maasLastError">
            MaaS 最近调用降级：{{ status.maasLastError || '请核对区域地址与 Key' }}
          </div>
        </div>

        <!-- 门店快速切换与个人中心入口（点击弹出毛玻璃菜单） -->
        <el-popover
          ref="storePopoverRef"
          placement="top-start"
          :width="256"
          trigger="click"
          popper-class="store-switcher-popover"
        >
          <template #reference>
            <div class="profile-row is-clickable" title="点击切换门店或进入个人中心">
              <div class="profile-avatar">
                <img :src="userAvatarUrl" :alt="currentStore?.storeName || '门店头像'" class="profile-avatar-img" />
              </div>
              <div class="profile-info">
                <div class="profile-name-row">
                  <span class="profile-name">{{ currentStore?.storeName || (isAdmin ? '平台管理空间' : '未选择门店') }}</span>
                  <span v-if="isAdmin" class="admin-role-badge">ADMIN</span>
                </div>
                <div class="profile-sub">
                  {{ currentStore?.industryType || (isAdmin ? '超级管理员' : '多门店空间') }} · {{ authState.user?.nickname || authState.user?.username || '店长' }}
                </div>
              </div>
              <svg class="switcher-chevron" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
                <polyline points="6 9 12 15 18 9" />
              </svg>
            </div>
          </template>

          <div class="switcher-panel">
            <div class="switcher-section-label">切换在营门店 ({{ authState.stores.length }})</div>
            <div class="switcher-list">
              <button
                v-for="s in authState.stores"
                :key="s.id"
                type="button"
                class="switcher-item"
                :class="{ active: s.id === authState.currentStoreId }"
                @click="handleSwitchStore(s.id, s.storeName)"
              >
                <div class="sw-item-text">
                  <div class="sw-name">{{ s.storeName }}</div>
                  <div class="sw-meta">{{ s.industryType }} · {{ s.city || '门店' }}</div>
                </div>
                <svg v-if="s.id === authState.currentStoreId" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="#2563EB" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round">
                  <polyline points="20 6 9 17 4 12" />
                </svg>
              </button>
            </div>

            <div class="switcher-divider"></div>

            <button type="button" class="switcher-action" @click="goNewStore">
              <span>+ 新建门店</span>
            </button>
            <button type="button" class="switcher-action" @click="goProfile">
              <span>个人与门店设置</span>
            </button>
            <button type="button" class="switcher-action is-danger" @click="handleLogout">
              <span>退出登录</span>
            </button>
          </div>
        </el-popover>
      </div>
    </aside>

    <!-- 右侧纯净主内容区（统一滚动槽，保证顶栏与正文左右边界严格对齐） -->
    <div class="main-shell">
      <div class="main-inner">
        <header class="topbar">
        <div class="topbar-left">
          <button class="mobile-menu-btn" type="button" aria-label="展开导航" @click="mobileMenuOpen = !mobileMenuOpen">
            <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round">
              <line x1="4" y1="7" x2="20" y2="7" />
              <line x1="4" y1="12" x2="20" y2="12" />
              <line x1="4" y1="17" x2="20" y2="17" />
            </svg>
          </button>

          <!-- 全局搜索/快捷 AI 提问栏（复刻参考图顶部极简搜索输入） -->
          <form class="global-search" @submit.prevent="handleGlobalAsk">
            <svg class="search-icon" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
              <circle cx="11" cy="11" r="8" />
              <line x1="21" y1="21" x2="16.65" y2="16.65" />
            </svg>
            <input
              v-model="quickQuery"
              type="text"
              class="search-input"
              placeholder="搜索门店数据，或直接输入问题问 AI 副驾（回车直达）..."
            />
          </form>
        </div>

        <div class="topbar-right">
          <div class="store-chip" @click="goProfile" style="cursor: pointer" title="点击管理门店与个人设置">
            <span class="chip-muted">{{ currentStore?.industryType || '空间' }}</span>
            <span class="chip-value">{{ currentStore?.storeName || '华为云 AI 诊断空间' }}</span>
          </div>

          <button class="icon-btn" type="button" title="刷新云底座状态" @click="refreshStatus(true)">
            <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M21 12a9 9 0 1 1-2.64-6.36" />
              <polyline points="21 3 21 9 15 9" />
            </svg>
          </button>

          <!-- 经营异常通知中心弹窗 -->
          <el-popover
            ref="notifyPopoverRef"
            placement="bottom-end"
            :width="360"
            trigger="click"
            popper-class="notify-popover"
            @before-enter="loadNotificationAlerts(false)"
          >
            <template #reference>
              <button class="icon-btn" type="button" title="经营异常通知中心">
                <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                  <path d="M18 8A6 6 0 0 0 6 8c0 7-3 9-3 9h18s-3-2-3-9" />
                  <path d="M13.73 21a2 2 0 0 1-3.46 0" />
                </svg>
                <span v-if="authState.alertCount > 0" class="bell-dot"></span>
              </button>
            </template>

            <div class="notify-panel" v-loading="notifyLoading">
              <div class="notify-head">
                <div class="notify-title-wrap">
                  <span class="notify-title">经营异常通知</span>
                  <span v-if="authState.alertCount > 0" class="pill-badge pill-red notify-pill num-tabular">
                    {{ authState.alertCount }} 待处理
                  </span>
                  <span v-else class="pill-badge pill-green notify-pill">全部正常</span>
                </div>
                <button type="button" class="notify-rescan" :disabled="notifyLoading" @click="loadNotificationAlerts(true)">
                  {{ notifyLoading ? '扫描中...' : '重新扫描' }}
                </button>
              </div>

              <div v-if="!alertList.length" class="notify-empty">
                当前门店暂无经营异常告警，营收与毛利表现健康。
              </div>

              <div v-else class="notify-list">
                <div
                  v-for="item in alertList.slice(0, 8)"
                  :key="item.id"
                  class="notify-item"
                  :class="{ 'is-done': item.status === 1 }"
                >
                  <div class="notify-item-main" @click="goToAlertsSection">
                    <div class="notify-item-top">
                      <span
                        class="notify-sev-dot"
                        :class="item.status === 1 ? 'sev-done' : item.severity === 'HIGH' ? 'sev-high' : 'sev-mid'"
                      ></span>
                      <strong class="notify-target">{{ item.targetName || '门店经营指标' }}</strong>
                      <span class="notify-type">{{ item.alertType }}</span>
                    </div>
                    <div class="notify-desc">{{ item.description }}</div>
                  </div>
                  <button
                    v-if="item.status === 0"
                    type="button"
                    class="notify-resolve-btn"
                    @click.stop="handleQuickResolveAlert(item)"
                  >
                    已处理
                  </button>
                  <span v-else class="notify-done-tag">已闭环</span>
                </div>
              </div>

              <div class="notify-foot">
                <button type="button" class="notify-all-btn" @click="goToAlertsSection">
                  查看并定位到全部经营告警 →
                </button>
              </div>
            </div>
          </el-popover>

          <button class="btn-ink top-cta" type="button" @click="router.push('/ai-analyst')">
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
              <path d="M12 3l1.9 5.8a2 2 0 0 0 1.3 1.3L21 12l-5.8 1.9a2 2 0 0 0-1.3 1.3L12 21l-1.9-5.8a2 2 0 0 0-1.3-1.3L3 12l5.8-1.9a2 2 0 0 0 1.3-1.3L12 3z" />
            </svg>
            <span>问问 AI 副驾</span>
          </button>
        </div>
      </header>

        <main class="content-viewport">
          <div class="content-container">
            <!-- 仅在已登录态渲染受保护视图；绑定 storeVersion 键以便切换门店时自动刷新 -->
            <router-view v-if="isAuthenticated" :key="`${route.path}-${authState.storeVersion}`" />
          </div>
        </main>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from './api'
import {
  authState,
  bumpAlertSync,
  clearAuthSession,
  currentStore,
  isAdmin,
  isAuthenticated,
  setAlertCount,
  setCurrentStore,
  setStoresCache,
  updateUserProfileCache
} from './stores/auth'
import { resolveUserAvatarUrl } from './utils/avatars'

const brandLogo = '/brand-logo.png'
const userAvatarUrl = computed(() =>
  resolveUserAvatarUrl(authState.user?.avatarKey, currentStore.value?.industryType)
)

const router = useRouter()
const route = useRoute()
const mobileMenuOpen = ref(false)
const storePopoverRef = ref<{ hide?: () => void } | null>(null)
const notifyPopoverRef = ref<{ hide?: () => void } | null>(null)
const notifyLoading = ref(false)
const quickQuery = ref('')
const alertList = ref<any[]>([])

const isStandalonePage = computed(() => Boolean(route.meta.standalone))

// 统一线性 SVG 图标，遵循 ui-ux-pro-max 规范
const baseMenus = [
  {
    path: '/dashboard',
    label: '经营诊断',
    svg: '<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M3 3v18h18"/><path d="M7 14l4-4 4 3 5-6"/></svg>'
  },
  {
    path: '/ai-analyst',
    label: 'AI 副驾分析',
    svg: '<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z"/><path d="M9 10h.01"/><path d="M15 10h.01"/></svg>'
  },
  {
    path: '/restock',
    label: '智能备货',
    svg: '<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M21 16V8a2 2 0 0 0-1-1.73l-7-4a2 2 0 0 0-2 0l-7 4A2 2 0 0 0 3 8v8a2 2 0 0 0 1 1.73l7 4a2 2 0 0 0 2 0l7-4A2 2 0 0 0 21 16z"/><polyline points="3.27 6.96 12 12.01 20.73 6.96"/><line x1="12" y1="22.08" x2="12" y2="12"/></svg>'
  },
  {
    path: '/marketing',
    label: 'AI 营销工坊',
    svg: '<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M12 2L15 8.5L22 9.5L17 14.5L18.2 21.5L12 18.2L5.8 21.5L7 14.5L2 9.5L9 8.5L12 2Z"/></svg>'
  },
  {
    path: '/data-import',
    label: '数据接入',
    svg: '<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><ellipse cx="12" cy="5" rx="9" ry="3"/><path d="M21 12c0 1.66-4 3-9 3s-9-1.34-9-3"/><path d="M3 5v14c0 1.66 4 3 9 3s9-1.34 9-3V5"/></svg>'
  },
  {
    path: '/profile',
    label: '个人与门店',
    svg: '<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2"/><circle cx="12" cy="7" r="4"/></svg>'
  }
]

const adminMenuItem = {
  path: '/admin',
  label: '平台管理',
  svg: '<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z"/><path d="M9 12l2 2 4-4"/></svg>'
}

// 仅当当前账号具备 ADMIN 权限时展示「平台管理」菜单项
const menus = computed(() => (isAdmin.value ? [...baseMenus, adminMenuItem] : baseMenus))

const status = ref<any>({
  datasourceMode: 'LOCAL',
  redisState: 'DISABLED',
  maasMode: 'MOCK',
  maasRuntimeState: 'MOCK',
  maasModel: 'DeepSeek-V3',
  maasEndpoint: '',
  maasLastError: null,
  maasLastCallAt: null,
  maasSuccessCount: 0,
  maasFailureCount: 0
})

const effectiveMaasRuntimeState = computed(() => {
  if (status.value.maasRuntimeState) return status.value.maasRuntimeState
  return status.value.maasMode === 'REAL' ? 'READY' : 'MOCK'
})

const maasDotClass = computed(() => {
  switch (effectiveMaasRuntimeState.value) {
    case 'HEALTHY':
      return 'dot-green'
    case 'READY':
      return 'dot-blue'
    case 'DEGRADED':
      return 'dot-red'
    default:
      return 'dot-lavender'
  }
})

const maasDotLabel = computed(() => {
  switch (effectiveMaasRuntimeState.value) {
    case 'HEALTHY':
      return 'MaaS'
    case 'READY':
      return 'MaaS待调'
    case 'DEGRADED':
      return 'MaaS降级'
    default:
      return '语义引擎'
  }
})

const cloudWidgetTooltip = computed(() => {
  const parts = [
    `数据库：${status.value.datasourceMode || 'LOCAL'}`,
    `Redis：${status.value.redisState || 'DISABLED'}`,
    `MaaS：${effectiveMaasRuntimeState.value}（模型 ${status.value.maasModel || '-'}）`
  ]
  if (status.value.maasEndpoint) {
    parts.push(`接入点：${status.value.maasEndpoint}`)
  }
  if (status.value.maasLastCallAt) {
    parts.push(
      `最近调用：${status.value.maasLastCallAt}（成功 ${status.value.maasSuccessCount ?? 0} / 降级 ${status.value.maasFailureCount ?? 0}）`
    )
  }
  if (status.value.maasLastError) {
    parts.push(`最近异常：${status.value.maasLastError}`)
  }
  parts.push('点击立即复检')
  return parts.join('\n')
})

const onlineNodes = computed(() => {
  let count = 1
  if (status.value.redisState === 'AVAILABLE') count += 1
  // 只有已配置且未处于降级态时计入在线；最近调用失败降级时不虚标在线
  if (effectiveMaasRuntimeState.value === 'HEALTHY' || effectiveMaasRuntimeState.value === 'READY') count += 1
  return count
})

const cloudHealthPct = computed(() => Math.round((onlineNodes.value / 3) * 100))

const syncUserAndStores = async () => {
  if (!isAuthenticated.value) return
  try {
    const [profile, stores] = await Promise.all([api.getUserProfile(), api.getStores()])
    updateUserProfileCache(profile)
    setStoresCache(stores)
  } catch {
    // 401 已由拦截器处理
  }
}

const refreshStatus = async (showTip = false) => {
  try {
    status.value = await api.getSystemStatus(showTip)
    if (isAuthenticated.value && authState.currentStoreId) {
      const threshold = Number(currentStore.value?.marginThreshold ?? 25)
      const alerts: any = await api.getAlerts(threshold, false)
      if (Array.isArray(alerts)) {
        alertList.value = alerts
        setAlertCount(alerts.filter((a: any) => a.status === 0).length)
      }
    } else {
      alertList.value = []
      setAlertCount(0)
    }
    if (showTip) {
      if (effectiveMaasRuntimeState.value === 'DEGRADED') {
        ElMessage.warning(`云底座已复检：MaaS 最近一次调用发生降级（${status.value.maasLastError || '请检查接入点与 Key'}）`)
      } else {
        ElMessage.success('华为云底座运行态已复检刷新')
      }
    }
  } catch {
    // 后端未启动时保持默认展示
  }
}

const loadNotificationAlerts = async (forceRescan = false) => {
  if (!isAuthenticated.value || !authState.currentStoreId) {
    alertList.value = []
    setAlertCount(0)
    return
  }
  notifyLoading.value = true
  try {
    const threshold = Number(currentStore.value?.marginThreshold ?? 25)
    const alerts: any = await api.getAlerts(threshold, forceRescan)
    if (Array.isArray(alerts)) {
      alertList.value = alerts
      setAlertCount(alerts.filter((a: any) => a.status === 0).length)
    }
    if (forceRescan) {
      bumpAlertSync()
      ElMessage.success('已完成最新经营异常扫描')
    }
  } catch (err: any) {
    ElMessage.error(err?.message || '拉取经营异常通知失败')
  } finally {
    notifyLoading.value = false
  }
}

const handleQuickResolveAlert = async (item: any) => {
  try {
    await api.resolveAlert(item.id)
    item.status = 1
    setAlertCount(alertList.value.filter((a: any) => a.status === 0).length)
    bumpAlertSync()
    ElMessage.success('已标记该告警为已处理')
  } catch (err: any) {
    ElMessage.error(err?.message || '标记告警失败')
  }
}

const goToAlertsSection = async () => {
  notifyPopoverRef.value?.hide()
  if (route.path !== '/dashboard') {
    await router.push('/dashboard')
    await nextTick()
    setTimeout(() => {
      document.getElementById('alerts-section')?.scrollIntoView({ behavior: 'smooth', block: 'start' })
    }, 180)
  } else {
    document.getElementById('alerts-section')?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  }
}

const handleSwitchStore = (storeId: number, storeName: string) => {
  storePopoverRef.value?.hide()
  if (storeId === authState.currentStoreId) return
  setCurrentStore(storeId)
  ElMessage.success(`已切换至「${storeName}」`)
  refreshStatus(false)
}

const goNewStore = () => {
  storePopoverRef.value?.hide()
  router.push({ path: '/profile', query: { tab: 'stores', action: 'new-store' } })
}

const goProfile = () => {
  storePopoverRef.value?.hide()
  router.push('/profile')
}

const handleLogout = () => {
  storePopoverRef.value?.hide()
  notifyPopoverRef.value?.hide()
  alertList.value = []
  clearAuthSession()
  ElMessage.success('已安全退出登录')
  router.replace('/login')
}

const handleGlobalAsk = () => {
  const q = quickQuery.value.trim()
  if (!q) {
    router.push('/ai-analyst')
    return
  }
  quickQuery.value = ''
  router.push({ path: '/ai-analyst', query: { q } })
}

watch(
  () => authState.token,
  (token) => {
    if (token) {
      syncUserAndStores()
      refreshStatus(false)
    }
  }
)

const handleExternalStatusRefresh = () => {
  refreshStatus(false)
}

onMounted(() => {
  syncUserAndStores()
  refreshStatus(false)
  window.addEventListener('smartshop:refresh-status', handleExternalStatusRefresh)
})

onBeforeUnmount(() => {
  window.removeEventListener('smartshop:refresh-status', handleExternalStatusRefresh)
})
</script>

<style scoped>
.standalone-shell {
  position: relative;
  min-height: 100vh;
  width: 100%;
  isolation: isolate;
}

.app-shell {
  position: relative;
  display: flex;
  height: 100vh;
  width: 100%;
  padding: 14px;
  gap: 14px;
  background: var(--bg-base);
  overflow: hidden;
  isolation: isolate;
}

/* ===== 炫彩柔光背景（玻璃折射的“光源”） ===== */
.aurora-bg {
  position: fixed;
  inset: 0;
  z-index: -1;
  overflow: hidden;
  pointer-events: none;
  background:
    radial-gradient(1200px 600px at 12% -10%, rgba(191, 219, 254, 0.9), transparent 60%),
    radial-gradient(900px 600px at 110% 10%, rgba(221, 214, 254, 0.85), transparent 60%),
    linear-gradient(160deg, #eef2fb 0%, #f3f0fd 45%, #eaf4fb 100%);
}

.orb {
  position: absolute;
  border-radius: 50%;
  filter: blur(70px);
  opacity: 0.7;
  animation: orb-float 22s ease-in-out infinite alternate;
}

.orb-blue {
  width: 520px;
  height: 520px;
  left: 18%;
  top: -140px;
  background: radial-gradient(circle, #60a5fa 0%, rgba(96, 165, 250, 0) 70%);
}

.orb-lavender {
  width: 600px;
  height: 600px;
  right: -120px;
  top: 22%;
  background: radial-gradient(circle, #a78bfa 0%, rgba(167, 139, 250, 0) 70%);
  animation-delay: -6s;
}

.orb-cyan {
  width: 460px;
  height: 460px;
  left: -120px;
  bottom: -120px;
  background: radial-gradient(circle, #67e8f9 0%, rgba(103, 232, 249, 0) 70%);
  opacity: 0.5;
  animation-delay: -11s;
}

.orb-pink {
  width: 420px;
  height: 420px;
  left: 48%;
  bottom: -160px;
  background: radial-gradient(circle, #f9a8d4 0%, rgba(249, 168, 212, 0) 70%);
  opacity: 0.38;
  animation-delay: -16s;
}

/* 细微噪点，提升玻璃质感 */
.grain {
  position: absolute;
  inset: 0;
  opacity: 0.05;
  background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='160' height='160'%3E%3Cfilter id='n'%3E%3CfeTurbulence type='fractalNoise' baseFrequency='0.9' numOctaves='2' stitchTiles='stitch'/%3E%3C/filter%3E%3Crect width='100%25' height='100%25' filter='url(%23n)'/%3E%3C/svg%3E");
}

@keyframes orb-float {
  0% { transform: translate3d(0, 0, 0) scale(1); }
  50% { transform: translate3d(40px, 30px, 0) scale(1.08); }
  100% { transform: translate3d(-30px, 50px, 0) scale(0.96); }
}

/* ===== 悬浮玻璃侧边栏 ===== */
.sidebar {
  width: 236px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  padding: 22px 14px 18px;
  border-radius: 22px;
  background: rgba(255, 255, 255, 0.55);
  backdrop-filter: blur(24px) saturate(180%);
  -webkit-backdrop-filter: blur(24px) saturate(180%);
  border: 1px solid rgba(255, 255, 255, 0.75);
  box-shadow: 0 10px 40px rgba(31, 52, 120, 0.08), inset 0 1px 0 rgba(255, 255, 255, 0.9);
  z-index: 40;
}

.brand-header {
  display: flex;
  align-items: center;
  gap: 11px;
  padding: 2px 10px 24px;
  cursor: pointer;
}

.brand-mark {
  width: 38px;
  height: 38px;
  border-radius: 11px;
  overflow: hidden;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  border: 1px solid rgba(255, 255, 255, 0.85);
  box-shadow: 0 8px 18px rgba(37, 99, 235, 0.24), 0 2px 6px rgba(15, 23, 42, 0.14);
  transition: transform 0.22s ease, box-shadow 0.22s ease;
}

.brand-header:hover .brand-mark {
  transform: translateY(-1px) scale(1.03);
  box-shadow: 0 10px 22px rgba(37, 99, 235, 0.32), 0 2px 8px rgba(15, 23, 42, 0.18);
}

.brand-logo-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.brand-name {
  font-size: 16px;
  font-weight: 800;
  color: var(--ink-primary);
  letter-spacing: -0.02em;
  line-height: 1.2;
}

.brand-tagline {
  font-size: 11px;
  color: var(--ink-muted);
  margin-top: 2px;
  letter-spacing: 0.02em;
}

.nav-menu {
  display: flex;
  flex-direction: column;
  gap: 4px;
  flex: 1;
}

.nav-link {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 14px;
  border-radius: 12px;
  border: 1px solid transparent;
  color: var(--ink-secondary);
  text-decoration: none;
  font-size: 14px;
  font-weight: 500;
  cursor: pointer;
  transition: background-color 0.2s ease, color 0.2s ease, border-color 0.2s ease, box-shadow 0.2s ease;
}

.nav-link:hover {
  background: rgba(255, 255, 255, 0.6);
  color: var(--ink-primary);
}

.nav-link:focus-visible {
  outline: 2px solid var(--brand-blue);
  outline-offset: 2px;
}

/* 激活态：凸起的高亮玻璃片 + 薰衣草紫光晕 */
.nav-link.is-active {
  background: linear-gradient(135deg, rgba(255, 255, 255, 0.92), rgba(237, 233, 254, 0.85));
  border-color: rgba(255, 255, 255, 0.95);
  color: var(--ink-primary);
  font-weight: 600;
  box-shadow: 0 6px 18px rgba(139, 92, 246, 0.15), inset 0 1px 0 #ffffff;
}

.nav-link.is-active .nav-icon {
  color: var(--brand-lavender);
}

.nav-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: inherit;
  flex-shrink: 0;
}

.nav-text {
  flex: 1;
}

.nav-badge {
  min-width: 20px;
  height: 20px;
  padding: 0 6px;
  border-radius: 7px;
  background: linear-gradient(135deg, #f87171, #ef4444);
  color: #ffffff;
  font-size: 11px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 4px 10px rgba(239, 68, 68, 0.3);
}

/* 底部云底座与店铺卡 */
.sidebar-footer {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding-top: 14px;
}

.cloud-widget {
  padding: 14px 12px 10px;
  cursor: pointer;
  border-radius: 16px;
  background: rgba(255, 255, 255, 0.5);
  border: 1px solid rgba(255, 255, 255, 0.7);
  transition: background-color 0.2s ease, box-shadow 0.2s ease;
}

.cloud-widget:hover {
  background: rgba(255, 255, 255, 0.78);
  box-shadow: 0 6px 18px rgba(31, 52, 120, 0.08);
}

.cloud-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 6px;
}

.cloud-label {
  font-size: 12px;
  color: var(--ink-muted);
  font-weight: 500;
}

.cloud-refresh {
  font-size: 11px;
  color: var(--brand-blue);
  font-weight: 600;
}

.cloud-metric {
  display: flex;
  align-items: baseline;
  gap: 6px;
  margin-bottom: 10px;
}

.cloud-metric strong {
  font-size: 16px;
  font-weight: 800;
  color: var(--ink-primary);
}

.cloud-metric span {
  font-size: 12px;
  color: var(--ink-muted);
}

.cloud-progress {
  width: 100%;
  height: 6px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.07);
  overflow: hidden;
  margin-bottom: 10px;
}

.cloud-progress-fill {
  height: 100%;
  background: linear-gradient(90deg, #2563eb, #8b5cf6);
  border-radius: 999px;
  box-shadow: 0 0 10px rgba(99, 102, 241, 0.5);
  transition: width 0.35s ease;
}

.cloud-dots {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  font-size: 11px;
  color: var(--ink-secondary);
}

.dot-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.status-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  display: inline-block;
}

.dot-green { background: #16a34a; box-shadow: 0 0 6px rgba(22, 163, 74, 0.6); }
.dot-blue { background: #2563eb; box-shadow: 0 0 6px rgba(37, 99, 235, 0.6); }
.dot-amber { background: #f59e0b; box-shadow: 0 0 6px rgba(245, 158, 11, 0.6); }
.dot-red { background: #ef4444; box-shadow: 0 0 6px rgba(239, 68, 68, 0.65); }
.dot-lavender { background: #8b5cf6; box-shadow: 0 0 6px rgba(139, 92, 246, 0.6); }

.cloud-warn {
  margin-top: 8px;
  padding: 5px 8px;
  border-radius: 8px;
  background: rgba(254, 226, 226, 0.85);
  color: #b91c1c;
  font-size: 10.5px;
  line-height: 1.4;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.profile-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 4px 6px;
}

.profile-avatar {
  width: 40px;
  height: 40px;
  border-radius: 50%;
  overflow: hidden;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  border: 2px solid rgba(255, 255, 255, 0.96);
  box-shadow: 0 5px 14px rgba(37, 99, 235, 0.14), 0 0 0 1px rgba(148, 163, 184, 0.2);
}

.profile-avatar-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.profile-info {
  min-width: 0;
  flex: 1;
}

.profile-name-row {
  display: flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
}

.profile-name {
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.admin-role-badge {
  flex-shrink: 0;
  padding: 1px 6px;
  border-radius: 999px;
  font-size: 10px;
  font-weight: 800;
  letter-spacing: 0.04em;
  background: linear-gradient(135deg, #ede9fe, #dbeafe);
  color: #5b21b6;
  border: 1px solid rgba(139, 92, 246, 0.3);
}

.profile-sub {
  font-size: 11px;
  color: var(--ink-muted);
  margin-top: 1px;
}

/* ===== 主内容区 + 悬浮玻璃顶栏 ===== */
.main-shell {
  flex: 1;
  min-width: 0;
  height: 100%;
  overflow-y: auto;
  overflow-x: hidden;
  scrollbar-gutter: stable;
  padding-right: 4px;
}

/* 顶栏与正文共享同一最大宽度（1800px 软上限）与左右边界，消除宽屏留白与错位 */
.main-inner {
  width: 100%;
  max-width: 1800px;
  margin: 0 auto;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.topbar {
  position: sticky;
  top: 0;
  z-index: 25;
  height: 64px;
  padding: 0 16px 0 18px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  border-radius: 20px;
  background: rgba(255, 255, 255, 0.78);
  backdrop-filter: blur(24px) saturate(180%);
  -webkit-backdrop-filter: blur(24px) saturate(180%);
  border: 1px solid rgba(255, 255, 255, 0.85);
  box-shadow: 0 10px 34px rgba(31, 52, 120, 0.08), inset 0 1px 0 rgba(255, 255, 255, 0.95);
  flex-shrink: 0;
}

.topbar-left {
  display: flex;
  align-items: center;
  gap: 12px;
  flex: 1;
  max-width: 600px;
}

.mobile-menu-btn {
  display: none;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  border-radius: 10px;
  border: 1px solid rgba(255, 255, 255, 0.8);
  background: rgba(255, 255, 255, 0.6);
  color: var(--ink-primary);
  cursor: pointer;
}

.global-search {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  height: 40px;
  padding: 0 14px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.5);
  border: 1px solid rgba(255, 255, 255, 0.7);
  transition: background-color 0.2s ease, box-shadow 0.2s ease;
}

.global-search:focus-within {
  background: rgba(255, 255, 255, 0.88);
  box-shadow: 0 0 0 4px rgba(37, 99, 235, 0.1);
}

.search-icon {
  color: var(--ink-muted);
  flex-shrink: 0;
}

.search-input {
  width: 100%;
  border: none;
  outline: none;
  background: transparent;
  font-size: 14px;
  color: var(--ink-primary);
  font-family: inherit;
}

.search-input::placeholder {
  color: #7c869b;
}

.topbar-right {
  display: flex;
  align-items: center;
  gap: 10px;
}

.store-chip {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  padding: 0 8px;
}

.chip-muted {
  color: var(--ink-muted);
}

.chip-value {
  color: var(--ink-primary);
  font-weight: 600;
}

.icon-btn {
  position: relative;
  width: 38px;
  height: 38px;
  border-radius: 11px;
  border: 1px solid rgba(255, 255, 255, 0.7);
  background: rgba(255, 255, 255, 0.45);
  color: var(--ink-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: background-color 0.2s ease, color 0.2s ease, box-shadow 0.2s ease;
}

.icon-btn:hover {
  background: rgba(255, 255, 255, 0.85);
  color: var(--ink-primary);
  box-shadow: 0 4px 12px rgba(31, 52, 120, 0.08);
}

.bell-dot {
  position: absolute;
  top: 8px;
  right: 9px;
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #ef4444;
  border: 1.5px solid #ffffff;
  box-shadow: 0 0 6px rgba(239, 68, 68, 0.6);
}

.top-cta {
  height: 38px;
  padding: 0 16px;
  font-size: 13px;
}

.content-viewport {
  width: 100%;
  padding: 0 0 32px;
}

.content-container {
  width: 100%;
}

.mobile-mask {
  display: none;
}

@media (max-width: 960px) {
  .app-shell {
    padding: 10px;
  }

  .sidebar {
    position: fixed;
    left: 10px;
    top: 10px;
    bottom: 10px;
    transform: translateX(calc(-100% - 20px));
    transition: transform 0.25s ease;
    background: rgba(255, 255, 255, 0.82);
  }

  .sidebar.open {
    transform: translateX(0);
  }

  .mobile-mask {
    display: block;
    position: fixed;
    inset: 0;
    background: rgba(15, 23, 42, 0.2);
    backdrop-filter: blur(3px);
    -webkit-backdrop-filter: blur(3px);
    z-index: 30;
  }

  .mobile-menu-btn {
    display: inline-flex;
  }

  .store-chip {
    display: none;
  }

  .main-shell {
    padding-right: 0;
  }

  .content-viewport {
    padding: 0 0 28px;
  }
}

.profile-row.is-clickable {
  padding: 8px 8px;
  border-radius: 13px;
  cursor: pointer;
  transition: background-color 0.18s ease;
}

.profile-row.is-clickable:hover {
  background: rgba(255, 255, 255, 0.72);
}

.switcher-chevron {
  color: var(--ink-muted);
  flex-shrink: 0;
}

.switcher-panel {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.switcher-section-label {
  font-size: 11px;
  font-weight: 600;
  color: var(--ink-muted);
  padding: 2px 8px 6px;
}

.switcher-list {
  display: flex;
  flex-direction: column;
  gap: 3px;
  max-height: 220px;
  overflow-y: auto;
}

.switcher-item {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 10px;
  border: none;
  border-radius: 10px;
  background: transparent;
  text-align: left;
  cursor: pointer;
  transition: background-color 0.16s ease;
}

.switcher-item:hover {
  background: rgba(241, 245, 249, 0.85);
}

.switcher-item.active {
  background: var(--brand-lavender-soft);
}

.sw-name {
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-primary);
}

.sw-meta {
  font-size: 11px;
  color: var(--ink-muted);
  margin-top: 1px;
}

.switcher-divider {
  height: 1px;
  background: rgba(15, 23, 42, 0.08);
  margin: 6px 4px;
}

.switcher-action {
  width: 100%;
  padding: 8px 10px;
  border: none;
  border-radius: 9px;
  background: transparent;
  text-align: left;
  font-size: 13px;
  font-weight: 500;
  color: var(--ink-primary);
  cursor: pointer;
  transition: background-color 0.16s ease, color 0.16s ease;
}

.switcher-action:hover {
  background: rgba(241, 245, 249, 0.85);
}

.switcher-action.is-danger {
  color: var(--semantic-red-text);
}

.switcher-action.is-danger:hover {
  background: #fef2f2;
}

.notify-panel {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.notify-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.notify-title-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
}

.notify-title {
  font-size: 14px;
  font-weight: 700;
  color: var(--ink-primary);
}

.notify-pill {
  padding: 2px 8px;
  font-size: 11px;
}

.notify-rescan {
  border: none;
  background: transparent;
  color: var(--brand-blue);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  padding: 2px 4px;
}

.notify-rescan:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.notify-empty {
  padding: 20px 12px;
  text-align: center;
  font-size: 12.5px;
  color: var(--ink-muted);
  background: rgba(248, 250, 252, 0.75);
  border-radius: 10px;
}

.notify-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 290px;
  overflow-y: auto;
}

.notify-item {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  padding: 9px 10px;
  border-radius: 10px;
  background: rgba(248, 250, 252, 0.85);
  border: 1px solid rgba(15, 23, 42, 0.05);
  transition: background-color 0.15s ease;
}

.notify-item:hover {
  background: rgba(239, 246, 255, 0.8);
}

.notify-item.is-done {
  opacity: 0.65;
}

.notify-item-main {
  flex: 1;
  min-width: 0;
  cursor: pointer;
}

.notify-item-top {
  display: flex;
  align-items: center;
  gap: 6px;
}

.notify-sev-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex-shrink: 0;
}

.notify-sev-dot.sev-high {
  background: #ef4444;
}

.notify-sev-dot.sev-mid {
  background: #f59e0b;
}

.notify-sev-dot.sev-done {
  background: #10b981;
}

.notify-target {
  font-size: 12.5px;
  color: var(--ink-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.notify-type {
  font-size: 11px;
  color: var(--ink-muted);
  flex-shrink: 0;
}

.notify-desc {
  margin-top: 3px;
  font-size: 11.5px;
  color: var(--ink-secondary);
  line-height: 1.45;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.notify-resolve-btn {
  flex-shrink: 0;
  padding: 4px 8px;
  border-radius: 7px;
  border: 1px solid rgba(37, 99, 235, 0.25);
  background: #ffffff;
  color: var(--brand-blue-vivid);
  font-size: 11px;
  font-weight: 600;
  cursor: pointer;
}

.notify-resolve-btn:hover {
  background: #eff6ff;
}

.notify-done-tag {
  flex-shrink: 0;
  font-size: 11px;
  color: var(--semantic-green-text);
  font-weight: 600;
}

.notify-foot {
  border-top: 1px solid rgba(15, 23, 42, 0.06);
  padding-top: 8px;
}

.notify-all-btn {
  width: 100%;
  padding: 7px 10px;
  border: none;
  border-radius: 9px;
  background: var(--brand-lavender-soft);
  color: #4f46e5;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.notify-all-btn:hover {
  background: rgba(139, 92, 246, 0.16);
}

@media (prefers-reduced-motion: reduce) {
  .orb {
    animation: none;
  }
}
</style>
