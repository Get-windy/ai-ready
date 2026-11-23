<template>
  <div :class="[
    'ar-input',
    `ar-input--${size}`,
    {
      'ar-input--disabled': disabled,
      'ar-input--error': !!error,
      'ar-input--with-prepend': $slots.prepend,
      'ar-input--with-append': $slots.append,
      'ar-input--prefix-icon': prefixIcon,
      'ar-input--suffix-icon': suffixIcon
    }
  ]">
    <!-- 前置内容 -->
    <div v-if="$slots.prepend" class="ar-input__prepend">
      <slot name="prepend"></slot>
    </div>

    <!-- 输入框主体 -->
    <div class="ar-input__wrapper">
      <!-- 前缀图标 -->
      <span v-if="prefixIcon || $slots.prefix" class="ar-input__prefix">
        <slot name="prefix">
          <i v-if="prefixIcon" :class="prefixIcon" class="ar-input__icon"></i>
        </slot>
      </span>

      <!-- 输入框 -->
      <input
        :id="fieldId"
        ref="inputRef"
        :value="modelValue"
        :type="inputType"
        :placeholder="placeholder"
        :disabled="disabled"
        :readonly="readonly"
        :maxlength="maxlength"
        :minlength="minlength"
        :autocomplete="autocomplete"
        :autofocus="autofocus"
        :name="name"
        :form="form"
        :aria-label="ariaLabel || undefined"
        :aria-labelledby="ariaLabelledby || undefined"
        :aria-describedby="describedById || undefined"
        :aria-invalid="error ? 'true' : undefined"
        :aria-required="required ? 'true' : undefined"
        :class="[
          'ar-input__inner',
          {
            'ar-input__inner--clearable': clearable && modelValue,
            'ar-input__inner--password': showPassword
          }
        ]"
        @input="handleInput"
        @change="handleChange"
        @focus="handleFocus"
        @blur="handleBlur"
        @keydown="handleKeydown"
      />

      <!-- 可清除按钮 -->
      <span
        v-if="clearable && modelValue"
        class="ar-input__suffix"
        role="button"
        tabindex="0"
        :aria-label="clearAriaLabel"
        @click="handleClear"
        @keydown.enter.prevent="handleClear"
        @keydown.space.prevent="handleClear"
      >
        <i class="ar-icon-close"></i>
      </span>

      <!-- 密码显示切换 -->
      <span v-else-if="showPassword" class="ar-input__suffix">
        <i
          :class="[passwordVisible ? 'ar-icon-eye' : 'ar-icon-eye-close']"
          role="button"
          tabindex="0"
          :aria-label="passwordVisible ? '隐藏密码' : '显示密码'"
          :aria-pressed="passwordVisible ? 'true' : 'false'"
          @click="togglePasswordVisibility"
          @keydown.enter.prevent="togglePasswordVisibility"
          @keydown.space.prevent="togglePasswordVisibility"
        ></i>
      </span>

      <!-- 后缀图标 -->
      <span v-else-if="suffixIcon || $slots.suffix" class="ar-input__suffix">
        <slot name="suffix">
          <i v-if="suffixIcon" :class="suffixIcon" class="ar-input__icon"></i>
        </slot>
      </span>
    </div>

    <!-- 后置内容 -->
    <div v-if="$slots.append" class="ar-input__append">
      <slot name="append"></slot>
    </div>
  </div>

  <!-- 错误提示 -->
  <div v-if="error" :id="errorId" class="ar-input__error" role="alert">
    {{ error }}
  </div>

  <!-- 字数统计 -->
  <div v-if="showWordLimit && maxlength" class="ar-input__word-limit">
    <span :class="[
      'ar-input__word-count',
      { 'ar-input__word-count--exceeded': isExceeded }
    ]">
      {{ currentLength }}/{{ maxlength }}
    </span>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, nextTick, onMounted, watch, useId } from 'vue';
import { useVModel } from '@vueuse/core';

interface Props {
  modelValue?: string | number;
  type?: string;
  size?: 'large' | 'default' | 'small' | 'mini';
  placeholder?: string;
  disabled?: boolean;
  readonly?: boolean;
  clearable?: boolean;
  showPassword?: boolean;
  showWordLimit?: boolean;
  prefixIcon?: string;
  suffixIcon?: string;
  error?: string;
  maxlength?: number;
  minlength?: number;
  autocomplete?: string;
  autofocus?: boolean;
  name?: string;
  form?: string;
  id?: string;
  /**
   * 可访问名称：没有外部 <label for> 时必须提供 ariaLabel，
   * 否则屏幕阅读器只会读出占位符。
   */
  ariaLabel?: string;
  /** 用外部元素做标签时传该元素 id（优先于 ariaLabel） */
  ariaLabelledby?: string;
  /** 额外描述（如帮助文本）的元素 id；错误提示会自动拼进去 */
  ariaDescribedby?: string;
  required?: boolean;
}

const props = withDefaults(defineProps<Props>(), {
  type: 'text',
  size: 'default'
});

const emit = defineEmits<{
  (e: 'update:modelValue', value: string | number): void;
  (e: 'input', value: string | number): void;
  (e: 'change', value: string | number): void;
  (e: 'focus', event: FocusEvent): void;
  (e: 'blur', event: FocusEvent): void;
  (e: 'clear'): void;
  (e: 'keydown', event: KeyboardEvent): void;
}>();

const inputRef = ref<HTMLInputElement | null>(null);
const passwordVisible = ref(false);
const isFocused = ref(false);

/** 控件与错误提示需要稳定 id，供 label / aria-describedby 关联 */
const uid = useId();
const fieldId = computed(() => props.id || `ar-input-${uid}`);
const errorId = computed(() => `${fieldId.value}-error`);
const clearAriaLabel = '清空输入';

const describedById = computed(() => {
  if (props.error) return errorId.value;
  return props.ariaDescribedby || '';
});

const model = useVModel(props, 'modelValue', emit);

const inputType = computed(() => {
  if (props.showPassword) {
    return passwordVisible.value ? 'text' : 'password';
  }
  return props.type;
});

const currentLength = computed(() => {
  const value = model.value ?? '';
  return String(value).length;
});

const isExceeded = computed(() => {
  return props.maxlength ? currentLength.value > props.maxlength : false;
});

const handleInput = (event: Event) => {
  const target = event.target as HTMLInputElement;
  const value = target.value;
  
  // 处理最大长度限制
  if (props.maxlength && value.length > props.maxlength) {
    target.value = value.slice(0, props.maxlength);
    model.value = target.value;
  } else {
    model.value = value;
  }
  
  emit('input', value);
};

const handleChange = (event: Event) => {
  const target = event.target as HTMLInputElement;
  emit('change', target.value);
};

const handleFocus = (event: FocusEvent) => {
  isFocused.value = true;
  emit('focus', event);
};

const handleBlur = (event: FocusEvent) => {
  isFocused.value = false;
  emit('blur', event);
};

const handleClear = () => {
  model.value = '';
  emit('clear');
  emit('update:modelValue', '');
  emit('input', '');
  emit('change', '');
  nextTick(() => {
    inputRef.value?.focus();
  });
};

const togglePasswordVisibility = () => {
  passwordVisible.value = !passwordVisible.value;
  nextTick(() => {
    inputRef.value?.focus();
  });
};

const handleKeydown = (event: KeyboardEvent) => {
  emit('keydown', event);
};

const focus = () => {
  inputRef.value?.focus();
};

const blur = () => {
  inputRef.value?.blur();
};

const select = () => {
  inputRef.value?.select();
};

defineExpose({
  focus,
  blur,
  select
});
</script>

<style lang="scss" scoped>
.ar-input {
  display: inline-flex;
  align-items: center;
  width: 100%;
  font-size: var(--ar-font-size-base);
  line-height: 1.5;
  position: relative;

  &--large {
    font-size: var(--ar-font-size-medium);

    .ar-input__inner {
      height: 40px;
      line-height: 40px;
    }
  }

  &--default {
    .ar-input__inner {
      height: 36px;
      line-height: 36px;
    }
  }

  &--small {
    font-size: var(--ar-font-size-small);

    .ar-input__inner {
      height: 32px;
      line-height: 32px;
    }
  }

  &--mini {
    font-size: var(--ar-font-size-extra-small);

    .ar-input__inner {
      height: 28px;
      line-height: 28px;
    }
  }

  &--disabled {
    opacity: 0.6;
    cursor: not-allowed;

    .ar-input__inner {
      cursor: not-allowed;
    }
  }

  &--error {
    .ar-input__inner {
      border-color: var(--ar-input-error-border);
      background-color: var(--ar-input-error-bg);

      &:focus {
        border-color: var(--ar-input-error-focus-border);
      }
    }
  }

  &__wrapper {
    position: relative;
    flex: 1;
    display: flex;
    align-items: center;
    width: 100%;
  }

  &__inner {
    flex: 1;
    width: 100%;
    padding: 0 12px;
    color: var(--ar-input-color);
    background-color: var(--ar-input-bg);
    border: 1px solid var(--ar-input-border);
    border-radius: var(--ar-border-radius-base);
    transition: border-color var(--ar-transition-duration) cubic-bezier(0.645, 0.045, 0.355, 1);

    &:hover {
      border-color: var(--ar-input-hover-border);
    }

    &:focus {
      border-color: var(--ar-input-focus-border);
      box-shadow: 0 0 0 2px color-mix(in srgb, var(--ar-color-primary) 20%, transparent);
    }

    /* 键盘焦点用统一轮廓，与全局 :focus-visible 规则一致 */
    &:focus-visible {
      outline: 2px solid var(--ar-color-primary);
      outline-offset: 2px;
    }

    &:focus:not(:focus-visible) {
      outline: none;
    }

    &::placeholder {
      color: var(--ar-input-placeholder-color);
    }

    &:disabled {
      background-color: var(--ar-input-disabled-bg);
      color: var(--ar-input-disabled-color);
      cursor: not-allowed;
    }
  }

  &__prefix,
  &__suffix {
    position: absolute;
    top: 0;
    height: 100%;
    display: flex;
    align-items: center;
    justify-content: center;
    color: var(--ar-input-icon-color);
    cursor: pointer;
    user-select: none;

    &:focus-visible {
      outline: 2px solid var(--ar-color-primary);
      outline-offset: 2px;
      border-radius: var(--ar-border-radius-small);
    }

    &:focus:not(:focus-visible) {
      outline: none;
    }
  }

  &__prefix {
    left: 12px;
  }

  &__suffix {
    right: 12px;
  }

  &__icon {
    font-size: var(--ar-font-size-medium);
  }

  &__prepend,
  &__append {
    background-color: var(--ar-input-prepend-bg);
    color: var(--ar-input-prepend-color);
    border: 1px solid var(--ar-input-border);
    padding: 0 20px;
    white-space: nowrap;
  }

  &__prepend {
    border-right: 0;
    border-radius: var(--ar-border-radius-base) 0 0 var(--ar-border-radius-base);
  }

  &__append {
    border-left: 0;
    border-radius: 0 var(--ar-border-radius-base) var(--ar-border-radius-base) 0;
  }

  &__error {
    color: var(--ar-input-error-color);
    font-size: var(--ar-font-size-extra-small);
    line-height: 1;
    padding-top: 4px;
  }

  &__word-limit {
    text-align: right;
    font-size: var(--ar-font-size-extra-small);
    color: var(--ar-input-word-limit-color);
    padding-top: 4px;
  }

  &__word-count--exceeded {
    color: var(--ar-input-error-color);
  }
}
</style>