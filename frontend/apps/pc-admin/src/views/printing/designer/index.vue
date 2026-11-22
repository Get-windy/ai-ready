<template>
  <ErrorBoundary>
    <div class="template-designer">
      <!-- 顶部工具栏 -->
      <div class="designer-toolbar">
        <div class="toolbar-left">
          <a-breadcrumb>
            <a-breadcrumb-item>
              <router-link to="/">
                首页
              </router-link>
            </a-breadcrumb-item>
            <a-breadcrumb-item>
              <router-link to="/printing/template">
                打印模板
              </router-link>
            </a-breadcrumb-item>
            <a-breadcrumb-item>{{ isEdit ? '编辑模板' : copySource ? '基于当前模板新建' : '新建模板' }}</a-breadcrumb-item>
          </a-breadcrumb>

          <a-tag
            v-if="copySource"
            color="blue"
          >
            已载入当前模板，保存将另存为新模板
          </a-tag>
          <a-tag
            v-if="hasUnsavedChanges"
            color="orange"
          >
            未保存
          </a-tag>

          <!-- 当前单据的模板切换：选中即进入该模板的编辑态 -->
          <div class="template-switcher">
            <span class="mode-label">模板：</span>
            <a-select
              :value="templateSelectValue"
              :loading="templatesLoading"
              :options="templateOptions"
              :placeholder="copySource ? '基于当前模板新建' : '选择模板'"
              show-search
              option-filter-prop="label"
              style="width: 250px"
              @change="onTemplateSwitch"
            />
          </div>

          <!-- 场景：新建时可选；已有模板只读。布局切换对所有整页模板开放（标签画布除外） -->
          <div class="mode-switch">
            <template v-if="!isEdit">
              <span class="mode-label">场景：</span>
              <a-select
                v-model:value="scene"
                size="small"
                style="width: 132px"
                :options="sceneOptions"
                @change="onSceneChange"
              />
            </template>
            <template v-else>
              <span class="mode-label">场景：</span>
              <a-tag>{{ sceneLabel }}</a-tag>
            </template>
            <template v-if="isLabelMode">
              <a-tag color="green">
                标签画布
              </a-tag>
            </template>
            <template v-else>
              <span class="mode-label">布局：</span>
              <a-radio-group
                v-model:value="designerMode"
                size="small"
                button-style="solid"
                @change="onModeChange"
              >
                <a-radio-button value="free">
                  自由布局
                </a-radio-button>
                <a-radio-button value="section">
                  分区模板（自动分页）
                </a-radio-button>
              </a-radio-group>
            </template>
          </div>
        </div>
        <div class="toolbar-center">
          <a-space>
            <a-button-group>
              <a-button
                :type="zoomLevel === 100 ? 'primary' : 'default'"
                @click="setZoom(100)"
              >
                100%
              </a-button>
              <a-button
                :type="zoomLevel === 75 ? 'primary' : 'default'"
                @click="setZoom(75)"
              >
                75%
              </a-button>
              <a-button
                :type="zoomLevel === 50 ? 'primary' : 'default'"
                @click="setZoom(50)"
              >
                50%
              </a-button>
            </a-button-group>
            <template v-if="isLabelMode">
              <a-divider type="vertical" />
              <a-select
                :value="labelPresetValue"
                size="small"
                style="width: 130px"
                :options="labelPresetOptions"
                @change="applyLabelPreset"
              />
            </template>
            <a-divider type="vertical" />
            <a-tooltip title="撤销">
              <a-button
                :disabled="undoStack.length === 0"
                @click="undo"
              >
                <template #icon>
                  <UndoOutlined />
                </template>
              </a-button>
            </a-tooltip>
            <a-tooltip title="重做">
              <a-button
                :disabled="redoStack.length === 0"
                @click="redo"
              >
                <template #icon>
                  <RedoOutlined />
                </template>
              </a-button>
            </a-tooltip>
            <a-divider type="vertical" />
            <a-tooltip title="显示网格">
              <a-button
                :type="showGrid ? 'primary' : 'default'"
                @click="showGrid = !showGrid"
              >
                <template #icon>
                  <AppstoreOutlined />
                </template>
              </a-button>
            </a-tooltip>
            <a-tooltip title="拖动/缩放时吸附到 5mm 网格">
              <a-button
                :type="snapToGrid ? 'primary' : 'default'"
                @click="snapToGrid = !snapToGrid"
              >
                吸附
              </a-button>
            </a-tooltip>
          </a-space>
        </div>
        <div class="toolbar-right">
          <a-space>
            <a-button
              v-permission="'print:template:list'"
              @click="openVersions"
            >
              版本
            </a-button>
            <a-button @click="openPreflight">
              检查
            </a-button>
            <a-button
              v-permission="'print:format:view'"
              @click="handlePreview"
            >
              <template #icon>
                <EyeOutlined />
              </template>
              预览
            </a-button>
            <a-button
              v-permission="'print:template:update'"
              @click="handleSaveDraft"
            >
              保存
            </a-button>
            <a-button
              v-permission="'print:template:create'"
              @click="handleSaveAs"
            >
              另存为
            </a-button>
            <a-button
              v-permission="'print:template:publish'"
              type="primary"
              @click="handlePublish"
            >
              发布
            </a-button>
          </a-space>
        </div>
      </div>

      <a-alert
        v-if="templateLoadError"
        type="error"
        show-icon
        banner
        class="designer-load-error"
        :message="templateLoadError"
      />

      <a-alert
        v-if="isEdit && templateId && currentTemplateStatus === 'PUBLISHED'"
        type="warning"
        show-icon
        banner
        message="该模板已发布：后端禁止直接修改，避免影响线上打印。"
        description="需要修改请先下线；下线后模板变为草稿，改完再重新发布。"
      >
        <template #action>
          <a-button
            size="small"
            type="primary"
            @click="disableCurrentTemplate"
          >
            下线并编辑
          </a-button>
        </template>
      </a-alert>

      <div class="designer-body">
        <!-- 左侧：组件面板 -->
        <div class="component-panel">
          <!-- 自由布局：拖拽组件 + 组件图层 -->
          <template v-if="!isSectionMode">
            <div class="panel-header">
              组件
            </div>
            <div class="panel-body">
              <div
                v-for="comp in activeComponentTypes"
                :key="comp.type"
                class="component-item"
                draggable="true"
                @dragstart="onDragStart($event, comp)"
              >
                <component
                  :is="comp.icon"
                  class="comp-icon"
                />
                <span class="comp-label">{{ comp.label }}</span>
              </div>
            </div>
            <a-divider />
            <div class="panel-header">
              模板列表
            </div>
            <div class="panel-body">
              <a-select
                v-model:value="activeLayerIndex"
                style="width: 100%"
                @change="onLayerSelect"
              >
                <a-select-option
                  v-for="(comp, idx) in templateJson.components"
                  :key="idx"
                  :value="idx"
                >
                  {{ comp.type }} #{{ idx + 1 }}
                  <template v-if="comp.field">
                    - {{ comp.label || printFieldLabel(comp.field) }}
                  </template>
                </a-select-option>
              </a-select>
              <a-button
                type="link"
                danger
                size="small"
                style="margin-top: 8px; width: 100%"
                :disabled="!hasSelection"
                @click="deleteCurrentSelection"
              >
                <template #icon>
                  <DeleteOutlined />
                </template>
                删除选中组件
              </a-button>
            </div>
          </template>

          <!-- 分区模板：按区列出条目 -->
          <template v-else>
            <div class="panel-header">
              分区结构
            </div>
            <div class="panel-body">
              <div class="panel-tip">
                内容按区从上到下排版：明细超过每页行数自动分页，表头可每页重印，末页自动出合计。
              </div>
              <div class="section-summary">
                <div
                  v-for="block in sectionBlocks"
                  :key="block.key"
                  class="section-summary-item"
                >
                  <span class="section-summary-title">{{ block.title }}</span>
                  <span class="section-summary-count">{{ blockCount(block.key) }}</span>
                </div>
              </div>
              <a-button
                block
                size="small"
                style="margin-top: 8px"
                @click="fieldPickerOpen = true"
              >
                字段勾选（显示到打印区）
              </a-button>
              <a-button
                block
                size="small"
                type="dashed"
                style="margin-top: 6px"
                @click="addSectionEntry"
              >
                ＋ 添加条目到当前区
              </a-button>
              <a-button
                block
                size="small"
                type="dashed"
                style="margin-top: 6px"
                @click="addItemColumn"
              >
                ＋ 添加明细列
              </a-button>
              <a-button
                block
                size="small"
                type="dashed"
                style="margin-top: 6px"
                @click="addFunctionColumn"
              >
                ＋ 添加函数列
              </a-button>
              <a-button
                block
                size="small"
                style="margin-top: 6px"
                @click="structureDrawerOpen = true"
              >
                <template #icon>
                  <UnorderedListOutlined />
                </template>
                结构编辑（表单）
              </a-button>
            </div>
            <a-divider />
            <div class="panel-header">
              条目
            </div>
            <div class="panel-body">
              <a-select
                :value="entrySelectValue"
                style="width: 100%"
                placeholder="选择要编辑的条目"
                @change="onSectionLayerSelect"
              >
                <a-select-opt-group
                  v-for="group in sectionLayerGroups"
                  :key="group.key"
                  :label="group.label"
                >
                  <a-select-option
                    v-for="opt in group.options"
                    :key="opt.value"
                    :value="opt.value"
                  >
                    {{ opt.label }}
                  </a-select-option>
                </a-select-opt-group>
              </a-select>
              <a-button
                type="link"
                danger
                size="small"
                style="margin-top: 8px; width: 100%"
                :disabled="!selectedEntry"
                @click="deleteSelectedEntry"
              >
                <template #icon>
                  <DeleteOutlined />
                </template>
                删除选中条目
              </a-button>
            </div>
          </template>
        </div>

        <!-- 中间：画布 -->
        <div
          ref="canvasAreaRef"
          class="canvas-area"
          :class="{ 'label-area': isLabelMode }"
        >
          <!-- 分区模板：按真实纸张所见即所得，直接点选、拖动列宽 -->
          <div
            v-if="isSectionMode"
            class="designer-canvas section-canvas"
          >
            <div class="paper-size-label">
              {{ paperLabel }}
            </div>
            <SectionCanvas
              v-if="templateJson.sections"
              :sections="templateJson.sections"
              :paper-width="paperMm().width"
              :paper-height="paperMm().height"
              :margin="currentMargin"
              :scale="zoomLevel / 100"
              :sample-data="canvasSampleData"
              :selected="selectedEntry"
              @select="onEntrySelect"
              @change="onPropChange"
              @field-drop="onCanvasFieldDrop"
            />
          </div>

          <!-- 标签画布：毫米固定尺寸 + 标尺 + 辅助线 + 多选吸附 -->
          <LabelCanvas
            v-else-if="isLabelMode"
            :components="labelComponents"
            :paper-width="numOr(templateJson.paperWidth, 100)"
            :paper-height="numOr(templateJson.paperHeight, 50)"
            :zoom="zoomLevel"
            :show-grid="showGrid"
            :grid-size="labelGridSize"
            :snap-to-grid="snapToGrid"
            :guides="labelGuides"
            :selected="selectedIndices"
            @snapshot="saveSnapshot"
            @update:selected="onLabelSelect"
            @update:guides="onGuidesChange"
            @update:snap-to-grid="snapToGrid = $event"
            @update:grid-size="onGridSizeChange"
            @drop-component="onLabelDrop"
          />

          <!-- 自由布局：绝对坐标画布 -->
          <div
            v-else
            class="designer-canvas"
            :class="{ 'show-grid': showGrid }"
            :style="canvasStyle"
            @dragover.prevent
            @drop="onDrop"
            @click="deselectAll"
          >
            <!-- 纸张尺寸指示 -->
            <div class="paper-size-label">
              {{ templateJson.paperSize }}
              <template v-if="templateJson.paperSize === 'CUSTOM'">
                {{ templateJson.paperWidth }}mm × {{ templateJson.paperHeight }}mm
              </template>
            </div>

            <!-- 组件渲染 -->
            <template
              v-for="(comp, idx) in templateJson.components"
              :key="idx"
            >
              <div
                v-if="comp.type === 'label'"
                class="designer-component"
                :class="{ selected: selectedIndex === idx }"
                :style="getComponentStyle(comp)"
                @mousedown.stop="(e: any) => onComponentMouseDown(idx, e)"
                @contextmenu.stop.prevent="(e: any) => onContextMenu(e, idx)"
              >
                <div class="comp-content label-content">
                  {{ comp.content || '标签' }}
                </div>
                <div
                  v-if="selectedIndex === idx"
                  class="resize-handle"
                  @mousedown.stop="startResize($event, idx)"
                />
              </div>

              <div
                v-else-if="comp.type === 'field'"
                class="designer-component"
                :class="{ selected: selectedIndex === idx }"
                :style="getComponentStyle(comp)"
                @mousedown.stop="(e: any) => onComponentMouseDown(idx, e)"
                @contextmenu.stop.prevent="(e: any) => onContextMenu(e, idx)"
              >
                <div class="comp-content field-content">
                  {{ printFieldCanvasText(comp.field, comp.label) }}
                </div>
                <div
                  v-if="selectedIndex === idx"
                  class="resize-handle"
                  @mousedown.stop="startResize($event, idx)"
                />
              </div>

              <div
                v-else-if="comp.type === 'table'"
                class="designer-component"
                :class="{ selected: selectedIndex === idx }"
                :style="getComponentStyle(comp)"
                @mousedown.stop="(e: any) => onComponentMouseDown(idx, e)"
                @contextmenu.stop.prevent="(e: any) => onContextMenu(e, idx)"
              >
                <div class="comp-content table-content">
                  <table style="width: 100%; height: 100%; border-collapse: collapse;">
                    <thead>
                      <tr>
                        <th
                          v-for="col in (comp.columns || [])"
                          :key="col.field"
                          :style="freeTableCellStyle(comp)"
                        >
                          {{ col.header }}
                        </th>
                      </tr>
                    </thead>
                  </table>
                </div>
                <div
                  v-if="selectedIndex === idx"
                  class="resize-handle"
                  @mousedown.stop="startResize($event, idx)"
                />
              </div>

              <div
                v-else-if="comp.type === 'barcode' || comp.type === 'qrcode'"
                class="designer-component"
                :class="{ selected: selectedIndex === idx }"
                :style="getComponentStyle(comp)"
                @mousedown.stop="(e: any) => onComponentMouseDown(idx, e)"
                @contextmenu.stop.prevent="(e: any) => onContextMenu(e, idx)"
              >
                <div class="comp-content barcode-content">
                  <svg
                    :width="comp.w"
                    :height="comp.h"
                    viewBox="0 0 100 40"
                  >
                    <rect
                      v-for="i in 20"
                      :key="i"
                      :x="i * 4"
                      y="0"
                      :width="i % 3 === 0 ? 4 : 2"
                      height="30"
                      fill="#333"
                    />
                    <text
                      x="50"
                      y="38"
                      text-anchor="middle"
                      font-size="8"
                      fill="#666"
                    >
                      {{ comp.type === 'barcode' ? '条码' : '二维码' }}
                    </text>
                  </svg>
                </div>
                <div
                  v-if="selectedIndex === idx"
                  class="resize-handle"
                  @mousedown.stop="startResize($event, idx)"
                />
              </div>

              <div
                v-else-if="comp.type === 'image'"
                class="designer-component"
                :class="{ selected: selectedIndex === idx }"
                :style="getComponentStyle(comp)"
                @mousedown.stop="(e: any) => onComponentMouseDown(idx, e)"
                @contextmenu.stop.prevent="(e: any) => onContextMenu(e, idx)"
              >
                <div class="comp-content image-content">
                  <img
                    v-if="comp.src"
                    :src="comp.src"
                    style="width: 100%; height: 100%; object-fit: contain;"
                    alt=""
                  >
                  <span v-else>图片占位</span>
                </div>
                <div
                  v-if="selectedIndex === idx"
                  class="resize-handle"
                  @mousedown.stop="startResize($event, idx)"
                />
              </div>

              <div
                v-else-if="comp.type === 'line'"
                class="designer-component"
                :class="{ selected: selectedIndex === idx }"
                :style="getComponentStyle(comp)"
                @mousedown.stop="(e: any) => onComponentMouseDown(idx, e)"
                @contextmenu.stop.prevent="(e: any) => onContextMenu(e, idx)"
              >
                <hr style="margin: 0; border-top: 1px solid #333;">
                <div
                  v-if="selectedIndex === idx"
                  class="resize-handle"
                  @mousedown.stop="startResize($event, idx)"
                />
              </div>
            </template>

            <!-- 空状态 -->
            <div
              v-if="templateJson.components.length === 0"
              class="empty-canvas-hint"
            >
              从左侧拖拽组件到此处，或点击画布后按 Ctrl+V 粘贴
            </div>
          </div>
        </div>

        <!-- 右侧：分区属性面板 -->
        <div
          v-if="isSectionMode && templateJson.sections && templateJson.margin"
          class="property-panel"
        >
          <div class="panel-header">
            分区属性
          </div>
          <div class="panel-body">
            <a-form
              :label-col="{ span: 9 }"
              :wrapper-col="{ span: 15 }"
              size="small"
            >
              <a-divider>纸张与页边距</a-divider>
              <a-form-item label="纸张">
                <a-select
                  v-model:value="templateJson.paperSize"
                  :options="paperSizeOptions"
                  @change="onPaperSizeChange"
                />
              </a-form-item>
              <template v-if="templateJson.paperSize === 'CUSTOM'">
                <a-form-item label="纸宽 (mm)">
                  <a-input-number
                    v-model:value="templateJson.paperWidth"
                    :min="50"
                    :max="1000"
                    style="width: 100%"
                    @change="onPropChange"
                  />
                </a-form-item>
                <a-form-item label="纸高 (mm)">
                  <a-input-number
                    v-model:value="templateJson.paperHeight"
                    :min="50"
                    :max="2000"
                    style="width: 100%"
                    @change="onPropChange"
                  />
                </a-form-item>
                <div class="preset-row">
                  <span class="preset-label">常用针式规格：</span>
                  <a-tag
                    v-for="preset in stitchingPresets"
                    :key="preset.label"
                    class="preset-tag"
                    @click="applyPaperPreset(preset)"
                  >
                    {{ preset.label }}
                  </a-tag>
                </div>
              </template>
              <a-form-item label="纸张不分页">
                <a-switch
                  v-model:checked="templateJson.noPaging"
                  size="small"
                  @change="onPropChange"
                />
              </a-form-item>
              <a-form-item label="套打偏移 X (mm)">
                <a-input-number
                  v-model:value="templateJson.offsetX"
                  :min="-50"
                  :max="50"
                  :step="0.5"
                  style="width: 100%"
                  @change="onPropChange"
                />
              </a-form-item>
              <a-form-item label="套打偏移 Y (mm)">
                <a-input-number
                  v-model:value="templateJson.offsetY"
                  :min="-50"
                  :max="50"
                  :step="0.5"
                  style="width: 100%"
                  @change="onPropChange"
                />
              </a-form-item>

              <a-divider>辅助背景图（套打底图）</a-divider>
              <a-form-item label="图片地址">
                <a-input
                  v-model:value="templateJson.backgroundImage"
                  placeholder="https://... 或 data:image/png;base64,..."
                  allow-clear
                  @change="onPropChange"
                />
              </a-form-item>
              <a-form-item label="不透明度">
                <a-input-number
                  v-model:value="templateJson.backgroundOpacity"
                  :min="0.05"
                  :max="1"
                  :step="0.05"
                  style="width: 100%"
                  @change="onPropChange"
                />
              </a-form-item>
              <a-form-item label="上边距 (mm)">
                <a-input-number
                  v-model:value="templateJson.margin.top"
                  :min="0"
                  :max="100"
                  style="width: 100%"
                  @change="onPropChange"
                />
              </a-form-item>
              <a-form-item label="下边距 (mm)">
                <a-input-number
                  v-model:value="templateJson.margin.bottom"
                  :min="0"
                  :max="100"
                  style="width: 100%"
                  @change="onPropChange"
                />
              </a-form-item>
              <a-form-item label="左边距 (mm)">
                <a-input-number
                  v-model:value="templateJson.margin.left"
                  :min="0"
                  :max="100"
                  style="width: 100%"
                  @change="onPropChange"
                />
              </a-form-item>
              <a-form-item label="右边距 (mm)">
                <a-input-number
                  v-model:value="templateJson.margin.right"
                  :min="0"
                  :max="100"
                  style="width: 100%"
                  @change="onPropChange"
                />
              </a-form-item>

              <a-divider>区段设置</a-divider>
              <a-form-item label="当前区段">
                <a-select
                  v-model:value="sectionEditKey"
                  :options="sectionBlockOptions"
                />
              </a-form-item>

              <!-- 页眉 / 页脚 -->
              <template v-if="sectionEditKey === 'pageHeader' || sectionEditKey === 'pageFooter'">
                <a-form-item label="每页打印">
                  <a-switch
                    v-model:checked="activeFlowSection.repeat"
                    @change="onPropChange"
                  />
                </a-form-item>
                <a-form-item
                  v-if="sectionEditKey === 'pageFooter'"
                  label="页脚吸底"
                >
                  <a-switch
                    :checked="activeFlowSection.position !== 'flow'"
                    @change="(v: any) => setFooterBottom(!!v)"
                  />
                </a-form-item>
                <a-form-item label="固定高度 (mm)">
                  <a-input-number
                    v-model:value="activeFlowSection.height"
                    :min="0"
                    :max="150"
                    placeholder="不填按内容"
                    style="width: 100%"
                    @change="onPropChange"
                  />
                </a-form-item>
                <div class="form-hint">
                  页脚吸底打开时，内容固定在纸张最底部（签字栏用）；关闭则紧跟在正文后面。
                </div>
              </template>

              <!-- 单据信息 / 合计 -->
              <template v-else-if="sectionEditKey === 'docHeader' || sectionEditKey === 'summary'">
                <a-form-item label="栅格列数">
                  <a-input-number
                    v-model:value="activeGridSection.columns"
                    :min="1"
                    :max="24"
                    style="width: 100%"
                    @change="onPropChange"
                  />
                </a-form-item>
                <a-form-item label="标签占列">
                  <a-input-number
                    v-model:value="activeGridSection.labelSpan"
                    :min="1"
                    :max="12"
                    style="width: 100%"
                    @change="onPropChange"
                  />
                </a-form-item>
                <a-form-item label="显示边框">
                  <a-switch
                    v-model:checked="activeGridSection.border"
                    @change="onPropChange"
                  />
                </a-form-item>
                <div class="form-hint">
                  条目的「占列数」合计不超过栅格列数时自动换行；标签占列控制「标签」单元格的宽度。
                </div>
              </template>

              <!-- 明细 -->
              <template v-else>
                <a-form-item label="明细字段">
                  <a-auto-complete
                    v-model:value="activeItemsSection.field"
                    :options="headFieldOptions"
                    :filter-option="filterFieldOption"
                    placeholder="一般为 items"
                    @change="onPropChange"
                  />
                </a-form-item>
                <a-form-item label="每页行数（固定）">
                  <a-input-number
                    v-model:value="activeItemsSection.rowsPerPage"
                    :min="0"
                    :max="200"
                    placeholder="如 8"
                    style="width: 100%"
                    @change="onPropChange"
                  />
                </a-form-item>
                <div class="form-hint">
                  例如填 8：每页固定 8 行，第 9 行自动换到下一页并重印列头；填 0 按纸张高度自动估算。
                  套打（纸上已印好格子）时请按格子数填固定值。
                </div>
                <a-form-item label="行高 (mm)">
                  <a-input-number
                    v-model:value="activeItemsSection.rowHeight"
                    :min="4"
                    :max="50"
                    style="width: 100%"
                    @change="onPropChange"
                  />
                </a-form-item>
                <div class="form-hint">
                  行高按毫米设置（如 8mm）；套打时按纸上格子高度填，避免多行累计偏移。
                </div>
                <a-form-item label="明细字号 (px)">
                  <a-input-number
                    v-model:value="activeItemsSection.fontSize"
                    :min="8"
                    :max="24"
                    placeholder="默认 12"
                    style="width: 100%"
                    @change="onPropChange"
                  />
                </a-form-item>
                <div class="form-hint">
                  整张明细表的字号；单列的字号/颜色在选中该列后到「样式」里设置。
                </div>
                <a-form-item label="每页重印列头">
                  <a-switch
                    v-model:checked="activeItemsSection.repeatHeader"
                    @change="onPropChange"
                  />
                </a-form-item>
                <a-form-item label="补空行">
                  <a-switch
                    v-model:checked="activeItemsSection.fillBlankRows"
                    @change="onPropChange"
                  />
                </a-form-item>
                <a-form-item label="无明细不打印">
                  <a-switch
                    v-model:checked="activeItemsSection.emptyWhenNoData"
                    @change="onPropChange"
                  />
                </a-form-item>
                <a-form-item label="合计标题">
                  <a-input
                    v-model:value="activeItemsSection.totalLabel"
                    placeholder="合计"
                    @change="onPropChange"
                  />
                </a-form-item>
                <a-form-item label="显示边框">
                  <a-switch
                    v-model:checked="activeItemsSection.border"
                    @change="onPropChange"
                  />
                </a-form-item>
                <div class="form-hint">
                  补空行用于套打：明细不足一页时补满每页行数；合计只在最后一页打印，按全部明细汇总。
                </div>
              </template>

              <div
                v-if="!selectedEntryData"
                class="form-hint"
              >
                在左侧「条目」列表或画布中点选一个条目后，下方会出现「样式」，可设置字体大小、加粗和对齐（左/中/右）。
              </div>

              <!-- 选中条目 -->
              <template v-if="selectedEntryData">
                <a-divider>选中条目</a-divider>
                <a-form-item label="所在区">
                  <a-tag>{{ sectionTitleOf(selectedEntrySection) }}</a-tag>
                </a-form-item>

                <template v-if="!selectedEntryIsColumn">
                  <a-form-item label="类型">
                    <a-tag>{{ entryTypeLabel(selectedEntryData, selectedEntrySection) }}</a-tag>
                  </a-form-item>
                  <template v-if="selectedEntryIsField">
                    <a-form-item label="显示名称">
                      <a-input
                        v-model:value="selectedEntryData.label"
                        placeholder="如：客户号（留空则不打印名称）"
                        @change="onPropChange"
                      />
                    </a-form-item>
                    <div class="form-hint">
                      只改打印出来的名称；绑定字段仍是 {{ printFieldBadge(selectedEntryData.field) }}
                    </div>
                  </template>
                  <a-form-item
                    v-if="selectedEntryData.type === 'pageNumber'"
                    label="页码格式"
                  >
                    <a-input
                      v-model:value="selectedEntryData.format"
                      placeholder="第{0}页 / 共{1}页"
                      @change="onPropChange"
                    />
                  </a-form-item>
                  <a-form-item
                    v-if="isGridSection(selectedEntrySection)"
                    label="占列数"
                  >
                    <a-input-number
                      :value="selectedEntryData.span || 1"
                      :min="1"
                      :max="24"
                      style="width: 100%"
                      @change="(v: any) => setEntrySpan(selectedEntryData, v)"
                    />
                  </a-form-item>
                  <a-form-item
                    v-if="selectedEntryData.type !== 'pageNumber'"
                    label="显示格式"
                  >
                    <a-select
                      :value="formatKindOf(selectedEntryData)"
                      :options="formatKindOptions"
                      @change="(v: any) => applyFormatKind(selectedEntryData, v)"
                    />
                  </a-form-item>
                  <template v-if="formatKindOf(selectedEntryData) === 'date'">
                    <a-form-item label="日期格式">
                      <a-input
                        :value="selectedEntryData.formatConfig?.pattern"
                        placeholder="yyyy-MM-dd"
                        @change="(e: any) => setFormatParam(selectedEntryData, 'pattern', e.target.value)"
                      />
                    </a-form-item>
                  </template>
                  <template v-if="formatKindOf(selectedEntryData) === 'number'">
                    <a-form-item label="小数位">
                      <a-input-number
                        :value="selectedEntryData.formatConfig?.decimals"
                        :min="0"
                        :max="6"
                        style="width: 100%"
                        @change="(v: any) => setFormatParam(selectedEntryData, 'decimals', v ?? 2)"
                      />
                    </a-form-item>
                  </template>
                </template>

                <template v-else>
                  <a-form-item label="列标题">
                    <a-input
                      v-model:value="selectedEntryData.header"
                      @change="onPropChange"
                    />
                  </a-form-item>
                  <a-form-item label="绑定字段">
                    <a-auto-complete
                      v-model:value="selectedEntryData.field"
                      :options="itemFieldOptions"
                      :filter-option="filterFieldOption"
                      placeholder="选择或输入字段"
                      @change="onPropChange"
                    />
                  </a-form-item>
                  <div class="form-hint">
                    列标题可自定义；绑定字段仍是 {{ printFieldBadge(selectedEntryData.field) }}
                  </div>
                  <a-form-item label="列宽">
                    <a-input
                      v-model:value="selectedEntryData.width"
                      placeholder="如 70px，留空自动"
                      @change="onPropChange"
                    />
                  </a-form-item>
                  <a-form-item label="小数位">
                    <a-input-number
                      v-model:value="selectedEntryData.digits"
                      :min="0"
                      :max="6"
                      style="width: 100%"
                      @change="onPropChange"
                    />
                  </a-form-item>
                  <a-form-item label="函数/表达式">
                    <a-input
                      :value="columnExpression(selectedEntryData)"
                      placeholder="如 0、value * 2"
                      @change="(e: any) => setColumnExpression(selectedEntryData, e.target.value)"
                    />
                  </a-form-item>
                  <div class="form-hint">
                    函数列可引用 value（绑定字段原值）和 #row（整行，如 #row['quantity'] * #row['unitPrice']）。
                    例如价格列不想打印真实价格，表达式填 0。
                  </div>
                  <a-form-item label="合计">
                    <a-select
                      :value="selectedEntryData.agg || 'none'"
                      :options="[
                        { label: '不合计', value: 'none' },
                        { label: '求和', value: 'sum' },
                      ]"
                      @change="(v: any) => setColumnAgg(selectedEntryData, v)"
                    />
                  </a-form-item>
                </template>

                <a-divider>样式（字体 / 对齐）</a-divider>
                <a-form-item label="字体大小">
                  <a-input
                    :value="selectedEntryData.style?.fontSize"
                    placeholder="如 12px"
                    @change="(e: any) => setEntryStyle(selectedEntryData, 'fontSize', e.target.value)"
                  />
                </a-form-item>
                <a-form-item label="字体">
                  <a-select
                    :value="selectedEntryData.style?.fontFamily"
                    :options="FONT_FAMILIES"
                    allow-clear
                    placeholder="默认宋体"
                    @change="(v: any) => setEntryStyle(selectedEntryData, 'fontFamily', v)"
                  />
                </a-form-item>
                <a-form-item label="字体颜色">
                  <a-input
                    type="color"
                    :value="selectedEntryData.style?.color || '#111111'"
                    @change="(e: any) => setEntryStyle(selectedEntryData, 'color', e.target.value)"
                  />
                </a-form-item>
                <a-form-item label="加粗">
                  <a-switch
                    :checked="selectedEntryData.style?.fontWeight === 'bold'"
                    @change="(v: any) => setEntryStyle(selectedEntryData, 'fontWeight', v ? 'bold' : '')"
                  />
                </a-form-item>
                <a-form-item label="对齐">
                  <a-radio-group
                    :value="selectedEntryData.style?.textAlign || (selectedEntryIsColumn ? selectedEntryData.align : undefined)"
                    button-style="solid"
                    size="small"
                    @change="(e: any) => setEntryAlign(selectedEntryData, e.target.value)"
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
                <a-form-item
                  v-if="selectedEntryIsColumn"
                  label="不换行"
                >
                  <a-switch
                    v-model:checked="selectedEntryData.nowrap"
                    @change="onPropChange"
                  />
                </a-form-item>
              </template>
            </a-form>

            <!-- 水印 / 公章 / 价格隐藏：分区模板同样可用 -->
            <SecuritySettings
              :model="templateJson"
              @change="onPropChange"
            />
          </div>
        </div>

        <!-- 右侧：标签画布属性面板 -->
        <div
          v-else-if="isLabelMode"
          class="property-panel"
        >
          <div class="panel-header">
            标签属性
          </div>
          <div class="panel-body">
            <LabelPropertyPanel
              :component="labelSelectedComponent"
              :selected-count="selectedIndices.length"
              :model="templateJson"
              :scene="scene"
              :field-options="labelFieldOptions"
              @change="onPropChange"
            />
          </div>
        </div>

        <!-- 右侧：自由布局组件属性面板 -->
        <div
          v-else
          class="property-panel"
        >
          <div class="panel-header">
            属性
          </div>
          <div class="panel-body">
            <div
              v-if="!selectedComponent"
              class="panel-tip"
            >
              未选中组件。可在左侧拖入组件，或在此配置纸张、水印、公章与价格隐藏。<br>
              选中画布里的组件后，下方会显示「内容 / 样式」，可改字体大小、粗细和对齐（左/中/右）。
            </div>

            <!-- 纸张与页边距：自由布局同样可设置页面大小（不选中组件时也可用） -->
            <a-form
              :label-col="{ span: 8 }"
              :wrapper-col="{ span: 16 }"
              size="small"
            >
              <a-divider>纸张与页边距</a-divider>
              <a-form-item label="纸张">
                <a-select
                  v-model:value="templateJson.paperSize"
                  :options="paperSizeOptions"
                  @change="onPaperSizeChange"
                />
              </a-form-item>
              <template v-if="templateJson.paperSize === 'CUSTOM'">
                <a-form-item label="纸宽 (mm)">
                  <a-input-number
                    v-model:value="templateJson.paperWidth"
                    :min="20"
                    :max="1000"
                    style="width: 100%"
                    @change="onPropChange"
                  />
                </a-form-item>
                <a-form-item label="纸高 (mm)">
                  <a-input-number
                    v-model:value="templateJson.paperHeight"
                    :min="20"
                    :max="2000"
                    style="width: 100%"
                    @change="onPropChange"
                  />
                </a-form-item>
                <div class="preset-row">
                  <span class="preset-label">常用针式规格：</span>
                  <a-tag
                    v-for="preset in stitchingPresets"
                    :key="preset.label"
                    class="preset-tag"
                    @click="applyPaperPreset(preset)"
                  >
                    {{ preset.label }}
                  </a-tag>
                </div>
              </template>
              <a-form-item label="上边距 (mm)">
                <a-input-number
                  v-model:value="templateJson.marginTop"
                  :min="0"
                  :max="100"
                  style="width: 100%"
                  @change="onPropChange"
                />
              </a-form-item>
              <a-form-item label="下边距 (mm)">
                <a-input-number
                  v-model:value="templateJson.marginBottom"
                  :min="0"
                  :max="100"
                  style="width: 100%"
                  @change="onPropChange"
                />
              </a-form-item>
              <a-form-item label="左边距 (mm)">
                <a-input-number
                  v-model:value="templateJson.marginLeft"
                  :min="0"
                  :max="100"
                  style="width: 100%"
                  @change="onPropChange"
                />
              </a-form-item>
              <a-form-item label="右边距 (mm)">
                <a-input-number
                  v-model:value="templateJson.marginRight"
                  :min="0"
                  :max="100"
                  style="width: 100%"
                  @change="onPropChange"
                />
              </a-form-item>
            </a-form>

            <a-form
              v-if="selectedComponent"
              :model="selectedComponent"
              :label-col="{ span: 8 }"
              :wrapper-col="{ span: 16 }"
              size="small"
            >
              <a-divider>基本属性</a-divider>

              <a-form-item label="类型">
                <a-tag>{{ selectedComponent.type }}</a-tag>
              </a-form-item>

              <a-form-item label="X (mm)">
                <a-input-number
                  v-model:value="selectedComponent.x"
                  :min="0"
                  :max="300"
                  style="width: 100%"
                  @change="onPropChange"
                />
              </a-form-item>

              <a-form-item label="Y (mm)">
                <a-input-number
                  v-model:value="selectedComponent.y"
                  :min="0"
                  :max="500"
                  style="width: 100%"
                  @change="onPropChange"
                />
              </a-form-item>

              <a-form-item label="宽度 (mm)">
                <a-input-number
                  v-model:value="selectedComponent.w"
                  :min="5"
                  :max="300"
                  style="width: 100%"
                  @change="onPropChange"
                />
              </a-form-item>

              <a-form-item label="高度 (mm)">
                <a-input-number
                  v-model:value="selectedComponent.h"
                  :min="5"
                  :max="500"
                  style="width: 100%"
                  @change="onPropChange"
                />
              </a-form-item>

              <a-form-item label="对齐到纸张">
                <a-space
                  wrap
                  size="small"
                >
                  <a-button size="small" @click="alignComponent('left')">左</a-button>
                  <a-button size="small" @click="alignComponent('center')">水平居中</a-button>
                  <a-button size="small" @click="alignComponent('right')">右</a-button>
                  <a-button size="small" @click="alignComponent('top')">上</a-button>
                  <a-button size="small" @click="alignComponent('middle')">垂直居中</a-button>
                  <a-button size="small" @click="alignComponent('bottom')">下</a-button>
                </a-space>
              </a-form-item>

              <a-divider>内容属性</a-divider>

              <template v-if="selectedComponent.type === 'label'">
                <a-form-item label="内容">
                  <a-input
                    v-model:value="selectedComponent.content"
                    @change="onPropChange"
                  />
                </a-form-item>
              </template>

              <template v-if="selectedComponent.type === 'field'">
                <a-form-item label="绑定字段">
                  <a-auto-complete
                    v-model:value="selectedComponent.field"
                    :options="headFieldOptions"
                    :filter-option="filterFieldOption"
                    placeholder="选择或输入字段名"
                    @change="onPropChange"
                  />
                </a-form-item>
                <div class="form-hint">
                  画布显示：{{ printFieldCanvasText(selectedComponent.field, selectedComponent.label) }}；
                  绑定字段始终是 {{ selectedComponent.field || '未选择' }}
                </div>
                <a-form-item label="显示名称">
                  <a-input
                    v-model:value="selectedComponent.label"
                    placeholder="如：客户号（留空按中文名显示）"
                    @change="onPropChange"
                  />
                </a-form-item>
                <a-form-item label="格式">
                  <a-input
                    :value="formatConfigInput(selectedComponent.formatConfig)"
                    placeholder="如: value + '元'"
                    @update:value="(v: string) => onFormatConfigInput(v)"
                  />
                </a-form-item>
              </template>

              <template v-if="selectedComponent.type === 'table'">
                <a-form-item label="数据字段">
                  <a-auto-complete
                    v-model:value="selectedComponent.field"
                    :options="headFieldOptions"
                    :filter-option="filterFieldOption"
                    placeholder="一般为 items"
                    @change="onPropChange"
                  />
                </a-form-item>
                <a-form-item label="显示边框">
                  <a-switch
                    :checked="selectedComponent.border !== false"
                    @change="(v: any) => { selectedComponent.border = v; onPropChange() }"
                  />
                </a-form-item>
                <a-form-item label="列配置">
                  <a-button
                    type="dashed"
                    block
                    @click="showColumnEditor = !showColumnEditor"
                  >
                    {{ (selectedComponent.columns || []).length }} 列
                  </a-button>
                </a-form-item>
                <div
                  v-if="showColumnEditor"
                  class="column-editor"
                >
                  <div
                    v-for="(col, ci) in (selectedComponent.columns || [])"
                    :key="ci"
                    class="column-item"
                  >
                    <a-input
                      v-model:value="col.header"
                      placeholder="表头"
                      size="small"
                      style="width: 120px"
                      @change="onPropChange"
                    />
                    <a-auto-complete
                      v-model:value="col.field"
                      :options="itemFieldOptions"
                      :filter-option="filterFieldOption"
                      placeholder="字段"
                      size="small"
                      style="width: 120px"
                      @change="onPropChange"
                    />
                    <a-input
                      v-model:value="col.width"
                      placeholder="宽(auto/80px)"
                      size="small"
                      style="width: 100px"
                      @change="onPropChange"
                    />
                    <a-select
                      v-model:value="col.align"
                      size="small"
                      style="width: 76px"
                      placeholder="对齐"
                      @change="onPropChange"
                    >
                      <a-select-option value="left">
                        左
                      </a-select-option>
                      <a-select-option value="center">
                        中
                      </a-select-option>
                      <a-select-option value="right">
                        右
                      </a-select-option>
                    </a-select>
                    <a-button
                      type="link"
                      danger
                      size="small"
                      @click="removeColumn(ci)"
                    >
                      <DeleteOutlined />
                    </a-button>
                  </div>
                  <a-button
                    type="dashed"
                    block
                    size="small"
                    @click="addColumn"
                  >
                    + 添加列
                  </a-button>
                </div>
                <div class="form-hint">
                  自由布局不自动分页。需要「每页固定 8 行、第 9 行自动换页」和行高设置，请切换到分区模板；
                  切换会把当前表格的列带过去。
                </div>
                <a-button
                  size="small"
                  type="link"
                  @click="switchToSectionFromFree"
                >
                  转为分区模板（保留明细列）
                </a-button>
              </template>

              <template v-if="selectedComponent.type === 'barcode' || selectedComponent.type === 'qrcode'">
                <a-form-item label="数据字段">
                  <a-auto-complete
                    v-model:value="selectedComponent.field"
                    :options="headFieldOptions"
                    :filter-option="filterFieldOption"
                    placeholder="选择或输入字段名"
                    @change="onPropChange"
                  />
                </a-form-item>
                <a-form-item
                  v-if="selectedComponent.type === 'barcode'"
                  label="码制"
                >
                  <a-select
                    v-model:value="selectedComponent.barcodeFormat"
                    :options="barcodeFormatOptions"
                    @change="onPropChange"
                  />
                </a-form-item>
                <div
                  v-if="selectedComponent.type === 'barcode' && STRICT_BARCODE_FORMATS.has(selectedComponent.barcodeFormat || '')"
                  class="form-hint"
                >
                  {{ selectedComponent.barcodeFormat }} 需要固定位数和正确校验位；数据不合法时打印会退化为占位文字。
                </div>
              </template>

              <template v-if="selectedComponent.type === 'image'">
                <a-form-item label="图片地址">
                  <a-input
                    v-model:value="selectedComponent.src"
                    placeholder="http://..."
                    @change="onPropChange"
                  />
                </a-form-item>
              </template>

              <a-divider v-if="selectedComponent.type !== 'line'">
                样式
              </a-divider>

              <template v-if="selectedComponent.type !== 'line'">
                <a-form-item label="字体大小">
                  <a-input-number
                    v-model:value="selectedComponent.fontSize"
                    :min="8"
                    :max="72"
                    style="width: 100%"
                    @change="onPropChange"
                  />
                </a-form-item>
                <a-form-item label="字体">
                  <a-select
                    v-model:value="selectedComponent.fontFamily"
                    :options="FONT_FAMILIES"
                    allow-clear
                    placeholder="默认宋体"
                    @change="onPropChange"
                  />
                </a-form-item>
                <a-form-item label="字体颜色">
                  <a-input
                    type="color"
                    :value="selectedComponent.color || '#333333'"
                    @change="(e: any) => { selectedComponent.color = e.target.value; onPropChange() }"
                  />
                </a-form-item>
                <a-form-item label="字体粗细">
                  <a-select
                    v-model:value="selectedComponent.fontWeight"
                    @change="onPropChange"
                  >
                    <a-select-option value="normal">
                      正常
                    </a-select-option>
                    <a-select-option value="bold">
                      粗体
                    </a-select-option>
                  </a-select>
                </a-form-item>
                <a-form-item label="文本对齐">
                  <a-radio-group
                    v-model:value="selectedComponent.textAlign"
                    button-style="solid"
                    @change="onPropChange"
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
                <a-form-item
                  v-if="selectedComponent.type === 'label' || selectedComponent.type === 'field'"
                  label="自动换行"
                >
                  <a-switch
                    :checked="selectedComponent.wrapText !== false"
                    @change="(v: any) => { selectedComponent.wrapText = v; onPropChange() }"
                  />
                </a-form-item>
              </template>
            </a-form>

            <!-- 安全 / 水印：未选中组件时也能配置 -->
            <SecuritySettings
              :model="templateJson"
              @change="onPropChange"
            />
          </div>
        </div>
      </div>

      <!-- 预览模态框 -->
      <a-modal
        v-model:open="previewVisible"
        title="打印预览"
        :width="previewModalWidth"
        :footer="null"
        :body-style="{ padding: 0 }"
      >
        <div class="preview-tip">
          <template v-if="previewUsesRealData">
            预览使用<strong>当前单据的真实数据</strong>（未保存的修改也会体现）；分页、合计、页码与真实打印同一套后端渲染。
          </template>
          <template v-else-if="isLabelMode">
            标签预览按真实毫米尺寸显示（100% 缩放）；其余空白处是预览容器，不影响打印位置。
          </template>
          <template v-else>
            当前没有单据上下文，预览用示例数据填充；从业务单据页打开设计器可预览真实数据。
          </template>
          <div class="preview-print-tip">
            打印前请确认打印机驱动里的纸张与模板纸型一致（例如模板 100×80mm、驱动却设成 100×75mm 时，超出部分会被驱动裁掉）。
            针式套打请用右侧「套打偏移 X/Y」校准走纸偏差。
          </div>
        </div>
        <div
          class="preview-frame-wrap"
          :class="{ 'label-preview': isLabelMode }"
        >
          <iframe
            ref="previewFrame"
            :srcdoc="previewHtml"
            :style="previewFrameStyle"
            @load="onPreviewFrameLoad"
          />
        </div>
      </a-modal>

      <!-- 版本历史：回滚只恢复内容，发布需重新确认 -->
      <a-drawer
        v-model:open="versionOpen"
        title="模板版本"
        placement="right"
        :width="520"
      >
        <a-spin :spinning="versionsLoading">
          <a-empty
            v-if="!versions.length"
            description="暂无历史版本"
          />
          <div
            v-for="version in versions"
            :key="version.versionNo"
            class="version-item"
          >
            <div>
              <strong>V{{ version.versionNo }}</strong>
              <a-tag
                size="small"
                :color="version.status === 'PUBLISHED' ? 'green' : 'default'"
                style="margin-left: 8px"
              >
                {{ version.status === 'PUBLISHED' ? '已发布' : version.status }}
              </a-tag>
              <div class="form-hint">
                {{ version.createdAt || '' }} · {{ version.paperSize }}
              </div>
            </div>
            <a-button
              size="small"
              @click="rollbackVersion(version)"
            >
              回滚
            </a-button>
          </div>
        </a-spin>
        <template #footer>
          <a-button
            v-permission="'print:template:update'"
            @click="createSnapshot"
          >
            创建快照
          </a-button>
        </template>
      </a-drawer>

      <!-- 发布前检查：把打印时才暴露的问题前置 -->
      <a-drawer
        v-model:open="preflightOpen"
        title="模板检查"
        placement="right"
        :width="520"
      >
        <div class="preflight-summary">
          共 {{ preflightIssues.length }} 条：
          错误 {{ preflightIssues.filter(i => i.level === 'error').length }}，
          警告 {{ preflightIssues.filter(i => i.level === 'warning').length }}，
          提示 {{ preflightIssues.filter(i => i.level === 'info').length }}
        </div>
        <a-empty
          v-if="!preflightIssues.length"
          description="未发现明显问题"
        />
        <div
          v-for="(issue, idx) in preflightIssues"
          :key="idx"
          class="preflight-item"
        >
          <a-tag :color="issue.level === 'error' ? 'red' : issue.level === 'warning' ? 'orange' : 'blue'">
            {{ issue.level === 'error' ? '错误' : issue.level === 'warning' ? '警告' : '提示' }}
          </a-tag>
          <div class="preflight-message">{{ issue.message }}</div>
          <div v-if="issue.detail" class="form-hint">{{ issue.detail }}</div>
          <a-button
            v-if="issue.componentIndex !== undefined || issue.section"
            type="link"
            size="small"
            @click="locateIssue(issue)"
          >
            定位
          </a-button>
        </div>
        <template #footer>
          <a-button @click="runPreflight">
            重新检查
          </a-button>
        </template>
      </a-drawer>

      <!-- 保存 / 另存为：模板命名 -->
      <a-modal
        v-model:open="nameModalOpen"
        title="模板名称"
        ok-text="确定"
        cancel-text="取消"
        @ok="confirmNameModal"
        @cancel="cancelNameModal"
      >
        <a-input
          v-model:value="nameModalValue"
          placeholder="请输入模板名称"
          @press-enter="confirmNameModal"
        />
      </a-modal>

      <!-- 右键菜单 -->
      <a-menu
        v-if="contextMenuVisible"
        :style="{ position: 'fixed', left: contextMenuPos.x + 'px', top: contextMenuPos.y + 'px', zIndex: 1000 }"
        @click="onContextMenuClick as any"
      >
        <a-menu-item key="delete">
          <DeleteOutlined /> 删除
        </a-menu-item>
        <a-menu-item key="duplicate">
          <CopyOutlined /> 复制
        </a-menu-item>
        <a-menu-item key="bringFront">
          <VerticalAlignTopOutlined /> 置顶
        </a-menu-item>
        <a-menu-item key="sendBack">
          <VerticalAlignBottomOutlined /> 置底
        </a-menu-item>
      </a-menu>

      <!-- 结构编辑：批量增删条目/列时仍用表单，日常微调在纸面上直接做 -->
      <a-drawer
        v-model:open="structureDrawerOpen"
        title="结构编辑（表单模式）"
        placement="right"
        :width="560"
      >
        <SectionEditor
          v-if="templateJson.sections"
          :sections="templateJson.sections"
          :blocks="sectionBlocks"
          :head-options="headFieldOptions"
          :item-options="itemFieldOptions"
          :selected="selectedEntry"
          @select="onEntrySelect"
          @change="onPropChange"
        />
      </a-drawer>

      <!-- 字段勾选：页眉/单据信息/明细/合计/页脚统一勾选 -->
      <a-drawer
        v-model:open="fieldPickerOpen"
        title="字段勾选（显示到打印区）"
        placement="right"
        :width="520"
      >
        <a-alert
          type="info"
          show-icon
          message="勾选=加入该打印区；取消勾选=从该区移除。只影响这张模板，不删除单据字段。"
          style="margin-bottom: 12px"
        />
        <a-collapse v-model:active-key="fieldPickerActive">
          <a-collapse-panel
            v-for="group in fieldPickerGroups"
            :key="group.key"
            :header="`${group.title}（已选 ${group.sections.reduce((sum, key) => sum + blockCount(key), 0)}）`"
          >
            <div
              v-for="section in group.sections"
              :key="section"
              class="field-group"
              @dragover.prevent
              @drop="onPickerDrop($event, section)"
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
                  @dragstart="onFieldDragStart($event, section, opt.value)"
                >
                  <a-checkbox
                    :checked="sectionHasField(section, opt.value)"
                    @change="(e: any) => toggleSectionField(section, opt.value, e.target.checked)"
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
      </a-drawer>
    </div>

    <!-- 载入模板时给出可见反馈，避免网络慢时看到一张空白画布 -->
    <div
      v-if="templateLoading"
      class="designer-loading"
    >
      <a-spin tip="正在载入模板…" />
    </div>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { ref, reactive, computed, watch, onMounted, onUnmounted, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { message, Modal } from 'ant-design-vue'
import {
  UndoOutlined,
  RedoOutlined,
  AppstoreOutlined,
  EyeOutlined,
  DeleteOutlined,
  CopyOutlined,
  VerticalAlignTopOutlined,
  VerticalAlignBottomOutlined,
  FontSizeOutlined,
  TableOutlined,
  PictureOutlined,
  MinusOutlined,
  BarcodeOutlined,
  QrcodeOutlined,
  FontColorsOutlined,
  InfoCircleOutlined,
  BorderOutlined,
  UnorderedListOutlined,
} from '@ant-design/icons-vue'
import { printingApi } from '@/api/printing'
import type {
  PrintPageField,
  PrintScene,
  PrintTemplateMode,
  PrintTemplateSections,
  PrintFlowSection,
  PrintGridSection,
  PrintItemsSection,
  SectionEntry,
  PrintTemplateVersionVO,
} from '@/api/printing'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import {
  printFieldBadge,
  printFieldCanvasText,
  printFieldLabel,
  printFieldOptionLabel,
} from '@/utils/printFieldLabels'
import SectionEditor from './SectionEditor.vue'
import SectionCanvas from './SectionCanvas.vue'
import LabelCanvas from './LabelCanvas.vue'
import LabelPropertyPanel from './LabelPropertyPanel.vue'
import SecuritySettings from './SecuritySettings.vue'
import {
  SCENE_DEFAULT_PAPER,
  LABEL_PRESETS,
  defaultLabelComponent,
  emptyGuides,
} from './labelTypes'
import type { LabelComponent, LabelGuides } from './labelTypes'

const route = useRoute()
const router = useRouter()

// ── 组件类型定义 ────────────────────────────────────────

interface DesignerComponent {
  type: string
  x: number
  y: number
  w: number
  h: number
  field?: string
  content?: string
  /** 字段的显示名（用户可改）；绑定字段仍是 field，改显示名不影响取数 */
  label?: string
  /** 旧自由布局用表达式字符串；分区转换来的字段用引擎同款对象（date/number/enum…） */
  formatConfig?: string | Record<string, any>
  columns?: Array<{ header: string; field: string; width?: string | number; align?: string }>
  src?: string
  fontSize?: number
  fontWeight?: string
  textAlign?: string
  [key: string]: any
}

/**
 * 模板正文。两套写法并存：
 * - 自由布局：顶层 components（绝对坐标）+ marginTop 等四个页边距
 * - 分区模板：顶层 sections + margin 对象
 * 引擎按「有没有 sections」自动分流，所以两种模式只差一个模板类型，不需要各自一套设计器。
 */
interface TemplateJson {
  version?: number
  paperSize: string
  paperWidth: number
  paperHeight: number
  marginTop: number
  marginBottom: number
  marginLeft: number
  marginRight: number
  components: DesignerComponent[]
  margin?: { top: number; bottom: number; left: number; right: number }
  sections?: PrintTemplateSections
  /** 标签画布辅助线（mm） */
  guides?: LabelGuides
  /** 标签画布网格吸附步长（mm） */
  gridSize?: number
  /** 水印：文字/图片、透明度、角度等 */
  watermark?: Record<string, any>
  /** 公章：图片地址与毫米坐标 */
  stamp?: Record<string, any>
  /** 隐藏价格；priceVisibility=HIDE 不打印 / MASK 用 *** 遮盖 / ZERO 显示 0 */
  hidePrices?: boolean
  priceVisibility?: 'HIDE' | 'MASK' | 'ZERO'
  /** 其它顶层键（如针式套打的 offsetX/offsetY）：原样保留，保存时不能丢 */
  [key: string]: any
}

/** 分区模式下当前选中的条目/列 */
interface SelectedEntryRef {
  section: string
  index: number
  kind: 'entry' | 'column'
}

/** 顶层的模板类型（仅新建模板时可选；已有模板按内容识别，不提供互转） */
type DesignerMode = 'free' | 'section'

const MODE_LOCK_TIP = '模板类型由已保存的内容决定：带分区配置的按分区模板打印，其余按自由布局打印。为避免误操作丢数据，这里不提供相互转换，需要换类型请新建模板。'
const LABEL_MODE_LOCK_TIP = '标签模板使用毫米固定画布，不能切回整页模式；如需打印整页单据，请新建 DOC 场景模板。'

/** 标签场景：选择这些场景即进入标签画布 */
const LABEL_SCENES: PrintScene[] = ['BOX', 'LOGISTICS', 'BARCODE', 'COMBO_BARCODE', 'BATCH_BARCODE', 'LOCATION_BARCODE']

/** 场景下拉：DOC 为整页单据，其余 6 个为标签场景 */
const sceneOptions: Array<{ label: string; value: PrintScene }> = [
  { label: '单据整页（DOC）', value: 'DOC' },
  { label: '箱贴（BOX）', value: 'BOX' },
  { label: '物流面单（LOGISTICS）', value: 'LOGISTICS' },
  { label: '商品条码（BARCODE）', value: 'BARCODE' },
  { label: '组合条码（COMBO_BARCODE）', value: 'COMBO_BARCODE' },
  { label: '批次条码（BATCH_BARCODE）', value: 'BATCH_BARCODE' },
  { label: '库位条码（LOCATION_BARCODE）', value: 'LOCATION_BARCODE' },
]

/** 生产打印常用字体：只给系统自带字体，避免客户端缺字体导致版式漂移 */
const FONT_FAMILIES = [
  { label: '宋体', value: 'SimSun' },
  { label: '微软雅黑', value: 'Microsoft YaHei' },
  { label: '黑体', value: 'SimHei' },
  { label: '仿宋', value: 'FangSong' },
  { label: 'Arial', value: 'Arial' },
]

/** 条码码制：与后端 BarcodeImageRenderer 支持的取值一致 */
const BARCODE_FORMATS = ['CODE128', 'CODE39', 'EAN13', 'EAN8', 'ITF', 'UPCA']
/** 有严格位数/校验位的码制；数据不合法时后端会退化为占位文字，不允许静默生成错码 */
const STRICT_BARCODE_FORMATS = new Set(['EAN13', 'EAN8', 'UPCA'])
const barcodeFormatOptions = BARCODE_FORMATS.map((value) => ({ value, label: value }))
/** 自由布局吸附步长（与画布网格的 5mm 一致） */
const FREE_GRID_MM = 5

const componentTypes = [
  { type: 'label', label: '标签', icon: FontColorsOutlined },
  { type: 'field', label: '字段', icon: FontSizeOutlined },
  { type: 'table', label: '表格', icon: TableOutlined },
  { type: 'barcode', label: '条码', icon: BarcodeOutlined },
  { type: 'qrcode', label: '二维码', icon: QrcodeOutlined },
  { type: 'image', label: '图片', icon: PictureOutlined },
  { type: 'line', label: '分割线', icon: MinusOutlined },
]

/** 标签画布不支持表格（明细表属于整页单据），改为线条 + 矩形 */
const labelComponentTypes = [
  { type: 'label', label: '文本', icon: FontColorsOutlined },
  { type: 'field', label: '字段', icon: FontSizeOutlined },
  { type: 'barcode', label: '条码', icon: BarcodeOutlined },
  { type: 'qrcode', label: '二维码', icon: QrcodeOutlined },
  { type: 'image', label: '图片', icon: PictureOutlined },
  { type: 'line', label: '线条', icon: MinusOutlined },
  { type: 'rect', label: '矩形', icon: BorderOutlined },
]

const activeComponentTypes = computed(() => (isLabelMode.value ? labelComponentTypes : componentTypes))

// ── 状态 ────────────────────────────────────────────────

const isEdit = ref(false)
/** 从打印弹窗带着当前模板进来：正文已载入，但保存时创建副本 */
const copySource = ref(false)
/** 模板正文载入状态：慢请求时给可见反馈，失败时给可读错误，不允许静默空白 */
const templateLoading = ref(false)
const templateLoadError = ref('')
const templateId = ref<number | string | null>(null)
const templateName = ref('')
const pageCode = ref('')
/** 当前模板状态：PUBLISHED 时后端禁止直接保存，需要先下线 */
const currentTemplateStatus = ref('')

/** 设计器内的模板切换列表：只列当前 pageCode + scene 下的模板 */
const templateOptions = ref<Array<{
  value: string
  label: string
  status?: string
  isDefault?: boolean
}>>([])
const templatesLoading = ref(false)
/** 最近一次成功载入/保存时的模板正文签名，用于切换模板前判断是否有未保存修改 */
const savedSignature = ref('')

const templateSelectValue = computed(() =>
  templateId.value === null || templateId.value === undefined ? undefined : String(templateId.value),
)

/** 有未保存修改时在工具栏提示；切换模板/保存后自动消失 */
const hasUnsavedChanges = computed(() => isDirty())

const zoomLevel = ref(100)
const showGrid = ref(true)
const selectedIndex = ref(-1)
const activeLayerIndex = ref(-1)
const showColumnEditor = ref(false)
const previewVisible = ref(false)
const previewHtml = ref('')
/** 从业务单据页进入设计器时带上的单据主键；预览用它加载真实数据 */
const previewDocumentId = ref('')
const previewUsesRealData = computed(() => !!previewDocumentId.value)
/** 模板命名弹窗（保存/另存为共用） */
const nameModalOpen = ref(false)
const nameModalValue = ref('')
let nameModalResolve: ((value: string | null) => void) | null = null

type PreflightLevel = 'error' | 'warning' | 'info'
interface PreflightIssue {
  level: PreflightLevel
  message: string
  detail?: string
  componentIndex?: number
  section?: string
  entryIndex?: number
  columnIndex?: number
}
/** 发布前检查：字段未绑定、超出纸张、空模板、明细无列等 */
const preflightOpen = ref(false)
const preflightIssues = ref<PreflightIssue[]>([])

/** 模板版本（生产环境回滚/审计入口） */
const versionOpen = ref(false)
const versions = ref<PrintTemplateVersionVO[]>([])
const versionsLoading = ref(false)
const contextMenuVisible = ref(false)
const contextMenuPos = ref({ x: 0, y: 0 })
const contextMenuIdx = ref(-1)

const undoStack = ref<string[]>([])
const redoStack = ref<string[]>([])

const canvasAreaRef = ref<HTMLElement | null>(null)

/** 新建模板时的类型选择；已有模板只看内容（isSectionMode） */
const designerMode = ref<DesignerMode>('free')

/**
 * 分区 → 自由布局切换时暂存原分区结构。
 * 两种模板结构不同，自由布局切换会做一次近似转换；暂存后切回分区模式
 * 仍能恢复原结构，避免「来回切一次内容就没了」。
 */
let sectionSnapshot: {
  sections: PrintTemplateSections
  margin: { top: number; bottom: number; left: number; right: number }
} | null = null

/** 打印场景：DOC=整页单据，其余为标签场景 */
const scene = ref<PrintScene>('DOC')
/** 渲染模式：由 scene 推断，标签场景固定 LABEL */
const templateMode = ref<PrintTemplateMode>('PAGE')
/** 标签画布的多选下标；PAGE 模式仍用 selectedIndex */
const selectedIndices = ref<number[]>([])
/** 网格吸附开关（0.5~20mm，默认 2mm） */
const snapToGrid = ref(true)

/** 分区模式下选中的条目/列，右侧属性面板据此显示条目属性 */
const selectedEntry = ref<SelectedEntryRef | null>(null)
/** 右侧「区段设置」当前编辑的区段 */
const sectionEditKey = ref<string>('items')
/** 结构编辑抽屉：批量增删条目时用表单，日常微调直接在纸面上点选/拖拽 */
const structureDrawerOpen = ref(false)

const defaultMargin = { top: 10, bottom: 10, left: 10, right: 10 }

const defaultTemplateJson: TemplateJson = {
  paperSize: 'A4',
  paperWidth: 210,
  paperHeight: 297,
  marginTop: 10,
  marginBottom: 10,
  marginLeft: 10,
  marginRight: 10,
  components: [],
}

const templateJson = reactive<TemplateJson>({
  paperSize: 'A4',
  paperWidth: 210,
  paperHeight: 297,
  marginTop: 10,
  marginBottom: 10,
  marginLeft: 10,
  marginRight: 10,
  components: [],
})

// ── 分区模板：结构定义与纸张常量 ─────────────────────────

/** 五个区。标题/说明只在这里维护一份，左侧结构、中部折叠面板、右侧区段下拉共用 */
const sectionBlocks = [
  { key: 'pageHeader', title: '页眉', hint: '每页顶部都会打印', kind: 'flow' },
  { key: 'docHeader', title: '单据信息', hint: '只在第一页打印', kind: 'grid' },
  { key: 'items', title: '明细', hint: '按每页行数自动分页', kind: 'items' },
  { key: 'summary', title: '合计', hint: '只在最后一页打印', kind: 'grid' },
  { key: 'pageFooter', title: '页脚', hint: '每页底部都会打印', kind: 'flow' },
]

const sectionBlockOptions = sectionBlocks.map((b) => ({ label: b.title, value: b.key }))

/**
 * 字段勾选面板按「页头 / 明细表 / 页尾」三组折叠，和主流打印模板中心一致。
 * 页头包含每页页眉 + 单据信息；页尾包含合计 + 页脚。
 */
const fieldPickerGroups = [
  { key: 'header', title: '页头', sections: ['pageHeader', 'docHeader'] },
  { key: 'items', title: '明细表', sections: ['items'] },
  { key: 'footer', title: '页尾', sections: ['summary', 'pageFooter'] },
]

/** 字段勾选面板：勾选=加入该打印区，取消=从该区移除（不删模板字段本身） */
const fieldPickerOpen = ref(false)
const fieldPickerActive = ref<string[]>(fieldPickerGroups.map((g) => g.key))

/** 常用纸张尺寸（mm）。数据库纸型 CHECK 只允许 A4/A5/CUSTOM，针式纸走 CUSTOM + 宽高 */
const PAPER_DIMENSIONS: Record<string, { width: number; height: number }> = {
  A4: { width: 210, height: 297 },
  A5: { width: 148, height: 210 },
}

const paperSizeOptions = [
  { label: 'A4 (210 x 297mm)', value: 'A4' },
  { label: 'A5 (148 x 210mm)', value: 'A5' },
  { label: '自定义 / 针式纸', value: 'CUSTOM' },
]

/** 针式打印机常用连纸规格（与模板管理页保持一致） */
const stitchingPresets = [
  { label: '针式 241×140 (两联)', width: 241, height: 140 },
  { label: '针式 241×93 (单联)', width: 241, height: 93 },
  { label: '针式 241×279 (等宽)', width: 241, height: 279 },
]

/** 明细字段的显示格式选项（枚举映射、表达式需要更复杂的编辑，暂不放进来） */
const formatKindOptions = [
  { label: '默认', value: 'none' },
  { label: '日期', value: 'date' },
  { label: '数字', value: 'number' },
  { label: '金额大写', value: 'rmbUpper' },
]

// ── 计算属性 ────────────────────────────────────────────

/** 标签场景固定走标签画布，且不允许再切到分区模板 */
const isLabelMode = computed(() => templateMode.value === 'LABEL')
const sceneLabel = computed(() => sceneOptions.find((s) => s.value === scene.value)?.label || scene.value)

/** 有没有分区配置就是分区模板 —— 与服务端分流规则一致 */
const isSectionMode = computed(() => !isLabelMode.value && !!templateJson.sections)

/** 标签画布直接复用同一份 components，类型在这里收窄给 LabelCanvas */
const labelComponents = computed<LabelComponent[]>(
  () => templateJson.components as unknown as LabelComponent[],
)

const labelGuides = computed<LabelGuides>(() => {
  const g = templateJson.guides
  return {
    h: Array.isArray(g?.h) ? g.h : [],
    v: Array.isArray(g?.v) ? g.v : [],
  }
})

const labelGridSize = computed(() => numOr(templateJson.gridSize, 2))

const labelSelectedComponent = computed<LabelComponent | null>(() => {
  if (isLabelMode.value && selectedIndices.value.length === 1) {
    const comp = templateJson.components[selectedIndices.value[0]]
    return (comp as unknown as LabelComponent) || null
  }
  return null
})

/** 标签字段选择：头字段 + 明细字段合并，条码/批次标签也能选明细 */
const labelFieldOptions = computed(() => {
  const seen = new Set<string>()
  const out: Array<{ value: string; label?: string }> = []
  for (const item of [...headFieldOptions.value, ...itemFieldOptions.value]) {
    if (!seen.has(item.value)) {
      seen.add(item.value)
      out.push(item)
    }
  }
  return out
})

const hasSelection = computed(() => (
  isLabelMode.value
    ? selectedIndices.value.length > 0
    : selectedIndex.value >= 0
))

const labelPresetOptions = [
  ...LABEL_PRESETS.map((p) => ({ label: `${p.label} mm`, value: p.label })),
  { label: '自定义', value: 'CUSTOM' },
]

const labelPresetValue = computed(() => {
  const w = numOr(templateJson.paperWidth, 0)
  const h = numOr(templateJson.paperHeight, 0)
  return LABEL_PRESETS.find((p) => p.width === w && p.height === h)?.label || 'CUSTOM'
})

/** 预览窗口：按纸张真实毫米尺寸（96dpi ≈ 3.75px/mm）撑开，整页横向不被裁切 */
const previewModalWidth = computed(() => {
  const paperWidth = numOr(templateJson.paperWidth, isLabelMode.value ? 100 : 210)
  const extra = isLabelMode.value ? 96 : 56
  const width = paperWidth * 3.75 + extra
  return `${Math.min(Math.max(Math.round(width), 360), 1200)}px`
})

/** 非标签预览的内容高度：iframe 加载后按实际内容撑开，避免整页被 560px 高度截断 */
const previewFrameHeight = ref(560)
const previewFrame = ref<HTMLIFrameElement | null>(null)

const previewFrameStyle = computed(() => {
  if (isLabelMode.value) {
    return {
      width: `${numOr(templateJson.paperWidth, 100) * 3.75}px`,
      height: `${numOr(templateJson.paperHeight, 50) * 3.75 + 8}px`,
      border: 'none',
    }
  }
  return { width: '100%', height: `${previewFrameHeight.value}px`, border: 'none' }
})

/** iframe 加载完成后量出整页高度，预览模态框内部滚动而不是把下半页裁掉 */
function onPreviewFrameLoad() {
  if (isLabelMode.value) return
  const doc = previewFrame.value?.contentDocument
  if (!doc) return
  const height = Math.max(
    doc.documentElement?.scrollHeight || 0,
    doc.body?.scrollHeight || 0,
  )
  if (height > 0) previewFrameHeight.value = height + 8
}

/** 当前纸张的毫米尺寸（不区分模式） */
function paperMm() {
  if (templateJson.paperSize === 'CUSTOM') {
    return {
      width: numOr(templateJson.paperWidth, 210),
      height: numOr(templateJson.paperHeight, 297),
    }
  }
  return PAPER_DIMENSIONS[templateJson.paperSize] || PAPER_DIMENSIONS.A4
}

/** 纸面预览用的样例数据：与「服务端预览」同一份，保证两处看到的是同一张单据 */
const canvasSampleData = computed<Record<string, any>>(() => {
  try {
    return JSON.parse(buildSampleDataJson())
  } catch {
    return {}
  }
})

/** 当前生效的页边距：分区模板读 margin 对象，自由布局读顶层四键 */
const currentMargin = computed(() => {
  const m = templateJson.margin
  if (m) {
    return {
      top: numOr(m.top, 10),
      right: numOr(m.right, 10),
      bottom: numOr(m.bottom, 10),
      left: numOr(m.left, 10),
    }
  }
  return {
    top: numOr(templateJson.marginTop, 10),
    right: numOr(templateJson.marginRight, 10),
    bottom: numOr(templateJson.marginBottom, 10),
    left: numOr(templateJson.marginLeft, 10),
  }
})

const paperLabel = computed(() => {
  const { width, height } = paperMm()
  return `${templateJson.paperSize === 'CUSTOM' ? '自定义' : templateJson.paperSize} ${width}mm × ${height}mm`
})

const canvasStyle = computed(() => {
  const scale = zoomLevel.value / 100
  // 1mm ≈ 3.78px at 96dpi, use 3.75 for simpler math
  const pxPerMm = 3.75 * scale
  const { width, height } = paperMm()
  const m = currentMargin.value
  return {
    width: `${width * pxPerMm}px`,
    minHeight: `${height * pxPerMm}px`,
    padding: `${m.top * pxPerMm}px ${m.right * pxPerMm}px ${m.bottom * pxPerMm}px ${m.left * pxPerMm}px`,
  }
})

const selectedComponent = computed(() => {
  if (selectedIndex.value >= 0 && selectedIndex.value < templateJson.components.length) {
    return templateJson.components[selectedIndex.value]
  }
  return null
})

// ── 分区模板：区段与条目 ────────────────────────────────

/** 右侧区段设置绑定的区段对象（用 computed 包一层方便模板里直接绑定） */
const activeFlowSection = computed(() => (templateJson.sections as any)?.[sectionEditKey.value] || {})
const activeGridSection = computed(() => (templateJson.sections as any)?.[sectionEditKey.value] || {})
const activeItemsSection = computed<PrintItemsSection>(
  () => templateJson.sections?.items || { columns: [] },
)

const selectedEntrySection = computed(() => selectedEntry.value?.section || '')
const selectedEntryIsColumn = computed(() => selectedEntry.value?.kind === 'column')

/** 选中条目的原始对象（属性面板直接改它） */
const selectedEntryData = computed<any>(() => {
  const sel = selectedEntry.value
  if (!sel || !templateJson.sections) return null
  if (sel.kind === 'column') {
    return templateJson.sections.items?.columns?.[sel.index] || null
  }
  const list = (templateJson.sections as any)[sel.section]?.items
  return Array.isArray(list) ? list[sel.index] || null : null
})

/** 当前选中的是不是一个「数据字段」条目（用于显示名/绑定字段提示） */
const selectedEntryIsField = computed(() => {
  if (selectedEntryIsColumn.value) return false
  const item = selectedEntryData.value
  if (!item) return false
  return item.type === 'field' || (!item.type && isGridSection(selectedEntrySection.value))
})

/** 条目下拉的 value：entry 用「区:序号」，明细列用「column:序号」 */
const entrySelectValue = computed(() => {
  const sel = selectedEntry.value
  if (!sel) return undefined
  return sel.kind === 'column' ? `column:${sel.index}` : `${sel.section}:${sel.index}`
})

/** 左侧「条目」列表：按区分组列出条目与明细列 */
const sectionLayerGroups = computed(() => {
  const s = templateJson.sections
  if (!s) return []
  const groups: Array<{ key: string; label: string; options: Array<{ value: string; label: string }> }> = []
  for (const block of sectionBlocks) {
    const options: Array<{ value: string; label: string }> = []
    const items: SectionEntry[] = (s as any)[block.key]?.items || []
    items.forEach((item, idx) => {
      options.push({ value: `${block.key}:${idx}`, label: entryLabel(block.key, item, idx) })
    })
    if (block.key === 'items') {
      const columns = s.items?.columns || []
      columns.forEach((col, idx) => {
        options.push({
          value: `column:${idx}`,
          label: `列 ${idx + 1}：${col.header || col.field || '未命名'}${col.formatConfig?.type === 'expression' ? '（函数列）' : ''}`,
        })
      })
    }
    if (options.length) groups.push({ key: block.key, label: block.title, options })
  }
  return groups
})

function sectionTitleOf(key: string) {
  return sectionBlocks.find((b) => b.key === key)?.title || key
}

function isGridSection(key: string) {
  const block = sectionBlocks.find((b) => b.key === key)
  return block?.kind === 'grid'
}

function blockCount(key: string) {
  const s = templateJson.sections
  if (!s) return 0
  if (key === 'items') return (s.items?.columns || []).length
  return ((s as any)[key]?.items || []).length
}

/** 某区可勾选的字段：字段清单 + 模板里已有但清单没覆盖的字段（如汇总计算字段） */
function sectionFieldChoices(section: string): Array<{ value: string; label: string }> {
  const base = section === 'items' ? itemFieldOptions.value : headFieldOptions.value
  const map = new Map<string, string>()
  for (const opt of base) {
    if (opt.value) map.set(opt.value, opt.label || printFieldOptionLabel(opt.value))
  }
  const existing: string[] = section === 'items'
    ? (templateJson.sections?.items?.columns || []).map((col) => col.field).filter(Boolean) as string[]
    : (((templateJson.sections as any)?.[section]?.items || []) as any[])
        .map((item) => item.field).filter(Boolean)
  for (const field of existing) {
    if (field && !map.has(field)) map.set(field, printFieldOptionLabel(field))
  }
  return [...map.entries()].map(([value, label]) => ({ value, label }))
}

function sectionHasField(section: string, field: string): boolean {
  if (!templateJson.sections) return false
  if (section === 'items') {
    return (templateJson.sections.items?.columns || []).some((col) => col.field === field)
  }
  return (((templateJson.sections as any)[section]?.items || []) as any[])
    .some((item) => item.field === field)
}

/** 勾选/取消勾选字段：加入或移出打印区；不删除数据本身 */
function addFieldToSection(section: string, field: string) {
  const sections: any = templateJson.sections
  if (!sections || !field) return
  if (section === 'items') {
    const items = sections.items || (sections.items = { columns: [] })
    const columns: any[] = Array.isArray(items.columns) ? items.columns : (items.columns = [])
    if (!columns.some((col) => col.field === field)) {
      columns.push({ header: printFieldLabel(field), field, width: 'auto' })
    }
    return
  }
  const block: any = sections[section]
  if (!block) return
  const items: any[] = Array.isArray(block.items) ? block.items : (block.items = [])
  if (!items.some((item) => item.field === field)) {
    items.push({
      type: 'field',
      field,
      label: printFieldLabel(field),
      ...(section === 'docHeader' ? { span: 6 } : section === 'summary' ? { span: 4 } : {}),
    })
  }
}

function removeFieldFromSection(section: string, field: string) {
  const sections: any = templateJson.sections
  if (!sections || !field) return
  if (section === 'items') {
    if (Array.isArray(sections.items?.columns)) {
      sections.items.columns = sections.items.columns.filter((col: any) => col.field !== field)
    }
    return
  }
  const block: any = sections[section]
  if (block && Array.isArray(block.items)) {
    block.items = block.items.filter((item: any) => item.field !== field)
  }
}

function toggleSectionField(section: string, field: string, checked: boolean) {
  saveSnapshot()
  if (checked) addFieldToSection(section, field)
  else removeFieldFromSection(section, field)
}

/**
 * 纸面拖放：把字段从页头/页尾/明细区拖到另一个区。
 * 页头/页尾之间是真的「移动」；从明细拖到页头/页尾是复制（明细列仍保留）。
 */
function onCanvasFieldDrop(payload: { field: string; sourceSection: string; targetSection: string }) {
  const { field, sourceSection, targetSection } = payload || {}
  if (!field || !targetSection) return
  saveSnapshot()
  const movable = ['pageHeader', 'docHeader', 'summary', 'pageFooter']
  if (sourceSection && sourceSection !== targetSection && movable.includes(sourceSection)) {
    removeFieldFromSection(sourceSection, field)
  }
  addFieldToSection(targetSection, field)
}

/** 勾选面板内部拖放：页头字段拖到页尾（或反过来）即换区 */
function onPickerDrop(event: DragEvent, targetSection: string) {
  event.preventDefault()
  const raw = event.dataTransfer?.getData('text/plain') || ''
  if (!raw) return
  let parsed: any = {}
  try {
    parsed = JSON.parse(raw)
  } catch {
    parsed = { field: raw }
  }
  if (!parsed?.field) return
  onCanvasFieldDrop({
    field: String(parsed.field),
    sourceSection: String(parsed.sourceSection || ''),
    targetSection,
  })
}

/** 字段勾选行拖拽：拖到纸面的页头/页尾/明细区可直接换区 */
function onFieldDragStart(event: DragEvent, section: string, field: string) {
  if (!event.dataTransfer) return
  event.dataTransfer.effectAllowed = 'copyMove'
  event.dataTransfer.setData('text/plain', JSON.stringify({ field, sourceSection: section }))
}

/** 添加函数列：字段可留空，值由表达式计算（如打印价格列但显示 0） */
function addFunctionColumn() {
  const items = templateJson.sections?.items
  if (!items) return
  saveSnapshot()
  if (!Array.isArray(items.columns)) items.columns = []
  items.columns.push({
    header: '函数列',
    field: '',
    width: 'auto',
    formatConfig: { type: 'expression', expression: '0' },
  })
  sectionEditKey.value = 'items'
  selectedEntry.value = { section: 'items', index: items.columns.length - 1, kind: 'column' }
}

function entryLabel(section: string, item: SectionEntry, idx: number) {
  if (isGridSection(section)) {
    return item.type === 'label'
      ? `文字：${item.content || '空'}`
      : `字段：${item.label || item.field || '未设置'}`
  }
  const type = item.type || 'label'
  if (type === 'pageNumber') return `页码 #{${idx + 1}}`
  if (type === 'field') return `字段：${item.label || item.field || '未设置'}`
  return `文字：${item.content || '空'}`
}

function entryTypeLabel(item: SectionEntry, section: string) {
  if (isGridSection(section)) return item.type === 'label' ? '文字' : '字段'
  const type = item.type || 'label'
  if (type === 'pageNumber') return '页码'
  return type === 'field' ? '字段' : '文字'
}

function numOr(value: any, fallback: number) {
  const n = Number(value)
  return Number.isFinite(n) ? n : fallback
}

/** 没填的值：null / undefined / 空串都算，落库时这类键直接省掉 */
function isEmptyValue(value: any) {
  return value === null || value === undefined || value === ''
}

// ── 初始化 ──────────────────────────────────────────────

/**
 * 统一的载入入口：路径参数（模板管理页的编辑）与 query（打印弹窗的另存）走同一套逻辑。
 * 自由布局、分区模板、标签画布都由 applySnapshot 按正文结构自动识别，不在这里各写一份。
 */
async function loadFromRoute() {
  const pathId = route.params.id
  const queryId = route.query.templateId
  const copyMode = route.query.mode === 'copy'
  const queryPageCode = route.query.pageCode
  templateLoadError.value = ''
  previewDocumentId.value = route.query.documentId ? String(route.query.documentId) : ''
  // 换模板时丢弃上一份分区快照，避免把 A 模板的结构恢复到 B 模板上
  sectionSnapshot = null

  if (pathId && pathId !== 'new') {
    // 模板管理页的「编辑」：直接改这套模板
    isEdit.value = true
    // 模板 id 是雪花值，后端以字符串下发；Number() 会丢精度，原样透传
    templateId.value = String(pathId)
    await loadTemplate(String(pathId))
  } else if (queryId) {
    // 从打印弹窗进来：先把当前模板正文读进来，再决定是「另存副本」还是「编辑」
    await loadTemplate(String(queryId))
    if (copyMode) {
      // 默认另存：用户基于当前模板微调，保存时创建新模板，不覆盖全租户共用的默认模板
      isEdit.value = false
      copySource.value = true
      templateId.value = null
      const baseName = String(templateName.value || '打印模板').replace(/（副本）$/, '')
      templateName.value = `${baseName}（副本）`
    } else {
      isEdit.value = true
      templateId.value = String(queryId)
    }
  } else if (queryPageCode) {
    // 空态里的「打开设计器」：新模板先带上当前页面编码
    pageCode.value = String(queryPageCode)
    await loadTemplateOptions()
    savedSignature.value = buildTemplateJson()
  }
}

let designerMounted = false

onMounted(async () => {
  designerMounted = true
  await loadFromRoute()
  document.addEventListener('keydown', handleKeydown)
  document.addEventListener('click', handleGlobalClick)
})

onUnmounted(() => {
  designerMounted = false
  document.removeEventListener('keydown', handleKeydown)
  document.removeEventListener('click', handleGlobalClick)
})

// 设计器已经打开时再换模板（路由 query 变化）也要重新载入，而不是停在上一份内容
watch(
  () => [route.params.id, route.query.templateId, route.query.mode, route.query.pageCode, route.query.documentId],
  () => {
    if (designerMounted) loadFromRoute()
  },
)

/**
 * 模板正文可能是 JSON 字符串（列表接口）或已解析对象（详情接口的 JSONB）。
 * 生产级的前端不能假设只有一种形态：两种都接，解析失败给出可读错误。
 */
function parseTemplateContent(raw: any): Record<string, any> {
  if (raw === null || raw === undefined || raw === '') return {}
  if (typeof raw === 'string') {
    const parsed = JSON.parse(raw)
    return parsed && typeof parsed === 'object' ? parsed : {}
  }
  if (typeof raw === 'object') return raw
  throw new Error('模板正文格式不支持：' + typeof raw)
}

async function loadTemplate(id: number | string) {
  templateLoading.value = true
  templateLoadError.value = ''
  try {
    const res: any = await printingApi.getTemplate(id)
    // 全局 request 拦截器已经把 ApiResponse.data 解包了；兼容两种返回形态，避免再次误判“模板不存在”
    const row: any = res?.data ?? res
    if (!row || !row.templateName) throw new Error('模板不存在或无权查看')
    templateName.value = row.templateName
    pageCode.value = row.pageCode
    currentTemplateStatus.value = row.status || ''
    // 先解析再套用：解析失败要停在错误提示，而不是静默把画布清空
    const parsed = parseTemplateContent(row.templateJson)
    applySnapshot(parsed, row)
    await loadTemplateOptions()
    savedSignature.value = buildTemplateJson()
  } catch (e: any) {
    templateLoadError.value = '加载模板失败：' + (e?.message || '未知错误')
    message.error(templateLoadError.value)
  } finally {
    templateLoading.value = false
  }
}

/** 载入「当前页面 + 场景」下的模板列表，供设计器顶部切换 */
async function loadTemplateOptions() {
  if (!pageCode.value) {
    templateOptions.value = []
    return
  }
  templatesLoading.value = true
  try {
    const res: any = await printingApi.getTemplates({
      page: 1,
      size: 200,
      pageCode: pageCode.value,
      scene: scene.value,
      ...(templateMode.value === 'LABEL' ? { templateMode: 'LABEL' } : {}),
    })
    const records: any[] = res?.records || res?.data?.records || []
    const wantLabel = templateMode.value === 'LABEL'
    templateOptions.value = records
      .filter((t: any) => wantLabel
        ? t.templateMode === 'LABEL' || (!t.templateMode && LABEL_SCENES.includes(t.scene))
        : t.templateMode !== 'LABEL')
      .map((t: any) => ({
        value: String(t.templateId),
        status: t.status,
        isDefault: t.isDefault === true,
        label: [
          t.templateName || '未命名模板',
          t.status === 'PUBLISHED' ? '已发布' : t.status === 'DRAFT' ? '草稿' : t.status,
          t.isDefault ? '默认' : '',
        ].filter(Boolean).join(' · '),
      }))
  } catch (e) {
    console.warn('[设计器] 模板列表加载失败', e)
    templateOptions.value = []
  } finally {
    templatesLoading.value = false
  }
}

function isDirty(): boolean {
  if (!savedSignature.value) return false
  try {
    return buildTemplateJson() !== savedSignature.value
  } catch {
    return true
  }
}

function confirmDiscard(): Promise<boolean> {
  return new Promise((resolve) => {
    Modal.confirm({
      title: '放弃未保存的修改？',
      content: '切换模板会丢失当前未保存的修改，是否继续？',
      okText: '继续切换',
      cancelText: '留在当前模板',
      onOk: () => resolve(true),
      onCancel: () => resolve(false),
    })
  })
}

/** 顶部模板下拉：选中即编辑该模板 */
async function onTemplateSwitch(value: any) {
  const nextId = value === undefined || value === null ? '' : String(value)
  if (!nextId || nextId === String(templateId.value || '')) return
  if (isDirty() && !(await confirmDiscard())) return
  const picked = templateOptions.value.find((opt) => opt.value === nextId)
  // 已发布模板不能被原地改：打开为「编辑副本」，原模板继续服务线上打印；
  // 副本保存/发布后才产生新版本（与业界 Save Draft → Publish 一致）。
  const editingCopy = picked?.status === 'PUBLISHED'
  if (editingCopy) {
    message.info('已基于已发布模板打开编辑副本：原模板保持不变，发布副本后才会影响新的打印')
  }
  await router.replace({
    path: '/printing/designer',
    query: {
      templateId: nextId,
      mode: editingCopy ? 'copy' : 'edit',
      pageCode: pageCode.value,
      ...(previewDocumentId.value ? { documentId: previewDocumentId.value } : {}),
    },
  })
}

/**
 * 把 templateJson 复原成出厂状态。
 * 必须把所有键清干净：两个模式互相切换、以及套用撤销快照时，
 * 靠它免得上一份的内容（自由布局的 marginTop、分区模板的 sections 等）残留下来互相打架。
 */
function resetTemplateJson() {
  for (const key of Object.keys(templateJson)) {
    delete templateJson[key]
  }
  templateJson.paperSize = defaultTemplateJson.paperSize
  templateJson.paperWidth = defaultTemplateJson.paperWidth
  templateJson.paperHeight = defaultTemplateJson.paperHeight
  templateJson.marginTop = defaultTemplateJson.marginTop
  templateJson.marginBottom = defaultTemplateJson.marginBottom
  templateJson.marginLeft = defaultTemplateJson.marginLeft
  templateJson.marginRight = defaultTemplateJson.marginRight
  templateJson.components = []
}

/**
 * 套用一份模板正文。
 * 用 Object.assign 合并会留下上一次的脏键（比如自由布局的 marginTop 混进分区模板），
 * 所以先复原再按模式显式赋值。
 */
function applySnapshot(templateJsonText: any, dbRow?: any) {
  let parsed: any = {}
  try {
    parsed = parseTemplateContent(templateJsonText)
  } catch (e: any) {
    // 撤销/重做快照理论上都是合法 JSON；真坏了就保留现状，不静默清空
    console.warn('[设计器] 模板正文解析失败', e)
    return
  }
  resetTemplateJson()

  // 场景与渲染模式：数据库列优先，其次模板正文，最后按场景推断。
  // 旧模板没有这两个字段时默认 DOC + PAGE，保证原有整页模板行为不变。
  // 撤销/重做时 dbRow 为空：快照里带了 scene/templateMode，缺省则沿用当前值
  const nextScene = (dbRow?.scene || parsed.scene || scene.value || 'DOC') as PrintScene
  scene.value = nextScene
  const modeFromData = dbRow?.templateMode || parsed.templateMode
  const labelMode = modeFromData === 'LABEL'
    || (!modeFromData && templateMode.value === 'LABEL')
    || LABEL_SCENES.includes(nextScene)
  templateMode.value = labelMode ? 'LABEL' : 'PAGE'

  const fallbackPaper = labelMode
    ? (SCENE_DEFAULT_PAPER[nextScene] || { width: 100, height: 50 })
    : { width: 210, height: 297 }

  templateJson.paperSize = parsed.paperSize || (labelMode ? 'CUSTOM' : 'A4')
  templateJson.paperWidth = numOr(parsed.paperWidth, numOr(dbRow?.paperWidth, fallbackPaper.width))
  templateJson.paperHeight = numOr(parsed.paperHeight, numOr(dbRow?.paperHeight, fallbackPaper.height))

  // 设计器不认、但引擎要用的顶层键（套打偏移 offsetX/offsetY、水印、公章、辅助线等）原样保留
  const knownKeys = new Set([
    'paperSize', 'paperWidth', 'paperHeight',
    'marginTop', 'marginBottom', 'marginLeft', 'marginRight',
    'components', 'sections', 'margin', 'version', 'scene', 'templateMode',
  ])
  const copyUnknownKeys = () => {
    for (const [key, value] of Object.entries(parsed)) {
      if (!knownKeys.has(key)) templateJson[key] = value
    }
  }

  if (templateMode.value === 'LABEL') {
    templateJson.version = 3
    templateJson.components = Array.isArray(parsed.components)
      ? parsed.components.map(normalizeLabelComponent)
      : []
    // 标签没有页边距概念，默认 0；保留显式配置以兼容历史数据
    templateJson.marginTop = numOr(parsed.marginTop, numOr(dbRow?.marginTop, 0))
    templateJson.marginBottom = numOr(parsed.marginBottom, numOr(dbRow?.marginBottom, 0))
    templateJson.marginLeft = numOr(parsed.marginLeft, numOr(dbRow?.marginLeft, 0))
    templateJson.marginRight = numOr(parsed.marginRight, numOr(dbRow?.marginRight, 0))
    templateJson.guides = {
      h: Array.isArray(parsed.guides?.h) ? parsed.guides.h.filter((n: any) => Number.isFinite(Number(n))) : [],
      v: Array.isArray(parsed.guides?.v) ? parsed.guides.v.filter((n: any) => Number.isFinite(Number(n))) : [],
    }
    templateJson.gridSize = numOr(parsed.gridSize, 2)
    copyUnknownKeys()
    designerMode.value = 'free'
  } else if (parsed.sections && typeof parsed.sections === 'object') {
    templateJson.version = 2
    templateJson.sections = normalizeSections(parsed.sections)
    templateJson.margin = {
      top: numOr(parsed.margin?.top, numOr(dbRow?.marginTop, 10)),
      bottom: numOr(parsed.margin?.bottom, numOr(dbRow?.marginBottom, 10)),
      left: numOr(parsed.margin?.left, numOr(dbRow?.marginLeft, 10)),
      right: numOr(parsed.margin?.right, numOr(dbRow?.marginRight, 10)),
    }
    copyUnknownKeys()
    designerMode.value = 'section'
    sectionEditKey.value = 'items'
  } else {
    // 整页自由布局保持原有数据结构，不做标签字段归一化，避免影响历史模板
    templateJson.components = Array.isArray(parsed.components) ? parsed.components : []
    templateJson.marginTop = numOr(parsed.marginTop, numOr(dbRow?.marginTop, 10))
    templateJson.marginBottom = numOr(parsed.marginBottom, numOr(dbRow?.marginBottom, 10))
    templateJson.marginLeft = numOr(parsed.marginLeft, numOr(dbRow?.marginLeft, 10))
    templateJson.marginRight = numOr(parsed.marginRight, numOr(dbRow?.marginRight, 10))
    templateJson.guides = {
      h: Array.isArray(parsed.guides?.h) ? parsed.guides.h : [],
      v: Array.isArray(parsed.guides?.v) ? parsed.guides.v : [],
    }
    templateJson.gridSize = numOr(parsed.gridSize, 2)
    copyUnknownKeys()
    designerMode.value = 'free'
  }

  selectedIndex.value = -1
  activeLayerIndex.value = -1
  selectedIndices.value = []
  selectedEntry.value = null
}

/**
 * 标签组件归一化：
 * - 引擎侧矩形没有独立类型，保存时用 label + shape=rect，这里还原成 rect
 * - 旧数据没写 style 时把顶层字号等补到 style，保证前后端看到的一致
 */
function normalizeLabelComponent(raw: any): LabelComponent {
  const comp = { ...(raw || {}) } as LabelComponent
  comp.type = (raw?.type === 'label' && raw?.shape === 'rect' ? 'rect' : (raw?.type || 'label')) as LabelComponent['type']
  comp.x = numOr(comp.x, 0)
  comp.y = numOr(comp.y, 0)
  comp.w = numOr(comp.w, 20)
  comp.h = numOr(comp.h, 5)
  const style = raw?.style || {}
  if (style.fontSize && comp.fontSize === undefined) comp.fontSize = Number(style.fontSize) || 10
  if (style.fontWeight && comp.fontWeight === undefined) comp.fontWeight = style.fontWeight
  if (style.textAlign && comp.textAlign === undefined) comp.textAlign = style.textAlign
  if (style.color && comp.color === undefined) comp.color = style.color
  if (style.fontFamily && comp.fontFamily === undefined) comp.fontFamily = style.fontFamily
  if (style.backgroundColor && comp.backgroundColor === undefined) comp.backgroundColor = style.backgroundColor
  if (style.border && comp.border === undefined) comp.border = true
  return comp
}

/** 补齐五个区的默认值，保留模板里的未知键（比如数据定列的 columnsFrom） */
function normalizeSections(raw: any): PrintTemplateSections {
  const src = raw && typeof raw === 'object' ? raw : {}
  const flow = (key: string, def: PrintFlowSection): PrintFlowSection => {
    const b = src[key] && typeof src[key] === 'object' ? src[key] : {}
    return {
      ...b,
      repeat: b.repeat !== false,
      items: Array.isArray(b.items) ? b.items : def.items,
    }
  }
  const grid = (key: string, def: PrintGridSection): PrintGridSection => {
    const b = src[key] && typeof src[key] === 'object' ? src[key] : {}
    return {
      ...b,
      columns: numOr(b.columns, 12),
      labelSpan: numOr(b.labelSpan, 1),
      // 引擎口径：栅格区只有显式 border:true 才画线（默认 false，见 FormatEngineImpl.renderFieldGrid）
      border: b.border === true,
      items: Array.isArray(b.items) ? b.items : def.items,
    }
  }
  const it = src.items && typeof src.items === 'object' ? src.items : {}
  return {
    pageHeader: flow('pageHeader', defaultSections().pageHeader!),
    docHeader: grid('docHeader', defaultSections().docHeader!),
    items: {
      ...it,
      field: it.field || 'items',
      columns: Array.isArray(it.columns) ? it.columns : [],
      repeatHeader: it.repeatHeader !== false,
      rowsPerPage: numOr(it.rowsPerPage, 0),
      rowHeight: numOr(it.rowHeight, 8),
      fillBlankRows: it.fillBlankRows === true,
      emptyWhenNoData: it.emptyWhenNoData !== false,
      totalLabel: it.totalLabel || '合计',
      border: it.border !== false,
    },
    summary: grid('summary', defaultSections().summary!),
    pageFooter: flow('pageFooter', defaultSections().pageFooter!),
  }
}

/** 分区模板的出厂样子：各区先放一两个示例条目，让人看得出该往哪填 */
function defaultSections(): PrintTemplateSections {
  return {
    pageHeader: {
      repeat: true,
      height: 16,
      items: [
        { type: 'label', content: '单据标题', style: { textAlign: 'center', fontSize: '18px', fontWeight: 'bold' } },
      ],
    },
    docHeader: {
      columns: 12,
      labelSpan: 1,
      border: true,
      items: [
        { type: 'field', label: '单据编号', field: '', span: 6 },
        { type: 'field', label: '单据日期', field: '', span: 6 },
      ],
    },
    items: {
      field: 'items',
      repeatHeader: true,
      rowsPerPage: 0,
      rowHeight: 8,
      fillBlankRows: false,
      emptyWhenNoData: true,
      totalLabel: '合计',
      border: true,
      columns: [],
    },
    summary: { columns: 12, labelSpan: 1, border: true, items: [] },
    pageFooter: {
      repeat: true,
      position: 'bottom',
      items: [
        { type: 'label', content: '制单：________　审核：________' },
        { type: 'pageNumber', format: '第{0}页 / 共{1}页' },
      ],
    },
  }
}

// ── 字段清单（后端装配器采样，供字段选择下拉） ──────────────────
const headFieldOptions = ref<Array<{ value: string; label?: string }>>([])
const itemFieldOptions = ref<Array<{ value: string; label?: string }>>([])
/** 原始字段清单（带类型），预览造示例数据用 */
const headFieldsRaw = ref<PrintPageField[]>([])
const itemFieldsRaw = ref<PrintPageField[]>([])
/** 后端是否真的采样到了字段；没采样到就不做「未知字段」判断，避免误报 */
const pageFieldsSampled = ref(false)

async function loadPageFields() {
  if (!pageCode.value) {
    clearPageFields()
    return
  }
  try {
    const res: any = await printingApi.getPageFields(pageCode.value)
    const data: any = res?.data ?? res
    headFieldsRaw.value = data?.fields || []
    itemFieldsRaw.value = data?.itemFields || []
    pageFieldsSampled.value = data?.sampled === true
      && (headFieldsRaw.value.length + itemFieldsRaw.value.length > 0)
    // 下拉里显示「客户编号 [customerCode]」：用户按业务名找字段，仍能看到绑定代码
    headFieldOptions.value = headFieldsRaw.value.map((f) => ({
      value: f.field,
      label: printFieldOptionLabel(f.field),
    }))
    itemFieldOptions.value = itemFieldsRaw.value.map((f) => ({
      value: f.field,
      label: printFieldOptionLabel(f.field),
    }))
  } catch {
    // 拿不到清单不阻塞设计：下拉为空时仍可手输字段名（兼容历史模板）
    clearPageFields()
  }
}

function clearPageFields() {
  headFieldOptions.value = []
  itemFieldOptions.value = []
  headFieldsRaw.value = []
  itemFieldsRaw.value = []
  pageFieldsSampled.value = false
}

watch(pageCode, loadPageFields)

/** 下拉按子串过滤，同时允许输入清单外的字段名 */
function filterFieldOption(input: string, option: { value: string }) {
  return option.value.toLowerCase().includes(input.toLowerCase())
}

/** 撤销快照：把场景与模式一并存进来，撤销后不会从标签画布掉回整页 */
function snapshotJson() {
  return JSON.stringify({
    ...templateJson,
    scene: scene.value,
    templateMode: templateMode.value,
  })
}

function saveSnapshot() {
  undoStack.value.push(snapshotJson())
  if (undoStack.value.length > 50) undoStack.value.shift()
  redoStack.value = []
}

function undo() {
  if (undoStack.value.length === 0) return
  redoStack.value.push(snapshotJson())
  const prev = undoStack.value.pop()!
  applySnapshot(prev)
}

function redo() {
  if (redoStack.value.length === 0) return
  undoStack.value.push(snapshotJson())
  const next = redoStack.value.pop()!
  applySnapshot(next)
}

// ── 缩放 ────────────────────────────────────────────────

function setZoom(level: number) {
  zoomLevel.value = level
}

// ── 组件选择 ────────────────────────────────────────────

function selectComponent(idx: number, event: MouseEvent) {
  event.stopPropagation()
  selectedIndex.value = idx
  activeLayerIndex.value = idx
}

function deselectAll() {
  selectedIndex.value = -1
  if (isLabelMode.value) selectedIndices.value = []
  contextMenuVisible.value = false
}

// ── 拖放 ────────────────────────────────────────────────

function onDragStart(event: DragEvent, compType: typeof componentTypes[0]) {
  event.dataTransfer?.setData('text/plain', compType.type)
}

function onDrop(event: DragEvent) {
  // 分区模板没有坐标概念，内容一律在分区面板里加；标签画布由 LabelCanvas 自己接收拖放
  if (isSectionMode.value || isLabelMode.value) return
  const type = event.dataTransfer?.getData('text/plain')
  if (!type) return

  const rect = (event.currentTarget as HTMLElement).getBoundingClientRect()
  const scale = zoomLevel.value / 100
  const pxPerMm = 3.75 * scale
  const x = Math.round((event.clientX - rect.left - templateJson.marginLeft * pxPerMm) / pxPerMm)
  const y = Math.round((event.clientY - rect.top - templateJson.marginTop * pxPerMm) / pxPerMm)

  saveSnapshot()

  const newComp: DesignerComponent = {
    type,
    x: Math.max(0, snapMm(x)),
    y: Math.max(0, snapMm(y)),
    w: type === 'line' ? 150 : 50,
    h: type === 'line' ? 1 : 20,
    fontSize: 12,
    fontWeight: 'normal',
    textAlign: 'left',
  }

  if (type === 'label') newComp.content = '新标签'
  if (type === 'field') newComp.field = 'fieldName'
  if (type === 'table') {
    newComp.columns = [{ header: '列1', field: 'col1' }]
    newComp.w = 150
    newComp.h = 50
    newComp.border = true
  }
  if (type === 'image') {
    newComp.w = 60
    newComp.h = 60
  }

  templateJson.components.push(newComp)
  selectedIndex.value = templateJson.components.length - 1
}

// ── 拖拽移动 ────────────────────────────────────────────

let dragState: { idx: number; startX: number; startY: number; compX: number; compY: number } | null = null
let resizeState: { idx: number; startX: number; startY: number; compW: number; compH: number } | null = null
/** 自由布局内部剪贴板 */
let clipboardComponent: DesignerComponent | null = null

function snapMm(value: number): number {
  return snapToGrid.value ? Math.round(value / FREE_GRID_MM) * FREE_GRID_MM : value
}

function onComponentMouseDown(idx: number, event: any) {
  if (event.button !== 0) return
  const comp = templateJson.components[idx]
  dragState = {
    idx,
    startX: event.clientX,
    startY: event.clientY,
    compX: comp.x,
    compY: comp.y,
  }
  document.addEventListener('mousemove', onDragMove)
  document.addEventListener('mouseup', onDragEnd)
}

function onDragMove(event: MouseEvent) {
  if (!dragState) return
  const scale = zoomLevel.value / 100
  const pxPerMm = 3.75 * scale
  const comp = templateJson.components[dragState.idx]
  comp.x = Math.max(0, snapMm(dragState.compX + (event.clientX - dragState.startX) / pxPerMm))
  comp.y = Math.max(0, snapMm(dragState.compY + (event.clientY - dragState.startY) / pxPerMm))
}

function onDragEnd() {
  if (dragState) {
    saveSnapshot()
    dragState = null
  }
  document.removeEventListener('mousemove', onDragMove)
  document.removeEventListener('mouseup', onDragEnd)
}

// ── 调整大小 ────────────────────────────────────────────

function startResize(event: MouseEvent, idx: number) {
  const comp = templateJson.components[idx]
  resizeState = {
    idx,
    startX: event.clientX,
    startY: event.clientY,
    compW: comp.w,
    compH: comp.h,
  }
  document.addEventListener('mousemove', onResizeMove)
  document.addEventListener('mouseup', onResizeEnd)
}

function onResizeMove(event: MouseEvent) {
  if (!resizeState) return
  const scale = zoomLevel.value / 100
  const pxPerMm = 3.75 * scale
  const comp = templateJson.components[resizeState.idx]
  comp.w = Math.max(10, snapMm(resizeState.compW + (event.clientX - resizeState.startX) / pxPerMm))
  comp.h = Math.max(5, snapMm(resizeState.compH + (event.clientY - resizeState.startY) / pxPerMm))
}

function onResizeEnd() {
  if (resizeState) {
    saveSnapshot()
    resizeState = null
  }
  document.removeEventListener('mousemove', onResizeMove)
  document.removeEventListener('mouseup', onResizeEnd)
}

watch(selectedIndex, (idx) => {
  if (idx >= 0) {
    // Re-bind drag for newly selected component
    nextTick(() => {
      // The @mousedown.stop is already bound in template
    })
  }
})

// ── 上下文菜单 ──────────────────────────────────────────

function onContextMenu(event: MouseEvent, idx: number) {
  event.preventDefault()
  contextMenuIdx.value = idx
  contextMenuPos.value = { x: event.clientX, y: event.clientY }
  contextMenuVisible.value = true
}

function onContextMenuClick({ key }: { key: string }) {
  const idx = contextMenuIdx.value
  if (idx < 0) return

  switch (key) {
    case 'delete':
      deleteComponent(idx)
      break
    case 'duplicate':
      duplicateComponent(idx)
      break
    case 'bringFront': {
      const comp = templateJson.components.splice(idx, 1)[0]
      templateJson.components.push(comp)
      saveSnapshot()
      break
    }
    case 'sendBack': {
      const comp = templateJson.components.splice(idx, 1)[0]
      templateJson.components.unshift(comp)
      saveSnapshot()
      break
    }
  }
  contextMenuVisible.value = false
}

function handleGlobalClick() {
  contextMenuVisible.value = false
}

function handleKeydown(event: KeyboardEvent) {
  const target = event.target as HTMLElement | null
  const tag = target?.tagName
  const inEditor = tag === 'INPUT' || tag === 'TEXTAREA' || (target as any)?.isContentEditable
  const key = event.key.toLowerCase()

  // Ctrl+S 在设计器里始终是保存，不弹浏览器「保存网页」
  if (event.ctrlKey && key === 's') {
    event.preventDefault()
    handleSaveDraft()
    return
  }
  // 输入框内的撤销/删除/方向键交给浏览器，不能顺手改画布
  if (inEditor) return

  if (event.ctrlKey && key === 'z') {
    event.preventDefault()
    undo()
    return
  }
  if (event.ctrlKey && key === 'y') {
    event.preventDefault()
    redo()
    return
  }

  const freeMode = !isSectionMode.value && !isLabelMode.value
  if (freeMode && event.ctrlKey && key === 'c' && selectedIndex.value >= 0) {
    event.preventDefault()
    clipboardComponent = deepClone(templateJson.components[selectedIndex.value])
    message.success('已复制组件')
    return
  }
  if (freeMode && event.ctrlKey && key === 'v' && clipboardComponent) {
    event.preventDefault()
    saveSnapshot()
    const pasted = deepClone(clipboardComponent)
    pasted.x = Math.max(0, (pasted.x || 0) + 5)
    pasted.y = Math.max(0, (pasted.y || 0) + 5)
    templateJson.components.push(pasted)
    selectedIndex.value = templateJson.components.length - 1
    activeLayerIndex.value = selectedIndex.value
    return
  }
  if (freeMode && event.ctrlKey && key === 'd' && selectedIndex.value >= 0) {
    event.preventDefault()
    duplicateComponent(selectedIndex.value)
    return
  }
  if (freeMode && selectedIndex.value >= 0
    && ['arrowleft', 'arrowright', 'arrowup', 'arrowdown'].includes(key)) {
    event.preventDefault()
    saveSnapshot()
    const step = event.shiftKey ? 5 : 1
    const comp = templateJson.components[selectedIndex.value]
    if (key === 'arrowleft') comp.x = Math.max(0, comp.x - step)
    if (key === 'arrowright') comp.x += step
    if (key === 'arrowup') comp.y = Math.max(0, comp.y - step)
    if (key === 'arrowdown') comp.y += step
    return
  }
  if (event.key === 'Escape') {
    selectedEntry.value = null
    selectedIndex.value = -1
    activeLayerIndex.value = -1
    selectedIndices.value = []
    return
  }
  if (event.key === 'Delete') {
    if (isSectionMode.value) {
      if (selectedEntry.value) deleteSelectedEntry()
    } else if (isLabelMode.value) {
      if (selectedIndices.value.length) deleteLabelSelection()
    } else if (selectedIndex.value >= 0) {
      deleteComponent(selectedIndex.value)
    }
  }
}

// ── 组件操作 ────────────────────────────────────────────

function deleteComponent(idx: number) {
  if (idx < 0 || idx >= templateJson.components.length) return
  saveSnapshot()
  templateJson.components.splice(idx, 1)
  if (selectedIndex.value === idx) selectedIndex.value = -1
  if (selectedIndex.value > idx) selectedIndex.value--
}

function duplicateComponent(idx: number) {
  saveSnapshot()
  const comp = JSON.parse(JSON.stringify(templateJson.components[idx]))
  comp.y += 10
  comp.x += 10
  templateJson.components.push(comp)
  selectedIndex.value = templateJson.components.length - 1
}

// ── 表格列编辑 ──────────────────────────────────────────

function addColumn() {
  if (!selectedComponent.value) return
  if (!selectedComponent.value.columns) selectedComponent.value.columns = []
  selectedComponent.value.columns.push({ header: '新列', field: 'newField' })
}

function removeColumn(idx: number) {
  if (!selectedComponent.value?.columns) return
  selectedComponent.value.columns.splice(idx, 1)
}

// ── 属性变更 ────────────────────────────────────────────

function onPropChange() {
  saveSnapshot()
}

/** 自由布局的格式字段既可能是旧表达式字符串，也可能是分区转换来的对象；输入框只显示文本 */
function formatConfigInput(value: string | Record<string, any> | undefined): string {
  if (value === undefined || value === null) return ''
  if (typeof value !== 'object') return String(value)
  // 表达式对象直接展示表达式本体，编辑体验与旧版一致
  if (value.type === 'expression' && value.expression) return String(value.expression)
  return JSON.stringify(value)
}

function onFormatConfigInput(value: string) {
  if (!selectedComponent.value) return
  const text = value.trim()
  if (!text) {
    delete selectedComponent.value.formatConfig
  } else if (text.startsWith('{')) {
    try {
      selectedComponent.value.formatConfig = JSON.parse(text)
    } catch {
      selectedComponent.value.formatConfig = text
    }
  } else {
    // 引擎的 free layout 只认对象形式的 formatConfig；裸表达式包成 expression
    selectedComponent.value.formatConfig = { type: 'expression', expression: text }
  }
  onPropChange()
}

function onLayerSelect(idx: number) {
  selectedIndex.value = idx
  if (isLabelMode.value) selectedIndices.value = idx >= 0 ? [idx] : []
}

// ── 标签画布 ────────────────────────────────────────────

/** 新建模板切换场景：DOC → PAGE，标签场景 → LABEL，并按场景给默认纸型 */
function onSceneChange(value: any) {
  const next = value as PrintScene
  saveSnapshot()
  scene.value = next
  selectedIndex.value = -1
  selectedIndices.value = []

  if (LABEL_SCENES.includes(next)) {
    templateMode.value = 'LABEL'
    designerMode.value = 'free'
    // 标签模板不使用分区结构，切换时清掉，避免保存出两套配置
    delete templateJson.sections
    delete templateJson.margin
    templateJson.version = 3
    const preset = SCENE_DEFAULT_PAPER[next] || { width: 100, height: 50 }
    templateJson.paperSize = 'CUSTOM'
    templateJson.paperWidth = preset.width
    templateJson.paperHeight = preset.height
    templateJson.marginTop = 0
    templateJson.marginBottom = 0
    templateJson.marginLeft = 0
    templateJson.marginRight = 0
    if (!templateJson.guides) templateJson.guides = emptyGuides()
    if (!Number.isFinite(Number(templateJson.gridSize))) templateJson.gridSize = 2
    // 标签画布没有表格组件，切场景时把已存在的表格移除（内容本来也无法在标签里排版）
    const hasTable = templateJson.components.some((c) => c.type === 'table')
    if (hasTable) {
      templateJson.components = templateJson.components.filter((c) => c.type !== 'table')
      message.info('标签画布不支持表格组件，已移除表格；整页明细请另建 DOC 模板。')
    }
  } else {
    templateMode.value = 'PAGE'
    templateJson.paperSize = 'A4'
    templateJson.paperWidth = 210
    templateJson.paperHeight = 297
    templateJson.marginTop = 10
    templateJson.marginBottom = 10
    templateJson.marginLeft = 10
    templateJson.marginRight = 10
    delete templateJson.guides
    delete templateJson.gridSize
  }
  // 场景变了，模板列表的筛选条件（DOC / 标签）也随之变化
  void loadTemplateOptions()
}

/** 标签纸预设（工具栏与属性面板共用） */
function applyLabelPreset(value: any) {
  const preset = LABEL_PRESETS.find((p) => p.label === value)
  if (!preset) return
  saveSnapshot()
  templateJson.paperSize = 'CUSTOM'
  templateJson.paperWidth = preset.width
  templateJson.paperHeight = preset.height
  templateJson.marginTop = 0
  templateJson.marginBottom = 0
  templateJson.marginLeft = 0
  templateJson.marginRight = 0
}

function onLabelSelect(list: number[]) {
  selectedIndices.value = list
  const last = list.length ? list[list.length - 1] : -1
  selectedIndex.value = last
  activeLayerIndex.value = last
}

function onGuidesChange(guides: LabelGuides) {
  templateJson.guides = {
    h: [...(guides.h || [])],
    v: [...(guides.v || [])],
  }
}

function onGridSizeChange(value: number) {
  templateJson.gridSize = Number(value) || 2
}

/** 从左侧拖入标签组件：坐标由 LabelCanvas 换算成 mm */
function onLabelDrop(payload: { type: string; x: number; y: number }) {
  saveSnapshot()
  const comp = defaultLabelComponent(payload.type as LabelComponent['type'], payload.x, payload.y)
  comp.x = Math.max(0, Math.min(comp.x, numOr(templateJson.paperWidth, 100) - comp.w))
  comp.y = Math.max(0, Math.min(comp.y, numOr(templateJson.paperHeight, 50) - comp.h))
  templateJson.components.push(comp)
  const idx = templateJson.components.length - 1
  selectedIndices.value = [idx]
  selectedIndex.value = idx
  activeLayerIndex.value = idx
}

function deleteLabelSelection() {
  if (!selectedIndices.value.length) return
  saveSnapshot()
  const indices = [...selectedIndices.value].sort((a, b) => b - a)
  for (const idx of indices) {
    if (idx >= 0 && idx < templateJson.components.length) templateJson.components.splice(idx, 1)
  }
  selectedIndices.value = []
  selectedIndex.value = -1
  activeLayerIndex.value = -1
}

/** 左侧「删除选中组件」按钮：按当前模式走不同分支 */
function deleteCurrentSelection() {
  if (isLabelMode.value) {
    deleteLabelSelection()
  } else if (selectedIndex.value >= 0) {
    deleteComponent(selectedIndex.value)
  }
}

// ── 分区模板：模式切换与条目操作 ────────────────────────

function deepClone<T>(value: T): T {
  return JSON.parse(JSON.stringify(value)) as T
}

/**
 * 分区模板 → 自由布局组件（近似转换）。
 *
 * 两种模板的排版模型不同：分区是「五个区 + 自动分页/栅格」，自由布局是绝对坐标，
 * 不可能无损转换。这里按纸张和页边距把页眉、单据头、明细表、合计、页脚依次铺开，
 * 保证切换后不是一片空白、字段和列仍可继续编辑；位置用户可以再拖。
 */
function sectionsToFreeComponents(
  sections: PrintTemplateSections,
  paper: { width: number; height: number },
  margin: { top: number; right: number; bottom: number; left: number },
): DesignerComponent[] {
  const comps: DesignerComponent[] = []
  const contentW = Math.max(20, paper.width - margin.left - margin.right)
  const contentH = Math.max(20, paper.height - margin.top - margin.bottom)
  const lineH = 6
  let y = margin.top

  const entryStyle = (item: SectionEntry) => {
    const st = (item?.style || {}) as Record<string, any>
    // style.fontSize 可能是 '18px' 或 18；设计器顶层字号要数字
    const fontSize = Number.parseFloat(String(st.fontSize ?? ''))
    return {
      fontSize: Number.isFinite(fontSize) ? fontSize : undefined,
      fontWeight: st.fontWeight,
      textAlign: st.textAlign,
      // 后端自由布局从 style 白名单读样式，顶层字段只服务于设计器显示
      style: { ...st },
    }
  }

  const pushEntry = (item: SectionEntry, x: number, w: number, top: number, h: number) => {
    const type = item?.type || 'label'
    const common = { x, y: top, w, h, ...entryStyle(item) }
    if (type === 'label') {
      comps.push({ type: 'label', content: item.content || '', ...common })
      return
    }
    if (type === 'field') {
      const labelText = item.label ? `${item.label}：` : ''
      const labelW = labelText ? Math.min(20, Math.max(8, w * 0.35)) : 0
      if (labelText) {
        comps.push({ type: 'label', content: labelText, textAlign: 'right', ...common, w: labelW })
      }
      comps.push({
        type: 'field',
        field: item.field || '',
        formatConfig: item.formatConfig,
        ...common,
        x: x + labelW,
        w: Math.max(4, w - labelW),
      })
      return
    }
    if (type === 'pageNumber') {
      comps.push({ type: 'label', content: '第 页 / 共 页', ...common })
      return
    }
    if (type === 'image') {
      comps.push({ type: 'image', src: item.src || '', ...common })
      return
    }
    if (type === 'barcode' || type === 'qrcode') {
      comps.push({
        type,
        field: item.field || '',
        barcodeFormat: item.barcodeFormat,
        ...common,
      })
      return
    }
    comps.push({ type: 'label', content: item.content || item.field || '', ...common })
  }

  const pushFlow = (section: PrintFlowSection | undefined) => {
    for (const item of section?.items || []) {
      pushEntry(item, margin.left, contentW, y, lineH)
      y += lineH + 1
    }
  }

  const pushGrid = (section: PrintGridSection | undefined) => {
    const items = section?.items || []
    if (!items.length) return
    const cols = Math.max(1, Number(section?.columns) || 12)
    const cellW = contentW / cols
    let used = 0
    let rowTop = y
    for (const item of items) {
      const span = Math.max(1, Math.min(cols, Number(item.span) || 1))
      if (used > 0 && used + span > cols) {
        y += lineH + 1
        used = 0
        rowTop = y
      }
      pushEntry(item, margin.left + used * cellW, cellW * span, rowTop, lineH)
      used += span
      if (used >= cols) {
        y += lineH + 1
        used = 0
        rowTop = y
      }
    }
    if (used > 0) y += lineH + 1
  }

  pushFlow(sections.pageHeader)
  pushGrid(sections.docHeader)

  const items = sections.items
  if (items && (items.columns || []).length) {
    const tableY = y
    const remaining = Math.max(20, contentH - (tableY - margin.top))
    const tableH = Math.max(28, Math.min(90, remaining * 0.5))
    comps.push({
      type: 'table',
      x: margin.left,
      y: tableY,
      w: contentW,
      h: tableH,
      field: items.field || 'items',
      columns: (items.columns || []).map((col: any) => ({
        header: col.header || '',
        field: col.field || '',
        ...(col.width ? { width: col.width } : {}),
      })),
    })
    y = tableY + tableH + 2
  }

  pushGrid(sections.summary)

  const footer = sections.pageFooter
  if (footer?.items?.length) {
    const footerH = footer.items.length * (lineH + 1)
    const footerTop = footer.position === 'flow'
      ? y
      : Math.max(y, paper.height - margin.bottom - footerH)
    const savedY = y
    y = footerTop
    pushFlow(footer)
    y = savedY
  }

  return comps
}

/** 新建模板时切换「自由布局 / 分区模板」。标签画布不允许切换到分区模板 */
function switchToSectionFromFree() {
  designerMode.value = 'section'
  void onModeChange()
}

function askSwitchToSection(): Promise<boolean> {
  return new Promise((resolve) => {
    Modal.confirm({
      title: '切换为分区模板？',
      content: '自由布局的绝对坐标无法自动转换为分区排版；分区模板会重新排版，当前自由组件不会出现在分区内容里，保存后也不会落库。建议先「另存为」保留原模板。',
      okText: '继续切换',
      cancelText: '取消',
      onOk: () => resolve(true),
      onCancel: () => resolve(false),
    })
  })
}

async function onModeChange() {
  if (isLabelMode.value) return
  if (designerMode.value === 'section') {
    if (!sectionSnapshot && templateJson.components.length) {
      const ok = await askSwitchToSection()
      if (!ok) {
        designerMode.value = 'free'
        return
      }
    }
    saveSnapshot()
    // 切回分区模式：优先恢复切走前的原结构，其次才用出厂模板。
    // 自由布局里有明细表格时，把列配置带进分区明细，避免用户切过去后要重配一遍。
    const nextSections: PrintTemplateSections = sectionSnapshot
      ? deepClone(sectionSnapshot.sections)
      : defaultSections()
    if (!sectionSnapshot) {
      const freeTable = templateJson.components.find((comp) => comp.type === 'table')
      if (freeTable) {
        nextSections.items = {
          ...(nextSections.items || {}),
          field: freeTable.field || 'items',
          columns: (freeTable.columns || []).map((col: any) => ({
            header: col.header || '',
            field: col.field || '',
            ...(col.width ? { width: col.width } : {}),
            ...(col.align ? { align: col.align } : {}),
          })),
          border: freeTable.border !== false,
          rowsPerPage: Number(freeTable.rowsPerPage) || 0,
          rowHeight: Number(freeTable.rowHeight) || 8,
        }
      }
    }
    templateJson.sections = nextSections
    templateJson.margin = sectionSnapshot ? { ...sectionSnapshot.margin } : { ...defaultMargin }
    templateJson.version = 2
    sectionEditKey.value = 'items'
    selectedEntry.value = null
  } else {
    saveSnapshot()
    if (templateJson.sections) {
      const margin = { ...defaultMargin, ...(templateJson.margin || {}) }
      sectionSnapshot = { sections: deepClone(templateJson.sections), margin }
      // 只有原本没有自由组件时才转换，避免覆盖用户此前画好的自由布局
      if (!templateJson.components.length) {
        const converted = sectionsToFreeComponents(
          templateJson.sections,
          { width: numOr(templateJson.paperWidth, 210), height: numOr(templateJson.paperHeight, 297) },
          margin,
        )
        if (converted.length) {
          templateJson.components = converted
          templateJson.marginTop = margin.top
          templateJson.marginBottom = margin.bottom
          templateJson.marginLeft = margin.left
          templateJson.marginRight = margin.right
          message.info('已把分区模板转换为自由布局，请检查位置后再保存')
        }
      }
    }
    delete templateJson.sections
    delete templateJson.margin
    delete templateJson.version
    selectedIndex.value = -1
    activeLayerIndex.value = -1
  }
}

/** 分区模式下选中条目/列；同时把右侧「当前区段」切到它所在的区 */
function onEntrySelect(payload: SelectedEntryRef | null) {
  selectedEntry.value = payload
  if (payload) sectionEditKey.value = payload.section
}

/** 纸面工具栏：向当前区追加一个条目；明细区则追加一列 */
function addSectionEntry() {
  const key = sectionEditKey.value
  if (key === 'items') {
    addItemColumn()
    return
  }
  const section = (templateJson.sections as any)?.[key]
  if (!section) return
  saveSnapshot()
  if (!Array.isArray(section.items)) section.items = []
  if (key === 'docHeader' || key === 'summary') {
    section.items.push({ type: 'field', field: '', label: '字段', span: 3 })
  } else {
    section.items.push({ type: 'label', content: '新文字', style: { fontSize: '12px', textAlign: 'left' } })
  }
  selectedEntry.value = { section: key, index: section.items.length - 1, kind: 'entry' }
}

function addItemColumn() {
  const items = (templateJson.sections as any)?.items
  if (!items) return
  saveSnapshot()
  if (!Array.isArray(items.columns)) items.columns = []
  items.columns.push({ header: '新列', field: '', width: '80px', align: 'left' })
  sectionEditKey.value = 'items'
  selectedEntry.value = { section: 'items', index: items.columns.length - 1, kind: 'column' }
}

function onSectionLayerSelect(value: any) {
  if (typeof value !== 'string') return
  if (value.startsWith('column:')) {
    selectedEntry.value = { section: 'items', index: Number(value.slice(7)), kind: 'column' }
    sectionEditKey.value = 'items'
    return
  }
  const [section, idx] = value.split(':')
  selectedEntry.value = { section, index: Number(idx), kind: 'entry' }
  sectionEditKey.value = section
}

function deleteSelectedEntry() {
  const sel = selectedEntry.value
  const s = templateJson.sections
  if (!sel || !s) return
  saveSnapshot()
  if (sel.kind === 'column') {
    s.items?.columns?.splice(sel.index, 1)
  } else {
    const list = (s as any)[sel.section]?.items
    if (Array.isArray(list)) list.splice(sel.index, 1)
  }
  selectedEntry.value = null
}

function setFooterBottom(bottom: boolean) {
  const footer = templateJson.sections?.pageFooter
  if (!footer) return
  saveSnapshot()
  footer.position = bottom ? 'bottom' : 'flow'
}

function setEntrySpan(item: any, span: number) {
  if (!item) return
  saveSnapshot()
  item.span = span || 1
}

function columnExpression(col: any): string {
  return col?.formatConfig?.type === 'expression'
    ? String(col.formatConfig.expression || '')
    : ''
}

/** 函数列表达式：保存为引擎认识的 formatConfig.expression；清空则移除 */
function setColumnExpression(col: any, value: string) {
  if (!col) return
  saveSnapshot()
  const text = (value || '').trim()
  if (!text) {
    if (col.formatConfig?.type === 'expression') delete col.formatConfig
    return
  }
  col.formatConfig = { ...(col.formatConfig || {}), type: 'expression', expression: text }
}

function setColumnAgg(col: any, value: string) {
  if (!col) return
  saveSnapshot()
  if (value === 'sum') col.agg = 'sum'
  else delete col.agg
}

function setEntryStyle(item: any, key: string, value: any) {
  if (!item) return
  saveSnapshot()
  if (!item.style) item.style = {}
  if (isEmptyValue(value)) {
    delete item.style[key]
  } else {
    item.style[key] = value
  }
  if (!Object.keys(item.style).length) delete item.style
}

/** 明细列的对齐打在列上（引擎读 align），其余条目的对齐落在 style.textAlign */
function setEntryAlign(item: any, align: string) {
  if (!item) return
  saveSnapshot()
  if (selectedEntryIsColumn.value) {
    item.align = align
  } else {
    setEntryStyle(item, 'textAlign', align)
  }
}

function formatKindOf(item: any): string {
  return item?.formatConfig?.type || 'none'
}

/** 切换显示格式。数字的默认小数位取条目上的 digits，避免用户切完还要再填一遍 */
function applyFormatKind(item: any, kind: string) {
  if (!item) return
  saveSnapshot()
  if (kind === 'none') {
    delete item.formatConfig
  } else if (kind === 'date') {
    item.formatConfig = { type: 'date', pattern: 'yyyy-MM-dd' }
  } else if (kind === 'number') {
    item.formatConfig = { type: 'number', decimals: numOr(item.digits, 2), thousands: true }
  } else {
    item.formatConfig = { type: kind }
  }
}

function setFormatParam(item: any, key: string, value: any) {
  if (!item?.formatConfig) return
  saveSnapshot()
  item.formatConfig[key] = value
}

// ── 纸张设置 ────────────────────────────────────────────

function onPaperSizeChange(value: string) {
  const dims = PAPER_DIMENSIONS[value]
  if (dims) {
    templateJson.paperWidth = dims.width
    templateJson.paperHeight = dims.height
  }
  onPropChange()
}

function applyPaperPreset(preset: { width: number; height: number }) {
  saveSnapshot()
  templateJson.paperSize = 'CUSTOM'
  templateJson.paperWidth = preset.width
  templateJson.paperHeight = preset.height
}

function isOutOfPage(comp: DesignerComponent): boolean {
  const paper = paperMm()
  return comp.x < -0.01 || comp.y < -0.01
    || comp.x + comp.w > paper.width + 0.01 || comp.y + comp.h > paper.height + 0.01
}

/** 自由布局表格单元格：边框关闭时用浅色虚线辅助，开启时与打印一致的 #333 实线 */
function freeTableCellStyle(comp: DesignerComponent): any {
  const bordered = comp.border !== false
  return {
    border: bordered ? '1px solid #333' : '1px dashed #dce5f0',
    padding: '2px',
    fontSize: '10px',
    textAlign: comp.textAlign || 'center',
  }
}

function getComponentStyle(comp: DesignerComponent): any {
  const scale = zoomLevel.value / 100
  const pxPerMm = 3.75 * scale
  const isText = comp.type === 'label' || comp.type === 'field'
  return {
    left: `${comp.x * pxPerMm}px`,
    top: `${comp.y * pxPerMm}px`,
    width: `${comp.w * pxPerMm}px`,
    height: `${comp.h * pxPerMm}px`,
    fontSize: comp.fontSize ? `${comp.fontSize * pxPerMm / 3.75}px` : undefined,
    fontWeight: comp.fontWeight,
    fontFamily: comp.fontFamily,
    color: comp.color,
    textAlign: comp.textAlign,
    // 默认换行（与引擎默认一致）；显式关闭时才不换行
    whiteSpace: isText ? (comp.wrapText === false ? 'nowrap' : 'normal') : undefined,
    wordBreak: isText && comp.wrapText !== false ? 'break-all' : undefined,
    // .comp-content 是 flex 容器，text-align 不生效；文字类组件按对齐方式补 justify-content
    justifyContent: isText
      ? (comp.textAlign === 'center' ? 'center' : comp.textAlign === 'right' ? 'flex-end' : 'flex-start')
      : undefined,
    // 超出纸张的组件用红色内描边提示，避免打印时才发现被裁掉
    boxShadow: isOutOfPage(comp) ? 'inset 0 0 0 1px #ff4d4f' : undefined,
    cursor: 'move',
  }
}

/** 把当前自由布局组件对齐到纸张：左/中/右、上/中/下 */
function alignComponent(align: 'left' | 'center' | 'right' | 'top' | 'middle' | 'bottom') {
  const comp = selectedComponent.value
  if (!comp) return
  const paper = paperMm()
  saveSnapshot()
  if (align === 'left') comp.x = 0
  if (align === 'center') comp.x = Math.max(0, (paper.width - comp.w) / 2)
  if (align === 'right') comp.x = Math.max(0, paper.width - comp.w)
  if (align === 'top') comp.y = 0
  if (align === 'middle') comp.y = Math.max(0, (paper.height - comp.h) / 2)
  if (align === 'bottom') comp.y = Math.max(0, paper.height - comp.h)
}

// ── 保存与发布 ──────────────────────────────────────────

/**
 * 导出模板正文。
 * 分区模板只写 sections + 顶层纸张/页边距（不写 freeLayout，也不写自由布局的 marginTop 等键，
 * 否则会留下两套边距互相打架）；自由布局维持原样。
 */
function buildTemplateJson(): string {
  const paper = {
    paperSize: templateJson.paperSize,
    paperWidth: templateJson.paperWidth,
    paperHeight: templateJson.paperHeight,
  }
  if (isLabelMode.value) {
    return JSON.stringify(buildLabelTemplatePayload())
  }
  if (isSectionMode.value && templateJson.sections) {
    return JSON.stringify({
      version: 2,
      ...paper,
      margin: { ...defaultMargin, ...(templateJson.margin || {}) },
      sections: buildSectionsPayload(templateJson.sections),
      // 针式套打校准与连续纸：设计器新增的顶层键，保存时不能丢
      ...(templateJson.noPaging ? { noPaging: true } : {}),
      ...(typeof templateJson.offsetX === 'number' && templateJson.offsetX !== 0
        ? { offsetX: templateJson.offsetX } : {}),
      ...(typeof templateJson.offsetY === 'number' && templateJson.offsetY !== 0
        ? { offsetY: templateJson.offsetY } : {}),
      ...(templateJson.backgroundImage
        ? {
            backgroundImage: templateJson.backgroundImage,
            backgroundOpacity: typeof templateJson.backgroundOpacity === 'number'
              ? templateJson.backgroundOpacity : 0.25,
          }
        : {}),
      ...securityPayload(),
    })
  }
  // 自由布局原样序列化：里面可能还有偏移量等设计器不认但引擎要用的键
  return JSON.stringify(templateJson)
}

/** 安全配置只写启用中的项，避免空对象落库 */
function securityPayload() {
  const out: Record<string, any> = {}
  if (templateJson.watermark) out.watermark = templateJson.watermark
  if (templateJson.stamp) out.stamp = templateJson.stamp
  if (templateJson.hidePrices) {
    out.hidePrices = true
    out.priceVisibility = templateJson.priceVisibility || 'MASK'
  }
  return out
}

/**
 * 标签模板正文。
 * 纸型固定 CUSTOM + 毫米宽高，页边距为 0；组件坐标全部是 mm。
 * 组件样式补齐到 style 对象，后端引擎按 style 白名单读取。
 */
function buildLabelTemplatePayload() {
  const payload: Record<string, any> = {
    version: 3,
    templateMode: 'LABEL',
    paperSize: 'CUSTOM',
    paperWidth: numOr(templateJson.paperWidth, 100),
    paperHeight: numOr(templateJson.paperHeight, 50),
    marginTop: 0,
    marginBottom: 0,
    marginLeft: 0,
    marginRight: 0,
    components: (templateJson.components as unknown as LabelComponent[]).map(serializeLabelComponent),
    guides: {
      h: [...(templateJson.guides?.h || [])],
      v: [...(templateJson.guides?.v || [])],
    },
    gridSize: numOr(templateJson.gridSize, 2),
    ...securityPayload(),
  }
  // 套打偏移等设计器不认的顶层键原样保留
  const managed = new Set([
    'version', 'templateMode', 'paperSize', 'paperWidth', 'paperHeight',
    'marginTop', 'marginBottom', 'marginLeft', 'marginRight',
    'components', 'guides', 'gridSize', 'sections', 'margin',
    'watermark', 'stamp', 'hidePrices', 'priceVisibility',
  ])
  for (const [key, value] of Object.entries(templateJson)) {
    if (!managed.has(key)) payload[key] = value
  }
  return payload
}

/** 标签组件落库前补齐引擎要读的 style；矩形转成 label + shape=rect */
function serializeLabelComponent(raw: LabelComponent) {
  const comp: Record<string, any> = JSON.parse(JSON.stringify(raw))
  const style: Record<string, any> = { ...(comp.style || {}) }

  if (comp.fontSize) style.fontSize = comp.fontSize
  if (comp.fontWeight) style.fontWeight = comp.fontWeight
  if (comp.textAlign) style.textAlign = comp.textAlign
  if (comp.color) style.color = comp.color
  if (comp.fontFamily) style.fontFamily = comp.fontFamily
  if (comp.backgroundColor) style.backgroundColor = comp.backgroundColor
  if (comp.border || comp.type === 'rect') {
    style.border = `${comp.borderWidth || 1}px solid ${comp.borderColor || '#333333'}`
    style.padding = `${comp.padding || 1}px`
  }
  if (comp.type === 'line') {
    style.border = 'none'
    style.padding = '0'
  }
  comp.style = style

  if (comp.type === 'rect') {
    // 后端引擎暂无 rect 类型：用空文本 + 边框样式表达，加载时再还原
    comp.type = 'label'
    comp.shape = 'rect'
    comp.content = ''
  }
  return comp
}

/** 只写有内容的区，省下的空区块不落库；取值与引擎默认一致时省略，JSON 更好读 */
function buildSectionsPayload(sections: PrintTemplateSections) {
  const out: Record<string, any> = {}

  const flow = (key: 'pageHeader' | 'pageFooter') => {
    const block = sections[key]
    const items = block?.items || []
    if (!block || !items.length) return
    const payload: Record<string, any> = { items }
    if (block.repeat === false) payload.repeat = false
    if (!isEmptyValue(block.height)) payload.height = block.height
    if (key === 'pageFooter' && block.position === 'flow') payload.position = 'flow'
    out[key] = payload
  }

  const grid = (key: 'docHeader' | 'summary') => {
    const block = sections[key]
    const items = block?.items || []
    if (!block || !items.length) return
    const payload: Record<string, any> = { items }
    if (!isEmptyValue(block.columns)) payload.columns = block.columns
    if (!isEmptyValue(block.labelSpan) && block.labelSpan !== 1) payload.labelSpan = block.labelSpan
    // 引擎默认不画线（Boolean.TRUE.equals），所以只有显式开启才写 true；
    // 原先这里只写 false，用户把「显示边框」打开后落库仍缺省，打印永远没有框线。
    if (block.border === true) payload.border = true
    out[key] = payload
  }

  flow('pageHeader')
  grid('docHeader')

  const it = sections.items
  const columns = (it?.columns || [])
    .filter((c) => (c.header || '').trim() || (c.field || '').trim())
    .map((c) => {
      const col: Record<string, any> = { header: c.header || '', field: c.field || '' }
      if (!isEmptyValue(c.width)) col.width = c.width
      if (c.align) col.align = c.align
      if (c.agg) col.agg = c.agg
      if (!isEmptyValue(c.digits)) col.digits = c.digits
      // 函数列：引擎 cellValue() 读 formatConfig.expression
      if (c.formatConfig && Object.keys(c.formatConfig).length) col.formatConfig = { ...c.formatConfig }
      // 列级字号/颜色/粗细：设计器选中某列设置后要落库，引擎按 style 白名单读取
      if (c.style && Object.keys(c.style).length) col.style = { ...c.style }
      if (c.nowrap) col.nowrap = true
      return col
    })
  if (it && columns.length) {
    const payload: Record<string, any> = {
      field: it.field || 'items',
      columns,
      repeatHeader: it.repeatHeader !== false,
      rowsPerPage: numOr(it.rowsPerPage, 0),
      rowHeight: numOr(it.rowHeight, 8),
      emptyWhenNoData: it.emptyWhenNoData !== false,
      totalLabel: it.totalLabel || '合计',
    }
    if (!isEmptyValue(it.fontSize)) payload.fontSize = it.fontSize
    if (!isEmptyValue(it.cellPadding)) payload.cellPadding = it.cellPadding
    if (it.fillBlankRows) payload.fillBlankRows = true
    if (it.border === false) payload.border = false
    out.items = payload
  }

  grid('summary')
  flow('pageFooter')
  return out
}

const defaultFormData = {
  pageCode: '',
  templateName: '',
  paperSize: 'A4',
  paperWidth: 210,
  paperHeight: 297,
  margins: { top: 10, bottom: 10, left: 10, right: 10 },
}

const formData = reactive({ ...defaultFormData })

/** 当前页面采样到的字段；用于「字段名写错/不存在」的提示 */
const knownPageFields = computed(() =>
  new Set([...headFieldsRaw.value, ...itemFieldsRaw.value].map((f) => f.field)),
)
const knownItemFields = computed(() => new Set(itemFieldsRaw.value.map((f) => f.field)))

/** 发布前检查：把「会在打印时才暴露」的问题提前到设计阶段 */
function runPreflight(): PreflightIssue[] {
  const issues: PreflightIssue[] = []
  const push = (issue: PreflightIssue) => issues.push(issue)
  const paper = paperMm()

  if (!templateName.value.trim()) {
    push({ level: 'warning', message: '模板还没有名称，保存时会要求填写' })
  }
  if (!(paper.width > 0) || !(paper.height > 0)) {
    push({ level: 'error', message: '纸张宽高必须大于 0', detail: '检查纸张设置，否则打印引擎无法生成页面' })
  }

  const checkField = (field: string | undefined, levelIfMissing: PreflightLevel, label: string,
                      fields: Set<string>, target: Partial<PreflightIssue>) => {
    if (!field || !field.trim()) {
      push({ level: levelIfMissing, message: `${label}未绑定字段`, detail: '未绑定字段的组件打印出来是空白', ...target })
      return
    }
    if (pageFieldsSampled.value && fields.size && !fields.has(field)) {
      push({
        level: 'info',
        message: `${label}绑定字段「${field}」不在当前页面的字段清单里`,
        detail: `中文名：${printFieldLabel(field)}；打印时可能取不到值，请确认拼写`,
        ...target,
      })
    }
  }

  if (isSectionMode.value) {
    const sections = templateJson.sections
    if (!sections || !Object.keys(sections).length) {
      push({ level: 'error', message: '分区模板没有任何内容' })
    } else {
      const margin = currentMargin.value
      if (margin.left + margin.right >= paper.width || margin.top + margin.bottom >= paper.height) {
        push({ level: 'error', message: '页边距之和超过了纸张尺寸', detail: '请调小上/下/左/右页边距' })
      }
      const sectionKeys = ['pageHeader', 'docHeader', 'items', 'summary', 'pageFooter'] as const
      for (const key of sectionKeys) {
        const block: any = (sections as any)[key]
        const items: any[] = Array.isArray(block?.items) ? block.items : []
        items.forEach((item, entryIndex) => {
          if (item?.type === 'field' || (!item?.type && (key === 'docHeader' || key === 'summary'))) {
            checkField(item?.field, 'error', `${sectionTitleOf(key)}第 ${entryIndex + 1} 个条目`,
              knownPageFields.value, { section: key, entryIndex })
          }
        })
      }
      const columns: any[] = Array.isArray((sections as any).items?.columns)
        ? (sections as any).items.columns : []
      if (!columns.length) {
        push({ level: 'warning', message: '明细区没有列', detail: '单据类模板通常至少需要一列明细；纯文本模板可忽略' })
      }
      columns.forEach((col, columnIndex) => {
        // 函数列允许不绑定字段（值完全由表达式产生），不能按普通列报「未绑定」
        if (col?.formatConfig?.type === 'expression' && !col?.field) return
        checkField(col?.field, 'error', `明细第 ${columnIndex + 1} 列`,
          knownItemFields.value, { section: 'items', columnIndex })
      })
    }
  } else {
    const comps = templateJson.components || []
    if (!comps.length) {
      push({ level: 'error', message: '模板没有任何组件' })
    }
    if (comps.some((comp) => comp.type === 'table')) {
      push({
        level: 'info',
        message: '自由布局不自动分页',
        detail: '明细可能超过一页的单据，建议使用「分区模板（自动分页）」；自由布局更适合套打/固定版面。',
      })
    }
    comps.forEach((comp, componentIndex) => {
      if (comp.type === 'field') {
        checkField(comp.field, 'error', `第 ${componentIndex + 1} 个字段组件`,
          knownPageFields.value, { componentIndex })
      }
      if (comp.type === 'barcode' || comp.type === 'qrcode') {
        checkField(comp.field, 'error', `第 ${componentIndex + 1} 个${comp.type === 'barcode' ? '条码' : '二维码'}组件`,
          knownPageFields.value, { componentIndex })
      }
      if (comp.type === 'table') {
        const columns = Array.isArray(comp.columns) ? comp.columns : []
        if (!columns.length) {
          push({ level: 'error', message: `第 ${componentIndex + 1} 个表格没有列`, componentIndex })
        }
        columns.forEach((col: any, ci: number) => {
          if (col?.formatConfig?.type === 'expression' && !col?.field) return
          if (!col?.field) {
            push({ level: 'warning', message: `第 ${componentIndex + 1} 个表格第 ${ci + 1} 列未绑定字段`, componentIndex })
          } else if (pageFieldsSampled.value && knownItemFields.value.size && !knownItemFields.value.has(col.field)) {
            push({
              level: 'info',
              message: `表格第 ${ci + 1} 列字段「${col.field}」不在明细字段清单里`,
              detail: `中文名：${printFieldLabel(col.field)}；打印时可能取不到值`,
              componentIndex,
            })
          }
        })
      }
      if (comp.type === 'image' && !comp.src) {
        push({ level: 'warning', message: `第 ${componentIndex + 1} 个图片组件没有图片地址`, componentIndex })
      }
      if ((comp.type === 'label' || comp.type === 'field') && !comp.content && comp.type === 'label') {
        push({ level: 'warning', message: `第 ${componentIndex + 1} 个文字组件内容为空`, componentIndex })
      }
      const out = comp.x < -0.01 || comp.y < -0.01
        || comp.x + comp.w > paper.width + 0.01 || comp.y + comp.h > paper.height + 0.01
      if (out) {
        push({
          level: 'warning',
          message: `第 ${componentIndex + 1} 个组件超出纸张范围`,
          detail: '超出部分会被打印裁掉；请拖回纸面内或调整纸张尺寸',
          componentIndex,
        })
      }
      if (comp.type === 'barcode' && STRICT_BARCODE_FORMATS.has(comp.barcodeFormat || '')) {
        push({
          level: 'info',
          message: `第 ${componentIndex + 1} 个条码使用 ${comp.barcodeFormat} 严格码制`,
          detail: 'EAN13/EAN8/UPCA 需要位数和校验位合法；数据不合法时打印会退化为占位文字',
          componentIndex,
        })
      }
    })
  }

  preflightIssues.value = issues
  return issues
}

function openPreflight() {
  runPreflight()
  preflightOpen.value = true
}

function locateIssue(issue: PreflightIssue) {
  if (issue.componentIndex !== undefined && issue.componentIndex >= 0) {
    selectedIndex.value = issue.componentIndex
    activeLayerIndex.value = issue.componentIndex
    if (isLabelMode.value) selectedIndices.value = [issue.componentIndex]
    nextTick(() => {
      const nodes = document.querySelectorAll('.designer-canvas .designer-component')
      nodes[issue.componentIndex]?.scrollIntoView({ block: 'center', behavior: 'smooth' })
    })
  } else if (issue.section) {
    sectionEditKey.value = issue.section
    if (issue.columnIndex !== undefined) {
      selectedEntry.value = { section: 'items', index: issue.columnIndex, kind: 'column' }
    } else if (issue.entryIndex !== undefined) {
      selectedEntry.value = { section: issue.section, index: issue.entryIndex, kind: 'entry' }
    } else {
      selectedEntry.value = null
    }
  }
  preflightOpen.value = false
}

function confirmWarnings(count: number): Promise<boolean> {
  return new Promise((resolve) => {
    Modal.confirm({
      title: '模板还有提示项',
      content: `检查发现 ${count} 条警告/提示（不影响保存）。仍要发布吗？发布前建议先点「检查」逐条确认。`,
      okText: '仍然发布',
      cancelText: '先检查',
      onOk: () => resolve(true),
      onCancel: () => { preflightOpen.value = true; resolve(false) },
    })
  })
}

function buildSavePayload(name: string) {
  const margin = currentMargin.value
  return {
    pageCode: pageCode.value || 'common',
    scene: scene.value,
    templateMode: templateMode.value,
    templateName: name,
    templateJson: buildTemplateJson(),
    paperSize: templateJson.paperSize,
    paperWidth: templateJson.paperWidth,
    paperHeight: templateJson.paperHeight,
    // 后端 PrintTemplateCreateRequest 是四个平铺字段；发嵌套对象会被静默丢弃
    marginTop: margin.top,
    marginBottom: margin.bottom,
    marginLeft: margin.left,
    marginRight: margin.right,
  }
}

/** 保存/另存为后把地址栏同步成「编辑该模板」，刷新不会退回基于旧模板新建 */
async function syncUrlToCurrentTemplate() {
  if (!templateId.value) return
  const tid = String(templateId.value)
  if (route.query.mode === 'edit' && String(route.query.templateId || '') === tid) return
  await router.replace({
    path: '/printing/designer',
    query: {
      templateId: tid,
      mode: 'edit',
      pageCode: pageCode.value,
      ...(previewDocumentId.value ? { documentId: previewDocumentId.value } : {}),
    },
  })
}

async function openVersions() {
  if (!templateId.value) {
    message.warning('请先保存模板，再查看版本')
    return
  }
  versionOpen.value = true
  versionsLoading.value = true
  try {
    const res: any = await printingApi.getTemplateVersions(templateId.value)
    const data: any = res?.data ?? res
    versions.value = Array.isArray(data) ? data : []
  } catch (e: any) {
    versions.value = []
    message.error('版本列表加载失败: ' + (e?.message || '未知错误'))
  } finally {
    versionsLoading.value = false
  }
}

async function createSnapshot() {
  if (!templateId.value) return
  try {
    await printingApi.snapshotTemplate(templateId.value)
    message.success('已创建版本快照')
    await openVersions()
  } catch (e: any) {
    message.error('创建快照失败: ' + (e?.message || '未知错误'))
  }
}

function rollbackVersion(version: PrintTemplateVersionVO) {
  if (!templateId.value) return
  Modal.confirm({
    title: `回滚到 V${version.versionNo}？`,
    content: '回滚会把当前内容替换为该版本，并把模板置为草稿（不会自动重新发布）；历史版本仍保留。',
    okText: '确认回滚',
    cancelText: '取消',
    onOk: async () => {
      try {
        await printingApi.rollbackTemplate(templateId.value!, version.versionNo)
        message.success(`已回滚到 V${version.versionNo}`)
        versionOpen.value = false
        await loadTemplate(templateId.value!)
        await loadTemplateOptions()
      } catch (e: any) {
        message.error('回滚失败: ' + (e?.message || '未知错误'))
      }
    },
  })
}

async function handleSaveDraft(): Promise<boolean> {
  if (isEdit.value && templateId.value && currentTemplateStatus.value === 'PUBLISHED') {
    message.error('该模板已发布，后端禁止直接修改；请先点顶部「下线并编辑」')
    return false
  }
  if (!templateName.value) {
    const name = await showNamePrompt()
    if (!name) return false
    templateName.value = name
  }

  try {
    const payload = buildSavePayload(templateName.value)
    if (isEdit.value && templateId.value) {
      await printingApi.updateTemplate(templateId.value, payload as any)
      message.success('模板已保存')
    } else {
      const res: any = await printingApi.createTemplate(payload as any)
      const created: any = res?.data ?? res
      if (!created?.templateId) throw new Error('服务端未返回新模板 ID')
      templateId.value = String(created.templateId)
      isEdit.value = true
      copySource.value = false
      message.success('模板已保存')
    }
    savedSignature.value = payload.templateJson
    currentTemplateStatus.value = 'DRAFT'
    await loadTemplateOptions()
    await syncUrlToCurrentTemplate()
    const errors = runPreflight().filter((issue) => issue.level === 'error')
    if (errors.length) {
      message.warning(`模板已保存，但检查发现 ${errors.length} 个错误，发布前请点「检查」修复`)
    }
    return true
  } catch (e: any) {
    message.error('保存失败: ' + (e.message || '未知错误'))
    return false
  }
}

async function disableCurrentTemplate() {
  if (!templateId.value) return
  Modal.confirm({
    title: '下线并编辑？',
    content: '下线后该模板不再用于新的打印，直到重新发布；已打印的单据不受影响。',
    okText: '下线并编辑',
    cancelText: '取消',
    onOk: async () => {
      try {
        await printingApi.disableTemplate(templateId.value!)
        currentTemplateStatus.value = 'DISABLED'
        message.success('模板已下线，现在可以修改')
        await loadTemplateOptions()
      } catch (e: any) {
        message.error('下线失败: ' + (e?.message || '未知错误'))
      }
    },
  })
}

/** 另存为：始终用当前画布内容创建一份新模板，不覆盖原模板 */
async function handleSaveAs() {
  const baseName = (templateName.value || '打印模板').replace(/（副本）$/, '')
  const name = await showNamePrompt(`${baseName}（副本）`)
  if (!name) return
  try {
    const payload = buildSavePayload(name)
    const res: any = await printingApi.createTemplate(payload as any)
    const created: any = res?.data ?? res
    if (!created?.templateId) throw new Error('服务端未返回新模板 ID')
    templateName.value = name
    templateId.value = String(created.templateId)
    isEdit.value = true
    copySource.value = false
    currentTemplateStatus.value = 'DRAFT'
    savedSignature.value = payload.templateJson
    await loadTemplateOptions()
    message.success(`已另存为「${name}」`)
    await syncUrlToCurrentTemplate()
  } catch (e: any) {
    message.error('另存为失败: ' + (e.message || '未知错误'))
  }
}

async function handlePublish() {
  const issues = runPreflight()
  const errors = issues.filter((issue) => issue.level === 'error')
  if (errors.length) {
    preflightOpen.value = true
    message.error(`模板有 ${errors.length} 个错误，请修复后再发布`)
    return
  }
  const remarks = issues.length
  if (remarks && !(await confirmWarnings(remarks))) return

  // 发布前先保存当前画布内容：否则发布的是上一次落库的版本
  const saved = await handleSaveDraft()
  if (!saved || !templateId.value) return

  Modal.confirm({
    title: '确认发布',
    content: '会先保存当前内容再发布。发布后新创建的打印任务使用新版本；已经排队/离线的任务仍按提交时的模板快照打印。确定发布吗？',
    onOk: async () => {
      try {
        await printingApi.publishTemplate(templateId.value!)
        message.success('模板已发布')
        router.push('/printing/template')
      } catch (e: any) {
        message.error('发布失败: ' + (e.message || '未知错误'))
      }
    },
  })
}

async function handlePreview() {
  // 每次预览先回到默认高度，等内容加载后由 @load 按实际高度撑开
  previewFrameHeight.value = 560
  // 先打开弹窗给即时反馈：真实数据取数 + 渲染可能超过 1 秒，不能静默等待
  previewVisible.value = true
  previewHtml.value = previewErrorDoc('正在按当前单据数据渲染预览…')

  // 1) 从业务单据页进入时：用当前单据的真实数据 + 当前（可能未保存）的模板
  if (previewDocumentId.value && pageCode.value) {
    try {
      const res: any = await printingApi.previewDocument(
        pageCode.value,
        previewDocumentId.value,
        buildTemplateJson(),
      )
      const data: any = res?.data ?? res
      if (data?.html) {
        previewHtml.value = data.html
        return
      }
    } catch (e: any) {
      console.warn('[设计器] 真实单据预览失败，回退示例数据', e)
      message.warning('真实单据预览失败，已回退示例数据：' + (e?.message || '未知错误'))
    }
  }

  // 2) 没有单据上下文（或真实预览失败）：按字段清单造示例数据
  const dataJson = buildSampleDataJson()
  try {
    const res: any = await printingApi.renderTemplate({
      templateJson: buildTemplateJson(),
      dataJson,
    })
    const rendered: any = res?.data ?? res
    previewHtml.value = rendered?.html || previewErrorDoc('服务端没有返回可预览的内容。')
  } catch (e: any) {
    if (isSectionMode.value) {
      // 分区模板的分页/合计/页码全靠服务端算，本地兜底画不出来 —— 宁可明确报错也不给空白
      previewHtml.value = previewErrorDoc(
        '预览失败：' + (e?.message || '未知错误')
        + '<br/>分区模板的分页、合计与页码由服务端生成，请检查网络后重试，或先「保存草稿」再预览。',
      )
    } else {
      previewHtml.value = generateLocalPreview()
    }
  }
}

/** 预览失败时给一张说明页，而不是空白 */
function previewErrorDoc(text: string): string {
  return `<!DOCTYPE html><html><head><meta charset="utf-8"><style>
    body { font-family: 'Microsoft YaHei', sans-serif; padding: 40px; color: var(--text-1, #0f172a); }
    .preview-error { border: 1px solid #ffccc7; background: #fff2f0; border-radius: 4px;
                     padding: 16px 20px; font-size: 14px; line-height: 1.8; }
  </style></head><body><div class="preview-error">${text}</div></body></html>`
}

/**
 * 造预览用的示例数据。
 * 单据头字段按类型填占位值；明细按每页行数造 2 页多一点，触发分页与末页合计。
 * 页面上已注明这是示例数据。
 */
function buildSampleDataJson(): string {
  const data: Record<string, any> = {}
  for (const f of headFieldsRaw.value) {
    data[f.field] = sampleValue(f)
  }

  const itemsField = isSectionMode.value
    ? (templateJson.sections?.items?.field || 'items')
    : (templateJson.components.find((c) => c.type === 'table' && c.field)?.field || 'items')

  let itemFields: Array<{ field: string; type: string }> = itemFieldsRaw.value
  if (!itemFields.length && isSectionMode.value) {
    itemFields = (templateJson.sections?.items?.columns || [])
      .filter((c) => c.field)
      .map((c) => ({ field: c.field, type: 'string' }))
  }

  const rowsPerPage = numOr(templateJson.sections?.items?.rowsPerPage, 0)
  const rowCount = isSectionMode.value
    ? (rowsPerPage > 0 ? Math.min(rowsPerPage * 2 + 2, 200) : 60)
    : 12

  const rows: Array<Record<string, any>> = []
  for (let i = 1; i <= rowCount; i++) {
    const row: Record<string, any> = {}
    for (const f of itemFields) {
      row[f.field] = sampleValue(f, i)
    }
    rows.push(row)
  }
  if (itemFields.length) data[itemsField] = rows

  return JSON.stringify(data)
}

function sampleValue(field: PrintPageField, index = 0) {
  if (field.type === 'number') {
    // 用递增的两位数，合计效果看得出来
    return index > 0 ? Math.round(index * 12.5 * 100) / 100 : 1288.5
  }
  if (field.type === 'boolean') return true
  if (field.type === 'list' || field.type === 'object') return null
  if (index > 0) return `示例${index}`
  if (/date|time|日期|时间/i.test(field.field)) return '2026-01-01'
  return '示例内容'
}

function generateLocalPreview(): string {
  const pxPerMm = 3.75
  const { width, height } = paperMm()
  const w = width * pxPerMm
  const h = height * pxPerMm
  const label = isLabelMode.value
  const margin = label
    ? { top: 0, right: 0, bottom: 0, left: 0 }
    : currentMargin.value

  /** 价格字段：隐藏时按 HIDE/MASK 处理，仅用于本地兜底预览 */
  const pricePattern = /(price|amount|money|cost|金额|单价|价格|总价|价税|税额)/i
  const fieldText = (field?: string) => {
    if (!field) return ''
    if (templateJson.hidePrices && pricePattern.test(field)) {
      if (templateJson.priceVisibility === 'HIDE') return ''
      if (templateJson.priceVisibility === 'ZERO') return '0'
      return '***'
    }
    // 本地兜底预览没有数据，用中文名占位，避免整张预览都是英文变量名
    return `[${printFieldLabel(field)}]`
  }

  let componentsHtml = ''
  for (const comp of templateJson.components) {
    const border = comp.border || comp.type === 'rect'
      ? `border:${comp.borderWidth || 1}px solid ${comp.borderColor || '#333'};`
      : ''
    const style = `position: absolute; left: ${comp.x * pxPerMm}px; top: ${comp.y * pxPerMm}px; width: ${comp.w * pxPerMm}px; height: ${comp.h * pxPerMm}px; font-size: ${(comp.fontSize || 12)}px; font-weight: ${comp.fontWeight || 'normal'}; text-align: ${comp.textAlign || 'left'}; color:${comp.color || '#333'}; font-family:${comp.fontFamily || 'inherit'}; background:${comp.backgroundColor || 'transparent'}; ${border} box-sizing:border-box; overflow:hidden;`
    if (comp.type === 'label') {
      componentsHtml += `<div style="${style}">${escapeHtml(comp.content || '')}</div>`
    } else if (comp.type === 'field') {
      const prefix = comp.label ? `${comp.label}：` : ''
      componentsHtml += `<div style="${style}">${escapeHtml(prefix + fieldText(comp.field))}</div>`
    } else if (comp.type === 'table') {
      let tableHtml = '<table style="width:100%;border-collapse:collapse;font-size:10pt;"><thead><tr>'
      for (const col of (comp.columns || [])) {
        tableHtml += `<th style="border:1px solid #000;padding:4px;">${escapeHtml(col.header)}</th>`
      }
      tableHtml += '</tr></thead><tbody><tr>'
      for (const col of (comp.columns || [])) {
        tableHtml += `<td style="border:1px solid #000;padding:4px;">${escapeHtml(fieldText(col.field))}</td>`
      }
      tableHtml += '</tr></tbody></table>'
      componentsHtml += `<div style="${style}">${tableHtml}</div>`
    } else if (comp.type === 'barcode') {
      componentsHtml += `<div style="${style}border:1px solid #999; display:flex; align-items:center; justify-content:center; font-size:10px;">[条码] ${escapeHtml(fieldText(comp.field))}</div>`
    } else if (comp.type === 'qrcode') {
      componentsHtml += `<div style="${style}border:1px solid #999; display:flex; align-items:center; justify-content:center; font-size:10px;">[二维码] ${escapeHtml(fieldText(comp.field))}</div>`
    } else if (comp.type === 'image') {
      componentsHtml += `<div style="${style}display:flex; align-items:center; justify-content:center;">${comp.src ? `<img src="${escapeHtml(comp.src)}" style="max-width:100%;max-height:100%;">` : '[图片]'}</div>`
    } else if (comp.type === 'line') {
      componentsHtml += `<div style="position:absolute;left:${comp.x * pxPerMm}px;top:${comp.y * pxPerMm}px;width:${comp.w * pxPerMm}px;border-top:${comp.borderWidth || 1}px solid ${comp.borderColor || '#333'};"></div>`
    } else if (comp.type === 'rect') {
      componentsHtml += `<div style="${style}"></div>`
    }
  }

  const pageCss = label
    ? `@page { size: ${width}mm ${height}mm; margin: 0; }
       body { margin: 0; font-family: sans-serif; }
       .page { position: relative; width: ${w}px; height: ${h}px; overflow: hidden;
               box-sizing: border-box; background: #fff; }`
    : `@page { size: ${templateJson.paperSize === 'CUSTOM' ? `${width}mm ${height}mm` : templateJson.paperSize}; margin: 0; }
       body { margin: 0; font-family: sans-serif; }
       .page { position: relative; width: ${w}px; min-height: ${h}px;
               padding: ${margin.top * pxPerMm}px ${margin.right * pxPerMm}px ${margin.bottom * pxPerMm}px ${margin.left * pxPerMm}px;
               box-sizing: border-box; }`

  return `<!DOCTYPE html><html><head><meta charset="utf-8"><style>
    ${pageCss}
    .wm-layer { position: absolute; inset: 0; overflow: hidden; pointer-events: none; z-index: 20;
                display: flex; flex-wrap: wrap; align-content: center; justify-content: center;
                gap: 40px; transform: rotate(var(--wm-angle, -30deg)); }
    .wm-item { white-space: nowrap; }
    .wm-single { position: absolute; left: 50%; top: 50%; transform: translate(-50%, -50%) rotate(var(--wm-angle, -30deg));
                 pointer-events: none; z-index: 20; white-space: nowrap; }
    .stamp-layer { position: absolute; z-index: 21; pointer-events: none; }
    .stamp-layer img { width: 100%; height: 100%; object-fit: contain; }
  </style></head><body><div class="page">${componentsHtml}${watermarkHtml()}${stampHtml()}</div></body></html>`
}

/** 本地预览用的水印（与服务端约定同一份顶层 watermark 配置） */
function watermarkHtml() {
  const wm = templateJson.watermark
  if (!wm) return ''
  const opacity = numOr(wm.opacity, 0.15)
  const angle = numOr(wm.angle, -30)
  if ((wm.type || 'text') === 'image') {
    if (!wm.imageUrl) return ''
    return `<div class="wm-single" style="opacity:${opacity};--wm-angle:${angle}deg;">
      <img src="${escapeHtml(wm.imageUrl)}" style="max-width:120px;max-height:120px;" />
    </div>`
  }
  const text = escapeHtml(wm.text || '内部资料')
  const fontSize = numOr(wm.fontSize, 48)
  const color = escapeHtml(wm.color || '#999999')
  if (wm.tile === false) {
    return `<div class="wm-single" style="opacity:${opacity};--wm-angle:${angle}deg;font-size:${fontSize}px;color:${color};">${text}</div>`
  }
  const items = Array.from({ length: 24 }, () => `<span class="wm-item" style="font-size:${fontSize}px;color:${color};">${text}</span>`).join('')
  return `<div class="wm-layer" style="opacity:${opacity};--wm-angle:${angle}deg;">${items}</div>`
}

/** 本地预览用的公章 */
function stampHtml() {
  const stamp = templateJson.stamp
  if (!stamp || !stamp.src) return ''
  const pxPerMm = 3.75
  return `<div class="stamp-layer" style="
    left:${numOr(stamp.x, 0) * pxPerMm}px;top:${numOr(stamp.y, 0) * pxPerMm}px;
    width:${numOr(stamp.w, 40) * pxPerMm}px;height:${numOr(stamp.h, 40) * pxPerMm}px;
    opacity:${numOr(stamp.opacity, 0.85)};">
    <img src="${escapeHtml(stamp.src)}" alt="" />
  </div>`
}

/** 预览 HTML 转义，避免字段名/水印文字破坏结构 */
function escapeHtml(value: any) {
  return String(value ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

function showNamePrompt(defaultName = ''): Promise<string | null> {
  nameModalValue.value = defaultName
  nameModalOpen.value = true
  return new Promise((resolve) => {
    nameModalResolve = resolve
  })
}

function confirmNameModal() {
  const value = nameModalValue.value.trim()
  nameModalOpen.value = false
  nameModalResolve?.(value || null)
  nameModalResolve = null
}

function cancelNameModal() {
  nameModalOpen.value = false
  nameModalResolve?.(null)
  nameModalResolve = null
}
</script>

<style scoped>
.template-designer {
  height: calc(100vh - 48px);
  display: flex;
  flex-direction: column;
  background: var(--surface-sunken, #f5f7fb);
}

.designer-loading {
  position: fixed;
  inset: 0;
  z-index: 1200;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgb(255 255 255 / 65%);
}

.designer-load-error {
  border-radius: 0;
}

.designer-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px 16px;
  padding: 8px 16px;
  background: var(--surface, #fff);
  border-bottom: 1px solid var(--border-subtle, #eef2f7);
  flex-shrink: 0;
}

.toolbar-left {
  flex: 1 1 auto;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 14px;
  min-width: 0;
}
.toolbar-center {
  flex: 1 1 auto;
  min-width: 0;
  text-align: center;
}
.toolbar-center :deep(.ant-space) {
  flex-wrap: wrap;
  justify-content: center;
}
.toolbar-right {
  flex: 0 0 auto;
  margin-left: auto;
}

.template-switcher {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

/* 窄屏时先收起面包屑，把空间让给「保存 / 另存为 / 发布」 */
@media (max-width: 1500px) {
  .designer-toolbar .ant-breadcrumb {
    display: none;
  }
}

.mode-switch {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.mode-label {
  font-size: 13px;
  color: var(--text-2, #475569);
}
.mode-info {
  color: var(--text-3, #64748b);
  cursor: help;
}

.panel-tip {
  font-size: 12px;
  color: #888;
  line-height: 1.7;
}

.section-summary {
  margin-top: 8px;
  border: 1px solid var(--border-subtle, #eef2f7);
  border-radius: 4px;
}
.section-summary-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 8px;
  font-size: 12px;
  border-bottom: 1px solid #f5f5f5;
}
.section-summary-item:last-child {
  border-bottom: none;
}
.section-summary-title {
  color: var(--text-1, #0f172a);
}
.section-summary-count {
  color: var(--text-3, #64748b);
}

.preset-row {
  margin: -4px 0 12px;
  font-size: 12px;
  color: var(--text-3, #64748b);
}
.preset-label {
  margin-right: 4px;
}
.preset-tag {
  cursor: pointer;
  margin-bottom: 4px;
}

.version-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 0;
  border-bottom: 1px solid #f0f0f0;
}

.field-picker-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.field-group + .field-group {
  margin-top: 14px;
}
.field-group-title {
  margin-bottom: 8px;
  color: var(--text-2, #475569);
  font-size: 13px;
  font-weight: 600;
}
.field-picker-row {
  cursor: grab;
}

.preflight-summary {
  margin-bottom: 12px;
  padding: 8px 10px;
  background: #f8fafc;
  border-radius: 6px;
  color: var(--text-2, #475569);
  font-size: 13px;
}
.preflight-item {
  padding: 10px 0;
  border-bottom: 1px solid #f0f0f0;
}
.preflight-message {
  margin-top: 4px;
  color: var(--text-1, #1e293b);
  font-size: 13px;
  line-height: 1.5;
}

.form-hint {
  margin: -8px 0 12px;
  font-size: 12px;
  color: var(--text-3, #64748b);
  line-height: 1.6;
}

.preview-tip {
  padding: 8px 12px;
  font-size: 12px;
  color: var(--text-2, #475569);
  background: var(--surface-sunken, #f5f7fb);
  border-bottom: 1px solid var(--border-subtle, #eef2f7);
}
.preview-print-tip {
  margin-top: 6px;
  color: #b45309;
  line-height: 1.6;
}

.section-canvas {
  display: block;
  background: transparent;
  box-shadow: none;
}

.designer-body {
  flex: 1;
  display: flex;
  overflow: hidden;
}

/* 左侧面板 */
.component-panel {
  width: 180px;
  background: var(--surface, #fff);
  border-right: 1px solid var(--border-subtle, #eef2f7);
  overflow-y: auto;
  flex-shrink: 0;
}

.panel-header {
  padding: 8px 12px;
  font-weight: 600;
  font-size: 13px;
  color: var(--text-1, #0f172a);
  border-bottom: 1px solid var(--border-subtle, #eef2f7);
  background: var(--surface-sunken, #f5f7fb);
}

.panel-body {
  padding: 8px;
}

.component-item {
  display: flex;
  align-items: center;
  padding: 6px 8px;
  margin-bottom: 4px;
  border: 1px solid var(--border-subtle, #eef2f7);
  border-radius: 4px;
  cursor: grab;
  transition: all 0.2s;
  user-select: none;
}

.component-item:hover {
  border-color: var(--brand-500, #2f6bff);
  background: var(--brand-50, #eef3ff);
}

.component-item:active {
  cursor: grabbing;
}

.comp-icon {
  margin-right: 8px;
  font-size: 16px;
  color: var(--text-2, #475569);
}

.comp-label {
  font-size: 12px;
}

/* 画布区 */
.canvas-area {
  flex: 1;
  overflow: auto;
  padding: 24px;
  display: flex;
  justify-content: center;
  background: #e8e8e8;
}

.canvas-area.label-area {
  padding: 8px 12px 12px;
  overflow: hidden;
  align-items: stretch;
  justify-content: stretch;
}

.preview-frame-wrap {
  padding: 12px;
  overflow: auto;
  max-height: min(72vh, 760px);
  display: flex;
  justify-content: center;
}
.preview-frame-wrap.label-preview {
  background: #e8e8e8;
}

.designer-canvas {
  position: relative;
  background: var(--surface, #fff);
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.15);
  flex-shrink: 0;
}

.designer-canvas.show-grid {
  background-image:
    linear-gradient(rgba(0,0,0,0.05) 1px, transparent 1px),
    linear-gradient(90deg, rgba(0,0,0,0.05) 1px, transparent 1px);
  background-size: 18.75px 18.75px; /* 5mm at 3.75px/mm */
}

.paper-size-label {
  position: absolute;
  top: -20px;
  left: 0;
  font-size: 11px;
  color: var(--text-3, #64748b);
}

.empty-canvas-hint {
  position: absolute;
  top: 50%;
  left: 50%;
  transform: translate(-50%, -50%);
  color: var(--text-4, #94a3b8);
  font-size: 14px;
  text-align: center;
  pointer-events: none;
}

/* 组件样式 */
.designer-component {
  position: absolute;
  border: 1px solid transparent;
  box-sizing: border-box;
  overflow: hidden;
}

.designer-component:hover {
  border-color: var(--brand-500, #2f6bff);
  outline: 1px dashed var(--brand-500, #2f6bff);
  outline-offset: 1px;
}

.designer-component.selected {
  border-color: var(--brand-500, #2f6bff);
  background: rgba(24, 144, 255, 0.04);
  outline: 2px solid var(--brand-500, #2f6bff);
  outline-offset: 1px;
}

.comp-content {
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.label-content {
  font-size: inherit;
}

.field-content {
  color: var(--text-2, #475569);
  font-style: italic;
  /* 字段占位下划线只是设计辅助，不是可打印边框 */
  border-bottom: 1px dashed #e2e8f0;
}

.table-content {
  overflow: auto;
}

.barcode-content {
  justify-content: center;
}

.image-content {
  justify-content: center;
  color: var(--text-3, #64748b);
  font-size: 12px;
}

.resize-handle {
  position: absolute;
  bottom: 0;
  right: 0;
  width: 10px;
  height: 10px;
  background: var(--brand-500, #2f6bff);
  cursor: se-resize;
  border: 1px solid #fff;
}

/* 右侧属性面板 */
.property-panel {
  width: 280px;
  background: var(--surface, #fff);
  border-left: 1px solid var(--border-subtle, #eef2f7);
  overflow-y: auto;
  flex-shrink: 0;
}

.property-panel .panel-body {
  padding: 12px;
}

.column-editor {
  margin-top: 8px;
  padding: 8px;
  background: var(--surface-sunken, #f5f7fb);
  border-radius: 4px;
}

.column-item {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
  margin-bottom: 6px;
}
</style>
