<template>
  <div class="login-stage">
    <div class="login-shell">
      <!-- 左侧：品牌与华为云技术底座亮点展示 -->
      <section class="brand-panel">
        <div class="brand-top">
          <div class="logo-wrap">
            <img :src="brandLogo" alt="智店副驾 Logo" class="logo-img" />
          </div>
          <div>
            <div class="brand-title">智店副驾</div>
            <div class="brand-en">SmartShop AI Copilot</div>
          </div>
        </div>

        <h1 class="hero-title">
          面向中小门店的<br />
          <span class="gradient-ink">AI 经营诊断与智能决策平台</span>
        </h1>

        <p class="hero-desc">
          接入 POS 与外卖流水，一键洞察低毛利陷阱、滞销衰减与客流高峰，用自然语言查库分析并自动生成明日备货与毛利守底营销方案。
        </p>

        <div class="feature-cards">
          <div class="f-card">
            <div class="f-icon blue" aria-hidden="true">
              <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
                <ellipse cx="12" cy="5" rx="9" ry="3" />
                <path d="M21 12c0 1.66-4 3-9 3s-9-1.34-9-3" />
                <path d="M3 5v14c0 1.66 4 3 9 3s9-1.34 9-3V5" />
              </svg>
            </div>
            <div>
              <div class="f-title">华为云 RDS 多门店 SaaS 隔离</div>
              <div class="f-sub">按 store_id 全链路隔离账目、SKU 与诊断日志，支持连锁多店秒切</div>
            </div>
          </div>

          <div class="f-card">
            <div class="f-icon lavender" aria-hidden="true">
              <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 3l1.9 5.8a2 2 0 0 0 1.3 1.3L21 12l-5.8 1.9a2 2 0 0 0-1.3 1.3L12 21l-1.9-5.8a2 2 0 0 0-1.3-1.3L3 12l5.8-1.9a2 2 0 0 0 1.3-1.3L12 3z" />
              </svg>
            </div>
            <div>
              <div class="f-title">安全可控 Text-to-SQL 智能体</div>
              <div class="f-sub">华为云 MaaS 大模型驱动，五层只读沙箱拦截 + 自动租户过滤</div>
            </div>
          </div>

          <div class="f-card">
            <div class="f-icon green" aria-hidden="true">
              <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
                <polyline points="22 12 18 12 15 21 9 3 6 12 2 12" />
              </svg>
            </div>
            <div>
              <div class="f-title">华为云 Redis 极速缓存加速</div>
              <div class="f-sub">按门店隔离看板聚合缓存与热销榜，毫秒级响应经营大屏</div>
            </div>
          </div>
        </div>

        <div class="brand-foot">第十一届华为 ICT 大赛 · 创新赛赛题 1</div>
      </section>

      <!-- 右侧：毛玻璃登录 / 注册表单卡片 -->
      <section class="auth-panel surface-card">
        <div class="auth-tabs">
          <button
            type="button"
            class="auth-tab"
            :class="{ active: mode === 'login' }"
            @click="mode = 'login'"
          >
            账号登录
          </button>
          <button
            type="button"
            class="auth-tab"
            :class="{ active: mode === 'register' }"
            @click="mode = 'register'"
          >
            注册新餐馆
          </button>
        </div>

        <!-- 登录表单 -->
        <form v-if="mode === 'login'" class="auth-form" @submit.prevent="handleLogin">
          <div class="form-head">
            <h2>欢迎回来</h2>
            <p>登录你的门店数字化工作台，实时掌握营收与毛利健康度</p>
          </div>

          <div class="field-group">
            <label for="login-username">用户名</label>
            <el-input
              id="login-username"
              v-model="loginForm.username"
              placeholder="请输入用户名（演示账号：demo）"
              size="large"
              clearable
            />
          </div>

          <div class="field-group">
            <label for="login-password">密码</label>
            <el-input
              id="login-password"
              v-model="loginForm.password"
              type="password"
              show-password
              placeholder="请输入密码（演示密码：123456）"
              size="large"
            />
          </div>

          <button type="submit" class="btn-ink submit-btn" :disabled="submitting">
            {{ submitting ? '正在登录...' : '立即登录' }}
          </button>
        </form>

        <!-- 注册表单 -->
        <form v-else class="auth-form" @submit.prevent="handleRegister">
          <div class="form-head">
            <h2>创建你的门店空间</h2>
            <p>30 秒完成注册并开通专属多租户数据空间，支持上传自有流水</p>
          </div>

          <div class="two-col">
            <div class="field-group">
              <label>用户名 *</label>
              <el-input v-model="regForm.username" placeholder="3~32 位字母/数字" clearable />
            </div>
            <div class="field-group">
              <label>登录密码 *</label>
              <el-input v-model="regForm.password" type="password" show-password placeholder="至少 6 位" />
            </div>
          </div>

          <div class="two-col">
            <div class="field-group">
              <label>店长昵称</label>
              <el-input v-model="regForm.nickname" placeholder="如：林店长" clearable />
            </div>
            <div class="field-group">
              <label>联系手机 / 邮箱</label>
              <el-input v-model="regForm.phone" placeholder="选填，便于找回" clearable />
            </div>
          </div>

          <div class="two-col">
            <div class="field-group">
              <label>首家门店名称 *</label>
              <el-input v-model="regForm.storeName" placeholder="如：清风轻食坊" clearable />
            </div>
            <div class="field-group">
              <label>门店业态</label>
              <el-select v-model="regForm.industryType" style="width: 100%">
                <el-option label="轻食餐吧" value="轻食餐吧" />
                <el-option label="中式面馆" value="中式面馆" />
                <el-option label="现制茶饮" value="现制茶饮" />
                <el-option label="社区零售" value="社区零售" />
              </el-select>
            </div>
          </div>

          <div class="seed-switch">
            <span>自动填充 30 天脱敏示例流水（方便立即体验图表）</span>
            <el-switch v-model="regForm.seedDemo" />
          </div>

          <button type="submit" class="btn-ink submit-btn" :disabled="submitting">
            {{ submitting ? '正在开通门店...' : '注册并进入工作台' }}
          </button>
        </form>

        <div class="divider-line">
          <span>评委 / 访客快速通道</span>
        </div>

        <!-- 醒目的一键免密体验按钮 -->
        <button
          type="button"
          class="demo-btn"
          :disabled="demoLoading"
          @click="handleDemoLogin"
        >
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
            <polygon points="13 2 3 14 12 14 11 22 21 10 12 10 13 2" />
          </svg>
          <span>{{ demoLoading ? '正在进入演示空间...' : '一键免密体验演示门店（含两家不同业态门店）' }}</span>
        </button>

        <div class="demo-hint">
          演示账号 <code>demo</code> / <code>123456</code> · 预置「星辰轻食旗舰店」与「云端茶咖体验店」
        </div>
      </section>
    </div>
  </div>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import { setAuthSession } from '../stores/auth'
const brandLogo = '/brand-logo.png'

const router = useRouter()
const route = useRoute()

const mode = ref<'login' | 'register'>('login')
const submitting = ref(false)
const demoLoading = ref(false)

const loginForm = reactive({
  username: '',
  password: ''
})

const regForm = reactive({
  username: '',
  password: '',
  nickname: '',
  phone: '',
  storeName: '',
  industryType: '轻食餐吧',
  seedDemo: false
})

const goAfterAuth = () => {
  const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/dashboard'
  router.replace(redirect.startsWith('/login') ? '/dashboard' : redirect)
}

const handleLogin = async () => {
  if (!loginForm.username.trim() || !loginForm.password) {
    ElMessage.warning('请输入用户名和密码')
    return
  }
  submitting.value = true
  try {
    const data = await api.login({
      username: loginForm.username.trim(),
      password: loginForm.password
    })
    setAuthSession(data)
    ElMessage.success(`欢迎回来，${data.user?.nickname || data.user?.username}`)
    goAfterAuth()
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    submitting.value = false
  }
}

const handleRegister = async () => {
  if (!regForm.username.trim() || !regForm.password) {
    ElMessage.warning('请填写用户名和登录密码')
    return
  }
  if (!regForm.storeName.trim()) {
    ElMessage.warning('请填写您的首家门店名称')
    return
  }
  submitting.value = true
  try {
    const data = await api.register({ ...regForm })
    setAuthSession(data)
    ElMessage.success('注册成功，已为您自动开通门店工作台')
    goAfterAuth()
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    submitting.value = false
  }
}

const handleDemoLogin = async () => {
  demoLoading.value = true
  try {
    const data = await api.demoLogin()
    setAuthSession(data)
    ElMessage.success('已进入演示空间，可在左下角自由切换两家不同业态门店')
    goAfterAuth()
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    demoLoading.value = false
  }
}
</script>

<style scoped>
.login-stage {
  min-height: 100vh;
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 28px 20px;
  overflow-y: auto;
}

.login-shell {
  width: 100%;
  max-width: 1080px;
  display: grid;
  grid-template-columns: 1.05fr 0.95fr;
  gap: 36px;
  align-items: center;
}

.brand-panel {
  display: flex;
  flex-direction: column;
  gap: 20px;
  padding: 12px 8px;
}

.brand-top {
  display: flex;
  align-items: center;
  gap: 14px;
}

.logo-wrap {
  width: 48px;
  height: 48px;
  border-radius: 14px;
  overflow: hidden;
  background: rgba(255, 255, 255, 0.9);
  border: 1px solid rgba(255, 255, 255, 0.95);
  box-shadow: 0 8px 20px rgba(37, 99, 235, 0.14);
  display: flex;
  align-items: center;
  justify-content: center;
}

.logo-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.brand-title {
  font-size: 20px;
  font-weight: 800;
  color: var(--ink-primary);
  letter-spacing: -0.02em;
}

.brand-en {
  font-size: 12px;
  color: var(--ink-muted);
}

.hero-title {
  font-size: 34px;
  font-weight: 800;
  line-height: 1.24;
  color: var(--ink-primary);
  letter-spacing: -0.03em;
}

.gradient-ink {
  background: linear-gradient(120deg, #2563eb 0%, #7c3aed 100%);
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
}

.hero-desc {
  font-size: 14px;
  color: var(--ink-secondary);
  line-height: 1.75;
  max-width: 480px;
}

.feature-cards {
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin-top: 6px;
}

.f-card {
  display: flex;
  align-items: flex-start;
  gap: 14px;
  padding: 14px 16px;
  border-radius: 16px;
  background: rgba(255, 255, 255, 0.72);
  backdrop-filter: blur(10px);
  -webkit-backdrop-filter: blur(10px);
  border: 1px solid rgba(255, 255, 255, 0.88);
  box-shadow: 0 4px 16px rgba(31, 52, 120, 0.04);
}

.f-icon {
  width: 36px;
  height: 36px;
  border-radius: 11px;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.f-icon.blue { background: rgba(219, 234, 254, 0.85); color: #2563eb; }
.f-icon.lavender { background: rgba(237, 233, 254, 0.88); color: #7c3aed; }
.f-icon.green { background: rgba(220, 252, 231, 0.85); color: #15803d; }

.f-title {
  font-size: 13.5px;
  font-weight: 700;
  color: var(--ink-primary);
}

.f-sub {
  margin-top: 2px;
  font-size: 12px;
  color: var(--ink-muted);
  line-height: 1.5;
}

.brand-foot {
  font-size: 12px;
  color: var(--ink-muted);
  margin-top: 4px;
}

/* 右侧表单卡片 */
.auth-panel {
  padding: 28px 30px 26px;
  border-radius: 22px;
}

.auth-tabs {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px;
  padding: 4px;
  border-radius: 12px;
  background: rgba(241, 245, 249, 0.8);
  margin-bottom: 22px;
}

.auth-tab {
  height: 38px;
  border: none;
  border-radius: 9px;
  background: transparent;
  color: var(--ink-secondary);
  font-size: 14px;
  font-weight: 600;
  cursor: pointer;
  transition: background-color 0.18s ease, color 0.18s ease, box-shadow 0.18s ease;
}

.auth-tab.active {
  background: #ffffff;
  color: var(--ink-primary);
  box-shadow: 0 2px 8px rgba(15, 23, 42, 0.08);
}

.auth-form {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.form-head h2 {
  font-size: 20px;
  font-weight: 800;
  color: var(--ink-primary);
}

.form-head p {
  margin-top: 4px;
  font-size: 12.5px;
  color: var(--ink-muted);
}

.two-col {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}

.field-group {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.field-group label {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ink-secondary);
}

.seed-switch {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 11px;
  background: rgba(248, 250, 252, 0.8);
  border: 1px solid rgba(226, 232, 240, 0.7);
  font-size: 12px;
  color: var(--ink-secondary);
}

.submit-btn {
  width: 100%;
  height: 44px;
  margin-top: 4px;
  font-size: 14px;
}

.divider-line {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 20px 0 14px;
  color: var(--ink-muted);
  font-size: 12px;
}

.divider-line::before,
.divider-line::after {
  content: '';
  flex: 1;
  height: 1px;
  background: rgba(15, 23, 42, 0.08);
}

.demo-btn {
  width: 100%;
  height: 44px;
  border-radius: 12px;
  border: 1px solid rgba(99, 102, 241, 0.25);
  background: linear-gradient(135deg, rgba(239, 246, 255, 0.95), rgba(237, 233, 254, 0.95));
  color: #1d4ed8;
  font-size: 13.5px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  cursor: pointer;
  transition: box-shadow 0.2s ease, background 0.2s ease;
}

.demo-btn:hover:not(:disabled) {
  background: linear-gradient(135deg, #dbeafe, #ede9fe);
  box-shadow: 0 6px 18px rgba(37, 99, 235, 0.14);
}

.demo-btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.demo-hint {
  margin-top: 10px;
  text-align: center;
  font-size: 12px;
  color: var(--ink-muted);
}

.demo-hint code {
  background: rgba(241, 245, 249, 0.9);
  padding: 2px 6px;
  border-radius: 6px;
  color: var(--ink-primary);
  font-family: 'JetBrains Mono', monospace;
}

@media (max-width: 920px) {
  .login-shell {
    grid-template-columns: 1fr;
    gap: 24px;
  }

  .hero-title {
    font-size: 26px;
  }

  .two-col {
    grid-template-columns: 1fr;
  }
}
</style>
