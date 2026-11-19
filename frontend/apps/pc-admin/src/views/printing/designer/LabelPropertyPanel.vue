<template>
  <!-- eslint-disable vue/no-mutating-props -- 属性表单直接编辑共享的组件对象，change 事件通知父级 -->
  <div class="label-property-panel">
    <!-- 标签纸设置 -->
    <a-collapse
      :active-key="paperKeys"
      :bordered="false"
      size="small"
      @change="(keys: any) => (paperKeys = keys as string[])"
    >
      <a-collapse-panel
        key="paper"
        header="标签纸"
      >
        <a-form
          :label-col="{ span: 8 }"
          :wrapper-col="{ span: 16 }"
          size="small"
        >
          <a-form-item label="常用规格">
            <a-select
              :value="paperPresetValue"
              :options="presetOptions"
              @change="onPresetChange"
            />
          </a-form-item>
          <a-form-item label="宽 (mm)">
            <a-input-number
              :value="model.paperWidth"
              :min="10"
              :max="500"
              :step="0.5"
              style="width: 100%"
              @change="(v: any) => setPaper('paperWidth', v)"
            />
          </a-form-item>
          <a-form-item label="高 (mm)">
            <a-input-number
              :value="model.paperHeight"
              :min="10"
              :max="500"
              :step="0.5"
              style="width: 100%"
              @change="(v: any) => setPaper('paperHeight', v)"
            />
          </a-form-item>
          <a-form-item label="每行标签数">
            <a-input-number
              :value="model.labelsPerRow || 1"
              :min="1"
              :max="6"
              :precision="0"
              style="width: 100%"
              @change="(v: any) => setOption('labelsPerRow', v)"
            />
          </a-form-item>
          <template v-if="Number(model.labelsPerRow) > 1">
            <a-form-item label="标签宽 (mm)">
              <a-input-number
                :value="model.labelWidth || 0"
                :min="0"
                :max="500"
                :step="0.5"
                style="width: 100%"
                @change="(v: any) => setOption('labelWidth', v)"
              />
            </a-form-item>
            <a-form-item label="标签高 (mm)">
              <a-input-number
                :value="model.labelHeight || 0"
                :min="0"
                :max="500"
                :step="0.5"
                style="width: 100%"
                @change="(v: any) => setOption('labelHeight', v)"
              />
            </a-form-item>
            <a-form-item label="水平间距 (mm)">
              <a-input-number
                :value="model.labelGapX ?? 2"
                :min="0"
                :max="50"
                :step="0.5"
                style="width: 100%"
                @change="(v: any) => setOption('labelGapX', v)"
              />
            </a-form-item>
            <a-form-item label="垂直间距 (mm)">
              <a-input-number
                :value="model.labelGapY ?? 2"
                :min="0"
                :max="50"
                :step="0.5"
                style="width: 100%"
                @change="(v: any) => setOption('labelGapY', v)"
              />
            </a-form-item>
          </template>
          <a-form-item label="场景">
            <a-tag>{{ scene }}</a-tag>
          </a-form-item>
        </a-form>
        <div class="panel-hint">
          <template v-if="Number(model.labelsPerRow) > 1">
            多标签排版：纸张宽/高请设为整张标签纸（如 A4 210×297）；标签宽高留 0 时按纸宽均分、整页高，超出自动分页。
          </template>
          <template v-else>
            标签画布按毫米固定尺寸；改纸张尺寸不会移动已有组件，超出部分会被裁掉。
          </template>
        </div>
      </a-collapse-panel>
    </a-collapse>

    <a-divider style="margin: 8px 0">
      组件属性
    </a-divider>

    <div
      v-if="selectedCount > 1 && !component"
      class="panel-hint"
    >
      已选中 {{ selectedCount }} 个组件：可在画布工具条上对齐、等距、组合或调整层级。
    </div>
    <div
      v-else-if="!component"
      class="panel-hint"
    >
      在画布中单击组件即可编辑属性；Shift 点选可多选，拖拽空白处可框选。
    </div>

    <a-form
      v-if="component"
      :label-col="{ span: 8 }"
      :wrapper-col="{ span: 16 }"
      size="small"
    >
      <a-form-item label="类型">
        <a-tag>{{ typeLabel(component.type) }}</a-tag>
      </a-form-item>

      <a-form-item label="X (mm)">
        <a-input-number
          v-model:value="component.x"
          :min="0"
          :max="paperWidthValue"
          :step="0.5"
          style="width: 100%"
          @change="onChange"
        />
      </a-form-item>
      <a-form-item label="Y (mm)">
        <a-input-number
          v-model:value="component.y"
          :min="0"
          :max="paperHeightValue"
          :step="0.5"
          style="width: 100%"
          @change="onChange"
        />
      </a-form-item>
      <a-form-item label="宽 (mm)">
        <a-input-number
          v-model:value="component.w"
          :min="0.2"
          :max="paperWidthValue"
          :step="0.5"
          style="width: 100%"
          @change="onChange"
        />
      </a-form-item>
      <a-form-item label="高 (mm)">
        <a-input-number
          v-model:value="component.h"
          :min="0.2"
          :max="paperHeightValue"
          :step="0.5"
          style="width: 100%"
          @change="onChange"
        />
      </a-form-item>

      <a-divider style="margin: 8px 0">
        内容
      </a-divider>

      <template v-if="component.type === 'label'">
        <a-form-item label="文本">
          <a-input
            v-model:value="component.content"
            @change="onChange"
          />
        </a-form-item>
      </template>

      <template v-if="component.type === 'field'">
        <a-form-item label="字段">
          <a-auto-complete
            v-model:value="component.field"
            :options="fieldOptions"
            :filter-option="filterOption"
            placeholder="选择或输入字段"
            @change="onChange"
          />
        </a-form-item>
      </template>

      <template v-if="component.type === 'barcode'">
        <a-form-item label="数据字段">
          <a-auto-complete
            v-model:value="component.field"
            :options="fieldOptions"
            :filter-option="filterOption"
            placeholder="选择或输入字段"
            @change="onChange"
          />
        </a-form-item>
        <a-form-item label="码制">
          <a-select
            v-model:value="component.barcodeFormat"
            :options="barcodeFormatOptions"
            @change="onChange"
          />
        </a-form-item>
      </template>

      <template v-if="component.type === 'qrcode'">
        <a-form-item label="数据字段">
          <a-auto-complete
            v-model:value="component.field"
            :options="fieldOptions"
            :filter-option="filterOption"
            placeholder="选择或输入字段"
            @change="onChange"
          />
        </a-form-item>
        <a-form-item label="纠错级别">
          <a-select
            v-model:value="component.errorCorrectionLevel"
            :options="qrLevelOptions"
            @change="onChange"
          />
        </a-form-item>
      </template>

      <template v-if="component.type === 'image'">
        <a-form-item label="图片地址">
          <a-input
            v-model:value="component.src"
            placeholder="http://..."
            @change="onChange"
          />
        </a-form-item>
      </template>

      <template v-if="component.type === 'line' || component.type === 'rect'">
        <a-form-item label="线/框色">
          <a-input
            v-model:value="component.borderColor"
            placeholder="#333333"
            @change="onChange"
          />
        </a-form-item>
        <a-form-item label="线宽 (px)">
          <a-input-number
            v-model:value="component.borderWidth"
            :min="0.5"
            :max="10"
            :step="0.5"
            style="width: 100%"
            @change="onChange"
          />
        </a-form-item>
        <a-form-item
          v-if="component.type === 'rect'"
          label="填充色"
        >
          <a-input
            v-model:value="component.backgroundColor"
            placeholder="留空为透明"
            @change="onChange"
          />
        </a-form-item>
      </template>

      <template v-if="component.type !== 'line' && component.type !== 'rect' && component.type !== 'image' && component.type !== 'barcode' && component.type !== 'qrcode'">
        <a-divider style="margin: 8px 0">
          文字样式
        </a-divider>
        <a-form-item label="字号 (px)">
          <a-input-number
            v-model:value="component.fontSize"
            :min="4"
            :max="200"
            style="width: 100%"
            @change="onChange"
          />
        </a-form-item>
        <a-form-item label="字重">
          <a-radio-group
            v-model:value="component.fontWeight"
            size="small"
            button-style="solid"
            @change="onChange"
          >
            <a-radio-button value="normal">
              常规
            </a-radio-button>
            <a-radio-button value="bold">
              加粗
            </a-radio-button>
          </a-radio-group>
        </a-form-item>
        <a-form-item label="对齐">
          <a-radio-group
            v-model:value="component.textAlign"
            size="small"
            button-style="solid"
            @change="onChange"
          >
            <a-radio-button value="left">
              左
            </a-radio-button>
            <a-radio-button value="center">
              中
            </a-radio-button>
            <a-radio-button value="right">
              右
            </a-radio-button>
          </a-radio-group>
        </a-form-item>
        <a-form-item label="字体">
          <a-input
            v-model:value="component.fontFamily"
            placeholder="如 SimSun"
            @change="onChange"
          />
        </a-form-item>
        <a-form-item label="文字颜色">
          <a-input
            v-model:value="component.color"
            placeholder="#1f2937"
            @change="onChange"
          />
        </a-form-item>
      </template>

      <template v-if="component.type !== 'line'">
        <a-divider style="margin: 8px 0">
          边框
        </a-divider>
        <a-form-item label="显示边框">
          <a-switch
            v-model:checked="component.border"
            @change="onChange"
          />
        </a-form-item>
        <template v-if="component.border || component.type === 'rect'">
          <a-form-item label="边框宽度">
            <a-input-number
              v-model:value="component.borderWidth"
              :min="0.5"
              :max="10"
              :step="0.5"
              style="width: 100%"
              @change="onChange"
            />
          </a-form-item>
          <a-form-item label="边框颜色">
            <a-input
              v-model:value="component.borderColor"
              placeholder="#333333"
              @change="onChange"
            />
          </a-form-item>
        </template>
        <a-form-item label="内边距 (px)">
          <a-input-number
            v-model:value="component.padding"
            :min="0"
            :max="40"
            style="width: 100%"
            @change="onChange"
          />
        </a-form-item>
      </template>
    </a-form>

    <SecuritySettings
      :model="model"
      @change="onChange"
    />
  </div>
</template>

<script setup lang="ts">
/* eslint-disable vue/no-mutating-props -- 属性面板直接编辑共享的模板/组件对象，change 事件负责通知父级记录撤销快照 */
import { computed, ref } from 'vue'
import type { LabelComponent } from './labelTypes'
import { BARCODE_FORMATS, LABEL_PRESETS, QR_ERROR_LEVELS } from './labelTypes'
import SecuritySettings from './SecuritySettings.vue'

const props = defineProps<{
  /** 单选时的组件；多选或无选中时为 null */
  component: LabelComponent | null
  selectedCount: number
  /** 模板正文（纸张尺寸与安全配置直接写这里） */
  model: Record<string, any>
  scene: string
  fieldOptions: Array<{ value: string }>
}>()

const emit = defineEmits<{
  (e: 'change'): void
}>()

const paperKeys = ref<string[]>(['paper'])

const presetOptions = [
  ...LABEL_PRESETS.map((p) => ({ label: `${p.label} mm`, value: p.label })),
  { label: '自定义', value: 'CUSTOM' },
]

const barcodeFormatOptions = BARCODE_FORMATS.map((f) => ({ label: f, value: f }))
const qrLevelOptions = QR_ERROR_LEVELS

const paperWidthValue = computed(() => Number(props.model.paperWidth) || 100)
const paperHeightValue = computed(() => Number(props.model.paperHeight) || 50)

const paperPresetValue = computed(() => {
  const w = Number(props.model.paperWidth)
  const h = Number(props.model.paperHeight)
  const hit = LABEL_PRESETS.find((p) => p.width === w && p.height === h)
  return hit ? hit.label : 'CUSTOM'
})

function onPresetChange(value: any) {
  const preset = LABEL_PRESETS.find((p) => p.label === value)
  if (!preset) return
  props.model.paperSize = 'CUSTOM'
  props.model.paperWidth = preset.width
  props.model.paperHeight = preset.height
  // 标签没有页边距概念，保持为 0，避免引擎额外偏移
  props.model.marginTop = 0
  props.model.marginBottom = 0
  props.model.marginLeft = 0
  props.model.marginRight = 0
  emit('change')
}

function setPaper(key: 'paperWidth' | 'paperHeight', value: any) {
  const num = Number(value)
  if (!Number.isFinite(num)) return
  props.model.paperSize = 'CUSTOM'
  props.model[key] = num
  emit('change')
}

/** 多标签排版参数（每行数/标签宽高/间距），0 表示按纸张自动计算 */
function setOption(key: string, value: any) {
  const num = Number(value)
  if (!Number.isFinite(num)) return
  props.model[key] = Math.max(0, num)
  emit('change')
}

function filterOption(input: string, option: { value: string }) {
  return String(option.value).toLowerCase().includes(input.toLowerCase())
}

function typeLabel(type: string) {
  const map: Record<string, string> = {
    label: '文本',
    field: '字段',
    barcode: '条码',
    qrcode: '二维码',
    image: '图片',
    line: '线条',
    rect: '矩形',
  }
  return map[type] || type
}

function onChange() {
  emit('change')
}
</script>

<style scoped>
.label-property-panel {
  padding: 4px 0;
}
.panel-hint {
  margin: 4px 0 10px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--text-3, #64748b);
}
:deep(.ant-collapse-header) {
  padding: 6px 0 !important;
  font-weight: 600;
}
:deep(.ant-collapse-content-box) {
  padding: 4px 0 !important;
}
</style>
