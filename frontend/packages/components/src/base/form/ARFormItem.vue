<template>
  <a-form-item
    :class="['ar-form-item', { 'ar-form-item--required': required }]"
    :name="fieldName"
    :label="label"
    :rules="rules"
    :required="required"
    :validate-status="validateStatus"
    :help="help"
  >
    <template v-if="$slots.label" #label>
      <slot name="label" />
    </template>
    <slot />
  </a-form-item>
</template>

<script setup lang="ts">
import { computed } from 'vue'

export interface Rule {
  required?: boolean
  message?: string
  trigger?: string | string[]
  min?: number
  max?: number
  pattern?: RegExp
  validator?: (value: any, callback: (error?: string) => void) => void
}

interface Props {
  /**
   * 字段名（对应 model 的 key）。AntD 依据 name 生成 label 的 for，
   * 因此表单控件需用同名字段做 v-model，才能获得可访问名称。
   */
  name?: string
  /** 兼容 Element 写法：prop 等同于 name */
  prop?: string
  label?: string
  labelWidth?: string | number
  required?: boolean
  rules?: Rule | Rule[]
  error?: string
  showMessage?: boolean
  inlineMessage?: boolean
  size?: 'large' | 'default' | 'small'
}

const props = withDefaults(defineProps<Props>(), {
  showMessage: true,
  inlineMessage: false,
  size: 'default'
})

const fieldName = computed(() => props.name || props.prop)

const validateStatus = computed(() => {
  return props.error ? 'error' : undefined
})

const help = computed(() => {
  return props.showMessage ? props.error : undefined
})
</script>

<style lang="scss" scoped>
/* AntD 的标签与错误文案在子组件内渲染，必须用 :deep() 才能命中 */
.ar-form-item {
  :deep(.ant-form-item-label > label) {
    font-weight: 500;
    color: var(--ar-text-color-primary);
  }

  :deep(.ant-form-item-explain-error) {
    font-size: var(--ar-font-size-extra-small);
    color: var(--ar-color-danger);
  }
}
</style>
