<template>
  <div
    class="empty-state"
    :class="`size-${size}`"
  >
    <div class="empty-image">
      <component :is="imageComponent" />
    </div>
    <div class="empty-text">
      <div
        v-if="title"
        class="title"
      >
        {{ title }}
      </div>
      <div
        v-if="description"
        class="description"
      >
        {{ description }}
      </div>
    </div>
    
    <!-- 操作按钮 -->
    <div
      v-if="showActions"
      class="empty-actions"
    >
      <slot name="actions">
        <a-button
          v-if="showRefresh"
          type="primary"
          @click="handleRefresh"
        >
          <template #icon>
            <ReloadOutlined />
          </template>
          刷新
        </a-button>
        <a-button
          v-if="showAdd && !showRefresh"
          type="primary"
          @click="handleAdd"
        >
          <template #icon>
            <PlusOutlined />
          </template>
          {{ addText }}
        </a-button>
      </slot>
    </div>
    
    <!-- 高级用法 -->
    <div
      v-if="$slots.custom"
      class="empty-custom"
    >
      <slot name="custom" />
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, type PropType } from 'vue'

// Props
const props = defineProps({
  image: {
    type: String as PropType<'default' | 'simple' | 'error' | 'permission' | 'no-data' | 'custom'>,
    default: 'default'
  },
  size: {
    type: String as PropType<'small' | 'middle' | 'large'>,
    default: 'middle'
  },
  title: {
    type: String,
    default: '暂无数据'
  },
  description: {
    type: String,
    default: '当前列表为空，请尝试其他操作'
  },
  showActions: {
    type: Boolean,
    default: true
  },
  showRefresh: {
    type: Boolean,
    default: true
  },
  showAdd: {
    type: Boolean,
    default: true
  },
  addText: {
    type: String,
    default: '新增'
  }
})

// Emits
const emit = defineEmits<{
  'refresh': []
  'add': []
}>()

// 使用 Fallback 图标组件（SVG 全局变量可能不存在）
import { InboxOutlined, WarningOutlined, LockOutlined, FileSearchOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons-vue'

// 计算图片组件
const imageComponent = computed(() => {
  // 尝试使用全局 SVG 变量，如果不存在则使用 fallback
  const images: Record<string, object> = {
    'default': typeof (globalThis as any).Standard中图 !== 'undefined' ? (globalThis as any).Standard中图 : InboxOutlined,
    'simple': typeof (globalThis as any).EmptySimple !== 'undefined' ? (globalThis as any).EmptySimple : InboxOutlined,
    'error': typeof (globalThis as any).NetworkError !== 'undefined' ? (globalThis as any).NetworkError : WarningOutlined,
    'permission': typeof (globalThis as any).NoPermission !== 'undefined' ? (globalThis as any).NoPermission : LockOutlined,
    'no-data': typeof (globalThis as any).NoData !== 'undefined' ? (globalThis as any).NoData : FileSearchOutlined,
    'custom': typeof (globalThis as any).Standard中图 !== 'undefined' ? (globalThis as any).Standard中图 : InboxOutlined
  }

  return images[props.image] || images['default']
})

// 处理刷新
const handleRefresh = () => {
  emit('refresh')
}

// 处理新增
const handleAdd = () => {
  emit('add')
}
</script>

<style scoped>
.empty-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: var(--space-10) var(--space-6);
  color: var(--text-3);
}

/* 图标放进柔和的品牌底色里，避免大片灰线条显得“页面坏了” */
.empty-image {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 88px;
  height: 88px;
  margin-bottom: var(--space-4);
  background: var(--brand-50);
  border: 1px solid var(--brand-100);
  border-radius: var(--radius-2xl);
}

.empty-image :deep(svg) {
  width: 36px;
  height: 36px;
  fill: var(--brand-400);
}

.empty-text {
  text-align: center;
  max-width: 42ch;
  margin-bottom: var(--space-5);
}

.title {
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--text-1);
  margin-bottom: var(--space-1);
}

.description {
  font-size: 13px;
  line-height: var(--line-height-body);
  color: var(--text-3);
}

.empty-actions {
  margin-top: var(--space-1);
}

.empty-custom {
  margin-top: var(--space-4);
}

/* 尺寸变体 */
.empty-state.size-small {
  padding: var(--space-5) var(--space-4);
}

.empty-state.size-small .empty-image {
  width: 56px;
  height: 56px;
  margin-bottom: var(--space-2);
  border-radius: var(--radius-lg);
}

.empty-state.size-small .empty-image :deep(svg) {
  width: 24px;
  height: 24px;
}

.empty-state.size-small .title {
  font-size: 14px;
}

.empty-state.size-small .description {
  font-size: 12px;
}

.empty-state.size-large {
  padding: var(--space-16) var(--space-8);
}

.empty-state.size-large .empty-image {
  width: 112px;
  height: 112px;
}

.empty-state.size-large .empty-image :deep(svg) {
  width: 44px;
  height: 44px;
}

.empty-state.size-large .title {
  font-size: 20px;
}

.empty-state.size-large .description {
  font-size: 14px;
}
</style>
