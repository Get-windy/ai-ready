<template>
  <div
    class="ruler"
    :class="orientation"
    :style="rulerStyle"
    @dblclick="onDblClick"
  >
    <div
      v-for="tick in ticks"
      :key="tick.pos"
      class="tick"
      :class="{ major: tick.major }"
      :style="tickStyle(tick)"
    >
      <span
        v-if="tick.major"
        class="tick-label"
      >{{ tick.pos }}</span>
    </div>
    <span class="ruler-unit">mm</span>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'

const props = withDefaults(defineProps<{
  /** horizontal=顶部横向，vertical=左侧纵向 */
  orientation: 'horizontal' | 'vertical'
  /** 量程（mm），即纸张宽度/高度 */
  lengthMm: number
  /** 当前缩放下的每毫米像素数（3.75 * zoom） */
  pxPerMm: number
}>(), {})

const emit = defineEmits<{
  (e: 'add-guide', positionMm: number): void
}>()

const rulerStyle = computed(() => {
  const length = Math.max(0, props.lengthMm * props.pxPerMm)
  return props.orientation === 'horizontal'
    ? { width: `${length}px` }
    : { height: `${length}px` }
})

/** 刻度间隔：缩放越小，主刻度越大，避免数字糊在一起 */
const majorStep = computed(() => {
  const p = props.pxPerMm
  if (p * 10 >= 46) return 10
  if (p * 5 >= 32) return 5
  if (p * 2 >= 26) return 2
  return 1
})

const minorStep = computed(() => (majorStep.value >= 5 ? majorStep.value / 5 : 0.5))

interface Tick {
  pos: number
  major: boolean
}

const ticks = computed<Tick[]>(() => {
  const list: Tick[] = []
  const total = Math.max(0, props.lengthMm)
  const step = minorStep.value
  if (step <= 0) return list
  for (let pos = 0; pos <= total + 1e-6; pos += step) {
    const rounded = Math.round(pos * 100) / 100
    const major = Math.abs(rounded % majorStep.value) < 1e-6
    list.push({ pos: rounded, major })
  }
  // 保证末端有刻度
  if (!list.length || Math.abs(list[list.length - 1].pos - total) > 1e-6) {
    list.push({ pos: Math.round(total * 100) / 100, major: true })
  }
  return list
})

function tickStyle(tick: Tick) {
  const offset = `${tick.pos * props.pxPerMm}px`
  return props.orientation === 'horizontal'
    ? { left: offset }
    : { top: offset }
}

function onDblClick(event: MouseEvent) {
  const rect = (event.currentTarget as HTMLElement).getBoundingClientRect()
  const raw = props.orientation === 'horizontal'
    ? (event.clientX - rect.left) / props.pxPerMm
    : (event.clientY - rect.top) / props.pxPerMm
  if (!Number.isFinite(raw)) return
  emit('add-guide', Math.round(raw * 10) / 10)
}
</script>

<style scoped>
.ruler {
  position: relative;
  background: var(--surface-sunken, #f5f7fb);
  border: 1px solid var(--border-subtle, #e2e8f0);
  box-sizing: border-box;
  overflow: hidden;
  user-select: none;
  cursor: crosshair;
}
.ruler.horizontal {
  height: 20px;
  border-bottom: none;
}
.ruler.vertical {
  width: 20px;
  border-right: none;
}
.tick {
  position: absolute;
  background: #94a3b8;
}
.horizontal .tick {
  bottom: 0;
  width: 1px;
  height: 4px;
}
.vertical .tick {
  right: 0;
  height: 1px;
  width: 4px;
}
.tick.major {
  background: #64748b;
}
.horizontal .tick.major {
  height: 8px;
}
.vertical .tick.major {
  width: 8px;
}
.tick-label {
  position: absolute;
  font-size: 9px;
  line-height: 1;
  color: #64748b;
  white-space: nowrap;
}
.horizontal .tick-label {
  left: 2px;
  top: 1px;
}
.vertical .tick-label {
  top: 2px;
  left: 1px;
  transform: rotate(90deg);
  transform-origin: left top;
}
.ruler-unit {
  position: absolute;
  right: 2px;
  bottom: 0;
  font-size: 8px;
  color: #94a3b8;
  line-height: 1;
}
.vertical .ruler-unit {
  right: auto;
  left: 2px;
  bottom: 2px;
}
</style>
