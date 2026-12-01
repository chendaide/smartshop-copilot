<template>
  <div class="alert-entity-icon" :class="severityKey" :title="targetName || alertType" aria-hidden="true">
    <!-- 低毛利告警图标：下降趋势 -->
    <svg
      v-if="iconKind === 'margin'"
      width="17"
      height="17"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      stroke-width="2"
      stroke-linecap="round"
      stroke-linejoin="round"
    >
      <polyline points="23 18 13.5 8.5 8.5 13.5 1 6" />
      <polyline points="17 18 23 18 23 12" />
    </svg>

    <!-- 滞销 / 库存类告警图标：时钟盒 -->
    <svg
      v-else-if="iconKind === 'slow'"
      width="17"
      height="17"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      stroke-width="2"
      stroke-linecap="round"
      stroke-linejoin="round"
    >
      <circle cx="12" cy="12" r="9" />
      <polyline points="12 7 12 12 15 14" />
    </svg>

    <!-- 营收波动 / 通用告警图标：脉冲折线 -->
    <svg
      v-else
      width="17"
      height="17"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      stroke-width="2"
      stroke-linecap="round"
      stroke-linejoin="round"
    >
      <path d="M10.29 3.86L1.82 18a2 2 0 0 0 1.71 3h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0z" />
      <line x1="12" y1="9" x2="12" y2="13" />
      <line x1="12" y1="17" x2="12.01" y2="17" />
    </svg>
  </div>
</template>

<script lang="ts">
import { defineComponent } from 'vue'

export default defineComponent({
  name: 'AlertEntityIcon'
})
</script>

<script setup lang="ts">
import { computed } from 'vue'

const props = defineProps<{
  targetName?: string
  alertType?: string
  severity?: string
}>()

const severityKey = computed(() => {
  if (props.severity === 'HIGH') return 'is-high'
  if (props.severity === 'MEDIUM') return 'is-medium'
  return 'is-low'
})

const iconKind = computed(() => {
  const t = `${props.alertType || ''} ${props.targetName || ''}`
  if (t.includes('毛利') || t.includes('成本')) return 'margin'
  if (t.includes('滞销') || t.includes('衰减') || t.includes('库存')) return 'slow'
  return 'general'
})
</script>

<style scoped>
.alert-entity-icon {
  width: 38px;
  height: 38px;
  border-radius: 12px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  border: 1px solid rgba(255, 255, 255, 0.85);
  box-shadow: 0 4px 12px rgba(15, 23, 42, 0.06), inset 0 1px 0 rgba(255, 255, 255, 0.9);
}

.alert-entity-icon.is-high {
  background: linear-gradient(145deg, rgba(254, 226, 226, 0.9), rgba(254, 242, 242, 0.78));
  color: #dc2626;
}

.alert-entity-icon.is-medium {
  background: linear-gradient(145deg, rgba(254, 243, 199, 0.9), rgba(255, 251, 235, 0.78));
  color: #b45309;
}

.alert-entity-icon.is-low {
  background: linear-gradient(145deg, rgba(237, 233, 254, 0.9), rgba(245, 243, 255, 0.78));
  color: #6d28d9;
}
</style>
