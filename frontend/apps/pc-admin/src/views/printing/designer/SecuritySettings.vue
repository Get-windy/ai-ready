<template>
  <div class="security-settings">
    <a-divider>安全 / 水印</a-divider>
    <a-form
      :label-col="{ span: 8 }"
      :wrapper-col="{ span: 16 }"
      size="small"
    >
      <a-form-item label="水印">
        <a-switch
          :checked="!!model.watermark"
          @change="(v: any) => toggleWatermark(!!v)"
        />
      </a-form-item>

      <template v-if="model.watermark">
        <a-form-item label="类型">
          <a-radio-group
            :value="model.watermark.type || 'text'"
            size="small"
            button-style="solid"
            @change="(e: any) => setWatermark('type', e.target.value)"
          >
            <a-radio-button value="text">
              文字
            </a-radio-button>
            <a-radio-button value="image">
              图片
            </a-radio-button>
          </a-radio-group>
        </a-form-item>

        <template v-if="(model.watermark.type || 'text') === 'text'">
          <a-form-item label="水印文字">
            <a-input
              :value="model.watermark.text"
              placeholder="如：内部资料"
              @change="(e: any) => setWatermark('text', e.target.value)"
            />
          </a-form-item>
          <a-form-item label="字号">
            <a-input-number
              :value="model.watermark.fontSize"
              :min="8"
              :max="200"
              style="width: 100%"
              @change="(v: any) => setWatermark('fontSize', Number(v) || 48)"
            />
          </a-form-item>
          <a-form-item label="颜色">
            <a-input
              :value="model.watermark.color"
              placeholder="#999999"
              @change="(e: any) => setWatermark('color', e.target.value)"
            />
          </a-form-item>
        </template>

        <a-form-item
          v-else
          label="图片地址"
        >
          <a-input
            :value="model.watermark.imageUrl"
            placeholder="http://..."
            @change="(e: any) => setWatermark('imageUrl', e.target.value)"
          />
        </a-form-item>

        <a-form-item label="透明度">
          <a-slider
            :value="model.watermark.opacity ?? 0.15"
            :min="0.02"
            :max="1"
            :step="0.01"
            @change="(v: any) => setWatermark('opacity', Number(v) || 0.15)"
          />
        </a-form-item>
        <a-form-item label="角度">
          <a-input-number
            :value="model.watermark.angle ?? -30"
            :min="-90"
            :max="90"
            style="width: 100%"
            @change="(v: any) => setWatermark('angle', Number(v) || 0)"
          />
        </a-form-item>
        <a-form-item label="平铺">
          <a-switch
            :checked="model.watermark.tile !== false"
            @change="(v: any) => setWatermark('tile', !!v)"
          />
        </a-form-item>
      </template>

      <a-form-item label="公章">
        <a-switch
          :checked="!!model.stamp"
          @change="(v: any) => toggleStamp(!!v)"
        />
      </a-form-item>

      <template v-if="model.stamp">
        <a-form-item label="图片地址">
          <a-input
            :value="model.stamp.src"
            placeholder="公章图片 http://..."
            @change="(e: any) => setStamp('src', e.target.value)"
          />
        </a-form-item>
        <a-form-item label="X (mm)">
          <a-input-number
            :value="model.stamp.x"
            :min="0"
            :max="1000"
            style="width: 100%"
            @change="(v: any) => setStamp('x', Number(v) || 0)"
          />
        </a-form-item>
        <a-form-item label="Y (mm)">
          <a-input-number
            :value="model.stamp.y"
            :min="0"
            :max="1000"
            style="width: 100%"
            @change="(v: any) => setStamp('y', Number(v) || 0)"
          />
        </a-form-item>
        <a-form-item label="宽 (mm)">
          <a-input-number
            :value="model.stamp.w"
            :min="5"
            :max="200"
            style="width: 100%"
            @change="(v: any) => setStamp('w', Number(v) || 40)"
          />
        </a-form-item>
        <a-form-item label="高 (mm)">
          <a-input-number
            :value="model.stamp.h"
            :min="5"
            :max="200"
            style="width: 100%"
            @change="(v: any) => setStamp('h', Number(v) || 40)"
          />
        </a-form-item>
        <a-form-item label="透明度">
          <a-slider
            :value="model.stamp.opacity ?? 0.85"
            :min="0.05"
            :max="1"
            :step="0.01"
            @change="(v: any) => setStamp('opacity', Number(v) || 0.85)"
          />
        </a-form-item>
      </template>

      <a-form-item label="隐藏价格">
        <a-switch
          :checked="!!model.hidePrices"
          @change="(v: any) => toggleHidePrices(!!v)"
        />
      </a-form-item>
      <a-form-item
        v-if="model.hidePrices"
        label="隐藏方式"
      >
        <a-select
          :value="model.priceVisibility || 'MASK'"
          style="width: 100%"
          @change="(v: any) => setPriceVisibility(v)"
        >
          <a-select-option value="HIDE">
            不打印
          </a-select-option>
          <a-select-option value="MASK">
            用 *** 遮盖
          </a-select-option>
          <a-select-option value="ZERO">
            显示为 0
          </a-select-option>
        </a-select>
      </a-form-item>
    </a-form>
  </div>
</template>

<script setup lang="ts">
/* eslint-disable vue/no-mutating-props -- 安全配置直接写入共享的 templateJson 顶层，change 事件负责通知父级 */
/**
 * 安全配置：水印、公章、价格隐藏。
 * 三个配置都写在 templateJson 顶层，PAGE 与 LABEL 模板共用。
 */
const props = defineProps<{
  /** 模板正文对象（直接修改） */
  model: Record<string, any>
}>()

const emit = defineEmits<{
  (e: 'change'): void
}>()

function toggleWatermark(enabled: boolean) {
  if (enabled) {
    props.model.watermark = {
      type: 'text',
      text: '内部资料',
      imageUrl: '',
      opacity: 0.15,
      angle: -30,
      fontSize: 48,
      color: '#999999',
      tile: true,
    }
  } else {
    delete props.model.watermark
  }
  emit('change')
}

function setWatermark(key: string, value: any) {
  if (!props.model.watermark) return
  props.model.watermark[key] = value
  emit('change')
}

function toggleStamp(enabled: boolean) {
  if (enabled) {
    // 默认放在纸张中线偏下，标签纸也能直接看到
    const paperW = Number(props.model.paperWidth) || 210
    const paperH = Number(props.model.paperHeight) || 297
    const size = Math.min(40, paperW / 2)
    props.model.stamp = {
      src: '',
      x: Math.max(0, paperW / 2 - size / 2),
      y: Math.max(0, paperH * 0.65 - size / 2),
      w: size,
      h: size,
      opacity: 0.85,
    }
  } else {
    delete props.model.stamp
  }
  emit('change')
}

function setStamp(key: string, value: any) {
  if (!props.model.stamp) return
  props.model.stamp[key] = value
  emit('change')
}

function toggleHidePrices(enabled: boolean) {
  if (enabled) {
    props.model.hidePrices = true
    if (!props.model.priceVisibility) props.model.priceVisibility = 'MASK'
  } else {
    delete props.model.hidePrices
    delete props.model.priceVisibility
  }
  emit('change')
}

function setPriceVisibility(value: string) {
  props.model.priceVisibility = value
  emit('change')
}
</script>

<style scoped>
.security-settings {
  margin-top: 4px;
}
</style>
