<template>
  <div class="entity-badge" :class="[themeClass, severityClass]" :title="targetName">
    <!-- 饮品 / 鲜榨橙汁 / 奶茶 / 拿铁 -->
    <svg v-if="iconType === 'drink'" viewBox="0 0 24 24" fill="none" class="badge-svg">
      <path d="M15.5 3L14 7.5" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" />
      <path d="M6.5 8.5H17.5L16.1 19.2C16 20 15.3 20.5 14.5 20.5H9.5C8.7 20.5 8 20 7.9 19.2L6.5 8.5Z" stroke="currentColor" stroke-width="1.75" stroke-linejoin="round" fill="currentColor" fill-opacity="0.14" />
      <path d="M7.3 13.5C9 12.6 11 14.4 13 13.5C14.4 12.9 15.6 13.2 16.7 13.7" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
    </svg>

    <!-- 甜品 / 提拉米苏 / 蛋糕 -->
    <svg v-else-if="iconType === 'dessert'" viewBox="0 0 24 24" fill="none" class="badge-svg">
      <path d="M4.5 12.5L14.5 6.5C17.2 7.5 19.2 9.8 19.5 12.5H4.5Z" stroke="currentColor" stroke-width="1.75" stroke-linejoin="round" fill="currentColor" fill-opacity="0.16" />
      <path d="M4.5 12.5H19.5V18.5C19.5 19.1 19.1 19.5 18.5 19.5H5.5C4.9 19.5 4.5 19.1 4.5 18.5V12.5Z" stroke="currentColor" stroke-width="1.75" stroke-linejoin="round" />
      <path d="M4.5 16H19.5" stroke="currentColor" stroke-width="1.5" stroke-dasharray="2.2 2" />
      <circle cx="14.5" cy="5.5" r="1.4" fill="currentColor" />
    </svg>

    <!-- 小吃 / 鸡翅 / 鸡米花 -->
    <svg v-else-if="iconType === 'snack'" viewBox="0 0 24 24" fill="none" class="badge-svg">
      <path d="M7.5 16.5C5.2 14.2 5.4 10.2 8.2 7.6C11 5 15 4.9 17.4 7.3C19.8 9.7 19.5 13.7 16.8 16.2C14.7 18.1 11.8 18.5 9.6 17.4L7.4 19.5C6.8 20.1 5.9 20.1 5.3 19.5C4.7 18.9 4.7 18 5.3 17.4L7.5 16.5Z" stroke="currentColor" stroke-width="1.75" stroke-linejoin="round" fill="currentColor" fill-opacity="0.15" />
      <path d="M11 9.5C12.2 8.8 13.8 9 14.8 10" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
    </svg>

    <!-- 主食 / 面条 / 饭 -->
    <svg v-else-if="iconType === 'meal'" viewBox="0 0 24 24" fill="none" class="badge-svg">
      <path d="M4.5 12H19.5C19.5 16.1 16.2 19.2 12 19.2C7.8 19.2 4.5 16.1 4.5 12Z" stroke="currentColor" stroke-width="1.75" stroke-linejoin="round" fill="currentColor" fill-opacity="0.15" />
      <path d="M8.5 8.5C8.5 7.2 9.3 6.5 9.3 5.3" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
      <path d="M12 8.5C12 7.2 12.8 6.5 12.8 5.3" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
      <path d="M15.5 8.5C15.5 7.2 16.3 6.5 16.3 5.3" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
    </svg>

    <!-- 渠道 / 外卖 / 小程序 -->
    <svg v-else-if="iconType === 'channel'" viewBox="0 0 24 24" fill="none" class="badge-svg">
      <circle cx="12" cy="12" r="8" stroke="currentColor" stroke-width="1.7" fill="currentColor" fill-opacity="0.12" />
      <path d="M4.5 12H19.5" stroke="currentColor" stroke-width="1.5" />
      <path d="M12 4C14.3 6.2 15.5 9 15.5 12C15.5 15 14.3 17.8 12 20C9.7 17.8 8.5 15 8.5 12C8.5 9 9.7 6.2 12 4Z" stroke="currentColor" stroke-width="1.5" />
    </svg>

    <!-- 全店营收 / 默认趋势分析 -->
    <svg v-else viewBox="0 0 24 24" fill="none" class="badge-svg">
      <path d="M4.5 18.5H19.5" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" />
      <path d="M6 14.5L10 10.5L13.5 13.5L18.5 7.5" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" />
      <path d="M15 7.5H18.5V11" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" />
    </svg>

    <!-- 右下角精致状态角标点 -->
    <span class="badge-indicator" :class="severityClass"></span>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'

const props = defineProps<{
  targetName?: string
  alertType?: string
  severity?: string
}>()

// 根据目标名称与告警类型智能匹配精致矢量图标
const iconType = computed(() => {
  const name = `${props.targetName || ''} ${props.alertType || ''}`
  if (/橙汁|柠檬|奶茶|拿铁|饮品|咖啡|茶/.test(name)) return 'drink'
  if (/提拉米苏|蛋糕|甜品|布丁|慕斯/.test(name)) return 'dessert'
  if (/鸡翅|鸡米花|小吃|炸|薯条/.test(name)) return 'snack'
  if (/面|饭|主食|套餐/.test(name)) return 'meal'
  if (/渠道|外卖|小程序|美团|饿了么/.test(name)) return 'channel'
  return 'trend'
})

// 按品类分配柔和高级的玻璃渐变配色，避免单调单色块
const themeClass = computed(() => {
  switch (iconType.value) {
    case 'drink':
      return 'theme-amber'
    case 'dessert':
      return 'theme-rose'
    case 'snack':
      return 'theme-coral'
    case 'meal':
      return 'theme-indigo'
    case 'channel':
      return 'theme-violet'
    default:
      return 'theme-blue'
  }
})

const severityClass = computed(() => {
  const s = (props.severity || 'LOW').toUpperCase()
  if (s === 'HIGH') return 'sev-high'
  if (s === 'MEDIUM') return 'sev-medium'
  return 'sev-low'
})
</script>

<style scoped>
.entity-badge {
  position: relative;
  width: 40px;
  height: 40px;
  border-radius: 12px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  border: 1px solid rgba(255, 255, 255, 0.85);
  box-shadow: 0 4px 12px rgba(15, 23, 42, 0.06), inset 0 1px 0 rgba(255, 255, 255, 0.9);
  transition: transform 0.2s ease, box-shadow 0.2s ease;
}

.entity-badge:hover {
  transform: translateY(-1px);
  box-shadow: 0 6px 16px rgba(37, 99, 235, 0.12), inset 0 1px 0 rgba(255, 255, 255, 0.95);
}

.badge-svg {
  width: 21px;
  height: 21px;
}

/* 品类专属微渐变配色 */
.theme-amber {
  background: linear-gradient(135deg, #fff7ed 0%, #ffedd5 100%);
  color: #d97706;
}

.theme-coral {
  background: linear-gradient(135deg, #fef2f2 0%, #fee2e2 100%);
  color: #e11d48;
}

.theme-rose {
  background: linear-gradient(135deg, #fdf2f8 0%, #fce7f3 100%);
  color: #db2777;
}

.theme-indigo {
  background: linear-gradient(135deg, #eef2ff 0%, #e0e7ff 100%);
  color: #4f46e5;
}

.theme-violet {
  background: linear-gradient(135deg, #f5f3ff 0%, #ede9fe 100%);
  color: #7c3aed;
}

.theme-blue {
  background: linear-gradient(135deg, #eff6ff 0%, #dbeafe 100%);
  color: #2563eb;
}

/* 右下角精致状态角标点 */
.badge-indicator {
  position: absolute;
  right: -2px;
  bottom: -2px;
  width: 10px;
  height: 10px;
  border-radius: 50%;
  border: 2px solid #ffffff;
  box-shadow: 0 1px 4px rgba(15, 23, 42, 0.16);
}

.badge-indicator.sev-high {
  background: #ef4444;
}

.badge-indicator.sev-medium {
  background: #f59e0b;
}

.badge-indicator.sev-low {
  background: #8b5cf6;
}
</style>
