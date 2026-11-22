<template>
  <div class="label-canvas-root">
    <!-- 画布工具条：多选对齐、等距、组合、层级、辅助线、网格吸附 -->
    <div class="label-toolbar">
      <span class="sel-count">已选 {{ selected.length }} 个</span>
      <a-button-group size="small">
        <a-button
          :disabled="selected.length < 1"
          @click="align('left')"
        >
          左对齐
        </a-button>
        <a-button
          :disabled="selected.length < 1"
          @click="align('hcenter')"
        >
          水平居中
        </a-button>
        <a-button
          :disabled="selected.length < 1"
          @click="align('right')"
        >
          右对齐
        </a-button>
      </a-button-group>
      <a-button-group size="small">
        <a-button
          :disabled="selected.length < 1"
          @click="align('top')"
        >
          上对齐
        </a-button>
        <a-button
          :disabled="selected.length < 1"
          @click="align('vcenter')"
        >
          垂直居中
        </a-button>
        <a-button
          :disabled="selected.length < 1"
          @click="align('bottom')"
        >
          下对齐
        </a-button>
      </a-button-group>
      <a-button-group size="small">
        <a-button
          :disabled="selected.length < 3"
          @click="distribute('h')"
        >
          水平等距
        </a-button>
        <a-button
          :disabled="selected.length < 3"
          @click="distribute('v')"
        >
          垂直等距
        </a-button>
      </a-button-group>
      <a-button-group size="small">
        <a-button
          :disabled="selected.length < 2"
          @click="groupSelected"
        >
          组合
        </a-button>
        <a-button
          :disabled="selected.length < 1"
          @click="ungroupSelected"
        >
          解组
        </a-button>
      </a-button-group>
      <a-button-group size="small">
        <a-button
          :disabled="selected.length < 1"
          @click="changeLayer('forward')"
        >
          上移
        </a-button>
        <a-button
          :disabled="selected.length < 1"
          @click="changeLayer('backward')"
        >
          下移
        </a-button>
        <a-button
          :disabled="selected.length < 1"
          @click="changeLayer('front')"
        >
          置顶
        </a-button>
        <a-button
          :disabled="selected.length < 1"
          @click="changeLayer('back')"
        >
          置底
        </a-button>
      </a-button-group>
      <a-button-group size="small">
        <a-button @click="addGuide('h')">
          加横线
        </a-button>
        <a-button @click="addGuide('v')">
          加竖线
        </a-button>
        <a-button
          :disabled="!guides.h.length && !guides.v.length"
          danger
          @click="clearGuides"
        >
          清空辅助线
        </a-button>
      </a-button-group>
      <span class="snap-box">
        <a-switch
          :checked="snapToGrid"
          size="small"
          @change="(v: any) => emit('update:snap-to-grid', !!v)"
        />
        <span class="snap-label">网格吸附</span>
        <a-input-number
          :value="gridSize"
          :min="0.5"
          :max="20"
          :step="0.5"
          size="small"
          style="width: 64px"
          @change="(v: any) => emit('update:grid-size', Number(v) || 2)"
        />
        <span class="snap-label">mm</span>
      </span>
    </div>

    <div class="ruler-scroll">
      <div class="ruler-grid">
        <div class="ruler-corner">
          mm
        </div>
        <Ruler
          orientation="horizontal"
          :length-mm="paperWidth"
          :px-per-mm="pxPerMm"
          @add-guide="(pos: number) => addGuideAt('v', pos)"
        />
        <Ruler
          orientation="vertical"
          :length-mm="paperHeight"
          :px-per-mm="pxPerMm"
          @add-guide="(pos: number) => addGuideAt('h', pos)"
        />
        <div
          class="paper-holder"
          :style="paperHolderStyle"
        >
          <div
            ref="paperRef"
            class="label-paper"
            :class="{ 'show-grid': showGrid }"
            :style="paperStyle"
            @dragover.prevent
            @drop="onDrop"
            @mousedown="onPaperMouseDown"
          >
            <!-- 组件 -->
            <div
              v-for="(comp, idx) in components"
              :key="idx"
              class="label-component"
              :class="{ selected: selected.includes(idx) }"
              :style="componentStyle(comp)"
              @mousedown.stop="onComponentMouseDown($event, idx)"
              @dblclick.stop
            >
              <!-- 文本 -->
              <div
                v-if="comp.type === 'label'"
                class="comp-inner"
                :style="{ justifyContent: justifyContent(comp) }"
              >
                {{ comp.content || '文本' }}
              </div>

              <!-- 字段 -->
              <div
                v-else-if="comp.type === 'field'"
                class="comp-inner field-text"
                :style="{ justifyContent: justifyContent(comp) }"
              >
                {{ fieldPlaceholder(comp.field) }}
              </div>

              <!-- 条码 -->
              <div
                v-else-if="comp.type === 'barcode'"
                class="comp-inner barcode-box"
              >
                <svg
                  width="100%"
                  height="100%"
                  viewBox="0 0 100 40"
                  preserveAspectRatio="none"
                >
                  <rect
                    v-for="bar in barcodeBars"
                    :key="bar.x"
                    :x="bar.x"
                    y="0"
                    :width="bar.w"
                    height="32"
                    fill="#222"
                  />
                </svg>
                <span class="code-caption">{{ comp.field || '条码内容' }}</span>
              </div>

              <!-- 二维码 -->
              <div
                v-else-if="comp.type === 'qrcode'"
                class="comp-inner qrcode-box"
              >
                <div class="qr-grid">
                  <span
                    v-for="n in 16"
                    :key="n"
                    :class="{ on: (n + 1) % 3 !== 0 }"
                  />
                </div>
                <span class="code-caption">{{ comp.field || '二维码内容' }}</span>
              </div>

              <!-- 图片 -->
              <div
                v-else-if="comp.type === 'image'"
                class="comp-inner image-box"
              >
                <img
                  v-if="comp.src"
                  :src="comp.src"
                  alt=""
                >
                <span v-else>图片</span>
              </div>

              <!-- 线条 -->
              <div
                v-else-if="comp.type === 'line'"
                class="line-box"
                :style="{ borderTopWidth: `${(comp.borderWidth || 1) * scale}px`, borderTopColor: comp.borderColor || '#333' }"
              />

              <!-- 矩形 -->
              <div
                v-else-if="comp.type === 'rect'"
                class="rect-box"
              />

              <!-- 缩放手柄（单选时才显示） -->
              <template v-if="selected.length === 1 && selected[0] === idx">
                <span
                  v-for="dir in RESIZE_DIRS"
                  :key="dir"
                  class="resize-handle"
                  :class="`dir-${dir}`"
                  @mousedown.stop.prevent="startResize($event, dir, idx)"
                />
              </template>
            </div>

            <!-- 空画布提示 -->
            <div
              v-if="!components.length"
              class="empty-hint"
            >
              从左侧拖入文本、字段、条码或二维码
            </div>

            <!-- 辅助线：双击删除，拖动可移动，拖出纸外自动删除 -->
            <div
              v-for="(g, gi) in guides.v"
              :key="`v-${gi}`"
              class="guide-line vertical"
              :style="{ left: `${g * pxPerMm}px` }"
              @mousedown.stop.prevent="startGuideDrag($event, 'v', gi)"
              @dblclick.stop.prevent="removeGuide('v', gi)"
            />
            <div
              v-for="(g, gi) in guides.h"
              :key="`h-${gi}`"
              class="guide-line horizontal"
              :style="{ top: `${g * pxPerMm}px` }"
              @mousedown.stop.prevent="startGuideDrag($event, 'h', gi)"
              @dblclick.stop.prevent="removeGuide('h', gi)"
            />

            <!-- 吸附参考线 -->
            <div
              v-for="(line, li) in snapLines"
              :key="`snap-${li}`"
              class="snap-line"
              :class="line.dir"
              :style="line.dir === 'v' ? { left: `${line.pos * pxPerMm}px` } : { top: `${line.pos * pxPerMm}px` }"
            />

            <!-- 框选矩形 -->
            <div
              v-if="marquee"
              class="marquee"
              :style="marqueeStyle"
            />
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
/* eslint-disable vue/no-mutating-props -- 设计器直接编辑父级共享的响应式组件数组，交互结果通过事件回传，避免整份模板深拷贝 */
import { computed, onUnmounted, ref, watch } from 'vue'
import type { LabelComponent, LabelGuides } from './labelTypes'
import Ruler from './Ruler.vue'
import { printFieldLabel } from '@/utils/printFieldLabels'

const props = withDefaults(defineProps<{
  components: LabelComponent[]
  paperWidth: number
  paperHeight: number
  /** 缩放百分比（100 = 100%） */
  zoom: number
  showGrid: boolean
  gridSize: number
  snapToGrid: boolean
  guides: LabelGuides
  /** 当前选中的组件下标（支持多选） */
  selected: number[]
}>(), {
  gridSize: 2,
  snapToGrid: true,
})

const emit = defineEmits<{
  (e: 'snapshot'): void
  (e: 'update:selected', value: number[]): void
  (e: 'update:guides', value: LabelGuides): void
  (e: 'update:snap-to-grid', value: boolean): void
  (e: 'update:grid-size', value: number): void
  (e: 'drop-component', payload: { type: string; x: number; y: number }): void
}>()

const RESIZE_DIRS = ['n', 's', 'e', 'w', 'ne', 'nw', 'se', 'sw'] as const
type ResizeDir = typeof RESIZE_DIRS[number]

const SNAP_THRESHOLD = 1

const paperRef = ref<HTMLElement | null>(null)
const scale = computed(() => props.zoom / 100)
const pxPerMm = computed(() => 3.75 * scale.value)

const paperStyle = computed(() => ({
  width: `${props.paperWidth * pxPerMm.value}px`,
  height: `${props.paperHeight * pxPerMm.value}px`,
  backgroundSize: props.showGrid
    ? `${props.gridSize * pxPerMm.value}px ${props.gridSize * pxPerMm.value}px`
    : undefined,
}))

/** 纸张外留一圈空白，避免阴影和手柄被裁掉 */
const paperHolderStyle = computed(() => ({
  padding: '12px',
}))

/** 条码示意条纹（仅画布占位，真实码图由后端生成） */
const barcodeBars = computed(() => {
  const bars: Array<{ x: number; w: number }> = []
  for (let i = 0; i < 34; i++) {
    bars.push({ x: i * 3, w: i % 3 === 0 ? 2 : 1 })
  }
  return bars
})

function componentStyle(comp: LabelComponent) {
  const p = pxPerMm.value
  const style: Record<string, any> = {
    left: `${comp.x * p}px`,
    top: `${comp.y * p}px`,
    width: `${Math.max(0, comp.w) * p}px`,
    height: `${Math.max(0, comp.h) * p}px`,
    fontSize: `${(comp.fontSize || 10) * scale.value}px`,
    fontWeight: comp.fontWeight || 'normal',
    textAlign: comp.textAlign || 'left',
    color: comp.color || '#1f2937',
    fontFamily: comp.fontFamily || undefined,
    backgroundColor: comp.backgroundColor || undefined,
  }
  if (comp.type === 'rect' || comp.border) {
    style.border = `${(comp.borderWidth || 1) * scale.value}px solid ${comp.borderColor || '#333333'}`
    style.padding = `${(comp.padding || 1) * scale.value}px`
  }
  if (comp.type === 'line') {
    style.border = 'none'
    style.padding = '0'
    style.backgroundColor = 'transparent'
  }
  return style
}

/** 字段占位显示；不能直接写在模板插值里，避免 `}}` 提前结束表达式 */
function fieldPlaceholder(field?: string) {
  // 设计器里显示中文名；绑定字段仍是 field
  return field ? `[${printFieldLabel(field)}]` : '字段名'
}

function justifyContent(comp: LabelComponent) {
  if (comp.textAlign === 'center') return 'center'
  if (comp.textAlign === 'right') return 'flex-end'
  return 'flex-start'
}

// ── 选中 ────────────────────────────────────────────────

function setSelected(list: number[]) {
  const unique = Array.from(new Set(list)).filter((i) => i >= 0 && i < props.components.length)
  emit('update:selected', unique)
}

watch(() => props.components.length, (len) => {
  if (props.selected.some((i) => i >= len)) {
    setSelected(props.selected.filter((i) => i < len))
  }
})

// ── 拖动 ────────────────────────────────────────────────

interface DragState {
  mouseX: number
  mouseY: number
  primary: number
  positions: Map<number, { x: number; y: number }>
}

let dragState: DragState | null = null
let resizeState: {
  idx: number
  dir: ResizeDir
  mouseX: number
  mouseY: number
  x: number
  y: number
  w: number
  h: number
} | null = null

const snapLines = ref<Array<{ dir: 'v' | 'h'; pos: number }>>([])

function onComponentMouseDown(event: MouseEvent, idx: number) {
  if (event.button !== 0) return
  event.preventDefault()
  const comp = props.components[idx]
  if (!comp) return

  const additive = event.shiftKey || event.ctrlKey || event.metaKey
  let next = props.selected.slice()

  if (additive) {
    if (next.includes(idx)) {
      setSelected(next.filter((i) => i !== idx))
      return
    }
    next.push(idx)
  } else if (!next.includes(idx)) {
    next = [idx]
  }

  // 组合内的组件：点击任一成员选中整组
  if (!additive && comp.groupId) {
    next = props.components
      .map((item, i) => (item.groupId === comp.groupId ? i : -1))
      .filter((i) => i >= 0)
  }

  setSelected(next)
  emit('snapshot')

  dragState = {
    mouseX: event.clientX,
    mouseY: event.clientY,
    primary: idx,
    positions: new Map(next.map((i) => [i, { x: props.components[i].x, y: props.components[i].y }])),
  }
  document.addEventListener('mousemove', onDragMove)
  document.addEventListener('mouseup', onDragEnd)
}

function onDragMove(event: MouseEvent) {
  if (!dragState) return
  const p = pxPerMm.value
  const primary = props.components[dragState.primary]
  const primaryStart = dragState.positions.get(dragState.primary)
  if (!primary || !primaryStart) return

  let dx = (event.clientX - dragState.mouseX) / p
  let dy = (event.clientY - dragState.mouseY) / p

  const snapped = computeMoveSnap(
    dragState.primary,
    primaryStart.x + dx,
    primaryStart.y + dy,
  )
  dx = snapped.x - primaryStart.x
  dy = snapped.y - primaryStart.y
  snapLines.value = snapped.lines

  for (const [idx, start] of dragState.positions) {
    const comp = props.components[idx]
    if (!comp) continue
    comp.x = clamp(start.x + dx, 0, Math.max(0, props.paperWidth - comp.w))
    comp.y = clamp(start.y + dy, 0, Math.max(0, props.paperHeight - comp.h))
  }
}

function onDragEnd() {
  dragState = null
  snapLines.value = []
  document.removeEventListener('mousemove', onDragMove)
  document.removeEventListener('mouseup', onDragEnd)
}

/** 拖动吸附：先对组件边/中线、辅助线、纸张边/中线，再退化为网格 */
function computeMoveSnap(excludeIdx: number, x: number, y: number) {
  const comp = props.components[excludeIdx]
  const w = comp?.w || 0
  const h = comp?.h || 0
  const targets = collectTargets(excludeIdx)

  const vCandidates = [x, x + w / 2, x + w]
  const hCandidates = [y, y + h / 2, y + h]

  const vSnap = nearestSnap(vCandidates, targets.v)
  const hSnap = nearestSnap(hCandidates, targets.h)

  let nextX = vSnap ? x + vSnap.delta : x
  let nextY = hSnap ? y + hSnap.delta : y
  const lines: Array<{ dir: 'v' | 'h'; pos: number }> = []

  if (vSnap) {
    lines.push({ dir: 'v', pos: vSnap.target })
  } else if (props.snapToGrid && props.gridSize > 0) {
    nextX = Math.round(x / props.gridSize) * props.gridSize
  }

  if (hSnap) {
    lines.push({ dir: 'h', pos: hSnap.target })
  } else if (props.snapToGrid && props.gridSize > 0) {
    nextY = Math.round(y / props.gridSize) * props.gridSize
  }

  return { x: nextX, y: nextY, lines }
}

function collectTargets(excludeIdx: number) {
  const v: number[] = [0, props.paperWidth / 2, props.paperWidth]
  const h: number[] = [0, props.paperHeight / 2, props.paperHeight]
  v.push(...(props.guides.v || []))
  h.push(...(props.guides.h || []))
  props.components.forEach((comp, i) => {
    if (i === excludeIdx) return
    v.push(comp.x, comp.x + comp.w / 2, comp.x + comp.w)
    h.push(comp.y, comp.y + comp.h / 2, comp.y + comp.h)
  })
  return { v, h }
}

function nearestSnap(candidates: number[], targets: number[]) {
  let best: { delta: number; target: number } | null = null
  for (const candidate of candidates) {
    for (const target of targets) {
      const delta = target - candidate
      if (Math.abs(delta) <= SNAP_THRESHOLD && (!best || Math.abs(delta) < Math.abs(best.delta))) {
        best = { delta, target }
      }
    }
  }
  return best
}

// ── 缩放（改尺寸） ──────────────────────────────────────

function startResize(event: MouseEvent, dir: ResizeDir, idx: number) {
  const comp = props.components[idx]
  if (!comp) return
  emit('snapshot')
  resizeState = {
    idx,
    dir,
    mouseX: event.clientX,
    mouseY: event.clientY,
    x: comp.x,
    y: comp.y,
    w: comp.w,
    h: comp.h,
  }
  document.addEventListener('mousemove', onResizeMove)
  document.addEventListener('mouseup', onResizeEnd)
}

function onResizeMove(event: MouseEvent) {
  if (!resizeState) return
  const comp = props.components[resizeState.idx]
  if (!comp) return
  const p = pxPerMm.value
  const dx = (event.clientX - resizeState.mouseX) / p
  const dy = (event.clientY - resizeState.mouseY) / p
  const targets = collectTargets(resizeState.idx)
  const lines: Array<{ dir: 'v' | 'h'; pos: number }> = []

  let x = resizeState.x
  let y = resizeState.y
  let w = resizeState.w
  let h = resizeState.h

  if (resizeState.dir.includes('e')) {
    w = resizeState.w + dx
    const right = x + w
    const snap = nearestSnap([right], targets.v)
    if (snap) {
      w += snap.delta
      lines.push({ dir: 'v', pos: snap.target })
    } else if (props.snapToGrid && props.gridSize > 0) {
      w = Math.round(w / props.gridSize) * props.gridSize
    }
  }
  if (resizeState.dir.includes('s')) {
    h = resizeState.h + dy
    const bottom = y + h
    const snap = nearestSnap([bottom], targets.h)
    if (snap) {
      h += snap.delta
      lines.push({ dir: 'h', pos: snap.target })
    } else if (props.snapToGrid && props.gridSize > 0) {
      h = Math.round(h / props.gridSize) * props.gridSize
    }
  }
  if (resizeState.dir.includes('w')) {
    x = resizeState.x + dx
    const snap = nearestSnap([x], targets.v)
    if (snap) {
      x += snap.delta
      w -= snap.delta
      lines.push({ dir: 'v', pos: snap.target })
    }
    w = resizeState.x + resizeState.w - x
  }
  if (resizeState.dir.includes('n')) {
    y = resizeState.y + dy
    const snap = nearestSnap([y], targets.h)
    if (snap) {
      y += snap.delta
      h -= snap.delta
      lines.push({ dir: 'h', pos: snap.target })
    }
    h = resizeState.y + resizeState.h - y
  }

  comp.x = clamp(x, 0, props.paperWidth - 1)
  comp.y = clamp(y, 0, props.paperHeight - 1)
  comp.w = Math.max(1, Math.min(w, props.paperWidth - comp.x))
  comp.h = Math.max(0.2, Math.min(h, props.paperHeight - comp.y))
  snapLines.value = lines
}

function onResizeEnd() {
  resizeState = null
  snapLines.value = []
  document.removeEventListener('mousemove', onResizeMove)
  document.removeEventListener('mouseup', onResizeEnd)
}

// ── 框选 ────────────────────────────────────────────────

const marquee = ref<{ x1: number; y1: number; x2: number; y2: number } | null>(null)
let marqueeStart: { x: number; y: number } | null = null
let marqueeBase: number[] = []

const marqueeStyle = computed(() => {
  const m = marquee.value
  if (!m) return {}
  const p = pxPerMm.value
  return {
    left: `${Math.min(m.x1, m.x2) * p}px`,
    top: `${Math.min(m.y1, m.y2) * p}px`,
    width: `${Math.abs(m.x2 - m.x1) * p}px`,
    height: `${Math.abs(m.y2 - m.y1) * p}px`,
  }
})

function onPaperMouseDown(event: MouseEvent) {
  if (event.button !== 0) return
  const point = eventToMm(event)
  if (!point) return
  marqueeStart = point
  marqueeBase = (event.shiftKey || event.ctrlKey || event.metaKey) ? props.selected.slice() : []
  marquee.value = { x1: point.x, y1: point.y, x2: point.x, y2: point.y }
  document.addEventListener('mousemove', onMarqueeMove)
  document.addEventListener('mouseup', onMarqueeEnd)
}

function onMarqueeMove(event: MouseEvent) {
  if (!marquee.value || !marqueeStart) return
  const point = eventToMm(event)
  if (!point) return
  marquee.value.x2 = point.x
  marquee.value.y2 = point.y

  const left = Math.min(marquee.value.x1, marquee.value.x2)
  const right = Math.max(marquee.value.x1, marquee.value.x2)
  const top = Math.min(marquee.value.y1, marquee.value.y2)
  const bottom = Math.max(marquee.value.y1, marquee.value.y2)
  const hit = props.components
    .map((comp, i) => {
      const overlap = comp.x < right && comp.x + comp.w > left && comp.y < bottom && comp.y + comp.h > top
      return overlap ? i : -1
    })
    .filter((i) => i >= 0)
  setSelected([...marqueeBase, ...hit])
}

function onMarqueeEnd() {
  if (marquee.value && marqueeStart) {
    const moved = Math.abs(marquee.value.x2 - marquee.value.x1) > 0.5
      || Math.abs(marquee.value.y2 - marquee.value.y1) > 0.5
    if (!moved && !marqueeBase.length) setSelected([])
  }
  marquee.value = null
  marqueeStart = null
  document.removeEventListener('mousemove', onMarqueeMove)
  document.removeEventListener('mouseup', onMarqueeEnd)
}

function eventToMm(event: MouseEvent) {
  const el = paperRef.value
  if (!el) return null
  const rect = el.getBoundingClientRect()
  return {
    x: (event.clientX - rect.left) / pxPerMm.value,
    y: (event.clientY - rect.top) / pxPerMm.value,
  }
}

// ── 辅助线 ──────────────────────────────────────────────

let guideDrag: { dir: 'v' | 'h'; index: number; value: number } | null = null

function addGuide(dir: 'v' | 'h') {
  const pos = dir === 'v' ? props.paperWidth / 2 : props.paperHeight / 2
  addGuideAt(dir, pos)
}

function addGuideAt(dir: 'v' | 'h', position: number) {
  const pos = clamp(Math.round(position * 10) / 10, 0, dir === 'v' ? props.paperWidth : props.paperHeight)
  const next: LabelGuides = {
    h: [...(props.guides.h || [])],
    v: [...(props.guides.v || [])],
  }
  if (dir === 'v') next.v.push(pos)
  else next.h.push(pos)
  emit('snapshot')
  emit('update:guides', next)
}

function removeGuide(dir: 'v' | 'h', index: number) {
  const next: LabelGuides = {
    h: [...(props.guides.h || [])],
    v: [...(props.guides.v || [])],
  }
  if (dir === 'v') next.v.splice(index, 1)
  else next.h.splice(index, 1)
  emit('snapshot')
  emit('update:guides', next)
}

function clearGuides() {
  emit('snapshot')
  emit('update:guides', { h: [], v: [] })
}

function startGuideDrag(event: MouseEvent, dir: 'v' | 'h', index: number) {
  emit('snapshot')
  guideDrag = {
    dir,
    index,
    value: dir === 'v' ? props.guides.v[index] : props.guides.h[index],
  }
  document.addEventListener('mousemove', onGuideMove)
  document.addEventListener('mouseup', onGuideEnd)
}

function onGuideMove(event: MouseEvent) {
  if (!guideDrag) return
  const point = eventToMm(event)
  if (!point) return
  const value = guideDrag.dir === 'v' ? point.x : point.y
  guideDrag.value = value
  const next: LabelGuides = {
    h: [...(props.guides.h || [])],
    v: [...(props.guides.v || [])],
  }
  if (guideDrag.dir === 'v') next.v[guideDrag.index] = Math.round(value * 10) / 10
  else next.h[guideDrag.index] = Math.round(value * 10) / 10
  emit('update:guides', next)
}

function onGuideEnd() {
  if (guideDrag) {
    const limit = guideDrag.dir === 'v' ? props.paperWidth : props.paperHeight
    if (guideDrag.value < -1 || guideDrag.value > limit + 1) {
      removeGuide(guideDrag.dir, guideDrag.index)
    }
  }
  guideDrag = null
  document.removeEventListener('mousemove', onGuideMove)
  document.removeEventListener('mouseup', onGuideEnd)
}

// ── 对齐 / 等距 / 组合 / 层级 ───────────────────────────

function selectedComps() {
  return props.selected.map((i) => props.components[i]).filter(Boolean)
}

/** 单选时以纸张为参照，多选时以选区包围盒为参照 */
function referenceBounds() {
  const list = selectedComps()
  if (props.selected.length <= 1) {
    return { left: 0, right: props.paperWidth, top: 0, bottom: props.paperHeight }
  }
  const left = Math.min(...list.map((c) => c.x))
  const right = Math.max(...list.map((c) => c.x + c.w))
  const top = Math.min(...list.map((c) => c.y))
  const bottom = Math.max(...list.map((c) => c.y + c.h))
  return { left, right, top, bottom }
}

function align(mode: 'left' | 'right' | 'hcenter' | 'top' | 'bottom' | 'vcenter') {
  if (!props.selected.length) return
  const ref = referenceBounds()
  emit('snapshot')
  for (const comp of selectedComps()) {
    switch (mode) {
      case 'left':
        comp.x = ref.left
        break
      case 'right':
        comp.x = ref.right - comp.w
        break
      case 'hcenter':
        comp.x = (ref.left + ref.right) / 2 - comp.w / 2
        break
      case 'top':
        comp.y = ref.top
        break
      case 'bottom':
        comp.y = ref.bottom - comp.h
        break
      case 'vcenter':
        comp.y = (ref.top + ref.bottom) / 2 - comp.h / 2
        break
      default:
        break
    }
    comp.x = Math.round(comp.x * 10) / 10
    comp.y = Math.round(comp.y * 10) / 10
  }
}

/** 等间距：保持首尾不动，中间组件均匀分布（按间隙均分） */
function distribute(dir: 'h' | 'v') {
  const list = selectedComps()
  if (list.length < 3) return
  emit('snapshot')
  if (dir === 'h') {
    const sorted = [...list].sort((a, b) => a.x - b.x)
    const first = sorted[0]
    const last = sorted[sorted.length - 1]
    const span = (last.x + last.w) - first.x
    const used = sorted.reduce((sum, c) => sum + c.w, 0)
    const gap = (span - used) / (sorted.length - 1)
    let cursor = first.x + first.w + gap
    for (let i = 1; i < sorted.length - 1; i++) {
      sorted[i].x = Math.round(cursor * 10) / 10
      cursor += sorted[i].w + gap
    }
  } else {
    const sorted = [...list].sort((a, b) => a.y - b.y)
    const first = sorted[0]
    const last = sorted[sorted.length - 1]
    const span = (last.y + last.h) - first.y
    const used = sorted.reduce((sum, c) => sum + c.h, 0)
    const gap = (span - used) / (sorted.length - 1)
    let cursor = first.y + first.h + gap
    for (let i = 1; i < sorted.length - 1; i++) {
      sorted[i].y = Math.round(cursor * 10) / 10
      cursor += sorted[i].h + gap
    }
  }
}

function groupSelected() {
  if (props.selected.length < 2) return
  emit('snapshot')
  const groupId = `g${Date.now()}${Math.floor(Math.random() * 1000)}`
  for (const i of props.selected) {
    props.components[i].groupId = groupId
  }
}

function ungroupSelected() {
  if (!props.selected.length) return
  emit('snapshot')
  for (const i of props.selected) {
    delete props.components[i].groupId
  }
}

/** 层级调整：选中对象整体前移/后移/置顶/置底 */
function changeLayer(mode: 'front' | 'back' | 'forward' | 'backward') {
  if (!props.selected.length) return
  emit('snapshot')
  const selectedSet = new Set(props.selected)
  const picked = props.selected.map((i) => props.components[i])

  if (mode === 'front' || mode === 'back') {
    const rest = props.components.filter((_, i) => !selectedSet.has(i))
    const next = mode === 'front' ? [...rest, ...picked] : [...picked, ...rest]
    props.components.splice(0, props.components.length, ...next)
  } else {
    const step = mode === 'forward' ? 1 : -1
    const order = props.selected.slice().sort((a, b) => (mode === 'forward' ? b - a : a - b))
    for (const idx of order) {
      const target = idx + step
      if (target < 0 || target >= props.components.length) continue
      if (selectedSet.has(target)) continue
      const tmp = props.components[target]
      props.components[target] = props.components[idx]
      props.components[idx] = tmp
    }
  }

  // 重排后按对象重新定位选中下标
  const nextSelected = picked
    .map((comp) => props.components.indexOf(comp))
    .filter((i) => i >= 0)
  setSelected(nextSelected)
}

// ── 拖入新组件 ──────────────────────────────────────────

function onDrop(event: DragEvent) {
  event.preventDefault()
  const type = event.dataTransfer?.getData('text/plain')
  if (!type) return
  const point = eventToMm(event)
  if (!point) return
  emit('drop-component', {
    type,
    x: clamp(Math.round(point.x * 10) / 10, 0, props.paperWidth),
    y: clamp(Math.round(point.y * 10) / 10, 0, props.paperHeight),
  })
}

// ── 工具 ────────────────────────────────────────────────

function clamp(value: number, min: number, max: number) {
  return Math.min(Math.max(value, min), Math.max(min, max))
}

onUnmounted(() => {
  document.removeEventListener('mousemove', onDragMove)
  document.removeEventListener('mouseup', onDragEnd)
  document.removeEventListener('mousemove', onResizeMove)
  document.removeEventListener('mouseup', onResizeEnd)
  document.removeEventListener('mousemove', onMarqueeMove)
  document.removeEventListener('mouseup', onMarqueeEnd)
  document.removeEventListener('mousemove', onGuideMove)
  document.removeEventListener('mouseup', onGuideEnd)
})
</script>

<style scoped>
.label-canvas-root {
  width: 100%;
  height: 100%;
  display: flex;
  flex-direction: column;
  min-height: 0;
}

.label-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  padding: 6px 10px;
  background: var(--surface, #fff);
  border: 1px solid var(--border-subtle, #e2e8f0);
  border-radius: 4px;
  margin-bottom: 8px;
}
.sel-count {
  font-size: 12px;
  color: var(--text-2, #475569);
  white-space: nowrap;
}
.snap-box {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin-left: auto;
}
.snap-label {
  font-size: 12px;
  color: var(--text-3, #64748b);
}

.ruler-scroll {
  flex: 1;
  overflow: auto;
  min-height: 0;
  padding-bottom: 24px;
}
.ruler-grid {
  display: grid;
  grid-template-columns: 20px auto;
  grid-template-rows: 20px auto;
  width: max-content;
}
.ruler-corner {
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 8px;
  color: #94a3b8;
  background: var(--surface-sunken, #f5f7fb);
  border: 1px solid var(--border-subtle, #e2e8f0);
}
.paper-holder {
  background: #e8e8e8;
}

.label-paper {
  position: relative;
  background: #fff;
  box-shadow: 0 2px 10px rgba(0, 0, 0, 0.18);
  overflow: hidden;
  cursor: default;
  user-select: none;
}
.label-paper.show-grid {
  background-image:
    linear-gradient(rgba(0, 0, 0, 0.07) 1px, transparent 1px),
    linear-gradient(90deg, rgba(0, 0, 0, 0.07) 1px, transparent 1px);
}

.empty-hint {
  position: absolute;
  top: 50%;
  left: 50%;
  transform: translate(-50%, -50%);
  color: #94a3b8;
  font-size: 12px;
  pointer-events: none;
  white-space: nowrap;
}

.label-component {
  position: absolute;
  box-sizing: border-box;
  overflow: hidden;
  cursor: move;
}
.label-component:hover {
  outline: 1px dashed var(--brand-500, #2f6bff);
  outline-offset: 1px;
}
.label-component.selected {
  outline: 2px solid var(--brand-500, #2f6bff);
  outline-offset: 1px;
  background: rgba(47, 107, 255, 0.04);
}

.comp-inner {
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.field-text {
  color: #2563eb;
  font-style: italic;
}
.barcode-box {
  position: relative;
  flex-direction: column;
  justify-content: center;
}
.barcode-box svg {
  display: block;
  height: 75%;
}
.code-caption {
  font-size: 9px;
  line-height: 1;
  color: #475569;
  max-width: 100%;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.qrcode-box {
  flex-direction: column;
  justify-content: center;
}
.qr-grid {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  grid-template-rows: repeat(4, 1fr);
  gap: 1px;
  width: 60%;
  aspect-ratio: 1;
  background: #fff;
  border: 1px solid #333;
}
.qr-grid span {
  background: #fff;
}
.qr-grid span.on {
  background: #222;
}
.image-box {
  justify-content: center;
  color: #94a3b8;
  font-size: 10px;
}
.image-box img {
  max-width: 100%;
  max-height: 100%;
  object-fit: contain;
}
.line-box {
  width: 100%;
  border-top-style: solid;
}
.rect-box {
  width: 100%;
  height: 100%;
}

.resize-handle {
  position: absolute;
  width: 7px;
  height: 7px;
  background: #fff;
  border: 1px solid var(--brand-500, #2f6bff);
  box-sizing: border-box;
  z-index: 5;
}
.dir-n { top: -4px; left: calc(50% - 3.5px); cursor: ns-resize; }
.dir-s { bottom: -4px; left: calc(50% - 3.5px); cursor: ns-resize; }
.dir-e { right: -4px; top: calc(50% - 3.5px); cursor: ew-resize; }
.dir-w { left: -4px; top: calc(50% - 3.5px); cursor: ew-resize; }
.dir-ne { top: -4px; right: -4px; cursor: nesw-resize; }
.dir-nw { top: -4px; left: -4px; cursor: nwse-resize; }
.dir-se { bottom: -4px; right: -4px; cursor: nwse-resize; }
.dir-sw { bottom: -4px; left: -4px; cursor: nesw-resize; }

.guide-line {
  position: absolute;
  z-index: 8;
}
.guide-line.vertical {
  top: 0;
  bottom: 0;
  width: 1px;
  background: #22c55e;
  cursor: ew-resize;
}
.guide-line.horizontal {
  left: 0;
  right: 0;
  height: 1px;
  background: #22c55e;
  cursor: ns-resize;
}
.guide-line::after {
  content: '';
  position: absolute;
}
.guide-line.vertical::after {
  top: 0;
  left: -3px;
  width: 7px;
  height: 100%;
}
.guide-line.horizontal::after {
  left: 0;
  top: -3px;
  height: 7px;
  width: 100%;
}

.snap-line {
  position: absolute;
  z-index: 9;
  pointer-events: none;
  background: #ff4d4f;
}
.snap-line.v {
  top: 0;
  bottom: 0;
  width: 1px;
}
.snap-line.h {
  left: 0;
  right: 0;
  height: 1px;
}

.marquee {
  position: absolute;
  border: 1px dashed var(--brand-500, #2f6bff);
  background: rgba(47, 107, 255, 0.08);
  pointer-events: none;
  z-index: 10;
}
</style>
