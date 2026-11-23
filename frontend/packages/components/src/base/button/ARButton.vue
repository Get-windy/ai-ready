<template>
  <button
    :class="[
      'ar-button',
      `ar-button--${type}`,
      `ar-button--${size}`,
      { 'ar-button--round': round },
      { 'ar-button--block': block },
      { 'ar-button--loading': loading },
      { 'ar-button--disabled': disabled }
    ]"
    :disabled="disabled || loading"
    :type="nativeType"
    @click="handleClick"
  >
    <span v-if="loading" class="ar-button__loading">
      <slot name="loading">
        <span class="ar-button__loading-dot"></span>
      </slot>
    </span>
    <span v-else class="ar-button__content">
      <slot name="icon">
        <i v-if="icon" :class="icon" class="ar-button__icon"></i>
      </slot>
      <span class="ar-button__text">
        <slot></slot>
      </span>
    </span>
  </button>
</template>

<script setup lang="ts">
import { withDefaults } from 'vue';

interface Props {
  type?: 'primary' | 'success' | 'warning' | 'danger' | 'info' | 'default';
  size?: 'large' | 'default' | 'small' | 'mini';
  icon?: string;
  loading?: boolean;
  disabled?: boolean;
  round?: boolean;
  block?: boolean;
  nativeType?: 'button' | 'submit' | 'reset';
}

const props = withDefaults(defineProps<Props>(), {
  type: 'default',
  size: 'default',
  nativeType: 'button'
});

const emit = defineEmits<{
  (e: 'click', event: MouseEvent): void;
}>();

const handleClick = (event: MouseEvent) => {
  if (!props.loading && !props.disabled) {
    emit('click', event);
  }
};
</script>

<style lang="scss" scoped>
.ar-button {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 8px 16px;
  border: 1px solid transparent;
  border-radius: var(--ar-border-radius-base);
  font-size: var(--ar-font-size-base);
  font-weight: 500;
  line-height: 1.5;
  cursor: pointer;
  transition: all var(--ar-transition-duration) cubic-bezier(0.645, 0.045, 0.355, 1);
  user-select: none;
  white-space: nowrap;
  vertical-align: middle;

  &--block {
    display: block;
    width: 100%;
  }

  &--round {
    border-radius: var(--ar-border-radius-round);
  }

  &--large {
    padding: 12px 20px;
    font-size: var(--ar-font-size-medium);
  }

  &--small {
    padding: 6px 12px;
    font-size: var(--ar-font-size-small);
  }

  &--mini {
    padding: 4px 8px;
    font-size: var(--ar-font-size-extra-small);
  }

  &--default {
    color: var(--ar-button-default-color);
    background-color: var(--ar-button-default-bg);
    border-color: var(--ar-button-default-border);

    &:hover {
      color: var(--ar-button-default-hover-color);
      background-color: var(--ar-button-default-hover-bg);
      border-color: var(--ar-button-default-hover-border);
    }

    &:active {
      color: var(--ar-button-default-active-color);
      background-color: var(--ar-button-default-active-bg);
      border-color: var(--ar-button-default-active-border);
    }
  }

  &--primary {
    color: var(--ar-button-primary-color);
    background-color: var(--ar-button-primary-bg);
    border-color: var(--ar-button-primary-border);

    &:hover {
      background-color: var(--ar-button-primary-hover-bg);
      border-color: var(--ar-button-primary-hover-border);
    }

    &:active {
      background-color: var(--ar-button-primary-active-bg);
      border-color: var(--ar-button-primary-active-border);
    }
  }

  &--success {
    color: var(--ar-button-success-color);
    background-color: var(--ar-button-success-bg);
    border-color: var(--ar-button-success-border);

    &:hover {
      background-color: var(--ar-button-success-hover-bg);
      border-color: var(--ar-button-success-hover-border);
    }

    &:active {
      background-color: var(--ar-button-success-active-bg);
      border-color: var(--ar-button-success-active-border);
    }
  }

  &--warning {
    color: var(--ar-button-warning-color);
    background-color: var(--ar-button-warning-bg);
    border-color: var(--ar-button-warning-border);

    &:hover {
      background-color: var(--ar-button-warning-hover-bg);
      border-color: var(--ar-button-warning-hover-border);
    }

    &:active {
      background-color: var(--ar-button-warning-active-bg);
      border-color: var(--ar-button-warning-active-border);
    }
  }

  &--danger {
    color: var(--ar-button-danger-color);
    background-color: var(--ar-button-danger-bg);
    border-color: var(--ar-button-danger-border);

    &:hover {
      background-color: var(--ar-button-danger-hover-bg);
      border-color: var(--ar-button-danger-hover-border);
    }

    &:active {
      background-color: var(--ar-button-danger-active-bg);
      border-color: var(--ar-button-danger-active-border);
    }
  }

  &--info {
    color: var(--ar-button-info-color);
    background-color: var(--ar-button-info-bg);
    border-color: var(--ar-button-info-border);

    &:hover {
      background-color: var(--ar-button-info-hover-bg);
      border-color: var(--ar-button-info-hover-border);
    }

    &:active {
      background-color: var(--ar-button-info-active-bg);
      border-color: var(--ar-button-info-active-border);
    }
  }

  /* 键盘焦点环：只在键盘/辅助技术操作时出现（原生 button 根元素） */
  &:focus-visible {
    outline: 2px solid var(--ar-color-primary);
    outline-offset: 2px;
  }

  &:focus:not(:focus-visible) {
    outline: none;
  }

  &:disabled,
  &--disabled {
    cursor: not-allowed;
    opacity: 0.6;

    &:hover {
      transform: none;
      box-shadow: none;
    }
  }

  &--loading {
    cursor: default;
  }

  &__loading {
    display: inline-flex;
    align-items: center;
    justify-content: center;
  }

  &__loading-dot {
    display: inline-block;
    width: 12px;
    height: 12px;
    border-radius: 50%;
    background-color: currentColor;
    animation: ar-button-loading 1.2s cubic-bezier(0.5, 0, 0.5, 1) infinite;

    &:nth-child(1) {
      animation-delay: -0.36s;
    }
    &:nth-child(2) {
      animation-delay: -0.24s;
    }
    &:nth-child(3) {
      animation-delay: -0.12s;
    }
    &:nth-child(4) {
      animation-delay: 0;
    }
  }

  &__content {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 6px;
  }

  &__icon {
    font-size: 16px;
  }

  &__text {
    line-height: 1;
  }

  @keyframes ar-button-loading {
    0% {
      transform: scale(0.8);
      opacity: 0.6;
    }
    50% {
      transform: scale(1);
      opacity: 1;
    }
    100% {
      transform: scale(0.8);
      opacity: 0.6;
    }
  }
}
</style>