<template>
  <div class="marketing-page">
    <div class="page-head">
      <div>
        <h1 class="page-title">AI 营销工坊</h1>
        <p class="page-sub">
          基于当前门店真实售价、成本与 {{ storeMarginThreshold }}% 毛利红线确定性核算单品/组合定价，由 AI 输出可发布推广文案
        </p>
      </div>
    </div>

    <div class="marketing-grid" :class="{ 'is-empty': !currentResult }">
      <!-- 左侧：参数配置面板 -->
      <section class="surface-card config-card">
        <div class="block-header">
          <span class="block-title">营销策略配置</span>
          <span class="pill-badge pill-lavender num-tabular">红线 {{ storeMarginThreshold }}%</span>
        </div>

        <el-form label-position="top">
          <el-form-item label="目标商品（按当前门店真实告警与红线自动标注）">
            <el-select v-model="form.skuCode" style="width: 100%" filterable placeholder="请选择当前门店在售商品">
              <el-option
                v-for="p in products"
                :key="p.skuCode"
                :label="formatProductLabel(p)"
                :value="p.skuCode"
              />
            </el-select>
          </el-form-item>

          <el-form-item label="套餐搭档菜品（默认按风味自动匹配，也可自选）">
            <el-select
              v-model="form.anchorSkuCode"
              style="width: 100%"
              filterable
              clearable
              placeholder="自动匹配最佳风味搭档（留空即可）"
            >
              <el-option
                v-for="p in anchorCandidates"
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
            :disabled="generating || !form.skuCode"
            @click="handleGenerate"
          >
            {{ generating ? '正在核算毛利并生成方案...' : '一键核算毛利底线并生成文案' }}
          </button>
        </el-form>

        <div class="guard-note">
          <strong>防亏本说明：</strong>所有单品底价、套餐售价与折后毛利率都由系统按门店真实成本精确算出；低于红线的菜自动锁死原价不准直降，改用高毛利招牌菜搭售保利，大模型只负责写文案不改价。
        </div>
      </section>

      <!-- 右侧：方案与文案预览区 -->
      <section class="surface-card preview-card" v-loading="generating">
        <div class="block-header">
          <span class="block-title">可核算毛利方案与推广文案</span>
          <button v-if="currentResult" type="button" class="btn-ghost" @click="copyText">
            一键复制文案
          </button>
        </div>

        <template v-if="currentResult">
          <!-- 若配置了真实 MaaS 但本次请求异常降级，透明提示 -->
          <div v-if="currentResult.degraded" class="degraded-banner">
            <strong>MaaS 调用降级提示：</strong>{{ currentResult.degradedReason || '华为云 MaaS 暂不可达，已平滑使用本地文案模板兜底（定价核算不受影响）。' }}
          </div>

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
              <strong class="num-tabular" :class="{ 'text-red': currentResult.pricingBreakdown?.belowMarginRedline }">
                {{ currentResult.grossMarginPct }}%
              </strong>
            </div>
            <div class="price-tile is-accent">
              <span>{{ currentResult.pricingBreakdown?.belowMarginRedline ? '单品保底价(禁直降)' : '单品安全促销价' }}</span>
              <strong class="num-tabular">¥ {{ currentResult.recommendedPromoPrice }}</strong>
            </div>
          </div>

          <!-- 后端确定性核算的“高毛利明星品 + 目标品”组合套餐毛利明细 -->
          <div v-if="currentResult.pricingBreakdown?.bundle" class="bundle-card">
            <div class="sub-head">
              <span>
                可核算组合套餐：{{ currentResult.pricingBreakdown.bundle.anchorProductName }} + {{ currentResult.product.productName }}
              </span>
              <span class="pill-badge pill-green num-tabular">
                折后组合毛利率 {{ currentResult.pricingBreakdown.bundle.bundleMarginPct }}%
              </span>
            </div>
            <div class="bundle-metrics num-tabular">
              <div>
                <span>组合原价</span>
                <strong>¥ {{ currentResult.pricingBreakdown.bundle.bundleOriginalPrice }}</strong>
              </div>
              <div>
                <span>推荐套餐价</span>
                <strong class="accent-price">¥ {{ currentResult.pricingBreakdown.bundle.bundlePromoPrice }}</strong>
              </div>
              <div>
                <span>顾客立省</span>
                <strong>¥ {{ currentResult.pricingBreakdown.bundle.bundleDiscountAmount }}</strong>
              </div>
              <div>
                <span>组合总成本</span>
                <strong>¥ {{ currentResult.pricingBreakdown.bundle.bundleTotalCost }}</strong>
              </div>
              <div>
                <span>单套实赚毛利</span>
                <strong class="profit-val">¥ {{ currentResult.pricingBreakdown.bundle.bundleProfit }}</strong>
              </div>
            </div>
            <div v-if="currentResult.pricingBreakdown.bundle.pairingReason" class="bundle-reason">
              <span
                class="pill-badge"
                :class="
                  currentResult.pricingBreakdown.bundle.selectionSource === 'MAAS_SMART'
                    ? 'pill-lavender'
                    : currentResult.pricingBreakdown.bundle.selectionSource === 'CO_PURCHASE'
                      ? 'pill-green'
                      : currentResult.pricingBreakdown.bundle.selectionSource === 'MANUAL_PICK'
                        ? 'pill-blue'
                        : 'pill-amber'
                "
              >
                {{
                  currentResult.pricingBreakdown.bundle.selectionSource === 'MAAS_SMART'
                    ? 'AI 风味搭配推荐'
                    : currentResult.pricingBreakdown.bundle.selectionSource === 'CO_PURCHASE'
                      ? `真实同单共现 ${currentResult.pricingBreakdown.bundle.coOrderCount} 次`
                      : currentResult.pricingBreakdown.bundle.selectionSource === 'MANUAL_PICK'
                        ? '店长自选搭档'
                        : '风味角色互补优选'
                }}
              </span>
              <span class="bundle-reason-text">{{ currentResult.pricingBreakdown.bundle.pairingReason }}</span>
            </div>

            <!-- 多风格风味备选搭档：支持店长一键切换不同组合并实时重算毛利与文案 -->
            <div v-if="bundleAlternatives.length > 1" class="bundle-alt-bar">
              <span class="bundle-alt-label">换个风味搭档：</span>
              <div class="bundle-alt-chips">
                <button
                  v-for="opt in bundleAlternatives"
                  :key="opt.anchorSkuCode"
                  type="button"
                  class="alt-chip num-tabular"
                  :class="{ active: opt.anchorSkuCode === currentResult.pricingBreakdown.bundle.anchorSkuCode }"
                  :disabled="generating"
                  @click="switchBundleAnchor(opt.anchorSkuCode)"
                >
                  <span>{{ opt.anchorProductName }}</span>
                  <small v-if="opt.anchorRoleLabel">{{ opt.anchorRoleLabel }}</small>
                  <em>毛利 {{ opt.bundleMarginPct }}%</em>
                </button>
              </div>
            </div>
          </div>

          <div class="strategy-card">
            <div class="sub-head">
              <span>推荐定价与套餐方案</span>
              <span class="pill-badge pill-green">
                {{
                  currentResult.pricingBreakdown?.belowMarginRedline
                    ? '单品禁直降 · 套餐保利'
                    : `已守住 ${storeMarginThreshold}% 毛利红线`
                }}
              </span>
            </div>
            <div class="strategy-lines">
              <div
                v-for="(line, idx) in strategyLines"
                :key="idx"
                class="strategy-line"
              >
                <span class="strategy-tag">{{ line.label }}</span>
                <span class="strategy-text">{{ line.body }}</span>
              </div>
            </div>
          </div>

          <div class="copy-card">
            <div class="sub-head">
              <span>{{ copyCardTitle }}</span>
              <div class="copy-head-actions">
                <span
                  class="pill-badge"
                  :class="currentResult.engineMode === 'REAL_MAAS' ? 'pill-green' : currentResult.degraded ? 'pill-amber' : 'pill-lavender'"
                >
                  {{
                    currentResult.engineMode === 'REAL_MAAS'
                      ? '华为云 MaaS 生成'
                      : currentResult.degraded
                        ? 'MaaS 降级 · 模板兜底'
                        : '智能模板引擎生成'
                  }}
                </span>
                <button type="button" class="copy-mini-btn" @click="copyText">复制</button>
              </div>
            </div>

            <div class="copy-preview">
              <div v-if="parsedCopy.headline" class="copy-headline">{{ parsedCopy.headline }}</div>
              <div class="copy-paragraphs">
                <p v-for="(para, idx) in parsedCopy.paragraphs" :key="idx">{{ para }}</p>
              </div>
              <div v-if="parsedCopy.hashtags.length" class="copy-tags">
                <span v-for="(tag, idx) in parsedCopy.hashtags" :key="idx" class="copy-tag">{{ tag }}</span>
              </div>
            </div>
          </div>
        </template>

        <div v-else class="empty-preview">
          <!-- 实时联动左侧当前选中商品的基础毛利摸底卡 -->
          <div v-if="selectedProductSummary" class="precheck-panel">
            <div class="precheck-head">
              <div class="precheck-name-wrap">
                <span class="precheck-kicker">当前待测算商品</span>
                <strong class="precheck-name">{{ selectedProductSummary.productName }}</strong>
                <span class="precheck-sku num-tabular">{{ selectedProductSummary.skuCode }}</span>
              </div>
              <span
                class="pill-badge num-tabular"
                :class="selectedProductSummary.belowRedline ? 'pill-red' : 'pill-green'"
              >
                {{
                  selectedProductSummary.belowRedline
                    ? `低于 ${storeMarginThreshold}% 红线 · 自动锁价搭售`
                    : `高于红线 · 可直降或组合促销`
                }}
              </span>
            </div>

            <div class="precheck-metrics num-tabular">
              <div class="precheck-tile">
                <span>当前标价</span>
                <strong>¥ {{ selectedProductSummary.unitPrice.toFixed(2) }}</strong>
              </div>
              <div class="precheck-tile">
                <span>单位成本</span>
                <strong>¥ {{ selectedProductSummary.unitCost.toFixed(2) }}</strong>
              </div>
              <div class="precheck-tile">
                <span>当前毛利率</span>
                <strong :class="{ 'text-red': selectedProductSummary.belowRedline }">
                  {{ selectedProductSummary.marginPct.toFixed(1) }}%
                </strong>
              </div>
              <div class="precheck-tile">
                <span>投放目标 / 渠道</span>
                <strong>{{ form.campaignGoal }} · {{ form.channel }}</strong>
              </div>
            </div>
          </div>

          <!-- 三步确定性核算 + AI 文案工作流预览 -->
          <div class="workflow-preview">
            <div class="workflow-step">
              <span class="step-num num-tabular">01</span>
              <div>
                <div class="step-title">成本与毛利红线锁底</div>
                <div class="step-desc">按门店真实售价与成本确定性核算保底价，守住 {{ storeMarginThreshold }}% 利润红线绝不亏本。</div>
              </div>
            </div>
            <div class="workflow-step">
              <span class="step-num num-tabular">02</span>
              <div>
                <div class="step-title">招牌菜风味搭档匹配</div>
                <div class="step-desc">结合门店连带共购数据与华为云大模型推荐 3 组高毛利搭档，支持一键切换对比。</div>
              </div>
            </div>
            <div class="workflow-step">
              <span class="step-num num-tabular">03</span>
              <div>
                <div class="step-title">{{ form.channel }}专属文案输出</div>
                <div class="step-desc">大模型只写贴合渠道语境的发布文案，绝不篡改任何定价与成本数字。</div>
              </div>
            </div>
          </div>

          <div class="empty-actions">
            <button
              type="button"
              class="btn-ink"
              :disabled="generating || !form.skuCode"
              @click="handleGenerate"
            >
              {{ generating ? '正在核算并生成...' : '立即生成当前商品促销方案' }}
            </button>
            <button
              v-if="historyList.length > 0"
              type="button"
              class="btn-ghost"
              @click="openHistoryDetail(historyList[0])"
            >
              查看最近一条历史方案
            </button>
          </div>
        </div>
      </section>
    </div>

    <!-- 历史归档 -->
    <section class="surface-card history-card">
      <div class="block-header history-header">
        <div>
          <span class="block-title">历史 AI 营销方案归档</span>
          <span class="block-subtitle">点击任意一行或「查看」可展开完整方案与推广文案</span>
        </div>
        <div class="history-tools">
          <el-input
            v-model="historyKeyword"
            size="small"
            clearable
            placeholder="搜索商品、渠道或目标..."
            style="width: 196px"
          />
          <span class="block-subtitle num-tabular">
            {{ historyKeyword.trim() ? `命中 ${filteredHistoryList.length} / ${historyList.length} 条` : `共 ${historyList.length} 条` }}
          </span>
        </div>
      </div>
      <el-table
        :data="pagedHistoryList"
        class="history-table"
        style="width: 100%"
        @row-click="openHistoryDetail"
      >
        <el-table-column prop="targetSku" label="目标商品" width="152" />
        <el-table-column label="营销目标" width="88">
          <template #default="{ row }">
            <span class="pill-badge pill-lavender">{{ row.campaignGoal }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="channel" label="投放渠道" width="92" />
        <el-table-column label="定价与组合策略" min-width="200">
          <template #default="{ row }">
            <div class="clamp-2">{{ row.discountStrategy }}</div>
          </template>
        </el-table-column>
        <el-table-column label="推广文案预览" min-width="210">
          <template #default="{ row }">
            <div class="clamp-2">{{ row.copywriting }}</div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="118" align="right">
          <template #default="{ row }">
            <div class="history-actions" @click.stop>
              <button type="button" class="copy-mini-btn" @click="openHistoryDetail(row)">查看</button>
              <button type="button" class="copy-mini-btn" @click="copyHistoryText(row.copywriting)">复制</button>
            </div>
          </template>
        </el-table-column>
      </el-table>
      <div v-if="filteredHistoryList.length > 5" class="history-pagination">
        <el-pagination
          v-model:current-page="historyPage"
          v-model:page-size="historyPageSize"
          :page-sizes="[5, 10, 20]"
          :total="filteredHistoryList.length"
          size="small"
          background
          layout="sizes, prev, pager, next"
        />
      </div>
    </section>

    <!-- 历史营销方案完整详情弹窗 -->
    <el-dialog
      v-model="detailVisible"
      width="640px"
      align-center
      destroy-on-close
      :title="activeHistory ? `${activeHistory.targetSku} · ${activeHistory.channel} 方案详情` : '历史营销方案详情'"
    >
      <template v-if="activeHistory">
        <div class="dialog-meta">
          <span class="pill-badge pill-lavender">{{ activeHistory.campaignGoal }}</span>
          <span class="pill-badge pill-blue">{{ activeHistory.channel }}</span>
        </div>

        <div class="strategy-card">
          <div class="sub-head">
            <span>推荐定价与套餐方案</span>
          </div>
          <div class="strategy-lines">
            <div
              v-for="(line, idx) in activeHistoryStrategyLines"
              :key="idx"
              class="strategy-line"
            >
              <span class="strategy-tag">{{ line.label }}</span>
              <span class="strategy-text">{{ line.body }}</span>
            </div>
          </div>
        </div>

        <div class="copy-card">
          <div class="sub-head">
            <span>完整推广文案</span>
            <button type="button" class="copy-mini-btn" @click="copyHistoryText(activeHistory.copywriting)">
              一键复制文案
            </button>
          </div>
          <div class="copy-preview">
            <div v-if="activeHistoryCopy.headline" class="copy-headline">{{ activeHistoryCopy.headline }}</div>
            <div class="copy-paragraphs">
              <p v-for="(para, idx) in activeHistoryCopy.paragraphs" :key="idx">{{ para }}</p>
            </div>
            <div v-if="activeHistoryCopy.hashtags.length" class="copy-tags">
              <span v-for="(tag, idx) in activeHistoryCopy.hashtags" :key="idx" class="copy-tag">{{ tag }}</span>
            </div>
          </div>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import { currentStore } from '../stores/auth'

const route = useRoute()

const products = ref<any[]>([])
const alerts = ref<any[]>([])
const historyList = ref<any[]>([])
const generating = ref(false)
const currentResult = ref<any>(null)
const detailVisible = ref(false)
const activeHistory = ref<any>(null)
const historyKeyword = ref('')
const historyPage = ref(1)
const historyPageSize = ref(5)

const filteredHistoryList = computed(() => {
  const kw = historyKeyword.value.trim().toLowerCase()
  if (!kw) return historyList.value
  return historyList.value.filter(
    (item) =>
      String(item.targetSku || '').toLowerCase().includes(kw) ||
      String(item.channel || '').toLowerCase().includes(kw) ||
      String(item.campaignGoal || '').toLowerCase().includes(kw) ||
      String(item.discountStrategy || '').toLowerCase().includes(kw)
  )
})

const pagedHistoryList = computed(() => {
  const start = (historyPage.value - 1) * historyPageSize.value
  return filteredHistoryList.value.slice(start, start + historyPageSize.value)
})

watch([historyKeyword, historyPageSize], () => {
  historyPage.value = 1
})

const storeMarginThreshold = computed(() => Number(currentStore.value?.marginThreshold ?? 25))

// 复用策略分条解析函数（当前结果卡片与历史详情弹窗共用）
const parseStrategyLines = (rawInput: unknown) => {
  const raw = String(rawInput || '').trim()
  if (!raw) return []
  return raw
    .split(/\n+/)
    .map((line) => line.trim())
    .filter(Boolean)
    .map((line, idx) => {
      const m = line.match(/^([^：:]{2,8})[：:]\s*(.+)$/)
      if (m) {
        return { label: m[1], body: m[2] }
      }
      return { label: idx === 0 ? '单品建议' : '套餐建议', body: line }
    })
}

// 复用推广文案结构化解析函数（主标题 + 自然段落 + 话题胶囊）
const parseCopyText = (rawInput: unknown) => {
  const raw = String(rawInput || '').trim()
  if (!raw) return { headline: '', paragraphs: [] as string[], hashtags: [] as string[] }

  const lines = raw
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter(Boolean)

  const hashtags: string[] = []
  const bodyLines: string[] = []

  for (const line of lines) {
    const tagMatches = line.match(/#[^\s#]+/g)
    if (tagMatches && line.replace(/#[^\s#]+/g, '').trim() === '') {
      hashtags.push(...tagMatches)
      continue
    }
    const cleaned = line.replace(/^[-*•]\s+/, '').trim()
    if (cleaned) {
      bodyLines.push(cleaned)
    }
  }

  if (!bodyLines.length) {
    return { headline: '', paragraphs: [], hashtags }
  }
  if (bodyLines.length === 1) {
    return { headline: '', paragraphs: bodyLines, hashtags }
  }
  return {
    headline: bodyLines[0],
    paragraphs: bodyLines.slice(1),
    hashtags
  }
}

const strategyLines = computed(() => parseStrategyLines(currentResult.value?.campaign?.discountStrategy))

// 推广文案卡片标题（按渠道更贴合真实使用场景）
const copyCardTitle = computed(() => {
  const ch = currentResult.value?.campaign?.channel || ''
  if (ch === '抖音短视频') return '抖音团购种草配文'
  if (ch === '微信社群') return '微信老客群通知文案'
  return `${ch || '美团团购'} 推广文案`
})

const parsedCopy = computed(() => parseCopyText(currentResult.value?.campaign?.copywriting))
const activeHistoryStrategyLines = computed(() => parseStrategyLines(activeHistory.value?.discountStrategy))
const activeHistoryCopy = computed(() => parseCopyText(activeHistory.value?.copywriting))

const goalOptions = [
  { label: '清滞销', value: '清滞销' },
  { label: '提复购', value: '提复购' },
  { label: '拉新客', value: '拉新客' }
]
const channelOptions = ['美团团购', '抖音短视频', '微信社群']

const form = reactive({
  skuCode: '',
  anchorSkuCode: '',
  campaignGoal: '清滞销',
  channel: '美团团购'
})

// 套餐自选搭档列表（排除当前目标商品自身）
const anchorCandidates = computed(() => {
  return products.value.filter((p) => p.skuCode !== form.skuCode)
})

// 左侧当前选中目标商品的实时毛利预演摘要（供右侧未生成状态联动展示）
const selectedProductSummary = computed(() => {
  const target = products.value.find((p) => p.skuCode === form.skuCode)
  if (!target) return null
  const unitPrice = Number(target.unitPrice || 0)
  const unitCost = Number(target.unitCost || 0)
  const marginPct = unitPrice > 0 ? ((unitPrice - unitCost) / unitPrice) * 100 : 0
  return {
    skuCode: target.skuCode,
    productName: target.productName,
    unitPrice,
    unitCost,
    marginPct,
    belowRedline: marginPct < storeMarginThreshold.value
  }
})

// 后端返回的多风格备选搭档列表（供店长一键切换）
const bundleAlternatives = computed(() => {
  const opts = currentResult.value?.pricingBreakdown?.bundleOptions
  return Array.isArray(opts) ? opts : []
})

// 切换目标商品时清空已手动指定的搭档，自动按新目标菜风味重新匹配
watch(
  () => form.skuCode,
  () => {
    form.anchorSkuCode = ''
  }
)

// 按当前门店真实待处理告警建立目标商品名集合，彻底取代单店 SKU011 硬编码
const slowProductNames = computed(() => {
  return new Set(
    alerts.value
      .filter((a) => a.status === 0 && a.alertType === '滞销预警' && a.targetName)
      .map((a) => String(a.targetName))
  )
})

const lowMarginProductNames = computed(() => {
  return new Set(
    alerts.value
      .filter((a) => a.status === 0 && a.alertType === '低毛利预警' && a.targetName)
      .map((a) => String(a.targetName))
  )
})

const formatProductLabel = (p: any) => {
  const price = Number(p.unitPrice || 0)
  const cost = Number(p.unitCost || 0)
  const margin = price > 0 ? (((price - cost) / price) * 100).toFixed(1) : '0.0'
  const tags: string[] = []
  if (slowProductNames.value.has(p.productName)) {
    tags.push('滞销关注')
  }
  if (lowMarginProductNames.value.has(p.productName) || Number(margin) < storeMarginThreshold.value) {
    tags.push('低毛利预警')
  }
  const tagText = tags.length ? ` [${tags.join(' / ')}]` : ''
  return `${p.skuCode} · ${p.productName}（¥${p.unitPrice} / 毛利率 ${margin}%）${tagText}`
}

// 按路由带参 > 当前门店异常商品 > 首款在售商品的优先级安全选定默认 SKU
const resolveInitialSelection = () => {
  if (!products.value.length) {
    form.skuCode = ''
    return
  }

  const queryGoal = typeof route.query.goal === 'string' ? route.query.goal.trim() : ''
  if (queryGoal && goalOptions.some((g) => g.value === queryGoal)) {
    form.campaignGoal = queryGoal
  }

  const querySku = typeof route.query.skuCode === 'string' ? route.query.skuCode.trim() : ''
  if (querySku) {
    const exact = products.value.find((p) => String(p.skuCode).toLowerCase() === querySku.toLowerCase())
    if (exact) {
      form.skuCode = exact.skuCode
      return
    }
  }

  // 若当前已选 SKU 仍在当前门店商品列表中则保持不变
  if (form.skuCode && products.value.some((p) => p.skuCode === form.skuCode)) {
    return
  }

  // 自动优先选中当前门店第一款滞销或低毛利异常商品
  const alertSku = products.value.find(
    (p) => slowProductNames.value.has(p.productName) || lowMarginProductNames.value.has(p.productName)
  )
  form.skuCode = alertSku ? alertSku.skuCode : products.value[0].skuCode
}

const loadBase = async () => {
  try {
    const [prodList, alertList, hist] = await Promise.all([
      api.getProducts(),
      api.getAlerts(storeMarginThreshold.value, false).catch(() => []),
      api.getMarketingList()
    ])
    products.value = Array.isArray(prodList) ? prodList : []
    alerts.value = Array.isArray(alertList) ? alertList : []
    historyList.value = Array.isArray(hist) ? hist : []
    resolveInitialSelection()
  } catch {
    // 后端未启动时忽略
  }
}

const handleGenerate = async () => {
  if (!form.skuCode) {
    ElMessage.warning('请先选择目标商品')
    return
  }
  generating.value = true
  try {
    const payload: { skuCode: string; campaignGoal: string; channel: string; anchorSkuCode?: string } = {
      skuCode: form.skuCode,
      campaignGoal: form.campaignGoal,
      channel: form.channel
    }
    if (form.anchorSkuCode && form.anchorSkuCode !== form.skuCode) {
      payload.anchorSkuCode = form.anchorSkuCode
    }
    currentResult.value = await api.generateMarketing(payload)
    if (currentResult.value?.degraded) {
      ElMessage.warning('华为云 MaaS 本次调用降级，已使用本地模板输出文案（毛利定价核算准确有效）')
    } else {
      ElMessage.success('可核算毛利策略与推广文案已生成并归档')
    }
    historyList.value = await api.getMarketingList()
    historyPage.value = 1
    // 真实调用大模型后立即通知侧边栏刷新云底座状态
    window.dispatchEvent(new CustomEvent('smartshop:refresh-status'))
  } catch (err: any) {
    ElMessage.error(err.message)
  } finally {
    generating.value = false
  }
}

const switchBundleAnchor = async (anchorSkuCode: string) => {
  if (!anchorSkuCode || generating.value) return
  if (anchorSkuCode === currentResult.value?.pricingBreakdown?.bundle?.anchorSkuCode) return
  form.anchorSkuCode = anchorSkuCode
  await handleGenerate()
}

const copyText = async () => {
  const text = currentResult.value?.campaign?.copywriting
  if (!text) return
  await navigator.clipboard.writeText(text)
  ElMessage.success('推广文案已复制到剪贴板')
}

const openHistoryDetail = (row: any) => {
  activeHistory.value = row
  detailVisible.value = true
}

const copyHistoryText = async (text: string) => {
  if (!text) return
  await navigator.clipboard.writeText(text)
  ElMessage.success('推广文案已复制到剪贴板')
}

watch(
  () => [route.query.skuCode, route.query.goal],
  () => {
    resolveInitialSelection()
  }
)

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
  align-items: start;
  gap: 18px;
}

/* 未生成方案时让右侧预演卡片与左侧配置卡严格等高对齐，消除右下角大空洞 */
.marketing-grid.is-empty {
  align-items: stretch;
}

.marketing-grid.is-empty .preview-card {
  display: flex;
  flex-direction: column;
}

.config-card {
  position: sticky;
  top: 78px;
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

.degraded-banner {
  margin-bottom: 14px;
  padding: 10px 14px;
  border-radius: 12px;
  background: rgba(254, 243, 199, 0.85);
  border: 1px solid rgba(245, 158, 11, 0.35);
  color: #92400e;
  font-size: 12.5px;
  line-height: 1.5;
}

.price-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 14px;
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

.price-tile strong.text-red {
  color: #dc2626;
}

.price-tile.is-accent {
  background: linear-gradient(145deg, rgba(219, 234, 254, 0.85), rgba(237, 233, 254, 0.75));
}

.price-tile.is-accent strong {
  color: var(--brand-blue);
}

.bundle-card {
  padding: 14px 16px;
  border-radius: 14px;
  background: rgba(239, 246, 255, 0.72);
  border: 1px solid rgba(59, 130, 246, 0.22);
  margin-bottom: 14px;
}

.bundle-metrics {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 10px;
}

.bundle-metrics > div {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.bundle-metrics span {
  font-size: 11.5px;
  color: var(--ink-muted);
}

.bundle-metrics strong {
  font-size: 15px;
  font-weight: 700;
  color: var(--ink-primary);
}

.bundle-metrics .accent-price {
  color: var(--brand-blue);
}

.bundle-metrics .profit-val {
  color: #15803d;
}

.bundle-reason {
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed rgba(59, 130, 246, 0.22);
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.bundle-reason-text {
  font-size: 12px;
  color: var(--ink-secondary);
  line-height: 1.5;
}

.bundle-alt-bar {
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed rgba(59, 130, 246, 0.22);
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.bundle-alt-label {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--ink-muted);
  white-space: nowrap;
}

.bundle-alt-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.alt-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 10px;
  border-radius: 999px;
  border: 1px solid rgba(59, 130, 246, 0.25);
  background: rgba(255, 255, 255, 0.8);
  color: var(--ink-primary);
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.16s ease;
}

.alt-chip small {
  font-size: 10.5px;
  font-weight: 500;
  color: var(--ink-muted);
}

.alt-chip em {
  font-style: normal;
  font-size: 10.5px;
  color: #15803d;
  font-weight: 700;
}

.alt-chip:hover:not(:disabled) {
  border-color: var(--brand-blue);
  background: rgba(219, 234, 254, 0.72);
}

.alt-chip.active {
  border-color: var(--brand-blue);
  background: var(--brand-blue);
  color: #ffffff;
}

.alt-chip.active small,
.alt-chip.active em {
  color: rgba(255, 255, 255, 0.9);
}

.pill-blue {
  background: rgba(219, 234, 254, 0.85);
  color: #1d4ed8;
}

.strategy-card {
  padding: 16px 18px;
  border-radius: 14px;
  background: rgba(220, 252, 231, 0.56);
  border: 1px solid rgba(255, 255, 255, 0.72);
  margin-bottom: 14px;
}

.strategy-lines {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.strategy-line {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  font-size: 13.5px;
  color: #166534;
  line-height: 1.65;
}

.strategy-tag {
  flex-shrink: 0;
  margin-top: 2px;
  padding: 1px 8px;
  border-radius: 999px;
  background: rgba(22, 163, 74, 0.14);
  color: #15803d;
  font-size: 11.5px;
  font-weight: 700;
}

.strategy-text {
  flex: 1;
  min-width: 0;
}

.sub-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-primary);
  margin-bottom: 8px;
}

.copy-card {
  padding: 18px 20px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid var(--glass-border);
}

.copy-head-actions {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.copy-mini-btn {
  border: 1px solid var(--border-hairline);
  background: rgba(255, 255, 255, 0.9);
  color: var(--ink-secondary);
  font-size: 11.5px;
  font-weight: 600;
  padding: 3px 10px;
  border-radius: 999px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.copy-mini-btn:hover {
  border-color: var(--brand-blue);
  color: var(--brand-blue);
  background: rgba(239, 246, 255, 0.9);
}

.copy-preview {
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin-top: 6px;
}

.copy-headline {
  font-size: 15.5px;
  font-weight: 700;
  color: var(--ink-primary);
  line-height: 1.5;
  padding-left: 11px;
  border-left: 3px solid var(--brand-blue);
}

.copy-paragraphs {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.copy-paragraphs p {
  margin: 0;
  font-size: 13.5px;
  line-height: 1.85;
  color: #334155;
}

.copy-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  padding-top: 4px;
}

.copy-tag {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  border-radius: 999px;
  background: rgba(237, 233, 254, 0.75);
  color: #5b21b6;
  font-size: 12px;
  font-weight: 600;
}

.history-header {
  flex-wrap: wrap;
  gap: 10px 14px;
}

.history-tools {
  display: inline-flex;
  align-items: center;
  gap: 10px;
}

.history-table {
  width: 100%;
  cursor: pointer;
}

.history-pagination {
  margin-top: 14px;
  display: flex;
  justify-content: flex-end;
}

.clamp-2 {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  font-size: 12.5px;
  line-height: 1.55;
  color: var(--ink-secondary);
  white-space: pre-line;
}

.history-actions {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.dialog-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}

.empty-preview {
  flex: 1;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  gap: 18px;
  padding: 6px 0 4px;
}

.precheck-panel {
  padding: 16px 18px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.72);
  border: 1px solid rgba(255, 255, 255, 0.88);
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.95);
}

.precheck-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 14px;
}

.precheck-name-wrap {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 8px;
}

.precheck-kicker {
  font-size: 11px;
  font-weight: 600;
  color: var(--ink-muted);
  padding: 2px 8px;
  border-radius: 999px;
  background: rgba(37, 99, 235, 0.08);
  color: #1d4ed8;
}

.precheck-name {
  font-size: 15px;
  font-weight: 800;
  color: var(--ink-primary);
}

.precheck-sku {
  font-size: 12px;
  color: var(--ink-muted);
}

.precheck-metrics {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
}

.precheck-tile {
  padding: 10px 12px;
  border-radius: 11px;
  background: rgba(248, 250, 252, 0.8);
  border: 1px solid var(--border-hairline);
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.precheck-tile span {
  font-size: 11px;
  color: var(--ink-muted);
}

.precheck-tile strong {
  font-size: 14px;
  font-weight: 700;
  color: var(--ink-primary);
}

.workflow-preview {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.workflow-step {
  padding: 14px 15px;
  border-radius: 13px;
  background: rgba(255, 255, 255, 0.56);
  border: 1px solid rgba(255, 255, 255, 0.78);
  display: flex;
  align-items: flex-start;
  gap: 11px;
}

.step-num {
  width: 26px;
  height: 26px;
  border-radius: 8px;
  background: rgba(139, 92, 246, 0.12);
  color: #6d28d9;
  font-size: 12px;
  font-weight: 800;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.step-title {
  font-size: 13px;
  font-weight: 700;
  color: var(--ink-primary);
  margin-bottom: 4px;
}

.step-desc {
  font-size: 12px;
  color: var(--ink-secondary);
  line-height: 1.55;
}

.empty-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding-top: 2px;
}

@media (max-width: 1280px) {
  .precheck-metrics {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .workflow-preview {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 1080px) {
  .marketing-grid {
    grid-template-columns: 1fr;
  }

  .config-card {
    position: static;
  }

  .price-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .bundle-metrics {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
