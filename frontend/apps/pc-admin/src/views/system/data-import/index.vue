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
            <!-- 服务在线 ≠ 有任务在跑：两个状态必须分开显示，
                 否则用户会以为“运行中”就是正在搬数据（2026-12-06 实报）。 -->
            <a-tag :color="syncServiceRunning ? 'green' : 'default'">
              {{ syncServiceRunning ? '同步服务：在线' : '同步服务：已停止' }}
            </a-tag>
            <!--
              本地中转同步（本地 HTTP CONNECT 代理）：
                开 = 同步引擎先连本机 127.0.0.1:7891 那个 Docker 中转出网；
                关 = 直连（调后端 enabled=false）。
              ⚠️ 开关是**受控**的（:checked 绑 relayEnabled），失败时不会骗人地显示为开。
            -->
            <a-tag :color="relayTagColor">
              {{ relayTagText }}
            </a-tag>
            <span style="margin-left: 8px; color: var(--text-3)">本地中转同步</span>
            <a-switch
              :checked="relayEnabled"
              :loading="relayBusy"
              size="small"
              checked-children="开"
              un-checked-children="关"
              @change="onRelayToggle"
            />
            <a-tag v-if="engineHasActiveJob" color="processing">
              正在同步（{{ engineActiveConfigs.length }} 个平台）
            </a-tag>
            <!-- 正在跑的异步任务：一轮是否结束以引擎 job.status 为准（见 watchSyncJob） -->
            <a-tag v-if="syncJobText" color="processing">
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
                    <!--
                      按**配置**暂停 / 继续（不是引擎级）。
                      工具条那个「暂停同步」停的是整个引擎，一个租户跑多个平台时会把别的平台一起停住；
                      这里只停自己这条：跑完当前页才停，断点保留，继续后从断点续传。
                    -->
                    <a-button
                      v-if="!isConfigPaused(selectedConfig)"
                      size="small"
                      :loading="configPauseBusyId === selectedConfig.id"
                      @click="toggleConfigPause(selectedConfig, true)"
                    >
                      <template #icon>
                        <PauseCircleOutlined />
                      </template>
                      暂停此配置
                    </a-button>
                    <a-button
                      v-else
                      size="small"
                      type="primary"
                      ghost
                      :loading="configPauseBusyId === selectedConfig.id"
                      @click="toggleConfigPause(selectedConfig, false)"
                    >
                      <template #icon>
                        <PlayCircleOutlined />
                      </template>
                      继续此配置
                    </a-button>
                    <!--
                      取消当前任务：任务已经跑起来（或卡住）时的「强行下车」。
                      jobId 从 `/engine/active` 或正在跟踪的作业里取；取不到就引导去「任务运行」页 ——
                      引擎是全局单飞的，盲发一个空 jobId 后端也无从取消。
                    -->
                    <a-button
                      v-if="engineHasActiveJob"
                      size="small"
                      danger
                      :loading="cancelJobBusy"
                      @click="cancelCurrentJob()"
                    >
                      <template #icon>
                        <StopOutlined />
                      </template>
                      取消当前任务
                    </a-button>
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
                        : (hasCredentials(selectedConfig) ? '' : (selectedConfig.credentialError || '尚未配置同步账号与口令，填好之后才能同步'))"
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
                <a-alert
                  v-if="selectedConfig.credentialValid === false"
                  type="error"
                  show-icon
                  style="margin-bottom: 12px"
                  :message="selectedConfig.credentialError || '同步账号或口令不可用'"
                  description="请点「编辑」重新填写登录账号和密码并保存；旧密码无法解密时，留空不会恢复。"
                />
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
          <!--
            字段映射已切到 v2 组件（方案 + 草稿/已发布 + 校验/预览）：
            旧的内联实现直接读写 `sync_field_mapping`（config_id = 0），
            无法表达草稿、版本与回滚，逐行行内编辑也很容易误改全租户共用的那份。
          -->
          <SyncMappingPanel
            :platforms="mappingPlatforms"
            :bill-types="pendingMappingBillTypes"
            :initial-source-type="pendingMappingSourceType"
          />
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
                    @click="loadSyncHistory()"
                  >
                    <template #icon>
                      <ReloadOutlined />
                    </template>
                    刷新
                  </a-button>
                </div>
                <!--
                  筛选条：时间范围 / 状态 / 单据类型。
                  ⚠️ 只有「第一页 + 无任何筛选」时才允许 5 秒静默刷新 —— 否则用户翻到第 3 页、
                  或按失败状态过滤时表格会被定时刷新拽回第一页/全量，等于打断操作。
                -->
                <div class="history-filter-bar">
                  <a-range-picker
                    v-model:value="historyFilters.range"
                    size="small"
                    value-format="YYYY-MM-DD"
                    :placeholder="['开始日期', '结束日期']"
                    style="width: 240px"
                    @change="onHistoryFilterChange"
                  />
                  <a-select
                    v-model:value="historyFilters.status"
                    size="small"
                    style="width: 140px"
                    :options="HISTORY_STATUS_OPTIONS"
                    @change="onHistoryFilterChange"
                  />
                  <a-select
                    v-model:value="historyFilters.billType"
                    size="small"
                    style="width: 200px"
                    :options="historyBillTypeOptions"
                    allow-clear
                    show-search
                    option-filter-prop="label"
                    placeholder="全部单据类型"
                    @change="onHistoryFilterChange"
                  />
                  <a-button
                    size="small"
                    :disabled="!hasHistoryFilter"
                    @click="resetHistoryFilters"
                  >
                    重置
                  </a-button>
                  <span
                    v-if="hasHistoryFilter"
                    class="history-filter-tip"
                  >
                    已筛选，自动刷新已暂停
                  </span>
                </div>
                <div class="table-scroll-area">
                <ArVxeTable
                  :columns="historyColumns"
                  :data-source="historyRows"
                  :pagination="historyPagination"
                  size="small"
                  row-key="id"
                  :loading="historyLoading"
                  :scroll="{ x: 'max-content', y: 480 }"
                  @change="onHistoryTableChange"
                >
                  <template #bodyCell="{ column, record }">
                    <template v-if="column.key === 'status'">
                      <a-tag :color="historyStatusColor(record.status, record)">
                        {{ historyStatusLabel(record.status, record) }}
                      </a-tag>
                    </template>
                    <template v-if="column.key === 'startTime'">
                      {{ formatServerTime(record.startTime) }}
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
                        <!-- 有 errorMessage = 源端没有这个维度/前置未满足，本就不该写；
                             没有 = 核对过总数、本次未重复拉。两者文案不能混。 -->
                        <a-tag color="default">
                          <template v-if="record.errorMessage">本次未拉取 —— 见「错误信息」列的原因</template>
                          <template v-else>本次未拉取 —— 核对通过（源报告 {{ record.sourceTotal || '?' }} 条、已落库 {{ record.recordsSynced || 0 }} 条）</template>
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
                :pagination="false"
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

        <!--
          ────────────── iPaaS 控制台（5 个 Tab） ──────────────
          这些 Tab 的数据来自新接口 `/v1/sync-ipaas`，与老的 `sync-config` / `sync-history`
          链路并行：老的负责「配置 / 映射 / 导入」，新的负责「可观测（任务、错误、调度、连接器）」。
          ⚠️ 每个面板都用 v-if 懒加载：一进页面就把 5 个 Tab 的接口全打一遍，既慢又浪费。
        -->
        <a-tab-pane
          key="ipaas-overview"
          tab="总览"
        >
          <IpaasDashboard
            v-if="ipaasTabLoaded"
            @navigate="mappingIpaasNavigate"
          />
        </a-tab-pane>

        <a-tab-pane
          key="ipaas-connectors"
          tab="连接器"
        >
          <IpaasConnectors v-if="ipaasTabLoaded" />
        </a-tab-pane>

        <a-tab-pane
          key="ipaas-jobs"
          tab="任务运行"
        >
          <IpaasJobs
            v-if="ipaasTabLoaded"
            :configs="ipaasConfigOptions"
            @navigate="mappingIpaasNavigate"
          />
        </a-tab-pane>

        <a-tab-pane
          key="ipaas-errors"
          tab="错误队列"
        >
          <IpaasErrors
            v-if="ipaasTabLoaded"
            :configs="ipaasConfigOptions"
          />
        </a-tab-pane>

        <a-tab-pane
          key="ipaas-schedules"
          tab="调度"
        >
          <IpaasSchedules
            v-if="ipaasTabLoaded"
            @navigate="mappingIpaasNavigate"
          />
        </a-tab-pane>

        <!--
          ────────────── 运维诊断 ──────────────
          同步跑不动 / 数据对不上时，不登服务器也能定位：引擎就绪度、Schema 漂移、
          映射与配置的变更审计、删除对账（只告警不删数据）、本地列回填（默认 dry-run）。
          同样是懒挂载：这里一进就要打 4 个诊断接口，不该在外链同步页加载时就付这笔开销。
        -->
        <a-tab-pane
          key="ops"
          tab="运维诊断"
        >
          <SyncOpsPanel
            v-if="opsTabLoaded"
            ref="opsPanelRef"
            :configs="ipaasConfigOptions"
            :sources="sourceDetails"
          />
        </a-tab-pane>
      </PageTabs>

      <!-- 新建/编辑配置抽屉 -->
      <a-drawer
        :open="configDrawerVisible"
        :title="editingConfigId ? '编辑同步配置' : '新建同步配置'"
        width="600px"
        @close="closeConfigDrawer"
      >
        <!--
          后端校验未通过时的顶部汇总：有些错误挂不到具体表单项（字段名对不上 / 跨字段规则），
          只显示在字段下会漏掉，这里统一兜住。
        -->
        <a-alert
          v-if="configGeneralErrors.length"
          class="config-validate-alert"
          type="error"
          show-icon
          message="配置校验未通过，未提交保存"
        >
          <template #description>
            <ul class="config-validate-list">
              <li
                v-for="(err, i) in configGeneralErrors"
                :key="i"
              >
                {{ err }}
              </li>
            </ul>
          </template>
        </a-alert>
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
            v-bind="configFieldErrorProp('sourceType')"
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
            v-bind="configFieldErrorProp('displayName')"
          >
            <a-input
              v-model:value="configForm.displayName"
              placeholder="自定义显示名称"
            />
          </a-form-item>
          <a-form-item
            label="API 地址"
            name="baseUrl"
            v-bind="configFieldErrorProp('baseUrl')"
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
            v-bind="configFieldErrorProp('sourceUsername')"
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
            v-bind="configFieldErrorProp('sourcePassword')"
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
          <a-form-item
            label="同步频率(Cron)"
            v-bind="configFieldErrorProp('syncCron')"
          >
            <a-input
              v-model:value="configForm.syncCron"
              placeholder="0 2 * * *"
              :disabled="configForm.autoSyncEnabled !== 1 || syncWindowRows.length > 0"
            />
            <span class="form-tip">
              仅在「自动同步」开启、且未启用分时段时可编辑：<code>0 2 * * *</code> = 每天 02:00，<code>*/30 * * * *</code> = 每 30 分钟。
            </span>
          </a-form-item>
          <a-form-item label="心跳间隔(秒)">
            <a-input-number
              v-model:value="configForm.heartbeatInterval"
              :min="60"
              style="width: 100%"
            />
            <span class="form-tip">未启用分时段时的兜底间隔；启用分时段后以各时段的秒数为准。</span>
          </a-form-item>
          <a-form-item label="分时段自动同步">
            <div class="sync-window-editor">
              <a-switch
                :checked="syncWindowRows.length > 0"
                checked-children="开"
                un-checked-children="关"
                @change="toggleSyncWindows"
              />
              <span class="form-tip">
                开启后按当前时间落在哪个时段选择间隔（秒），不再使用 Cron；
                白天 30 秒、夜间 600 秒可分别设置。
              </span>
              <div
                v-if="syncWindowRows.length"
                class="sync-window-list"
              >
                <div
                  v-for="(row, idx) in syncWindowRows"
                  :key="idx"
                  class="sync-window-row"
                >
                  <a-time-picker
                    v-model:value="row.start"
                    format="HH:mm"
                    value-format="HH:mm"
                    style="width: 100px"
                  />
                  <span class="sync-window-sep">至</span>
                  <a-time-picker
                    v-model:value="row.end"
                    format="HH:mm"
                    value-format="HH:mm"
                    style="width: 100px"
                  />
                  <a-input-number
                    v-model:value="row.interval"
                    :min="10"
                    :max="86400"
                    :step="10"
                    style="width: 120px"
                  />
                  <span class="sync-window-unit">秒</span>
                  <a-button
                    type="link"
                    danger
                    size="small"
                    @click="removeSyncWindow(idx)"
                  >
                    <DeleteOutlined />
                  </a-button>
                </div>
                <a-button
                  type="dashed"
                  size="small"
                  @click="addSyncWindow"
                >
                  <PlusOutlined /> 添加时段
                </a-button>
                <span class="form-tip">
                  18:00 至 08:00 表示跨午夜；时段应覆盖全天，未覆盖的时间不会自动同步。
                </span>
              </div>
            </div>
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
          <a-form-item
            label="同步单据类型"
            v-bind="configFieldErrorProp('billTypes')"
          >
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
import { ref, reactive, onMounted, onUnmounted, computed, h, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import PageTabs from '@/components/PageTabs/PageTabs.vue'
import SyncMappingPanel from './components/SyncMappingPanel.vue'
// iPaaS 控制台（新接口 /v1/sync-ipaas）：五个面板各自独立，逻辑不塞进本页
import IpaasDashboard from './components/IpaasDashboard.vue'
import IpaasConnectors from './components/IpaasConnectors.vue'
import IpaasJobs from './components/IpaasJobs.vue'
import IpaasErrors from './components/IpaasErrors.vue'
import IpaasSchedules from './components/IpaasSchedules.vue'
// 运维诊断（引擎就绪 / Schema 漂移 / 审计 / 删除对账 / 本地回填）
import SyncOpsPanel from './components/SyncOpsPanel.vue'
import { message, Modal } from 'ant-design-vue'
import type { RuleObject } from 'ant-design-vue/es/form'
import {
  PlusOutlined, EditOutlined, DeleteOutlined, ReloadOutlined,
  ApiOutlined, CloudOutlined,
  SyncOutlined, PlayCircleOutlined, PauseCircleOutlined, StopOutlined,
} from '@ant-design/icons-vue'
import request from '@/utils/request'
import { normalizePage, syncOpsApi } from '@/api/syncOps'

// ── 主Tab ──
/**
 * 页签顺序按「配置 → 可观测」推进：
 *   前四个是老的配置/映射/历史/死信链路，中间五个是 iPaaS 控制台（新接口 /v1/sync-ipaas），
 *   最后一个是运维诊断（引擎就绪 / 漂移 / 审计 / 对账 / 回填）。
 * 三组并存是**刻意的**：老链路负责"怎么同步"，iPaaS 负责"同步得怎么样"，
 * 运维诊断负责"坏了怎么查、怎么补"。
 */
const PAGE_TABS = [
  { key: 'config', label: '同步配置' },
  { key: 'mapping', label: '字段映射' },
  { key: 'history', label: '同步历史' },
  { key: 'deadletter', label: '异常单据' },
  { key: 'ipaas-overview', label: '总览' },
  { key: 'ipaas-connectors', label: '连接器' },
  { key: 'ipaas-jobs', label: '任务运行' },
  { key: 'ipaas-errors', label: '错误队列' },
  { key: 'ipaas-schedules', label: '调度' },
  { key: 'ops', label: '运维诊断' },
]
/**
 * 支持 `?tab=history|deadletter|ops` 深链：平台「同步任务」页只到「已投递」为止，
 * 它链到本页看同步结果/异常单据（见 admin/data/sync/index.vue 顶部提示条）；
 * 运维诊断同理需要能直接指过来（贴给同事的排查链接）。
 */
const MAIN_TAB_KEYS = [
  'config', 'mapping', 'history', 'deadletter',
  'ipaas-overview', 'ipaas-connectors', 'ipaas-jobs', 'ipaas-errors', 'ipaas-schedules',
  'ops',
]
const route = useRoute()
const router = useRouter()
const mainTab = ref(
  typeof route.query.tab === 'string' && MAIN_TAB_KEYS.includes(route.query.tab)
    ? route.query.tab
    : 'config',
)

// Tab 与 URL 双向同步：深链进入后切 tab、F5、浏览器前进/后退都能保持位置
watch(mainTab, (tab) => {
  if (route.query.tab === tab) return
  void router.replace({ query: { ...route.query, tab } })
})
watch(() => route.query.tab, (tab) => {
  if (typeof tab === 'string' && MAIN_TAB_KEYS.includes(tab) && tab !== mainTab.value) {
    mainTab.value = tab
  }
})

// ── iPaaS 控制台接入 ──

/**
 * iPaaS 面板是否已挂载。
 *
 * 五个面板各拉自己的接口；一旦进了页面就全挂上，等于一次打 5 个接口（总览还打 3 个），
 * 而用户多数时候只看其中一两个。所以**第一次切到 iPaaS 页签时才挂载**，之后常驻
 * （保留筛选与分页状态，来回切不丢）。
 */
const ipaasTabLoaded = ref(mainTab.value.startsWith('ipaas-'))
watch(mainTab, (tab) => {
  if (tab.startsWith('ipaas-')) ipaasTabLoaded.value = true
})

/**
 * 运维诊断面板是否已挂载（同 iPaaS 的懒挂载策略）。
 *
 * 它一进来就要打 4 个诊断接口（就绪度 / 漂移 / 配置审计 / 方案列表），
 * 这些数据只在排障时才看 —— 不该成为外链同步页的常规加载成本。
 */
const opsTabLoaded = ref(mainTab.value === 'ops')
watch(mainTab, (tab) => {
  if (tab === 'ops') opsTabLoaded.value = true
})

/**
 * 同步配置下拉项（任务运行 / 错误队列共用）。
 *
 * 直接由老链路的 `configs` 派生，不额外请求接口：两份数据源会让下拉与实际配置不同步。
 * 单据类型跟随所选平台（注册表取不到时为空，触发抽屉里就只按配置默认跑）。
 */
const ipaasConfigOptions = computed(() =>
  (configs.value || []).map((c: any) => ({
    id: c.id,
    label: c.displayName || getSystemName(c.sourceType) || `#${c.id}`,
    sourceType: c.sourceType,
    billTypes: ((sourceDetails.value.find((s: any) => s.systemCode === c.sourceType)?.billTypes as any[]) || [])
      .map((b: any) => ({ code: String(b.code), name: b.name })),
  })),
)

/** 子面板请求父级切页签（如「去同步配置修改」），切完不再回跳 */
function mappingIpaasNavigate(key: string) {
  mainTab.value = key
}

// ── 平台列表 ──
const configs = ref<any[]>([])
const refreshLoading = ref(false)
/** 正在触发同步的配置 id（用于按钮 loading 态） */
const syncingId = ref<number | null>(null)
/** 「更新全部」请求进行中（引擎异步执行，接口很快返回） */
const updateAllBusy = ref(false)
const selectedConfigKeys = ref<number[]>([])
const selectedConfig = ref<any>(null)

/** 从「同步配置」抽屉跳到「字段映射」时，要自动选中的源平台（v2 面板用 prop 接收） */
const pendingMappingSourceType = ref<string>('')

/** 可同步平台清单（全租户通用，来自引擎注册表，经 /v1/sync-config/sources 返回） */
const mappingPlatforms = computed<any[]>(() =>
  (sourceDetails.value || []).map((s: any) => ({
    sourceType: s.systemCode,
    systemName: s.systemName || s.systemCode,
  })),
)

/**
 * 「字段映射」面板的单据类型下拉数据源。
 *
 * 真源仍是引擎注册表（`billTypes` + `billGroups` 里的资料类），这里做两件事：
 *   ① 合并 billTypes 与 billGroups 的成员（资料类只登记在分组里，不重复录入）；
 *   ② 用父页面的 MASTER_TYPE_LABELS / billTypeName 补中文名，避免下拉里只有 `601` 这种代号。
 * 注意 `billTypeName` 依赖 `sourceDetails`，这里只传编码与名称，不传平台（下游按需拼接）。
 */
const pendingMappingBillTypes = computed<Array<{ code: string; name?: string }>>(() => {
  const out = new Map<string, string>()
  const add = (code?: any, name?: any) => {
    const c = String(code ?? '').trim()
    if (!c) return
    if (!out.has(c)) out.set(c, String(name ?? c))
  }
  for (const src of sourceDetails.value || []) {
    for (const b of (src?.billTypes as any[]) || []) add(b?.code, b?.name)
    for (const g of (src?.billGroups as any[]) || []) {
      for (const code of (g?.billTypes as any[]) || []) add(code, MASTER_TYPE_LABELS[String(code)] || code)
    }
  }
  // 注册表拿不到（引擎未起）时退回基础资料名称表，保证至少能维护资料类映射
  if (out.size === 0) {
    for (const [code, name] of Object.entries(MASTER_TYPE_LABELS)) add(code, name)
  }
  return Array.from(out, ([code, name]) => ({ code, name }))
})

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
  /** 分时段自动同步：JSON 字符串；空 = 走 syncCron */
  syncWindows: '',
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

type SyncWindowRow = { start: string; end: string; interval: number }
const syncWindowRows = ref<SyncWindowRow[]>([])

function toggleSyncWindows(enabled: boolean) {
  syncWindowRows.value = enabled
    ? [
        { start: '08:00', end: '18:00', interval: 30 },
        { start: '18:00', end: '08:00', interval: 600 },
      ]
    : []
}

function addSyncWindow() {
  syncWindowRows.value.push({ start: '00:00', end: '00:00', interval: 300 })
}

function removeSyncWindow(index: number) {
  syncWindowRows.value.splice(index, 1)
}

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

// ── 方法 ──
async function loadConfigs() {
  try {
    const res = await request.get('/v1/sync-config')
    configs.value = Array.isArray(res) ? res : []
    // ⚠️ 必须把当前选中的详情对象也换成**新列表里的同一行**。
    // 只更新 configs 而不更新 selectedConfig 时，清除凭据/保存配置后详情仍展示旧对象
    // （2026-12-06 实报：清除账号密码后重新点编辑，仍看到旧账号和“已配置”）。
    if (configs.value.length > 0) {
      const currentId = selectedConfig.value?.id
      const fresh = currentId == null
        ? null
        : configs.value.find((c: any) => String(c.id) === String(currentId))
      const picked = fresh || configs.value[0]
      selectedConfig.value = picked
      selectedConfigKeys.value = [picked.id]
    } else {
      selectedConfig.value = null
      selectedConfigKeys.value = []
    }
    // 「同步历史」选中的平台同样要跟随新列表。配置被删/改后若继续持有旧对象，
    // 右侧详情会显示已删除的配置，loadSyncHistory 还拿旧 id 请求、静默得到空列表。
    const historyId = selectedHistoryConfig.value?.id
    if (historyId != null) {
      const freshHistory = configs.value.find((c: any) => String(c.id) === String(historyId))
      selectedHistoryConfig.value = freshHistory || null
      if (!freshHistory) historyRows.value = []
    }
  } catch (e: any) {
    message.error('加载配置失败')
  } finally {
    // 放在 finally：配置接口失败时也要读服务状态，否则页面一直显示「已停止」
    void loadEngineStatus()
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
  'master:image': '商品图片本地化',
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
  // ⚠️ 「同步历史」tab 取的是 `selectedHistoryConfig`，取不到再逐级回退。
  // 原先这里优先取字段映射 tab 的选中平台 ⇒ 在同步历史里 sourceType 是 undefined
  // ⇒ 查不到中文名 ⇒ 列表显示 `601` 这种代号
  //（用户反馈「同步的是哪个模块显示的是代号，这个不合理」）。
  const sourceType = selectedHistoryConfig.value?.sourceType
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
  // v2 面板自己按 sourceType 加载方案，这里只把「该选哪个平台」传过去
  pendingMappingSourceType.value = configForm.sourceType
}

/**
 * 运维诊断面板实例（用于让页头的「刷新」顺带刷新诊断数据）。
 * 面板未挂载（没进过「运维诊断」tab）时是 null，此时不刷新 —— 没什么可刷的。
 */
const opsPanelRef = ref<any>(null)

function handleRefresh() {
  refreshLoading.value = true
  // 诊断面板已挂载时一并刷新：排障期间用户点「刷新」就是想把这一屏的数都拉一遍
  opsPanelRef.value?.reload?.()
  Promise.all([loadConfigs(), loadDeadLetters()]).finally(() => { refreshLoading.value = false })
}

function onConfigMenuClick({ key }: any) {
  const cfg = configs.value.find(c => c.id === key)
  selectedConfig.value = cfg
}

function showCreateConfig() {
  editingConfigId.value = null
  editingHasPassword.value = false
  Object.assign(configForm, defaultConfigForm)
  syncWindowRows.value = []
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
  // 口令解不开时不能当成“已配置”：否则留空保存会继续沿用坏密文，
  // 必须让表单要求用户重新输入一次密码。
  editingHasPassword.value = cfg.hasPassword === true && cfg.credentialValid !== false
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
  try {
    const parsed = JSON.parse(cfg.syncWindows || '[]')
    syncWindowRows.value = Array.isArray(parsed) ? parsed : []
  } catch {
    syncWindowRows.value = []
  }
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
  syncWindowRows.value = []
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
  if (syncWindowRows.value.length > 0) {
    const bad = syncWindowRows.value.find(
      r => !r.start || !r.end || r.start === r.end || !Number.isFinite(Number(r.interval)) || Number(r.interval) < 10,
    )
    if (bad) {
      message.warning('分时段配置有误：开始/结束时间不能相同，间隔至少 10 秒')
      return
    }
  }
  const payload: Record<string, any> = {
    ...configForm,
    billTypes: JSON.stringify(selectedBillTypes.value),
    syncWindows: syncWindowRows.value.length > 0 ? JSON.stringify(syncWindowRows.value) : '',
  }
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
  configSaving.value = true
  try {
    // 保存前先让后端校验（请求体与保存完全一致）：valid=false 时把错误挂到对应表单项，不提交
    const ok = await validateConfigBeforeSave(payload)
    if (!ok) return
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
  return !!username && String(username).trim() !== ''
    && cfg?.hasPassword === true
    // 后端会尝试用当前密钥解密口令；失败时 credentialValid=false，必须重新填写
    && cfg?.credentialValid !== false
}

// ═══ 本地中转同步（本地 HTTP CONNECT 代理）═══

/**
 * 本地中转的开关与可达性。
 *
 * <p>「中转」指的是引擎出网前先过本机那个 HTTP CONNECT 代理（Docker 起的）。
 * 页头工具条上的开关只表达「后端配置是否启用」，而代理进程本身有没有起来，
 * 前端另用 `127.0.0.1:7891/health` 探一次 —— 后端配了中转但代理没起，
 * 同步会全部超时，比不让开更糟。</p>
 *
 * <p>`relayReachable` 取的是**后端探测结果**（`GET /relay` 的 reachable），
 * 与浏览器那次探测不是同一视角（引擎可能跑在容器里），两个都要看。</p>
 */
const relayEnabled = ref(false)
const relayReachable = ref(false)
/** 开关请求 / 健康探测进行中（防连点，也让开关显示 loading） */
const relayBusy = ref(false)

/** 本地中转代理的健康检查地址（固定本机 127.0.0.1:7891） */
const RELAY_HEALTH_URL = 'http://127.0.0.1:7891/health'
/** 健康探测超时（毫秒）：代理在本机，2 秒没响应就是没起来 */
const RELAY_PROBE_TIMEOUT = 2000

/** 页头小标签：已启用且可达 / 已启用但不可达 / 未启用 */
const relayTagText = computed(() => {
  if (!relayEnabled.value) return '中转：未启用'
  return relayReachable.value ? '中转：在线' : '中转：离线'
})
const relayTagColor = computed(() => {
  if (!relayEnabled.value) return 'default'
  return relayReachable.value ? 'green' : 'red'
})

/**
 * 读本地中转状态。
 *
 * <p>**失败静默**：这个接口在老后端上还不存在，报错弹窗只会让用户以为页面坏了；
 * 开关保持"未启用"即可，不影响其它功能。</p>
 */
async function loadRelayStatus() {
  try {
    const res = await syncOpsApi.getRelay()
    relayEnabled.value = res?.enabled === true
    relayReachable.value = res?.reachable === true
  } catch {
    // 静默：见函数注释
  }
}

/**
 * 探一次本地代理是否在跑（HTTP CONNECT 代理，Docker 起的那个）。
 *
 * <p>用 AbortController 卡 2 秒：代理没起时浏览器可能长时间挂在连接上，
 * 不设上限会让开关一直转圈。</p>
 * @returns 非 2xx 或任何异常都算不可达
 */
async function probeLocalRelay(): Promise<boolean> {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), RELAY_PROBE_TIMEOUT)
  try {
    const res = await fetch(RELAY_HEALTH_URL, { cache: 'no-store', signal: controller.signal })
    return res.ok
  } catch {
    return false
  } finally {
    clearTimeout(timer)
  }
}

/**
 * 「本地中转同步」开关。
 *
 * <p>开启是**两步**，顺序不能反：先确认真有代理在跑，再告诉后端启用。
 * 反过来的话，后端已经切到中转而代理没起，之后的同步会全部超时，
 * 用户看到的是"同步失败"而不是"你的中转没开"。</p>
 *
 * <p>开关是**受控**的（`<a-switch :checked>`），整个过程不改 `relayEnabled`，
 * 所以失败时会自动停在原位置，不会出现"看着是开、其实没生效"。</p>
 */
async function onRelayToggle(checked: boolean) {
  if (relayBusy.value) return
  relayBusy.value = true
  try {
    if (checked) {
      const alive = await probeLocalRelay()
      if (!alive) {
        message.error('未检测到本地 HTTP CONNECT 代理，请先启动本地中转服务（Docker）')
        return
      }
    }
    const res = await syncOpsApi.setRelay(!!checked)
    if (checked && res?.reachable === false) {
      message.error('本地中转代理不可达，已保持关闭；请确认中转服务与 proxyUrl 配置')
      return
    }
    relayEnabled.value = res?.enabled === true
    relayReachable.value = res?.reachable === true
    message.success(relayEnabled.value ? '已启用本地中转同步' : '已关闭本地中转，恢复直连')
  } catch (e: any) {
    message.error(e?.message || (checked ? '启用本地中转失败' : '关闭本地中转失败'))
  } finally {
    relayBusy.value = false
  }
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
  // 顺带刷新本地中转状态（同一屏的工具条，一起回读）
  void loadRelayStatus()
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

// ── **按配置**暂停 / 继续 + 取消当前任务 ──

/**
 * 暂停是按**配置**的，不是一个全局布尔。
 *
 * <p>工具条上的「暂停同步」停的是整个引擎（一个租户跑多个平台时会把别人一起停住），
 * 而配置详情里的按钮只停自己这条。后端对暂停的持久化形态未定（可能落在配置行，
 * 也可能只在引擎注册表里），所以这里**先以接口回执为准，回执没给再看配置行上的
 * paused 标记，都没有才退回本地记忆**。</p>
 */
const configPauseBusyId = ref<any>(null)
/** 本次会话内已暂停的配置 id（接口没回可读状态时的兜底，刷新页面后以配置字段为准） */
const locallyPausedConfigIds = ref<Set<any>>(new Set())
/** 取消任务请求进行中 */
const cancelJobBusy = ref(false)

function configPausedFlag(cfg: any): boolean {
  const raw = cfg?.paused ?? cfg?.syncPaused
  return raw === true || raw === 1 || raw === '1' || raw === 'true'
}

function isConfigPaused(cfg: any): boolean {
  if (!cfg) return false
  return configPausedFlag(cfg) || locallyPausedConfigIds.value.has(String(cfg.id))
}

function markConfigPaused(id: any, paused: boolean) {
  const next = new Set(locallyPausedConfigIds.value)
  if (paused) next.add(String(id))
  else next.delete(String(id))
  locallyPausedConfigIds.value = next
}

/**
 * 暂停 / 继续**这一条配置**。
 *
 * 平滑停车语义与引擎级暂停一致：当前页跑完才停，批次标 paused、断点保留；
 * 继续后从断点续传。成功与否以接口回执为准 —— 回执 success=false 时不能改按钮态，
 * 否则界面显示「已暂停」而引擎还在跑，比不显示更糟。
 */
async function toggleConfigPause(cfg: any, pause: boolean) {
  if (!cfg?.id) return
  configPauseBusyId.value = cfg.id
  try {
    const res = pause
      ? await syncOpsApi.pauseConfig(cfg.id)
      : await syncOpsApi.resumeConfig(cfg.id)
    if (res?.success === false) {
      message.error(res?.message || (pause ? '暂停失败' : '继续失败'))
      return
    }
    // 回执里给了 paused 就用它，否则按本次意图
    const next = typeof res?.paused === 'boolean' ? res.paused : pause
    markConfigPaused(cfg.id, next)
    message.success(res?.message || (next ? '已请求暂停此配置（当前页跑完即停，断点已保留）' : '已继续此配置，将从断点续传'))
    // 回读一次引擎 active：暂停后按钮态与「正在同步」标签要一起变
    await loadEngineActive()
  } catch {
    // 不弹原始堆栈：request 层已把 5xx 收敛成一句通用提示
    message.error(pause ? '暂停失败，请稍后重试' : '继续失败，请稍后重试')
  } finally {
    configPauseBusyId.value = null
  }
}

/**
 * 取「当前正在跑的那个任务的 jobId」。
 *
 * 引擎是全局单飞的，同一个 jobId 在 `/engine/active` 的每一条里都是同一个值
 * （该接口按配置分行返回）。本页正在跟踪的作业（`syncJob`）优先，因为它一定是最新的；
 * 都取不到就返回空串，由调用方引导去「任务运行」页取消。
 */
function currentRunningJobId(): string {
  if (syncJob.value?.status === 'running' && syncJob.value?.jobId) {
    return String(syncJob.value.jobId)
  }
  for (const item of engineActiveConfigs.value) {
    const id = item?.jobId || item?.job_id || item?.id
    if (id !== undefined && id !== null && String(id) !== '') return String(id)
  }
  return ''
}

/**
 * 取消当前任务。
 *
 * <p>为什么要二次确认：取消是**中断**，已落库的数据不会丢、但这一轮不会跑完，
 * 断点虽在却要重跑一次。用户点了按钮就要知道自己按下去会损失什么。</p>
 *
 * <p>为什么取不到 jobId 时不发请求：后端 `POST /v1/sync-config/cancel` 要的是具体作业号，
 * 空值只会换回一个「参数错误」，然后用户会以为"取消失败"而不是"这里取消不了"。
 * 所以直接引导去「任务运行」页 —— 那里列表里有 jobId，能取消。</p>
 */
async function cancelCurrentJob() {
  const jobId = currentRunningJobId()
  if (!jobId) {
    Modal.confirm({
      title: '这里取不到任务号',
      content: '引擎侧暂无返回任务号，无法在此取消。请到「任务运行」页找到正在跑的任务，在那一行取消。',
      okText: '去任务运行页',
      cancelText: '知道了',
      onOk: () => { mainTab.value = 'ipaas-jobs' },
    })
    return
  }
  const ok = await new Promise<boolean>((resolve) => {
    Modal.confirm({
      title: '确认取消当前任务？',
      content: `作业 ${jobId} 会被中断（已落库的数据不会丢），本轮同步不会跑完。确定取消？`,
      okText: '取消任务',
      okType: 'danger',
      cancelText: '再等等',
      onOk: () => resolve(true),
      onCancel: () => resolve(false),
    })
  })
  if (!ok) return
  cancelJobBusy.value = true
  try {
    const res = await syncOpsApi.cancelJob(jobId)
    if (res?.success === false) {
      message.error(res?.message || '取消失败')
      return
    }
    message.success(res?.message || '已请求取消当前任务')
    // 作业是异步收敛的：停掉对它的轮询，避免一直显示"正在执行"
    stopSyncJobWatch()
    syncJob.value = null
    setTimeout(loadEngineActive, 800)
  } catch {
    message.error('取消失败，请到「任务运行」页确认任务状态')
  } finally {
    cancelJobBusy.value = false
  }
}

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

/** 同步失败提示：账号/口令类错误用弹窗，避免只闪一条 toast 被忽略 */
function showSyncFailure(text: string) {
  if (/口令|密码|账号|凭据|解密/.test(text)) {
    Modal.error({
      title: '同步账号或口令不可用',
      content: text,
    })
  } else {
    message.error(text)
  }
}

async function syncNow(cfg: any) {
  // 双保险：按钮已置灰，这里再挡一次（例如列表数据还没刷新）
  if (!hasCredentials(cfg)) {
    const text = cfg?.credentialError || '尚未配置同步账号与口令，请先在「同步配置」里填写并保存'
    if (cfg?.credentialValid === false && cfg?.hasPassword) {
      Modal.error({ title: '同步账号或口令不可用', content: text })
    } else {
      message.warning(text)
    }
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
        showSyncFailure(text)
      }
    }
  } catch (e: any) {
    const text = e?.message || '触发同步失败'
    if (String(text).includes('其它同步作业')) {
      message.warning(text)
      await loadEngineActive()
    } else {
      showSyncFailure(text)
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

function handleError(err: any) { console.warn('[ErrorBoundary]', err) }

// ── 同步历史 ──
const selectedHistoryConfigKeys = ref<string[]>([])
const selectedHistoryConfig = ref<any>(null)
const historyRows = ref<any[]>([])
const historyLoading = ref(false)
/** 分页（后端历史接口新契约：`{records,total,current,size}`） */
const historyPage = reactive({ pageNum: 1, pageSize: 20, total: 0 })

/**
 * 历史筛选条件。
 *
 * <p>三项都走后端（`from` / `to` / `status` / `billType`），不再前端过滤 —— 历史行数会持续增长，
 * 只拉最近一页再在内存里筛会把「筛出来是空的」误报成「没有这类记录」。</p>
 */
const historyFilters = reactive<{
  range: [string, string] | null
  status?: string
  billType?: string
}>({
  range: null,
  status: undefined,
  billType: undefined,
})

/** 状态筛选项：与 historyStatusLabel 的取值域一致（含历史遗留状态，避免筛不到老数据） */
const HISTORY_STATUS_OPTIONS = [
  { label: '全部状态', value: '' },
  { label: '成功', value: 'success' },
  { label: '失败', value: 'failed' },
  { label: '部分成功', value: 'partial' },
  { label: '同步中', value: 'running' },
  { label: '已暂停', value: 'paused' },
  { label: '排队中', value: 'queued' },
  { label: '已跳过', value: 'skipped' },
  { label: '已取消', value: 'cancelled' },
  { label: '已超时', value: 'timeout' },
]

/** 单据类型下拉：跟随选中平台的注册表（含资料类），保证下拉里不是只有 `601` 这种代号 */
const historyBillTypeOptions = computed(() => {
  const sourceType = selectedHistoryConfig.value?.sourceType
  const src = sourceDetails.value.find((s: any) => s.systemCode === sourceType)
  const out = new Map<string, string>()
  for (const b of (src?.billTypes as any[]) || []) {
    out.set(String(b.code), b.name ? `${b.name}（${b.code}）` : String(b.code))
  }
  for (const [code, name] of Object.entries(MASTER_TYPE_LABELS)) {
    out.set(code, `${name}（${code}）`)
  }
  return Array.from(out, ([value, label]) => ({ value, label }))
})

/** 有没有任何筛选条件（决定自动刷新要不要让路，见 startHistoryAutoRefresh） */
const hasHistoryFilter = computed(() =>
  !!(historyFilters.range?.[0] || historyFilters.range?.[1]
    || historyFilters.status
    || historyFilters.billType),
)

const historyPagination = computed(() => ({
  current: historyPage.pageNum,
  pageSize: historyPage.pageSize,
  total: historyPage.total,
  showSizeChanger: true,
  pageSizeOptions: ['10', '20', '50', '100'],
  showTotal: (total: number) => `共 ${total} 条`,
}))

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
  // 换平台等于换数据集：筛选与页码一起重置，否则会把上一个平台的条件带过去
  resetHistoryState()
  loadSyncHistory()
}

/** 换平台时重置分页与筛选（筛选条也跟着清空，界面与请求保持一致） */
function resetHistoryState() {
  historyPage.pageNum = 1
  historyPage.total = 0
  historyFilters.range = null
  historyFilters.status = undefined
  historyFilters.billType = undefined
}

function onHistoryFilterChange() {
  historyPage.pageNum = 1
  void loadSyncHistory()
}

function resetHistoryFilters() {
  historyFilters.range = null
  historyFilters.status = undefined
  historyFilters.billType = undefined
  historyPage.pageNum = 1
  void loadSyncHistory()
}

function onHistoryTableChange(pager: { current?: number; pageSize?: number }) {
  const current = Number(pager?.current) || 1
  const size = Number(pager?.pageSize) || historyPage.pageSize
  if (current === historyPage.pageNum && size === historyPage.pageSize) return
  historyPage.pageNum = current
  historyPage.pageSize = size
  void loadSyncHistory()
}

/**
 * 拉取同步历史。
 *
 * `silent=true` 用于**轮询刷新**：不切换 loading（否则表格每 5 秒闪一次
 * 加载态），也不清空已有行（请求失败时保留上一次结果，避免进度条瞬间归零）。
 *
 * 新契约：`GET /v1/sync-history/config/{id}?from&to&status&billType&pageNum&pageSize`
 * → `{records,total,current,size}`；后端尚未升级时可能仍是数组，这里统一归一。
 */
async function loadSyncHistory(silent = false) {
  if (!selectedHistoryConfig.value) return
  if (!silent) historyLoading.value = true
  try {
    const res: any = await request.get(`/v1/sync-history/config/${selectedHistoryConfig.value.id}`, {
      from: historyFilters.range?.[0] || undefined,
      to: historyFilters.range?.[1] || undefined,
      status: historyFilters.status || undefined,
      billType: historyFilters.billType || undefined,
      pageNum: historyPage.pageNum,
      pageSize: historyPage.pageSize,
    })
    const page = normalizePage<any>(res)
    historyRows.value = page.records
    // 后端未分页（返回数组）时 page.total 就是行数，同样适用
    historyPage.total = page.total
    if (page.current > 0 && page.current !== historyPage.pageNum) historyPage.pageNum = page.current
    if (page.size > 0 && page.size !== historyPage.pageSize) historyPage.pageSize = page.size
  } catch (e) {
    if (!silent) historyRows.value = []
  } finally {
    if (!silent) historyLoading.value = false
  }
}

// ── 配置抽屉：保存前校验（/v1/sync-config/validate）──

/**
 * 后端校验结果按表单项聚合。
 *
 * <p>key 是**后端 DTO 字段名**（displayName / syncCron / billTypes …），
 * 有些实现会把 `billTypes[0]` 这种带下标的路径抛出来，这里统一去掉下标再匹配。</p>
 */
const configFieldErrors = ref<Record<string, string[]>>({})
/** 无法定位到具体表单项的错误（字段名对不上 / 全局规则），在表单顶部汇总显示 */
const configGeneralErrors = ref<string[]>([])

/** 把错误文案挂到对应字段下（值为空数组时表示该字段无错） */
function configFieldErrorProp(field: string): { validateStatus: 'error'; help: string } | undefined {
  const list = configFieldErrors.value[field]
  if (!list || list.length === 0) return undefined
  return { validateStatus: 'error', help: list.join('；') }
}

/** 归一化字段名：去掉数组下标、去空格、首字母小写 */
function normalizeErrorField(raw?: string): string {
  if (!raw) return ''
  const text = String(raw).trim().replace(/\[\d+\]/g, '').split('.').pop() || ''
  if (!text) return ''
  return text.charAt(0).toLowerCase() + text.slice(1)
}

/** 抽屉里「能挂错误的字段」白名单：其余一律进顶部汇总，避免错误被静默吞掉 */
const CONFIG_FORM_FIELDS = [
  'sourceType', 'displayName', 'baseUrl', 'sourceUsername', 'sourcePassword',
  'mappingProfile', 'syncMode', 'phase', 'autoSyncEnabled', 'syncCron',
  'heartbeatInterval', 'verifyLimit', 'billTypes', 'remark',
]

function resetConfigFieldErrors() {
  configFieldErrors.value = {}
  configGeneralErrors.value = []
}

/**
 * 把后端 errors 拆成「字段级」与「全局」两组。
 *
 * 后端保证返回 `errors:[{field,message}]`，但并行开发期可能用 column/property 表达
 * 同一个意思、也可能只给一句 message —— 两种都兜住，绝不吞错。
 */
function applyConfigValidateErrors(errors: any[], fallbackMessage?: string) {
  const byField: Record<string, string[]> = {}
  const general: string[] = []
  for (const item of errors) {
    const field = normalizeErrorField(item?.field || item?.column || item?.property)
    const text = String(item?.message || item?.msg || '').trim()
    if (!text) continue
    if (field && CONFIG_FORM_FIELDS.includes(field)) {
      byField[field] = [...(byField[field] || []), text]
    } else {
      general.push(field ? `${field}：${text}` : text)
    }
  }
  if (general.length === 0 && fallbackMessage) general.push(fallbackMessage)
  configFieldErrors.value = byField
  configGeneralErrors.value = general
}

/**
 * 调后端校验；通过返回 true。
 *
 * ⚠️ 校验接口本身失败（网络 / 500 / 旧版本没有该端点）**不阻断保存** ——
 * 保存接口有同一套规则会再拦一次；因校验接口抖动而让人存不了配置反而更糟。
 */
async function validateConfigBeforeSave(payload: Record<string, any>): Promise<boolean> {
  resetConfigFieldErrors()
  try {
    const res = await syncOpsApi.validateConfig(payload)
    if (res?.valid !== false) return true
    const errors = Array.isArray(res?.errors) ? res.errors : []
    applyConfigValidateErrors(errors, res?.message || '配置校验未通过')
    message.warning(configGeneralErrors.value[0] || '配置校验未通过，请按表单提示修改')
    return false
  } catch {
    // 见函数注释：校验接口不可用不阻断保存
    return true
  }
}

/**
 * 同步历史**自动刷新**：只要停在「同步历史」tab，就每 5 秒静默重取一次。
 *
 * <p>报障背景（2026-12-06）：「同步历史好像不刷新同步进度」。原先历史只在
 * 手动点「刷新」或 `watchSyncJob` 结束时更新 —— 用户从别处进来、或定时任务
 * 正在跑时，表格里的「已同步 X / 共 Y」与状态就一直停在进入页面那一刻。</p>
 *
 * <p>⚠️ 只在**第一页且无筛选**时自动刷新：用户翻到第 3 页、或按「失败」过滤时，
 * 定时刷新会把视图拽回第一页/全量，等于打断操作。</p>
 */
let historyRefreshTimer: ReturnType<typeof setInterval> | null = null

function startHistoryAutoRefresh() {
  if (historyRefreshTimer !== null) return
  historyRefreshTimer = setInterval(() => {
    if (mainTab.value !== 'history') return
    if (!selectedHistoryConfig.value) return
    if (historyLoading.value) return
    if (historyPage.pageNum !== 1) return
    if (hasHistoryFilter.value) return
    void loadSyncHistory(true)
  }, 5000)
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
function shouldForce(record: any): boolean {
  // failed / paused 有断点，续传即可；其余状态从头上路，必须 force 才会真重拉
  return !(record?.status === 'failed' || record?.status === 'paused')
}

function retryRowLabel(record: any): string {
  return shouldForce(record) ? '重跑' : '续传'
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
  const force = shouldForce(record)
  // 重跑 = 整类全量重拉，可能是几小时的长任务；先让用户确认，避免误点
  if (force) {
    const ok = await new Promise<boolean>((resolve) => {
      Modal.confirm({
        title: `确认重跑「${getBillTypeLabel(record.billType)}」？`,
        content: '将从头重新拉取这一类单据的全量数据，耗时可能较长。只想补新数据请改用「更新」。',
        okText: '重跑',
        cancelText: '取消',
        onOk: () => resolve(true),
        onCancel: () => resolve(false),
      })
    })
    if (!ok) return
  }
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
/**
 * 解析后端的 LocalDateTime。
 *
 * <p>服务器/数据库按 UTC 存储，但 JSON 里没有时区后缀（如 `2026-12-06T02:23:30`）。
 * 浏览器 `new Date('...')` 会把它当**本地时间**，UTC+8 下凭空多出 8 小时 ——
 * 2026-12-06 实报的「已 480 分钟无数据活动」就是这条（实际运行只花了 6 分钟）。
 * 没有 Z/偏移的字符串按 UTC 解析。</p>
 */
function parseServerTime(raw: any): number {
  if (!raw) return 0
  let text = String(raw).trim().replace(' ', 'T')
  if (!/[zZ]|[+-]\d{2}:?\d{2}$/.test(text)) text += 'Z'
  const t = Date.parse(text)
  return Number.isNaN(t) ? 0 : t
}

/** 同步历史里的时间列：按浏览器本地时区展示 */
function formatServerTime(raw: any): string {
  const t = parseServerTime(raw)
  return t ? new Date(t).toLocaleString('zh-CN', { hour12: false }) : '-'
}

function idleMinutes(record: any): number {
  const raw = record?.lastActivityAt || record?.startTime
  const t = parseServerTime(raw)
  if (!t) return 0
  return Math.max(0, Math.floor((Date.now() - t) / 60000))
}

/** 多久没有任何数据活动就认定卡住。引擎正常翻页间隔是秒级，10 分钟留足余量 */
const SYNC_STALL_MINUTES = 10

function historyStatusLabel(status: string, record?: any): string {
  if (status === 'success') return '成功'
  if (status === 'failed') return '失败'
  if (status === 'partial') return '部分成功'
  // paused = 用户主动暂停，有断点可续传；queued = 已入队未开始。两者都不是失败。
  if (status === 'paused') return '已暂停'
  if (status === 'queued') return '排队中'
  // **已跳过**有两种：①上次已完整同步，本次不重复拉；②该资料项在源端没有维度
  // （如 ql361 的级别指定价），本就不该写。带 errorMessage 的是后者，
  // 原因会在「错误信息」列里说明，这里不再硬套「上次已同步」。
  if (status === 'skipped') {
    return record?.errorMessage ? '已跳过' : '已跳过（上次已同步）'
  }
  if (status === 'cancelled') return '已取消'
  if (status === 'timeout') return '已超时'
  // 未识别状态原样显示（灰色），绝不能兜底成「同步中」—— 否则早已结束的任务会一直转圈
  if (status && status !== 'running') return status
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
  if (status === 'paused' || status === 'queued' || status === 'cancelled') return 'default'
  if (status === 'timeout') return 'red'
  if (status && status !== 'running') return 'default'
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
  // 与同步历史用同一套 UTC 解析，避免同一页面上两处时间差 8 小时
  return formatServerTime(v)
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
  startHistoryAutoRefresh()
})

onUnmounted(() => {
  if (engineActiveTimer !== null) {
    clearInterval(engineActiveTimer)
    engineActiveTimer = null
  }
  if (historyRefreshTimer !== null) {
    clearInterval(historyRefreshTimer)
    historyRefreshTimer = null
  }
  stopSyncJobWatch()
})
</script>

<style scoped>
.page-header { display: flex; justify-content: space-between; align-items: flex-start; gap: 16px; }
.page-header-left { flex: 1; min-width: 0; }
/* 右侧工具条控件多，窗口窄时必须换行，否则会压掉左侧标题或溢出容器 */
.page-header-right {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 8px;
  flex-shrink: 0;
}
.page-header-right :deep(.ant-divider-vertical) { margin: 0 2px; }
.page-title { margin: 8px 0 4px; font-size: 20px; font-weight: 600; }
.page-desc { margin: 0; color: var(--text-3); font-size: 13px; }
.form-tip { margin-left: 8px; color: var(--text-3); font-size: 12px; }

/* 分时段自动同步编辑器 */
.sync-window-editor {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.sync-window-editor > .form-tip { margin-left: 0; }
.sync-window-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 12px;
  background: var(--surface-sunken);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-md);
}
.sync-window-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.sync-window-sep,
.sync-window-unit {
  color: var(--text-3);
  font-size: 13px;
}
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
  margin-bottom: 12px;
}
.history-detail .detail-header h3 { margin: 0; font-size: 18px; }

/* 同步历史筛选条：控件多，窄屏要换行；与工具栏保持同一套表面色 */
.history-filter-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 12px;
  padding: 8px 12px;
  background: var(--surface-sunken);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
}
.history-filter-tip { font-size: 12px; color: var(--text-3); }

/* 配置抽屉：后端校验失败时的顶部汇总 */
.config-validate-alert { margin-bottom: 12px; }
.config-validate-list {
  margin: 0;
  padding-left: 18px;
  font-size: 12px;
  line-height: 1.7;
}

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
