<template>
  <div class="sync-ops">
    <!-- ══════════════════ ① 引擎就绪 ══════════════════ -->
    <section class="ops-section">
      <div class="section-head">
        <div class="section-heading">
          <h4>引擎就绪</h4>
          <span class="section-desc">
            排查「同步为什么不动」的第一站：数据库通不通、死信堆了多少、有没有任务卡了很久
          </span>
        </div>
        <a-button
          size="small"
          :loading="readinessLoading"
          @click="loadReadiness()"
        >
          <template #icon>
            <ReloadOutlined />
          </template>
          刷新
        </a-button>
      </div>

      <a-spin :spinning="readinessLoading">
        <a-empty
          v-if="!readiness && !readinessLoading"
          :image="simpleImage"
          description="没有取到引擎就绪信息（引擎可能未启动）"
        />
        <a-row
          v-else-if="readiness"
          :gutter="12"
        >
          <a-col :span="8">
            <div class="metric-card">
              <div class="metric-label">
                数据库
              </div>
              <div class="metric-value">
                <a-tag :color="dbOk === true ? 'green' : dbOk === false ? 'red' : 'default'">
                  {{ dbOk === true ? '可用' : dbOk === false ? '不可用' : '未知' }}
                </a-tag>
              </div>
            </div>
          </a-col>
          <a-col :span="8">
            <div class="metric-card">
              <div class="metric-label">
                待处理死信
              </div>
              <div class="metric-value">
                <a-tag :color="pendingDeadLetters > 0 ? 'orange' : 'green'">
                  {{ formatNumber(pendingDeadLetters) }} 条
                </a-tag>
              </div>
            </div>
          </a-col>
          <a-col :span="8">
            <div class="metric-card">
              <div class="metric-label">
                最老 running 任务
              </div>
              <div class="metric-value">
                <a-tag :color="oldestRunningMinutes >= STALL_MINUTES ? 'red' : oldestRunningMinutes > 0 ? 'blue' : 'default'">
                  {{ oldestRunningMinutes > 0 ? `${formatNumber(oldestRunningMinutes)} 分钟` : '无运行中任务' }}
                </a-tag>
              </div>
            </div>
          </a-col>
        </a-row>
        <div
          v-if="readiness?.message"
          class="readiness-message"
        >
          {{ readiness.message }}
        </div>
      </a-spin>
    </section>

    <!-- ══════════════════ ② Schema 漂移 ══════════════════ -->
    <section class="ops-section">
      <div class="section-head">
        <div class="section-heading">
          <h4>Schema 漂移</h4>
          <span class="section-desc">
            源平台改了字段名或改了类型时记在这里。漂移不会自动改映射 —— 需要人工确认后去「字段映射」调整
          </span>
        </div>
        <a-space :size="8">
          <a-select
            v-model:value="driftFilters.sourceType"
            size="small"
            style="width: 160px"
            :options="sourceFilterOptions"
            @change="onDriftFilterChange"
          />
          <a-select
            v-model:value="driftFilters.resolved"
            size="small"
            style="width: 130px"
            :options="RESOLVED_OPTIONS"
            @change="onDriftFilterChange"
          />
          <a-button
            size="small"
            :loading="driftLoading"
            @click="loadDrift()"
          >
            <template #icon>
              <ReloadOutlined />
            </template>
            刷新
          </a-button>
        </a-space>
      </div>

      <ArVxeTable
        :columns="driftColumns"
        :data-source="driftRows"
        :pagination="driftPagination"
        :loading="driftLoading"
        size="small"
        row-key="__rowKey"
        :scroll="{ x: 900 }"
        @change="onDriftTableChange"
      >
        <template #emptyText>
          <a-empty
            :image="simpleImage"
            description="没有检测到字段漂移"
          />
        </template>
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'sourceType'">
            {{ sourceLabel(record.sourceType) || '-' }}
          </template>
          <template v-else-if="column.key === 'billType'">
            {{ record.billType || '-' }}
          </template>
          <template v-else-if="column.key === 'field'">
            <span class="mono">{{ driftField(record) }}</span>
          </template>
          <template v-else-if="column.key === 'changeType'">
            <a-tag :color="driftChangeColor(record)">
              {{ driftChangeLabel(record) }}
            </a-tag>
          </template>
          <template v-else-if="column.key === 'typeChange'">
            <span class="mono">{{ driftTypeText(record) }}</span>
          </template>
          <template v-else-if="column.key === 'firstSeen'">
            {{ formatServerTime(driftTime(record, 'first')) }}
          </template>
          <template v-else-if="column.key === 'lastSeen'">
            {{ formatServerTime(driftTime(record, 'last')) }}
          </template>
          <template v-else-if="column.key === 'resolved'">
            <a-tag :color="isResolved(record) ? 'green' : 'orange'">
              {{ isResolved(record) ? '已处理' : '待处理' }}
            </a-tag>
          </template>
          <template v-else-if="column.key === 'action'">
            <!-- 已处理的就地把按钮变成灰字：不给点，也不藏起来（免得以为「这行坏了」） -->
            <span
              v-if="isResolved(record)"
              class="text-muted"
            >已处理</span>
            <a-button
              v-else
              type="link"
              size="small"
              :loading="driftResolvingId === driftRowId(record)"
              :disabled="!driftRowId(record)"
              @click="markDriftResolved(record)"
            >
              标记已处理
            </a-button>
          </template>
        </template>
      </ArVxeTable>
    </section>

    <!-- ══════════════════ ③ 映射审计 ══════════════════ -->
    <section class="ops-section">
      <div class="section-head">
        <div class="section-heading">
          <h4>映射审计</h4>
          <span class="section-desc">
            映射方案的发布 / 回滚 / 保存记录：谁、在什么时候、动了哪个版本、影响多少行
          </span>
        </div>
        <a-space :size="8">
          <a-select
            v-model:value="auditProfileId"
            size="small"
            style="width: 260px"
            show-search
            option-filter-prop="label"
            placeholder="选择映射方案"
            :options="profileOptions"
            :loading="profileLoading"
            @change="onProfileChange"
          />
          <a-button
            size="small"
            :loading="mappingAuditLoading"
            :disabled="!auditProfileId"
            @click="loadMappingAudit()"
          >
            <template #icon>
              <ReloadOutlined />
            </template>
            刷新
          </a-button>
        </a-space>
      </div>

      <a-empty
        v-if="!auditProfileId"
        :image="simpleImage"
        description="请先选择一个映射方案"
      />
      <ArVxeTable
        v-else
        :columns="mappingAuditColumns"
        :data-source="mappingAuditRows"
        :pagination="mappingAuditPagination"
        :loading="mappingAuditLoading"
        size="small"
        row-key="__rowKey"
        :scroll="{ x: 820 }"
        @change="onMappingAuditTableChange"
      >
        <template #emptyText>
          <a-empty
            :image="simpleImage"
            description="该方案还没有变更记录"
          />
        </template>
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'version'">
            v{{ record.version ?? '-' }}
          </template>
          <template v-else-if="column.key === 'action'">
            <a-tag :color="auditActionColor(record.action)">
              {{ auditActionLabel(record.action) }}
            </a-tag>
          </template>
          <template v-else-if="column.key === 'operator'">
            {{ operatorOf(record) }}
          </template>
          <template v-else-if="column.key === 'rowCount'">
            {{ formatNumber(pickField(record, ['rowCount', 'affectedRows', 'rows'])) }}
          </template>
          <template v-else-if="column.key === 'createdAt'">
            {{ formatServerTime(recordTime(record)) }}
          </template>
        </template>
      </ArVxeTable>
    </section>

    <!-- ══════════════════ ④ 删除对账 ══════════════════ -->
    <section class="ops-section">
      <div class="section-head">
        <div class="section-heading">
          <h4>删除对账</h4>
          <span class="section-desc">
            比对源平台与本地：把源端已经查不到、本地还留着的单据列出来
          </span>
        </div>
      </div>

      <a-alert
        type="warning"
        show-icon
        class="section-alert"
        message="只告警，不删数据"
        description="对账结果仅用于人工判断。系统不会因为这份结果自动删除任何本地单据；确需清理请走业务侧的作废 / 删除流程。"
      />

      <div class="filter-bar">
        <span class="filter-label">同步配置</span>
        <a-select
          v-model:value="reconcileForm.configId"
          size="small"
          style="width: 200px"
          show-search
          option-filter-prop="label"
          placeholder="选择要核对的配置"
          :options="configOptions"
        />
        <span class="filter-label">单据类型</span>
        <a-select
          v-model:value="reconcileForm.billType"
          size="small"
          style="width: 180px"
          allow-clear
          placeholder="全部（按配置）"
          :options="reconcileBillTypeOptions"
        />
        <span class="filter-label">最多翻页</span>
        <a-input-number
          v-model:value="reconcileForm.maxPages"
          size="small"
          :min="1"
          :max="200"
          style="width: 90px"
        />
        <a-button
          type="primary"
          size="small"
          :loading="reconcileLoading"
          :disabled="!reconcileForm.configId"
          @click="runReconcile()"
        >
          运行对账（dry-run）
        </a-button>
      </div>

      <a-spin :spinning="reconcileLoading">
        <div
          v-if="reconcileResult"
          class="result-card"
        >
          <a-row :gutter="12">
            <a-col :span="8">
              <div class="metric-card">
                <div class="metric-label">
                  源端条数
                </div>
                <div class="metric-value">
                  {{ formatNumber(reconcileNumbers.source) }}
                </div>
              </div>
            </a-col>
            <a-col :span="8">
              <div class="metric-card">
                <div class="metric-label">
                  本地条数
                </div>
                <div class="metric-value">
                  {{ formatNumber(reconcileNumbers.local) }}
                </div>
              </div>
            </a-col>
            <a-col :span="8">
              <div class="metric-card">
                <div class="metric-label">
                  缺失（源端没有）
                </div>
                <div class="metric-value">
                  <a-tag :color="reconcileNumbers.missing > 0 ? 'orange' : 'green'">
                    {{ formatNumber(reconcileNumbers.missing) }}
                  </a-tag>
                </div>
              </div>
            </a-col>
          </a-row>

          <div class="result-block">
            <div class="result-title">
              按单据类型（缺单号 = 源端这一趟没看到，仅供参考，不代表一定被删）
            </div>
            <a-empty
              v-if="reconcileBuckets.length === 0"
              :image="simpleImage"
              description="没有缺失单据"
            />
            <ArVxeTable
              v-else
              :columns="reconcileBucketColumns"
              :data-source="reconcileBuckets"
              :pagination="false"
              size="small"
              row-key="__rowKey"
              :scroll="{ x: 820 }"
            >
              <template #bodyCell="{ column, record }">
                <template v-if="column.key === 'billType'">
                  {{ reconcileBillTypeLabel(record) }}
                </template>
                <template v-else-if="column.key === 'sourceCount'">
                  {{ formatNumber(record.sourceCount) }}
                </template>
                <template v-else-if="column.key === 'localCount'">
                  {{ formatNumber(record.localCount) }}
                </template>
                <template v-else-if="column.key === 'missingCount'">
                  <a-tag :color="Number(record.missingCount) > 0 ? 'orange' : 'green'">
                    {{ formatNumber(record.missingCount) }}
                  </a-tag>
                </template>
                <template v-else-if="column.key === 'truncated'">
                  <a-tag
                    v-if="record.truncated"
                    color="orange"
                  >
                    窗口被截断，不可当删除依据
                  </a-tag>
                  <span
                    v-else
                    class="text-muted"
                  >-</span>
                </template>
                <template v-else-if="column.key === 'action'">
                  <a-space :size="4">
                    <a-button
                      type="link"
                      size="small"
                      :disabled="!bucketSourceIds(record).length"
                      @click="openMissingDrawer(record)"
                    >
                      查看缺失单号
                    </a-button>
                    <a-button
                      type="link"
                      size="small"
                      :disabled="!bucketSourceIds(record).length"
                      @click="openSoftDelete(record)"
                    >
                      软删除
                    </a-button>
                  </a-space>
                </template>
              </template>
            </ArVxeTable>
          </div>
          <div
            v-if="reconcileResult.error"
            class="result-message result-error"
          >
            {{ reconcileResult.error }}
          </div>
          <div
            v-if="reconcileResult.message"
            class="result-message"
          >
            {{ reconcileResult.message }}
          </div>
        </div>
        <a-empty
          v-else-if="!reconcileLoading"
          :image="simpleImage"
          description="还没有运行过对账"
        />
      </a-spin>
    </section>

    <!-- ══════════════════ ④-1 缺失单号明细（只读） ══════════════════ -->
    <a-modal
      v-model:open="missingDrawerOpen"
      :title="missingDrawerTitle"
      :footer="null"
      width="640px"
    >
      <a-alert
        type="info"
        show-icon
        class="section-alert"
        message="这些单号只在源端这一趟没看到"
        description="源端删单、权限收窄、红冲、报表口径变化，都会让单号「消失」。要清理请用「软删除」并逐个核对，不要凭这份清单判死刑。"
      />
      <div class="missing-toolbar">
        <span class="text-muted">共 {{ missingDrawerIds.length }} 条</span>
        <a-space :size="8">
          <a-button
            size="small"
            :disabled="missingDrawerIds.length === 0"
            @click="copyMissingIds()"
          >
            复制全部
          </a-button>
          <a-button
            size="small"
            type="primary"
            ghost
            :disabled="missingDrawerIds.length === 0"
            @click="softDeleteFromMissing()"
          >
            用这些单号软删除
          </a-button>
        </a-space>
      </div>
      <a-textarea
        :value="missingDrawerIds.join('\n')"
        :rows="14"
        readonly
        class="mono"
      />
    </a-modal>

    <!-- ══════════════════ ④-2 按单号软删除 ══════════════════ -->
    <a-modal
      v-model:open="softDeleteOpen"
      title="按单号软删除本地单据"
      width="680px"
      :mask-closable="false"
      :confirm-loading="softDeleteLoading"
      :ok-text="softDeleteForm.dryRun ? '预演影响范围' : '确认软删除'"
      :ok-button-props="{ danger: !softDeleteForm.dryRun, disabled: !softDeleteCanSubmit }"
      cancel-text="取消"
      @ok="runSoftDelete"
      @cancel="softDeleteOpen = false"
    >
      <a-alert
        type="warning"
        show-icon
        class="section-alert"
        message="只按你列出的单号软删，不会删除整个类型"
        description="下面文本里没有的单号一条都不会动；本操作只做软删（标记删除），不做物理删除。"
      />

      <a-form layout="vertical">
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="同步配置">
              <a-input
                :value="softDeleteForm.configId === undefined ? '-' : configLabel(softDeleteForm.configId)"
                readonly
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="单据类型">
              <a-input
                :value="softDeleteBillTypeLabel"
                readonly
              />
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item>
          <template #label>
            <span>单号（一行一个，只保留数字）</span>
            <span class="label-extra">已识别 {{ softDeleteIds.length }} 个去重单号</span>
          </template>
          <a-textarea
            v-model:value="softDeleteForm.text"
            :rows="8"
            class="mono"
            placeholder="逐行粘贴单号，例如：&#10;202401010001&#10;202401010002"
            @paste="onSoftDeletePaste"
          />
          <div class="form-tip">
            空行、重复行、非数字字符会被自动忽略（例如粘贴时带进来的引号、逗号、制表符）。
            只处理你列出来的这些单号。
          </div>
        </a-form-item>

        <a-form-item>
          <a-checkbox
            :checked="softDeleteForm.dryRun"
            @change="onSoftDeleteDryRunChange"
          >
            预演（dry-run）：只统计并补全影响行数，不写库
          </a-checkbox>
        </a-form-item>

        <a-form-item
          v-if="softDeleteForm.dryRun"
          label="影响行数（补全后）"
        >
          <a-space :size="8">
            <a-tag
              v-if="softDeleteCount !== undefined"
              color="blue"
              class="mono"
            >
              将影响 {{ formatNumber(softDeleteCount) }} 行
            </a-tag>
            <span
              v-else
              class="text-muted"
            >尚未预演：先点「预演影响范围」</span>
            <a-button
              v-if="softDeleteCount !== undefined"
              type="link"
              size="small"
              :loading="softDeleteLoading"
              @click="runSoftDelete()"
            >
              重新预演
            </a-button>
          </a-space>
        </a-form-item>

        <a-form-item
          v-else
          label="上一次预演的影响行数"
        >
          <a-tag
            v-if="softDeleteCount !== undefined"
            color="orange"
            class="mono"
          >
            即将影响 {{ formatNumber(softDeleteCount) }} 行
          </a-tag>
          <span
            v-else
            class="text-muted"
          >没有预演记录，建议先关闭本勾选做一次 dry-run</span>
        </a-form-item>

        <a-form-item>
          <template #label>
            <span>确认词（真实执行必填）</span>
          </template>
          <a-input
            v-model:value="softDeleteForm.confirm"
            class="mono"
            :placeholder="softDeleteForm.dryRun ? 'dry-run 不需要填写' : `输入 ${SOFT_DELETE_WORD} 才能执行`"
            :disabled="softDeleteForm.dryRun"
            autocomplete="off"
            @keyup.enter="softDeleteForm.dryRun || runSoftDelete()"
          />
          <div class="form-tip">
            真实执行时回车 / 点「确认软删除」还会再弹一次二次确认。
          </div>
        </a-form-item>

        <a-alert
          v-if="softDeleteResult"
          :type="softDeleteForm.dryRun ? 'info' : 'success'"
          show-icon
          :message="softDeleteResultTitle"
        >
          <template #description>
            <div class="soft-delete-summary">
              <div>
                提交单号 {{ formatNumber(softDeleteResult.requested ?? softDeleteIds.length) }} 个，
                补全后影响 {{ formatNumber(softDeleteResultCount) }} 行
              </div>
              <div
                v-if="softDeleteNotFound.length"
                class="soft-delete-notfound"
              >
                未匹配 {{ softDeleteNotFound.length }} 个：
                <span class="mono">{{ softDeleteNotFound.slice(0, 30).join('、') }}</span>
                <span v-if="softDeleteNotFound.length > 30">…</span>
              </div>
              <div
                v-if="softDeleteResult.message"
                class="text-muted"
              >
                {{ softDeleteResult.message }}
              </div>
            </div>
          </template>
        </a-alert>
      </a-form>
    </a-modal>

    <!-- ══════════════════ ④-B 资料删除对账（档案按编码） ══════════════════ -->
    <section class="ops-section">
      <div class="section-head">
        <div class="section-heading">
          <h4>资料删除对账</h4>
          <span class="section-desc">
            商品 / 客户 / 供应商 / 仓库等档案在源端被删后，拉取式同步发现不了 —— 本地照旧拿它算库存与往来。
            这里把源端档案编码与本地逐个比对，<b>只报告不删</b>
          </span>
        </div>
      </div>

      <a-alert
        type="warning"
        show-icon
        class="section-alert"
        message="只告警，不删数据"
        description="对账结果仅用于人工判断：源端「看不见」的原因不止删除（权限收窄、分页被截断、报表口径变化）。要清理必须用下面的「软删除」逐个编码确认。"
      />

      <div class="filter-bar">
        <span class="filter-label">同步配置</span>
        <a-select
          v-model:value="masterForm.configId"
          size="small"
          style="width: 200px"
          show-search
          option-filter-prop="label"
          placeholder="选择要核对的配置"
          :options="configOptions"
          @change="onMasterConfigChange"
        />
        <span class="filter-label">资料类型</span>
        <a-select
          v-model:value="masterForm.kinds"
          size="small"
          mode="multiple"
          style="min-width: 240px; max-width: 420px"
          placeholder="不选 = 全部（按引擎清单）"
          :options="MASTER_KIND_OPTIONS"
          allow-clear
        />
        <a-button
          type="primary"
          size="small"
          :loading="masterScanLoading"
          :disabled="!masterForm.configId"
          @click="runMasterScan()"
        >
          运行对账（只读）
        </a-button>
      </div>
      <div class="form-tip">
        资料对账要逐类翻源端档案，比单据对账更慢（可能几十秒到几分钟），期间请勿关闭页面。
        某一类若显示「窗口被截断」，说明这一趟没翻完，缺失数不能当删除依据。
      </div>

      <a-spin :spinning="masterScanLoading">
        <div
          v-if="masterScanResult"
          class="result-card"
        >
          <a-row :gutter="12">
            <a-col :span="8">
              <div class="metric-card">
                <div class="metric-label">
                  源端编码数（合计）
                </div>
                <div class="metric-value">
                  {{ formatNumber(masterScanTotals.source) }}
                </div>
              </div>
            </a-col>
            <a-col :span="8">
              <div class="metric-card">
                <div class="metric-label">
                  本地档案数（合计）
                </div>
                <div class="metric-value">
                  {{ formatNumber(masterScanTotals.local) }}
                </div>
              </div>
            </a-col>
            <a-col :span="8">
              <div class="metric-card">
                <div class="metric-label">
                  缺失（源端没看到）
                </div>
                <div class="metric-value">
                  <a-tag :color="masterScanTotals.missing > 0 ? 'orange' : 'green'">
                    {{ formatNumber(masterScanTotals.missing) }}
                  </a-tag>
                </div>
              </div>
            </a-col>
          </a-row>

          <div class="result-block">
            <div class="result-title">
              按资料类型（缺失 = 源端这一趟没看到，仅供参考，不代表一定被删）
            </div>
            <a-empty
              v-if="masterScanBuckets.length === 0"
              :image="simpleImage"
              description="没有取到对账结果"
            />
            <ArVxeTable
              v-else
              :columns="masterScanColumns"
              :data-source="masterScanBuckets"
              :pagination="false"
              size="small"
              row-key="__rowKey"
              :scroll="{ x: 900 }"
            >
              <template #bodyCell="{ column, record }">
                <template v-if="column.key === 'kind'">
                  {{ masterKindLabel(record.kind) }}
                  <span
                    v-if="record.kindName && record.kindName !== record.kind"
                    class="text-muted"
                  >（{{ record.kindName }}）</span>
                </template>
                <template v-else-if="column.key === 'sourceCount'">
                  {{ formatNumber(record.sourceCount) }}
                </template>
                <template v-else-if="column.key === 'localCount'">
                  {{ formatNumber(record.localCount) }}
                </template>
                <template v-else-if="column.key === 'missingCount'">
                  <a-tag :color="Number(record.missingCount) > 0 ? 'orange' : 'green'">
                    {{ formatNumber(record.missingCount) }}
                  </a-tag>
                </template>
                <template v-else-if="column.key === 'missingSample'">
                  <span
                    v-if="masterSampleOf(record).length"
                    class="mono sample-text"
                    :title="masterSampleOf(record).join('、')"
                  >
                    {{ masterSampleOf(record).slice(0, 8).join('、') }}
                    <span v-if="masterSampleOf(record).length > 8">…</span>
                  </span>
                  <span
                    v-else
                    class="text-muted"
                  >-</span>
                </template>
                <template v-else-if="column.key === 'truncated'">
                  <a-tag
                    v-if="isTruncated(record)"
                    color="orange"
                  >
                    窗口被截断，不可当删除依据
                  </a-tag>
                  <a-tag
                    v-else-if="record.error"
                    color="red"
                    :title="String(record.error)"
                  >
                    查询失败
                  </a-tag>
                  <span
                    v-else
                    class="text-muted"
                  >完整</span>
                </template>
                <template v-else-if="column.key === 'action'">
                  <a-button
                    type="link"
                    size="small"
                    :disabled="!masterSampleOf(record).length"
                    @click="openMasterSoftDelete(record)"
                  >
                    软删除这些编码
                  </a-button>
                </template>
              </template>
            </ArVxeTable>
          </div>

          <div
            v-if="masterScanResult.message"
            class="result-message"
          >
            {{ masterScanResult.message }}
          </div>
        </div>
        <a-empty
          v-else-if="!masterScanLoading"
          :image="simpleImage"
          description="还没有运行过资料对账"
        />
      </a-spin>
    </section>

    <!-- ══════════════════ ④-C 资料按编码软删除 ══════════════════ -->
    <a-modal
      v-model:open="masterSoftDeleteOpen"
      title="资料按编码软删除"
      width="680px"
      :mask-closable="false"
      :confirm-loading="masterSoftDeleteLoading"
      :ok-text="masterSoftForm.dryRun ? '预演影响范围' : '确认软删除'"
      :ok-button-props="{ danger: !masterSoftForm.dryRun, disabled: !masterSoftCanSubmit }"
      cancel-text="取消"
      @ok="runMasterSoftDelete"
      @cancel="masterSoftDeleteOpen = false"
    >
      <a-alert
        type="warning"
        show-icon
        class="section-alert"
        message="只按你列出的编码软删，不会删除整个类型"
        description="文本框里没有的编码一条都不会动；本操作只做软删（标记删除），不做物理删除。"
      />

      <a-form layout="vertical">
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="同步配置">
              <a-input
                :value="masterSoftForm.configId === undefined ? '-' : configLabel(masterSoftForm.configId)"
                readonly
              />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="资料类型">
              <a-select
                v-model:value="masterSoftForm.kind"
                :options="MASTER_KIND_OPTIONS"
                placeholder="选择资料类型"
                style="width: 100%"
                @change="masterSoftCount = undefined"
              />
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item>
          <template #label>
            <span>编码（一行一个）</span>
            <span class="label-extra">已识别 {{ masterSoftCodes.length }} 个去重编码</span>
          </template>
          <a-textarea
            v-model:value="masterSoftForm.text"
            :rows="8"
            class="mono"
            placeholder="逐行粘贴编码，例如：&#10;SKU0001&#10;SKU0002"
          />
          <div class="form-tip">
            空行、重复行会被自动忽略。编码可以是字母 + 数字（如 SKU 编码），只处理你列出来的这些。
          </div>
        </a-form-item>

        <a-form-item>
          <a-checkbox
            :checked="masterSoftForm.dryRun"
            @change="onMasterDryRunChange"
          >
            预演（dry-run）：只统计匹配 / 影响行数，不写库
          </a-checkbox>
        </a-form-item>

        <a-form-item
          v-if="masterSoftForm.dryRun"
          label="影响行数"
        >
          <a-space :size="8">
            <a-tag
              v-if="masterSoftCount !== undefined"
              color="blue"
              class="mono"
            >
              匹配 {{ formatNumber(masterSoftMatched) }} 条，将影响 {{ formatNumber(masterSoftCount) }} 行
            </a-tag>
            <span
              v-else
              class="text-muted"
            >尚未预演：先点「预演影响范围」</span>
          </a-space>
        </a-form-item>

        <a-form-item
          v-else
          label="上一次预演的影响行数"
        >
          <a-tag
            v-if="masterSoftCount !== undefined"
            color="orange"
            class="mono"
          >
            匹配 {{ formatNumber(masterSoftMatched) }} 条，即将影响 {{ formatNumber(masterSoftCount) }} 行
          </a-tag>
          <span
            v-else
            class="text-muted"
          >没有预演记录，建议先关闭本勾选做一次 dry-run</span>
        </a-form-item>

        <a-form-item>
          <template #label>
            <span>确认词（真实执行必填）</span>
          </template>
          <a-input
            v-model:value="masterSoftForm.confirm"
            class="mono"
            :placeholder="masterSoftForm.dryRun ? 'dry-run 不需要填写' : `输入 ${MASTER_SOFT_DELETE_WORD} 才能执行`"
            :disabled="masterSoftForm.dryRun"
            autocomplete="off"
          />
          <div class="form-tip">
            真实执行时点「确认软删除」还会再弹一次二次确认。
          </div>
        </a-form-item>

        <a-alert
          v-if="masterSoftResult"
          :type="masterSoftForm.dryRun ? 'info' : 'success'"
          show-icon
          :message="masterSoftResultTitle"
        >
          <template #description>
            <div class="soft-delete-summary">
              <div>
                提交编码 {{ formatNumber(masterSoftResult.requested ?? masterSoftCodes.length) }} 个，
                匹配 {{ formatNumber(masterSoftMatched) }} 条，
                {{ masterSoftForm.dryRun ? '将影响' : '已处理' }} {{ formatNumber(masterSoftResultCount) }} 行
              </div>
              <div
                v-if="Number(masterSoftResult.dropped) > 0"
                class="soft-delete-notfound"
              >
                另有 {{ formatNumber(masterSoftResult.dropped) }} 个编码在本地没有匹配到（可能拼错、已删或不属于该类型）
              </div>
              <div
                v-if="masterSoftResult.auditId"
                class="text-muted"
              >
                审计号：<span class="mono">{{ masterSoftResult.auditId }}</span>
              </div>
              <div
                v-if="masterSoftResult.notice || masterSoftResult.message"
                class="text-muted"
              >
                {{ masterSoftResult.notice || masterSoftResult.message }}
              </div>
            </div>
          </template>
        </a-alert>
      </a-form>
    </a-modal>

    <!-- ══════════════════ ⑤ 本地回填 ══════════════════ -->
    <section class="ops-section">
      <div class="section-head">
        <div class="section-heading">
          <h4>本地回填</h4>
          <span class="section-desc">
            用已下载的原始数据重放映射，补齐本地表缺的列（默认只补 status）。建议先 dry-run 看数字
          </span>
        </div>
      </div>

      <div class="filter-bar">
        <span class="filter-label">同步配置</span>
        <a-select
          v-model:value="repairForm.configId"
          size="small"
          style="width: 200px"
          show-search
          option-filter-prop="label"
          placeholder="选择要回填的配置"
          :options="configOptions"
          @change="onRepairConfigChange"
        />
        <span class="filter-label">单据类型</span>
        <a-select
          v-model:value="repairForm.billType"
          size="small"
          style="width: 180px"
          allow-clear
          placeholder="全部（按配置）"
          :options="repairBillTypeOptions"
        />
        <span class="filter-label">列白名单</span>
        <a-select
          v-model:value="repairForm.columns"
          size="small"
          mode="multiple"
          style="min-width: 200px; max-width: 320px"
          placeholder="status（默认）"
          :options="COLUMN_OPTIONS"
          :max-tag-count="2"
        />
        <span class="filter-label">dry-run</span>
        <a-switch
          v-model:checked="repairForm.dryRun"
          size="small"
          checked-children="是"
          un-checked-children="否"
        />
        <a-button
          type="primary"
          size="small"
          :loading="repairLoading"
          :disabled="!repairForm.configId"
          @click="runRepair()"
        >
          运行回填
        </a-button>
      </div>
      <div class="form-tip">
        dry-run = 只统计不写库；关闭后会真正修改本地业务表，请先用 dry-run 确认行数。
        列白名单为空时按 status 处理；未核实过的列会被后端忽略并在结果里列出。
      </div>

      <a-spin :spinning="repairLoading">
        <div
          v-if="repairResult"
          class="result-card"
        >
          <a-row :gutter="12">
            <a-col :span="6">
              <div class="metric-card">
                <div class="metric-label">
                  扫描行数
                </div>
                <div class="metric-value">
                  {{ formatNumber(repairResult.scanned) }}
                </div>
              </div>
            </a-col>
            <a-col :span="6">
              <div class="metric-card">
                <div class="metric-label">
                  {{ repairResult.dryRun ? '将更新' : '已更新' }}
                </div>
                <div class="metric-value">
                  {{ formatNumber(repairResult.updated) }}
                </div>
              </div>
            </a-col>
            <a-col :span="6">
              <div class="metric-card">
                <div class="metric-label">
                  跳过
                </div>
                <div class="metric-value">
                  {{ formatNumber(repairResult.skipped) }}
                </div>
              </div>
            </a-col>
            <a-col :span="6">
              <div class="metric-card">
                <div class="metric-label">
                  被忽略的列
                </div>
                <div class="metric-value">
                  <a-tag
                    v-for="c in ignoredColumns"
                    :key="c"
                    color="orange"
                    size="small"
                  >
                    {{ c }}
                  </a-tag>
                  <span v-if="ignoredColumns.length === 0">无</span>
                </div>
              </div>
            </a-col>
          </a-row>
          <div
            v-if="appliedColumns.length"
            class="result-block"
          >
            <div class="result-title">
              实际生效的列
            </div>
            <a-space wrap>
              <a-tag
                v-for="c in appliedColumns"
                :key="c"
                color="green"
                size="small"
              >
                {{ c }}
              </a-tag>
            </a-space>
          </div>
          <div
            v-if="repairResult.message"
            class="result-message"
          >
            {{ repairResult.message }}
          </div>
        </div>
        <a-empty
          v-else-if="!repairLoading"
          :image="simpleImage"
          description="还没有运行过回填"
        />
      </a-spin>
    </section>

    <!-- ══════════════════ ⑥ 配置变更审计 ══════════════════ -->
    <section class="ops-section">
      <div class="section-head">
        <div class="section-heading">
          <h4>配置变更审计</h4>
          <span class="section-desc">
            同步配置被谁、在什么时候改了什么（账号口令一类的敏感值只显示是否变更）
          </span>
        </div>
        <a-space :size="8">
          <a-select
            v-model:value="configAuditConfigId"
            size="small"
            style="width: 200px"
            show-search
            option-filter-prop="label"
            placeholder="选择同步配置"
            :options="configOptions"
            @change="onConfigAuditConfigChange"
          />
          <a-button
            size="small"
            :loading="configAuditLoading"
            @click="loadConfigAudit()"
          >
            <template #icon>
              <ReloadOutlined />
            </template>
            刷新
          </a-button>
        </a-space>
      </div>

      <ArVxeTable
        :columns="configAuditColumns"
        :data-source="configAuditRows"
        :pagination="configAuditPagination"
        :loading="configAuditLoading"
        size="small"
        row-key="__rowKey"
        :scroll="{ x: 860 }"
        @change="onConfigAuditTableChange"
      >
        <template #emptyText>
          <a-empty
            :image="simpleImage"
            :description="configAuditConfigId ? '该配置还没有变更记录' : '请选择配置，或直接查看全部配置的变更'"
          />
        </template>
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'configName'">
            {{ configLabel(record.configId) }}
          </template>
          <template v-else-if="column.key === 'field'">
            <span class="mono">{{ auditFieldLabel(record) }}</span>
          </template>
          <template v-else-if="column.key === 'oldValue'">
            {{ auditValueText(record, 'oldValue') }}
          </template>
          <template v-else-if="column.key === 'newValue'">
            {{ auditValueText(record, 'newValue') }}
          </template>
          <template v-else-if="column.key === 'operator'">
            {{ operatorOf(record) }}
          </template>
          <template v-else-if="column.key === 'createdAt'">
            {{ formatServerTime(recordTime(record)) }}
          </template>
        </template>
      </ArVxeTable>
    </section>
  </div>
</template>

<script setup lang="ts">
/**
 * 运维诊断面板
 *
 * 只做「看」和「跑诊断」两件事：这里的每个动作要么纯读（漂移/审计/就绪度），
 * 要么是**不会删数据**的对账，要么默认 dry-run（回填）。
 * 目的（用户口径）：同步跑不动 / 数据对不上时，不必登服务器看日志，
 * 在这个页面上就能定位到「引擎是否就绪、哪一列没落地、源端是不是把单删了」。
 *
 * ⚠️ 所有接口都只由父页面在**首次切到本 tab 时**挂载（见 index.vue 的 opsTabLoaded），
 *    避免一进外链同步页就把六个诊断接口全打一遍。
 */
import { computed, onMounted, reactive, ref } from 'vue'
import { Empty, Modal, message } from 'ant-design-vue'
import { ReloadOutlined } from '@ant-design/icons-vue'
import ArVxeTable from '@/components/ArVxeTable/index.vue'
import {
  MASTER_KIND_OPTIONS,
  MASTER_SOFT_DELETE_CONFIRM_WORD,
  masterKindLabel,
  pickField,
  SOFT_DELETE_CONFIRM_WORD,
  syncOpsApi,
  type ConfigAuditItem,
  type EngineReadiness,
  type MappingAuditItem,
  type MasterScanBucket,
  type MasterScanResult,
  type MasterSoftDeleteResult,
  type ReconcileResult,
  type RepairResult,
  type SchemaDriftItem,
  type SoftDeleteResult,
} from '@/api/syncOps'
import { syncMappingProfileApi, type MappingProfile } from '@/api/syncMapping'
import { formatNumber } from '@/api/syncIpaas'

/** 同步配置下拉项（由父页面注入，避免本组件重复请求配置接口） */
interface ConfigOption {
  id: number | string
  label: string
  sourceType?: string
  billTypes?: Array<{ code: string; name?: string }>
}

/** 可同步平台（父页面从引擎注册表拿到） */
interface SourceOption {
  systemCode: string
  systemName?: string
}

const props = withDefaults(defineProps<{
  configs?: ConfigOption[]
  sources?: SourceOption[]
}>(), {
  configs: () => [],
  sources: () => [],
})

const simpleImage = Empty.PRESENTED_IMAGE_SIMPLE

/** 与父页面 SYNC_STALL_MINUTES 对齐：超过这个分钟数就标红（引擎翻页间隔是秒级，10 分钟留足余量） */
const STALL_MINUTES = 10

// ── 通用：时间 / 操作人 / 配置名 ──

/**
 * 解析后端 LocalDateTime。
 *
 * 服务器按 UTC 存储但 JSON 没有时区后缀，浏览器会当本地时间 → UTC+8 下凭空多 8 小时。
 * 无 Z/偏移的一律按 UTC 解析（与父页面 parseServerTime 同一口径）。
 */
function parseServerTime(raw: any): number {
  if (!raw) return 0
  let text = String(raw).trim().replace(' ', 'T')
  if (!/^\d+$/.test(text) && !/[zZ]|[+-]\d{2}:?\d{2}$/.test(text)) text += 'Z'
  const t = typeof raw === 'number' ? raw : Date.parse(text)
  return Number.isNaN(t) ? 0 : t
}

/** 时间列统一用本地时区展示；数字时间戳与非时间文案原样透出 */
function formatServerTime(raw: any): string {
  if (raw === undefined || raw === null || raw === '') return '-'
  const t = parseServerTime(raw)
  if (!t) return String(raw)
  return new Date(t).toLocaleString('zh-CN', { hour12: false })
}

function operatorOf(row: any): string {
  return String(pickField(row, ['operatorName', 'operator', 'operatedBy', 'createdBy', 'userName']) ?? '-')
}

function recordTime(row: any): any {
  return pickField(row, ['createdAt', 'operatedAt', 'updateTime', 'createTime', 'time'])
}

function configLabel(configId?: number | string | null): string {
  if (configId === undefined || configId === null || configId === '') return '-'
  const hit = props.configs.find(c => String(c.id) === String(configId))
  return hit ? hit.label : `#${configId}`
}

function sourceLabel(sourceType?: string): string {
  if (!sourceType) return ''
  const hit = props.sources.find(s => s.systemCode === sourceType)
  return hit?.systemName || sourceType
}

const configOptions = computed(() =>
  props.configs.map(c => ({ label: c.label, value: c.id })),
)

function billTypesOf(configId?: number | string | null): Array<{ code: string; name?: string }> {
  const hit = props.configs.find(c => String(c.id) === String(configId))
  return hit?.billTypes || []
}

// ── ① 引擎就绪 ──

const readiness = ref<EngineReadiness | null>(null)
const readinessLoading = ref(false)

/** DB 是否可用：后端可能给 dbOk / db / database / dbStatus 中任意一个 */
const dbOk = computed<boolean | null>(() => {
  const r = readiness.value
  if (!r) return null
  const raw = pickField(r, ['dbOk', 'db', 'database', 'dbAvailable', 'databaseOk'])
  if (raw === undefined) {
    const status = String(pickField(r, ['dbStatus', 'databaseStatus']) ?? '').toUpperCase()
    if (!status) return null
    return ['UP', 'OK', 'CONNECTED', 'READY', 'TRUE'].includes(status)
  }
  if (typeof raw === 'boolean') return raw
  const text = String(raw).toUpperCase()
  if (['TRUE', 'UP', 'OK', 'CONNECTED', 'READY'].includes(text)) return true
  if (['FALSE', 'DOWN', 'FAIL', 'ERROR'].includes(text)) return false
  return null
})

const pendingDeadLetters = computed(() =>
  Number(pickField(readiness.value, ['pendingDeadLetters', 'deadLetterPending', 'deadLetters', 'deadLetterCount']) ?? 0) || 0,
)

const oldestRunningMinutes = computed(() =>
  Number(pickField(readiness.value, ['oldestRunningMinutes', 'runningMinutes', 'oldestRunningMin']) ?? 0) || 0,
)

async function loadReadiness() {
  if (readinessLoading.value) return
  readinessLoading.value = true
  try {
    readiness.value = await syncOpsApi.engineReadiness()
  } catch {
    // 5xx 的原始文案由 request 层节流成一句「服务暂时不可用」，这里只补一句业务含义
    readiness.value = null
    message.error('读取引擎就绪信息失败，请确认同步引擎已启动')
  } finally {
    readinessLoading.value = false
  }
}

// ── ② Schema 漂移 ──

const driftRows = ref<SchemaDriftItem[]>([])
const driftLoading = ref(false)
const driftPage = reactive({ pageNum: 1, pageSize: 20, total: 0 })
const driftFilters = reactive<{ sourceType?: string; resolved?: string }>({
  sourceType: undefined,
  resolved: '',
})

const RESOLVED_OPTIONS = [
  { label: '全部状态', value: '' },
  { label: '待处理', value: 'false' },
  { label: '已处理', value: 'true' },
]

const sourceFilterOptions = computed(() => [
  { label: '全部来源类型', value: '' },
  ...props.sources.map(s => ({ label: s.systemName || s.systemCode, value: s.systemCode })),
])

const driftColumns = [
  { title: '来源类型', key: 'sourceType', width: 140 },
  { title: '单据类型', key: 'billType', width: 130 },
  { title: '字段', key: 'field', width: 180, ellipsis: true },
  { title: '种类', key: 'changeType', width: 100, align: 'center' as const },
  { title: '类型变化', key: 'typeChange', width: 200, ellipsis: true },
  { title: '首次发现', key: 'firstSeen', width: 170 },
  { title: '最近发现', key: 'lastSeen', width: 170 },
  { title: '处理状态', key: 'resolved', width: 110, align: 'center' as const },
  { title: '操作', key: 'action', width: 110, align: 'center' as const },
]

/** 漂移种类的展示口径：后端 change_type 三取值（老数据可能叫 driftType） */
const DRIFT_CHANGE_LABELS: Record<string, { label: string; color: string }> = {
  added: { label: '新增字段', color: 'blue' },
  removed: { label: '字段消失', color: 'red' },
  type_changed: { label: '类型变化', color: 'orange' },
}

/** 归一化漂移种类：兼容 added / ADDED / type-changed / typeChanged 等写法 */
function driftChangeKind(row: SchemaDriftItem): string {
  const raw = String(pickField(row, ['changeType', 'driftType', 'change', 'type']) ?? '')
    .trim()
    .toLowerCase()
    .replace(/[-\s]/g, '_')
  if (!raw) return ''
  if (raw === 'typechange' || raw === 'typechanged' || raw === 'typechanged_') return 'type_changed'
  return raw
}

function driftChangeLabel(row: SchemaDriftItem): string {
  const kind = driftChangeKind(row)
  return DRIFT_CHANGE_LABELS[kind]?.label || (kind ? kind : '-')
}

function driftChangeColor(row: SchemaDriftItem): string {
  return DRIFT_CHANGE_LABELS[driftChangeKind(row)]?.color || 'default'
}

/** 漂移行 id：后端雪花号已按字符串下发；取不到就无法标记 */
function driftRowId(row: SchemaDriftItem): string | number | undefined {
  const id = pickField(row, ['id', 'driftId'])
  return id === undefined ? undefined : (id as string | number)
}

// ── 标记已处理 ──

const driftResolvingId = ref<string | number | undefined>(undefined)

/**
 * 把一行漂移标记为已处理。
 *
 * 这只是「人已经看过并确认」的记号：不改映射、不重跑同步，所以不弹确认框；
 * 成功后重拉当前页（保持筛选与页码），让「处理状态」列立刻变成已处理。
 */
async function markDriftResolved(row: SchemaDriftItem) {
  const id = driftRowId(row)
  if (id === undefined || id === null || id === '') {
    message.warning('这条漂移没有 id，无法标记（请刷新后再试）')
    return
  }
  driftResolvingId.value = id
  try {
    const res = await syncOpsApi.resolveSchemaDrift(id)
    if (res?.success === false) {
      message.error(res?.message || '标记失败')
      return
    }
    message.success('已标记为已处理')
    void loadDrift()
  } catch {
    // 5xx 的具体原因由 request 层统一提示；这里只说清楚「哪个动作失败了」
    message.error('标记已处理失败，请稍后重试')
  } finally {
    driftResolvingId.value = undefined
  }
}

const driftPagination = computed(() => ({
  current: driftPage.pageNum,
  pageSize: driftPage.pageSize,
  total: driftPage.total,
  showSizeChanger: true,
  pageSizeOptions: ['10', '20', '50', '100'],
  showTotal: (total: number) => `共 ${total} 条`,
}))

function driftField(row: SchemaDriftItem): string {
  return String(pickField(row, ['field', 'fieldName', 'sourceField', 'columnName', 'column']) ?? '-')
}

/**
 * 「类型变化」列：removed / type_changed 显示 `oldType → newType`；
 * 新增字段（added）没有「旧类型」，只显示源端看到的类型。
 */
function driftTypeText(row: SchemaDriftItem): string {
  const kind = driftChangeKind(row)
  const from = pickField(row, ['oldType', 'localType', 'expectedType', 'localDataType'])
  const to = pickField(row, ['newType', 'remoteType', 'actualType', 'dataType'])
  if (kind === 'added') return to ? String(to) : '-'
  if (from !== undefined || to !== undefined) return `${from ?? '?'} → ${to ?? '?'}`
  // 既没有 type 字段也没有 old/new：退回 sampleValue（脱敏提示）或可读描述
  const direct = pickField(row, ['sampleValue', 'driftDescription', 'description'])
  return direct ? String(direct) : '-'
}

function driftTime(row: SchemaDriftItem, which: 'first' | 'last'): any {
  return which === 'first'
    ? pickField(row, ['firstSeenAt', 'firstSeen', 'firstDetectedAt', 'createdAt'])
    : pickField(row, ['lastSeenAt', 'lastSeen', 'lastDetectedAt', 'updatedAt'])
}

function isResolved(row: SchemaDriftItem): boolean {
  // 后端可能是 boolean / 0/1 / "0"/"1" / "true"，统一按 unknown 比较
  const v: unknown = row.resolved
  return v === true || v === 1 || v === '1' || v === 'true'
}

async function loadDrift() {
  driftLoading.value = true
  try {
    const res = await syncOpsApi.schemaDrift({
      sourceType: driftFilters.sourceType || undefined,
      resolved: driftFilters.resolved || undefined,
      pageNum: driftPage.pageNum,
      pageSize: driftPage.pageSize,
    })
    driftRows.value = withRowKeys(res.records, 'drift')
    driftPage.total = res.total
    if (res.current > 0) driftPage.pageNum = res.current
    if (res.size > 0) driftPage.pageSize = res.size
  } catch {
    driftRows.value = []
    driftPage.total = 0
    message.error('加载 Schema 漂移失败，请稍后重试')
  } finally {
    driftLoading.value = false
  }
}

function onDriftFilterChange() {
  driftPage.pageNum = 1
  void loadDrift()
}

function onDriftTableChange(pager: { current?: number; pageSize?: number }) {
  const current = Number(pager?.current) || 1
  const size = Number(pager?.pageSize) || driftPage.pageSize
  if (current === driftPage.pageNum && size === driftPage.pageSize) return
  driftPage.pageNum = current
  driftPage.pageSize = size
  void loadDrift()
}

// ── ③ 映射审计 ──

const profiles = ref<MappingProfile[]>([])
const profileLoading = ref(false)
const auditProfileId = ref<number | string | undefined>(undefined)
const mappingAuditRows = ref<MappingAuditItem[]>([])
const mappingAuditLoading = ref(false)
const mappingAuditPage = reactive({ pageNum: 1, pageSize: 20, total: 0 })

const profileOptions = computed(() =>
  profiles.value.map(p => ({
    label: `${p.profileName || p.profileCode}${p.sourceType ? `（${sourceLabel(p.sourceType)}）` : ''}`
      + `${p.currentVersion ? ` v${p.currentVersion}` : ''}`,
    value: p.id,
  })),
)

const mappingAuditColumns = [
  { title: '版本', key: 'version', width: 90 },
  { title: '动作', key: 'action', width: 110 },
  { title: '操作人', key: 'operator', width: 140 },
  { title: '影响行数', key: 'rowCount', width: 110, align: 'right' as const },
  { title: '时间', key: 'createdAt', width: 180 },
  { title: '备注', dataIndex: 'remark', key: 'remark', ellipsis: true },
]

const mappingAuditPagination = computed(() => ({
  current: mappingAuditPage.pageNum,
  pageSize: mappingAuditPage.pageSize,
  total: mappingAuditPage.total,
  showSizeChanger: true,
  pageSizeOptions: ['10', '20', '50', '100'],
  showTotal: (total: number) => `共 ${total} 条`,
}))

const AUDIT_ACTION_LABELS: Record<string, string> = {
  publish: '发布',
  rollback: '回滚',
  save: '保存草稿',
  draft: '创建草稿',
  create: '新建',
  update: '修改',
  delete: '删除',
  copy: '复制方案',
  disable: '停用',
}

function auditActionLabel(action?: string): string {
  if (!action) return '-'
  return AUDIT_ACTION_LABELS[String(action).toLowerCase()] || String(action)
}

function auditActionColor(action?: string): string {
  const key = String(action || '').toLowerCase()
  if (key === 'publish') return 'green'
  if (key === 'rollback') return 'orange'
  if (key === 'delete' || key === 'disable') return 'red'
  return 'blue'
}

async function loadProfiles() {
  profileLoading.value = true
  try {
    const list = await syncMappingProfileApi.list()
    profiles.value = Array.isArray(list) ? list : []
  } catch {
    profiles.value = []
    message.error('加载映射方案失败，请稍后重试')
  } finally {
    profileLoading.value = false
  }
}

async function loadMappingAudit() {
  if (!auditProfileId.value) return
  mappingAuditLoading.value = true
  try {
    const res = await syncOpsApi.mappingAudit(auditProfileId.value, {
      pageNum: mappingAuditPage.pageNum,
      pageSize: mappingAuditPage.pageSize,
    })
    mappingAuditRows.value = withRowKeys(res.records, 'map-audit')
    mappingAuditPage.total = res.total
  } catch {
    mappingAuditRows.value = []
    mappingAuditPage.total = 0
    message.error('加载映射审计失败，请稍后重试')
  } finally {
    mappingAuditLoading.value = false
  }
}

function onProfileChange() {
  mappingAuditPage.pageNum = 1
  void loadMappingAudit()
}

function onMappingAuditTableChange(pager: { current?: number; pageSize?: number }) {
  const current = Number(pager?.current) || 1
  const size = Number(pager?.pageSize) || mappingAuditPage.pageSize
  if (current === mappingAuditPage.pageNum && size === mappingAuditPage.pageSize) return
  mappingAuditPage.pageNum = current
  mappingAuditPage.pageSize = size
  void loadMappingAudit()
}

// ── ④ 删除对账 ──

const reconcileForm = reactive<{
  configId?: number | string
  billType?: string
  maxPages: number
}>({
  configId: undefined,
  billType: undefined,
  maxPages: 20,
})

const reconcileLoading = ref(false)
const reconcileResult = ref<ReconcileResult | null>(null)

const reconcileBillTypeOptions = computed(() =>
  billTypesOf(reconcileForm.configId).map(b => ({
    label: b.name ? `${b.name}（${b.code}）` : b.code,
    value: b.code,
  })),
)

const reconcileNumbers = computed(() => {
  // 引擎的真实结构是「顶层汇总 + results[] 每类一项」；这里先把每类汇总出来，
  // 顶层没有对应字段时用汇总值兜底（老实现给的顶层数字仍优先，保持兼容）。
  const r = reconcileResult.value || {}
  const buckets = reconcileBuckets.value
  const sum = (key: 'sourceCount' | 'localCount' | 'missingCount') =>
    buckets.reduce((acc, b) => acc + (Number(b[key]) || 0), 0)
  return {
    source: Number(pickField(r, ['sourceCount', 'sourceTotal', 'sourceRows']) ?? sum('sourceCount')) || 0,
    local: Number(pickField(r, ['localCount', 'localTotal', 'localRows']) ?? sum('localCount')) || 0,
    missing: Number(pickField(r, ['missingCount', 'totalMissing', 'missing', 'deletedCount']) ?? sum('missingCount')) || 0,
  }
})

/** 对账的按类型明细：优先 results[]，其次 details[]，都没有时把顶层当一类 */
const reconcileBuckets = computed<any[]>(() => {
  const r = reconcileResult.value
  if (!r) return []
  const raw = Array.isArray(r.results) ? r.results : Array.isArray(r.details) ? r.details : []
  const list = raw.length
    ? raw
    : [{
        billType: r.billType,
        sourceCount: r.sourceCount,
        localCount: r.localCount,
        missingCount: pickField(r, ['missingCount', 'totalMissing']) ?? 0,
        missingSample: pickField(r, ['missingSamples', 'samples', 'missingSample']),
        truncated: r.truncated,
      }]
  return list.map((b: any, index: number) => ({ ...b, __rowKey: `reconcile-${b?.billType ?? index}` }))
})

const reconcileBucketColumns = [
  { title: '单据类型', key: 'billType', width: 200, ellipsis: true },
  { title: '源端条数', key: 'sourceCount', width: 110, align: 'right' as const },
  { title: '本地条数', key: 'localCount', width: 110, align: 'right' as const },
  { title: '缺失', key: 'missingCount', width: 90, align: 'center' as const },
  { title: '窗口', key: 'truncated', width: 200 },
  { title: '操作', key: 'action', width: 200, align: 'center' as const },
]

function reconcileBillTypeLabel(bucket: any): string {
  const code = bucket?.billType
  if (!code) return '-'
  const named = bucket?.billTypeName
  return named ? `${named}（${code}）` : String(code)
}

/**
 * 取这一类的缺失单号（纯数字、去重、保持顺序）。
 *
 * 归一化规则与软删除弹窗共用：后端可能给字符串，也可能给整条记录（取单号字段），
 * 还会带上前端的引号/空格 —— 这里统一滤成「仅数字」再交给后端。
 */
function bucketSourceIds(bucket: any): string[] {
  const raw = pickField(bucket, ['missingSample', 'missingSamples', 'samples', 'missingList', 'ids'])
  const list = Array.isArray(raw) ? raw : []
  // 样例可能是字符串，也可能是整条记录（取单号/主键字段）
  const ids = list.map((s: any) => {
    if (s === null || s === undefined) return ''
    if (typeof s === 'object') {
      const id = pickField(s, ['billId', 'billNo', 'sourceId', 'code', 'no', 'id'])
      return id === undefined ? '' : String(id)
    }
    return String(s)
  })
  return normalizeSourceIds(ids)
}

/** 单号归一：去空行、去重、只保留数字（含掩码/千分位等字符一律剔除后校验） */
function normalizeSourceIds(input: Array<string | number> | string): string[] {
  const lines = Array.isArray(input) ? input.map(String) : String(input ?? '').split(/\r?\n/)
  const seen = new Set<string>()
  const out: string[] = []
  for (const line of lines) {
    for (const token of line.split(/[\s,;、，]+/)) {
      const digits = token.replace(/[^\d]/g, '')
      // 纯符号 / 空的跳过；去重后保持原始顺序
      if (!digits || seen.has(digits)) continue
      seen.add(digits)
      out.push(digits)
    }
  }
  return out
}

// ── ④-1 缺失单号明细（只读弹窗） ──

const missingDrawerOpen = ref(false)
const missingDrawerBucket = ref<any>(null)

const missingDrawerIds = computed<string[]>(() => bucketSourceIds(missingDrawerBucket.value))

const missingDrawerTitle = computed(() => {
  const label = reconcileBillTypeLabel(missingDrawerBucket.value)
  return `缺失单号 · ${label}`
})

function openMissingDrawer(bucket: any) {
  missingDrawerBucket.value = bucket
  missingDrawerOpen.value = true
}

/** 复制按钮：clipboard 不可用（非 https / 旧浏览器）时退回 textarea + execCommand */
async function copyMissingIds() {
  const text = missingDrawerIds.value.join('\n')
  if (!text) return
  try {
    if (navigator?.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
    } else {
      const ta = document.createElement('textarea')
      ta.value = text
      ta.style.position = 'fixed'
      ta.style.opacity = '0'
      document.body.appendChild(ta)
      ta.select()
      document.execCommand('copy')
      document.body.removeChild(ta)
    }
    message.success(`已复制 ${missingDrawerIds.value.length} 个单号`)
  } catch {
    message.error('复制失败，请手动选中文本')
  }
}

function softDeleteFromMissing() {
  missingDrawerOpen.value = false
  openSoftDelete(missingDrawerBucket.value)
}

// ── ④-2 按单号软删除 ──

/** 确认词：后端只认这个字面量才会真正执行 */
const SOFT_DELETE_WORD = SOFT_DELETE_CONFIRM_WORD

const softDeleteOpen = ref(false)
const softDeleteLoading = ref(false)
/** 上一次预演（dry-run）或真实执行回填的影响行数 */
const softDeleteCount = ref<number | undefined>(undefined)
const softDeleteResult = ref<SoftDeleteResult | null>(null)

const softDeleteForm = reactive<{
  configId?: number | string
  billType?: string
  text: string
  /** 默认 dry-run：打开弹窗永远先看影响范围，不写库 */
  dryRun: boolean
  confirm: string
}>({
  configId: undefined,
  billType: undefined,
  text: '',
  dryRun: true,
  confirm: '',
})

const softDeleteIds = computed<string[]>(() => normalizeSourceIds(softDeleteForm.text))

const softDeleteBillTypeLabel = computed(() => {
  const code = softDeleteForm.billType
  if (!code) return '全部（按配置）'
  const hit = billTypesOf(softDeleteForm.configId).find(b => String(b.code) === String(code))
  return hit?.name ? `${hit.name}（${code}）` : String(code)
})

/** 提交门禁：至少要有一个单号；真实执行必须填对确认词 */
const softDeleteCanSubmit = computed(() => {
  if (!softDeleteForm.configId) return false
  if (softDeleteIds.value.length === 0) return false
  if (!softDeleteForm.dryRun && softDeleteForm.confirm.trim() !== SOFT_DELETE_WORD) return false
  return true
})

const softDeleteResultCount = computed(() => {
  const r = softDeleteResult.value || {}
  const raw = pickField(r, ['affected', 'affectedRows', 'updated', 'deleted', 'softDeleted', 'matched', 'affectedCount'])
  const n = Number(raw)
  return Number.isFinite(n) ? n : (raw === undefined ? 0 : 0)
})

const softDeleteNotFound = computed<string[]>(() => {
  const raw = pickField(softDeleteResult.value, ['notFound', 'notFoundIds', 'missingIds', 'unmatched'])
  return Array.isArray(raw) ? raw.map(String) : []
})

const softDeleteResultTitle = computed(() => {
  const dryRun = softDeleteForm.dryRun
  return dryRun
    ? `预演完成：补全后影响 ${formatNumber(softDeleteCount.value ?? 0)} 行（未写库）`
    : `软删除完成：已处理 ${formatNumber(softDeleteCount.value ?? 0)} 行`
})

function openSoftDelete(bucket: any) {
  // 每次打开都重置为 dry-run + 安全默认值：绝不记住上一次「真实执行」的状态
  softDeleteForm.configId = reconcileForm.configId
  softDeleteForm.billType = bucket?.billType || reconcileForm.billType || undefined
  softDeleteForm.text = bucketSourceIds(bucket).join('\n')
  softDeleteForm.dryRun = true
  softDeleteForm.confirm = ''
  softDeleteCount.value = undefined
  softDeleteResult.value = null
  softDeleteOpen.value = true
}

/** 粘贴时把剪贴板内容先归一（Excel 一列粘贴会带制表符/空格） */
function onSoftDeletePaste(e: ClipboardEvent) {
  const text = e.clipboardData?.getData('text')
  if (!text) return
  e.preventDefault()
  const ids = normalizeSourceIds(text)
  softDeleteForm.text = ids.join('\n')
}

/** 切换 dry-run：从预演切到真实执行时清空确认词，且重置上一次结果 */
function onSoftDeleteDryRunChange(e: any) {
  const checked = e?.target?.checked ?? !softDeleteForm.dryRun
  softDeleteForm.dryRun = checked
  softDeleteForm.confirm = ''
  softDeleteResult.value = null
}

/**
 * 真实执行前的二次确认。
 *
 * 影响行数、单据类型、单号个数都摊在弹框里 —— 用户点的这一刻必须清楚
 * 「动的是哪一类、多少行」，而不是只看到一个红色按钮。
 */
function confirmSoftDelete(): Promise<boolean> {
  return new Promise<boolean>((resolve) => {
    Modal.confirm({
      title: '确认软删除这些单据？',
      content: `单据类型：${softDeleteBillTypeLabel.value}；单号 ${softDeleteIds.value.length} 个；`
        + `预计影响 ${formatNumber(softDeleteCount.value ?? 0)} 行。只按列出的单号处理，不影响该类型的其它单据。`,
      okText: '确认软删除',
      okType: 'danger',
      cancelText: '取消',
      onOk: () => resolve(true),
      onCancel: () => resolve(false),
    })
  })
}

/**
 * 执行软删除。
 *
 * <p>两段式：默认 dry-run 只取「补全后的影响行数」；关闭 dry-run 后先校验确认词，
 * 再弹二次确认，才真正把 `confirm=SOFT_DELETE` 发给后端。</p>
 */
async function runSoftDelete() {
  if (!softDeleteForm.configId) {
    message.warning('请先选择同步配置')
    return
  }
  const ids = softDeleteIds.value
  if (ids.length === 0) {
    message.warning('请先粘贴至少一个数字单号')
    return
  }
  if (!softDeleteForm.dryRun) {
    if (softDeleteForm.confirm.trim() !== SOFT_DELETE_WORD) {
      message.warning(`请输入确认词 ${SOFT_DELETE_WORD} 后再执行`)
      return
    }
    const ok = await confirmSoftDelete()
    if (!ok) return
  }

  const dryRun = softDeleteForm.dryRun
  softDeleteLoading.value = true
  try {
    const res = await syncOpsApi.softDelete({
      configId: softDeleteForm.configId,
      billType: softDeleteForm.billType || undefined,
      sourceIds: ids,
      dryRun,
      confirm: dryRun ? undefined : softDeleteForm.confirm.trim(),
    })
    if (res?.success === false) {
      message.error(res?.message || (dryRun ? '预演未完成' : '软删除未完成'))
      return
    }
    softDeleteResult.value = { ...(res || {}), dryRun }
    const count = Number(pickField(res, ['affected', 'affectedRows', 'updated', 'deleted', 'softDeleted', 'matched', 'affectedCount']))
    softDeleteCount.value = Number.isFinite(count) ? count : 0
    const notFound = softDeleteNotFound.value.length
    if (dryRun) {
      message.info(`预演完成：补全后影响 ${formatNumber(softDeleteCount.value)} 行（未写库）`)
    } else {
      message.success(`软删除完成：已处理 ${formatNumber(softDeleteCount.value)} 行`)
      // 删完刷新对账结果：缓存里的缺失清单已经过期，留着会误导人再删一次。
      // 只刷新数据、不弹对账完成提示 —— 那是另一个动作的反馈，混在一起会让人以为对账是刚跑的。
      void refreshReconcileSilently()
    }
    if (notFound) {
      message.warning(`有 ${notFound} 个单号在本地没有匹配到（可能拼错、已删或不属于该类型）`, 6)
    }
  } catch {
    // 5xx 不暴露堆栈：request 层已统一提示，这里只说明是哪个动作失败
    message.error(dryRun ? '预演失败，请稍后重试' : '软删除失败，请稍后重试')
  } finally {
    softDeleteLoading.value = false
  }
}

/**
 * 静默重跑对账（软删除成功后调用）。
 *
 * <p>不切 loading（弹窗还开着）、不弹成功/失败 message，只把结果换掉。
 * 失败也保持上一次结果不动 —— 软删除已经成功，不能因为对账刷新失败让人以为删除失败。</p>
 */
async function refreshReconcileSilently() {
  if (!reconcileForm.configId) return
  try {
    const res = await syncOpsApi.reconcileDeleted({
      configId: reconcileForm.configId,
      billType: reconcileForm.billType || undefined,
      maxPages: reconcileForm.maxPages || undefined,
    })
    if (res) reconcileResult.value = res
  } catch {
    // 见函数注释：静默失败，保留旧结果
  }
}

async function runReconcile() {
  if (!reconcileForm.configId) {
    message.warning('请先选择同步配置')
    return
  }
  reconcileLoading.value = true
  reconcileResult.value = null
  try {
    const res = await syncOpsApi.reconcileDeleted({
      configId: reconcileForm.configId,
      billType: reconcileForm.billType || undefined,
      maxPages: reconcileForm.maxPages || undefined,
    })
    reconcileResult.value = res || {}
    if (res?.success === false) {
      message.error(res?.message || '对账未完成')
    } else if (reconcileNumbers.value.missing > 0) {
      message.warning(`对账完成：发现 ${reconcileNumbers.value.missing} 条源端已不存在的单据（仅告警，未删除任何数据）`)
    } else {
      message.success('对账完成：未发现源端缺失的单据')
    }
  } catch {
    message.error('对账失败：源平台连接异常或暂无该接口，请稍后重试')
  } finally {
    reconcileLoading.value = false
  }
}

// ── ④-B 资料（主数据）删除对账 ──

const masterForm = reactive<{
  configId?: number | string
  kinds: string[]
}>({
  configId: undefined,
  kinds: [],
})

const masterScanLoading = ref(false)
const masterScanResult = ref<MasterScanResult | null>(null)

/** 对账的按类型明细：优先 results[]，其次 details[] */
const masterScanBuckets = computed<any[]>(() => {
  const r = masterScanResult.value
  if (!r) return []
  const raw = Array.isArray(r.results) ? r.results : Array.isArray(r.details) ? r.details : []
  return raw.map((b: any, index: number) => ({
    ...b,
    __rowKey: `master-${b?.kind ?? index}`,
  }))
})

/** 汇总：引擎若不回顶层合计，就按类型累加 */
const masterScanTotals = computed(() => {
  const r = masterScanResult.value || {}
  const buckets = masterScanBuckets.value
  const sum = (key: 'sourceCount' | 'localCount' | 'missingCount') =>
    buckets.reduce((acc, b: any) => acc + (Number(b?.[key]) || 0), 0)
  return {
    source: Number(pickField(r, ['sourceCount', 'sourceTotal']) ?? sum('sourceCount')) || 0,
    local: Number(pickField(r, ['localCount', 'localTotal']) ?? sum('localCount')) || 0,
    missing: Number(pickField(r, ['missingCount', 'totalMissing']) ?? sum('missingCount')) || 0,
  }
})

const masterScanColumns = [
  { title: '资料类型', key: 'kind', width: 150 },
  { title: '源端编码数', key: 'sourceCount', width: 110, align: 'right' as const },
  { title: '本地档案数', key: 'localCount', width: 110, align: 'right' as const },
  { title: '缺失', key: 'missingCount', width: 90, align: 'center' as const },
  { title: '缺失编码样例', key: 'missingSample', width: 240, ellipsis: true },
  { title: '窗口', key: 'truncated', width: 190 },
  { title: '操作', key: 'action', width: 150, align: 'center' as const },
]

/** 这一类是否被截断（后端可能叫 truncated / sourceTruncated） */
function isTruncated(bucket: MasterScanBucket | null | undefined): boolean {
  const v: unknown = pickField(bucket, ['truncated', 'sourceTruncated', 'localTruncated'])
  return v === true || v === 1 || v === '1' || v === 'true'
}

/**
 * 取这一类的缺失编码样例（去空、去重、保持顺序）。
 *
 * 与单据侧的差别：**资料编码可以是字母 + 数字**（SKU/客户编码），所以这里不剔非数字字符，
 * 只做 trim + 去重；样例若给的是整条记录，则取其中的编码字段。
 */
function normalizeMasterCodes(input: Array<string | number> | string): string[] {
  const lines = Array.isArray(input) ? input.map(String) : String(input ?? '').split(/\r?\n/)
  const seen = new Set<string>()
  const out: string[] = []
  for (const line of lines) {
    const code = String(line ?? '').trim()
    if (!code || seen.has(code)) continue
    seen.add(code)
    out.push(code)
  }
  return out
}

function masterSampleOf(bucket: MasterScanBucket | null | undefined): string[] {
  const raw = pickField(bucket, ['missingSample', 'missingSamples', 'samples', 'missingList', 'codes'])
  const list = Array.isArray(raw) ? raw : []
  const codes = list.map((item: any) => {
    if (item === null || item === undefined) return ''
    if (typeof item === 'object') {
      const code = pickField(item, ['code', 'sourceCode', 'billNo', 'sourceId', 'no', 'id'])
      return code === undefined ? '' : String(code)
    }
    return String(item)
  })
  return normalizeMasterCodes(codes)
}

/** 换配置时清空上一次结果（结果属于某一条配置，留着会串味） */
function onMasterConfigChange() {
  masterScanResult.value = null
}

async function runMasterScan() {
  if (!masterForm.configId) {
    message.warning('请先选择同步配置')
    return
  }
  masterScanLoading.value = true
  masterScanResult.value = null
  try {
    const res = await syncOpsApi.scanMasterDeletion({
      configId: masterForm.configId,
      kinds: masterForm.kinds.length ? [...masterForm.kinds] : undefined,
    })
    masterScanResult.value = res || {}
    if (res?.success === false) {
      // 引擎不可达 / 参数被拒：只显示后端给的一句人话，不渲染堆栈
      message.error(res?.message || '资料对账未完成')
      return
    }
    const totals = masterScanTotals.value
    const truncatedKinds = masterScanBuckets.value.filter(b => isTruncated(b)).length
    if (totals.missing > 0) {
      message.warning(`对账完成：${totals.missing} 个编码在源端没看到（仅告警，未删除任何数据）`, 6)
    } else {
      message.success('对账完成：未发现源端缺失的资料编码')
    }
    if (truncatedKinds > 0) {
      message.warning(`有 ${truncatedKinds} 类的窗口被截断，这些类的缺失数不能当删除依据`, 6)
    }
  } catch {
    // 5xx 的具体原因由 request 层统一提示；这里只说明哪个动作失败
    message.error('资料对账失败，请稍后重试或先检查引擎就绪状态')
  } finally {
    masterScanLoading.value = false
  }
}

// ── ④-C 资料按编码软删除 ──

/** 确认词：与单据软删的 SOFT_DELETE **不同**，后端只认这个 */
const MASTER_SOFT_DELETE_WORD = MASTER_SOFT_DELETE_CONFIRM_WORD

const masterSoftDeleteOpen = ref(false)
const masterSoftDeleteLoading = ref(false)
/** 上一次预演/真实执行回填的匹配数与影响行数 */
const masterSoftMatched = ref<number>(0)
const masterSoftCount = ref<number | undefined>(undefined)
const masterSoftResult = ref<MasterSoftDeleteResult | null>(null)

const masterSoftForm = reactive<{
  configId?: number | string
  kind?: string
  text: string
  /** 默认 dry-run：打开弹窗永远先看影响范围 */
  dryRun: boolean
  confirm: string
}>({
  configId: undefined,
  kind: undefined,
  text: '',
  dryRun: true,
  confirm: '',
})

const masterSoftCodes = computed<string[]>(() => normalizeMasterCodes(masterSoftForm.text))

/** 提交门禁：必须有配置 + 类型 + 至少一个编码；真删必须填对确认词 */
const masterSoftCanSubmit = computed(() => {
  if (!masterSoftForm.configId) return false
  if (!masterSoftForm.kind) return false
  if (masterSoftCodes.value.length === 0) return false
  if (!masterSoftForm.dryRun && masterSoftForm.confirm.trim() !== MASTER_SOFT_DELETE_WORD) return false
  return true
})

const masterSoftKindLabel = computed(() => masterKindLabel(masterSoftForm.kind))

const masterSoftResultCount = computed(() => {
  const r = masterSoftResult.value || {}
  const raw = pickField(r, ['affected', 'affectedRows', 'updated', 'softDeleted', 'matched'])
  const n = Number(raw)
  return Number.isFinite(n) ? n : 0
})

const masterSoftResultTitle = computed(() => (
  masterSoftForm.dryRun
    ? `预演完成：匹配 ${formatNumber(masterSoftMatched.value)} 条，将影响 ${formatNumber(masterSoftCount.value ?? 0)} 行（未写库）`
    : `软删除完成：匹配 ${formatNumber(masterSoftMatched.value)} 条，已处理 ${formatNumber(masterSoftCount.value ?? 0)} 行`
))

/** 打开资料软删弹窗：每次都以 dry-run + 安全默认值开始 */
function openMasterSoftDelete(bucket?: MasterScanBucket | null) {
  masterSoftForm.configId = masterForm.configId
  masterSoftForm.kind = bucket?.kind || masterForm.kinds[0] || undefined
  masterSoftForm.text = bucket ? masterSampleOf(bucket).join('\n') : ''
  masterSoftForm.dryRun = true
  masterSoftForm.confirm = ''
  masterSoftMatched.value = 0
  masterSoftCount.value = undefined
  masterSoftResult.value = null
  masterSoftDeleteOpen.value = true
}

/** 切换 dry-run：清确认词与上一次结果（避免拿旧数字当真删依据） */
function onMasterDryRunChange(e: any) {
  const checked = e?.target?.checked ?? !masterSoftForm.dryRun
  masterSoftForm.dryRun = checked
  masterSoftForm.confirm = ''
  masterSoftResult.value = null
}

/**
 * 真删前的二次确认。
 *
 * 类型、编码个数、预演行数、审计提示都摊在弹框里 —— 点的这一刻必须清楚「动的是哪一类、多少行」。
 */
function confirmMasterSoftDelete(): Promise<boolean> {
  return new Promise<boolean>((resolve) => {
    Modal.confirm({
      title: '确认软删除这些资料？',
      content: `资料类型：${masterSoftKindLabel.value}；编码 ${masterSoftCodes.value.length} 个；`
        + `预演匹配 ${formatNumber(masterSoftMatched.value)} 条，预计影响 ${formatNumber(masterSoftCount.value ?? 0)} 行。`
        + '只按列出的编码处理，不会删除整个类型。',
      okText: '确认软删除',
      okType: 'danger',
      cancelText: '取消',
      onOk: () => resolve(true),
      onCancel: () => resolve(false),
    })
  })
}

/**
 * 执行资料软删（两段式）。
 *
 * <p>dry-run 只取「匹配/影响行数」；关闭 dry-run 后先校验确认词，再弹二次确认，
 * 才把 `confirm=MASTER_SOFT_DELETE` 发给后端。</p>
 */
async function runMasterSoftDelete() {
  if (!masterSoftForm.configId) {
    message.warning('请先选择同步配置')
    return
  }
  if (!masterSoftForm.kind) {
    message.warning('请先选择资料类型')
    return
  }
  const codes = masterSoftCodes.value
  if (codes.length === 0) {
    message.warning('请先粘贴至少一个编码')
    return
  }
  if (!masterSoftForm.dryRun) {
    if (masterSoftForm.confirm.trim() !== MASTER_SOFT_DELETE_WORD) {
      message.warning(`请输入确认词 ${MASTER_SOFT_DELETE_WORD} 后再执行`)
      return
    }
    const ok = await confirmMasterSoftDelete()
    if (!ok) return
  }

  const dryRun = masterSoftForm.dryRun
  masterSoftDeleteLoading.value = true
  try {
    const res = await syncOpsApi.softDeleteMaster({
      configId: masterSoftForm.configId,
      kind: masterSoftForm.kind,
      codes,
      dryRun,
      confirm: dryRun ? undefined : masterSoftForm.confirm.trim(),
    })
    if (res?.success === false) {
      message.error(res?.message || (dryRun ? '资料预演未完成' : '资料软删除未完成'))
      return
    }
    masterSoftResult.value = { ...(res || {}), dryRun }
    const matched = Number(pickField(res, ['matched']))
    masterSoftMatched.value = Number.isFinite(matched) ? matched : 0
    const affected = Number(pickField(res, ['affected', 'affectedRows', 'updated', 'softDeleted']))
    masterSoftCount.value = Number.isFinite(affected) ? affected : 0

    if (dryRun) {
      message.info(`预演完成：匹配 ${formatNumber(masterSoftMatched.value)} 条，将影响 ${formatNumber(masterSoftCount.value)} 行（未写库）`)
    } else {
      message.success(`资料软删除完成：已处理 ${formatNumber(masterSoftCount.value)} 行`)
      // 删完静默刷新对账结果（缓存里的缺失清单已过期，留着会误导人再删一次）
      void refreshMasterScanSilently()
    }
    if (Number(res?.dropped) > 0) {
      message.warning(`有 ${formatNumber(res?.dropped)} 个编码在本地没有匹配到（可能拼错、已删或不属于该类型）`, 6)
    }
  } catch {
    // 不显示堆栈：request 层已统一提示，这里只说明哪个动作失败
    message.error(dryRun ? '资料预演失败，请稍后重试' : '资料软删除失败，请稍后重试')
  } finally {
    masterSoftDeleteLoading.value = false
  }
}

/** 静默重跑资料对账（资料软删成功后调用）：失败保留旧结果，不打扰用户 */
async function refreshMasterScanSilently() {
  if (!masterForm.configId) return
  try {
    const res = await syncOpsApi.scanMasterDeletion({
      configId: masterForm.configId,
      kinds: masterForm.kinds.length ? [...masterForm.kinds] : undefined,
    })
    if (res) masterScanResult.value = res
  } catch {
    // 见函数注释：静默失败
  }
}

// ── ⑤ 本地回填 ──

const COLUMN_OPTIONS = [
  { label: 'status（状态）', value: 'status' },
  { label: 'remark（备注）', value: 'remark' },
  { label: 'auditStatus（审核状态）', value: 'auditStatus' },
  { label: 'cancelStatus（作废状态）', value: 'cancelStatus' },
  { label: 'sourceNo（源单号）', value: 'sourceNo' },
]

const repairForm = reactive<{
  configId?: number | string
  billType?: string
  columns: string[]
  dryRun: boolean
}>({
  configId: undefined,
  billType: undefined,
  columns: ['status'],
  dryRun: true,
})

const repairLoading = ref(false)
const repairResult = ref<RepairResult | null>(null)

const repairBillTypeOptions = computed(() =>
  billTypesOf(repairForm.configId).map(b => ({
    label: b.name ? `${b.name}（${b.code}）` : b.code,
    value: b.code,
  })),
)

const ignoredColumns = computed<string[]>(() => {
  const raw = repairResult.value?.columnsIgnored
  return Array.isArray(raw) ? raw.map(String) : []
})

const appliedColumns = computed<string[]>(() => {
  const raw = repairResult.value?.columnsApplied
  return Array.isArray(raw) ? raw.map(String) : []
})

/** 换配置时清掉已经不属于该配置的单据类型 */
function onRepairConfigChange() {
  repairForm.billType = undefined
}

/**
 * 真写库前的确认框。
 *
 * 用 antd 的 Modal 而不是 window.confirm —— 后者在部分容器里会被拦、样式也不一致。
 * 单独抽成函数是为了让 runRepair 保持线性可读。
 */
function confirmWrite(): Promise<boolean> {
  return new Promise<boolean>((resolve) => {
    Modal.confirm({
      title: '确认写入本地数据？',
      content: '关闭 dry-run 后会真正修改本地业务表的指定列。建议先用 dry-run 确认扫描与更新行数。',
      okText: '确认回填',
      okType: 'danger',
      cancelText: '取消',
      onOk: () => resolve(true),
      onCancel: () => resolve(false),
    })
  })
}

async function runRepair() {
  if (!repairForm.configId) {
    message.warning('请先选择同步配置')
    return
  }
  // 真写库前再确认一次：它直接改业务表，且新值是重放映射算出来的
  if (!repairForm.dryRun) {
    const ok = await confirmWrite()
    if (!ok) return
  }
  // 记下本次意图：后端如果没回 dryRun 字段，也要按「本次是不是 dry-run」说人话
  const dryRun = repairForm.dryRun
  repairLoading.value = true
  repairResult.value = null
  try {
    const res = await syncOpsApi.repair(repairForm.configId, {
      billType: repairForm.billType || undefined,
      dryRun,
      columns: repairForm.columns.length ? repairForm.columns : undefined,
    })
    repairResult.value = { dryRun, ...(res || {}) }
    if (res?.success === false) {
      message.error(res?.message || '回填未完成')
      return
    }
    const updated = formatNumber(res?.updated)
    if (dryRun) {
      message.info(`dry-run 完成：将更新 ${updated} 行（未写入数据库）`)
    } else {
      message.success(`回填完成：已更新 ${updated} 行`)
    }
    if (ignoredColumns.value.length) {
      message.warning(`有 ${ignoredColumns.value.length} 列被忽略：${ignoredColumns.value.join('、')}`, 6)
    }
  } catch {
    // 5xx 的原始堆栈不外露：request 层已节流成一句通用提示，这里只补业务含义
    message.error('回填失败，请稍后重试或先检查引擎就绪状态')
  } finally {
    repairLoading.value = false
  }
}

// ── ⑥ 配置变更审计 ──

const configAuditConfigId = ref<number | string | undefined>(undefined)
const configAuditRows = ref<ConfigAuditItem[]>([])
const configAuditLoading = ref(false)
const configAuditPage = reactive({ pageNum: 1, pageSize: 20, total: 0 })

const configAuditColumns = [
  { title: '同步配置', key: 'configName', width: 180, ellipsis: true },
  { title: '字段', key: 'field', width: 200, ellipsis: true },
  { title: '旧值', key: 'oldValue', width: 200, ellipsis: true },
  { title: '新值', key: 'newValue', width: 200, ellipsis: true },
  { title: '操作人', key: 'operator', width: 130 },
  { title: '时间', key: 'createdAt', width: 180 },
]

const configAuditPagination = computed(() => ({
  current: configAuditPage.pageNum,
  pageSize: configAuditPage.pageSize,
  total: configAuditPage.total,
  showSizeChanger: true,
  pageSizeOptions: ['10', '20', '50', '100'],
  showTotal: (total: number) => `共 ${total} 条`,
}))

/** 敏感字段：只显示「是否变更」，不回显口令内容 */
const SENSITIVE_FIELDS = ['sourcepassword', 'password', 'secret', 'token']

const CONFIG_FIELD_LABELS: Record<string, string> = {
  displayname: '显示名称',
  baseurl: 'API 地址',
  sourceusername: '登录账号',
  sourcepassword: '登录密码',
  syncmode: '同步方式',
  synccron: '同步频率',
  autosyncenabled: '自动同步',
  phase: '切换阶段',
  heartbeatinterval: '心跳间隔',
  verifylimit: '验证同步条数',
  billtypes: '同步单据类型',
  mappingprofile: '字段映射方案',
  remark: '备注',
  status: '启用状态',
}

function auditFieldLabel(row: ConfigAuditItem): string {
  const raw = String(pickField(row, ['fieldName', 'field', 'column', 'property']) ?? '')
  if (!raw) return '-'
  const label = CONFIG_FIELD_LABELS[raw.toLowerCase()]
  return label ? `${label}（${raw}）` : raw
}

/**
 * 值展示：敏感字段只显示「已变更」，不回显口令明文；空值显示 -；对象转 JSON。
 *
 * 审计表本身可能就存了口令的密文/明文，界面上再铺一遍等于二次泄露 ——
 * 所以只要字段名命中敏感名单，一律只说「变了」，不说「变成了什么」。
 */
function auditValueText(row: ConfigAuditItem, key: 'oldValue' | 'newValue'): string {
  const field = String(pickField(row, ['fieldName', 'field', 'column', 'property']) ?? '')
  if (SENSITIVE_FIELDS.includes(field.toLowerCase())) {
    return row[key] === undefined || row[key] === null || row[key] === '' ? '-' : '（已变更）'
  }
  return displayValue(row[key])
}

function displayValue(value: any): string {
  if (value === undefined || value === null || value === '') return '-'
  if (typeof value === 'object') {
    try { return JSON.stringify(value) } catch { return String(value) }
  }
  return String(value)
}

async function loadConfigAudit() {
  configAuditLoading.value = true
  try {
    const res = await syncOpsApi.configAudit({
      configId: configAuditConfigId.value || undefined,
      pageNum: configAuditPage.pageNum,
      pageSize: configAuditPage.pageSize,
    })
    configAuditRows.value = withRowKeys(res.records, 'cfg-audit')
    configAuditPage.total = res.total
  } catch {
    configAuditRows.value = []
    configAuditPage.total = 0
    message.error('加载配置变更审计失败，请稍后重试')
  } finally {
    configAuditLoading.value = false
  }
}

function onConfigAuditConfigChange() {
  configAuditPage.pageNum = 1
  void loadConfigAudit()
}

function onConfigAuditTableChange(pager: { current?: number; pageSize?: number }) {
  const current = Number(pager?.current) || 1
  const size = Number(pager?.pageSize) || configAuditPage.pageSize
  if (current === configAuditPage.pageNum && size === configAuditPage.pageSize) return
  configAuditPage.pageNum = current
  configAuditPage.pageSize = size
  void loadConfigAudit()
}

// ── 行 key：后端不一定给 id，用「序号 + 业务键」兜底，避免表格串行 ──

function withRowKeys<T extends Record<string, any>>(rows: T[], prefix: string): T[] {
  return rows.map((row, index) => ({ ...row, __rowKey: `${prefix}-${row?.id ?? index}` }))
}

// ── 挂载 ──

onMounted(() => {
  // 就绪度 + 漂移 + 配置审计是「一进来就想看」的三块；映射方案列表给下拉用（不发审计请求）
  void loadReadiness()
  void loadDrift()
  void loadConfigAudit()
  void loadProfiles()
})

defineExpose({
  /** 父页面「刷新」按钮可顺带刷新本面板 */
  reload: () => {
    void loadReadiness()
    void loadDrift()
    void loadConfigAudit()
    if (auditProfileId.value) void loadMappingAudit()
  },
})

</script>

<style scoped>
.sync-ops { display: flex; flex-direction: column; gap: 16px; }

.ops-section {
  padding: 12px 16px 16px;
  background: var(--surface);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
}

.section-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.section-heading h4 { margin: 0 0 4px; font-size: 15px; font-weight: 600; }
.section-desc {
  display: block;
  max-width: 760px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-3);
}

.section-alert { margin-bottom: 12px; }

.metric-card {
  padding: 10px 12px;
  background: var(--surface-sunken);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
}
.metric-label { font-size: 12px; color: var(--text-3); margin-bottom: 6px; }
.metric-value { font-size: 15px; font-weight: 600; color: var(--text-1); }

.readiness-message {
  margin-top: 10px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--warning-600, var(--text-2));
}

.filter-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding: 8px 12px;
  background: var(--surface-sunken);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
}
.filter-label { font-size: 12px; color: var(--text-3); }

.form-tip {
  margin-top: 6px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-3);
}

.result-card {
  margin-top: 12px;
  padding: 12px;
  background: var(--surface-sunken);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
}
.result-block { margin-top: 12px; }
.result-title { margin-bottom: 6px; font-size: 13px; font-weight: 600; color: var(--text-1); }
.result-message { margin-top: 10px; font-size: 12px; color: var(--text-2); }
.result-error { color: var(--danger-500); }

/* 缺失单号弹窗 */
.missing-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 8px;
}

/* 软删除弹窗 */
.label-extra {
  margin-left: 8px;
  font-size: 12px;
  font-weight: 400;
  color: var(--text-3);
}
.soft-delete-summary { font-size: 12px; line-height: 1.8; }
.soft-delete-notfound { color: var(--warning-600, var(--text-2)); word-break: break-all; }

.text-muted { color: var(--text-3); }

.mono { font-family: Consolas, Menlo, monospace; font-size: 12px; }

/* 资料缺失编码样例：长编码列表不撑破列宽 */
.sample-text { display: inline-block; max-width: 100%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; vertical-align: bottom; }
</style>
