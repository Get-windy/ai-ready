<template>
  <div
    :class="[
      'ar-select',
      {
        'is-focused': isFocused,
        'is-disabled': disabled,
        'is-error': hasError,
        'is-multiple': multiple,
        'is-filterable': filterable,
        'is-loading': loading
      }
    ]"
    :style="selectStyle"
  >
    <div
      class="ar-select__trigger"
      role="combobox"
      :tabindex="disabled ? -1 : 0"
      :aria-expanded="isDropdownVisible ? 'true' : 'false'"
      aria-haspopup="listbox"
      :aria-controls="listboxId"
      :aria-disabled="disabled ? 'true' : undefined"
      :aria-label="ariaLabel || undefined"
      :aria-labelledby="ariaLabelledby || undefined"
      @click="toggleDropdown"
      @keydown="handleTriggerKeydown"
    >
      <div class="ar-select__value">
        <template v-if="multiple && selectedValues.length > 0">
          <span
            v-for="value in selectedValues"
            :key="value.value"
            class="ar-select__tag"
          >
            {{ getOptionLabel(value) }}
            <span
              v-if="!disabled"
              class="ar-select__tag-close"
              role="button"
              tabindex="-1"
              :aria-label="`移除 ${getOptionLabel(value)}`"
              @click.stop="removeTag(value)"
              @keydown.enter.stop.prevent="removeTag(value)"
              @keydown.space.stop.prevent="removeTag(value)"
            >
              ×
            </span>
          </span>
          <span
            v-if="selectedValues.length === 0"
            class="ar-select__placeholder"
          >
            {{ placeholder }}
          </span>
        </template>
        <template v-else>
          <span class="ar-select__single-value">
            {{ selectedLabel || placeholder }}
          </span>
        </template>
      </div>
      
      <div class="ar-select__suffix">
        <span
          v-if="loading"
          class="ar-select__loading"
        >
          <i class="ar-select__loading-icon"></i>
        </span>
        <span
          v-else-if="clearable && selectedValue"
          class="ar-select__clear"
          role="button"
          :aria-label="clearAriaLabel"
          @click.stop="clearValue"
          @keydown.enter.stop.prevent="clearValue"
          @keydown.space.stop.prevent="clearValue"
        >
          ×
        </span>
        <span class="ar-select__arrow" aria-hidden="true">
          <i :class="dropdownIcon"></i>
        </span>
      </div>
    </div>
    
    <div
      v-if="isDropdownVisible"
      :id="listboxId"
      class="ar-select__dropdown"
      :style="dropdownStyle"
    >
      <div
        v-if="filterable"
        class="ar-select__filter"
      >
        <input
          ref="filterInputRef"
          v-model="filterText"
          class="ar-select__filter-input"
          type="text"
          :aria-label="filterPlaceholder"
          :placeholder="filterPlaceholder"
          @keydown="handleFilterKeydown"
        />
      </div>

      <div
        class="ar-select__options"
        role="listbox"
        :aria-multiselectable="multiple ? 'true' : undefined"
        :aria-label="ariaLabel || placeholder"
      >
        <div
          v-for="(option, index) in filteredOptions"
          :id="`${listboxId}-option-${index}`"
          :key="option.value"
          :class="[
            'ar-select__option',
            {
              'is-selected': isOptionSelected(option),
              'is-disabled': option.disabled,
              'is-focused': isOptionFocused(option)
            }
          ]"
          role="option"
          :aria-selected="isOptionSelected(option) ? 'true' : 'false'"
          :aria-disabled="option.disabled ? 'true' : undefined"
          @click="selectOption(option)"
          @mouseenter="setFocusedOption(option)"
        >
          <span class="ar-select__option-label">
            {{ option.label }}
          </span>
          <span
            v-if="isOptionSelected(option)"
            class="ar-select__option-check"
            aria-hidden="true"
          >
            ✓
          </span>
        </div>
      </div>

      <div
        v-if="filteredOptions.length === 0"
        class="ar-select__empty"
        role="status"
      >
        {{ emptyText }}
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch, onMounted, onUnmounted, nextTick, useId } from 'vue';

interface SelectOption {
  value: string | number;
  label: string;
  disabled?: boolean;
}

interface Props {
  options: SelectOption[];
  modelValue?: string | number | Array<string | number>;
  placeholder?: string;
  disabled?: boolean;
  clearable?: boolean;
  filterable?: boolean;
  multiple?: boolean;
  loading?: boolean;
  emptyText?: string;
  filterPlaceholder?: string;
  width?: string;
  maxHeight?: string;
  /** 可访问名称；未提供时必须用外部 label 或 ariaLabelledby，否则读屏只有占位符 */
  ariaLabel?: string;
  /** 外部标签元素 id（优先于 ariaLabel） */
  ariaLabelledby?: string;
}

const props = withDefaults(defineProps<Props>(), {
  placeholder: '请选择',
  emptyText: '无匹配数据',
  filterPlaceholder: '输入关键词搜索',
  width: '100%',
  maxHeight: '200px'
});

const emit = defineEmits(['update:modelValue', 'change', 'clear']);

const isFocused = ref(false);
const isDropdownVisible = ref(false);
const filterText = ref('');
const focusedOption = ref<SelectOption | null>(null);
const filterInputRef = ref<HTMLInputElement | null>(null);

/** listbox 与 option 的 id 前缀，供 aria-controls / aria-activedescendant 关联 */
const listboxId = `ar-select-listbox-${useId()}`;
const clearAriaLabel = '清空选择';

const selectedValue = computed(() => {
  if (props.multiple) {
    return Array.isArray(props.modelValue) ? props.modelValue : [];
  }
  return props.modelValue;
});

const selectedValues = computed(() => {
  if (!props.multiple) return [];
  
  const values = Array.isArray(selectedValue.value) ? selectedValue.value : [];
  return props.options.filter(option => values.includes(option.value));
});

const selectedLabel = computed(() => {
  if (props.multiple) return '';
  
  const option = props.options.find(opt => opt.value === selectedValue.value);
  return option ? option.label : '';
});

const filteredOptions = computed(() => {
  if (!filterText.value) return props.options;
  
  return props.options.filter(option =>
    option.label.toLowerCase().includes(filterText.value.toLowerCase())
  );
});

const selectStyle = computed(() => ({
  '--ar-select-width': props.width
}));

const dropdownStyle = computed(() => ({
  '--ar-select-dropdown-max-height': props.maxHeight
}));

const dropdownIcon = computed(() =>
  isDropdownVisible.value ? 'el-icon-arrow-up' : 'el-icon-arrow-down'
);

const hasError = computed(() => {
  // Add your validation logic here
  return false;
});

const toggleDropdown = () => {
  if (props.disabled || props.loading) return;
  if (isDropdownVisible.value) {
    isDropdownVisible.value = false;
    isFocused.value = false;
  } else {
    openDropdown();
  }
};

const selectOption = (option: SelectOption) => {
  if (option.disabled) return;
  
  if (props.multiple) {
    const values = Array.isArray(selectedValue.value) ? [...selectedValue.value] : [];
    const index = values.indexOf(option.value);
    
    if (index > -1) {
      values.splice(index, 1);
    } else {
      values.push(option.value);
    }
    
    emit('update:modelValue', values);
    emit('change', values);
  } else {
    emit('update:modelValue', option.value);
    emit('change', option.value);
    isDropdownVisible.value = false;
  }
};

const removeTag = (option: SelectOption) => {
  if (props.disabled || props.loading) return;
  
  const values = Array.isArray(selectedValue.value) ? [...selectedValue.value] : [];
  const index = values.indexOf(option.value);
  
  if (index > -1) {
    values.splice(index, 1);
    emit('update:modelValue', values);
    emit('change', values);
  }
};

const clearValue = () => {
  if (props.disabled || props.loading) return;
  
  if (props.multiple) {
    emit('update:modelValue', []);
  } else {
    emit('update:modelValue', '');
  }
  
  emit('clear');
  isDropdownVisible.value = false;
};

const isOptionSelected = (option: SelectOption) => {
  if (props.multiple) {
    return Array.isArray(selectedValue.value) && selectedValue.value.includes(option.value);
  }
  return selectedValue.value === option.value;
};

const isOptionFocused = (option: SelectOption) => {
  return focusedOption.value?.value === option.value;
};

const setFocusedOption = (option: SelectOption) => {
  focusedOption.value = option;
};

const getOptionLabel = (option: SelectOption) => {
  return option.label;
};

const handleFilterKeydown = (event: KeyboardEvent) => {
  // Handle keyboard navigation
  if (event.key === 'Enter' && focusedOption.value) {
    selectOption(focusedOption.value);
  }
};

/** 在可选选项中按方向移动焦点（跳过 disabled 项） */
const moveFocusedOption = (step: number) => {
  const list = filteredOptions.value;
  if (list.length === 0) return;
  const currentIndex = list.findIndex(option => option.value === focusedOption.value?.value);
  let next = currentIndex < 0 ? (step > 0 ? 0 : list.length - 1) : currentIndex + step;
  if (next < 0) next = list.length - 1;
  if (next >= list.length) next = 0;
  // 最多绕一圈找第一个可选中的项
  for (let i = 0; i < list.length; i += 1) {
    const candidate = list[next];
    if (!candidate.disabled) {
      focusedOption.value = candidate;
      return;
    }
    next = (next + 1) % list.length;
  }
};

/** 触发器键盘交互：Enter/Space 展开或选中，方向键移动，Esc 收起 */
const handleTriggerKeydown = (event: KeyboardEvent) => {
  if (props.disabled) return;

  switch (event.key) {
    case 'Enter':
    case ' ':
    case 'Spacebar':
      event.preventDefault();
      if (!isDropdownVisible.value) {
        openDropdown();
      } else if (focusedOption.value) {
        selectOption(focusedOption.value);
      } else {
        isDropdownVisible.value = false;
      }
      break;
    case 'ArrowDown':
      event.preventDefault();
      if (!isDropdownVisible.value) {
        openDropdown();
      } else {
        moveFocusedOption(1);
      }
      break;
    case 'ArrowUp':
      event.preventDefault();
      if (!isDropdownVisible.value) {
        openDropdown();
      } else {
        moveFocusedOption(-1);
      }
      break;
    case 'Escape':
    case 'Esc':
      event.preventDefault();
      isDropdownVisible.value = false;
      isFocused.value = false;
      break;
    case 'Tab':
      isDropdownVisible.value = false;
      isFocused.value = false;
      break;
    default:
      break;
  }
};

/** 展开下拉：同步焦点项到当前值，并在可搜索时聚焦筛选框 */
const openDropdown = () => {
  isDropdownVisible.value = true;
  isFocused.value = true;
  const list = filteredOptions.value;
  const current = list.find(option => isOptionSelected(option) && !option.disabled);
  focusedOption.value = current || list.find(option => !option.disabled) || null;
  if (props.filterable) {
    nextTick(() => filterInputRef.value?.focus());
  }
};

// Close dropdown when clicking outside
const handleClickOutside = (event: MouseEvent) => {
  const target = event.target as HTMLElement;
  if (!target.closest('.ar-select')) {
    isDropdownVisible.value = false;
    isFocused.value = false;
  }
};

onMounted(() => {
  document.addEventListener('click', handleClickOutside);
});

onUnmounted(() => {
  document.removeEventListener('click', handleClickOutside);
});
</script>

<style lang="scss" scoped>
.ar-select {
  position: relative;
  width: var(--ar-select-width, 100%);
  font-size: var(--ar-font-size-base);

  &__trigger {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 8px 12px;
    border: 1px solid var(--ar-select-border-color);
    border-radius: var(--ar-border-radius-base);
    background-color: var(--ar-input-bg);
    cursor: pointer;
    transition: border-color var(--ar-transition-duration) ease;
    min-height: 40px;

    &:hover {
      border-color: var(--ar-select-hover-border-color);
    }

    /* 键盘聚焦：与全局 :focus-visible 规则一致 */
    &:focus {
      outline: none;
    }

    &:focus-visible {
      outline: 2px solid var(--ar-color-primary);
      outline-offset: 2px;
    }
  }

  &.is-focused {
    .ar-select__trigger {
      border-color: var(--ar-select-focus-border-color);
      box-shadow: 0 0 0 2px color-mix(in srgb, var(--ar-color-primary) 20%, transparent);
    }
  }

  &.is-disabled {
    .ar-select__trigger {
      background-color: var(--ar-select-disabled-bg);
      cursor: not-allowed;
      opacity: 0.6;
    }
  }

  &.is-error {
    .ar-select__trigger {
      border-color: var(--ar-select-error-color);
    }
  }

  &__value {
    flex: 1;
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 4px;
    overflow: hidden;
  }

  &__placeholder {
    color: var(--ar-select-placeholder-color);
  }

  &__single-value {
    color: var(--ar-select-text-color);
  }

  &__tag {
    display: inline-flex;
    align-items: center;
    padding: 2px 6px;
    background-color: var(--ar-select-tag-bg);
    border-radius: var(--ar-border-radius-small);
    font-size: var(--ar-font-size-extra-small);
    color: var(--ar-select-tag-color);
    max-width: 120px;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;

    &-close {
      margin-left: 4px;
      cursor: pointer;
      font-size: var(--ar-font-size-base);
      line-height: 1;

      &:hover {
        color: var(--ar-select-tag-close-hover-color);
      }
    }
  }

  &__suffix {
    display: flex;
    align-items: center;
    gap: 4px;
    margin-left: 8px;
  }

  &__clear {
    display: flex;
    align-items: center;
    justify-content: center;
    width: 16px;
    height: 16px;
    cursor: pointer;
    color: var(--ar-select-clear-color);
    font-size: var(--ar-font-size-medium);
    line-height: 1;

    &:hover {
      color: var(--ar-select-clear-hover-color);
    }
  }

  &__arrow {
    display: flex;
    align-items: center;
    justify-content: center;
    width: 16px;
    height: 16px;
    color: var(--ar-select-arrow-color);
    transition: transform var(--ar-transition-duration) ease;
    font-size: var(--ar-font-size-extra-small);
  }

  &__loading {
    display: flex;
    align-items: center;
    justify-content: center;
    width: 16px;
    height: 16px;
    animation: ar-select-loading 1s linear infinite;
  }

  &__dropdown {
    position: absolute;
    top: 100%;
    left: 0;
    right: 0;
    margin-top: 4px;
    background-color: var(--ar-input-bg);
    border: 1px solid var(--ar-select-dropdown-border);
    border-radius: var(--ar-border-radius-base);
    box-shadow: var(--ar-box-shadow-light);
    z-index: var(--ar-index-top);
    overflow: hidden;
  }

  &__filter {
    padding: 8px;
    border-bottom: 1px solid var(--ar-select-filter-border);
  }

  &__filter-input {
    width: 100%;
    padding: 6px 8px;
    border: 1px solid var(--ar-select-filter-input-border);
    border-radius: var(--ar-border-radius-small);
    font-size: var(--ar-font-size-base);

    &:focus {
      border-color: var(--ar-select-filter-input-focus-border);
    }

    &:focus-visible {
      outline: 2px solid var(--ar-color-primary);
      outline-offset: 2px;
    }

    &:focus:not(:focus-visible) {
      outline: none;
    }
  }

  &__options {
    max-height: var(--ar-select-dropdown-max-height, 200px);
    overflow-y: auto;
  }

  &__option {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 8px 12px;
    cursor: pointer;
    transition: background-color var(--ar-transition-duration) ease;

    &:hover {
      background-color: var(--ar-select-option-hover-bg);
    }

    &.is-selected {
      color: var(--ar-select-option-selected-color);
      font-weight: 600;
      background-color: var(--ar-select-option-selected-bg);
    }

    &.is-disabled {
      opacity: 0.6;
      cursor: not-allowed;
    }

    &.is-focused {
      background-color: var(--ar-select-option-focus-bg);
    }

    &-label {
      flex: 1;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }

    &-check {
      margin-left: 8px;
      font-weight: bold;
    }
  }

  &__empty {
    padding: 20px;
    text-align: center;
    color: var(--ar-select-empty-color);
    font-size: var(--ar-font-size-small);
  }

  @keyframes ar-select-loading {
    from {
      transform: rotate(0deg);
    }
    to {
      transform: rotate(360deg);
    }
  }
}
</style>