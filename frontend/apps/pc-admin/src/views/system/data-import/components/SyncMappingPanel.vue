<template>
  <div class="smp">
    <!-- ① 顶部：源平台 / 方案 / 状态 / 版本 + 方案级操作 -->
    <div class="smp-header">
      <a-space
        wrap
        :size="12"
      >
        <span class="smp-field">
          <span class="smp-field-label">源平台</span>
          <a-select
            :value="sourceType"
            size="small"
            style="width: 160px"
            :options="sourceOptions"
            placeholder="选择源平台"
            @change="onSourceChange"
          />
        </span>

        <span class="smp-field">
          <span class="smp-field-label">映射方案</span>
          <a-select
            :value="selectedProfileId ?? undefined"
            size="small"
            style="width: 240px"
            :loading="profileLoading"
            :options="profileOptions"
            placeholder="选择方案"
            show-search
            option-filter-prop="label"
            @change="onProfileChange"
          >
            <template #notFoundContent>
              <a-spin
                v-if="profileLoading"
                size="small"
              />
              <span v-else>该平台还没有方案，可点「新建方案」</span>
            </template>
          </a-select>
        </span>

        <template v-if="selectedProfile">
          <a-tag :color="statusColor">
            {{ statusText }}
          </a-tag>
          <a-tag
            v-if="selectedProfile.isDefault"
            color="blue"
          >
            默认方案
          </a-tag>
          <span class="smp-version">版本 v{{ selectedProfile.currentVersion ?? '-' }}</span>
          <span
            v-if="selectedProfile.publishedAt"
            class="smp-muted"
          >发布于 {{ formatTime(selectedProfile.publishedAt) }}</span>
        </template>
      </a-space>

      <a-space
        wrap
        :size="8"
      >
        <a-button
          size="small"
          :loading="profileLoading"
          @click="reloadAll"
        >
          <template #icon>
            <ReloadOutlined />
          </template>
          刷新
        </a-button>
        <a-button
          size="small"
          :disabled="!sourceType"
          @click="openCreateProfile()"
        >
          <template #icon>
            <PlusOutlined />
          </template>
          新建方案
        </a-button>
        <a-button
          size="small"
          :disabled="!selectedProfile"
          @click="openCreateProfile(selectedProfile)"
        >
          <template #icon>
            <CopyOutlined />
          </template>
          复制为新方案
        </a-button>
        <a-button
          v-if="selectedProfile && !isEditable"
          size="small"
          type="primary"
          ghost
          @click="openCreateProfile(selectedProfile)"
        >
          复制后才能编辑
        </a-button>
        <a-button
          v-if="isEditable"
          size="small"
          :loading="draftBusy"
          :disabled="hasDraft || isDedicatedMaster"
          :title="isDedicatedMaster
            ? '该资料项由引擎专用同步器执行，映射不参与执行'
            : (hasDraft ? '当前已有未发布的草稿' : '把已发布内容拷到草稿区，之后可自由编辑')"
          @click="onCreateOrResetDraft"
        >
          <template #icon>
            <FormOutlined />
          </template>
          {{ hasDraft ? '已有草稿' : '创建草稿' }}
        </a-button>
        <a-button
          v-if="isEditable"
          size="small"
          type="primary"
          :loading="publishBusy"
          :disabled="!canPublish || isDedicatedMaster"
          :title="isDedicatedMaster
            ? '该资料项由引擎专用同步器执行，映射不参与执行'
            : (publishDisabledReason || '把当前草稿发布为新的映射版本')"
          @click="onPublish"
        >
          <template #icon>
            <CloudUploadOutlined />
          </template>
          发布
        </a-button>
        <a-button
          size="small"
          :disabled="!selectedProfile"
          @click="openRevisionDrawer"
        >
          <template #icon>
            <HistoryOutlined />
          </template>
          版本列表
        </a-button>
      </a-space>
    </div>

    <!-- ② 状态提示条 -->
    <a-alert
      v-if="!sourceType"
      type="info"
      show-icon
      message="请先选择源平台"
      style="margin-bottom: 12px"
    />
    <template v-else>
      <!-- 含业务转换的资料项（树展开/价格槽位/幂等合并）仍由专用同步器执行 -->
      <a-alert
        v-if="isDedicatedMaster"
        type="warning"
        show-icon
        class="smp-alert"
        message="该资料项由引擎专用同步器执行"
      >
        <template #description>
          它包含无法用字段映射表达的业务转换（分类树展开、价格槽位、等级解析、幂等合并等），
          当前映射页的编辑/发布不会改变同步结果。
        </template>
      </a-alert>
      <a-alert
        v-else-if="isSimpleMaster"
        type="success"
        show-icon
        class="smp-alert"
        message="该资料项已接入字段映射"
      >
        <template #description>
          已发布的映射会覆盖同名字段（含转换规则）；未配置的字段仍按平台基线同步，
          不会因为少配一列而丢数据。
        </template>
      </a-alert>

      <template v-if="!isDedicatedMaster">
      <a-alert
        v-if="selectedProfile && !isEditable"
        type="warning"
        show-icon
        class="smp-alert"
        message="平台通用方案（只读）"
      >
        <template #description>
          这份方案由平台统一维护、所有租户共用，改坏会影响全部租户的导入，因此不可直接编辑或发布。
          如需为本租户定制，请点右上角「复制为新方案」，然后在副本上编辑并发布。
        </template>
      </a-alert>
      <a-alert
        v-else-if="selectedProfile && mappingStatus === 'PUBLISHED'"
        type="info"
        show-icon
        class="smp-alert"
        :message="hasDraft ? '当前展示的是已发布版本（有未发布草稿）' : '当前展示的是已发布版本（只读）'"
      >
        <template #description>
          {{ hasDraft
            ? '线上同步仍按这个版本执行；草稿修改要发布后才会生效。'
            : '要修改请先点「创建草稿」：草稿是独立的待发布副本，编辑不会影响线上同步，发布后才生效。' }}
        </template>
      </a-alert>
      <a-alert
        v-else-if="selectedProfile && mappingStatus === 'DRAFT' && !hasDraft"
        type="warning"
        show-icon
        class="smp-alert"
        message="当前还没有草稿"
      >
        <template #description>
          线上已有 {{ publishedRowCount }} 条已发布映射。点「创建草稿」复制一份再编辑，或切到「已发布」查看当前线上规则。
        </template>
      </a-alert>
      <a-alert
        v-else-if="selectedProfile && mappingStatus === 'DRAFT' && hasDraft"
        type="success"
        show-icon
        class="smp-alert"
        message="正在编辑草稿"
      >
        <template #description>
          草稿编辑不影响线上（线上仍按已发布版本 v{{ selectedProfile.currentVersion ?? '-' }} 执行）。
          改完点「保存草稿」，校验通过后再发布。
        </template>
      </a-alert>
      <a-alert
        v-else-if="!selectedProfile && !profileLoading"
        type="info"
        show-icon
        class="smp-alert"
        message="该平台还没有映射方案"
      >
        <template #description>
          点「新建方案」创建一套本租户专用的映射；若需要以平台通用方案为起点，请先选它再「复制为新方案」。
        </template>
      </a-alert>
      </template>
    </template>

    <!-- ③ 单据类型 / 分层 / 行级操作 -->
    <div class="smp-toolbar">
      <div class="smp-toolbar-left">
        <span class="smp-field-label">单据类型</span>
        <!--
          可搜索 + 可自由输入：单据类型清单来自同步引擎注册表（经父页面传入），
          但用户也可能要维护注册表里还没登记的类型，故允许直接输入编码回车。
        -->
        <a-select
          :value="billType || undefined"
          size="small"
          style="width: 240px"
          show-search
          allow-clear
          :filter-option="filterBillType"
          :options="billTypeOptions"
          placeholder="选择或输入单据类型"
          :disabled="!selectedProfile"
          @change="onBillTypeChange"
          @search="onBillTypeSearch"
        >
          <template #notFoundContent>
            <div style="padding: 4px 2px">
              <a-button
                v-if="billTypeSearch && billTypeSearch !== billType"
                type="link"
                size="small"
                @click="onBillTypeChange(billTypeSearch)"
              >
                使用「{{ billTypeSearch }}」
              </a-button>
              <span
                v-else
                class="smp-muted"
              >输入编码可直接使用</span>
            </div>
          </template>
        </a-select>
        <a-tag
          v-if="billType"
          color="default"
          class="smp-billcode"
        >
          {{ billType }}
        </a-tag>

        <a-input
          v-model:value="rowSearch"
          size="small"
          allow-clear
          placeholder="搜索源/目标字段"
          style="width: 180px"
          :disabled="!billType"
        />

        <a-divider type="vertical" />

        <a-radio-group
          :value="mappingStatus"
          size="small"
          button-style="solid"
          @change="(e: any) => onMappingStatusChange(e.target.value)"
        >
          <a-radio-button value="DRAFT">
            草稿
            <span v-if="draftRowCount > 0">（{{ draftRowCount }}）</span>
          </a-radio-button>
          <a-radio-button value="PUBLISHED">
            已发布
            <span v-if="publishedRowCount > 0">（{{ publishedRowCount }}）</span>
          </a-radio-button>
        </a-radio-group>

        <a-tag
          v-if="rowsLoadedDetail"
          color="blue"
        >
          表头 {{ headerRows.length }} · 明细 {{ detailRows.length }}
        </a-tag>
      </div>

      <a-space
        wrap
        :size="6"
      >
        <a-button
          size="small"
          :loading="fieldLoading"
          :disabled="!sourceType || !billType"
          title="重新采集外部平台该单据类型返回的字段"
          @click="onRefreshSchema"
        >
          <template #icon>
            <SyncOutlined />
          </template>
          刷新平台字段
        </a-button>
        <a-button
          size="small"
          :loading="templateBusy"
          :disabled="!canEditRows"
          title="按平台字段清单生成一套默认映射（会覆盖当前草稿的行）"
          @click="onInitTemplate"
        >
          <template #icon>
            <ThunderboltOutlined />
          </template>
          从模板初始化
        </a-button>
        <a-button
          size="small"
          :disabled="!selectedProfile || !billType"
          @click="onExport"
        >
          <template #icon>
            <DownloadOutlined />
          </template>
          导出 JSON
        </a-button>
        <a-button
          size="small"
          :disabled="!canEditRows"
          @click="onImport"
        >
          <template #icon>
            <UploadOutlined />
          </template>
          导入 JSON
        </a-button>
        <a-button
          size="small"
          :loading="validateBusy"
          :disabled="!selectedProfile || !billType"
          title="校验当前映射，ERROR 会阻断发布"
          @click="onValidate"
        >
          <template #icon>
            <SafetyCertificateOutlined />
          </template>
          校验
        </a-button>
        <a-button
          size="small"
          :disabled="!selectedProfile || !billType"
          @click="previewOpen = true"
        >
          <template #icon>
            <EyeOutlined />
          </template>
          预览
        </a-button>
        <a-button
          size="small"
          :disabled="!sourceType"
          @click="impactOpen = true"
        >
          <template #icon>
            <ApartmentOutlined />
          </template>
          影响分析
        </a-button>
        <a-button
          size="small"
          :disabled="!sourceType"
          @click="valueMapOpen = true"
        >
          <template #icon>
            <DatabaseOutlined />
          </template>
          值字典
        </a-button>
        <a-button
          v-if="canEditRows"
          size="small"
          type="primary"
          :loading="saveBusy"
          :disabled="!canSave"
          :title="saveDisabledReason"
          @click="onSaveDraft"
        >
          <template #icon>
            <SaveOutlined />
          </template>
          保存草稿
        </a-button>
      </a-space>
    </div>

    <!-- ④ 校验结果 -->
    <a-alert
      v-if="validateResult"
      :type="validateResult.errorCount ? 'error' : (validateResult.warnCount ? 'warning' : 'success')"
      show-icon
      class="smp-alert"
      closable
      @close="validateResult = null"
    >
      <template #message>
        校验完成：错误 {{ validateResult.errorCount || 0 }} 条，警告 {{ validateResult.warnCount || 0 }} 条
        <span v-if="validateResult.errorCount">（存在错误，发布已被禁止）</span>
      </template>
      <template #description>
        <div
          v-if="!validateResult.issues.length"
          class="smp-muted"
        >
          没有发现问题。
        </div>
        <a-table
          v-else
          size="small"
          :columns="issueColumns"
          :data-source="validateResult.issues"
          :pagination="{ pageSize: 6, size: 'small', showSizeChanger: false }"
          row-key="__key"
        >
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'level'">
              <a-tag :color="record.level === 'ERROR' ? 'red' : 'orange'">
                {{ record.level === 'ERROR' ? '错误' : '警告' }}
              </a-tag>
            </template>
            <template v-if="column.key === 'rowIndex'">
              {{ record.rowIndex != null ? `第 ${record.rowIndex + 1} 行` : '-' }}
            </template>
          </template>
        </a-table>
      </template>
    </a-alert>

    <!-- ⑤ 映射表格（表头 / 明细分栏） -->
    <a-spin :spinning="mappingLoading">
      <a-empty
        v-if="!selectedProfile"
        description="请先选择或新建映射方案"
        style="padding: 48px 0"
      />
      <a-empty
        v-else-if="!billType"
        description="请选择单据类型"
        style="padding: 48px 0"
      />
      <template v-else>
        <a-alert
          v-if="rowsLoaded && rows.length === 0"
          type="info"
          show-icon
          style="margin-bottom: 8px"
          message="该单据类型还没有映射行"
        >
          <template #description>
            可点右上角「生成默认映射」按平台字段清单生成一套，或切到「已发布」查看线上版本。
          </template>
        </a-alert>
        <div class="smp-table-wrap">
          <ArVxeTable
            :columns="columns"
            :data-source="mergedRows"
            :pagination="pagination"
            row-key="_key"
            size="small"
            :scroll="{ x: 'max-content', y: 480 }"
            :row-class-name="rowClassName"
          >
            <template #bodyCell="{ column, record, index }">
              <!-- 分组行：只在第一列显示分隔标题，其余列留空 -->
              <template v-if="record._group">
                <div
                  v-if="column.key === 'index'"
                  class="smp-group-title"
                >
                  {{ record._group === 'HEADER' ? '表头映射（HEADER）' : '明细映射（DETAIL）' }}
                </div>
              </template>
              <template v-else>
                <!-- 序号 -->
                <template v-if="column.key === 'index'">
                  {{ record._index + 1 }}
                </template>

                <!-- 目标字段 -->
                <template v-else-if="column.key === 'targetField'">
                  <a-select
                    v-model:value="record.targetField"
                    size="small"
                    style="width: 170px"
                    show-search
                    allow-clear
                    option-filter-prop="label"
                    :disabled="!canEditRows"
                    :options="targetFieldOptions"
                    placeholder="选择或输入目标字段"
                    @change="(v: any) => onTargetFieldChange(record, v)"
                  >
                    <template #notFoundContent>
                      <a-spin
                        v-if="fieldLoading"
                        size="small"
                      />
                      <span v-else>无匹配目标字段</span>
                    </template>
                  </a-select>
                  <a-input
                    v-if="canEditRows && !targetFieldOptions.length"
                    v-model:value="record.targetField"
                    size="small"
                    style="width: 170px; margin-top: 4px"
                    placeholder="手填目标字段"
                  />
                </template>

                <!-- 目标标签 -->
                <template v-else-if="column.key === 'targetLabel'">
                  <a-input
                    v-model:value="record.targetLabel"
                    size="small"
                    style="width: 130px"
                    :disabled="!canEditRows"
                    placeholder="目标字段名"
                  />
                </template>

                <!-- 源字段 -->
                <template v-else-if="column.key === 'sourceField'">
                  <a-select
                    v-model:value="record.sourceField"
                    size="small"
                    style="width: 170px"
                    show-search
                    allow-clear
                    option-filter-prop="label"
                    :disabled="!canEditRows"
                    :options="sourceFieldOptions(record.scope)"
                    placeholder="选择或输入源字段"
                    @change="(v: any) => onSourceFieldChange(record, v)"
                  >
                    <template #notFoundContent>
                      <a-spin
                        v-if="fieldLoading"
                        size="small"
                      />
                      <span v-else>无匹配源字段（可直接手填）</span>
                    </template>
                  </a-select>
                  <a-input
                    v-if="canEditRows"
                    v-model:value="record.sourceField"
                    size="small"
                    style="width: 170px; margin-top: 4px"
                    placeholder="或手填源字段名"
                  />
                </template>

                <!-- 源标签 -->
                <template v-else-if="column.key === 'sourceLabel'">
                  <a-input
                    v-model:value="record.sourceLabel"
                    size="small"
                    style="width: 130px"
                    :disabled="!canEditRows"
                    placeholder="源字段名"
                  />
                </template>

                <!-- 转换类型 -->
                <template v-else-if="column.key === 'transformType'">
                  <a-select
                    v-model:value="record.transformType"
                    size="small"
                    style="width: 120px"
                    :disabled="!canEditRows"
                    :options="TRANSFORM_TYPE_OPTIONS"
                    @change="(v: any) => onTransformTypeChange(record, v)"
                  />
                </template>

                <!-- 转换配置 -->
                <template v-else-if="column.key === 'transformConfig'">
                  <TransformConfigEditor
                    :type="record.transformType"
                    :config="record.transformConfig"
                    :value-maps="valueMaps"
                    :disabled="!canEditRows"
                    @update:config="(cfg: any) => onTransformConfigChange(record, cfg)"
                  />
                </template>

                <!-- 值字典 -->
                <template v-else-if="column.key === 'valueMapCode'">
                  <a-select
                    v-model:value="record.valueMapCode"
                    size="small"
                    style="width: 140px"
                    allow-clear
                    show-search
                    option-filter-prop="label"
                    :disabled="!canEditRows"
                    :options="valueMapSelectOptions"
                    placeholder="可选"
                  />
                </template>

                <!-- 旧接口兼容：默认值 -->
                <template v-else-if="column.key === 'defaultValue'">
                  <a-input
                    v-model:value="record.defaultValue"
                    size="small"
                    style="width: 100px"
                    :disabled="!canEditRows"
                    placeholder="默认值"
                  />
                </template>

                <!-- 必填 -->
                <template v-else-if="column.key === 'required'">
                  <a-checkbox
                    v-model:checked="record.required"
                    :disabled="!canEditRows"
                  />
                </template>

                <!-- 排序 -->
                <template v-else-if="column.key === 'sortOrder'">
                  <span>{{ record.sortOrder }}</span>
                </template>

                <!-- 状态 -->
                <template v-else-if="column.key === 'status'">
                  <a-tag :color="record.status === 0 ? 'default' : 'green'">
                    {{ record.status === 0 ? '停用' : '启用' }}
                  </a-tag>
                </template>

                <!-- 操作 -->
                <template v-else-if="column.key === 'action'">
                  <a-space
                    v-if="canEditRows"
                    :size="2"
                  >
                    <a-button
                      type="text"
                      size="small"
                      :disabled="index === 0"
                      title="上移"
                      @click="moveRow(record, -1)"
                    >
                      <template #icon>
                        <ArrowUpOutlined />
                      </template>
                    </a-button>
                    <a-button
                      type="text"
                      size="small"
                      title="下移"
                      @click="moveRow(record, 1)"
                    >
                      <template #icon>
                        <ArrowDownOutlined />
                      </template>
                    </a-button>
                    <a-popconfirm
                      title="确定删除这一行映射？"
                      ok-text="删除"
                      cancel-text="取消"
                      @confirm="removeRow(record)"
                    >
                      <a-button
                        type="text"
                        danger
                        size="small"
                        title="删除"
                      >
                        <template #icon>
                          <DeleteOutlined />
                        </template>
                      </a-button>
                    </a-popconfirm>
                  </a-space>
                  <span
                    v-else
                    class="smp-muted"
                  >只读</span>
                </template>
              </template>
            </template>
          </ArVxeTable>
        </div>

        <div
          v-if="canEditRows"
          class="smp-addbar"
        >
          <a-space>
            <a-button
              size="small"
              type="dashed"
              @click="addRow('HEADER')"
            >
              <template #icon>
                <PlusOutlined />
              </template>
              新增表头映射
            </a-button>
            <a-button
              size="small"
              type="dashed"
              @click="addRow('DETAIL')"
            >
              <template #icon>
                <PlusOutlined />
              </template>
              新增明细映射
            </a-button>
            <a-tag
              v-if="dirty"
              color="orange"
            >
              有未保存的修改
            </a-tag>
          </a-space>
        </div>
      </template>
    </a-spin>

    <!-- ⑥ 子抽屉：新建/复制方案 -->
    <a-modal
      v-model:open="profileModalOpen"
      :title="profileForm.fromProfileId ? '复制为新方案' : '新建映射方案'"
      :confirm-loading="profileSaving"
      width="560px"
      @ok="submitProfileForm"
    >
      <a-form
        layout="vertical"
        size="small"
      >
        <a-form-item
          label="源平台"
          required
        >
          <a-input
            :value="sourceType"
            disabled
          />
        </a-form-item>
        <a-form-item
          v-if="profileForm.fromProfileId"
          label="复制自"
        >
          <a-input
            :value="profileForm.fromLabel"
            disabled
          />
        </a-form-item>
        <a-form-item
          label="方案编码"
          required
          extra="英文/数字/下划线，租户内唯一；例如 tenant_a"
        >
          <a-input
            v-model:value="profileForm.profileCode"
            placeholder="如 tenant_a"
          />
        </a-form-item>
        <a-form-item
          label="方案名称"
          required
        >
          <a-input
            v-model:value="profileForm.profileName"
            placeholder="如 皇朝酒店用品商行专用映射"
          />
        </a-form-item>
        <a-form-item label="说明">
          <a-textarea
            v-model:value="profileForm.description"
            :rows="2"
            placeholder="可选，写清这套方案为什么存在"
          />
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- ⑥-2 子抽屉：导入 JSON -->
    <a-modal
      v-model:open="importOpen"
      title="导入映射 JSON"
      width="640px"
      :confirm-loading="importBusy"
      ok-text="导入到草稿"
      cancel-text="取消"
      @ok="submitImport"
    >
      <a-alert
        type="info"
        show-icon
        message="导入会写入当前草稿（不会直接发布）。内容可以是行数组，或 { billType, rows } 结构。"
        style="margin-bottom: 12px"
      />
      <a-space style="margin-bottom: 8px">
        <a-button
          size="small"
          @click="onPickImportFile"
        >
          <template #icon>
            <FolderOpenOutlined />
          </template>
          选择文件
        </a-button>
        <a-button
          size="small"
          @click="fillImportSample"
        >
          填入示例
        </a-button>
        <a-button
          size="small"
          @click="importText = ''"
        >
          清空
        </a-button>
      </a-space>
      <input
        ref="importFileRef"
        type="file"
        accept="application/json,.json"
        style="display: none"
        @change="onImportFileChange"
      >
      <a-textarea
        v-model:value="importText"
        :rows="14"
        placeholder='[ { "scope": "HEADER", "sourceField": "customer_code", "targetField": "partyCode", "transformType": "direct" } ]'
        class="smp-json-input"
      />
    </a-modal>

    <!-- ⑦ 子抽屉：版本列表 / 回滚 -->
    <a-drawer
      v-model:open="revisionOpen"
      title="方案版本列表"
      width="520px"
    >
      <a-spin :spinning="revisionLoading">
        <a-empty
          v-if="!revisionLoading && revisions.length === 0"
          description="暂无版本记录（尚未发布过）"
        />
        <a-timeline v-else>
          <a-timeline-item
            v-for="rev in revisions"
            :key="rev.version"
            :color="rev.version === selectedProfile?.currentVersion ? 'green' : 'gray'"
          >
            <div class="smp-rev">
              <div class="smp-rev-head">
                <b>v{{ rev.version }}</b>
                <a-tag
                  v-if="rev.version === selectedProfile?.currentVersion"
                  color="green"
                >
                  当前线上
                </a-tag>
                <span class="smp-muted">{{ formatTime(rev.publishedAt) }}</span>
                <span
                  v-if="rev.publishedBy"
                  class="smp-muted"
                >by {{ rev.publishedBy }}</span>
              </div>
              <div class="smp-rev-body">
                <span v-if="rev.rowCount != null">共 {{ rev.rowCount }} 行</span>
                <span
                  v-if="rev.remark"
                  class="smp-muted"
                >备注：{{ rev.remark }}</span>
              </div>
              <a-popconfirm
                v-if="isEditable && rev.version !== selectedProfile?.currentVersion"
                :title="`回滚到 v${rev.version}？将以该版本内容重新发布一个新版本，历史不回退。`"
                ok-text="回滚"
                cancel-text="取消"
                @confirm="onRollback(rev.version)"
              >
                <a-button
                  size="small"
                  :loading="rollbackBusy"
                >
                  回滚到此版本
                </a-button>
              </a-popconfirm>
            </div>
          </a-timeline-item>
        </a-timeline>
      </a-spin>
    </a-drawer>

    <!-- ⑧ 子抽屉：预览 -->
    <MappingPreviewDrawer
      v-model:open="previewOpen"
      :profile-id="selectedProfileId"
      :bill-type="billType"
    />

    <!-- ⑨ 子抽屉：值字典 -->
    <ValueMappingDrawer
      v-model:open="valueMapOpen"
      :source-type="sourceType"
      @changed="onValueMapsChanged"
    />

    <!-- ⑩ 子抽屉：影响分析 -->
    <a-drawer
      v-model:open="impactOpen"
      title="目标字段影响分析"
      width="760px"
    >
      <a-alert
        type="info"
        show-icon
        message="查一个目标字段被哪些单据类型/方案引用：改这个字段的含义前先看一遍，避免改坏别的单据。"
        style="margin-bottom: 12px"
      />
      <a-space
        style="margin-bottom: 12px"
      >
        <a-select
          v-model:value="impactField"
          size="small"
          style="width: 240px"
          show-search
          allow-clear
          option-filter-prop="label"
          :options="targetFieldOptions"
          placeholder="选择目标字段"
        />
        <a-input
          v-model:value="impactFieldManual"
          size="small"
          style="width: 200px"
          placeholder="或手工输入字段名"
        />
        <a-button
          type="primary"
          size="small"
          :loading="impactBusy"
          @click="runImpact"
        >
          查询
        </a-button>
      </a-space>

      <a-spin :spinning="impactBusy">
        <template v-if="impactResult">
          <a-descriptions
            size="small"
            :column="2"
            bordered
            style="margin-bottom: 12px"
          >
            <a-descriptions-item label="目标字段">
              {{ impactResult.targetField }}
            </a-descriptions-item>
            <a-descriptions-item label="引用总数">
              {{ impactResult.total ?? impactResult.items.length }}
            </a-descriptions-item>
          </a-descriptions>
          <a-table
            v-if="impactResult.items.length"
            size="small"
            :columns="impactColumns"
            :data-source="impactResult.items"
            :pagination="{ pageSize: 20, size: 'small', showSizeChanger: false }"
            row-key="__k"
          />
          <a-empty
            v-else
            description="该字段没有被任何映射引用"
            style="padding: 32px 0"
          />
        </template>
        <a-empty
          v-else-if="!impactBusy"
          description="尚未查询"
          style="padding: 32px 0"
        />
      </a-spin>
    </a-drawer>
  </div>
</template>

<script setup lang="ts">
/**
 * 外链同步 —— 字段映射面板（v2）
 *
 * 与旧的内联实现相比，这里把映射当成**有版本的方案**来管：
 *   平台通用方案（只读） → 租户复制出自己那份 → 建草稿 → 编辑/校验 → 发布 → 可回滚
 * 表格只读写草稿（或已发布快照），发布是显式动作，避免"改一下所有租户立刻受影响"。
 *
 * 数据口径：
 *   · 平台/单据类型清单由父页面（同步引擎注册表）传入，保证与「同步配置」一致；
 *   · 映射行、平台字段、值字典全部走 /v1/sync-mapping 下的 v2 接口。
 */
import { computed, h, ref, watch } from 'vue'
import { Input, message, Modal } from 'ant-design-vue'
import ArVxeTable from '@/components/ArVxeTable/index.vue'
import {
  ArrowUpOutlined,
  ArrowDownOutlined,
  PlusOutlined,
  CopyOutlined,
  DeleteOutlined,
  ReloadOutlined,
  SaveOutlined,
  SyncOutlined,
  ThunderboltOutlined,
  FormOutlined,
  CloudUploadOutlined,
  HistoryOutlined,
  DownloadOutlined,
  UploadOutlined,
  SafetyCertificateOutlined,
  EyeOutlined,
  ApartmentOutlined,
  DatabaseOutlined,
  FolderOpenOutlined,
} from '@ant-design/icons-vue'
import {
  syncMappingProfileApi,
  syncMappingRowApi,
  syncValueMapApi,
  syncSchemaApi,
  syncImpactApi,
  TRANSFORM_TYPE_OPTIONS,
  type ImpactResult,
  type MappingProfile,
  type MappingRevision,
  type MappingRow,
  type MappingRowStatus,
  type MappingScope,
  type SchemaField,
  type TransformConfig,
  type ValidateResult,
  type ValueMap,
} from '@/api/syncMapping'
import TransformConfigEditor from './TransformConfigEditor.vue'
import ValueMappingDrawer from './ValueMappingDrawer.vue'
import MappingPreviewDrawer from './MappingPreviewDrawer.vue'

interface PlatformItem {
  sourceType: string
  systemName: string
}

const props = withDefaults(
  defineProps<{
    /** 可同步平台清单（来自同步引擎注册表） */
    platforms?: PlatformItem[]
    /** 该平台支持的单据类型（同样来自引擎注册表，用于单据类型下拉） */
    billTypes?: Array<{ code: string; name?: string }>
    /** 初始选中的源平台（从「同步配置」跳转时带过来） */
    initialSourceType?: string
  }>(),
  {
    platforms: () => [],
    billTypes: () => [],
    initialSourceType: '',
  },
)

// ══════════════════════ 基础状态 ══════════════════════

const sourceType = ref<string>(props.initialSourceType || props.platforms[0]?.sourceType || '')
const profileLoading = ref(false)
const profiles = ref<MappingProfile[]>([])
const selectedProfileId = ref<number | string | null>(null)

const billType = ref<string>('')
/** 从当前方案已有映射行里发现的单据类型（注册表给不全时兜底） */
const discoveredBillTypes = ref<string[]>([])
/** 映射行搜索（源字段/标签/目标字段） */
const rowSearch = ref('')
const mappingStatus = ref<MappingRowStatus>('DRAFT')

const rows = ref<MappingRow[]>([])
const mappingLoading = ref(false)
const rowsLoaded = ref(false)
const dirty = ref(false)

const schemaFields = ref<SchemaField[]>([])
const fieldLoading = ref(false)

const valueMaps = ref<ValueMap[]>([])

const saveBusy = ref(false)
const draftBusy = ref(false)
const publishBusy = ref(false)
const rollbackBusy = ref(false)
const templateBusy = ref(false)
const validateBusy = ref(false)
const validateResult = ref<ValidateResult | null>(null)

const previewOpen = ref(false)
const valueMapOpen = ref(false)
const impactOpen = ref(false)

/** 两个分层的行数（表格里用来显示「草稿 / 已发布」标签上的计数） */
const draftRowCount = ref(0)
const publishedRowCount = ref(0)

const rowsLoadedDetail = computed(() => rowsLoaded.value && rows.value.length > 0)

const sourceOptions = computed(() =>
  (props.platforms || []).map(p => ({
    value: p.sourceType,
    label: p.systemName || p.sourceType,
  })),
)

const selectedProfile = computed<MappingProfile | null>(
  () => profiles.value.find(p => String(p.id) === String(selectedProfileId.value)) || null,
)

/** 是否可编辑：后端以 editable 为准（平台通用方案对租户为 false） */
const isEditable = computed(() => selectedProfile.value?.editable === true)
/** 资料类（master:xxx） */
const isMasterItem = computed(() => String(billType.value || '').startsWith('master:'))
/**
 * 仍由专用同步器执行的资料项（含树展开/价格槽位/幂等合并等业务转换）。
 * 其余 master 项已接入字段映射，改映射并发布会真的生效。
 */
const DEDICATED_MASTER_KINDS = new Set([
  'category', 'partycategory', 'pricegrade', 'gradeprice', 'partygrade',
  'contact', 'partybalance', 'barcode', 'productprice', 'subject',
  'acctbalance', 'stock', 'productunit', 'pricerule', 'acctperiod',
])
const masterKind = computed(() => {
  const bt = String(billType.value || '')
  return bt.startsWith('master:') ? bt.slice('master:'.length) : ''
})
const isDedicatedMaster = computed(() => isMasterItem.value && DEDICATED_MASTER_KINDS.has(masterKind.value))
const isSimpleMaster = computed(() => isMasterItem.value && !isDedicatedMaster.value)

/** 当前方案是否有草稿（草稿区有行即为有草稿） */
const hasDraft = computed(() => draftRowCount.value > 0)

/** 当前视图是否可编辑：方案可编辑 + 看的是草稿 */
const canEditRows = computed(() => isEditable.value && mappingStatus.value === 'DRAFT' && !!billType.value)

const statusText = computed(() => {
  const p = selectedProfile.value
  if (!p) return ''
  if (p.editable !== true) return '只读'
  if (p.status === 'DRAFT') return '草稿中'
  if (p.status === 'DISABLED') return '已停用'
  return hasDraft.value ? '已发布（有未发布草稿）' : '已发布'
})

const statusColor = computed(() => {
  const p = selectedProfile.value
  if (!p) return 'default'
  if (p.editable !== true) return 'default'
  if (p.status === 'DRAFT') return 'orange'
  if (p.status === 'DISABLED') return 'red'
  return hasDraft.value ? 'gold' : 'green'
})

const profileOptions = computed(() =>
  profiles.value.map(p => ({
    value: p.id,
    label: `${p.profileName || p.profileCode}（${p.profileCode}）${p.tenantId === 0 ? ' · 平台通用' : ''}${p.isDefault ? ' · 默认' : ''}`,
  })),
)

/** 单据类型下拉的搜索词（支持直接输入编码使用） */
const billTypeSearch = ref('')

/**
 * 单据类型选项。
 *
 * 来源优先级：父页面传入的注册表聚合（覆盖平台支持的全部类型） → 当前行里出现过的类型。
 * 后者是兜底：注册表没给（或给不全）时，至少能回到已经维护过的那些类型。
 */
const billTypeOptions = computed(() => {
  const seen: string[] = []
  /** 编码 → 展示名（注册表给了中文名就带出来，否则只显示编码） */
  const labelMap = new Map<string, string>()
  const push = (code?: string, name?: string) => {
    const c = String(code ?? '').trim()
    if (!c || seen.includes(c)) return
    seen.push(c)
    labelMap.set(c, name && name !== c ? `${name}（${c}）` : c)
  }
  for (const bt of props.billTypes || []) push(bt.code, bt.name)
  // 方案里实际维护过的类型优先补进来（注册表可能没给全）
  for (const code of discoveredBillTypes.value) push(code)
  if (billType.value) push(billType.value, labelMap.get(billType.value))
  for (const r of rows.value) push(r.billType)
  return seen.map(v => ({ value: v, label: labelMap.get(v) || v }))
})

function filterBillType(input: string, option: any): boolean {
  const kw = String(input || '').toLowerCase()
  if (!kw) return true
  return String(option?.value || '').toLowerCase().includes(kw)
    || String(option?.label || '').toLowerCase().includes(kw)
}

function onBillTypeSearch(v: string) {
  billTypeSearch.value = v
}

function rowMatchesSearch(r: any): boolean {
  const kw = rowSearch.value.trim().toLowerCase()
  if (!kw) return true
  return [r?.sourceField, r?.sourceLabel, r?.targetField, r?.targetLabel, r?.billType]
    .some(v => String(v ?? '').toLowerCase().includes(kw))
}

const headerRows = computed(() => rows.value.filter(
  r => (r.scope || 'HEADER') === 'HEADER' && rowMatchesSearch(r)))
const detailRows = computed(() => rows.value.filter(
  r => r.scope === 'DETAIL' && rowMatchesSearch(r)))

// ══════════════════════ 表格列 ══════════════════════

/** 表格列。
 *  注意：不能用 `:scroll="{ x: 'max-content' }"` 的字符串宽度（会把表头 th 算成 0），
 *  这里给 ArVxeTable 用的 x 是 max-content 但列宽都是具体像素，vxe 分支能正确计算。 */
const columns = [
  { title: '序号', key: 'index', width: 60, align: 'center' as const },
  { title: '源字段', key: 'sourceField', width: 180 },
  { title: '源标签', key: 'sourceLabel', width: 130 },
  { title: '目标字段', key: 'targetField', width: 180 },
  { title: '目标标签', key: 'targetLabel', width: 130 },
  { title: '转换类型', key: 'transformType', width: 130 },
  { title: '转换配置', key: 'transformConfig', width: 150 },
  { title: '值字典', key: 'valueMapCode', width: 150 },
  { title: '默认值', key: 'defaultValue', width: 110 },
  { title: '必填', key: 'required', width: 60, align: 'center' as const },
  { title: '排序', key: 'sortOrder', width: 60, align: 'center' as const },
  { title: '状态', key: 'status', width: 80, align: 'center' as const },
  { title: '操作', key: 'action', width: 110, align: 'center' as const, fixed: 'right' as const },
]

const pagination = {
  pageSize: 50,
  showSizeChanger: true,
  pageSizeOptions: ['20', '50', '100'],
  showTotal: (total: number) => `共 ${total} 行`,
}

/** 分组行的固定 key（纯展示行，不参与编辑与提交） */
const GROUP_HEADER_KEY = '__group_header'
const GROUP_DETAIL_KEY = '__group_detail'

/** 记录行在所属分层里的序号（表格「序号」列用，不参与提交） */
function assignRowIndex(row: MappingRow, index: number) {
  const target = row as MappingRow & { _index?: number }
  target._index = index
}

/**
 * 表格数据 = 分组标题行 + 行对象引用。
 *
 * ⚠️ 普通行**必须直接引用 rows 里的对象**（不能 `{ ...r }` 浅拷贝）：
 * 表格里的输入框 v-model 到 record 上，拷贝一份改的就是副本，
 * 用户看着改了、保存时提交的却是旧值。
 */
const mergedRows = computed<any[]>(() => {
  const list: any[] = []
  const header = headerRows.value
  const detail = detailRows.value
  if (header.length) {
    list.push({ _key: GROUP_HEADER_KEY, _group: 'HEADER', scope: 'HEADER' })
    header.forEach((r, i) => {
      assignRowIndex(r, i)
      list.push(r)
    })
  }
  if (detail.length) {
    list.push({ _key: GROUP_DETAIL_KEY, _group: 'DETAIL', scope: 'DETAIL' })
    detail.forEach((r, i) => {
      assignRowIndex(r, i)
      list.push(r)
    })
  }
  // 空表时保留两个分组标题行，避免「空表格」看起来像加载失败
  if (!header.length && !detail.length) {
    list.push({ _key: GROUP_HEADER_KEY, _group: 'HEADER', scope: 'HEADER' })
    list.push({ _key: GROUP_DETAIL_KEY, _group: 'DETAIL', scope: 'DETAIL' })
  }
  return list
})

function rowClassName(record: any): string {
  return record?._group ? 'smp-group-row' : ''
}

// ══════════════════════ 字段选项 ══════════════════════

const targetFieldOptions = computed(() =>
  schemaFields.value
    .filter(f => f.field)
    .map(f => ({ value: f.field, label: `${f.label || f.field}（${f.field}）` })),
)

/** 源字段下拉：优先按分层过滤（后端给了 scope 才过滤） */
function sourceFieldOptions(scope: MappingScope) {
  const withScope = schemaFields.value.filter(f => f.scope === scope)
  const list = withScope.length ? withScope : schemaFields.value
  return list
    .filter(f => f.field)
    .map(f => ({ value: f.field, label: `${f.label || f.field}（${f.field}）` }))
}

const valueMapSelectOptions = computed(() =>
  valueMaps.value.map(v => ({
    value: v.code,
    label: `${v.name || v.code}（${v.code}）`,
  })),
)

const issueColumns = [
  { title: '层级', key: 'level', width: 80, align: 'center' as const },
  { title: '行号', key: 'rowIndex', width: 100, align: 'center' as const },
  { title: '字段', key: 'field', dataIndex: 'field', width: 160 },
  { title: '说明', key: 'message', dataIndex: 'message' },
]

// ══════════════════════ 加载 ══════════════════════

function formatTime(v?: string): string {
  if (!v) return '-'
  return String(v).replace('T', ' ').slice(0, 19)
}

/** 统一的错误提示（后端 4xx/5xx 的 message 走 request 拦截器抛出） */
function toastError(e: any, fallback: string) {
  const text = e?.message || e?.response?.data?.message || fallback
  message.error(text)
}

/** 行数据归一化：补齐默认值、生成稳定 _key（id 可能为临时值） */
let rowSeq = 0
function normalizeRow(r: Partial<MappingRow>, bill: string): MappingRow & { _key: string } {
  const key = r.id != null ? `id_${r.id}` : `new_${++rowSeq}`
  return {
    id: r.id,
    profileId: r.profileId,
    billType: r.billType || bill,
    scope: (r.scope || 'HEADER') as MappingScope,
    sourceField: r.sourceField || '',
    sourceLabel: r.sourceLabel || '',
    targetField: r.targetField || '',
    targetLabel: r.targetLabel || '',
    transformType: r.transformType || 'direct',
    transformConfig: r.transformConfig ?? null,
    valueMapCode: r.valueMapCode || '',
    defaultValue: r.defaultValue ?? '',
    required: !!r.required,
    sortOrder: r.sortOrder ?? 0,
    mappingStatus: r.mappingStatus,
    mappingVersion: r.mappingVersion,
    status: r.status ?? 1,
    _key: key,
  }
}

async function loadProfiles() {
  if (!sourceType.value) {
    profiles.value = []
    selectedProfileId.value = null
    return
  }
  profileLoading.value = true
  try {
    const res = await syncMappingProfileApi.list(sourceType.value)
    profiles.value = Array.isArray(res) ? res : []
    // 选中策略：保持当前选中 → 上次使用过的方案 → 默认方案 → 第一个
    const stored = localStorage.getItem(`sync_mapping_profile_${sourceType.value}`)
    const keep = profiles.value.find(p => String(p.id) === String(selectedProfileId.value))
      || (stored ? profiles.value.find(p => String(p.id) === stored) : undefined)
    const picked = keep
      || profiles.value.find(p => p.isDefault)
      || profiles.value[0]
      || null
    selectedProfileId.value = picked ? picked.id : null
  } catch (e: any) {
    profiles.value = []
    selectedProfileId.value = null
    toastError(e, '加载映射方案失败')
  } finally {
    profileLoading.value = false
  }
}

/**
 * 加载映射行。
 *
 * 同时统计「草稿 / 已发布」各自的行数：方案有没有未发布的草稿，
 * 决定了头部按钮是「创建草稿」还是「发布」，是这套交互的关键状态。
 */
async function loadRows() {
  if (!selectedProfile.value || !billType.value) {
    rows.value = []
    rowsLoaded.value = false
    return
  }
  const profileId = selectedProfile.value.id
  mappingLoading.value = true
  rowsLoaded.value = false
  try {
    // ① 当前视图（草稿 / 已发布）
    const list = await syncMappingRowApi.list(profileId, {
      billType: billType.value,
      mappingStatus: mappingStatus.value,
    })
    rows.value = (Array.isArray(list) ? list : []).map(r => normalizeRow(r as MappingRow, billType.value))
    rowsLoaded.value = true

    // ② 另一视图的计数（用于「有没有草稿」与标签计数）
    const other: MappingRowStatus = mappingStatus.value === 'DRAFT' ? 'PUBLISHED' : 'DRAFT'
    const otherList = await syncMappingRowApi.list(profileId, {
      billType: billType.value,
      mappingStatus: other,
    })
    const otherCount = Array.isArray(otherList) ? otherList.length : 0
    if (mappingStatus.value === 'DRAFT') {
      draftRowCount.value = rows.value.length
      publishedRowCount.value = otherCount
    } else {
      publishedRowCount.value = rows.value.length
      draftRowCount.value = otherCount
    }
    dirty.value = false
  } catch (e: any) {
    // 静默清空 + 下游「保存」是整批覆盖 ⇒ 用户会在不知情下把服务端映射清空，必须显式报错
    rows.value = []
    rowsLoaded.value = false
    toastError(e, '加载字段映射失败，请重试（未加载成功前不允许保存，以免覆盖服务端配置）')
  } finally {
    mappingLoading.value = false
  }
}

/**
 * 默认视图：有草稿看草稿；没有草稿但有已发布行时直接看「已发布」。
 *
 * <p>生产环境绝大多数方案平时没有草稿（只有要改的时候才创建），若默认停在空草稿，
 * 用户会以为「映射全没了」。这个选择只在切换方案/单据类型/首次进入时做一次，
 * 不在每次刷新计数时强制覆盖用户手动选的视图。</p>
 */
function applyDefaultView() {
  if (draftRowCount.value > 0) {
    mappingStatus.value = 'DRAFT'
  } else if (publishedRowCount.value > 0) {
    mappingStatus.value = 'PUBLISHED'
  } else {
    mappingStatus.value = 'DRAFT'
  }
}

/** 预估草稿存在性：不依赖单次列表接口（列表可能为空但不代表没草稿） */
async function refreshDraftCount() {
  const p = selectedProfile.value
  if (!p || !billType.value) return
  try {
    const draft = await syncMappingRowApi.list(p.id, { billType: billType.value, mappingStatus: 'DRAFT' })
    const published = await syncMappingRowApi.list(p.id, { billType: billType.value, mappingStatus: 'PUBLISHED' })
    draftRowCount.value = (Array.isArray(draft) ? draft.length : 0)
    publishedRowCount.value = (Array.isArray(published) ? published.length : 0)
  } catch {
    // 计数失败不影响主流程
  }
}

async function loadSchemaFields() {
  if (!sourceType.value) {
    schemaFields.value = []
    return
  }
  fieldLoading.value = true
  try {
    const res = await syncSchemaApi.fields({
      sourceType: sourceType.value,
      billType: billType.value || undefined,
    })
    schemaFields.value = Array.isArray(res) ? res : []
  } catch (e: any) {
    schemaFields.value = []
    // 字段元数据拿不到不阻断编辑（可以手填），只提示一次
    toastError(e, '加载平台字段失败，可手工填写字段名')
  } finally {
    fieldLoading.value = false
  }
}

async function loadValueMaps() {
  if (!sourceType.value) {
    valueMaps.value = []
    return
  }
  try {
    const res = await syncValueMapApi.list(sourceType.value)
    valueMaps.value = Array.isArray(res) ? res : []
  } catch {
    valueMaps.value = []
  }
}

async function reloadAll() {
  await loadProfiles()
  await Promise.all([loadSchemaFields(), loadValueMaps()])
  if (selectedProfile.value && billType.value) {
    await loadRows()
  }
}

// ══════════════════════ 交互：平台 / 方案 / 单据类型 ══════════════════════

async function onSourceChange(value: any) {
  const next = String(value || '')
  if (next === sourceType.value) return
  if (dirty.value) {
    const goOn = await new Promise<boolean>((resolve) => {
      Modal.confirm({
        title: '有未保存的修改',
        content: '切换平台会丢弃当前未保存的草稿修改，确定继续？',
        okText: '继续切换',
        cancelText: '留在此处',
        onOk: () => resolve(true),
        onCancel: () => resolve(false),
      })
    })
    if (!goOn) return
  }
  sourceType.value = next
  selectedProfileId.value = null
  rows.value = []
  dirty.value = false
  billType.value = ''
  discoveredBillTypes.value = []
  validateResult.value = null
  await loadProfiles()
  await discoverBillTypes()
  ensureBillTypeSelection()
  await Promise.all([loadSchemaFields(), loadValueMaps()])
  await refreshDraftCount()
  applyDefaultView()
  await loadRows()
}

async function onProfileChange(value: any) {
  if (dirty.value) {
    const goOn = await new Promise<boolean>((resolve) => {
      Modal.confirm({
        title: '有未保存的修改',
        content: '切换方案会丢弃当前未保存的草稿修改，确定继续？',
        okText: '继续切换',
        cancelText: '留在此处',
        onOk: () => resolve(true),
        onCancel: () => resolve(false),
      })
    })
    if (!goOn) return
  }
  selectedProfileId.value = value ?? null
  validateResult.value = null
  rows.value = []
  billType.value = ''
  discoveredBillTypes.value = []
  // 换方案后重新发现该方案维护过的单据类型，并默认选中一个，避免空表。
  await discoverBillTypes()
  ensureBillTypeSelection()
  await refreshDraftCount()
  // 没有草稿时默认看已发布，避免生产环境一进来就看到空表。
  applyDefaultView()
  await loadRows()
}

async function onBillTypeChange(value: any) {
  if (dirty.value) {
    const goOn = await new Promise<boolean>((resolve) => {
      Modal.confirm({
        title: '有未保存的修改',
        content: '切换单据类型会丢弃当前未保存的草稿修改，确定继续？',
        okText: '继续切换',
        cancelText: '留在此处',
        onOk: () => resolve(true),
        onCancel: () => resolve(false),
      })
    })
    if (!goOn) return
  }
  billType.value = String(value || '')
  validateResult.value = null
  await loadSchemaFields()
  await refreshDraftCount()
  applyDefaultView()
  await loadRows()
}

async function onMappingStatusChange(value: MappingRowStatus) {
  if (dirty.value && value !== mappingStatus.value) {
    const goOn = await new Promise<boolean>((resolve) => {
      Modal.confirm({
        title: '有未保存的修改',
        content: '切换到「已发布」视图会丢弃未保存的草稿修改，确定继续？',
        okText: '继续切换',
        cancelText: '留在此处',
        onOk: () => resolve(true),
        onCancel: () => resolve(false),
      })
    })
    if (!goOn) return
    dirty.value = false
  }
  mappingStatus.value = value
  await loadRows()
}

// ══════════════════════ 行编辑 ══════════════════════

function markDirty() {
  dirty.value = true
}

function onSourceFieldChange(record: any, value: any) {
  const hit = schemaFields.value.find(f => f.field === String(value || ''))
  if (hit) record.sourceLabel = hit.label || hit.field
  markDirty()
}

function onTargetFieldChange(record: any, value: any) {
  const hit = schemaFields.value.find(f => f.field === String(value || ''))
  if (hit) record.targetLabel = hit.label || hit.field
  markDirty()
}

/** 转换类型变化时把 transformConfig 重置成该类型的最小形状，避免残留旧键 */
function onTransformTypeChange(record: any, value: any) {
  const type = String(value || 'direct')
  switch (type) {
    case 'default': record.transformConfig = { value: '' }; break
    case 'enum':
    case 'lookup': record.transformConfig = { mapping: {} }; break
    case 'to_date': record.transformConfig = { format: 'yyyy-MM-dd' }; break
    case 'to_float': record.transformConfig = { scale: 2 }; break
    case 'to_str': record.transformConfig = { trim: true }; break
    default: record.transformConfig = null
  }
  markDirty()
}

function onTransformConfigChange(record: any, cfg: TransformConfig | null) {
  record.transformConfig = cfg
  markDirty()
}

/** 新增行（追加到对应分层的末尾） */
function addRow(scope: MappingScope) {
  if (!canEditRows.value) return
  const list = scope === 'DETAIL' ? detailRows.value : headerRows.value
  const maxSort = list.reduce((m, r) => Math.max(m, Number(r.sortOrder) || 0), 0)
  const row = normalizeRow(
    {
      billType: billType.value,
      scope,
      transformType: 'direct',
      sortOrder: maxSort + 1,
      status: 1,
    },
    billType.value,
  )
  rows.value.push(row as any)
  markDirty()
}

function removeRow(record: any) {
  const idx = rows.value.findIndex(r => (r as any)._key === record._key)
  if (idx >= 0) {
    rows.value.splice(idx, 1)
    markDirty()
  }
}

/** 上移 / 下移：只在同一分层内交换，并重排序号 */
function moveRow(record: any, delta: number) {
  const scope = record.scope || 'HEADER'
  const sameScope = rows.value.filter(r => (r.scope || 'HEADER') === scope)
  const pos = sameScope.findIndex(r => (r as any)._key === record._key)
  const target = pos + delta
  if (pos < 0 || target < 0 || target >= sameScope.length) return
  const a = sameScope[pos]
  const b = sameScope[target]
  const ia = rows.value.indexOf(a)
  const ib = rows.value.indexOf(b)
  rows.value.splice(ia, 1, b)
  rows.value.splice(ib, 1, a)
  // 重排该分层的 sortOrder（1 起）
  rows.value
    .filter(r => (r.scope || 'HEADER') === scope)
    .forEach((r, i) => { r.sortOrder = i + 1 })
  markDirty()
}

// ══════════════════════ 保存 / 草稿 / 发布 / 回滚 ══════════════════════

const canSave = computed(() =>
  !!selectedProfile.value && canEditRows.value && rowsLoaded.value && !!billType.value,
)

const saveDisabledReason = computed(() => {
  if (!selectedProfile.value) return '请先选择映射方案'
  if (!billType.value) return '请先选择单据类型'
  if (!isEditable.value) return '平台通用方案只读，请先「复制为新方案」'
  if (mappingStatus.value !== 'DRAFT') return '已发布版本只读，请先创建草稿'
  if (!rowsLoaded.value) return '映射尚未成功加载，禁止保存（避免覆盖服务端已配置内容）'
  return ''
})

/** 发布前必须：有草稿、无 ERROR、草稿已保存 */
const canPublish = computed(() =>
  isEditable.value && hasDraft.value && !dirty.value && (validateResult.value?.errorCount || 0) === 0,
)

const publishDisabledReason = computed(() => {
  if (!isEditable.value) return '平台通用方案只读，请先「复制为新方案」'
  if (!hasDraft.value) return '还没有草稿，请先「创建草稿」并编辑'
  if (dirty.value) return '草稿有未保存的修改，请先「保存草稿」'
  if ((validateResult.value?.errorCount || 0) > 0) return '校验存在 ERROR，修复后才能发布'
  return ''
})

/** 提交给后端的行：只保留接口约定的字段，并重排序号 */
function buildPayload(): any[] {
  const sortByScope = new Map<MappingScope, number>()
  return rows.value.map((r) => {
    const scope = (r.scope || 'HEADER') as MappingScope
    const next = (sortByScope.get(scope) || 0) + 1
    sortByScope.set(scope, next)
    return {
      id: typeof r.id === 'number' ? r.id : undefined,
      billType: billType.value,
      scope,
      sourceField: r.sourceField || '',
      sourceLabel: r.sourceLabel || '',
      targetField: r.targetField || '',
      targetLabel: r.targetLabel || '',
      transformType: r.transformType || 'direct',
      transformConfig: r.transformConfig ?? null,
      valueMapCode: r.valueMapCode || '',
      defaultValue: r.defaultValue ?? '',
      required: !!r.required,
      sortOrder: next,
      status: r.status ?? 1,
    }
  })
}

async function onSaveDraft() {
  const p = selectedProfile.value
  if (!p || !canSave.value) return
  // 提交前本地体检：空关键字段直接拦下（省一次往返，也避免发出无效行）
  const invalid = rows.value
    .map((r, i) => ({ r, i }))
    .filter(({ r }) => !String(r.sourceField || '').trim() || !String(r.targetField || '').trim())
  if (invalid.length) {
    message.warning(`有 ${invalid.length} 行缺少「源字段」或「目标字段」（第 ${invalid.slice(0, 3).map(x => x.i + 1).join('、')} 行…），请补齐后再保存`)
    return
  }
  saveBusy.value = true
  try {
    const res = await syncMappingRowApi.batchSave(p.id, billType.value, buildPayload() as MappingRow[])
    if (Array.isArray(res) && res.length) {
      rows.value = res.map(r => normalizeRow(r as MappingRow, billType.value))
    }
    dirty.value = false
    validateResult.value = null
    message.success('草稿已保存（尚未发布，线上仍按已发布版本执行）')
    await refreshDraftCount()
    await loadRows()
  } catch (e: any) {
    toastError(e, '保存草稿失败')
  } finally {
    saveBusy.value = false
  }
}

async function onCreateOrResetDraft() {
  const p = selectedProfile.value
  if (!p || !isEditable.value) return
  const doIt = async () => {
    draftBusy.value = true
    try {
      await syncMappingProfileApi.createDraft(p.id)
      message.success('草稿已就绪，可开始编辑')
      mappingStatus.value = 'DRAFT'
      await loadProfiles()
      await refreshDraftCount()
      await loadRows()
    } catch (e: any) {
      toastError(e, '创建草稿失败')
    } finally {
      draftBusy.value = false
    }
  }
  if (hasDraft.value || dirty.value) {
    Modal.confirm({
      title: '重置草稿',
      content: '当前已有草稿：继续会**丢弃现有草稿**，重新以已发布版本（v'
        + `${p.currentVersion ?? '-'}）为基准生成草稿。确定继续？`,
      okText: '确认重置',
      okType: 'danger',
      cancelText: '取消',
      onOk: doIt,
    })
    return
  }
  await doIt()
}

async function onPublish() {
  const p = selectedProfile.value
  if (!p || !canPublish.value) return
  // 发布前自动跑一次校验：ERROR 时直接阻断（用户口径：ERROR 不允许发布）
  validateBusy.value = true
  try {
    const res = await syncMappingRowApi.validate(p.id, billType.value)
    const normalized = normalizeValidate(res)
    validateResult.value = normalized
    if ((normalized.errorCount || 0) > 0) {
      message.error(`校验发现 ${normalized.errorCount} 个错误，已阻止发布`)
      return
    }
  } catch (e: any) {
    toastError(e, '发布前校验失败，已取消发布')
    return
  } finally {
    validateBusy.value = false
  }

  // 发布备注：用受控输入框（不用 window.prompt —— 它阻塞渲染、样式也不统一）
  const remarkText = { value: '' }
  const remark = await new Promise<string | undefined>((resolve) => {
    Modal.confirm({
      title: '发布映射方案',
      width: 520,
      content: () =>
        h('div', [
          h(
            'p',
            { style: 'margin-bottom:8px;color:var(--text-2)' },
            `将把草稿发布为 v${Number(p.currentVersion ?? 0) + 1}，发布后所有引用该方案的同步立即生效。`,
          ),
          h(Input, {
            value: remarkText.value,
            'onUpdate:value': (v: any) => {
              remarkText.value = v
            },
            placeholder: '发布备注（可选，如「补齐 604 供应商字段」）',
            maxlength: 200,
          }),
        ]),
      okText: '确认发布',
      cancelText: '取消',
      onOk: () => resolve(remarkText.value || undefined),
      onCancel: () => resolve(undefined),
    })
  })
  if (remark === undefined) return

  publishBusy.value = true
  try {
    await syncMappingProfileApi.publish(p.id, remark)
    message.success('已发布：新的映射版本已生效')
    validateResult.value = null
    await loadProfiles()
    await refreshDraftCount()
    await loadRows()
  } catch (e: any) {
    toastError(e, '发布失败')
  } finally {
    publishBusy.value = false
  }
}

async function onRollback(version: number) {
  const p = selectedProfile.value
  if (!p) return
  rollbackBusy.value = true
  try {
    await syncMappingProfileApi.rollback(p.id, version)
    message.success(`已回滚到 v${version} 并重新发布`)
    revisionOpen.value = false
    await loadProfiles()
    await refreshDraftCount()
    await loadRows()
  } catch (e: any) {
    toastError(e, '回滚失败')
  } finally {
    rollbackBusy.value = false
  }
}

// ══════════════════════ 新建 / 复制方案 ══════════════════════

const profileModalOpen = ref(false)
const profileSaving = ref(false)
const profileForm = ref({
  profileCode: '',
  profileName: '',
  description: '',
  fromProfileId: null as number | string | null,
  fromLabel: '',
})

function openCreateProfile(from?: MappingProfile) {
  if (!sourceType.value) {
    message.warning('请先选择源平台')
    return
  }
  const stamp = new Date().toISOString().slice(0, 10).replace(/-/g, '')
  profileForm.value = {
    profileCode: from ? `${from.profileCode}_copy_${stamp}` : `tenant_${stamp}`,
    profileName: from ? `${from.profileName || from.profileCode} 副本` : '',
    description: from ? `复制自 ${from.profileName || from.profileCode}` : '',
    fromProfileId: from ? from.id : null,
    fromLabel: from ? `${from.profileName || from.profileCode}（${from.profileCode}）` : '',
  }
  profileModalOpen.value = true
}

async function submitProfileForm() {
  const f = profileForm.value
  const code = String(f.profileCode || '').trim()
  const name = String(f.profileName || '').trim()
  if (!code) {
    message.warning('请填写方案编码')
    return
  }
  if (!/^[A-Za-z0-9_-]+$/.test(code)) {
    message.warning('方案编码只能包含英文、数字、下划线与连字符')
    return
  }
  if (!name) {
    message.warning('请填写方案名称')
    return
  }
  if (profiles.value.some(p => p.profileCode === code)) {
    message.warning(`方案编码「${code}」已存在，请换一个`)
    return
  }
  profileSaving.value = true
  try {
    const created = await syncMappingProfileApi.create({
      sourceType: sourceType.value,
      profileCode: code,
      profileName: name,
      description: String(f.description || '').trim() || undefined,
      fromProfileId: f.fromProfileId ?? undefined,
    })
    message.success(f.fromProfileId ? '已复制为新方案（可直接编辑）' : '方案已创建')
    profileModalOpen.value = false
    await loadProfiles()
    if (created?.id != null) selectedProfileId.value = created.id
    mappingStatus.value = 'DRAFT'
    await refreshDraftCount()
    await loadRows()
  } catch (e: any) {
    toastError(e, '创建方案失败')
  } finally {
    profileSaving.value = false
  }
}

// ══════════════════════ 模板 / 校验 / 导出 / 导入 ══════════════════════

async function onInitTemplate() {
  const p = selectedProfile.value
  if (!p || !canEditRows.value) return
  const goOn = rows.value.length
    ? await new Promise<boolean>((resolve) => {
      Modal.confirm({
        title: '从模板初始化',
        content: '会以平台字段清单重新生成映射行，**覆盖当前草稿的全部行**（已发布版本不受影响）。确定继续？',
        okText: '覆盖草稿',
        okType: 'danger',
        cancelText: '取消',
        onOk: () => resolve(true),
        onCancel: () => resolve(false),
      })
    })
    : true
  if (!goOn) return
  templateBusy.value = true
  try {
    const res = await syncMappingRowApi.initTemplate(p.id, billType.value)
    if (Array.isArray(res)) {
      rows.value = res.map(r => normalizeRow(r as MappingRow, billType.value))
      messagesOk()
    }
    dirty.value = false
    await refreshDraftCount()
    await loadRows()
  } catch (e: any) {
    toastError(e, '从模板初始化失败')
  } finally {
    templateBusy.value = false
  }
}

function messagesOk() {
  message.success('已按模板生成草稿行，请检查后保存')
}

async function onRefreshSchema() {
  if (!sourceType.value || !billType.value) {
    message.warning('请先选择单据类型')
    return
  }
  // 字段目录的「采集」= 把当前映射里实际用到的源字段登记为事实清单。
  // 没有映射行时不调用：后端是「整体替换」语义，空清单会把该类型已有字段清空。
  const fields: SchemaField[] = []
  const seen = new Set<string>()
  for (const row of rows.value) {
    const name = String(row.sourceField || '').trim()
    if (!name || seen.has(name)) continue
    seen.add(name)
    fields.push({
      sourceType: sourceType.value,
      billType: billType.value,
      field: name,
      label: String(row.sourceLabel || name),
      required: !!row.required,
      collected: true,
    })
  }
  if (!fields.length) {
    message.warning('当前单据类型还没有可登记的源字段，请先维护映射')
    return
  }
  fieldLoading.value = true
  try {
    await syncSchemaApi.refresh(sourceType.value, billType.value, fields)
    message.success('已按当前映射刷新源字段目录')
    await loadSchemaFields()
  } catch (e: any) {
    toastError(e, '刷新字段目录失败')
  } finally {
    fieldLoading.value = false
  }
}

/** 校验结果归一化：后端可能只给 valid/错误列表 */
function normalizeValidate(res: any): ValidateResult {
  // 后端 validate 返回的是 MappingIssue[]（裸数组）；兼容 { issues: [...] } 形态，
  // 否则 errors 会被当成 0、发布时绕过校验。
  const issues = Array.isArray(res)
    ? res
    : Array.isArray(res?.issues) ? res.issues : []
  const errorCount = res?.errorCount != null
    ? Number(res.errorCount)
    : issues.filter((i: any) => i.level === 'ERROR').length
  const warnCount = res?.warnCount != null
    ? Number(res.warnCount)
    : issues.filter((i: any) => i.level === 'WARN').length
  return {
    valid: res?.valid ?? errorCount === 0,
    errorCount,
    warnCount,
    issues: issues.map((i: any, idx: number) => ({ ...i, __key: i.__key ?? idx })),
  }
}

async function onValidate() {
  const p = selectedProfile.value
  if (!p || !billType.value) return
  validateBusy.value = true
  try {
    const res = await syncMappingRowApi.validate(p.id, billType.value)
    const normalized = normalizeValidate(res)
    validateResult.value = normalized
    if (normalized.errorCount) message.error(`校验发现 ${normalized.errorCount} 个错误，发布已被禁止`)
    else if (normalized.warnCount) message.warning(`校验通过，但有 ${normalized.warnCount} 个警告`)
    else message.success('校验通过')
  } catch (e: any) {
    validateResult.value = null
    toastError(e, '校验失败')
  } finally {
    validateBusy.value = false
  }
}

/** 导出映射 JSON 到本地文件（走 Blob，不新增依赖） */
async function onExport() {
  const p = selectedProfile.value
  if (!p || !billType.value) return
  try {
    const res: any = await syncMappingRowApi.exportJson(p.id, billType.value)
    const payload = res?.rows ? res : { billType: billType.value, rows: res }
    const blob = new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json;charset=utf-8' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `sync-mapping-${sourceType.value}-${p.profileCode}-${billType.value}.json`
    document.body.appendChild(a)
    a.click()
    document.body.removeChild(a)
    URL.revokeObjectURL(url)
    message.success('已导出')
  } catch (e: any) {
    toastError(e, '导出失败')
  }
}

/** 导入 JSON：可用文件选择，也支持直接粘贴 */
const importOpen = ref(false)
const importText = ref('')
const importBusy = ref(false)

function onImport() {
  if (!canEditRows.value) {
    message.warning('请先创建草稿（已发布版本与平台通用方案不可直接改）')
    return
  }
  importText.value = ''
  importOpen.value = true
}

const importFileRef = ref<HTMLInputElement | null>(null)

function onPickImportFile() {
  importFileRef.value?.click()
}

function onImportFileChange(e: Event) {
  const el = e.target as HTMLInputElement
  const file = el?.files?.[0]
  if (!file) return
  const reader = new FileReader()
  reader.onload = () => {
    importText.value = String(reader.result || '')
    message.success(`已读入文件 ${file.name}`)
  }
  reader.onerror = () => message.error('读取文件失败')
  reader.readAsText(file)
  // 允许重复选择同一个文件
  el.value = ''
}

function fillImportSample() {
  importText.value = JSON.stringify(
    [
      {
        scope: 'HEADER',
        sourceField: 'customer_code',
        sourceLabel: '客户编码',
        targetField: 'partyCode',
        targetLabel: '往来单位编码',
        transformType: 'direct',
      },
      {
        scope: 'HEADER',
        sourceField: 'customer_name',
        sourceLabel: '客户名称',
        targetField: 'partyName',
        targetLabel: '往来单位名称',
        transformType: 'to_str',
        transformConfig: { trim: true },
      },
      {
        scope: 'DETAIL',
        sourceField: 'product_code',
        sourceLabel: '商品编码',
        targetField: 'productCode',
        targetLabel: '商品编码',
        transformType: 'direct',
      },
    ],
    null,
    2,
  )
}

async function submitImport() {
  const p = selectedProfile.value
  if (!p || !billType.value) return
  let parsed: any
  try {
    parsed = JSON.parse(importText.value || '{}')
  } catch (e: any) {
    message.error(`JSON 解析失败：${e?.message || '格式不正确'}`)
    return
  }
  const list = Array.isArray(parsed) ? parsed : (Array.isArray(parsed?.rows) ? parsed.rows : null)
  if (!list) {
    message.error('导入内容需为行数组，或 { billType, rows } 结构')
    return
  }
  importBusy.value = true
  try {
    const normalized = list.map((r: any) => ({
      billType: billType.value,
      scope: (r.scope || 'HEADER') as MappingScope,
      sourceField: String(r.sourceField || ''),
      sourceLabel: r.sourceLabel || '',
      targetField: String(r.targetField || ''),
      targetLabel: r.targetLabel || '',
      transformType: r.transformType || 'direct',
      transformConfig: r.transformConfig ?? null,
      valueMapCode: r.valueMapCode || '',
      defaultValue: r.defaultValue ?? '',
      required: !!r.required,
      sortOrder: r.sortOrder,
      status: r.status ?? 1,
    }))
    const res = await syncMappingRowApi.importRows(p.id, billType.value, normalized as MappingRow[])
    if (Array.isArray(res)) {
      rows.value = res.map(r => normalizeRow(r as MappingRow, billType.value))
    }
    importOpen.value = false
    dirty.value = false
    message.success(`已导入 ${normalized.length} 行到草稿`)
    await refreshDraftCount()
    await loadRows()
  } catch (e: any) {
    toastError(e, '导入失败')
  } finally {
    importBusy.value = false
  }
}

// ══════════════════════ 版本列表 ══════════════════════

const revisionOpen = ref(false)
const revisionLoading = ref(false)
const revisions = ref<MappingRevision[]>([])

async function openRevisionDrawer() {
  const p = selectedProfile.value
  if (!p) return
  revisionOpen.value = true
  revisionLoading.value = true
  try {
    const res = await syncMappingProfileApi.revisions(p.id)
    revisions.value = Array.isArray(res) ? res : []
  } catch (e: any) {
    revisions.value = []
    toastError(e, '加载版本列表失败')
  } finally {
    revisionLoading.value = false
  }
}

// ══════════════════════ 影响分析 ══════════════════════

const impactField = ref<string | undefined>(undefined)
const impactFieldManual = ref('')
const impactBusy = ref(false)
const impactResult = ref<ImpactResult | null>(null)

const impactColumns = [
  { title: '单据类型', key: 'billType', dataIndex: 'billType', width: 180 },
  { title: '方案', key: 'profileName', dataIndex: 'profileName', width: 180 },
  { title: '分层', key: 'scope', width: 80, align: 'center' as const },
  { title: '行数', key: 'rowCount', width: 80, align: 'center' as const },
]

async function runImpact() {
  const field = (impactFieldManual.value || impactField.value || '').trim()
  if (!field) {
    message.warning('请选择或输入目标字段')
    return
  }
  impactBusy.value = true
  try {
    const res = await syncImpactApi.query({ sourceType: sourceType.value, targetField: field })
    const items = Array.isArray(res?.items) ? res.items : []
    impactResult.value = {
      targetField: res?.targetField || field,
      total: res?.total ?? items.length,
      items: items.map((it, idx) => ({ ...it, __k: idx })),
    }
  } catch (e: any) {
    impactResult.value = null
    toastError(e, '影响分析查询失败')
  } finally {
    impactBusy.value = false
  }
}

async function onValueMapsChanged() {
  await loadValueMaps()
}

// ══════════════════════ 初始化 ══════════════════════

/**
 * 单据类型：v2 接口不提供 per-platform 的 billType 清单接口，
 * 这里优先用「映射行里出现过的 billType」；若一条都没有，则由用户在上方手工选择/输入。
 * 父页面传入的平台清单只用于源平台下拉。
 */
/** 从方案已有映射行发现单据类型（注册表不全/为空时兜底） */
async function discoverBillTypes() {
  const p = selectedProfile.value
  if (!p) {
    discoveredBillTypes.value = []
    return
  }
  try {
    const [published, draft] = await Promise.all([
      syncMappingRowApi.list(p.id, { mappingStatus: 'PUBLISHED' }),
      syncMappingRowApi.list(p.id, { mappingStatus: 'DRAFT' }),
    ])
    const codes: string[] = []
    for (const r of [...(Array.isArray(published) ? published : []),
                     ...(Array.isArray(draft) ? draft : [])]) {
      const code = String((r as any)?.billType ?? '').trim()
      if (code && !codes.includes(code)) codes.push(code)
    }
    discoveredBillTypes.value = codes
  } catch {
    discoveredBillTypes.value = []
  }
}

/**
 * 默认选中一个单据类型，避免用户一进页面看到空白表格。
 *
 * 优先级：上次用过的（同平台） → 方案里已有映射行的类型 → 注册表第一个。
 * 下拉仍保留，用户随时可切；这里只负责“进来就有内容”。
 */
function ensureBillTypeSelection(): boolean {
  const opts = billTypeOptions.value
  if (!opts.length) return false
  const key = `sync_mapping_billtype_${sourceType.value}`
  const stored = localStorage.getItem(key)
  if (stored && opts.some(o => String(o.value) === stored)) {
    billType.value = stored
    return true
  }
  if (billType.value && opts.some(o => String(o.value) === billType.value)) {
    return true
  }
  const pick = discoveredBillTypes.value[0] || String(opts[0].value)
  billType.value = pick
  return true
}

watch(billType, (v) => {
  if (sourceType.value && v) {
    localStorage.setItem(`sync_mapping_billtype_${sourceType.value}`, String(v))
  }
})

watch(selectedProfileId, (v) => {
  if (sourceType.value && v != null) {
    localStorage.setItem(`sync_mapping_profile_${sourceType.value}`, String(v))
  }
})

async function bootstrap() {
  await loadProfiles()
  await discoverBillTypes()
  ensureBillTypeSelection()
  await Promise.all([loadSchemaFields(), loadValueMaps()])
  if (selectedProfile.value) {
    await refreshDraftCount()
    // 首次进入：有草稿看草稿，没有草稿直接看已发布（生产默认没有草稿）。
    applyDefaultView()
    await loadRows()
  }
}

watch(
  () => props.initialSourceType,
  async (v) => {
    if (v && v !== sourceType.value) {
      sourceType.value = v
      selectedProfileId.value = null
      billType.value = ''
      discoveredBillTypes.value = []
      rows.value = []
      await bootstrap()
    }
  },
)

watch(
  () => props.platforms,
  (list) => {
    if (!sourceType.value && list?.length) {
      sourceType.value = list[0].sourceType
      bootstrap()
    }
  },
  { immediate: true },
)

// 首次进入加载
bootstrap()

defineExpose({ refresh: reloadAll })
</script>

<style scoped>
.smp-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--border-subtle);
  margin-bottom: 12px;
}
.smp-field {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.smp-field-label {
  font-size: 13px;
  font-weight: 500;
  color: var(--text-2);
  white-space: nowrap;
}
.smp-version {
  font-size: 12px;
  color: var(--text-2);
}
.smp-muted {
  font-size: 12px;
  color: var(--text-3);
}
.smp-alert {
  margin-bottom: 12px;
}
.smp-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  padding: 8px 0 12px;
}
.smp-toolbar-left {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.smp-billcode {
  font-family: Consolas, Menlo, monospace;
}
.smp-table-wrap {
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  overflow: hidden;
}
.smp-addbar {
  padding: 12px 0 4px;
}
.smp-rev-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.smp-rev-body {
  display: flex;
  flex-direction: column;
  gap: 2px;
  margin: 4px 0 8px;
  font-size: 12px;
  color: var(--text-2);
}
.smp-group-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--text-2);
  white-space: nowrap;
}
.smp-json-input :deep(textarea) {
  font-family: Consolas, Menlo, monospace;
  font-size: 12px;
}
/* 分组行：表头 / 明细的分隔条，视觉上必须一眼看出是分组而不是数据 */
:deep(.smp-group-row) {
  background: var(--surface-sunken) !important;
  font-weight: 600;
}
</style>
