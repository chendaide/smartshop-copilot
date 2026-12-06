<template>
  <div class="profile-page" v-loading="loading">
    <!-- 顶部用户概览横幅 -->
    <section class="surface-card hero-banner">
      <div class="banner-left">
        <button
          type="button"
          class="avatar-ring is-editable"
          title="点击更换餐饮主题头像"
          @click="openAvatarDialog"
        >
          <img :src="currentAvatarUrl" alt="用户头像" class="avatar-img" />
          <span class="avatar-edit-pill">换头像</span>
        </button>
        <div>
          <div class="name-row">
            <h1 class="user-name">{{ profile.nickname || profile.username || '门店主理人' }}</h1>
            <span class="pill-badge pill-lavender">{{ profile.role || '门店老板' }}</span>
          </div>
          <p class="user-bio">{{ profile.bio || '用 AI 经营副驾精细化管理每一家门店的营收、毛利与备货。' }}</p>
          <div class="user-meta num-tabular">
            <span>账号：{{ profile.username }}</span>
            <span>·</span>
            <span>名下在营门店：<strong>{{ stores.length }}</strong> 家</span>
            <span>·</span>
            <span>累计 AI 经营分析：<strong>{{ profile.totalAiQuestions ?? 0 }}</strong> 次</span>
          </div>
        </div>
      </div>

      <div class="banner-right">
        <button type="button" class="btn-ink" @click="openCreateStore">
          + 新建餐馆门店
        </button>
      </div>
    </section>

    <!-- 三栏 Tabs 导航 -->
    <div class="tab-bar">
      <button
        type="button"
        class="tab-btn"
        :class="{ active: activeTab === 'stores' }"
        @click="activeTab = 'stores'"
      >
        我的门店管理 ({{ stores.length }})
      </button>
      <button
        type="button"
        class="tab-btn"
        :class="{ active: activeTab === 'profile' }"
        @click="activeTab = 'profile'"
      >
        个人资料
      </button>
      <button
        type="button"
        class="tab-btn"
        :class="{ active: activeTab === 'security' }"
        @click="activeTab = 'security'"
      >
        安全设置
      </button>
    </div>

    <!-- Tab 1：个人资料（左右双栏：左侧编辑表单 + 右侧实时工作台名片预览，消除宽屏大面积留白） -->
    <section v-if="activeTab === 'profile'" class="settings-split-grid">
      <div class="surface-card form-card">
        <div class="block-header">
          <div>
            <div class="block-title">编辑个人资料</div>
            <div class="block-subtitle">修改后的昵称、头像与角色会实时同步至左侧工作台</div>
          </div>
        </div>

        <el-form label-position="top" class="settings-form">
          <el-form-item label="餐饮主题头像">
            <div class="inline-avatar-grid">
              <button
                v-for="item in AVATAR_PRESETS"
                :key="item.key"
                type="button"
                class="avatar-choice"
                :class="{ 'is-selected': profileForm.avatarKey === item.key }"
                @click="profileForm.avatarKey = item.key"
              >
                <span class="avatar-choice-thumb">
                  <img :src="item.url" :alt="item.label" />
                </span>
                <span class="avatar-choice-name">{{ item.label }}</span>
              </button>
            </div>
          </el-form-item>

          <div class="two-col">
            <el-form-item label="展示昵称">
              <el-input v-model="profileForm.nickname" placeholder="请输入昵称" />
            </el-form-item>
            <el-form-item label="职位角色">
              <el-input v-model="profileForm.role" placeholder="如：门店老板 / 区域运营总监" />
            </el-form-item>
          </div>

          <div class="two-col">
            <el-form-item label="联系电话">
              <el-input v-model="profileForm.phone" placeholder="手机号" />
            </el-form-item>
            <el-form-item label="电子邮箱">
              <el-input v-model="profileForm.email" placeholder="邮箱地址" />
            </el-form-item>
          </div>

          <el-form-item label="个人简介">
            <el-input v-model="profileForm.bio" type="textarea" :rows="3" placeholder="介绍一下您的门店经营方向" />
          </el-form-item>

          <button type="button" class="btn-ink" :disabled="savingProfile" @click="saveProfile">
            {{ savingProfile ? '保存中...' : '保存个人资料' }}
          </button>
        </el-form>
      </div>

      <!-- 右侧：实时工作台名片预览与账号概览 -->
      <aside class="surface-card side-preview-card">
        <div class="block-header">
          <div>
            <div class="block-title">工作台名片实时预览</div>
            <div class="block-subtitle">保存后即刻生效于顶部横幅与左侧导航</div>
          </div>
          <span class="pill-badge pill-green">实时同步</span>
        </div>

        <div class="live-id-card">
          <div class="live-id-top">
            <img :src="previewAvatarUrl" alt="预览头像" class="live-id-avatar" />
            <div class="live-id-text">
              <div class="live-id-name-row">
                <strong>{{ profileForm.nickname || profile.username || '门店主理人' }}</strong>
                <span class="pill-badge pill-lavender">{{ profileForm.role || '门店老板' }}</span>
              </div>
              <div class="live-id-account">登录账号：{{ profile.username || '-' }}</div>
            </div>
          </div>
          <p class="live-id-bio">
            {{ profileForm.bio || '用 AI 经营副驾精细化管理每一家门店的营收、毛利与备货。' }}
          </p>
        </div>

        <div class="side-kv-list">
          <div class="side-kv-row">
            <span>当前操作门店</span>
            <strong>{{ currentStore?.storeName || '未选择门店' }}</strong>
          </div>
          <div class="side-kv-row">
            <span>门店业态</span>
            <strong>{{ currentStore?.industryType || '-' }}</strong>
          </div>
          <div class="side-kv-row">
            <span>名下在营门店</span>
            <strong class="num-tabular">{{ stores.length }} 家</strong>
          </div>
          <div class="side-kv-row">
            <span>累计 AI 副驾分析</span>
            <strong class="num-tabular text-blue">{{ profile.totalAiQuestions ?? 0 }} 次</strong>
          </div>
          <div class="side-kv-row">
            <span>联系方式</span>
            <strong class="num-tabular">{{ profileForm.phone || '未填写' }}</strong>
          </div>
          <div class="side-kv-row">
            <span>联系邮箱</span>
            <strong>{{ profileForm.email || '未填写' }}</strong>
          </div>
        </div>
      </aside>
    </section>

    <!-- Tab 2：安全设置（左右双栏：左侧改密表单 + 右侧账号与数据安全防线概览） -->
    <section v-else-if="activeTab === 'security'" class="settings-split-grid">
      <div class="surface-card form-card">
        <div class="block-header">
          <div>
            <div class="block-title">修改登录密码</div>
            <div class="block-subtitle">密码采用 BCrypt 强哈希存储，修改后旧登录会话将自动失效</div>
          </div>
        </div>

        <el-form label-position="top" class="settings-form">
          <el-form-item label="当前密码">
            <el-input v-model="pwdForm.oldPassword" type="password" show-password placeholder="请输入原密码" />
          </el-form-item>
          <el-form-item label="新密码（至少 6 位，建议包含字母与数字）">
            <el-input v-model="pwdForm.newPassword" type="password" show-password placeholder="请输入新密码" />
            <div v-if="pwdForm.newPassword" class="pwd-strength-row">
              <div class="pwd-strength-track">
                <div
                  class="pwd-strength-fill"
                  :class="passwordStrength.cls"
                  :style="{ width: passwordStrength.width }"
                ></div>
              </div>
              <span class="pwd-strength-text" :class="passwordStrength.cls">
                强度：{{ passwordStrength.label }}
              </span>
            </div>
          </el-form-item>
          <el-form-item label="确认新密码">
            <el-input v-model="pwdForm.confirmPassword" type="password" show-password placeholder="再次输入新密码" />
          </el-form-item>

          <button type="button" class="btn-ink" :disabled="savingPwd" @click="handleChangePassword">
            {{ savingPwd ? '提交中...' : '确认修改密码' }}
          </button>
        </el-form>
      </div>

      <!-- 右侧：账号与多租户安全防线说明 -->
      <aside class="surface-card side-preview-card">
        <div class="block-header">
          <div>
            <div class="block-title">账号与数据安全防线</div>
            <div class="block-subtitle">保障门店经营账单与大模型分析全程可控</div>
          </div>
          <span class="pill-badge pill-green">防护已开启</span>
        </div>

        <div class="security-list">
          <div class="security-item">
            <span class="sec-badge sec-green">✓</span>
            <div>
              <div class="sec-title">BCrypt 不可逆加盐哈希</div>
              <div class="sec-desc">登录密码不存明文，服务端校验全程隔离于数据库层之外。</div>
            </div>
          </div>
          <div class="security-item">
            <span class="sec-badge sec-blue">✓</span>
            <div>
              <div class="sec-title">JWT 令牌版本号防重放</div>
              <div class="sec-desc">修改密码后会立即递增令牌版本号，其他设备的历史 Token 自动失效。</div>
            </div>
          </div>
          <div class="security-item">
            <span class="sec-badge sec-purple">✓</span>
            <div>
              <div class="sec-title">多门店租户级数据隔离</div>
              <div class="sec-desc">所有查询、备货与营销方案均按当前账号归属门店强制校验 `store_id`。</div>
            </div>
          </div>
          <div class="security-item">
            <span class="sec-badge sec-green">✓</span>
            <div>
              <div class="sec-title">AI 问数只读 SQL 沙箱</div>
              <div class="sec-desc">大模型生成的 SQL 仅允许只读查询并受 5 秒超时熔断保护，杜绝误删改。</div>
            </div>
          </div>
        </div>
      </aside>
    </section>

    <!-- Tab 3：我的门店管理 -->
    <section v-else class="stores-section">
      <div class="stores-grid">
        <article
          v-for="store in stores"
          :key="store.id"
          class="surface-card store-card"
          :class="{ 'is-current': store.id === authState.currentStoreId }"
        >
          <div class="store-card-head">
            <div class="store-title-wrap">
              <div class="store-name">{{ store.storeName }}</div>
              <div class="store-badges">
                <span class="pill-badge pill-blue">{{ store.industryType }}</span>
                <span v-if="store.id === authState.currentStoreId" class="pill-badge pill-green">当前使用中</span>
              </div>
            </div>
            <span class="store-id num-tabular">ID #{{ store.id }}</span>
          </div>

          <div class="store-meta-list">
            <div class="meta-row"><span>城市地址</span><strong>{{ store.city || '未填写' }} {{ store.address || '' }}</strong></div>
            <div class="meta-row"><span>营业时间</span><strong class="num-tabular">{{ store.businessHours || '09:00-22:00' }}</strong></div>
            <div class="meta-row"><span>联系电话</span><strong class="num-tabular">{{ store.contactPhone || '未设置' }}</strong></div>
            <div class="meta-row"><span>低毛利警戒红线</span><strong class="num-tabular text-blue">{{ store.marginThreshold ?? 25 }}%</strong></div>
          </div>

          <div class="store-actions">
            <button
              v-if="store.id !== authState.currentStoreId"
              type="button"
              class="btn-ink btn-sm"
              @click="handleSwitchStore(store)"
            >
              切换到此门店
            </button>
            <button
              v-else
              type="button"
              class="btn-ghost btn-sm"
              @click="router.push('/dashboard')"
            >
              进入经营大屏
            </button>
            <button type="button" class="btn-ghost btn-sm" @click="openEditStore(store)">
              编辑
            </button>
            <button
              type="button"
              class="btn-ghost btn-sm btn-danger-ghost"
              :disabled="stores.length <= 1"
              :title="stores.length <= 1 ? '至少保留一家在营门店' : '归档删除该门店'"
              @click="handleDeleteStore(store)"
            >
              删除
            </button>
          </div>
        </article>
      </div>
    </section>

    <!-- 新建 / 编辑门店弹窗 -->
    <el-dialog
      v-model="storeDialogVisible"
      :title="editingStoreId ? '编辑门店信息' : '新建餐馆门店'"
      width="520px"
    >
      <el-form label-position="top">
        <div class="two-col">
          <el-form-item label="门店名称 *">
            <el-input v-model="storeForm.storeName" placeholder="例如：望京精品面馆" />
          </el-form-item>
          <el-form-item label="门店业态">
            <el-select v-model="storeForm.industryType" style="width: 100%">
              <el-option label="轻食餐吧" value="轻食餐吧" />
              <el-option label="中式面馆" value="中式面馆" />
              <el-option label="现制茶饮" value="现制茶饮" />
              <el-option label="社区零售" value="社区零售" />
            </el-select>
          </el-form-item>
        </div>

        <div class="two-col">
          <el-form-item label="所在城市">
            <el-input v-model="storeForm.city" placeholder="如：上海市" />
          </el-form-item>
          <el-form-item label="营业时间">
            <el-input v-model="storeForm.businessHours" placeholder="如：09:00-22:00" />
          </el-form-item>
        </div>

        <el-form-item label="详细地址">
          <el-input v-model="storeForm.address" placeholder="街道/商圈/门牌号" />
        </el-form-item>

        <div class="two-col">
          <el-form-item label="门店电话">
            <el-input v-model="storeForm.contactPhone" placeholder="选填" />
          </el-form-item>
          <el-form-item label="默认低毛利红线 (%)">
            <el-input-number v-model="storeForm.marginThreshold" :min="10" :max="60" :step="1" style="width: 100%" />
          </el-form-item>
        </div>

        <div v-if="!editingStoreId" class="seed-box">
          <div>
            <div class="seed-title">初始化数据模式</div>
            <div class="seed-desc">
              {{ storeForm.seedDemo ? '自动填充 30 天贴合业态的脱敏示例流水与 SKU' : '创建空白门店，稍后在“数据接入”上传您自己的 POS CSV' }}
            </div>
          </div>
          <el-switch v-model="storeForm.seedDemo" />
        </div>
      </el-form>

      <template #footer>
        <button type="button" class="btn-ghost" @click="storeDialogVisible = false">取消</button>
        <button type="button" class="btn-ink" :disabled="savingStore" @click="submitStoreForm" style="margin-left: 10px">
          {{ savingStore ? '保存中...' : (editingStoreId ? '保存修改' : '确认创建') }}
        </button>
      </template>
    </el-dialog>

    <!-- 餐饮主题头像选择弹窗 -->
    <el-dialog v-model="avatarDialogVisible" title="选择您的餐饮头像" width="660px">
      <p class="avatar-dialog-tip">
        精选 12 款与极光玻璃工作台同色系的 3D 美食头像，切换后将实时同步至左侧门店导航与个人主页。
      </p>
      <div class="avatar-dialog-grid">
        <button
          v-for="item in AVATAR_PRESETS"
          :key="item.key"
          type="button"
          class="avatar-card"
          :class="{ 'is-selected': pendingAvatarKey === item.key }"
          @click="pendingAvatarKey = item.key"
        >
          <span class="avatar-card-thumb">
            <img :src="item.url" :alt="item.label" />
            <span v-if="pendingAvatarKey === item.key" class="avatar-check-badge">✓</span>
          </span>
          <strong class="avatar-card-label">{{ item.label }}</strong>
          <span class="avatar-card-scene">{{ item.scene }}</span>
        </button>
      </div>
      <template #footer>
        <button type="button" class="btn-ghost" @click="avatarDialogVisible = false">取消</button>
        <button
          type="button"
          class="btn-ink"
          :disabled="savingAvatar"
          style="margin-left: 10px"
          @click="confirmAvatarSelection"
        >
          {{ savingAvatar ? '保存中...' : '设为当前头像' }}
        </button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '../api'
import {
  authState,
  clearAuthSession,
  currentStore,
  setCurrentStore,
  setStoresCache,
  updateUserProfileCache,
  type StoreItem
} from '../stores/auth'
import {
  AVATAR_PRESETS,
  resolveActiveAvatarKey,
  resolveUserAvatarUrl
} from '../utils/avatars'

const router = useRouter()
const route = useRoute()

const loading = ref(false)
const activeTab = ref<'stores' | 'profile' | 'security'>('stores')
const profile = ref<any>({})
const stores = ref<StoreItem[]>([])

const avatarDialogVisible = ref(false)
const pendingAvatarKey = ref('food-salad')
const savingAvatar = ref(false)

const currentAvatarUrl = computed(() =>
  resolveUserAvatarUrl(profile.value?.avatarKey ?? authState.user?.avatarKey, currentStore.value?.industryType)
)

// 右侧名片实时预览头像（跟随表单选择即时变化，无需先点保存）
const previewAvatarUrl = computed(() =>
  resolveUserAvatarUrl(profileForm.avatarKey, currentStore.value?.industryType)
)

// 新密码实时强度评估（仅供用户改密参考）
const passwordStrength = computed(() => {
  const pwd = pwdForm.newPassword || ''
  let score = 0
  if (pwd.length >= 6) score += 1
  if (pwd.length >= 10) score += 1
  if (/[a-z]/.test(pwd) && /[A-Z]/.test(pwd)) score += 1
  if (/\d/.test(pwd)) score += 1
  if (/[^a-zA-Z0-9]/.test(pwd)) score += 1
  if (score <= 2) return { label: '较弱', width: '34%', cls: 'is-weak' }
  if (score <= 3) return { label: '中等', width: '68%', cls: 'is-mid' }
  return { label: '较强', width: '100%', cls: 'is-strong' }
})

const savingProfile = ref(false)
const profileForm = reactive({
  avatarKey: 'food-salad',
  nickname: '',
  role: '',
  phone: '',
  email: '',
  bio: ''
})

const savingPwd = ref(false)
const pwdForm = reactive({
  oldPassword: '',
  newPassword: '',
  confirmPassword: ''
})

const storeDialogVisible = ref(false)
const editingStoreId = ref<number | null>(null)
const savingStore = ref(false)
const storeForm = reactive({
  storeName: '',
  industryType: '轻食餐吧',
  city: '上海市',
  address: '',
  contactPhone: '',
  businessHours: '09:00-22:00',
  marginThreshold: 25,
  seedDemo: true
})

const loadAll = async () => {
  loading.value = true
  try {
    const [p, s] = await Promise.all([api.getUserProfile(), api.getStores()])
    stores.value = s as StoreItem[]
    setStoresCache(stores.value)

    profile.value = p
    profileForm.avatarKey = resolveActiveAvatarKey(p.avatarKey, currentStore.value?.industryType)
    profileForm.nickname = p.nickname || ''
    profileForm.role = p.role || ''
    profileForm.phone = p.phone || ''
    profileForm.email = p.email || ''
    profileForm.bio = p.bio || ''
    updateUserProfileCache(p)
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    loading.value = false
  }
}

const openAvatarDialog = () => {
  pendingAvatarKey.value = resolveActiveAvatarKey(
    profile.value?.avatarKey ?? authState.user?.avatarKey,
    currentStore.value?.industryType
  )
  avatarDialogVisible.value = true
}

const confirmAvatarSelection = async () => {
  savingAvatar.value = true
  try {
    const updated = await api.updateUserProfile({ avatarKey: pendingAvatarKey.value })
    profile.value = updated
    profileForm.avatarKey = resolveActiveAvatarKey(updated.avatarKey, currentStore.value?.industryType)
    updateUserProfileCache(updated)
    avatarDialogVisible.value = false
    ElMessage.success('已更换餐饮头像')
  } catch (err: any) {
    ElMessage.error(err?.message || '更换头像失败')
  } finally {
    savingAvatar.value = false
  }
}

const saveProfile = async () => {
  if (!profileForm.nickname.trim()) {
    ElMessage.warning('展示昵称不能为空')
    return
  }
  savingProfile.value = true
  try {
    const updated = await api.updateUserProfile({ ...profileForm })
    profile.value = updated
    updateUserProfileCache(updated)
    ElMessage.success('个人资料已更新')
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    savingProfile.value = false
  }
}

const handleChangePassword = async () => {
  if (!pwdForm.oldPassword || !pwdForm.newPassword) {
    ElMessage.warning('请填写原密码和新密码')
    return
  }
  if (pwdForm.newPassword.length < 6) {
    ElMessage.warning('新密码长度不能少于 6 位')
    return
  }
  if (pwdForm.newPassword !== pwdForm.confirmPassword) {
    ElMessage.warning('两次输入的新密码不一致')
    return
  }
  savingPwd.value = true
  try {
    await api.changePassword({
      oldPassword: pwdForm.oldPassword,
      newPassword: pwdForm.newPassword
    })
    pwdForm.oldPassword = ''
    pwdForm.newPassword = ''
    pwdForm.confirmPassword = ''
    ElMessage.success('登录密码修改成功，旧登录会话已撤销，请使用新密码重新登录')
    clearAuthSession()
    router.replace('/login')
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    savingPwd.value = false
  }
}

const openCreateStore = () => {
  editingStoreId.value = null
  storeForm.storeName = ''
  storeForm.industryType = '现制茶饮'
  storeForm.city = '上海市'
  storeForm.address = ''
  storeForm.contactPhone = ''
  storeForm.businessHours = '09:00-22:00'
  storeForm.marginThreshold = 25
  storeForm.seedDemo = true
  storeDialogVisible.value = true
}

const openEditStore = (store: StoreItem) => {
  editingStoreId.value = store.id
  storeForm.storeName = store.storeName
  storeForm.industryType = store.industryType || '轻食餐吧'
  storeForm.city = store.city || ''
  storeForm.address = store.address || ''
  storeForm.contactPhone = store.contactPhone || ''
  storeForm.businessHours = store.businessHours || '09:00-22:00'
  storeForm.marginThreshold = Number(store.marginThreshold ?? 25)
  storeDialogVisible.value = true
}

const submitStoreForm = async () => {
  if (!storeForm.storeName.trim()) {
    ElMessage.warning('请输入门店名称')
    return
  }
  savingStore.value = true
  try {
    if (editingStoreId.value) {
      await api.updateStore(editingStoreId.value, { ...storeForm })
      ElMessage.success('门店信息已更新')
      await loadAll()
    } else {
      const created = await api.createStore({ ...storeForm })
      ElMessage.success(`已创建门店「${created.storeName}」并自动切换`)
      const latestStores = (await api.getStores()) as StoreItem[]
      stores.value = latestStores
      setStoresCache(latestStores, created.id)
    }
    storeDialogVisible.value = false
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    savingStore.value = false
  }
}

const handleSwitchStore = (store: StoreItem) => {
  setCurrentStore(store.id)
  ElMessage.success(`已切换至「${store.storeName}」`)
}

const handleDeleteStore = async (store: StoreItem) => {
  try {
    await ElMessageBox.confirm(
      `确定归档删除门店「${store.storeName}」吗？归档后该门店将不再显示在切换列表中。`,
      '归档门店确认',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' }
    )
    await api.deleteStore(store.id)
    ElMessage.success('门店已归档删除')
    await loadAll()
  } catch (err: any) {
    if (err !== 'cancel' && err?.message) {
      ElMessage.error(err.message)
    }
  }
}

const applyRouteQuery = () => {
  if (route.query.tab === 'profile') activeTab.value = 'profile'
  else if (route.query.tab === 'security') activeTab.value = 'security'
  else activeTab.value = 'stores'

  if (route.query.action === 'new-store') {
    openCreateStore()
    // 清除一次性 action 查询参数，确保在个人中心页重复点击“+ 新建门店”时每次都能触发
    router.replace({ path: '/profile', query: { tab: 'stores' } })
  }
}

watch(
  () => [route.query.tab, route.query.action],
  () => {
    applyRouteQuery()
  }
)

onMounted(() => {
  applyRouteQuery()
  loadAll()
})
</script>

<style scoped>
.profile-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.hero-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 18px;
}

.banner-left {
  display: flex;
  align-items: center;
  gap: 18px;
}

.avatar-ring {
  position: relative;
  width: 72px;
  height: 72px;
  padding: 0;
  border-radius: 50%;
  overflow: hidden;
  border: 3px solid rgba(255, 255, 255, 0.96);
  box-shadow: 0 8px 22px rgba(37, 99, 235, 0.16);
  background: transparent;
  flex-shrink: 0;
}

.avatar-ring.is-editable {
  cursor: pointer;
  transition: transform 0.18s ease, box-shadow 0.18s ease;
}

.avatar-ring.is-editable:hover {
  transform: translateY(-1px) scale(1.03);
  box-shadow: 0 10px 26px rgba(37, 99, 235, 0.24);
}

.avatar-edit-pill {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  padding: 2px 0 3px;
  background: rgba(15, 23, 42, 0.56);
  color: #ffffff;
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0.02em;
  text-align: center;
  opacity: 0.92;
  transition: opacity 0.18s ease, background-color 0.18s ease;
}

.avatar-ring.is-editable:hover .avatar-edit-pill {
  background: rgba(37, 99, 235, 0.85);
  opacity: 1;
}

.avatar-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.name-row {
  display: flex;
  align-items: center;
  gap: 10px;
}

.user-name {
  font-size: 22px;
  font-weight: 800;
  color: var(--ink-primary);
}

.user-bio {
  margin-top: 4px;
  font-size: 13px;
  color: var(--ink-secondary);
}

.user-meta {
  margin-top: 6px;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 12.5px;
  color: var(--ink-muted);
}

.user-meta strong {
  color: var(--ink-primary);
}

.tab-bar {
  display: inline-flex;
  gap: 6px;
  padding: 5px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid rgba(255, 255, 255, 0.88);
  align-self: flex-start;
}

.tab-btn {
  border: none;
  background: transparent;
  padding: 8px 18px;
  border-radius: 10px;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--ink-secondary);
  cursor: pointer;
  transition: background-color 0.18s ease, color 0.18s ease, box-shadow 0.18s ease;
}

.tab-btn.active {
  background: #ffffff;
  color: var(--ink-primary);
  box-shadow: 0 3px 10px rgba(31, 52, 120, 0.08);
}

/* 个人资料与安全设置双栏布局：左侧表单舒展，右侧展示实时预览/安全状态 */
.settings-split-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.35fr) minmax(320px, 0.85fr);
  gap: 18px;
  align-items: start;
}

.settings-form {
  width: 100%;
}

.side-preview-card {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.live-id-card {
  padding: 18px;
  border-radius: 15px;
  background: linear-gradient(145deg, rgba(255, 255, 255, 0.88), rgba(237, 233, 254, 0.55));
  border: 1px solid rgba(255, 255, 255, 0.9);
  box-shadow: 0 8px 22px rgba(31, 52, 120, 0.06);
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.live-id-top {
  display: flex;
  align-items: center;
  gap: 14px;
}

.live-id-avatar {
  width: 58px;
  height: 58px;
  border-radius: 16px;
  object-fit: cover;
  border: 2px solid #ffffff;
  box-shadow: 0 6px 16px rgba(37, 99, 235, 0.16);
  flex-shrink: 0;
}

.live-id-text {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.live-id-name-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 16px;
  font-weight: 800;
  color: var(--ink-primary);
}

.live-id-account {
  font-size: 12px;
  color: var(--ink-muted);
}

.live-id-bio {
  font-size: 12.5px;
  color: var(--ink-secondary);
  line-height: 1.6;
}

.side-kv-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px 16px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.56);
  border: 1px solid rgba(255, 255, 255, 0.78);
}

.side-kv-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  font-size: 12.5px;
}

.side-kv-row span {
  color: var(--ink-muted);
}

.side-kv-row strong {
  color: var(--ink-primary);
  font-weight: 600;
  text-align: right;
  word-break: break-all;
}

.pwd-strength-row {
  width: 100%;
  margin-top: 8px;
  display: flex;
  align-items: center;
  gap: 10px;
}

.pwd-strength-track {
  flex: 1;
  height: 6px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.08);
  overflow: hidden;
}

.pwd-strength-fill {
  height: 100%;
  border-radius: 999px;
  transition: width 0.2s ease, background-color 0.2s ease;
}

.pwd-strength-fill.is-weak { background: #ef4444; }
.pwd-strength-fill.is-mid { background: #f59e0b; }
.pwd-strength-fill.is-strong { background: #16a34a; }

.pwd-strength-text {
  font-size: 11.5px;
  font-weight: 600;
  white-space: nowrap;
}

.pwd-strength-text.is-weak { color: #dc2626; }
.pwd-strength-text.is-mid { color: #d97706; }
.pwd-strength-text.is-strong { color: #15803d; }

.security-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.security-item {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 13px 14px;
  border-radius: 13px;
  background: rgba(255, 255, 255, 0.58);
  border: 1px solid rgba(255, 255, 255, 0.8);
}

.sec-badge {
  width: 24px;
  height: 24px;
  border-radius: 8px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  font-weight: 800;
  flex-shrink: 0;
  margin-top: 1px;
}

.sec-green { background: rgba(220, 252, 231, 0.9); color: #15803d; }
.sec-blue { background: rgba(219, 234, 254, 0.9); color: #1d4ed8; }
.sec-purple { background: rgba(237, 233, 254, 0.9); color: #6d28d9; }

.sec-title {
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-primary);
  margin-bottom: 3px;
}

.sec-desc {
  font-size: 12px;
  color: var(--ink-secondary);
  line-height: 1.55;
}

.two-col {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 14px;
}

.stores-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 18px;
}

.store-card {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.store-card.is-current {
  border-color: rgba(37, 99, 235, 0.35);
  box-shadow: 0 8px 28px rgba(37, 99, 235, 0.1), inset 0 1px 0 #ffffff;
}

.store-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.store-name {
  font-size: 17px;
  font-weight: 800;
  color: var(--ink-primary);
}

.store-badges {
  margin-top: 6px;
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.store-id {
  font-size: 12px;
  color: var(--ink-muted);
  font-weight: 600;
}

.store-meta-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px 14px;
  border-radius: 12px;
  background: rgba(248, 250, 252, 0.72);
}

.meta-row {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  font-size: 12.5px;
}

.meta-row span {
  color: var(--ink-muted);
}

.meta-row strong {
  color: var(--ink-primary);
  font-weight: 600;
  text-align: right;
}

.text-blue {
  color: var(--brand-blue) !important;
}

.store-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: auto;
}

.btn-sm {
  height: 34px;
  padding: 0 13px;
  font-size: 12.5px;
}

.btn-danger-ghost:hover:not(:disabled) {
  color: var(--semantic-red-text);
  border-color: #fecaca;
  background: #fef2f2;
}

.seed-box {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  border-radius: 12px;
  background: rgba(241, 245, 249, 0.75);
}

.seed-title {
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-primary);
}

.seed-desc {
  margin-top: 2px;
  font-size: 12px;
  color: var(--ink-muted);
}

.inline-avatar-grid {
  width: 100%;
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: 10px;
}

.avatar-choice {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  padding: 10px 6px;
  border-radius: 14px;
  border: 1.5px solid rgba(148, 163, 184, 0.24);
  background: rgba(255, 255, 255, 0.72);
  cursor: pointer;
  transition: border-color 0.16s ease, box-shadow 0.16s ease, transform 0.16s ease;
}

.avatar-choice:hover {
  transform: translateY(-2px);
  border-color: rgba(37, 99, 235, 0.45);
}

.avatar-choice.is-selected {
  border-color: #2563eb;
  background: rgba(239, 246, 255, 0.92);
  box-shadow: 0 6px 16px rgba(37, 99, 235, 0.15);
}

.avatar-choice-thumb {
  width: 48px;
  height: 48px;
  border-radius: 50%;
  overflow: hidden;
  border: 2px solid #ffffff;
  box-shadow: 0 4px 10px rgba(15, 23, 42, 0.08);
}

.avatar-choice-thumb img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.avatar-choice-name {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--ink-primary);
  white-space: nowrap;
}

.avatar-dialog-tip {
  margin: 0 0 14px;
  font-size: 13px;
  color: var(--ink-secondary);
}

.avatar-dialog-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
}

.avatar-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 5px;
  padding: 12px 8px;
  border-radius: 16px;
  border: 1.5px solid rgba(148, 163, 184, 0.24);
  background: rgba(248, 250, 252, 0.8);
  cursor: pointer;
  transition: border-color 0.16s ease, background-color 0.16s ease, transform 0.16s ease, box-shadow 0.16s ease;
}

.avatar-card:hover {
  transform: translateY(-2px);
  border-color: rgba(37, 99, 235, 0.45);
  background: #ffffff;
}

.avatar-card.is-selected {
  border-color: #2563eb;
  background: rgba(239, 246, 255, 0.92);
  box-shadow: 0 8px 20px rgba(37, 99, 235, 0.16);
}

.avatar-card-thumb {
  position: relative;
  width: 72px;
  height: 72px;
  border-radius: 50%;
  border: 3px solid #ffffff;
  box-shadow: 0 6px 16px rgba(15, 23, 42, 0.1);
}

.avatar-card-thumb img {
  width: 100%;
  height: 100%;
  border-radius: 50%;
  object-fit: cover;
  display: block;
}

.avatar-check-badge {
  position: absolute;
  right: -2px;
  bottom: -2px;
  width: 22px;
  height: 22px;
  border-radius: 50%;
  background: #2563eb;
  color: #ffffff;
  font-size: 12px;
  font-weight: 800;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 2px solid #ffffff;
}

.avatar-card-label {
  margin-top: 2px;
  font-size: 13.5px;
  color: var(--ink-primary);
}

.avatar-card-scene {
  font-size: 11.5px;
  color: var(--ink-muted);
}

@media (max-width: 960px) {
  .settings-split-grid,
  .stores-grid,
  .two-col {
    grid-template-columns: 1fr;
  }

  .inline-avatar-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
</style>
