import { createRouter, createWebHistory } from 'vue-router'
import DashboardView from '../views/DashboardView.vue'
import AiAnalystView from '../views/AiAnalystView.vue'
import RestockView from '../views/RestockView.vue'
import MarketingView from '../views/MarketingView.vue'
import DataImportView from '../views/DataImportView.vue'
import LoginView from '../views/LoginView.vue'
import ProfileView from '../views/ProfileView.vue'
import AdminView from '../views/AdminView.vue'
import { isAdmin, isAuthenticated } from '../stores/auth'

// 前端页面路由表（覆盖登录、个人中心、多门店经营诊断与平台管理台）
const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/dashboard' },
    {
      path: '/login',
      name: 'Login',
      component: LoginView,
      meta: { title: '登录 · 智店副驾', public: true, standalone: true }
    },
    { path: '/dashboard', name: 'Dashboard', component: DashboardView, meta: { title: '经营诊断大屏' } },
    { path: '/ai-analyst', name: 'AiAnalyst', component: AiAnalystView, meta: { title: 'AI 经营分析副驾' } },
    { path: '/restock', name: 'Restock', component: RestockView, meta: { title: '多因子智能备货' } },
    { path: '/marketing', name: 'Marketing', component: MarketingView, meta: { title: '一键 AI 营销工坊' } },
    { path: '/data-import', name: 'DataImport', component: DataImportView, meta: { title: '数据接入中心' } },
    { path: '/profile', name: 'Profile', component: ProfileView, meta: { title: '个人中心与门店管理' } },
    {
      path: '/admin',
      name: 'Admin',
      component: AdminView,
      meta: { title: '平台管理台', requiresAdmin: true }
    }
  ]
})

// 全局路由守卫：未登录自动跳登录页，非 ADMIN 访问平台管理台直接重定向回大屏
router.beforeEach((to) => {
  if (!to.meta.public && !isAuthenticated.value) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  if (to.path === '/login' && isAuthenticated.value) {
    return { path: '/dashboard' }
  }
  if (to.meta.requiresAdmin && !isAdmin.value) {
    return { path: '/dashboard' }
  }
  return true
})

export default router
