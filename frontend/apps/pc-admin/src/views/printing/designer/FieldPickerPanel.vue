<template>
  <div class="field-picker-panel" :class="{ compact }">
    <a-alert
      v-if="!compact"
      type="info"
      show-icon
      message="勾选=加入该打印区；取消勾选=从该区移除。只影响这张模板，不删除单据字段。"
      style="margin-bottom: 12px"
    />
    <a-collapse v-model:active-key="activeKeys">
      <a-collapse-panel
        v-for="group in groups"
        :key="group.key"
        :header="`${group.title}（已选 ${group.sections.reduce((sum: number, key: string) => sum + blockCount(key), 0)}）`"
      >
        <div
          v-for="section in group.sections"
          :key="section"
          class="field-group"
          @dragover.prevent
          @drop="(e: DragEvent) => dropField(e, section)"
        >
          <div class="field-group-title">
            {{ sectionTitleOf(section) }}
          </div>
          <div class="field-picker-list">
            <div
              v-for="opt in sectionFieldChoices(section)"
              :key="opt.value"
              class="field-picker-row"
              draggable="true"
              :title="`拖动可移到其它页头/页尾区`"
              @dragstart="(e: DragEvent) => dragField(e, section, opt.value)"
            >
              <a-checkbox
                :checked="sectionHasField(section, opt.value)"
                @change="(e: any) => toggleField(section, opt.value, e.target.checked)"
              >
                {{ opt.label }}
              </a-checkbox>
            </div>
          </div>
          <div
            v-if="!sectionFieldChoices(section).length"
            class="form-hint"
          >
            当前页面没有可选字段
          </div>
        </div>
      </a-collapse-panel>
    </a-collapse>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'

interface FieldGroup {
  key: string
  title: string
  sections: string[]
}

interface FieldOption {
  value: string
  label: string
}

const props = defineProps<{
  groups: FieldGroup[]
  compact?: boolean
  sectionTitleOf: (section: string) => string
  blockCount: (section: string) => number
  sectionFieldChoices: (section: string) => FieldOption[]
  sectionHasField: (section: string, field: string) => boolean
  toggleField: (section: string, field: string, checked: boolean) => void
  dragField: (event: DragEvent, section: string, field: string) => void
  dropField: (event: DragEvent, targetSection: string) => void
}>()

// 默认只展开「页头」，页尾/明细点击再展开；用户展开状态在组件内维护
const activeKeys = ref<string[]>([props.groups[0]?.key].filter(Boolean) as string[])
</script>

<style scoped>
.field-picker-panel :deep(.ant-collapse-header) {
  padding: 6px 8px !important;
  font-size: 13px;
  font-weight: 600;
}
.field-picker-panel :deep(.ant-collapse-content-box) {
  padding: 6px 8px !important;
}
.field-group {
  margin-bottom: 8px;
  padding: 4px;
  border: 1px dashed transparent;
  border-radius: var(--radius-xs);
}
.field-group:hover {
  border-color: #bae0ff;
  background: #fafcff;
}
.field-group-title {
  font-size: 12px;
  color: var(--text-3);
  margin-bottom: 4px;
}
.field-picker-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.field-picker-row {
  display: flex;
  align-items: center;
  padding: 2px 4px;
  border-radius: var(--radius-xs);
  cursor: grab;
  font-size: 12px;
}
.field-picker-row:hover {
  background: #f0f7ff;
}
.field-picker-row:active {
  cursor: grabbing;
}
.field-picker-row :deep(.ant-checkbox-wrapper) {
  font-size: 12px;
}
.form-hint {
  font-size: 12px;
  color: #cbd5e1;
  padding: 2px 4px;
}
</style>
