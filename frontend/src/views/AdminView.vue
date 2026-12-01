<template>
  <div class="admin-page">
    <!-- 顶部页头 -->
    <div class="page-head">
      <div>
        <div class="title-row">
          <h1 class="page-title">平台超级管理员控制台</h1>
          <span class="pill-badge pill-lavender">RBAC · ADMIN</span>
        </div>
        <p class="page-sub">
          统一治理多租户用户账号、全平台门店数据资产与账单导入审计流水（所有跨租户操作实时生效）
        </p>
      </div>
      <div class="head-actions">
        <button type="button" class="btn-ghost" :disabled="refreshingAll" @click="refreshAll">
          {{ refreshingAll ? '同步中...' : '刷新全平台数据' }}
        </button>
      </div>
    </div>

    <!-- 顶部 4 格平台概览 KPI -->
    <div class="kpi-grid" v-loading="loadingOverview">
      <div class="surface-card kpi-card">
        <div class="kpi-label">注册用户总数</div>
        <div class="kpi-value num-tabular">{{ overview.totalUsers ?? 0 }}</div>
        <div class="kpi-foot num-tabular">
          <span class="pill-badge pill-green">正常 {{ overview.activeUsers ?? 0 }}</span>
          <span class="kpi-muted">管理员 {{ overview.adminUsers ?? 0 }}</span>
        </div>
      </div>

      <div class="surface-card kpi-card">
        <div class="kpi-label">在营门店总数</div>
        <div class="kpi-value num-tabular">{{ overview.totalStores ?? 0 }}</div>
        <div class="kpi-foot num-tabular">
          <span class="pill-badge pill-blue">多租户隔离</span>
          <span class="kpi-muted">已归档 {{ overview.archivedStores ?? 0 }}</span>
        </div>
      </div>

      <div class="surface-card kpi-card">
        <div class="kpi-label">累计订单总行数</div>
        <div class="kpi-value num-tabular">{{ Number(overview.totalOrders ?? 0).toLocaleString() }}</div>
        <div class="kpi-foot num-tabular">
          <span class="pill-badge pill-lavender">SKU {{ Number(overview.totalProducts ?? 0).toLocaleString() }}</span>
          <span class="kpi-muted">跨店实时聚合</span>
        </div>
      </div>

      <div class="surface-card kpi-card">
        <div class="kpi-label">导入审计总批次</div>
        <div class="kpi-value num-tabular">{{ overview.totalBatches ?? 0 }}</div>
        <div class="kpi-foot num-tabular">
          <span class="pill-badge pill-amber">今日 +{{ overview.todayBatches ?? 0 }}</span>
          <span class="kpi-muted">有效 {{ overview.activeBatches ?? 0 }} 批</span>
        </div>
      </div>
    </div>

    <!-- 下方 3 Tab 核心治理工作区 -->
    <section class="surface-card workspace-card">
      <div class="tab-bar">
        <div class="tab-pills">
          <button
            type="button"
            class="tab-pill"
            :class="{ active: activeTab === 'users' }"
            @click="switchTab('users')"
          >
            <span>用户管理</span>
            <span class="tab-count num-tabular">{{ users.length }}</span>
          </button>
          <button
            type="button"
            class="tab-pill"
            :class="{ active: activeTab === 'stores' }"
            @click="switchTab('stores')"
          >
            <span>全局门店治理</span>
            <span class="tab-count num-tabular">{{ stores.length }}</span>
          </button>
          <button
            type="button"
            class="tab-pill"
            :class="{ active: activeTab === 'batches' }"
            @click="switchTab('batches')"
          >
            <span>全平台导入审计</span>
            <span class="tab-count num-tabular">{{ batches.length }}</span>
          </button>
        </div>
      </div>

      <!-- Tab 1：用户管理 -->
      <div v-if="activeTab === 'users'" class="tab-panel">
        <div class="toolbar">
          <el-input
            v-model="userKeyword"
            placeholder="搜索用户名、昵称、手机或邮箱..."
            clearable
            style="max-width: 300px"
            @keyup.enter="loadUsers"
            @clear="loadUsers"
          />
          <button type="button" class="btn-ink btn-sm" @click="loadUsers">查询用户</button>
        </div>

        <div v-loading="loadingUsers" class="table-glass-wrap">
          <el-table :data="users" empty-text="暂无匹配用户" style="width: 100%">
            <el-table-column prop="id" label="ID" width="64">
              <template #default="{ row }">
                <span class="num-tabular muted-text">#{{ row.id }}</span>
              </template>
            </el-table-column>

            <el-table-column label="账号与昵称" min-width="170">
              <template #default="{ row }">
                <div class="primary-cell">
                  <strong>{{ row.nickname || row.username }}</strong>
                  <span v-if="row.isCurrentUser" class="pill-badge pill-blue mini-pill">当前账号</span>
                </div>
                <div class="sub-cell">
                  <code>{{ row.username }}</code>
                  <span v-if="row.role"> · {{ row.role }}</span>
                </div>
              </template>
            </el-table-column>

            <el-table-column label="权限角色" width="142">
              <template #default="{ row }">
                <span v-if="row.roleCode === 'ADMIN'" class="pill-badge pill-lavender">ADMIN 管理员</span>
                <span v-else class="pill-badge pill-blue">OWNER 主理人</span>
              </template>
            </el-table-column>

            <el-table-column label="名下门店 / 订单" width="140">
              <template #default="{ row }">
                <div class="num-tabular primary-cell">
                  <strong>{{ row.storeCount ?? 0 }}</strong> 家在营
                </div>
                <div class="num-tabular sub-cell">
                  累计 {{ Number(row.totalOrders ?? 0).toLocaleString() }} 单
                </div>
              </template>
            </el-table-column>

            <el-table-column label="联系方式" min-width="155" show-overflow-tooltip>
              <template #default="{ row }">
                <div class="sub-cell">{{ row.phone || '未填写手机' }}</div>
                <div class="sub-cell">{{ row.email || '未填写邮箱' }}</div>
              </template>
            </el-table-column>

            <el-table-column label="状态" width="115">
              <template #default="{ row }">
                <div class="status-switch-cell">
                  <el-switch
                    :model-value="row.status === 1"
                    :disabled="row.isCurrentUser || togglingUserId === row.id"
                    @change="(val: any) => handleToggleUserStatus(row, Boolean(val))"
                  />
                  <span :class="row.status === 1 ? 'text-green' : 'text-red'" class="status-word">
                    {{ row.status === 1 ? '正常' : '已禁用' }}
                  </span>
                </div>
              </template>
            </el-table-column>

            <el-table-column label="操作" width="188" align="right">
              <template #default="{ row }">
                <div class="row-actions">
                  <button
                    type="button"
                    class="action-btn"
                    :disabled="resettingPwdUserId === row.id || deletingUserId === row.id"
                    @click="handleResetPassword(row)"
                  >
                    {{ resettingPwdUserId === row.id ? '重置中...' : '重置密码' }}
                  </button>
                  <button
                    type="button"
                    class="action-btn danger"
                    :disabled="row.isCurrentUser || deletingUserId === row.id"
                    :title="row.isCurrentUser ? '不能删除当前登录账号' : '彻底删除该用户及其名下所有门店和数据'"
                    @click="handleDeleteUser(row)"
                  >
                    {{ deletingUserId === row.id ? '删除中...' : '删除用户' }}
                  </button>
                </div>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </div>

      <!-- Tab 2：全局门店治理 -->
      <div v-else-if="activeTab === 'stores'" class="tab-panel">
        <div class="toolbar">
          <el-input
            v-model="storeKeyword"
            placeholder="搜索门店名、业态、城市或归属老板..."
            clearable
            style="max-width: 300px"
            @keyup.enter="loadStores"
            @clear="loadStores"
          />
          <el-select
            v-model="storeStatusFilter"
            placeholder="全部状态"
            clearable
            style="width: 140px"
            @change="loadStores"
          >
            <el-option label="在营门店" :value="1" />
            <el-option label="已归档门店" :value="0" />
          </el-select>
          <button type="button" class="btn-ink btn-sm" @click="loadStores">筛选门店</button>
        </div>

        <div v-loading="loadingStores" class="table-glass-wrap">
          <el-table :data="stores" empty-text="暂无匹配门店" style="width: 100%">
            <el-table-column prop="id" label="门店 ID" width="85">
              <template #default="{ row }">
                <span class="num-tabular batch-id">#{{ row.id }}</span>
              </template>
            </el-table-column>

            <el-table-column label="门店与业态" min-width="200">
              <template #default="{ row }">
                <div class="primary-cell">
                  <strong>{{ row.storeName }}</strong>
                </div>
                <div class="sub-cell">
                  {{ row.industryType || '通用业态' }} · {{ row.city || '未填写城市' }}
                </div>
              </template>
            </el-table-column>

            <el-table-column label="归属老板" min-width="150">
              <template #default="{ row }">
                <div class="primary-cell">{{ row.ownerNickname || row.ownerUsername }}</div>
                <div class="sub-cell"><code>{{ row.ownerUsername }}</code></div>
              </template>
            </el-table-column>

            <el-table-column label="订单数 / SKU 数" width="150">
              <template #default="{ row }">
                <div class="num-tabular primary-cell">
                  <strong>{{ Number(row.orderCount ?? 0).toLocaleString() }}</strong> 单
                </div>
                <div class="num-tabular sub-cell">{{ row.skuCount ?? 0 }} 个 SKU</div>
              </template>
            </el-table-column>

            <el-table-column label="最近导入时间" width="165">
              <template #default="{ row }">
                <span class="num-tabular sub-cell">{{ formatDateTime(row.lastImportAt) }}</span>
              </template>
            </el-table-column>

            <el-table-column label="状态" width="95">
              <template #default="{ row }">
                <span v-if="row.status === 1" class="pill-badge pill-green">在营</span>
                <span v-else class="pill-badge pill-red">已归档</span>
              </template>
            </el-table-column>

            <el-table-column label="治理操作" width="196" align="right">
              <template #default="{ row }">
                <div class="row-actions">
                  <button
                    type="button"
                    class="action-btn warn"
                    :disabled="clearingStoreId === row.id"
                    @click="handleAdminClearStore(row)"
                  >
                    {{ clearingStoreId === row.id ? '清空中...' : '清空数据' }}
                  </button>
                  <button
                    v-if="row.status === 1"
                    type="button"
                    class="action-btn danger"
                    :disabled="archivingStoreId === row.id"
                    @click="handleAdminArchiveStore(row)"
                  >
                    {{ archivingStoreId === row.id ? '归档中...' : '归档废店' }}
                  </button>
                  <span v-else class="muted-text">已归档</span>
                </div>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </div>

      <!-- Tab 3：全平台导入审计 -->
      <div v-else class="tab-panel">
        <div class="toolbar">
          <el-input
            v-model="batchKeyword"
            placeholder="搜索文件名、门店名或操作用户名..."
            clearable
            style="max-width: 300px"
            @keyup.enter="loadBatches"
            @clear="loadBatches"
          />
          <el-select
            v-model="batchStatusFilter"
            placeholder="全部状态"
            clearable
            style="width: 140px"
            @change="loadBatches"
          >
            <el-option label="有效批次" :value="1" />
            <el-option label="已撤销批次" :value="0" />
          </el-select>
          <button type="button" class="btn-ink btn-sm" @click="loadBatches">查询流水</button>
        </div>

        <div v-loading="loadingBatches" class="table-glass-wrap">
          <el-table :data="batches" empty-text="全平台暂无导入审计流水" style="width: 100%">
            <el-table-column prop="id" label="批次号" width="85">
              <template #default="{ row }">
                <span class="num-tabular batch-id">#{{ row.id }}</span>
              </template>
            </el-table-column>

            <el-table-column label="所属门店" min-width="165">
              <template #default="{ row }">
                <div class="primary-cell"><strong>{{ row.storeName }}</strong></div>
                <div class="sub-cell">Store #{{ row.storeId }} · {{ row.industryType || '门店' }}</div>
              </template>
            </el-table-column>

            <el-table-column label="操作人" width="120">
              <template #default="{ row }">
                <code>{{ row.operatorUsername || 'system' }}</code>
              </template>
            </el-table-column>

            <el-table-column prop="fileName" label="导入文件" min-width="190" show-overflow-tooltip>
              <template #default="{ row }">
                <div class="primary-cell">{{ row.fileName }}</div>
                <div class="sub-cell num-tabular">{{ row.alignedDateRange || '未标注周期' }}</div>
              </template>
            </el-table-column>

            <el-table-column label="方式" width="115">
              <template #default="{ row }">
                <span class="pill-badge" :class="getImportTypeBadgeClass(row.importType)">
                  {{ getImportTypeLabel(row.importType) }}
                </span>
              </template>
            </el-table-column>

            <el-table-column label="入库行数" width="115">
              <template #default="{ row }">
                <div class="num-tabular primary-cell">
                  <strong>{{ row.importedRows ?? 0 }}</strong> / {{ row.totalRows ?? 0 }}
                </div>
                <div v-if="row.newSkuCount > 0" class="sub-cell num-tabular">+{{ row.newSkuCount }} SKU</div>
              </template>
            </el-table-column>

            <el-table-column label="导入时间" width="160">
              <template #default="{ row }">
                <span class="num-tabular sub-cell">{{ formatDateTime(row.createdAt) }}</span>
              </template>
            </el-table-column>

            <el-table-column label="状态" width="105">
              <template #default="{ row }">
                <span v-if="row.status === 1" class="pill-badge pill-green">有效</span>
                <span v-else class="pill-badge pill-red">已撤销</span>
              </template>
            </el-table-column>

            <el-table-column label="跨店治理" width="128" align="right">
              <template #default="{ row }">
                <button
                  v-if="row.status === 1"
                  type="button"
                  class="action-btn danger"
                  :disabled="rollingBackBatchId === row.id"
                  @click="handleAdminRollbackBatch(row)"
                >
                  {{ rollingBackBatchId === row.id ? '撤销中...' : '撤销错误批次' }}
                </button>
                <span v-else class="muted-text">已回滚</span>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </div>
    </section>

    <!-- 重置用户密码安全弹窗（强制设置独立强临时密码，严禁留空与公开默认值） -->
    <el-dialog
      v-model="resetPwdDialogVisible"
      title="重置用户临时登录密码"
      width="460px"
      destroy-on-close
    >
      <div class="reset-pwd-body">
        <p class="reset-pwd-tip">
          正在为账号 <code>{{ resetPwdTarget?.username }}</code>（{{ resetPwdTarget?.nickname || '未命名' }}）设置独立临时密码。
          <strong>重置后该账号的所有既有登录会话将立即失效</strong>，需使用新密码重新登录。
        </p>

        <div class="reset-pwd-field">
          <label for="admin-reset-pwd-input">独立临时密码（至少 8 位，禁止弱口令）*</label>
          <div class="reset-pwd-input-row">
            <el-input
              id="admin-reset-pwd-input"
              v-model="resetPwdValue"
              placeholder="请输入至少 8 位独立临时密码"
              clearable
            />
            <button type="button" class="btn-ghost btn-sm" @click="generateRandomTempPassword">
              随机生成
            </button>
            <button
              type="button"
              class="btn-ghost btn-sm"
              :disabled="!resetPwdValue.trim()"
              @click="copyTempPassword"
            >
              复制
            </button>
          </div>
        </div>
      </div>

      <template #footer>
        <div class="dialog-footer">
          <button type="button" class="btn-ghost btn-sm" @click="resetPwdDialogVisible = false">取消</button>
          <button
            type="button"
            class="btn-ink btn-sm"
            :disabled="resettingPwdUserId !== null || resetPwdValue.trim().length < 8"
            @click="confirmResetPassword"
          >
            {{ resettingPwdUserId !== null ? '正在重置并撤销会话...' : '确认重置并撤销既有会话' }}
          </button>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '../api'
import { authState, bumpAlertSync, currentStore, setAlertCount, setStoresCache } from '../stores/auth'

type AdminTab = 'users' | 'stores' | 'batches'

const activeTab = ref<AdminTab>('users')
const refreshingAll = ref(false)

// 平台概览 KPI
const loadingOverview = ref(false)
const overview = ref<any>({})

// Tab 1：用户管理
const users = ref<any[]>([])
const loadingUsers = ref(false)
const userKeyword = ref('')
const togglingUserId = ref<number | null>(null)
const resettingPwdUserId = ref<number | null>(null)
const resetPwdDialogVisible = ref(false)
const resetPwdTarget = ref<any>(null)
const resetPwdValue = ref('')
const deletingUserId = ref<number | null>(null)

// Tab 2：全局门店治理
const stores = ref<any[]>([])
const loadingStores = ref(false)
const storeKeyword = ref('')
const storeStatusFilter = ref<number | ''>('')
const clearingStoreId = ref<number | null>(null)
const archivingStoreId = ref<number | null>(null)

// Tab 3：全平台导入审计
const batches = ref<any[]>([])
const loadingBatches = ref(false)
const batchKeyword = ref('')
const batchStatusFilter = ref<number | ''>('')
const rollingBackBatchId = ref<number | null>(null)

const loadOverview = async () => {
  loadingOverview.value = true
  try {
    overview.value = await api.getAdminOverview()
  } catch (err: any) {
    ElMessage.error(err?.message || '获取平台概览指标失败')
  } finally {
    loadingOverview.value = false
  }
}

const loadUsers = async () => {
  loadingUsers.value = true
  try {
    const list = await api.getAdminUsers(userKeyword.value.trim())
    users.value = Array.isArray(list) ? list : []
  } catch (err: any) {
    ElMessage.error(err?.message || '加载用户列表失败')
  } finally {
    loadingUsers.value = false
  }
}

const loadStores = async () => {
  loadingStores.value = true
  try {
    const list = await api.getAdminStores({
      keyword: storeKeyword.value.trim(),
      status: storeStatusFilter.value
    })
    stores.value = Array.isArray(list) ? list : []
  } catch (err: any) {
    ElMessage.error(err?.message || '加载全局门店列表失败')
  } finally {
    loadingStores.value = false
  }
}

const loadBatches = async () => {
  loadingBatches.value = true
  try {
    const list = await api.getAdminBatches({
      keyword: batchKeyword.value.trim(),
      status: batchStatusFilter.value,
      limit: 100
    })
    batches.value = Array.isArray(list) ? list : []
  } catch (err: any) {
    ElMessage.error(err?.message || '加载全平台导入审计日志失败')
  } finally {
    loadingBatches.value = false
  }
}

const refreshAll = async () => {
  refreshingAll.value = true
  try {
    await Promise.all([loadOverview(), loadUsers(), loadStores(), loadBatches()])
  } finally {
    refreshingAll.value = false
  }
}

const switchTab = (tab: AdminTab) => {
  activeTab.value = tab
}

/** 启用 / 禁用用户账号 */
const handleToggleUserStatus = async (row: any, enable: boolean) => {
  const actionLabel = enable ? '启用' : '禁用'
  try {
    await ElMessageBox.confirm(
      enable
        ? `确定要重新启用账号「${row.username}（${row.nickname || ''}）」吗？`
        : `确定要禁用账号「${row.username}（${row.nickname || ''}）」吗？禁用后该账号当前登录态将立即被拦截失效。`,
      `确认${actionLabel}账号`,
      {
        type: enable ? 'info' : 'warning',
        confirmButtonText: `确认${actionLabel}`,
        cancelButtonText: '取消'
      }
    )
  } catch {
    return
  }

  togglingUserId.value = row.id
  try {
    const res = await api.updateAdminUserStatus(row.id, enable ? 1 : 0)
    ElMessage.success(res?.message || `已${actionLabel}用户`)
    await Promise.all([loadUsers(), loadOverview()])
  } catch (err: any) {
    ElMessage.error(err?.message || `${actionLabel}用户失败`)
  } finally {
    togglingUserId.value = null
  }
}

/** 打开重置用户密码弹窗（强制显式设置独立临时密码，禁止公开默认值） */
const handleResetPassword = (row: any) => {
  resetPwdTarget.value = row
  resetPwdValue.value = ''
  resetPwdDialogVisible.value = true
}

/** 使用浏览器密码学安全随机源生成 12 位独立临时密码 */
const generateRandomTempPassword = () => {
  const upper = 'ABCDEFGHJKLMNPQRSTUVWXYZ'
  const lower = 'abcdefghijkmnopqrstuvwxyz'
  const digits = '23456789'
  const symbols = '!@#$%^&*'
  const all = upper + lower + digits + symbols
  const buf = new Uint32Array(12)
  window.crypto.getRandomValues(buf)
  const chars = [
    upper[buf[0] % upper.length],
    lower[buf[1] % lower.length],
    digits[buf[2] % digits.length],
    symbols[buf[3] % symbols.length]
  ]
  for (let i = 4; i < 12; i++) {
    chars.push(all[buf[i] % all.length])
  }
  resetPwdValue.value = chars.join('')
}

/** 复制临时密码到剪贴板以便管理员安全交付给门店主理人 */
const copyTempPassword = async () => {
  const pwd = resetPwdValue.value.trim()
  if (!pwd) return
  try {
    await navigator.clipboard.writeText(pwd)
    ElMessage.success('临时密码已复制，请通过安全通道告知该用户')
  } catch {
    ElMessage.info('请手动选中并复制输入框中的临时密码')
  }
}

/** 提交重置密码并立即撤销目标账号既有登录会话 */
const confirmResetPassword = async () => {
  const row = resetPwdTarget.value
  const newPwd = resetPwdValue.value.trim()
  if (!row) return
  if (newPwd.length < 8) {
    ElMessage.warning('必须显式输入至少 8 位独立临时密码')
    return
  }

  resettingPwdUserId.value = row.id
  try {
    const res = await api.resetAdminUserPassword(row.id, newPwd)
    ElMessage.success(res?.message || '密码已重置，该账号既有会话已全部失效')
    resetPwdDialogVisible.value = false
    resetPwdValue.value = ''
  } catch (err: any) {
    ElMessage.error(err?.message || '重置密码失败')
  } finally {
    resettingPwdUserId.value = null
  }
}

/** 彻底删除指定用户及其名下全部门店与经营流水 */
const handleDeleteUser = async (row: any) => {
  try {
    await ElMessageBox.confirm(
      `确定彻底删除用户「${row.username}（${row.nickname || ''}）」吗？该用户名下的 ${row.totalStoreCount ?? row.storeCount ?? 0} 家门店、${Number(row.totalOrders ?? 0).toLocaleString()} 条订单流水及相关商品/审计记录将被永久清除且不可恢复！`,
      '危险操作：确认彻底删除用户',
      {
        type: 'error',
        confirmButtonText: '确认彻底删除',
        cancelButtonText: '取消'
      }
    )
  } catch {
    return
  }

  deletingUserId.value = row.id
  try {
    const res = await api.deleteAdminUser(row.id)
    ElMessage.success(res?.message || `已删除用户「${row.username}」`)
    await refreshAll()
  } catch (err: any) {
    ElMessage.error(err?.message || '删除用户失败')
  } finally {
    deletingUserId.value = null
  }
}

/** 若操作了当前登录管理员自己名下的门店，自动同步刷新侧边栏门店列表与告警角标 */
const syncOwnStoresIfAffected = async (ownerUserId?: number, affectedStoreId?: number) => {
  if (ownerUserId && authState.user?.id === ownerUserId) {
    try {
      const latestStores = await api.getStores()
      setStoresCache(latestStores)
      if (affectedStoreId && authState.currentStoreId === affectedStoreId) {
        authState.storeVersion += 1
        const threshold = Number(currentStore.value?.marginThreshold ?? 25)
        const alerts: any = await api.getAlerts(threshold, false)
        if (Array.isArray(alerts)) {
          setAlertCount(alerts.filter((a: any) => a.status === 0).length)
        }
        bumpAlertSync()
      }
    } catch {
      // 忽略刷新异常
    }
  }
}

/** 管理员一键清空任意门店的全部业务数据 */
const handleAdminClearStore = async (row: any) => {
  try {
    await ElMessageBox.confirm(
      `确定清空门店「${row.storeName}（归属：${row.ownerUsername}）」的全部订单流水、商品 SKU、备货、营销与告警数据吗？门店档案将保留并恢复为空白店。`,
      '确认清空门店业务数据',
      {
        type: 'warning',
        confirmButtonText: '确认清空',
        cancelButtonText: '取消'
      }
    )
  } catch {
    return
  }

  clearingStoreId.value = row.id
  try {
    const res = await api.clearAdminStoreData(row.id)
    ElMessage.success(res?.message || `已清空门店「${row.storeName}」业务数据`)
    await syncOwnStoresIfAffected(row.ownerUserId, row.id)
    await refreshAll()
  } catch (err: any) {
    ElMessage.error(err?.message || '清空门店数据失败')
  } finally {
    clearingStoreId.value = null
  }
}

/** 管理员归档清理测试废店 */
const handleAdminArchiveStore = async (row: any) => {
  const isLastStore = Number(row.ownerActiveStoreCount ?? 0) <= 1
  const warningText = isLastStore
    ? `【特别提醒】「${row.storeName}」是账号 ${row.ownerUsername} 名下最后 1 家在营门店！归档后该账号将暂无可用门店（需重新创建门店才可访问单店看板）。确认强制归档吗？`
    : `确定将门店「${row.storeName}（归属：${row.ownerUsername}）」标记为归档废店吗？归档后前台切换器将不再展示该店。`

  try {
    await ElMessageBox.confirm(warningText, isLastStore ? '强制归档最后一家门店' : '确认归档测试废店', {
      type: isLastStore ? 'error' : 'warning',
      confirmButtonText: '确认归档',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }

  archivingStoreId.value = row.id
  try {
    const res = await api.archiveAdminStore(row.id)
    ElMessage.success(res?.message || `已归档门店「${row.storeName}」`)
    await syncOwnStoresIfAffected(row.ownerUserId, row.id)
    await refreshAll()
  } catch (err: any) {
    ElMessage.error(err?.message || '归档门店失败')
  } finally {
    archivingStoreId.value = null
  }
}

/** 管理员跨门店一键撤销错误导入批次 */
const handleAdminRollbackBatch = async (row: any) => {
  try {
    await ElMessageBox.confirm(
      `确定跨店撤销「${row.storeName}」的导入批次 #${row.id}（文件：${row.fileName}，共 ${row.importedRows ?? 0} 条订单）吗？\n\n撤销范围说明：仅精准删除本批次写入的订单流水及不再被其他有效订单引用的孤立商品 SKU，并刷新对应门店看板缓存；若该批次曾以「覆盖清空旧数据」模式导入，撤销本批次不会恢复此前已被覆盖清除的历史旧流水。`,
      '确认跨店撤销错误批次',
      {
        type: 'warning',
        confirmButtonText: '确认撤销回滚',
        cancelButtonText: '取消'
      }
    )
  } catch {
    return
  }

  rollingBackBatchId.value = row.id
  try {
    const res = await api.rollbackAdminBatch(row.id)
    ElMessage.success(res?.message || `已撤销批次 #${row.id}`)
    await refreshAll()
  } catch (err: any) {
    ElMessage.error(err?.message || '撤销批次失败')
  } finally {
    rollingBackBatchId.value = null
  }
}

const getImportTypeLabel = (type: string) => {
  if (type === 'SMART_ETL') return 'AI Smart ETL'
  if (type === 'CSV') return '标准 CSV'
  if (type === 'DEMO') return '示例数据集'
  return type || '未知'
}

const getImportTypeBadgeClass = (type: string) => {
  if (type === 'SMART_ETL') return 'pill-blue'
  if (type === 'CSV') return 'pill-lavender'
  return 'pill-amber'
}

const formatDateTime = (raw?: string) => {
  if (!raw) return '—'
  return String(raw).replace('T', ' ').slice(0, 19)
}

onMounted(() => {
  refreshAll()
})
</script>

<style scoped>
.admin-page {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.title-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.page-title {
  font-size: 26px;
  font-weight: 800;
  color: var(--ink-primary);
  letter-spacing: -0.025em;
}

.page-sub {
  margin-top: 4px;
  font-size: 13px;
  color: var(--ink-muted);
}

.head-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

/* KPI 卡片 */
.kpi-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 20px 22px;
}

.kpi-label {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ink-muted);
}

.kpi-value {
  font-size: 30px;
  font-weight: 800;
  color: var(--ink-primary);
  letter-spacing: -0.03em;
  line-height: 1.1;
}

.kpi-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 2px;
}

.kpi-muted {
  font-size: 12px;
  color: var(--ink-muted);
}

/* 主工作区与 Tab 切换条 */
.workspace-card {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.tab-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  border-bottom: 1px solid var(--border-hairline);
  padding-bottom: 14px;
  flex-wrap: wrap;
  gap: 12px;
}

.tab-pills {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.55);
  border: 1px solid rgba(255, 255, 255, 0.8);
  flex-wrap: wrap;
}

.tab-pill {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  height: 36px;
  padding: 0 16px;
  border-radius: 10px;
  border: 1px solid transparent;
  background: transparent;
  color: var(--ink-secondary);
  font-size: 13.5px;
  font-weight: 600;
  cursor: pointer;
  transition: background-color 0.18s ease, color 0.18s ease, box-shadow 0.18s ease;
}

.tab-pill:hover {
  color: var(--ink-primary);
  background: rgba(255, 255, 255, 0.55);
}

.tab-pill.active {
  background: linear-gradient(135deg, rgba(255, 255, 255, 0.96), rgba(237, 233, 254, 0.85));
  border-color: rgba(255, 255, 255, 0.95);
  color: var(--ink-primary);
  box-shadow: 0 4px 12px rgba(139, 92, 246, 0.14);
}

.tab-count {
  min-width: 22px;
  height: 20px;
  padding: 0 6px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.06);
  color: var(--ink-secondary);
  font-size: 11px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.tab-pill.active .tab-count {
  background: rgba(139, 92, 246, 0.14);
  color: #5b21b6;
}

.tab-panel {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.btn-sm {
  height: 34px;
  padding: 0 14px;
  font-size: 12.5px;
}

.table-glass-wrap {
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.48);
  border: 1px solid var(--border-hairline);
  padding: 4px 12px 8px;
}

.primary-cell {
  display: flex;
  align-items: center;
  gap: 6px;
  color: var(--ink-primary);
  font-size: 13px;
}

.sub-cell {
  margin-top: 2px;
  font-size: 11.5px;
  color: var(--ink-muted);
}

.sub-cell code,
.table-glass-wrap code {
  background: rgba(241, 245, 249, 0.85);
  padding: 1px 6px;
  border-radius: 5px;
  color: var(--ink-secondary);
  font-family: 'JetBrains Mono', monospace;
  font-size: 11.5px;
}

.mini-pill {
  padding: 1px 6px;
  font-size: 10.5px;
}

.batch-id {
  font-weight: 700;
  color: var(--brand-blue-vivid);
}

.muted-text {
  font-size: 12px;
  color: var(--ink-muted);
}

.status-switch-cell {
  display: flex;
  align-items: center;
  gap: 8px;
}

.status-word {
  font-size: 12px;
  font-weight: 600;
}

.text-green {
  color: var(--semantic-green-text);
}

.text-red {
  color: var(--semantic-red-text);
}

.row-actions {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.action-btn {
  padding: 5px 11px;
  border-radius: 8px;
  border: 1px solid rgba(37, 99, 235, 0.28);
  background: rgba(255, 255, 255, 0.8);
  color: var(--brand-blue-vivid);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  transition: background-color 0.16s ease, border-color 0.16s ease;
}

.action-btn:hover:not(:disabled) {
  background: #eff6ff;
  border-color: rgba(37, 99, 235, 0.5);
}

.action-btn.warn {
  border-color: rgba(217, 119, 6, 0.3);
  color: #b45309;
}

.action-btn.warn:hover:not(:disabled) {
  background: #fffbeb;
  border-color: rgba(217, 119, 6, 0.52);
}

.action-btn.danger {
  border-color: rgba(239, 68, 68, 0.3);
  color: #dc2626;
}

.action-btn.danger:hover:not(:disabled) {
  background: #fef2f2;
  border-color: rgba(220, 38, 38, 0.52);
}

.action-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.reset-pwd-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.reset-pwd-tip {
  font-size: 13px;
  line-height: 1.65;
  color: var(--ink-secondary);
}

.reset-pwd-tip code {
  background: rgba(241, 245, 249, 0.9);
  padding: 1px 6px;
  border-radius: 5px;
  color: var(--ink-primary);
  font-family: 'JetBrains Mono', monospace;
}

.reset-pwd-field {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.reset-pwd-field label {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--ink-primary);
}

.reset-pwd-input-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.dialog-footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
}
</style>
