<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <template #header>
        <div class="page-header">
          <div class="page-header-left">
            <a-breadcrumb>
              <a-breadcrumb-item>
                <router-link to="/">
                  首页
                </router-link>
              </a-breadcrumb-item>
              <a-breadcrumb-item>设置</a-breadcrumb-item>
              <a-breadcrumb-item>外链同步</a-breadcrumb-item>
            </a-breadcrumb>
            <h2 class="page-title">
              外链同步
            </h2>
            <p class="page-desc">
              配置外部系统连接，管理字段映射规则
            </p>
          </div>
          <div class="page-header-right">
            <a-button
              size="small"
              :loading="refreshLoading"
              @click="handleRefresh"
            >
              <template #icon>
                <ReloadOutlined />
              </template>
              刷新
            </a-button>
            <!--
              外链同步的**服务级**启停（用户口径 2026-10-15）：
              「租户点击启动同步就启动外链同步，点击停止同步就结束外链同步功能」。
              停止只停"服务"，**同步配置与同步历史全部保留** —— 下次启动接着用。
            -->
            <a-divider type="vertical" />
            <a-tag :color="syncServiceRunning ? 'green' : 'default'">
              {{ syncServiceRunning ? '外链同步：运行中' : '外链同步：已停止' }}
            </a-tag>
            <!-- 正在跑的异步任务：一轮是否结束以引擎 job.status 为准（见 watchSyncJob） -->
            <a-tag v-if="syncJobText" color="processing" style="margin-left: 8px">
              {{ syncJobText }}
            </a-tag>
            <a-button
              v-if="!syncServiceRunning"
              size="small"
              type="primary"
              ghost
              :loading="engineBusy"
              @click="startEngine"
            >
              启动同步
            </a-button>
            <!--
              有空闲/忙两种停止路径：
                · 没有同步作业 → 直接停止，不弹确认（用户明确要求）；
                · 有同步作业在跑 → 弹确认，避免误中断正在落库的同步。
            -->
            <a-popconfirm
              v-else-if="engineHasActiveJob"
              title="当前有同步正在执行，停止会中断它（已落库的数据不会丢）；同步配置与同步历史都会保留。确定停止？"
              ok-text="停止"
              cancel-text="取消"
              @confirm="stopEngine"
            >
              <a-button
                size="small"
                danger
                :loading="engineBusy"
              >
                停止同步
              </a-button>
            </a-popconfirm>
            <a-button
              v-else
              size="small"
              danger
              :loading="engineBusy"
              @click="requestStop"
            >
              停止同步
            </a-button>
            <!--
              速率**动态可调**（用户口径 2026-10-15：「可以动态么！」）：
              速率是看对方脸色调的 —— 嫌久就快一点、对方吃力就慢一点，
              而这条反馈只能来自跑的过程中。改完**立即生效**，不中断正在跑的同步。

              ⚠️ 位置刻意放在启停按钮**之后**：它们是 v-if/v-else 成对的，
              中间插任何东西都会把配对打断（v-else 找不到相邻的 v-if，编译直接报错）。
            -->
            <span style="margin-left: 8px; color: var(--text-3)">速率</span>
            <a-input-number
              v-model:value="syncRps"
              :min="0.5"
              :max="50"
              :step="1"
              size="small"
              style="width: 76px"
            />
            <a-button
              size="small"
              :loading="rateBusy"
              @click="applyRate"
            >
              应用
            </a-button>
            <!--
              「核对总数」：爬虫核实完整性的基本功（用户口径 2026-10-15）。
              三个独立来源互相对账（源全量总数 / 按年切片累加 / 本地行数），
              分片累加一旦大于全量总数，就说明"全量总数"本身不可信、我们在漏抓。
              手动触发 —— 它逐类型×逐年打源系统，比一次同步还多请求。
            -->
            <a-button
              size="small"
              :loading="verifyBusy"
              @click="verifyCountsToolbar()"
            >
              核对总数
            </a-button>
            <!--
              「清空同步数据」：**开发阶段专用**。把当前租户从外链同步进来的数据一次性清干净
              （业务表 + 基础资料 + 同步台账 + 已下载的图片），让下一轮重跑是"从零开始"，
              而不是在上一轮的脏数据上叠加 —— 「更新」只能改它覆盖得到的列，
              错的编码、挂错的分类、多余的记录都会留下。

              用户口径（2026-10-15）：「点击以后就可以把当前租户同步的数据一次清库，
              不影响别的租户的数据，当然这个按钮后期可以隐藏」。
              按租户隔离是后端强制的（不传 tenantIds 直接拒），前端永远带当前租户。
              两段式：先预览每表多少行、多少张图，确认后才真删。
            -->
            <a-button
              size="small"
              danger
              :loading="purgeBusy"
              :disabled="!selectedConfig"
              @click="purgeAll()"
            >
              清空同步数据
            </a-button>
            <!--
              「暂停/继续」：**页边界平滑停车**（当前页跑完才停，批次标 paused、断点保留）。
              用途是"重启前把车停稳"——重启应用加载新代码不会留下假的"执行中"，
              也不用重拉已拉过的部分；继续后从断点续传。
            -->
            <a-button
              v-if="!syncPaused"
              size="small"
              :loading="pauseBusy"
              @click="togglePause(true)"
            >
              暂停同步
            </a-button>
            <a-button
              v-else
              size="small"
              type="primary"
              ghost
              :loading="pauseBusy"
              @click="togglePause(false)"
            >
              继续同步
            </a-button>
          </div>
        </div>
      </template>

      <!-- 主Tab切换 -->
      <PageTabs
        v-model:active-key="mainTab"
        :tabs="PAGE_TABS"
        class="main-tabs"
      >
        <template #tab="{ tab }">
          <template v-if="tab.key === 'deadletter'">
            <span>异常单据</span>
            <a-badge
              v-if="deadLetterUnresolvedCount > 0"
              :count="deadLetterUnresolvedCount"
              :number-style="{ backgroundColor: '#d93a3f' }"
              class="dead-letter-tab-badge"
            />
          </template>
          <template v-else>
            {{ tab.label }}
          </template>
        </template>
        <a-tab-pane
          key="config"
          tab="同步配置"
        >
          <div class="master-detail-layout">
            <!-- 左侧平台列表 -->
            <div class="sidebar">
              <div class="sidebar-header">
                <span class="sidebar-title">可同步平台</span>
                <a-button aria-label="新增"
                  type="primary"
                  size="small"
                  @click="showCreateConfig"
                >
                  <template #icon>
                    <PlusOutlined />
                  </template>
                </a-button>
              </div>
              <!--
                **平台构建的可同步平台**（真源 = 同步引擎的适配器注册表，见 getSupportedSources）：
                先让租户看得见"有哪些外部平台的数据能同步"，再从中点选、配置自己的账号与口令。
                未配置的点一下直接进配置抽屉并预选该平台；已配置的点一下看它的详情。
              -->
              <div style="padding: 6px 12px 2px">
                <a-tag
                  v-for="s in sourceDetails"
                  :key="s.systemCode"
                  :color="isPlatformConfigured(s.systemCode) ? 'blue' : 'default'"
                  style="cursor: pointer; margin: 0 4px 6px 0"
                  @click="onPickPlatform(s)"
                >
                  {{ s.systemName || s.systemCode }}
                  <template v-if="!isPlatformConfigured(s.systemCode)">
                    （未配置）
                  </template>
                </a-tag>
                <a-empty
                  v-if="sourceDetails.length === 0"
                  description="暂无可同步平台"
                />
              </div>

              <div class="sidebar-header">
                <span class="sidebar-title">已配置平台</span>
              </div>
              <a-menu
                v-model:selected-keys="selectedConfigKeys"
                mode="inline"
                @click="onConfigMenuClick"
              >
                <a-menu-item
                  v-for="cfg in configs"
                  :key="cfg.id"
                >
                  <div class="menu-item-content">
                    <CloudOutlined />
                    <span class="menu-item-text">{{ cfg.displayName || getSystemName(cfg.sourceType) }}</span>
                    <!-- 阶段是这条配置最要紧的属性（决定哪边数据算准），列表里直接带出来 -->
                    <a-tag
                      :color="phaseColor(cfg.phase)"
                      size="small"
                    >
                      {{ phaseLabel(cfg.phase) }}
                    </a-tag>
                    <a-badge :status="cfg.status === 1 ? 'success' : 'default'" />
                  </div>
                </a-menu-item>
              </a-menu>
              <a-empty
                v-if="configs.length === 0"
                description="暂无配置"
              />
            </div>

            <!-- 右侧配置详情 -->
            <div class="detail-panel">
              <a-empty
                v-if="!selectedConfig"
                description="请在左侧选择一个平台"
              />
              <div
                v-else
                class="config-detail"
              >
                <div class="detail-header">
                  <h3>{{ selectedConfig.displayName || getSystemName(selectedConfig.sourceType) }}</h3>
                  <a-space>
                    <a-button
                      size="small"
                      @click="editConfig(selectedConfig)"
                    >
                      <template #icon>
                        <EditOutlined />
                      </template>
                      编辑
                    </a-button>
                    <a-button
                      size="small"
                      @click="testConnection(selectedConfig.id)"
                    >
                      <template #icon>
                        <ApiOutlined />
                      </template>
                      测试连接
                    </a-button>
                    <a-button
                      size="small"
                      type="primary"
                      :loading="syncingId === selectedConfig.id"
                      :disabled="selectedConfig.status !== 1 || !hasCredentials(selectedConfig) || engineHasActiveJob"
                      :title="engineHasActiveJob
                        ? '引擎正在执行其它同步作业，请等待当前作业完成'
                        : (hasCredentials(selectedConfig) ? '' : '尚未配置同步账号与口令，填好之后才能同步')"
                      @click="syncNow(selectedConfig)"
                    >
                      <template #icon>
                        <SyncOutlined />
                      </template>
                      立即同步
                    </a-button>
                    <!--
                      页面级「更新全部」：所有已启用单据类型逐类**补本地遗漏 + 增量拉新**，
                      最后跑基础资料增量。不是全量重拉 —— 全量只能点同步历史里的「重跑」。
                      用户口径（2026-10-18）：「页面级加个更新按钮，用户手动执行一次全量更新」。
                    -->
                    <a-button
                      size="small"
                      :loading="updateAllBusy"
                      :disabled="selectedConfig.status !== 1 || engineHasActiveJob"
                      :title="engineHasActiveJob
                        ? '引擎正在执行其它同步作业，请等待当前作业完成'
                        : '更新所有已启用单据类型：补本地遗漏 + 增量拉新；不重灌历史（全量请用「重跑」）'"
                      @click="updateAll(selectedConfig)"
                    >
                      <template #icon>
                        <ReloadOutlined />
                      </template>
                      更新全部
                    </a-button>
                    <!-- 服务级启停在上方工具条（外链同步按需使用，用完即停） -->
                    <a-popconfirm
                      :title="selectedConfig.status === 1
                        ? '停用后将不再定时同步（迁移完成后可用）。确定停用？'
                        : '启用后将按配置的 Cron 定时同步。确定启用？'"
                      @confirm="toggleStatus(selectedConfig)"
                    >
                      <a-button
                        size="small"
                        :danger="selectedConfig.status === 1"
                      >
                        <template #icon>
                          <PauseCircleOutlined v-if="selectedConfig.status === 1" />
                          <PlayCircleOutlined v-else />
                        </template>
                        {{ selectedConfig.status === 1 ? '停用同步' : '启用同步' }}
                      </a-button>
                    </a-popconfirm>
                    <a-popconfirm
                      title="确定删除此配置？"
                      @confirm="deleteConfig(selectedConfig.id)"
                    >
                      <a-button
                        size="small"
                        danger
                      >
                        <template #icon>
                          <DeleteOutlined />
                        </template>
                        删除
                      </a-button>
                    </a-popconfirm>
                  </a-space>
                </div>
                <a-descriptions
                  :column="2"
                  bordered
                  size="small"
                >
                  <a-descriptions-item label="系统类型">
                    {{ selectedConfig.sourceType }}
                  </a-descriptions-item>
                  <a-descriptions-item label="状态">
                    <a-tag :color="selectedConfig.status === 1 ? 'green' : 'default'">
                      {{ selectedConfig.status === 1 ? '已启用' : '已禁用' }}
                    </a-tag>
                  </a-descriptions-item>
                  <a-descriptions-item label="登录账号">
                    {{ selectedConfig.sourceUsername }}
                  </a-descriptions-item>
                  <a-descriptions-item label="API地址">
                    {{ selectedConfig.baseUrl }}
                  </a-descriptions-item>
                  <a-descriptions-item label="同步方向">
                    <a-tag :color="directionColor(selectedConfig.syncDirection)">
                      {{ directionLabel(selectedConfig.syncDirection) }}
                    </a-tag>
                  </a-descriptions-item>
                  <a-descriptions-item label="同步方式">
                    <a-tag :color="selectedConfig.syncMode === 'incremental' ? 'blue' : 'orange'">
                      {{ selectedConfig.syncMode === 'incremental' ? '增量同步' : '全量同步' }}
                    </a-tag>
                  </a-descriptions-item>
                  <a-descriptions-item label="切换阶段">
                    <a-tag :color="phaseColor(selectedConfig.phase)">
                      {{ phaseLabel(selectedConfig.phase) }}
                    </a-tag>
                  </a-descriptions-item>
                  <a-descriptions-item label="同步频率">
                    {{ selectedConfig.syncCron || '未设置' }}
                  </a-descriptions-item>
                  <a-descriptions-item label="心跳间隔">
                    {{ selectedConfig.heartbeatInterval ? selectedConfig.heartbeatInterval + '秒' : '未设置' }}
                  </a-descriptions-item>
                  <a-descriptions-item label="验证同步">
                    <a-tag
                      v-if="selectedConfig.verifyLimit > 0"
                      color="gold"
                    >
                      每类 {{ selectedConfig.verifyLimit }} 条
                    </a-tag>
                    <span v-else>不限（正式同步）</span>
                  </a-descriptions-item>
                  <a-descriptions-item
                    label="同步单据"
                    :span="2"
                  >
                    {{ formatBillTypes(selectedConfig.billTypes, selectedConfig.sourceType) }}
                  </a-descriptions-item>
                  <a-descriptions-item
                    label="最后同步"
                    :span="2"
                  >
                    {{ selectedConfig.lastSyncTime || '从未同步' }}
                  </a-descriptions-item>
                  <a-descriptions-item
                    label="备注"
                    :span="2"
                  >
                    {{ selectedConfig.remark || '无' }}
                  </a-descriptions-item>
                </a-descriptions>
              </div>
            </div>
          </div>
        </a-tab-pane>

        <a-tab-pane
          key="mapping"
          tab="字段映射"
        >
          <div class="master-detail-layout">
            <!-- 左侧平台列表 -->
            <div class="sidebar">
              <div class="sidebar-header">
                <span class="sidebar-title">可同步平台</span>
              </div>
              <!--
                字段映射是**同步平台级、全租户通用**的（存在 sync_field_mapping 的 config_id=0 那条），
                所以左栏按**平台**去重展示、不带租户名。原先用的是租户的配置列表：
                标题写着"已配置平台"、名字还带租户后缀（如「来肯云商（皇朝酒店用品商行）」），
                既与"通用"的口径不符，也等于每个租户各看到自己那一份。
              -->
              <a-menu
                v-model:selected-keys="selectedMappingConfigKeys"
                mode="inline"
                @click="onMappingConfigMenuClick"
              >
                <a-menu-item
                  v-for="p in mappingPlatforms"
                  :key="p.sourceType"
                >
                  <div class="menu-item-content">
                    <CloudOutlined />
                    <span class="menu-item-text">{{ p.systemName }}</span>
                  </div>
                </a-menu-item>
              </a-menu>
              <a-empty
                v-if="mappingPlatforms.length === 0"
                description="暂无可同步平台"
              />
            </div>

            <!-- 右侧字段映射 -->
            <div class="detail-panel">
              <a-empty
                v-if="!selectedMappingConfig"
                description="请在左侧选择一个平台"
              />
              <div
                v-else
                class="mapping-detail"
              >
                <!-- 数据集合分类选择 -->
                <div class="domain-selector">
                  <span class="domain-label">数据集合：</span>
                  <a-radio-group
                    v-model:value="selectedDomain"
                    button-style="solid"
                    size="small"
                    @change="onDomainChange"
                  >
                    <a-radio-button
                      v-for="d in domainCategories"
                      :key="d.key"
                      :value="d.key"
                    >
                      {{ d.label }}
                    </a-radio-button>
                  </a-radio-group>
                </div>

                <!-- 单据类型子Tab -->
                <a-tabs
                  v-if="filteredBillTypes.length > 0"
                  v-model:active-key="selectedBillType"
                  size="small"
                  @change="loadFieldMappings"
                >
                  <a-tab-pane
                    v-for="bt in filteredBillTypes"
                    :key="bt"
                    :tab="getBillTypeLabel(bt)"
                  />
                </a-tabs>
                <a-empty
                  v-else
                  description="该平台未配置此数据集合的单据类型"
                  style="padding: 40px 0;"
                >
                  <template #extra>
                    <a-button
                      size="small"
                      @click="editConfig(selectedMappingConfig)"
                    >
                      去配置单据类型
                    </a-button>
                  </template>
                </a-empty>

                <template v-if="filteredBillTypes.length > 0">
                  <!--
                    平台通用映射（profile=default）**租户只读**：一个租户改坏会让所有租户的
                    导入一起出错，所以这里只展示、不给编辑入口，要定制只能「复制为新方案」。
                    平台管理员（system:dataimport:manage）不受此限。
                  -->
                  <a-alert
                    v-if="isGeneralMapping"
                    type="info"
                    show-icon
                    style="margin-bottom:8px"
                    message="平台通用字段映射（只读）"
                    description="这份映射由平台统一维护、所有租户共用，修改会影响全部租户的导入。如需为本租户定制，请点「复制为新方案」，然后到「同步配置」里选用；发现问题请反馈给平台管理员。"
                  />
                  <div class="mapping-toolbar">
                    <a-space>
                      <a-button
                        size="small"
                        :loading="templateLoading"
                        :disabled="isGeneralMapping"
                        @click="initFromTemplate"
                      >
                        <template #icon>
                          <ThunderboltOutlined />
                        </template>
                        从模板初始化
                      </a-button>
                      <a-button
                        size="small"
                        type="primary"
                        :disabled="isGeneralMapping"
                        @click="showCreateMapping"
                      >
                        <template #icon>
                          <PlusOutlined />
                        </template>
                        添加映射
                      </a-button>
                      <a-button
                        size="small"
                        :loading="mappingSaving"
                        :disabled="isGeneralMapping"
                        @click="batchSaveMappings"
                      >
                        <template #icon>
                          <SaveOutlined />
                        </template>
                        保存
                      </a-button>
                      <a-button
                        size="small"
                        @click="copyMappingAsNewProfile"
                      >
                        <template #icon>
                          <CopyOutlined />
                        </template>
                        复制为新方案
                      </a-button>
                    </a-space>
                  </div>

                  <!--
                    表格滚动（2026-09-30 定稿，前面三次都修错过，务必看清）：
                    · 本页**不用 antd 的 `:scroll`** —— 实测它在这个表格上会把表头 `<th>`
                      的宽度算成 0（13 个表头单元格、文字都在 DOM 里，视觉上却是表格上方
                      一大片空白）；而完全去掉 `:scroll` 表头立刻正常，但横竖都滚不动。
                    · 所以改成**外层容器滚动**：`.table-scroll-area` 限高 + overflow:auto，
                      表头正常、滚动也只在表格区域内，不带动整页。
                    另：一个单据类型 110+ 行、每行还带输入框，**必须分页**，否则明显卡。
                  -->
                  <div class="table-scroll-area">
                  <ArVxeTable
                    :columns="mappingColumns"
                    :data-source="mappingRows"
                    :pagination="mappingPagination"
                    size="small"
                    row-key="id"
                    :row-selection="{ selectedRowKeys: selectedMappingRows, onChange: onMappingRowSelect }"
                   :scroll="{ x: 'max-content' }">
                    <template #bodyCell="{ column, record, index }">
                      <template v-if="column.key === 'index'">
                        {{ index + 1 }}
                      </template>
                      <template v-if="column.key === 'localField'">
                        <a-select
                          v-model:value="record.targetField"
                          size="small"
                          style="width: 150px"
                          show-search
                          :filter-option="filterOption"
                          @change="onLocalFieldChange(record)"
                        >
                          <a-select-option
                            v-for="f in localFieldOptions"
                            :key="f.value"
                            :value="f.value"
                          >
                            {{ f.label }} ({{ f.value }})
                          </a-select-option>
                        </a-select>
                      </template>
                      <template v-if="column.key === 'localLabel'">
                        {{ record.targetLabel }}
                      </template>
                      <template v-if="column.key === 'externalField'">
                        <a-select
                          v-model:value="record.sourceField"
                          size="small"
                          style="width: 150px"
                          show-search
                          :filter-option="filterOption"
                          @change="onExternalFieldChange(record)"
                        >
                          <a-select-option
                            v-for="f in externalFieldOptions"
                            :key="f.value"
                            :value="f.value"
                          >
                            {{ f.label }} ({{ f.value }})
                          </a-select-option>
                        </a-select>
                      </template>
                      <template v-if="column.key === 'externalLabel'">
                        {{ record.sourceLabel }}
                      </template>
                      <template v-if="column.key === 'transformType'">
                        <a-select
                          v-model:value="record.transformType"
                          size="small"
                          style="width: 100px"
                        >
                          <a-select-option value="direct">
                            直接映射
                          </a-select-option>
                          <a-select-option value="enum">
                            枚举转换
                          </a-select-option>
                          <a-select-option value="formula">
                            公式
                          </a-select-option>
                          <a-select-option value="default">
                            默认值
                          </a-select-option>
                        </a-select>
                      </template>
                      <template v-if="column.key === 'transformRule'">
                        <a-input
                          v-model:value="record.transformRule"
                          size="small"
                          placeholder="JSON"
                          style="width: 120px"
                        />
                      </template>
                      <template v-if="column.key === 'defaultValue'">
                        <a-input
                          v-model:value="record.defaultValue"
                          size="small"
                          style="width: 80px"
                        />
                      </template>
                      <template v-if="column.key === 'required'">
                        <a-checkbox v-model:checked="record.required" />
                      </template>
                      <template v-if="column.key === 'status'">
                        <a-switch
                          :checked="record.status === 1"
                          size="small"
                          @change="(checked: any) => toggleMappingStatus(record, checked as boolean)"
                        />
                      </template>
                      <template v-if="column.key === 'action'">
                        <a-space>
                          <!-- 「编辑」按钮已移除：本表格各字段均为行内可编辑（下拉/输入框/勾选/开关），
                               原按钮绑定的 editMapping() 函数体是空的、点击无任何反应。 -->
                          <a-popconfirm
                            title="确定删除？"
                            @confirm="deleteMapping(record, index)"
                          >
                            <a-button
                              type="link"
                              danger
                              size="small"
                            >
                              删除
                            </a-button>
                          </a-popconfirm>
                        </a-space>
                      </template>
                    </template>
                  </ArVxeTable>
                  </div>
                </template>
              </div>
            </div>
          </div>
        </a-tab-pane>

        <a-tab-pane
          key="history"
          tab="同步历史"
        >
          <div class="master-detail-layout">
            <!-- 左侧平台列表 -->
            <div class="sidebar">
              <div class="sidebar-header">
                <span class="sidebar-title">已配置平台</span>
              </div>
              <a-menu
                v-model:selected-keys="selectedHistoryConfigKeys"
                mode="inline"
                @click="onHistoryConfigMenuClick"
              >
                <a-menu-item
                  v-for="cfg in configs"
                  :key="cfg.id"
                >
                  <div class="menu-item-content">
                    <CloudOutlined />
                    <span class="menu-item-text">{{ cfg.displayName || getSystemName(cfg.sourceType) }}</span>
                  </div>
                </a-menu-item>
              </a-menu>
              <a-empty
                v-if="configs.length === 0"
                description="暂无配置"
              />
            </div>

            <!-- 右侧同步历史 -->
            <div class="detail-panel">
              <a-empty
                v-if="!selectedHistoryConfig"
                description="请在左侧选择一个平台查看同步历史"
              />
              <div
                v-else
                class="history-detail"
              >
                <div class="detail-header">
                  <h3>{{ selectedHistoryConfig.displayName || getSystemName(selectedHistoryConfig.sourceType) }} — 同步历史</h3>
                  <a-button
                    size="small"
                    :loading="historyLoading"
                    @click="loadSyncHistory"
                  >
                    <template #icon>
                      <ReloadOutlined />
                    </template>
                    刷新
                  </a-button>
                </div>
                <div class="table-scroll-area">
                <ArVxeTable
                  :columns="historyColumns"
                  :data-source="historyRows"
                  :pagination="historyPagination"
                  size="small"
                  row-key="id"
                  :loading="historyLoading"
                 :scroll="{ x: 'max-content' }">
                  <template #bodyCell="{ column, record }">
                    <template v-if="column.key === 'status'">
                      <a-tag :color="historyStatusColor(record.status, record)">
                        {{ historyStatusLabel(record.status, record) }}
                      </a-tag>
                    </template>
                    <template v-if="column.key === 'syncType'">
                      <!-- verify = 验证同步（每类只跑 N 条，见「同步配置 → 验证同步条数」） -->
                      <a-tag :color="record.syncType === 'verify' ? 'gold' : record.syncType === 'full' ? 'blue' : 'cyan'">
                        {{ record.syncType === 'verify' ? '验证' : record.syncType === 'full' ? '全量' : '增量' }}
                      </a-tag>
                    </template>
                    <template v-if="column.key === 'billType'">
                      {{ getBillTypeLabel(record.billType) }}
                    </template>
                    <template v-if="column.key === 'triggerType'">
                      {{ record.triggerType === 'cron' ? '定时' : '手动' }}
                    </template>
                    <template v-if="column.key === 'duration'">
                      {{ record.durationMs ? (record.durationMs / 1000).toFixed(1) + 's' : '-' }}
                    </template>
                    <template v-if="column.key === 'records'">
                      <!-- 执行中：给"已同步 X / 源系统共 Y"的实时进度，而不是干等一个"执行中" -->
                      <span v-if="record.status === 'running'">
                        {{ record.recordsSynced || 0 }}<span style="color: var(--text-3)"> / {{ record.sourceTotal || '?' }}</span>
                        <span v-if="record.pagesFetched" style="color: var(--text-3)">（已 {{ record.pagesFetched }} 页）</span>
                      </span>
                      <!--
                        已跳过 = 跳过之前**核对过总数**（源报告 N 条 vs 已落库 M 条，一致），
                        所以本趟一条都没拉。这里必须说清楚"是没拉，不是拉了 0 条" ——
                        否则下面那行"共 N 条，成功 N"会让人以为这次又跑了一遍。
                      -->
                      <span v-else-if="record.status === 'skipped'">
                        <a-tag color="default">
                          本次未拉取 —— 核对通过（源报告 {{ record.sourceTotal || '?' }} 条、已落库 {{ record.recordsSynced || 0 }} 条）
                        </a-tag>
                      </span>
                      <span v-else>
                        共{{ record.recordsTotal || 0 }}条，
                        成功<span style="color: var(--success-600)">{{ record.recordsSynced || 0 }}</span>，
                        失败<span style="color: var(--danger-500)">{{ record.recordsFailed || 0 }}</span>
                        <!--
                          ⚠️ 这里**刻意不下"已全量"的结论**（2026-10-15 教训）：
                          源系统的 total 是**它自己报的**，不是事实。"源说 N、本地落 N" 只能证明
                          这一趟没丢数据，证明不了"源系统就这些" —— 上过一次当：604 源报 51 条、
                          本地落 51 条，界面显示"已全量"，而实际远不止。
                          ⇒ 只陈述客观量（源报告数 + 拉了多少页），由人来判断。
                        -->
                        <a-tag
                          v-if="record.sourceTotal"
                          :color="fetchPages(record) > 1 ? 'default' : 'orange'"
                          style="margin-left: 6px"
                        >
                          源报告 {{ record.sourceTotal }} 条 · {{ fetchPages(record) }} 页{{ windowSuffix(record) }}
                        </a-tag>
                      </span>
                    </template>
                    <template v-if="column.key === 'errorMessage'">
                      <!--
                        跳过是**正常处置**（核对过、数据一致），不是错误 —— 别用错误色吓人。
                        但核对的说明仍然要看得见，所以照常显示文案，只换颜色。
                      -->
                      <span
                        v-if="record.status === 'skipped' && record.errorMessage"
                        style="color: var(--text-3)"
                      >{{ record.errorMessage }}</span>
                      <a-tooltip
                        v-else-if="record.errorMessage"
                        :title="record.errorMessage"
                      >
                        <span class="error-text">{{ record.errorMessage }}</span>
                      </a-tooltip>
                      <span v-else>-</span>
                    </template>
                    <!--
                      行级操作（用户口径 2026-10-15）：「这种情况当条没有成功，不能点击重启
                      当条同步吗？表格里面应该有重启当条同步和核对总数等操作按钮」。
                      只对**已结束**的行给按钮：正在跑的那条点了也没用（引擎按配置加锁，
                      同一配置并发触发会被直接拒绝）。
                    -->
                    <template v-if="column.key === 'action'">
                      <a-space v-if="record.status !== 'running'">
                        <!-- 基础资料行（bill_type = master:<kind>）走的是另一条通道：
                             `billTypes=<code>` 只认单据类型，拿 master:goods 去触发会被判未知；
                             单项刷新走 `/v1/sync-config/{id}/master?kinds=<kind>`。
                             「立即同步」现在对基础资料是**增量**（最近已成功的项跳过），
                             想强制重拉某一类就点这里。 -->
                        <template v-if="!isMasterHistoryRow(record)">
                          <a-button
                            type="link"
                            size="small"
                            :loading="historyBusyId === record.id"
                            @click="retryHistoryRow(record)"
                          >
                            {{ retryRowLabel(record) }}
                          </a-button>
                          <!-- 「更新」= 先补本地遗漏（status 等），再增量拉新数据；「重跑」才是整类全量重拉 -->
                          <a-button
                            type="link"
                            size="small"
                            :loading="updateBusyId === record.id"
                            title="更新 = 先补本地状态遗漏，再增量拉新数据；不重灌历史"
                            @click="updateBillType(record)"
                          >
                            更新
                          </a-button>
                          <a-button
                            type="link"
                            size="small"
                            :loading="verifyRowId === record.id"
                            @click="verifyHistoryRow(record)"
                          >
                            核对总数
                          </a-button>
                        </template>
                        <a-button
                          v-else
                          type="link"
                          size="small"
                          :loading="historyBusyId === record.id"
                          @click="syncMasterKind(record)"
                        >
                          同步此项
                        </a-button>
                      </a-space>
                      <span
                        v-else
                        style="color: var(--text-3)"
                      >-</span>
                    </template>
                  </template>
                </ArVxeTable>
                </div>
              </div>
            </div>
          </div>
        </a-tab-pane>

        <!--
          异常单据（同步死信）：表 2026-09-30 就建好了（V11.571.0），建表动机原文是
          「原先失败只在日志留一行……无法回答『哪些单据一直没同步成功』」。
          但载体有了之后 Java 侧 0 引用、前端 0 引用 —— 这个 tab 补上「能看见」那另一半。
          它是**跨平台**的（左树选平台只对『同步历史』有意义），故单据类型名按行所属平台解析。
        -->
        <a-tab-pane key="deadletter">
          <div class="dead-letter-panel">
            <div class="detail-header">
              <div>
                <h3>异常单据</h3>
                <p class="panel-desc">
                  同步失败、需要人工处理的单据。由同步引擎写入，按「租户+平台+单据类型+单号」去重
                  —— 同一条失败只累加次数，不会刷屏。
                </p>
              </div>
              <a-space>
                <a-select
                  v-model:value="deadLetterStatusFilter"
                  :options="deadLetterStatusOptions"
                  style="width: 140px"
                />
                <a-button
                  size="small"
                  :loading="deadLetterLoading"
                  @click="loadDeadLetters"
                >
                  <template #icon>
                    <ReloadOutlined />
                  </template>
                  刷新
                </a-button>
              </a-space>
            </div>

            <a-alert
              class="dead-letter-tip"
              type="info"
              show-icon
              message="「重投」= 把这条失败重新入队，并立即把该平台的增量同步投递给同步引擎。引擎是异步执行数据的搬运，这里只能说「已投递」—— 结果稍后点「刷新」看。"
            />

            <div class="table-scroll-area">
              <ArVxeTable
                :columns="deadLetterColumns"
                :data-source="filteredDeadLetterRows"
                :pagination="deadLetterPagination"
                :scroll="{ x: 1320 }"
                size="small"
                row-key="id"
                :loading="deadLetterLoading"
              >
                <template #bodyCell="{ column, record }">
                  <template v-if="column.key === 'status'">
                    <a-tag :color="deadLetterStatusColor(record.status)">
                      {{ deadLetterStatusLabel(record.status) }}
                    </a-tag>
                  </template>
                  <template v-if="column.key === 'configName'">
                    {{ configDisplayName(record.configId) }}
                  </template>
                  <template v-if="column.key === 'billType'">
                    {{ deadLetterBillTypeLabel(record) }}
                  </template>
                  <template v-if="column.key === 'billId'">
                    {{ record.billId || '-' }}
                  </template>
                  <template v-if="column.key === 'attempts'">
                    {{ record.attempts }} / {{ DEAD_LETTER_MAX_ATTEMPTS }}
                  </template>
                  <template v-if="column.key === 'lastAttemptAt'">
                    {{ fmtDeadLetterTime(record.lastAttemptAt || record.createdAt) }}
                  </template>
                  <template v-if="column.key === 'nextRetryAt'">
                    <span v-if="record.status === 'resolved'">-</span>
                    <span v-else-if="!record.nextRetryAt">可立即重投</span>
                    <span v-else>{{ fmtDeadLetterTime(record.nextRetryAt) }}</span>
                  </template>
                  <template v-if="column.key === 'errorMessage'">
                    <a-tooltip
                      v-if="record.errorMessage"
                      :title="record.errorMessage"
                    >
                      <span class="error-text">{{ record.errorMessage }}</span>
                    </a-tooltip>
                    <span v-else>-</span>
                  </template>
                  <template v-if="column.key === 'action'">
                    <a-space :size="4">
                      <a-button
                        type="link"
                        size="small"
                        @click="showDeadLetterDetail(record)"
                      >
                        详情
                      </a-button>
                      <a-button
                        type="link"
                        size="small"
                        :disabled="record.status === 'resolved'"
                        :loading="retryingDeadLetterId === record.id"
                        @click="retryDeadLetter(record)"
                      >
                        重投
                      </a-button>
                    </a-space>
                  </template>
                </template>
              </ArVxeTable>
            </div>
          </div>
        </a-tab-pane>
      </PageTabs>

      <!-- 新建/编辑配置抽屉 -->
      <a-drawer
        :open="configDrawerVisible"
        :title="editingConfigId ? '编辑同步配置' : '新建同步配置'"
        width="600px"
        @close="closeConfigDrawer"
      >
        <a-form
          ref="configFormRef"
          :model="configForm"
          :rules="configFormRules"
          layout="vertical"
        >
          <a-form-item
            label="导入系统"
            name="sourceType"
            required
          >
            <a-select
              v-model:value="configForm.sourceType"
              placeholder="请选择外部系统"
              :options="sourceOptions"
              @change="onSourceChange"
            />
          </a-form-item>
          <a-form-item
            label="显示名称"
            name="displayName"
          >
            <a-input
              v-model:value="configForm.displayName"
              placeholder="自定义显示名称"
            />
          </a-form-item>
          <a-form-item
            label="API 地址"
            name="baseUrl"
          >
            <a-input
              v-model:value="configForm.baseUrl"
              placeholder="选择导入系统后自动预填平台默认地址"
            />
            <div style="font-size: 12px; color: var(--text-3); margin-top: 4px">
              平台已为每个外部系统预置默认地址（系统内置），一般无需修改；特殊部署可在此覆盖。
            </div>
          </a-form-item>
          <a-divider>账号绑定</a-divider>
          <a-form-item
            label="登录账号"
            name="sourceUsername"
            required
          >
            <!--
              ⚠️ autocomplete/name 是**必须的**：这一块（「账号绑定」分隔线 + 登录账号 + 登录密码）
              长得就是个登录表单，浏览器的密码管理器会**自动填充**，把租户在本站的登录账号
              填进来 —— 用户会以为"账号被硬编码预填了"，实际是浏览器干的。
              name 用非登录语义 + autocomplete=off，双管齐下降自动填充。
            -->
            <a-input
              v-model:value="configForm.sourceUsername"
              name="sync-source-username"
              autocomplete="off"
            />
          </a-form-item>
          <a-form-item
            label="登录密码"
            name="sourcePassword"
            :required="!editingConfigId || !editingHasPassword"
          >
            <!--
              autocomplete=new-password 是**必须的**：见上面账号框的说明。
              @input 用于判断"用户是否主动改过密码"（autofill 不触发 input）。
              ⚠️ 编辑态**不要把 `********` 塞进输入框**：那是真实字符，
              点眼睛后会把掩码当密码显示出来（用户实报「显示 *」）。
              已有密码时输入框保持为空，用下方「已配置」标签表达状态；
              留空提交时后端沿用原密码。
            -->
            <a-input-password
              v-model:value="configForm.sourcePassword"
              name="sync-source-password"
              autocomplete="new-password"
              :placeholder="passwordPlaceholder"
              @input="onPasswordInput"
            />
            <div
              v-if="editingConfigId"
              class="password-state"
            >
              <a-tag
                v-if="editingHasPassword"
                color="green"
              >已配置</a-tag>
              <a-tag
                v-else
                color="orange"
              >未配置</a-tag>
              <span class="form-tip">
                {{ editingHasPassword
                  ? '出于安全考虑不回显原密码；留空表示不修改，填写则覆盖'
                  : '该配置还没有密码，请填写同步平台的登录密码' }}
              </span>
            </div>
            <!-- 跑完同步后"收口"：清掉凭据这条配置就谁都跑不动了，配置与同步历史都留着 -->
            <a-button
              v-if="editingConfigId && editingHasPassword"
              danger
              size="small"
              style="margin-top: 8px"
              @click="onClearCredentials"
            >
              清除账号密码
            </a-button>
          </a-form-item>
          <a-form-item label="API地址">
            <!--
              平台地址属于**系统内置适配器**的一部分（对接代码是我们开发并测试通过的通用能力），
              租户不需要配置它 —— 2026-10-03 用户口径：「外链平台的同步代码是系统开发的、
              以后可以复用的、系统测试通过的通用代码，所以不用配置同步平台的网站等」。
              这里只做**只读展示**（值来自引擎注册表的 defaultBaseUrl，选平台时自动带出），
              让租户看得见"连的是哪儿"，但不让它成为一道必填配置题。
              若将来出现"租户自有私有部署、需要改地址"的场景，再把只读去掉即可。
            -->
            <a-input
              v-model:value="configForm.baseUrl"
              readonly
              placeholder="选择导入系统后自动带出"
            />
            <span class="form-hint">系统内置的平台地址，无需修改</span>
          </a-form-item>
          <a-divider>字段映射方案</a-divider>
          <!--
            字段映射是**同步平台级、全租户通用**的（存在 sync_field_mapping 的 config_id=0 那条），
            所以这里**不用选** —— 上面「导入系统」选了哪个平台，同步时就自动用该平台那套映射
            （load_db_mappings(source_type, bill_type)）。但没有这一项时，配置页只看到
            账号/密码/网址，会让人以为"没挂映射、链路是断的"，所以显式展示出来并提供维护入口。
          -->
          <a-form-item label="字段映射方案" name="mappingProfile">
            <a-space direction="vertical" :size="4" style="display:block">
              <a-select v-model:value="configForm.mappingProfile" style="width:100%">
                <a-select-option value="default">
                  default —— {{ currentSourceLabel }} 平台通用映射（推荐，全租户共用一套）
                </a-select-option>
                <a-select-option
                  v-for="p in mappingProfiles.filter(x => x !== 'default')"
                  :key="p"
                  :value="p"
                >
                  {{ p }}
                </a-select-option>
              </a-select>
              <span class="form-tip">
                同步时按「平台 + 单据类型 + 方案」取映射；共 {{ mappedBillTypeCount }} 种单据类型已配置。
                选 default 即用平台通用那套，改一处所有租户生效。
              </span>
              <a-button type="link" size="small" style="padding:0" @click="gotoFieldMapping">
                查看 / 维护字段映射 →
              </a-button>
            </a-space>
          </a-form-item>
          <a-divider>同步设置</a-divider>
          <a-row :gutter="16">
            <a-col :span="12">
              <a-form-item
                label="同步方向"
                name="syncDirection"
              >
                <!-- 固定为单向入站：迁移期本系统只是外部平台的只读消费者，绝不写回 -->
                <a-tag color="green">
                  外部→系统（只读）
                </a-tag>
                <span class="form-tip">同步只读取外部平台数据，不会修改外部平台</span>
              </a-form-item>
            </a-col>
            <a-col :span="12">
              <a-form-item label="同步方式">
                <a-radio-group v-model:value="configForm.syncMode">
                  <a-radio value="incremental">
                    增量
                  </a-radio>
                  <a-radio
                    value="full"
                    :disabled="configForm.autoSyncEnabled === 1"
                  >
                    全量
                  </a-radio>
                </a-radio-group>
                <span
                  v-if="configForm.autoSyncEnabled === 1"
                  class="form-tip"
                >
                  自动同步固定走<b>增量</b>；需要全量重拉请手动点同步历史里的「重跑」
                </span>
              </a-form-item>
            </a-col>
          </a-row>
          <a-form-item label="切换阶段">
            <!--
              阶段回答的是「哪边的数据算准」：阶段一旧系统还在用，单据与基础资料都按旧系统覆盖；
              阶段二两边都在录单，单据继续同步、但库存/资金以本系统为准；阶段三停掉一切同步。
              三个词本身说明不了这件事，所以把含义写进选项文案，让租户选之前就知道后果。
            -->
            <a-select
              v-model:value="configForm.phase"
              style="width: 100%"
            >
              <a-select-option value="external_primary">
                外链为准 —— 阶段一：旧系统仍在使用，单据与基础资料都按旧系统覆盖
              </a-select-option>
              <a-select-option value="dual">
                双系统并行 —— 阶段二：两边都在录单，单据继续同步；库存/资金以本系统为准
              </a-select-option>
              <a-select-option value="internal_only">
                只用本系统 —— 阶段三：停止一切同步，全部切换到本系统
              </a-select-option>
            </a-select>
            <span class="form-tip">阶段决定「哪边的数据算准」，不改同步方向（始终只读外部平台）</span>
          </a-form-item>
          <a-form-item label="自动同步">
            <!--
              这是「能不能无人触发地跑」的唯一开关（见迁移 V11.634.0）。
              默认关；关闭即"显式停止"，此后不会自己重启，要恢复必须在这里重新打开。
            -->
            <a-switch
              :checked="configForm.autoSyncEnabled === 1"
              checked-children="开"
              un-checked-children="关"
              @change="onAutoSyncToggle"
            />
            <span class="form-tip">
              默认<b>关</b>。开启后系统才会按下面的频率<b>自动</b>同步；
              <b>关闭即「显式停止」</b>，此后不会自行重启，要恢复必须在这里重新打开。
            </span>
          </a-form-item>
          <a-form-item label="同步频率(Cron)">
            <a-input
              v-model:value="configForm.syncCron"
              placeholder="0 2 * * *"
              :disabled="configForm.autoSyncEnabled !== 1"
            />
            <span class="form-tip">
              仅在「自动同步」开启时可编辑：<code>0 2 * * *</code> = 每天 02:00，<code>*/30 * * * *</code> = 每 30 分钟。
            </span>
          </a-form-item>
          <a-form-item label="心跳间隔(秒)">
            <a-input-number
              v-model:value="configForm.heartbeatInterval"
              :min="60"
              style="width: 100%"
            />
          </a-form-item>
          <a-form-item label="验证同步条数">
            <a-input-number
              v-model:value="configForm.verifyLimit"
              :min="0"
              :max="100000"
              :step="10"
              style="width: 100%"
              placeholder="0 = 不限（正式同步）"
            />
            <span class="form-tip">填 &gt;0 时每类单据只同步这么多条（先跑小样看字段/明细对不对，不推进增量进度）；0 = 正常同步</span>
          </a-form-item>
          <a-form-item label="同步单据类型">
            <a-checkbox-group v-model:value="selectedBillTypes">
              <a-checkbox
                v-for="item in billTypeItems"
                :key="item.itemValue"
                :value="item.itemValue"
              >
                {{ item.itemText }}
              </a-checkbox>
            </a-checkbox-group>
          </a-form-item>
          <a-form-item label="备注">
            <a-textarea
              v-model:value="configForm.remark"
              :rows="2"
            />
          </a-form-item>
        </a-form>
        <template #footer>
          <a-space>
            <a-button @click="closeConfigDrawer">
              取消
            </a-button>
            <a-button
              type="primary"
              :loading="configSaving"
              @click="saveConfig"
            >
              保存
            </a-button>
          </a-space>
        </template>
      </a-drawer>

      <!-- 死信详情：列表里只放错误摘要，明细（最多 50 条引擎错误）在这里看 -->
      <a-modal
        :open="deadLetterDetailVisible"
        title="同步失败详情"
        width="760px"
        :footer="null"
        @cancel="deadLetterDetailVisible = false"
      >
        <a-descriptions
          :column="2"
          size="small"
          bordered
        >
          <a-descriptions-item label="状态">
            {{ deadLetterStatusLabel(deadLetterDetail?.status) }}
          </a-descriptions-item>
          <a-descriptions-item label="同步平台">
            {{ configDisplayName(deadLetterDetail?.configId) }}
          </a-descriptions-item>
          <a-descriptions-item label="数据类别">
            {{ deadLetterDetail ? deadLetterBillTypeLabel(deadLetterDetail) : '-' }}
          </a-descriptions-item>
          <a-descriptions-item label="单据号">
            {{ deadLetterDetail?.billId || '-' }}
          </a-descriptions-item>
          <a-descriptions-item label="失败次数">
            {{ deadLetterDetail ? `${deadLetterDetail.attempts} / ${DEAD_LETTER_MAX_ATTEMPTS}` : '-' }}
          </a-descriptions-item>
          <a-descriptions-item label="页码">
            {{ deadLetterDetail?.pageNo ?? '-' }}
          </a-descriptions-item>
          <a-descriptions-item label="首次失败">
            {{ fmtDeadLetterTime(deadLetterDetail?.createdAt) }}
          </a-descriptions-item>
          <a-descriptions-item label="最后尝试">
            {{ fmtDeadLetterTime(deadLetterDetail?.lastAttemptAt) }}
          </a-descriptions-item>
          <a-descriptions-item
            label="指纹"
            :span="2"
          >
            <span class="dead-letter-fingerprint">{{ deadLetterDetail?.fingerprint || '-' }}</span>
          </a-descriptions-item>
        </a-descriptions>

        <div class="dead-letter-detail-block">
          <div class="dead-letter-detail-title">
            错误摘要
          </div>
          <pre class="dead-letter-pre">{{ deadLetterDetail?.errorMessage || '-' }}</pre>
        </div>
        <div class="dead-letter-detail-block">
          <div class="dead-letter-detail-title">
            错误明细
          </div>
          <pre class="dead-letter-pre">{{ deadLetterDetail?.errorDetail || '（引擎未提供明细）' }}</pre>
        </div>
      </a-modal>
    </PageContainer>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import ArVxeTable from '@/components/ArVxeTable/index.vue'
import { ref, reactive, onMounted, onUnmounted, computed, h } from 'vue'
import { useRoute } from 'vue-router'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import PageTabs from '@/components/PageTabs/PageTabs.vue'
import { message, Modal } from 'ant-design-vue'
import type { RuleObject } from 'ant-design-vue/es/form'
import {
  PlusOutlined, EditOutlined, DeleteOutlined, ReloadOutlined,
  ApiOutlined, CloudOutlined, ThunderboltOutlined, SaveOutlined,
  SyncOutlined, PlayCircleOutlined, PauseCircleOutlined, CopyOutlined,
} from '@ant-design/icons-vue'
import request from '@/utils/request'

// ── 主Tab ──
const PAGE_TABS = [
  { key: 'config', label: '同步配置' },
  { key: 'mapping', label: '字段映射' },
  { key: 'history', label: '同步历史' },
  { key: 'deadletter', label: '异常单据' },
]
/**
 * 支持 `?tab=history|deadletter` 深链：平台「同步任务」页只到「已投递」为止，
 * 它链到本页看同步结果/异常单据（见 admin/data/sync/index.vue 顶部提示条）。
 */
const MAIN_TAB_KEYS = ['config', 'mapping', 'history', 'deadletter']
const route = useRoute()
const mainTab = ref(
  typeof route.query.tab === 'string' && MAIN_TAB_KEYS.includes(route.query.tab)
    ? route.query.tab
    : 'config',
)

// ── 平台列表 ──
const configs = ref<any[]>([])
const refreshLoading = ref(false)
/** 正在触发同步的配置 id（用于按钮 loading 态） */
const syncingId = ref<number | null>(null)
/** 「更新全部」请求进行中（引擎异步执行，接口很快返回） */
const updateAllBusy = ref(false)
const selectedConfigKeys = ref<number[]>([])
const selectedConfig = ref<any>(null)

const selectedMappingConfigKeys = ref<string[]>([])
const selectedMappingConfig = ref<any>(null)

/**
 * 字段映射是**同步平台级、全租户通用**的：记录存在 `sync_field_mapping` 里
 * `source_config_id = 0` 那条（表里该列 NOT NULL，用 0 作"通用"的约定值）。
 * 前端读写都走这个 id，避免"只改了某个租户私有的一份、别的租户不生效"。
 */
const MAPPING_GLOBAL_CONFIG_ID = 0

/** 可同步平台清单（全租户通用，来自引擎注册表，经 /v1/sync-config/sources 返回） */
const mappingPlatforms = computed<any[]>(() =>
  (sourceDetails.value || []).map((s: any) => ({
    sourceType: s.systemCode,
    systemName: s.systemName || s.systemCode,
  })),
)

// ── 配置表单 ──
const configDrawerVisible = ref(false)
const editingConfigId = ref<number | null>(null)
const configSaving = ref(false)
const configFormRef = ref()
const sourceOptions = ref<any[]>([])
/**
 * 来源系统的完整描述（含各来源自己的 billTypes / billGroups）。
 *
 * ⚠️ 单据类型编码的**唯一真源是同步引擎的适配器注册表**
 * （经后端 `/v1/sync-config/sources` 转发），前端不得再硬编码另一套
 * 同编码不同含义的映射 —— 历史上曾出现「前端 601=客户、引擎 601=销售出库单」，
 * 用户勾了「销售数据」实际同步的却是别的单据。
 */
const sourceDetails = ref<any[]>([])
const selectedBillTypes = ref<string[]>(['601', '604', '504', '801'])

/**
 * 系统切换阶段（后端 `phase`）：决定「哪边的数据算准」。
 * 取值域与后端一致，只有这三个；界面上一律翻成中文，不把英文枚举摊给租户。
 */
type SyncPhase = 'external_primary' | 'dual' | 'internal_only'
const PHASE_LABELS: Record<SyncPhase, string> = {
  external_primary: '外链为准',
  dual: '双系统并行',
  internal_only: '只用本系统',
}
const PHASE_COLORS: Record<SyncPhase, string> = {
  external_primary: 'orange',
  dual: 'blue',
  internal_only: 'green',
}
/** 字段上线前建的配置没有 phase，未知值按默认阶段显示，避免界面出现空白 */
function phaseLabel(phase?: string): string {
  return PHASE_LABELS[phase as SyncPhase] || PHASE_LABELS.external_primary
}
function phaseColor(phase?: string): string {
  return PHASE_COLORS[phase as SyncPhase] || 'default'
}

const defaultConfigForm = {
  sourceType: '',
  displayName: '',
  // ⚠️ 登录信息与连接地址**不预置**（2026-10-03 用户口径：「清理硬编码的登录等信息，由租户自己配置」）。
  //    账号/密码/地址三项一律留空，由租户填自己的外部平台账号；地址的**建议值**来自
  //    引擎注册表的 defaultBaseUrl（见 onSourceChange），不在页面里写死字面量。
  sourceUsername: '',
  sourcePassword: '',
  baseUrl: '',
  syncMode: 'incremental',
  // 执行频率：默认**每天 02:00**（低频、可控）。
  // ⚠️ 它只是"打算多久跑一次"的**表单值**，不代表已经在自动跑 ——
  //    真正决定要不要自动跑的是下面的 autoSyncEnabled（默认关）。
  syncCron: '0 2 * * *',
  /**
   * 是否允许**后台定时自动同步** —— 0 否（默认）/ 1 是。
   *
   * 用户口径（2026-10-15）：外链同步必须由租户从自己的管理前端显式启动，
   * 不能自动运行租户不知情的同步；显式停止后，没有显式重启也不能自动重启。
   * 后端默认 0、引擎只调度本字段为 1 的配置，所以这里默认关是**端到端一致**的。
   */
  autoSyncEnabled: 0,
  /** 系统切换阶段，默认「外链为准」（阶段一），与后端默认值一致 */
  phase: 'external_primary' as SyncPhase,
  heartbeatInterval: 300,
  syncDirection: 'inbound',
  remark: '',
  /** 字段映射方案；default = 平台通用映射（不选时就是它，行为与改造前一致） */
  mappingProfile: 'default',
  /**
   * 验证同步条数：>0 时**每类单据最多同步这么多条**（只跑第一页，且不推进增量水位）；
   * 0 = 不限（正式同步，行为与改造前一致）。开发验证阶段用小样先看数据对不对。
   */
  verifyLimit: 0,
}
const configForm = reactive({ ...defaultConfigForm })

/**
 * 编辑中的配置是否**已有密码**（后端只给 `hasPassword`，不回传明文）。
 * 输入框保持为空：既不能把掩码当密码显示，也不能把掩码提交成新密码。
 */
const editingHasPassword = ref(false)

/** 密码框占位文案：区分"已有密码可留空" / "必须新填" */
const passwordPlaceholder = computed(() => {
  if (!editingConfigId.value) return '请输入同步平台的登录密码'
  return editingHasPassword.value
    ? '留空表示不修改密码'
    : '该配置还没有密码，请输入'
})

/**
 * 用户**是否主动改过密码**（打开抽屉时重置）。
 *
 * <p>浏览器密码管理器会把这个抽屉当成登录表单（label 就叫「登录账号 / 登录密码」）
 * **自动填充**，那样保存时会提交一个并非用户本意的密码，**把外链平台的密码改坏**。</p>
 *
 * <p>而 autofill **不会触发 input 事件**（Chrome 的已知行为），所以用事件而不是值来判断。</p>
 */
const passwordTouched = ref(false)

/** 密码框被**人工输入**过（autofill 不触发该事件，见 passwordTouched 的注释） */
function onPasswordInput() {
  passwordTouched.value = true
}

/** 可选方案清单（从映射表里已有的 profile 去重得到；至少含 default） */
const mappingProfiles = ref<string[]>(['default'])
async function loadMappingProfiles() {
  try {
    const rows: any = await request.get('/v1/sync-config/0/field-mappings')
    const arr = Array.isArray(rows) ? rows : []
    const set = new Set<string>(arr.map((r: any) => r.profile || 'default'))
    set.add('default')
    mappingProfiles.value = [...set].sort()
  } catch {
    mappingProfiles.value = ['default']
  }
}

/** 当前所选来源支持的单据类型（勾选框数据源） */
const billTypeItems = computed(() => {
  const src = sourceDetails.value.find((s: any) => s.systemCode === configForm.sourceType)
  return ((src?.billTypes as any[]) || []).map((b: any) => ({
    itemValue: String(b.code),
    itemText: b.name,
  }))
})
const configFormRules: Record<string, RuleObject | RuleObject[]> = {
  sourceType: [{ required: true, message: '请选择导入系统' }],
  sourceUsername: [{ required: true, message: '请输入登录账号' }],
  sourcePassword: [
    {
      // 新建必填；编辑时若已有密码，留空表示沿用，不拦。
      validator: async (_rule: any, value: any) => {
        if (value != null && String(value).trim() !== '') return Promise.resolve()
        if (editingConfigId.value && editingHasPassword.value) return Promise.resolve()
        return Promise.reject('请输入登录密码')
      },
      trigger: 'blur',
    },
  ],
}

// ── 字段映射 ──
const selectedBillType = ref('')
const mappingRows = ref<any[]>([])
const selectedMappingRows = ref<number[]>([])
const mappingSaving = ref(false)
/**
 * 字段映射是否**成功加载**过。
 * 保存走的是「全量覆盖」接口（batchSaveMappings 把整表提交上去），
 * 若加载失败后表格是空的，用户一点保存就会把服务端的映射全部清空 —— 必须禁止这种情况。
 */
const mappingLoaded = ref(false)
const templateLoading = ref(false)
const selectedDomain = ref('')

/**
 * 数据集合分类（按业务域分组）
 *
 * 分组与成员同样来自引擎注册表（`billGroups`），不再硬编码 ——
 * 新增一个外部平台或调整单据归属时，前端无需改动。
 */
const domainCategories = computed(() => {
  const src = sourceDetails.value.find(
    (s: any) => s.systemCode === selectedMappingConfig.value?.sourceType,
  )
  return ((src?.billGroups as any[]) || []).map((g: any) => ({
    key: g.key,
    label: g.label,
    billTypes: g.billTypes || [],
  }))
})

// 根据选中的数据集合列出可维护映射的单据类型
const filteredBillTypes = computed(() => {
  if (!selectedMappingConfig.value) return []
  const domain = domainCategories.value.find((d: any) => d.key === selectedDomain.value)
  if (!domain) return []
  // ⚠️ 这里**不能再按某个租户配置勾选的 billTypes 过滤**：左栏现在是「同步平台」，
  //    字段映射是**平台级、全租户通用**的，能维护的范围 = 该平台支持的全部单据类型。
  //    （原先用 selectedMappingConfig.billTypes 过滤 —— 改成平台对象后该字段不存在，
  //      过滤结果恒为空 ⇒ 单据类型选不到 ⇒ 字段映射永远不加载。）
  return domain.billTypes
})

function onDomainChange() {
  // 切换数据集合时，自动选中第一个可用的单据类型
  if (filteredBillTypes.value.length > 0) {
    selectedBillType.value = filteredBillTypes.value[0]
    loadFieldMappings()
  } else {
    selectedBillType.value = ''
    mappingRows.value = []
    mappingLoaded.value = false
  }
}

// 本地字段选项（根据单据类型动态生成）
const localFieldOptions = computed(() => {
  const bt = selectedBillType.value
  if (bt === '601' || bt === '604') {
    return [
      { value: 'partyCode', label: '往来单位编码' },
      { value: 'partyName', label: '往来单位名称' },
      { value: 'shortName', label: '简称' },
      { value: 'contact', label: '联系人' },
      { value: 'phone', label: '联系电话' },
      { value: 'address', label: '地址' },
      { value: 'settlementType', label: '结算方式' },
      { value: 'partyType', label: '往来类型' },
      { value: 'remark', label: '备注' },
    ]
  } else if (bt === '504') {
    return [
      { value: 'productCode', label: '商品编码' },
      { value: 'productName', label: '商品名称' },
      { value: 'barcode', label: '条码' },
      { value: 'unit', label: '单位' },
      { value: 'categoryName', label: '商品分类' },
      { value: 'costPrice', label: '成本价' },
      { value: 'salePrice', label: '零售价' },
      { value: 'spec', label: '规格' },
    ]
  } else if (bt === '801' || bt === '802' || bt === '803') {
    return [
      { value: 'productCode', label: '商品编码' },
      { value: 'warehouseCode', label: '仓库编码' },
      { value: 'quantity', label: '库存数量' },
      { value: 'batchNo', label: '批次号' },
      { value: 'productionDate', label: '生产日期' },
    ]
  } else if (bt.startsWith('1')) {
    // 销售类单据
    return [
      { value: 'billNo', label: '单据编号' },
      { value: 'billDate', label: '单据日期' },
      { value: 'customerCode', label: '客户编码' },
      { value: 'customerName', label: '客户名称' },
      { value: 'productCode', label: '商品编码' },
      { value: 'productName', label: '商品名称' },
      { value: 'quantity', label: '数量' },
      { value: 'unitPrice', label: '单价' },
      { value: 'amount', label: '金额' },
      { value: 'warehouseCode', label: '仓库编码' },
      { value: 'remark', label: '备注' },
    ]
  } else if (bt.startsWith('2')) {
    // 采购类单据
    return [
      { value: 'billNo', label: '单据编号' },
      { value: 'billDate', label: '单据日期' },
      { value: 'supplierCode', label: '供应商编码' },
      { value: 'supplierName', label: '供应商名称' },
      { value: 'productCode', label: '商品编码' },
      { value: 'productName', label: '商品名称' },
      { value: 'quantity', label: '数量' },
      { value: 'unitPrice', label: '单价' },
      { value: 'amount', label: '金额' },
      { value: 'warehouseCode', label: '仓库编码' },
      { value: 'remark', label: '备注' },
    ]
  } else if (bt.startsWith('3')) {
    // 财务类单据
    return [
      { value: 'billNo', label: '单据编号' },
      { value: 'billDate', label: '单据日期' },
      { value: 'partyCode', label: '往来单位编码' },
      { value: 'partyName', label: '往来单位名称' },
      { value: 'amount', label: '金额' },
      { value: 'balance', label: '余额' },
      { value: 'settlementType', label: '结算方式' },
      { value: 'remark', label: '备注' },
    ]
  }
  // 基础资料（bill_type = `master:<kind>`，如 master:goods）**没有**可选的本地下拉 ——
  // 上面的硬编码分支只覆盖单据类型，走到这里恒为 []，而单元格是 a-select（不能自由输入）
  // ⇒ 「本地字段」根本选不了，表现为"字段映射页维护不了基础资料"（2026-10-16 用户实报）。
  // 这里改成**从该类型已登记的映射行派生**：那些 targetField 就是这张目标表真实接收的列
  // （真源在 sync_field_mapping），不硬编码 25 类资料的字段清单。
  const known = new Map<string, string>()
  for (const row of mappingRows.value) {
    const f = (row as any).targetField
    if (f && !known.has(f)) known.set(f, (row as any).targetLabel || f)
  }
  return Array.from(known, ([value, label]) => ({ value, label }))
})

// 外链字段选项（示例，实际应从API获取）
const externalFieldOptions = computed(() => {
  const bt = selectedBillType.value
  if (bt === '601') {
    return [
      { value: 'customer_code', label: '客户编码' },
      { value: 'customer_name', label: '客户名称' },
      { value: 'short_name', label: '简称' },
      { value: 'contact_person', label: '联系人' },
      { value: 'phone', label: '电话' },
      { value: 'address', label: '地址' },
      { value: 'settlement_type', label: '结算方式' },
      { value: 'remark', label: '备注' },
    ]
  } else if (bt === '604') {
    return [
      { value: 'supplier_code', label: '供应商编码' },
      { value: 'supplier_name', label: '供应商名称' },
      { value: 'short_name', label: '简称' },
      { value: 'contact_person', label: '联系人' },
      { value: 'phone', label: '电话' },
      { value: 'address', label: '地址' },
      { value: 'remark', label: '备注' },
    ]
  } else if (bt === '504') {
    return [
      { value: 'product_code', label: '商品编码' },
      { value: 'product_name', label: '商品名称' },
      { value: 'barcode', label: '条码' },
      { value: 'unit', label: '单位' },
      { value: 'category', label: '分类' },
      { value: 'cost_price', label: '成本价' },
      { value: 'sale_price', label: '零售价' },
      { value: 'spec', label: '规格' },
    ]
  } else if (bt === '801' || bt === '802' || bt === '803') {
    return [
      { value: 'product_code', label: '商品编码' },
      { value: 'warehouse_code', label: '仓库编码' },
      { value: 'quantity', label: '库存数量' },
      { value: 'batch_no', label: '批次号' },
      { value: 'production_date', label: '生产日期' },
    ]
  } else if (bt.startsWith('1')) {
    return [
      { value: 'bill_no', label: '单据编号' },
      { value: 'bill_date', label: '单据日期' },
      { value: 'customer_code', label: '客户编码' },
      { value: 'customer_name', label: '客户名称' },
      { value: 'product_code', label: '商品编码' },
      { value: 'product_name', label: '商品名称' },
      { value: 'quantity', label: '数量' },
      { value: 'unit_price', label: '单价' },
      { value: 'amount', label: '金额' },
      { value: 'warehouse_code', label: '仓库编码' },
      { value: 'remark', label: '备注' },
    ]
  } else if (bt.startsWith('2')) {
    return [
      { value: 'bill_no', label: '单据编号' },
      { value: 'bill_date', label: '单据日期' },
      { value: 'supplier_code', label: '供应商编码' },
      { value: 'supplier_name', label: '供应商名称' },
      { value: 'product_code', label: '商品编码' },
      { value: 'product_name', label: '商品名称' },
      { value: 'quantity', label: '数量' },
      { value: 'unit_price', label: '单价' },
      { value: 'amount', label: '金额' },
      { value: 'warehouse_code', label: '仓库编码' },
      { value: 'remark', label: '备注' },
    ]
  } else if (bt.startsWith('3')) {
    return [
      { value: 'bill_no', label: '单据编号' },
      { value: 'bill_date', label: '单据日期' },
      { value: 'party_code', label: '往来单位编码' },
      { value: 'party_name', label: '往来单位名称' },
      { value: 'amount', label: '金额' },
      { value: 'balance', label: '余额' },
      { value: 'settlement_type', label: '结算方式' },
      { value: 'remark', label: '备注' },
    ]
  }
  return []
})

/**
 * 字段映射是**分页的**：一个单据类型 110+ 行、每行还带多个输入框，
 * 一次性全渲染会明显卡（用户反馈"很卡"）。每页 50 行，DOM 里的行数降下来。
 */
const mappingPagination = {
  pageSize: 50,
  showSizeChanger: true,
  pageSizeOptions: ['20', '50', '100'],
  showTotal: (total: number) => `共 ${total} 条`,
}

/**
 * 表格滚动配置。
 *
 * ⚠️ `x` **必须给具体像素**，不能写 `'max-content'`：给字符串时 antd 算不出每列的
 * 实际宽度，表头 `<th>` 会变成 `width:0` —— DOM 里 13 个表头单元格都在、文字也都在，
 * 但视觉上就是表格上方**一大片空白**（用户连着报过两次"没有表头"）。
 * `y` 让表体高度固定，滚动只发生在表格内、不带动整页。
 */
const mappingScroll = { x: 1500, y: 480 }

/**
 * 当前看的是不是**平台通用映射**（profile=default）。
 *
 * 口径（用户 2026-09-29）：通用映射**租户只读** —— 一个租户改坏会让所有租户的导入一起出错；
 * 要定制就「复制为新方案」改自己那份，通用那份只有平台管理员（system:dataimport:manage）能改。
 */
const isGeneralMapping = computed(() =>
  !selectedMappingConfig.value?.mappingProfile
  || selectedMappingConfig.value?.mappingProfile === 'default')

/** 复制当前映射为新方案（租户定制用，不动通用那份） */
async function copyMappingAsNewProfile() {
  const name = window.prompt('新方案名称（租户自定义，英文/数字，如 tenant_a）：')
  if (!name) return
  const profile = name.trim()
  if (!profile || profile === 'default') { message.warning('方案名不能为空，也不能用 default'); return }
  // 批量接口收的是**数组**（每条自己带 billType / profile），不是包装对象
  const payload = mappingRows.value.map((r, idx) => ({
    billType: selectedBillType.value,
    profile,
    sourceField: r.sourceField, sourceLabel: r.sourceLabel,
    targetField: r.targetField, targetLabel: r.targetLabel,
    transformType: r.transformType, transformRule: r.transformRule,
    defaultValue: r.defaultValue, required: r.required, sortOrder: idx + 1, status: 1,
  }))
  try {
    await request.post('/v1/sync-config/0/field-mappings/batch', payload)
    message.success(`已复制为新方案「${profile}」，请在「同步配置」里把映射方案选成它`)
    await loadMappingProfiles()
  } catch (e: any) { message.error(e?.message || '复制失败') }
}

const mappingColumns = [
  { title: '序号', key: 'index', width: 60, align: 'center' as const },
  { title: '本地字段', key: 'localField', width: 180 },
  { title: '本地字段名', key: 'localLabel', width: 120 },
  { title: '外链字段', key: 'externalField', width: 180 },
  { title: '外链字段名', key: 'externalLabel', width: 120 },
  { title: '转换类型', key: 'transformType', width: 120 },
  { title: '转换规则', key: 'transformRule', width: 140 },
  { title: '默认值', key: 'defaultValue', width: 100 },
  { title: '必填', key: 'required', width: 60, align: 'center' as const },
  { title: '状态', key: 'status', width: 80, align: 'center' as const },
  { title: '操作', key: 'action', width: 120, fixed: 'right' as const },
]

// ── 方法 ──
async function loadConfigs() {
  try {
    const res = await request.get('/v1/sync-config')
    configs.value = Array.isArray(res) ? res : []
    // 顺带刷一下服务状态：页面加载与点「刷新」都走这里，省一个单独的 onMounted
    loadEngineStatus()
    if (configs.value.length > 0 && !selectedConfig.value) {
      selectedConfigKeys.value = [configs.value[0].id]
      selectedConfig.value = configs.value[0]
    }
  } catch (e: any) {
    message.error('加载配置失败')
  }
}

async function loadSources() {
  try {
    const res = await request.get('/v1/sync-config/sources')
    sourceDetails.value = Array.isArray(res) ? res : []
    sourceOptions.value = sourceDetails.value.map((s: any) => ({
      label: s.systemName,
      value: s.systemCode,
    }))
  } catch (e) {
    // 静默失败会让「源系统」下拉恒空且没有任何提示，用户以为本就没有可选项
    console.error('[外链同步] 加载源系统列表失败', e)
    sourceDetails.value = []
    sourceOptions.value = []
    message.error('加载源系统列表失败')
  }
}

function getSystemName(sourceType: string): string {
  const found = sourceOptions.value.find(s => s.value === sourceType)
  return found ? found.label : sourceType
}

/** 按来源系统 + 单据编码取名（真源见 sourceDetails 注释） */
/**
 * 资料类的中文名。
 *
 * 资料（客户/商品/供应商…）**不是单据**，不在 `billTypes` 里（它们走独立入口，不是 getdatalist
 * 的报表实体），只登记在平台的 `billGroups.资料数据` 里供本页展示，编码形如 `master:customer`。
 * 所以 `billTypeName` 查不到它们，会把技术名直接显示出来 —— 这里补一张中文名表。
 */
const MASTER_TYPE_LABELS: Record<string, string> = {
  'master:customer': '客户',
  'master:supplier': '供应商',
  'master:logistics': '物流公司',
  'master:goods': '商品',
  'master:category': '商品分类',
  'master:brand': '商品品牌',
  'master:unit': '计量单位',
  'master:barcode': '商品条码',
  'master:productunit': '商品多单位',
  'master:productprice': '商品等级价',
  'master:grade': '客户等级',
  'master:pricegrade': '价格等级',
  'master:gradeprice': '等级价格关联',
  'master:pricerule': '价格规则',
  'master:region': '客户区域',
  'master:store': '仓库',
  'master:account': '资金账户',
  'master:subject': '会计科目',
  'master:acctperiod': '会计期间',
  'master:stock': '库存现存量',
  'master:partybalance': '往来余额',
  'master:acctbalance': '账户余额',
  'master:tag': '商品标签',
  'master:partygrade': '往来等级关联',
  'master:contact': '联系人',
  // 与引擎 MASTER_ORDER 对齐：下面这几个原先漏了，台账里会显示成 `master:clerk` 这种代号
  'master:clerk': '职员',
  'master:partycategory': '往来单位分类',
  'master:partyopenrecv': '期初应收',
  'master:partyopenpay': '期初应付',
}

/** 这一行是不是「基础资料阶段」记的台账（bill_type = master:<kind>） */
function isMasterHistoryRow(record: any): boolean {
  return String(record?.billType || '').startsWith('master:')
}

function billTypeName(sourceType: string, code: string): string {
  if (MASTER_TYPE_LABELS[code]) return MASTER_TYPE_LABELS[code]
  const src = sourceDetails.value.find((s: any) => s.systemCode === sourceType)
  const hit = ((src?.billTypes as any[]) || []).find((b: any) => String(b.code) === String(code))
  return hit ? hit.name : code
}

function formatBillTypes(billTypes: string, sourceType?: string): string {
  try {
    const types = JSON.parse(billTypes || '[]')
    return types.map((t: string) => billTypeName(sourceType || configForm.sourceType, t)).join('、')
  } catch { return billTypes }
}

/** 同步方向恒为「外部 → 系统」：迁移期只读外部平台，不写回 */
function directionLabel(_dir: string): string {
  return '外部→系统'
}

function directionColor(_dir: string): string {
  return 'green'
}

function getBillTypeLabel(bt: string): string {
  // ⚠️ 这个函数**两个 tab 都在用**：字段映射 tab 看 `selectedMappingConfig`、
  // 同步历史 tab 看 `selectedHistoryConfig`。原先只取前者 ⇒ 在同步历史里
  // sourceType 是 undefined ⇒ 查不到中文名 ⇒ 列表显示 `601` 这种代号
  //（用户反馈「同步的是哪个模块显示的是代号，这个不合理」）。
  const sourceType = selectedMappingConfig.value?.sourceType
    || selectedHistoryConfig.value?.sourceType
    || selectedConfig.value?.sourceType
    || configForm.sourceType
  return billTypeName(sourceType, bt)
}

/** 配置抽屉里「使用哪套映射」显示的平台名（跟随表单里选的导入系统） */
const currentSourceLabel = computed(() => {
  const s = sourceDetails.value.find((x: any) => x.systemCode === configForm.sourceType)
  return s?.systemName || configForm.sourceType || '未选择平台'
})

/** 该平台已配置映射的单据类型数（打开配置抽屉时查一次，用于让"映射挂上了"这件事可见） */
const mappedBillTypeCount = ref(0)
async function loadMappedBillTypeCount() {
  try {
    const rows: any = await request.get('/v1/sync-config/0/field-mappings')
    const arr = Array.isArray(rows) ? rows : []
    mappedBillTypeCount.value = new Set(arr.map((r: any) => r.billType)).size
  } catch {
    mappedBillTypeCount.value = 0
  }
}

/** 从配置抽屉跳到「字段映射」页（并自动选中同一个平台） */
function gotoFieldMapping() {
  configDrawerVisible.value = false
  mainTab.value = 'mapping'
  const p = mappingPlatforms.value.find(x => x.sourceType === configForm.sourceType)
  if (p) {
    selectedMappingConfigKeys.value = [p.sourceType]
    onMappingConfigMenuClick({ key: p.sourceType })
  }
}

function handleRefresh() {
  refreshLoading.value = true
  Promise.all([loadConfigs(), loadDeadLetters()]).finally(() => { refreshLoading.value = false })
}

function onConfigMenuClick({ key }: any) {
  const cfg = configs.value.find(c => c.id === key)
  selectedConfig.value = cfg
}

function onMappingConfigMenuClick({ key }: any) {
  // key 现在是**平台编码**（如 ql361），不再是某个租户配置的 id。
  // 字段映射是平台级通用的，所以用 config_id = 0 去取那份通用记录；
  // 仍带一个 id 给下游模板用（保存时也走 0）。
  const p = mappingPlatforms.value.find(x => x.sourceType === key)
  selectedMappingConfig.value = p ? { ...p, id: MAPPING_GLOBAL_CONFIG_ID } : null
  // 数据集合的取值随平台变化（分组来自引擎注册表），默认取第一个
  selectedDomain.value = domainCategories.value[0]?.key || ''
  onDomainChange()
}

function showCreateConfig() {
  editingConfigId.value = null
  editingHasPassword.value = false
  Object.assign(configForm, defaultConfigForm)
  passwordTouched.value = false
  // 默认选中第一个可用来源，并**全选**其支持的单据类型（理由见 onSourceChange）
  const first = sourceDetails.value[0]
  configForm.sourceType = first?.systemCode || ''
  selectedBillTypes.value = ((first?.billTypes as any[]) || []).map((b: any) => String(b.code))
  configDrawerVisible.value = true
  loadMappedBillTypeCount()
  loadMappingProfiles()
}

function editConfig(cfg: any) {
  editingConfigId.value = cfg.id
  configForm.sourceType = cfg.sourceType
  configForm.displayName = cfg.displayName
  configForm.sourceUsername = cfg.sourceUsername
  // 密码**不回显**（后端只返回 hasPassword，密码字段本身是 null），也**不放掩码**：
  // 掩码是真实字符，点眼睛会被当成密码显示成 `********`。
  // 输入框保持空，用「已配置 / 未配置」标签表达状态；保存时留空即沿用原密码。
  configForm.sourcePassword = ''
  editingHasPassword.value = cfg.hasPassword === true
  passwordTouched.value = false     // 见 passwordTouched 的注释：判"改没改密码"用事件不用值
  configForm.baseUrl = cfg.baseUrl
  configForm.syncMode = cfg.syncMode
  configForm.syncCron = cfg.syncCron
  // 自动同步开关：**只在后端明确返回 1 时才显示为开**
  // （老配置没有这个字段 → ?? 0 → 显示"关"，与"升级后一律关闭"的迁移语义一致）
  configForm.autoSyncEnabled = cfg.autoSyncEnabled ?? 0
  // 字段上线前建的配置没有 phase，按默认阶段回填，避免下拉显示空白
  configForm.phase = cfg.phase || 'external_primary'
  configForm.heartbeatInterval = cfg.heartbeatInterval
  configForm.syncDirection = cfg.syncDirection || 'inbound'
  configForm.remark = cfg.remark
  configForm.mappingProfile = cfg.mappingProfile || 'default'
  configForm.verifyLimit = cfg.verifyLimit ?? 0
  try { selectedBillTypes.value = JSON.parse(cfg.billTypes || '[]') }
  catch { selectedBillTypes.value = [] }
  configDrawerVisible.value = true
  loadMappedBillTypeCount()
  loadMappingProfiles()
}

function closeConfigDrawer() {
  configDrawerVisible.value = false
  configFormRef.value?.resetFields()
  // ⚠️ resetFields() 只清**校验状态**，不会把 configForm 恢复成空 ——
  // 不显式重置的话，关掉抽屉再打开，上一次编辑的账号/地址/备注会残留在输入框里，
  // 用户会以为"系统预填了上次的配置"甚至"硬编码进去了"（2026-10-15 实际反馈）。
  // 口径：**用户没配置的时候，输入框就该是空的**。
  Object.assign(configForm, defaultConfigForm)
  selectedBillTypes.value = []
  passwordTouched.value = false
  editingConfigId.value = null
}

function onSourceChange(value: string) {
  if (!configForm.displayName) configForm.displayName = getSystemName(value)
  // 默认**全选**：产品口径是「配置好同步账号密码就能完整同步」，让用户再去逐个补勾是反的。
  // ⚠️ 曾经把 905（会计凭证）从这里排除，理由写的是"它在引擎里是占位映射（写进
  // erp_purchase_order）" —— 那个理由**已经过期**：905 早已接到真实表 `finance_voucher`
  // /`finance_voucher_item`（见 ql361_mapping 的 BILL_TYPE_TABLE_MAPPING 与 Java 侧注释）。
  // 后果很隐蔽：用户勾上 905 保存后，**下一次一选平台就被这里悄悄去掉**，
  // 表现为「勾了会计凭证却不同步」（2026-10-16 用户实报）。
  const src = sourceDetails.value.find((s: any) => s.systemCode === value)
  selectedBillTypes.value = ((src?.billTypes as any[]) || []).map((b: any) => String(b.code))
  // 连接地址：给出**该来源的建议值**（来自引擎注册表），但不覆盖租户已经填过的内容。
  // 用户口径是"由租户自己配置"，所以这里只做"帮一个忙"，不做"替你决定"。
  if (!configForm.baseUrl && src?.defaultBaseUrl) {
    configForm.baseUrl = src.defaultBaseUrl
  }
}

/**
 * 清除该配置的同步账号与口令（配置本身与同步历史保留）。
 *
 * 用途：跑完同步后"收口" —— 凭据清掉，这条配置就**谁都跑不动**了（引擎没账号可登），
 * 从根上避免误触发（用户口径 2026-10-15）。
 */
function onClearCredentials() {
  Modal.confirm({
    title: '清除账号密码',
    content: '清除后这条配置将**无法再同步**（没有凭据可登录），但配置本身与同步历史都会保留。确认清除吗？',
    okText: '确认清除',
    okType: 'danger',
    cancelText: '取消',
    onOk: async () => {
      try {
        await request.post(`/v1/sync-config/${editingConfigId.value}/clear-credentials`)
        message.success('已清除账号密码')
        closeConfigDrawer()
        await loadConfigs()
      } catch (e: any) {
        message.error(e?.message || '清除失败')
      }
    },
  })
}

/**
 * 「自动同步」开关的切换处理。
 *
 * 刻意**不用 v-model**：开启是个有后果的动作（系统会开始无人触发地跑），
 * 所以要走一次确认，把"即将按什么配置自动跑"摊给用户看 —— 用户口径是
 * 「启用同步的时候要先设置同步的有关配置，不能默认使用上次的配置」（2026-10-15）。
 *
 * 关闭不弹确认（这是"显式停止"，正是要鼓励的方向），只提示后果。
 */
function onAutoSyncToggle(checked: boolean) {
  if (!checked) {
    configForm.autoSyncEnabled = 0
    message.info('已关闭自动同步：保存后生效，此后不会自行重启')
    return
  }
  const srcName = getSystemName(configForm.sourceType) || '（未选择）'
  Modal.confirm({
    title: '确认开启自动同步',
    content: `开启后，本系统会按「${configForm.syncCron || '（未填写频率）'}」自动从「${srcName}」拉取数据，`
      + '无需你再次操作。请确认这就是你本次要用的配置 —— 保存时若账号 / 口令 / 单据类型没配齐，会被拒绝。',
    okText: '确认开启',
    cancelText: '取消',
    onOk: () => {
      configForm.autoSyncEnabled = 1
      // 自动同步固定走增量（用户口径 2026-10-18：「自动同步以后就定时执行自动增量更新」）。
      // 不允许定时任务整批重灌 —— 全量只能由人手动点「重跑」。
      configForm.syncMode = 'incremental'
    },
  })
}

async function saveConfig() {
  try { await configFormRef.value.validate() } catch { return }
  configSaving.value = true
  try {
    const payload: Record<string, any> = { ...configForm, billTypes: JSON.stringify(selectedBillTypes.value) }
    // 编辑态只有「人工输入过且非空」才算改密码；其余一律不提交该字段，
    // 后端 updateConfig 是 `if (sourcePassword != null) 才覆盖`，不提交即沿用原密码。
    // （passwordTouched 防浏览器 autofill：autofill 不触发 input，不能当成用户改密。）
    if (editingConfigId.value) {
      const touched = passwordTouched.value
      const hasValue = configForm.sourcePassword != null
        && String(configForm.sourcePassword).trim() !== ''
      if (!touched || !hasValue) {
        delete payload.sourcePassword
      }
    }
    if (editingConfigId.value) {
      await request.put(`/v1/sync-config/${editingConfigId.value}`, payload)
      message.success('更新成功')
    } else {
      await request.post('/v1/sync-config', payload)
      message.success('创建成功')
    }
    closeConfigDrawer()
    await loadConfigs()
  } catch (e: any) { message.error(e?.message || '保存失败') }
  finally { configSaving.value = false }
}

async function deleteConfig(id: number) {
  try {
    await request.delete(`/v1/sync-config/${id}`)
    message.success('删除成功')
    selectedConfig.value = null
    selectedConfigKeys.value = []
    await loadConfigs()
  } catch (e: any) { message.error(e?.message || '删除失败') }
}

async function testConnection(id: number) {
  try {
    const res = await request.post(`/v1/sync-config/${id}/test`)
    if (res?.connected) message.success(`连接成功 (${res?.latency}ms)`)
    else message.error(res?.message || '连接失败')
  } catch (e: any) { message.error(e?.message || '测试失败') }
}

/**
 * 立即同步（手动触发一次全量）。
 *
 * 引擎是异步执行的：接口返回值只代表"任务已受理"，真正的结果要看「同步历史」。
 * 首次迁移建议用全量把历史单据拉齐，之后交给 Cron 走增量。
 */
/**
 * 这条配置有没有**可用的同步凭据**（账号 + 口令都得有）。
 *
 * <p>用户口径（2026-10-15）：「租户默认是没有同步账号和口令的，没有账号和口令是不能同步的」——
 * 没有凭据时「立即同步」按钮**置灰**，后台也会拦（引擎拿空账号去登只会失败，
 * 而"登录失败"会盖住真正的原因"你还没配账号"）。</p>
 *
 * <p>判据用后端的 {@code hasPassword}（派生字段：口令非空）而不是前端能不能看到口令 ——
 * 后端读接口**从不回传口令**，前端本地无从不口令判断。</p>
 */
function hasCredentials(cfg: any): boolean {
  const username = cfg?.sourceUsername
  return !!username && String(username).trim() !== '' && cfg?.hasPassword === true
}

// ═══ 外链同步的**服务级**启停（不是某条配置的）═══

/** 外链同步服务是否在跑（引擎在 = 在跑） */
const syncServiceRunning = ref(false)
/** 启停请求进行中（按钮 loading，避免连点） */
const engineBusy = ref(false)
/**
 * 当前正在跑的同步配置。
 *
 * 引擎是**全局单飞**的：同一时刻只能有一个同步作业。之前页面只在点按钮的
 * HTTP 请求期间置 loading，请求一返回（作业其实还在后台跑）按钮就恢复可点 ——
 * 用户再点一次只会拿到「引擎正在执行其它同步作业」的报错。
 * 这里轮询引擎的 active 列表，有作业时把「立即同步 / 更新全部」置灰。
 */
const engineActiveConfigs = ref<any[]>([])
const engineHasActiveJob = computed(() => engineActiveConfigs.value.length > 0)
let engineActiveTimer: ReturnType<typeof setInterval> | null = null

async function loadEngineActive() {
  try {
    const res: any = await request.get('/v1/sync-config/engine/active')
    engineActiveConfigs.value = Array.isArray(res) ? res : []
  } catch {
    // 查询失败不 disabling：这只是防重复点击的提示，不该因为接口抖动把按钮锁死
    engineActiveConfigs.value = []
  }
}

/**
 * 当前正在跟踪的异步任务（「更新 / 更新全部」）。
 *
 * 一轮同步**结束的唯一判据**是引擎 job.status 从 running 变成终态
 * （success / partial / failed），而不是「同步历史里有没有新行」——
 * 增量没拉到新数据时本来就不会新增行。
 */
const syncJob = ref<any>(null)
let syncJobTimer: ReturnType<typeof setInterval> | null = null

function stopSyncJobWatch() {
  if (syncJobTimer !== null) {
    clearInterval(syncJobTimer)
    syncJobTimer = null
  }
}

const syncJobText = computed(() => {
  const j = syncJob.value
  if (!j || j.status !== 'running') return ''
  const total = Array.isArray(j.billTypes) ? j.billTypes.length : 0
  const done = j.progress ? Object.keys(j.progress).length : 0
  if (total > 1) {
    const cur = j.currentBillType ? `，当前 ${getBillTypeLabel(j.currentBillType)}` : ''
    return `${j.label || '同步'}：已处理 ${done}/${total} 类${cur}`
  }
  const cur = j.currentBillType ? `（${getBillTypeLabel(j.currentBillType)}）` : ''
  return `${j.label || '同步'}：正在执行${cur}`
})

/** 轮询引擎任务，直到 status 离开 running；完成时提示并刷新历史/配置。 */
async function watchSyncJob(jobId: string, label: string) {
  stopSyncJobWatch()
  syncJob.value = { jobId, label, status: 'running', progress: {} }
  let failures = 0
  const poll = async () => {
    try {
      const res: any = await request.get(`/v1/sync-config/engine/jobs/${jobId}`)
      const job = res?.job || res
      if (!job || !job.status) {
        failures += 1
        if (failures >= 5) {
          stopSyncJobWatch()
          message.warning('无法查询同步任务状态，请稍后刷新「同步历史」查看结果')
        }
        return
      }
      failures = 0
      syncJob.value = { ...syncJob.value, ...job, label }
      if (job.status === 'running') return

      stopSyncJobWatch()
      if (job.status === 'success') {
        message.success(`${label} 已完成`)
      } else if (job.status === 'partial') {
        message.warning(`${label} 已结束，但存在失败记录，请查看「同步历史」`)
      } else if (job.status === 'skipped') {
        message.warning(`${label} 未执行：${job.error || '引擎忙或没有可同步的类型'}`)
      } else {
        message.error(`${label} 失败：${job.error || '未知错误'}`)
      }
      await loadSyncHistory()
      await loadConfigs()
    } catch {
      // 引擎重启 / 后端还没带上任务查询接口 / 网络抖动：
      // 连续失败 5 次就停止轮询，避免进度标签永远转圈。
      failures += 1
      if (failures >= 5) {
        stopSyncJobWatch()
        message.warning('无法查询同步任务状态，请稍后刷新「同步历史」查看结果')
      }
    }
  }
  await poll()
  syncJobTimer = setInterval(poll, 2000)
}

/** 查引擎状态。**不弹错** —— 引擎没起是正常状态（"已停止"），不该报错吓人 */
async function loadEngineStatus() {
  try {
    const res: any = await request.get('/v1/sync-config/engine/status')
    syncServiceRunning.value = res?.running === true
    // 顺带回读「引擎现状」：当前速率 + 是否已暂停（后端从引擎读的，
    // 见 SyncConfigController#engineStatus）。页面加载与点「刷新」都走
    // loadConfigs → 这里，所以刷新后不会再跳回写死的 5 / 未暂停。
    //
    // 引擎没在跑时后端不带这两个字段：那就**保持现值**，别改回默认 ——
    // 否则每次断连都像是"设置被抹掉了"，而速率那几个数字往往正是用户刚填的。
    const rps = Number(res?.rps)
    if (rps > 0) {
      syncRps.value = rps
    }
    if (typeof res?.paused === 'boolean') {
      syncPaused.value = res.paused
    }
  } catch {
    syncServiceRunning.value = false
  }
}

/** 启动外链同步服务（引擎不在就拉起；已在跑则幂等返回） */
async function startEngine() {
  engineBusy.value = true
  try {
    const res: any = await request.post('/v1/sync-config/engine/start')
    syncServiceRunning.value = res?.running === true
    message.success(res?.message || '同步引擎已就绪')
  } catch (e: any) {
    message.error(e?.message || '启动失败')
  } finally {
    engineBusy.value = false
  }
}

/**
 * **核对总数** —— 爬虫核实完整性的基本功（用户口径 2026-10-15）。
 *
 * 让引擎同时给出三个**独立来源**的数，互相对账：
 *   ① 一次全量抓时源系统报的总数
 *   ② **按年切片**分别抓、各段总数**累加**（最强的证伪：一次说 51、按年累加得 5000 ⇒ 51 当场被证伪）
 *   ③ 本地业务表实际落库行数
 *
 * ⚠️ 它会逐类型 × 逐年打源系统（比一次同步还多），所以是**手动触发**、不是每次同步都跑。
 */
async function verifyCounts(cfg: any = selectedConfig.value, billTypes?: string[]): Promise<void> {
  if (!cfg) {
    message.warning('请先选择一条配置')
    return
  }
  // 行内「核对总数」只核**点的那一条**（billTypes 非空时）—— 否则点一行会把 28 类
  // 逐类 × 逐年全打一遍源系统。这个动作**比一次同步还重**（用户口径 2026-10-15）。
  const qs = billTypes?.length ? `?billTypes=${encodeURIComponent(billTypes.join(','))}` : ''
  const res: any = await request.post(`/v1/sync-config/${cfg.id}/verify-counts${qs}`)
  if (!res?.success) throw new Error(res?.message || '核对失败')
  const rows = Array.isArray(res.results) ? res.results : []
  const lines = rows.map((r: any) =>
    `${r.billType} ${r.table}\n`
    + `   源全量总数: ${r.sourceTotal ?? '-'}   按年累加: ${r.segmentedTotal ?? '-'}   本地行数: ${r.localRows ?? '-'}\n`
    + `   结论: ${r.verdict || '-'}`,
  )
  Modal.info({
    title: `核对结果（共 ${res.requestsMade} 次请求）`,
    width: 720,
    content: h('pre', { style: 'white-space: pre-wrap; font-size: 12px' }, lines.join('\n\n')),
  })
}

/** 工具栏「核对总数」按钮：整批核（按配置里勾选的全部单据类型） */
async function verifyCountsToolbar() {
  verifyBusy.value = true
  try {
    await verifyCounts()
  } catch (e: any) {
    message.error(e?.message || '核对失败')
  } finally {
    verifyBusy.value = false
  }
}

/**
 * **清空当前租户的同步数据**（开发阶段用，`scope=all`）。
 *
 * <p>为什么需要它：重跑同步时上一轮的脏数据是**叠加**上去的 —— 「更新」只覆盖它
 * 写得到的列，错的编码、挂错的分类、多余的记录都会原地留下。开发阶段要的是
 * "从零开始"。用户口径（2026-10-15）：「点击以后就可以把当前租户同步的数据一次清库，
 * 不影响别的租户的数据」。</p>
 *
 * <p>`scope=all` 清四类：业务单据表、基础资料表、同步台账（sync_records/history）、
 * 以及**已下载的图片文件**。租户隔离由后端强制（不传 tenantIds 直接拒），
 * 前端永远带当前配置的 tenantId。</p>
 *
 * <p>两段式：先 dry_run 看"每张表多少行、多少张图"，确认后才真删 —— 这一步不可撤销。</p>
 */
async function purgeAll() {
  const cfg = selectedConfig.value
  if (!cfg) {
    message.warning('请先选择一条配置')
    return
  }
  const tid = (cfg as any).tenantId
  if (!tid) {
    message.warning('该配置没有租户信息，无法按租户清空')
    return
  }
  purgeBusy.value = true
  try {
    // ① 预览：只报数，不删任何东西
    const plan: any = await request.post('/v1/sync-config/purge', {
      scope: 'all', dryRun: true, tenantIds: [tid],
    })
    if (!plan?.success) {
      message.error(plan?.message || '预览失败')
      return
    }
    const rows = (Array.isArray(plan.tables) ? plan.tables : [])
      .filter((r: any) => (r.rows || 0) > 0)
    const detail = rows.map((r: any) => `${r.table}\t${r.rows}`).join('\n')
    // 有表统计不了必须说出来：这些表清不到，且原因往往只有一行字（表不存在/权限/锁）。
    // 早先这里把 skipped 整个丢掉，界面上只剩一个"将删除 N 行"，出事时无从判断（2026-10-16）。
    const skipped = Array.isArray(plan.skipped) ? plan.skipped : []
    if (skipped.length) {
      const why = skipped.slice(0, 3)
        .map((s: any) => `${s.table}：${String(s.error || '').split('\n')[0]}`)
        .join('；')
      message.warning(`有 ${skipped.length} 张表无法统计（不会被清理）：${why}`
        + (skipped.length > 3 ? ' …' : ''), 8)
    }

    // ② 确认
    const ok = await new Promise<boolean>((resolve) => {
      Modal.confirm({
        title: '确认清空同步数据？',
        width: 560,
        okText: '确认清空',
        okType: 'danger',
        cancelText: '取消',
        content: h('div', [
          h('p', `租户 ${tid}：将删除 ${plan.totalRows || 0} 行（业务+基础资料+同步台账），`
            + '以及该租户已下载的全部商品图片文件。'),
          h('p', { style: 'color: var(--danger-500)' }, '此操作不可撤销；其它租户的数据不受影响。'),
          h('pre', {
            style: 'max-height: 260px; overflow: auto; font-size: 12px; margin-top: 8px',
          }, detail || '（当前没有可清的数据）'),
        ]),
        onOk: () => resolve(true),
        onCancel: () => resolve(false),
      })
    })
    if (!ok) return

    // ③ 执行
    const res: any = await request.post('/v1/sync-config/purge', {
      scope: 'all', dryRun: false, confirm: 'PURGE', tenantIds: [tid],
    })
    // 有表没清干净时引擎会返回 success=false（见 api_server 的 purge_business_data）——
    // 不能再说"可以重新开始同步了"，那会让用户带着没清掉的脏数据重跑。
    if (res?.success) {
      message.success(`已清空 ${res.totalDeleted || 0} 行 + ${res.imagesDeleted || 0} 个图片文件`
        + '，可以重新开始同步了')
      await loadSyncHistory()
      await loadConfigs()
    } else {
      const bad = Array.isArray(res?.skipped) ? res.skipped : []
      const why = bad.slice(0, 3)
        .map((s: any) => `${s.table}：${String(s.error || '').split('\n')[0]}`)
        .join('；')
      message.error((res?.message || '清空失败')
        + (res?.partial ? `（已清理 ${res.totalDeleted || 0} 行，属部分成功）` : '')
        + (why ? `｜${why}${bad.length > 3 ? ' …' : ''}` : ''), 10)
    }
  } catch (e: any) {
    message.error(e?.message || '清空失败')
  } finally {
    purgeBusy.value = false
  }
}
const purgeBusy = ref(false)

const verifyBusy = ref(false)

/**
 * **暂停 / 继续**同步。
 *
 * 用户口径（2026-10-15）：「能不能有暂停同步功能！比如当前新开发的功能不重启应用不上，
 * 重启会不会丢失或者损坏当前的同步节奏」。
 *
 * 语义（用户 2026-10-15，两句话合起来才完整）：
 *   ①「把当前正在同步的单据**完整同步并走完所有流程**，但**剩下的记录以后就不再同步**」
 *      ⇒ 停点在**页边界**：一页里所有单据（含明细、图片、业务表）都处理完才停，
 *        不会撂下一个处理到一半的单据；本次到此为止。
 *   ②「要**记录暂停点信息**…**保证重启以后续传**」
 *      ⇒ 进度落库，**重启后点「立即同步」从暂停点接着跑**。
 * 合起来：暂停 = 优雅停车 + 记断点。所以"重启应用加载新代码"是安全的。
 */
async function togglePause(pause: boolean) {
  pauseBusy.value = true
  try {
    const res: any = await request.post(`/v1/sync-config/engine/${pause ? 'pause' : 'resume'}`)
    if (res?.success) {
      // 以引擎回读的值为准（它才是真源），拿不到才用本次意图
      syncPaused.value = typeof res.paused === 'boolean' ? res.paused : pause
      message.success(res?.message || (pause ? '已请求暂停' : '已继续'))
    } else {
      message.error(res?.message || '操作失败')
    }
  } catch (e: any) {
    message.error(e?.message || '操作失败')
  } finally {
    pauseBusy.value = false
  }
}

/**
 * 引擎是否处于暂停态。
 *
 * ⚠️ 初值 false 只是"还没问到引擎"，真值由 `loadEngineStatus()` 回读。
 * 这里原先从不回读，于是**暂停后刷新页面就再也点不到「继续」**：
 * 按钮文案由本值决定（`v-if="!syncPaused"` → 显示「暂停同步」），
 * 恒为 false 就等于永远只显示「暂停同步」，点它只会重复暂停。
 *
 * 注：暂停标志在引擎侧是**进程内存**（`core/pipeline.py` 明确如此设计：
 * 重启后点同步不能被旧标志挡住），所以引擎按需起停后它自然会回到 false ——
 * 那时显示的「暂停同步」是对的，断点在库里，点「立即同步」即续传。
 */
const syncPaused = ref(false)
const pauseBusy = ref(false)

/**
 * 速率输入框的值（请求/秒）。
 *
 * ⚠️ 5 只是**引擎没在跑时的兜底显示**，不是"当前速率"——引擎在跑时由
 * `loadEngineStatus()` 从后端（后端再从引擎）回读真值。原先这里写死 5 且从不回读，
 * 于是刷新后永远显示 5，用户读到的是「我改的速率没了」
 * （2026-10-16 实报：「修改以后应用，重新加载还是原来的硬编码速率」）。
 */
const syncRps = ref(5)
const rateBusy = ref(false)

/**
 * **运行时**改速率（不中断正在跑的同步）。
 *
 * 用户口径（2026-10-15）：「可以动态么！」—— 速率是看对方脸色调的，
 * 而这条反馈只能来自跑的过程中：嫌久就快一点、对方吃力就慢一点。
 */
async function applyRate() {
  const rps = Number(syncRps.value)
  if (!rps || rps <= 0) {
    message.warning('速率要大于 0')
    return
  }
  rateBusy.value = true
  try {
    const res: any = await request.post(`/v1/sync-config/engine/rate?rps=${rps}`)
    if (res?.success) {
      // appliedTo=0 不是失败：当时没有正在跑的同步，速率已存进引擎，
      // 下一个令牌桶（= 下一次同步）就按它走。早先这条也提示"作用于 0 个令牌桶"，
      // 读起来像没干活，用户自然以为没生效。
      const applied = Number(res.appliedTo) || 0
      message.success(applied > 0
        ? `速率已改为 ${res.rps} 请求/秒（作用于 ${applied} 个令牌桶，立即生效）`
        : `速率已存为 ${res.rps} 请求/秒；当前没有正在跑的同步，下次同步按它走`)
    } else {
      message.error(res?.message || '调整失败')
    }
  } catch (e: any) {
    message.error(e?.message || '调整失败')
  } finally {
    rateBusy.value = false
  }
}

/** 该平台是否已经配置过（"可同步平台"清单里用来标"未配置"） */
function isPlatformConfigured(systemCode: string): boolean {
  return configs.value.some(c => c.sourceType === systemCode)
}

/** 点选"可同步平台"：已配置 → 选中看详情；未配置 → 进配置抽屉并预选该平台 */
function onPickPlatform(s: any) {
  const cfg = configs.value.find(c => c.sourceType === s.systemCode)
  if (cfg) {
    selectedConfigKeys.value = [cfg.id]
    selectedConfig.value = cfg
    return
  }
  showCreateConfig()
  configForm.sourceType = s.systemCode
  // 与手动切换来源同一口径（显示名 + 单据类型默认全选）
  onSourceChange(s.systemCode)
}

/**
 * 停止同步引擎 —— 按需使用的"下车"动作。
 *
 * 引擎不在跑时后端直接返回成功（幂等），所以这里不用先查状态。
 * 停止走的是引擎的**优雅退出**（关调度器、断连接池），不是 kill。
 */
/**
 * 空闲态的「停止同步」入口：先实时确认一次引擎是否真的有作业。
 *
 * 按钮的 v-if 用的是 5 秒轮询结果，可能刚好在“轮询说空闲、实际刚起作业”
 * 的窗口里；直接停会绕过确认。这里再查一次 active，有作业就补弹确认框。
 */
async function requestStop() {
  await loadEngineActive()
  if (!engineHasActiveJob.value) {
    await stopEngine()
    return
  }
  Modal.confirm({
    title: '当前有同步正在执行',
    content: '停止会中断正在跑的同步（已落库的数据不会丢）；同步配置与同步历史都会保留。确定停止？',
    okText: '停止',
    cancelText: '取消',
    onOk: () => stopEngine(),
  })
}

async function stopEngine() {
  engineBusy.value = true
  try {
    const res: any = await request.post('/v1/sync-config/engine/stop')
    // 引擎是"延迟 0.5s 再退"的，稍等再回读状态 —— 否则立刻查会显示成"还在跑"
    await new Promise(r => setTimeout(r, 800))
    await loadEngineStatus()
    message.success(res?.message || '同步引擎正在停止')
  } catch (e: any) {
    message.error(e?.message || '停止失败')
    await loadEngineStatus()
  } finally {
    engineBusy.value = false
  }
}

/**
 * 页面级「更新全部」——所有已启用单据类型逐类补本地遗漏 + 增量拉新，
 * 最后再跑基础资料增量（最近 24h 成功过的项会跳过）。
 *
 * 引擎异步执行、立即返回 jobId，所以按钮不会等到跑完；稍后刷新同步历史看结果。
 */
async function updateAll(cfg: any) {
  if (!cfg) return
  // 引擎全局单飞：已知有作业在跑就直接提示，不再发一次注定被拒的请求。
  if (engineHasActiveJob.value) {
    message.warning('引擎正在执行其它同步作业，请等待当前作业完成')
    void loadEngineActive()
    return
  }
  updateAllBusy.value = true
  try {
    const res: any = await request.post(`/v1/sync-config/${cfg.id}/update-all`)
    if (res?.success === false) {
      const text = res?.message || '更新启动失败'
      if (String(text).includes('其它同步作业')) {
        message.warning(text)
        await loadEngineActive()
      } else {
        message.error(text)
      }
      return
    }
    message.success(res?.message || '更新已启动：正在补本地遗漏并增量拉取新数据')
    // 作业在后台跑，HTTP 请求一返回按钮就会恢复；主动回读 active 让它保持置灰。
    setTimeout(loadEngineActive, 800)
    if (res?.jobId) {
      // 以引擎 job.status 为唯一完成判据；完成时 watchSyncJob 会弹提示并刷新历史。
      await watchSyncJob(res.jobId, '更新全部')
    } else {
      setTimeout(() => loadConfigs(), 15000)
    }
  } catch (e: any) {
    const text = e?.message || '更新启动失败'
    if (String(text).includes('其它同步作业')) {
      message.warning(text)
      await loadEngineActive()
    } else {
      message.error(text)
    }
  } finally {
    updateAllBusy.value = false
  }
}

async function syncNow(cfg: any) {
  // 双保险：按钮已置灰，这里再挡一次（例如列表数据还没刷新）
  if (!hasCredentials(cfg)) {
    message.warning('尚未配置同步账号与口令，请先在「同步配置」里填写并保存')
    return
  }
  if (engineHasActiveJob.value) {
    message.warning('引擎正在执行其它同步作业，请等待当前作业完成')
    void loadEngineActive()
    return
  }
  // 同一时段多个租户跑**同一个外链平台**时，提示后起的那个（用户口径 2026-10-15）：
  // 各租户账号不同、本可并行，但都从**同一个出口 IP** 出去 —— 平台按 IP 限流时会被前面那个拖。
  try {
    const active: any = await request.get('/v1/sync-config/engine/active')
    const others = (Array.isArray(active) ? active : []).filter(
      (a: any) => a.sourceType === cfg.sourceType && String(a.configId) !== String(cfg.id),
    )
    if (others.length > 0) {
      const goOn = await new Promise<boolean>((resolve) => {
        Modal.confirm({
          title: '该平台当前有其它租户正在同步',
          content: `检测到还有 ${others.length} 个租户正在同步「${cfg.sourceType}」平台。`
            + '你们从同一个出口 IP 访问该平台，若平台按 IP 限流，本次同步可能变慢甚至失败。仍要继续吗？',
          okText: '仍然继续',
          cancelText: '稍后再试',
          onOk: () => resolve(true),
          onCancel: () => resolve(false),
        })
      })
      if (!goOn) return
    }
  } catch {
    // 查询失败**不阻断**：这只是个提示，不该因为它挡住用户开同步
  }

  syncingId.value = cfg.id
  try {
    // force 不传 = false：**上次已完整同步过的类型会被跳过**，不会重复拉一遍
    //（用户口径 2026-10-15：「前面批次同步过的不能再重复同步」）。要重拉某一类，
    // 到「同步历史」点该行的「重跑」。
    const res = await request.post(`/v1/sync-config/${cfg.id}/sync?syncType=full`)
    if (res?.success) {
      message.success(cfg.verifyLimit > 0
        ? `验证同步已启动（每类单据最多 ${cfg.verifyLimit} 条），请稍后在「同步历史」查看结果`
        : '同步任务已启动；「同步历史」里标「已跳过（上次已同步）」的类型表示本次没有重复拉，'
          + '如需重拉请点该行的「重跑」。基础资料 24 小时内同步过的项也会自动跳过，'
          + '要强制刷新某一类请点该行「同步此项」')
      setTimeout(() => loadConfigs(), 3000)
      setTimeout(loadEngineActive, 800)
    } else {
      const text = res?.message || '触发同步失败'
      if (String(text).includes('其它同步作业')) {
        message.warning(text)
        await loadEngineActive()
      } else {
        message.error(text)
      }
    }
  } catch (e: any) {
    const text = e?.message || '触发同步失败'
    if (String(text).includes('其它同步作业')) {
      message.warning(text)
      await loadEngineActive()
    } else {
      message.error(text)
    }
  } finally {
    syncingId.value = null
  }
}

/** 启用/停用同步：迁移完成后可停用，停用即不再定时同步也不再接受手动触发 */
async function toggleStatus(cfg: any) {
  const enabled = cfg.status !== 1
  try {
    await request.post(`/v1/sync-config/${cfg.id}/toggle?enabled=${enabled}`)
    message.success(enabled ? '已启用同步' : '已停用同步，不会再从外部平台拉取数据')
    await loadConfigs()
    selectedConfig.value = configs.value.find((c: any) => c.id === cfg.id) || null
  } catch (e: any) {
    message.error(e?.message || '操作失败')
  }
}

async function loadFieldMappings() {
  if (!selectedMappingConfig.value || !selectedBillType.value) return
  mappingLoaded.value = false
  try {
    const res = await request.get(
      `/v1/sync-config/${selectedMappingConfig.value.id}/field-mappings/${selectedBillType.value}`
    )
    mappingRows.value = (Array.isArray(res) ? res : []).map((m: any) => ({
      id: m.id,
      sourceField: m.sourceField || '',
      sourceLabel: m.sourceLabel || '',
      targetField: m.targetField || '',
      targetLabel: m.targetLabel || '',
      transformType: m.transformType || 'direct',
      transformRule: m.transformRule || '',
      defaultValue: m.defaultValue || '',
      required: !!m.required,
      status: m.status ?? 1,
    }))
    mappingLoaded.value = true
  } catch (e) {
    // 静默清空 + 下游「保存」是全量覆盖 ⇒ 用户会在不知情下把服务端映射清空，必须显式报错并锁住保存
    console.error('[外链同步] 加载字段映射失败', e)
    mappingRows.value = []
    mappingLoaded.value = false
    message.error('加载字段映射失败，请重试（未加载成功前不允许保存，以免覆盖服务端配置）')
  }
}

function filterOption(input: string, option: any) {
  return option.label.toLowerCase().includes(input.toLowerCase())
}

function onLocalFieldChange(record: any) {
  const opt = localFieldOptions.value.find(f => f.value === record.targetField)
  if (opt) record.targetLabel = opt.label
}

function onExternalFieldChange(record: any) {
  const opt = externalFieldOptions.value.find(f => f.value === record.sourceField)
  if (opt) record.sourceLabel = opt.label
}

let mappingSeq = 0
function showCreateMapping() {
  mappingRows.value.push({
    id: `new_${++mappingSeq}`,
    sourceField: '',
    sourceLabel: '',
    targetField: '',
    targetLabel: '',
    transformType: 'direct',
    transformRule: '',
    defaultValue: '',
    required: false,
    status: 1,
  })
}

function deleteMapping(record: any, index: number) {
  mappingRows.value.splice(index, 1)
}

function toggleMappingStatus(record: any, checked: boolean) {
  record.status = checked ? 1 : 0
}

function onMappingRowSelect(keys: number[]) {
  selectedMappingRows.value = keys
}

async function batchSaveMappings() {
  if (!selectedMappingConfig.value || !selectedBillType.value) return
  // 提交前守卫：本接口是全量覆盖语义，未成功加载过就提交 = 把服务端映射清空
  if (!mappingLoaded.value) {
    message.error('字段映射尚未成功加载，已禁止保存（避免覆盖服务端已有配置）。请重新选择后重试。')
    return
  }
  mappingSaving.value = true
  try {
    const payload = mappingRows.value.map((r, idx) => ({
      id: typeof r.id === 'number' ? r.id : undefined,
      sourceConfigId: selectedMappingConfig.value.id,
      billType: selectedBillType.value,
      sourceField: r.sourceField,
      sourceLabel: r.sourceLabel,
      targetField: r.targetField,
      targetLabel: r.targetLabel,
      transformType: r.transformType,
      transformRule: r.transformRule,
      defaultValue: r.defaultValue,
      required: r.required,
      status: r.status,
      sortOrder: idx,
    }))
    const res = await request.post(
      `/v1/sync-config/${selectedMappingConfig.value.id}/field-mappings/batch`,
      payload
    )
    message.success('保存成功')
    mappingRows.value = (Array.isArray(res) ? res : []).map((m: any) => ({
      id: m.id,
      sourceField: m.sourceField || '',
      sourceLabel: m.sourceLabel || '',
      targetField: m.targetField || '',
      targetLabel: m.targetLabel || '',
      transformType: m.transformType || 'direct',
      transformRule: m.transformRule || '',
      defaultValue: m.defaultValue || '',
      required: !!m.required,
      status: m.status ?? 1,
    }))
  } catch (e: any) { message.error(e?.message || '保存失败') }
  finally { mappingSaving.value = false }
}

async function initFromTemplate() {
  if (!selectedMappingConfig.value || !selectedBillType.value) return
  templateLoading.value = true
  try {
    const res = await request.post(
      `/v1/sync-config/${selectedMappingConfig.value.id}/field-mappings/init-template`,
      null,
      { params: { billType: selectedBillType.value } }
    )
    message.success('已从模板初始化')
    mappingRows.value = (Array.isArray(res) ? res : []).map((m: any) => ({
      id: m.id,
      sourceField: m.sourceField || '',
      sourceLabel: m.sourceLabel || '',
      targetField: m.targetField || '',
      targetLabel: m.targetLabel || '',
      transformType: m.transformType || 'direct',
      transformRule: m.transformRule || '',
      defaultValue: m.defaultValue || '',
      required: !!m.required,
      status: m.status ?? 1,
    }))
  } catch (e: any) { message.error(e?.message || '初始化失败') }
  finally { templateLoading.value = false }
}

function handleError(err: any) { console.warn('[ErrorBoundary]', err) }

// ── 同步历史 ──
const selectedHistoryConfigKeys = ref<string[]>([])
const selectedHistoryConfig = ref<any>(null)
const historyRows = ref<any[]>([])
const historyLoading = ref(false)

/** 同步历史同样分页：一次全量会写 30+ 条记录，分页让表格轻快些 */
const historyPagination = {
  pageSize: 50,
  showSizeChanger: true,
  pageSizeOptions: ['20', '50', '100'],
  showTotal: (total: number) => `共 ${total} 条`,
}

const historyColumns = [
  { title: '同步时间', dataIndex: 'startTime', key: 'startTime', width: 160 },
  { title: '同步类型', key: 'syncType', width: 80, align: 'center' as const },
  { title: '数据类别', key: 'billType', width: 100 },
  { title: '触发方式', key: 'triggerType', width: 80, align: 'center' as const },
  { title: '状态', key: 'status', width: 90, align: 'center' as const },
  { title: '耗时', key: 'duration', width: 80, align: 'center' as const },
  { title: '同步结果', key: 'records', width: 200 },
  { title: '错误信息', key: 'errorMessage', width: 200, ellipsis: true },
  { title: '操作', key: 'action', width: 140, align: 'center' as const },
]

function onHistoryConfigMenuClick({ key }: any) {
  const cfg = configs.value.find(c => c.id === key)
  selectedHistoryConfig.value = cfg
  loadSyncHistory()
}

async function loadSyncHistory() {
  if (!selectedHistoryConfig.value) return
  historyLoading.value = true
  try {
    const res = await request.get(`/v1/sync-history/config/${selectedHistoryConfig.value.id}`)
    historyRows.value = Array.isArray(res) ? res : []
  } catch (e) {
    historyRows.value = []
  } finally {
    historyLoading.value = false
  }
}

// ── 同步历史的**行级操作**（用户口径 2026-10-15：「表格里面应该有重启当条同步和
//    核对总数等操作按钮」；报障背景：「这种情况当条没有成功，不能点击重启当条同步吗」）──

/** 行内按钮的 loading 状态（按行 id 记，而不是一个全局布尔，避免两行互相闪） */
const historyBusyId = ref<any>(null)
const verifyRowId = ref<any>(null)
/** 「更新」（补本地遗漏 + 拉新数据）进行中 */
const updateBusyId = ref<any>(null)

/**
 * 行内主按钮的文案：**没跑完的「续传」、跑完了的「重跑」**。
 *
 * <p>两种语义对应引擎侧两条**不同**的路径，混用会让用户以为在重拉、实际在跳过：</p>
 * <ul>
 *   <li>`failed`（异常中断）/ `paused`（用户主动暂停）⇒ **有断点**，点「续传」**不带 force**，
 *       引擎从 `pages_fetched` 那一页接着往下跑，前面拉过的不重拉；</li>
 *   <li>其余（`success` 已完成 / `partial` 拉到底但有失败行 / `skipped` 上次被跳过）
 *       ⇒ 点「重跑」**带 force=true**，这一类从头重新拉一遍。</li>
 * </ul>
 */
function retryRowLabel(record: any): string {
  return record?.status === 'failed' || record?.status === 'paused' ? '续传' : '重跑'
}

/**
 * 重跑 / 续传**这一条**单据类型。
 *
 * <p>为什么必须限定单据类型：整批 28 类跑一遍要几小时，而用户要解决的往往只是
 * 「收款单那一条失败了」——「要能只重跑那一类，而不是把整批全跑一遍」（用户口径 2026-10-15）。</p>
 */
async function retryHistoryRow(record: any) {
  const cfg = selectedHistoryConfig.value
  if (!cfg) return
  const label = retryRowLabel(record)
  const force = label === '重跑'
  historyBusyId.value = record.id
  try {
    const res = await request.post(
      `/v1/sync-config/${cfg.id}/sync?syncType=full`
      + `&billTypes=${encodeURIComponent(record.billType)}&force=${force}`,
    )
    if (res?.success) {
      message.success(`已启动「${getBillTypeLabel(record.billType)}」的${label}，稍后刷新查看结果`)
      setTimeout(() => loadSyncHistory(), 3000)
    } else {
      message.error(res?.message || '触发失败')
    }
  } catch (e: any) {
    message.error(e?.message || '触发失败')
  } finally {
    historyBusyId.value = null
  }
}

/**
 * 「更新」—— **两步一次完成**：补本地遗漏 + 拉新数据，**不重灌历史**。
 *
 * 1. 引擎先用 `sync_records` 里已下载的原始 JSON 重放最新映射（修 status 等遗漏）；
 * 2. 再对同一单据类型跑增量同步，只拉水位之后的新增/变更。
 *
 * 与「重跑」的区别：重跑 = `syncType=full&force=true`，整类历史全部重拉。
 * 用户口径（2026-10-18）：「更新补本地数据遗漏和新数据」「这种应该叫更新，不是全量同步」。
 */
async function updateBillType(record: any) {
  const configId = record?.configId || selectedHistoryConfig.value?.id
  if (!configId) return
  if (engineHasActiveJob.value) {
    message.warning('引擎正在执行其它同步作业，请等待当前作业完成')
    void loadEngineActive()
    return
  }
  const label = `「${getBillTypeLabel(record.billType)}」更新`
  updateBusyId.value = record.id
  try {
    const res: any = await request.post(
      `/v1/sync-config/${configId}/update?billType=${encodeURIComponent(record.billType)}`)
    if (res?.success === false) {
      const text = res?.message || '更新失败'
      if (String(text).includes('其它同步作业')) {
        message.warning(text)
        await loadEngineActive()
      } else {
        message.error(text)
      }
      return
    }
    // 接口是**异步**的（本地补齐 20 万行要 1~2 分钟，不能同步返回）：
    // 立即返回 jobId，后台先补漏再增量拉新。
    message.success(`${label}已启动：正在补本地遗漏，随后增量拉取新数据`)
    if (res?.jobId) {
      await watchSyncJob(res.jobId, label)
    } else {
      setTimeout(() => loadSyncHistory(), 15000)
    }
  } catch (e: any) {
    const text = e?.message || '更新失败'
    if (String(text).includes('其它同步作业')) {
      message.warning(text)
      await loadEngineActive()
    } else {
      message.error(text)
    }
  } finally {
    updateBusyId.value = null
  }
}

/**
 * 基础资料**单项**同步（同步历史里 `master:<kind>` 行的「同步此项」）。
 *
 * `incremental=false` 是刻意的：用户点名要刷这一类，就必须真刷
 * （引擎只在**整档**调用时才按 TTL 跳过最近已成功的项）。
 */
async function syncMasterKind(record: any) {
  // 历史行自带 configId；没有选中配置时也能从行上取到，避免"点了没反应"
  const configId = record?.configId || selectedHistoryConfig.value?.id
  if (!configId) return
  const kind = String(record?.billType || '').replace(/^master:/, '')
  if (!kind) return
  historyBusyId.value = record.id
  try {
    const res: any = await request.post(
      `/v1/sync-config/${configId}/master?kinds=${encodeURIComponent(kind)}&incremental=false`)
    if (res?.success) {
      message.success(`已启动「${getBillTypeLabel(record.billType)}」同步，稍后刷新查看结果`)
      setTimeout(() => loadSyncHistory(), 3000)
    } else {
      message.error(res?.message || '触发失败')
    }
  } catch (e: any) {
    message.error(e?.message || '触发失败')
  } finally {
    historyBusyId.value = null
  }
}

/** 只核**本行这一类**的「核对总数」（比工具栏整批核轻得多，见 verifyCounts 的说明） */
async function verifyHistoryRow(record: any) {
  const cfg = selectedHistoryConfig.value
  if (!cfg) return
  verifyRowId.value = record.id
  try {
    await verifyCounts(cfg, [String(record.billType)])
  } catch (e: any) {
    message.error(e?.message || '核对失败')
  } finally {
    verifyRowId.value = null
  }
}

/**
 * 「多久没有数据活动」的分钟数 —— 判断同步是否卡住的**唯一依据**。
 *
 * <p>⚠️ 刻意**不看跑了多久**：全量拉 20 万条本来就要跑几小时，按时长判会把正常同步
 * 误报成卡住（2026-10-15 的教训：一次同步跑了 20 小时，但它每分钟都在落数据，
 * 是慢不是卡）。只有"一段时间没有任何数据活动"才是真卡住。</p>
 *
 * <p>数据来自引擎每拉完一页盖的 `lastActivityAt`；老记录没有该值时回退 `startTime`。</p>
 */
function idleMinutes(record: any): number {
  const raw = record?.lastActivityAt || record?.startTime
  if (!raw) return 0
  const t = new Date(raw).getTime()
  if (Number.isNaN(t)) return 0
  return Math.max(0, Math.floor((Date.now() - t) / 60000))
}

/** 多久没有任何数据活动就认定卡住。引擎正常翻页间隔是秒级，10 分钟留足余量 */
const SYNC_STALL_MINUTES = 10

function historyStatusLabel(status: string, record?: any): string {
  if (status === 'success') return '成功'
  if (status === 'failed') return '失败'
  if (status === 'partial') return '部分成功'
  // **已跳过** = 这一类上次已完整同步过，本次全量不再重复拉（引擎 side 的口径：
  // 「前面批次同步过的不能再重复同步」）。不留这条痕的话，界面看起来就像该类型没跑。
  // 要重新拉一遍，点该行的「重跑」。
  if (status === 'skipped') return '已跳过（上次已同步）'
  const idle = idleMinutes(record)
  if (idle >= SYNC_STALL_MINUTES) return `疑似卡住（已 ${idle} 分钟无数据活动）`
  return idle > 0 ? `同步中（${idle} 分钟前还有数据）` : '同步中'
}

/**
 * 本次同步拉了**几页**。
 *
 * <p>为什么把它显示出来：它是判断"这次到底拉了多少"最诚实的信号。
 * 只拉 1 页 = 源系统第一页就返回完了（当页数不足一页时，引擎判定"没有下一页"）；
 * 而"源系统说总数就这么点"是**源系统的一面之词**，不能当作"已全量"。</p>
 *
 * <p>⚠️ 原实现用 `sourceTotal + recordsSynced` 直接下"已全量"结论，2026-10-15 实际误导过：
 * 604 销售订单源报 51 条、本地落 51 条 ⇒ 界面显示"已全量"，而用户明确说远不止这些。
 * 教训是：**能不下的结论就别下**，把客观量摆出来让人判断。</p>
 */
/**
 * 本次抓取的**时间窗**后缀。
 *
 * <p>用户口径（2026-10-15）：「日期间隔是多久」—— 窗口是判断"这次抓得全不全"的第一手信息：
 * **全量不带窗口**（不限起点，抓的是全部历史），**增量才带**（从上次成功时间起）。
 * 看到"不限窗口"就该知道这次是奔着全量去的；看到窗口，就能核这段有没有覆盖到。</p>
 */
function windowSuffix(record: any): string {
  const from = record?.syncFrom
  const to = record?.syncTo
  if (!from && !to) return ' · 不限窗口（全量）'
  const fmt = (v: any) => (v ? String(v).replace('T', ' ').slice(0, 10) : '今')
  return ` · 窗口 ${fmt(from)} ~ ${fmt(to)}`
}

function fetchPages(record: any): number {
  const n = Number(record?.pagesFetched)
  return Number.isFinite(n) && n > 0 ? n : 0
}

function historyStatusColor(status: string, record?: any): string {
  if (status === 'success') return 'green'
  if (status === 'failed') return 'red'
  if (status === 'partial') return 'orange'
  if (status === 'skipped') return 'default'
  return idleMinutes(record) >= SYNC_STALL_MINUTES ? 'red' : 'blue'
}

// ── 异常单据（同步死信）──

/**
 * 引擎的失败上限：`backend/sync-engine/config/__init__.py` 的 DEAD_LETTER_MAX_ATTEMPTS（默认 5），
 * 达到即从 pending 转 dead（不再自动重投）。这里只用于把「失败 3 次」显示成「3 / 5」，
 * 让「还差几次就放弃」一眼可见；真值仍以引擎为准。
 */
const DEAD_LETTER_MAX_ATTEMPTS = 5

const DEAD_LETTER_STATUS_LABEL: Record<string, string> = {
  pending: '待重投', retrying: '重投中', dead: '已放弃', resolved: '已恢复',
}
const DEAD_LETTER_STATUS_COLOR: Record<string, string> = {
  pending: 'orange', retrying: 'blue', dead: 'red', resolved: 'green',
}

const deadLetterRows = ref<any[]>([])
const deadLetterLoading = ref(false)
/** '' = 全部状态；其余为死信状态值（前端筛，避免为筛选多跑一次接口） */
const deadLetterStatusFilter = ref<string>('')
const retryingDeadLetterId = ref<number | null>(null)
const deadLetterDetailVisible = ref(false)
const deadLetterDetail = ref<any>(null)

const deadLetterStatusOptions = [
  { label: '全部状态', value: '' },
  { label: '待重投', value: 'pending' },
  { label: '重投中', value: 'retrying' },
  { label: '已放弃', value: 'dead' },
  { label: '已恢复', value: 'resolved' },
]

const deadLetterColumns = [
  { title: '状态', key: 'status', width: 90, align: 'center' as const },
  { title: '同步平台', key: 'configName', width: 160, ellipsis: true },
  { title: '数据类别', key: 'billType', width: 110 },
  { title: '单据号', key: 'billId', width: 150, ellipsis: true },
  { title: '失败次数', key: 'attempts', width: 90, align: 'center' as const },
  { title: '最后失败', key: 'lastAttemptAt', width: 160 },
  { title: '下次重试', key: 'nextRetryAt', width: 140 },
  { title: '错误信息', key: 'errorMessage', ellipsis: true },
  { title: '操作', key: 'action', width: 130, align: 'center' as const, fixed: 'right' as const },
]

const deadLetterPagination = {
  pageSize: 20,
  showSizeChanger: true,
  pageSizeOptions: ['20', '50', '100'],
  showTotal: (total: number) => `共 ${total} 条`,
}

const filteredDeadLetterRows = computed(() => {
  if (!deadLetterStatusFilter.value) return deadLetterRows.value
  return deadLetterRows.value.filter(r => r.status === deadLetterStatusFilter.value)
})

/** 未恢复（待重投 + 已放弃）的条数 —— 这是 tab 角标，也是「有没有东西要处理」的信号 */
const deadLetterUnresolvedCount = computed(() =>
  deadLetterRows.value.filter(r => r.status !== 'resolved').length,
)

async function loadDeadLetters() {
  deadLetterLoading.value = true
  try {
    const res = await request.get('/v1/sync-dead-letter', { limit: 500 })
    deadLetterRows.value = Array.isArray(res) ? res : []
  } catch (e) {
    deadLetterRows.value = []
  } finally {
    deadLetterLoading.value = false
  }
}

function deadLetterStatusLabel(status?: string | null): string {
  if (!status) return '-'
  return DEAD_LETTER_STATUS_LABEL[status] || status
}

function deadLetterStatusColor(status?: string | null): string {
  return (status && DEAD_LETTER_STATUS_COLOR[status]) || 'default'
}

/** 死信表是**跨平台**的，单据类型名必须按「该行所属平台」的注册表解析（不能复用 getBillTypeLabel，它取的是当前选中平台） */
function deadLetterBillTypeLabel(record: any): string {
  if (!record?.billType) return '-'
  const cfg = configs.value.find(c => c.id === record.configId)
  return cfg ? billTypeName(cfg.sourceType, record.billType) : record.billType
}

/** 配置 id → 平台显示名（找不到时退回 #id，而不是显示空白） */
function configDisplayName(configId?: number | null): string {
  if (!configId) return '-'
  const cfg = configs.value.find(c => c.id === configId)
  return cfg ? (cfg.displayName || getSystemName(cfg.sourceType)) : `#${configId}`
}

function fmtDeadLetterTime(v?: string | null): string {
  if (!v) return '-'
  return String(v).replace('T', ' ').slice(0, 19)
}

function showDeadLetterDetail(record: any) {
  deadLetterDetail.value = record
  deadLetterDetailVisible.value = true
}

async function retryDeadLetter(record: any) {
  retryingDeadLetterId.value = record.id
  try {
    const res: any = await request.post(`/v1/sync-dead-letter/${record.id}/retry`)
    // 后端如实回执：requeued=已重新入队；dispatched=是否已立即投递给引擎。
    // 投递 ≠ 同步 —— 引擎异步搬数据，所以这里只报「已投递」。
    if (res?.requeued) {
      if (res.dispatched) message.success(res.message || '已重新入队并投递给同步引擎')
      else message.warning(res.message || '已重新入队；引擎会在下个调度周期自动重试')
    } else {
      message.error(res?.message || '重投失败')
    }
    await loadDeadLetters()
  } catch (e: any) {
    message.error(e?.message || '重投失败')
  } finally {
    retryingDeadLetterId.value = null
  }
}

onMounted(async () => {
  // 来源清单必须先加载：单据类型与数据集合分组都从它派生
  await loadSources()
  await loadConfigs()
  // 死信也要在挂载时取一次：它是「异常单据」tab 的**角标**，
  // 不取的话用户在别的 tab 上就看不到「有东西失败着」。
  await loadDeadLetters()
  // 引擎全局单飞：轮询 active 列表，有作业在跑时禁用重复触发按钮。
  await loadEngineActive()
  engineActiveTimer = setInterval(loadEngineActive, 5000)
})

onUnmounted(() => {
  if (engineActiveTimer !== null) {
    clearInterval(engineActiveTimer)
    engineActiveTimer = null
  }
  stopSyncJobWatch()
})
</script>

<style scoped>
.page-header { display: flex; justify-content: space-between; align-items: flex-start; }
.page-header-left { flex: 1; }
.page-title { margin: 8px 0 4px; font-size: 20px; font-weight: 600; }
.page-desc { margin: 0; color: var(--text-3); font-size: 13px; }
.form-tip { margin-left: 8px; color: var(--text-3); font-size: 12px; }
.password-state {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
  margin-top: 6px;
}
.password-state .form-tip { margin-left: 0; }

.main-tabs { margin-top: 16px; }

.master-detail-layout {
  display: flex;
  gap: 16px;
  min-height: 600px;
}

.sidebar {
  width: 240px;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: var(--surface-sunken);
}

.sidebar-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 12px 16px;
  border-bottom: 1px solid var(--border-subtle);
  background: var(--surface);
}

.sidebar-title { font-weight: 600; font-size: 14px; }

.menu-item-content {
  display: flex;
  align-items: center;
  gap: 8px;
}

.menu-item-text { flex: 1; }

.detail-panel {
  flex: 1;
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  padding: 20px;
  background: var(--surface);
}

.config-detail .detail-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 16px;
}

.config-detail .detail-header h3 { margin: 0; font-size: 18px; }

.mapping-detail { min-height: 500px; }

/*
 * 表格滚动区：限高 + 双向滚动，且**只在表格区域内滚**（不带动整页）。
 * 之所以不用 antd 的 :scroll —— 见模板里的注释：它会把表头 th 宽度算成 0。
 */
.table-scroll-area {
  max-height: 520px;
  overflow: auto;
}
/* 表头吸顶：a-table 回退分支用 th，vxe 分支的表头本来就是独立 wrapper，这里补底色 */
.table-scroll-area .ant-table-thead > tr > th,
.table-scroll-area .vxe-table .vxe-header--column {
  position: sticky;
  top: 0;
  z-index: 2;
  background: var(--surface-sunken);
}

.mapping-toolbar {
  display: flex;
  justify-content: flex-end;
  padding: 12px 0;
  border-bottom: 1px solid var(--border-subtle);
  margin-bottom: 12px;
}

.domain-selector {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 0 12px;
  border-bottom: 1px solid var(--border-subtle);
  margin-bottom: 4px;
}

.domain-label {
  font-size: 14px;
  font-weight: 500;
  color: var(--text-1);
  white-space: nowrap;
}

.error-text {
  color: var(--danger-500);
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 180px;
  display: inline-block;
}

.history-detail .detail-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 16px;
}
.history-detail .detail-header h3 { margin: 0; font-size: 18px; }

/* ── 异常单据（同步死信）── */
.dead-letter-panel .detail-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
  margin-bottom: 12px;
}
.dead-letter-panel .detail-header h3 { margin: 0 0 4px; font-size: 18px; }
.panel-desc {
  margin: 0;
  max-width: 720px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-3);
}
.dead-letter-tip { margin-bottom: 12px; }
/* 角标要贴着文字，而不是被 tab 的 padding 推远 */
.dead-letter-tab-badge { margin-left: 6px; }

.dead-letter-detail-block { margin-top: 16px; }
.dead-letter-detail-title {
  margin-bottom: 6px;
  font-size: 13px;
  font-weight: 600;
  color: var(--text-1);
}
.dead-letter-pre {
  max-height: 220px;
  margin: 0;
  padding: 8px 12px;
  overflow: auto;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-2);
  white-space: pre-wrap;
  word-break: break-all;
  background: var(--surface-sunken);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-xs);
}
.dead-letter-fingerprint {
  font-family: Consolas, Menlo, monospace;
  font-size: 12px;
  color: var(--text-3);
  word-break: break-all;
}
</style>
