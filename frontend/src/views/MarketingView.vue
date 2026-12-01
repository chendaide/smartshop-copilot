<template>
  <div class="marketing-page">
    <div class="page-head">
      <div>
        <h1 class="page-title">AI 营销工坊</h1>
        <p class="page-sub">自动校验商品零售价与单位成本，生成毛利守底促销策略与全渠道可发布文案</p>
      </div>
    </div>

    <div class="marketing-grid">
      <!-- 左侧：参数配置面板 -->
      <section class="surface-card config-card">
        <div class="block-header">
          <span class="block-title">营销策略配置</span>
        </div>

        <el-form label-position="top">
          <el-form-item label="目标商品（自动标注低毛利 / 滞销关注品）">
            <el-select v-model="form.skuCode" style="width: 100%" filterable>
              <el-option
                v-for="p in products"
                :key="p.skuCode"
                :label="formatProductLabel(p)"
                :value="p.skuCode"
              />
            </el-select>
          </el-form-item>

          <el-form-item label="营销目标">
            <div class="seg-group">
              <button
                v-for="g in goalOptions"
                :key="g.value"
                type="button"
                class="seg-btn"
                :class="{ active: form.campaignGoal === g.value }"
                @click="form.campaignGoal = g.value"
              >
                {{ g.label }}
              </button>
            </div>
          </el-form-item>

          <el-form-item label="投放渠道">
            <div class="seg-group">
              <button
                v-for="c in channelOptions"
                :key="c"
                type="button"
                class="seg-btn"
                :class="{ active: form.channel === c }"
                @click="form.channel = c"
              >
                {{ c }}
              </button>
            </div>
          </el-form-item>

          <button
            type="button"
            class="btn-ink full-btn"
            :disabled="generating"
            @click="handleGenerate"
          >
            {{ generating ? '正在生成方案...' : '一键生成毛利守底策略与文案' }}
          </button>
        </el-form>

        <div class="guard-note">
          <strong>AI 毛利底线保护：</strong>系统实时读取数据库中的售价与单位成本，自动锁死安全促销底价，避免盲目打折造成“越卖越亏”。
        </div>
      </section>

      <!-- 右侧：方案与文案预览区 -->
      <section class="surface-card preview-card" v-loading="generating">
        <div class="block-header">
          <span class="block-title">生成方案与推广文案</span>
          <button v-if="currentResult" type="button" class="btn-ghost" @click="copyText">
            一键复制文案
          </button>
        </div>

        <template v-if="currentResult">
          <div class="price-grid">
            <div class="price-tile">
              <span>标准售价</span>
              <strong class="num-tabular">¥ {{ currentResult.product.unitPrice }}</strong>
            </div>
            <div class="price-tile">
              <span>单位成本</span>
              <strong class="num-tabular">¥ {{ currentResult.product.unitCost }}</strong>
            </div>
            <div class="price-tile">
              <span>标称毛利率</span>
              <strong class="num-tabular">{{ currentResult.grossMarginPct }}%</strong>
            </div>
            <div class="price-tile is-accent">
              <span>AI 安全促销价</span>
              <strong class="num-tabular">¥ {{ currentResult.recommendedPromoPrice }}</strong>
            </div>
          </div>

          <div class="strategy-card">
            <div class="sub-head">定制定价与满减组合策略</div>
            <p>{{ currentResult.campaign.discountStrategy }}</p>
          </div>

          <div class="copy-card">
            <div class="sub-head">
              <span>{{ currentResult.campaign.channel }} 专属推广文案</span>
              <span
                class="pill-badge"
                :class="currentResult.engineMode === 'REAL_MAAS' ? 'pill-green' : 'pill-lavender'"
              >
                {{ currentResult.engineMode === 'REAL_MAAS' ? '华为云 MaaS 生成' : '智能模板引擎生成' }}
              </span>
            </div>
            <pre class="copy-pre">{{ currentResult.campaign.copywriting }}</pre>
          </div>
        </template>

        <div v-else class="empty-preview">
          <div class="empty-icon" aria-hidden="true">
            <svg width="30" height="30" viewBox="0 0 24 24" fill="none" stroke="#8B5CF6" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M12 2L15 8.5L22 9.5L17 14.5L18.2 21.5L12 18.2L5.8 21.5L7 14.5L2 9.5L9 8.5L12 2Z" />
            </svg>
          </div>
          <div class="empty-title">准备生成高转化门店文案</div>
          <div class="empty-desc">在左侧选择商品、营销目标与渠道，点击按钮即可获得带毛利保护的完整方案</div>
        </div>
      </section>
    </div>

    <!-- 历史归档 -->
    <section class="surface-card">
      <div class="block-header">
        <span class="block-title">历史 AI 营销方案归档</span>
        <span class="block-subtitle num-tabular">{{ historyList.length }} 条记录</span>
      </div>
      <el-table :data="historyList" style="width: 100%">
        <el-table-column prop="targetSku" label="目标商品" width="168" />
        <el-table-column label="营销目标" width="108">
          <template #default="{ row }">
            <span class="pill-badge pill-lavender">{{ row.campaignGoal }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="channel" label="投放渠道" width="112" />
        <el-table-column prop="discountStrategy" label="定价与组合策略" min-width="250" show-overflow-tooltip />
        <el-table-column prop="copywriting" label="推广文案预览" min-width="280" show-overflow-tooltip />
      </el-table>
    </section>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api } from '../api'

const products = ref<any[]>([])
const historyList = ref<any[]>([])
const generating = ref(false)
const currentResult = ref<any>(null)

const goalOptions = [
  { label: '清滞销', value: '清滞销' },
  { label: '提复购', value: '提复购' },
  { label: '拉新客', value: '拉新客' }
]
const channelOptions = ['美团团购', '抖音短视频', '微信社群']

const form = reactive({
  skuCode: 'SKU011',
  campaignGoal: '清滞销',
  channel: '美团团购'
})

const formatProductLabel = (p: any) => {
  const margin = (((Number(p.unitPrice) - Number(p.unitCost)) / Number(p.unitPrice)) * 100).toFixed(1)
  const tag =
    p.skuCode === 'SKU011' ? ' [滞销关注]' : Number(margin) < 25 ? ' [低毛利警告]' : ''
  return `${p.skuCode} · ${p.productName}（¥${p.unitPrice} / 毛利率 ${margin}%）${tag}`
}

const loadBase = async () => {
  try {
    products.value = await api.getProducts()
    historyList.value = await api.getMarketingList()
  } catch {
    // 后端未启动时忽略
  }
}

const handleGenerate = async () => {
  generating.value = true
  try {
    currentResult.value = await api.generateMarketing({ ...form })
    ElMessage.success('营销策略与推广文案已生成并归档')
    historyList.value = await api.getMarketingList()
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    generating.value = false
  }
}

const copyText = async () => {
  const text = currentResult.value?.campaign?.copywriting
  if (!text) return
  await navigator.clipboard.writeText(text)
  ElMessage.success('推广文案已复制到剪贴板')
}

onMounted(() => {
  loadBase()
})
</script>

<style scoped>
.marketing-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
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

.marketing-grid {
  display: grid;
  grid-template-columns: 380px 1fr;
  gap: 18px;
}

.seg-group {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  width: 100%;
}

/* 玻璃分段按钮 */
.seg-btn {
  height: 36px;
  border-radius: 11px;
  border: 1px solid var(--glass-border);
  background: rgba(255, 255, 255, 0.5);
  color: var(--ink-secondary);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  transition: background 0.2s ease, box-shadow 0.2s ease, color 0.2s ease;
}

.seg-btn:hover {
  background: rgba(255, 255, 255, 0.8);
}

.seg-btn:focus-visible {
  outline: 2px solid var(--brand-blue);
  outline-offset: 2px;
}

.seg-btn.active {
  background: linear-gradient(135deg, rgba(255, 255, 255, 0.95), rgba(237, 233, 254, 0.9));
  border-color: rgba(255, 255, 255, 0.95);
  color: var(--ink-primary);
  font-weight: 700;
  box-shadow: 0 6px 16px rgba(139, 92, 246, 0.16), inset 0 1px 0 #ffffff;
}

.full-btn {
  width: 100%;
  height: 42px;
  margin-top: 6px;
}

.guard-note {
  margin-top: 18px;
  padding: 14px 16px;
  background: var(--glass-bg-soft);
  border: 1px solid var(--glass-border-soft);
  border-radius: 14px;
  font-size: 12.5px;
  color: var(--ink-secondary);
  line-height: 1.65;
}

.price-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}

.price-tile {
  background: rgba(255, 255, 255, 0.55);
  border: 1px solid var(--glass-border);
  border-radius: 14px;
  padding: 12px 14px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.9);
}

.price-tile span {
  font-size: 12px;
  color: var(--ink-muted);
}

.price-tile strong {
  font-size: 19px;
  font-weight: 800;
  color: var(--ink-primary);
}

.price-tile.is-accent {
  background: linear-gradient(145deg, rgba(219, 234, 254, 0.85), rgba(237, 233, 254, 0.75));
}

.price-tile.is-accent strong {
  color: var(--brand-blue);
}

.strategy-card {
  padding: 16px 18px;
  border-radius: 14px;
  background: rgba(220, 252, 231, 0.6);
  border: 1px solid rgba(255, 255, 255, 0.7);
  margin-bottom: 14px;
}

.strategy-card p {
  font-size: 13.5px;
  color: #166534;
  line-height: 1.65;
}

.sub-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-primary);
  margin-bottom: 8px;
}

.copy-card {
  padding: 16px 18px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.55);
  border: 1px solid var(--glass-border);
}

.copy-pre {
  white-space: pre-wrap;
  font-family: inherit;
  font-size: 13.5px;
  line-height: 1.8;
  color: #1e293b;
}

.empty-preview {
  padding: 56px 20px;
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;
}

.empty-icon {
  width: 58px;
  height: 58px;
  border-radius: 16px;
  margin-bottom: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  background: linear-gradient(145deg, rgba(255, 255, 255, 0.9), rgba(237, 233, 254, 0.8));
  border: 1px solid rgba(255, 255, 255, 0.9);
  box-shadow: 0 8px 20px rgba(139, 92, 246, 0.15);
}

.empty-title {
  font-size: 16px;
  font-weight: 700;
  color: var(--ink-primary);
}

.empty-desc {
  margin-top: 6px;
  font-size: 13px;
  color: var(--ink-muted);
}

@media (max-width: 1080px) {
  .marketing-grid {
    grid-template-columns: 1fr;
  }

  .price-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
