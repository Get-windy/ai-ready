<template>
  <ErrorBoundary>
    <PageContainer full-height>
      <template #header>
        <div class="dept-page-header">
          <div class="dept-page-header-left">
            <a-breadcrumb>
              <a-breadcrumb-item>
                <router-link to="/">
                  首页
                </router-link>
              </a-breadcrumb-item>
              <a-breadcrumb-item>组织架构</a-breadcrumb-item>
            </a-breadcrumb>
            <h2 class="dept-page-header-title">
              组织架构
            </h2>
          </div>
          <div class="dept-page-header-right">
            <a-space :size="8">
              <a-button
                v-permission="'tenant-admin:org:auth'"
                @click="openAuth"
              >
                组织授权
              </a-button>
              <a-button @click="toggleExpandAll">
                {{ expandAll ? '全部折叠' : '全部展开' }}
              </a-button>
              <a-button
                :loading="loading"
                @click="load"
              >
                <template #icon>
                  <ReloadOutlined />
                </template>
                刷新
              </a-button>
              <a-button
                v-permission="'tenant-admin:org:create'"
                @click="openOrgCreate(null)"
              >
                <template #icon>
                  <PlusOutlined />
                </template>
                新增组织
              </a-button>
              <a-button
                v-permission="'tenant-admin:department:create'"
                @click="openDeptCreate(null)"
              >
                <template #icon>
                  <PlusOutlined />
                </template>
                新增部门
              </a-button>
            </a-space>
          </div>
        </div>
      </template>

      <PageTabs
        v-model:active-key="pageTab"
        :tabs="PAGE_TABS"
        class="dept-page-tabs"
      >
        <a-tab-pane
          key="org"
          tab="组织架构"
        >
      <a-alert
        type="info"
        show-icon
        class="dept-hint"
      >
        <template #message>
          组织 = 业务 / 账务归属（法人 COMPANY → 分公司 / 门店 / 仓库）；部门 = 数据可见范围
        </template>
        <template #description>
          两棵树合并展示：组织子树挂在虚拟根下（来自 `sys_org`），部门子树沿用既有部门层级（来自 `sys_department`，语义未改动）。
          法人信息只在「公司(法人)」节点可填；每个组织只读显示「所属法人」，其口径由后端一条查询给出、不靠遍历祖先猜。
        </template>
      </a-alert>

      <div class="org-layout">
        <div class="org-tree-pane">
          <ColumnConfigTable
            v-model:expanded-row-keys="expandedKeys"
            :column-defs="columns"
            storage-key="system-department-tree-columns"
            :min-rows="0"
            :data-source="treeData"
            :loading="loading"
            :pagination="false"
            :scroll="{ x: 900, y: 'calc(100vh - 360px)' }"
            row-key="key"
            size="middle"
            :custom-row="customRow"
          >
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'name'">
                <span class="dept-name">{{ record.name }}</span>
                <a-tag
                  v-if="record.nodeType === 'ORG'"
                  :color="record.isLegalEntity ? 'gold' : 'blue'"
                  class="dept-tag"
                >
                  {{ record.orgTypeLabel || record.orgType }}
                </a-tag>
                <a-tag
                  v-else-if="record.nodeType === 'DEPT'"
                  color="green"
                  class="dept-tag"
                >
                  部门
                </a-tag>
                <a-tag
                  v-if="isDisabled(record)"
                  color="red"
                  class="dept-tag"
                >
                  停用
                </a-tag>
              </template>

              <template v-else-if="column.key === 'code'">
                <span class="dept-code">{{ record.code || '—' }}</span>
              </template>

              <template v-else-if="column.key === 'legalEntity'">
                <span>{{ record.nodeType === 'ORG' ? (record.legalEntityName || '—') : '—' }}</span>
              </template>

              <template v-else-if="column.key === 'action'">
                <a-space :size="8">
                  <template v-if="record.nodeType === 'ORG'">
                    <a
                      v-permission="'tenant-admin:org:create'"
                      @click="openOrgCreate(asNode(record))"
                    >新增下级</a>
                    <a
                      v-permission="'tenant-admin:org:edit'"
                      @click="openOrgEdit(asNode(record))"
                    >编辑</a>
                    <a
                      v-permission="'tenant-admin:org:edit'"
                      @click="onToggleOrgStatus(asNode(record))"
                    >{{ isDisabled(record) ? '启用' : '停用' }}</a>
                    <a-popconfirm
                      title="确定删除该组织吗？（有子组织或已绑定用户时会被拒绝，请改用停用）"
                      ok-text="删除"
                      cancel-text="取消"
                      @confirm="onDeleteOrg(asNode(record))"
                    >
                      <a
                        v-permission="'tenant-admin:org:delete'"
                        class="dept-danger"
                      >删除</a>
                    </a-popconfirm>
                  </template>
                  <template v-else-if="record.nodeType === 'DEPT'">
                    <a
                      v-permission="'tenant-admin:department:create'"
                      @click="openDeptCreate(asNode(record))"
                    >新增下级</a>
                    <a
                      v-permission="'tenant-admin:department:edit'"
                      @click="openDeptEdit(asNode(record))"
                    >编辑</a>
                    <a-popconfirm
                      title="确定删除该部门吗？（有下级部门或已挂员工时会被拒绝）"
                      ok-text="删除"
                      cancel-text="取消"
                      @confirm="onDeleteDept(asNode(record))"
                    >
                      <a
                        v-permission="'tenant-admin:department:delete'"
                        class="dept-danger"
                      >删除</a>
                    </a-popconfirm>
                  </template>
                </a-space>
              </template>
            </template>
          </ColumnConfigTable>
        </div>

        <div class="org-detail-pane">
          <a-empty
            v-if="!selectedNode || selectedNode.nodeType === 'ROOT'"
            description="在左侧选择组织或部门查看详情"
          />
          <a-spin
            v-else
            :spinning="detailLoading"
          >
            <a-tabs v-model:active-key="activeTab">
              <a-tab-pane
                v-if="selectedNode.nodeType === 'ORG'"
                key="org"
                tab="组织信息"
              >
                <a-descriptions
                  :column="1"
                  bordered
                  size="small"
                >
                  <a-descriptions-item label="组织名称">
                    {{ orgDetail?.name || '—' }}
                  </a-descriptions-item>
                  <a-descriptions-item label="组织编码">
                    {{ orgDetail?.code || '—' }}
                  </a-descriptions-item>
                  <a-descriptions-item label="组织类型">
                    {{ orgDetail?.orgTypeLabel || orgDetail?.orgType || '—' }}
                  </a-descriptions-item>
                  <a-descriptions-item label="上级组织">
                    {{ orgDetail?.parentName || '顶级' }}
                  </a-descriptions-item>
                  <a-descriptions-item label="所属法人">
                    <span class="dept-readonly-legal">{{ orgDetail?.legalEntityName || '—' }}</span>
                  </a-descriptions-item>
                  <a-descriptions-item label="状态">
                    {{ orgDetail?.status === 1 ? '启用' : '停用' }}
                  </a-descriptions-item>
                  <a-descriptions-item label="排序号">
                    {{ orgDetail?.sortNo ?? 0 }}
                  </a-descriptions-item>
                  <a-descriptions-item label="备注">
                    {{ orgDetail?.remark || '—' }}
                  </a-descriptions-item>
                </a-descriptions>
              </a-tab-pane>

              <a-tab-pane
                v-if="selectedNode.nodeType === 'ORG'"
                key="legal"
                tab="法人信息"
              >
                <template v-if="orgDetail?.isLegalEntity">
                  <a-descriptions
                    :column="1"
                    bordered
                    size="small"
                  >
                    <a-descriptions-item label="法人代表">
                      {{ orgDetail?.legalPerson || '—' }}
                    </a-descriptions-item>
                    <a-descriptions-item label="统一社会信用代码">
                      {{ orgDetail?.taxNo || '—' }}
                    </a-descriptions-item>
                    <a-descriptions-item label="注册地址">
                      {{ orgDetail?.regAddress || '—' }}
                    </a-descriptions-item>
                    <a-descriptions-item label="开票抬头">
                      {{ orgDetail?.invoiceTitle || '—' }}
                    </a-descriptions-item>
                    <a-descriptions-item label="开户行">
                      {{ orgDetail?.bankName || '—' }}
                    </a-descriptions-item>
                    <a-descriptions-item label="银行账号">
                      {{ orgDetail?.bankAccount || '—' }}
                    </a-descriptions-item>
                  </a-descriptions>
                </template>
                <a-alert
                  v-else
                  type="info"
                  show-icon
                  message="该节点不是法人"
                  description="只有「公司(法人)」类型的组织才可维护法人信息；它的所属法人见「组织信息」页签。"
                />
              </a-tab-pane>

              <a-tab-pane
                v-if="selectedNode.nodeType === 'DEPT'"
                key="dept"
                tab="部门信息"
              >
                <a-descriptions
                  :column="1"
                  bordered
                  size="small"
                >
                  <a-descriptions-item label="部门名称">
                    {{ deptDetail?.departmentName || selectedNode.name }}
                  </a-descriptions-item>
                  <a-descriptions-item label="部门编码">
                    {{ deptDetail?.departmentCode || '—' }}
                  </a-descriptions-item>
                  <a-descriptions-item label="上级部门">
                    {{ deptDetail?.parentName || '顶级' }}
                  </a-descriptions-item>
                  <a-descriptions-item label="负责人">
                    {{ deptDetail?.leaderName || '—' }}
                  </a-descriptions-item>
                  <a-descriptions-item label="祖级路径">
                    {{ deptDetail?.path || '—' }}
                  </a-descriptions-item>
                </a-descriptions>
              </a-tab-pane>
            </a-tabs>
          </a-spin>
        </div>
      </div>
        </a-tab-pane>

        <!-- 账套管理（B7-3）：法人 ↔ 账套；单人单法人阶段通常仅 1 行 -->
        <a-tab-pane
          key="book"
          tab="账套管理"
        >
          <a-alert
            type="info"
            show-icon
            class="dept-hint"
          >
            <template #message>
              账套 = 法人级核算主体（一个法人至多一本账）
            </template>
            <template #description>
              账套必须绑在「公司(法人)」组织上。当前阶段一个租户只允许启用 1 个账套；其余先建结构、置为未启用，留给以后的多法人。
            </template>
          </a-alert>

          <div class="book-toolbar">
            <a-space :size="8">
              <a-button
                v-permission="'tenant-admin:accounting-book:create'"
                @click="openBookCreate"
              >
                <template #icon>
                  <PlusOutlined />
                </template>
                新增账套
              </a-button>
              <a-button
                :loading="bookLoading"
                @click="loadBooks"
              >
                <template #icon>
                  <ReloadOutlined />
                </template>
                刷新
              </a-button>
            </a-space>
          </div>

          <ArVxeTable
            :columns="bookColumns"
            :data-source="books"
            :loading="bookLoading"
            :pagination="false"
            row-key="id"
            size="middle"
           :scroll="{ x: 'max-content' }">
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'orgName'">
                {{ record.orgName || '—' }}
              </template>
              <template v-else-if="column.key === 'status'">
                <a-tag :color="record.status === 1 ? 'green' : 'default'">
                  {{ record.status === 1 ? '启用' : '未启用' }}
                </a-tag>
              </template>
              <template v-else-if="column.key === 'action'">
                <a-space :size="8">
                  <a
                    v-permission="'tenant-admin:accounting-book:edit'"
                    @click="openBookEdit(asBook(record))"
                  >编辑</a>
                  <a
                    v-permission="'tenant-admin:accounting-book:toggle'"
                    @click="onToggleBook(asBook(record))"
                  >{{ record.status === 1 ? '停用' : '启用' }}</a>
                  <a-popconfirm
                    title="确定删除该账套吗？"
                    ok-text="删除"
                    cancel-text="取消"
                    @confirm="onDeleteBook(asBook(record))"
                  >
                    <a
                      v-permission="'tenant-admin:accounting-book:delete'"
                      class="dept-danger"
                    >删除</a>
                  </a-popconfirm>
                </a-space>
              </template>
            </template>
          </ArVxeTable>

          <!-- 账套新建 / 编辑 -->
          <a-modal
            v-model:open="bookFormVisible"
            :title="bookEditingId ? '编辑账套' : '新增账套'"
            :confirm-loading="bookSaving"
            :width="560"
            @ok="onSubmitBook"
          >
            <a-form
              ref="bookFormRef"
              :model="bookForm"
              :rules="bookRules"
              :label-col="{ span: 6 }"
              :wrapper-col="{ span: 16 }"
            >
              <a-form-item
                label="所属法人"
                name="orgId"
              >
                <a-tree-select
                  v-model:value="bookForm.orgId"
                  :tree-data="legalOrgOptions"
                  :dropdown-style="{ maxHeight: '320px', overflow: 'auto' }"
                  placeholder="选择「公司(法人)」组织"
                  allow-clear
                  tree-default-expand-all
                />
              </a-form-item>
              <a-form-item
                label="账套编码"
                name="code"
              >
                <a-input
                  v-model:value="bookForm.code"
                  placeholder="同租户内唯一，如 BOOK-001"
                  :maxlength="64"
                />
              </a-form-item>
              <a-form-item
                label="账套名称"
                name="name"
              >
                <a-input
                  v-model:value="bookForm.name"
                  placeholder="如：主账套"
                  :maxlength="100"
                />
              </a-form-item>
              <a-form-item
                label="科目表"
                name="chartOfAccounts"
              >
                <a-input
                  v-model:value="bookForm.chartOfAccounts"
                  placeholder="如：企业会计准则"
                  :maxlength="64"
                />
              </a-form-item>
              <a-form-item
                label="会计年度起始"
                name="fiscalYearStart"
              >
                <a-input
                  v-model:value="bookForm.fiscalYearStart"
                  placeholder="MM-DD，如 01-01"
                  :maxlength="5"
                />
              </a-form-item>
              <a-form-item
                label="记账本位币"
                name="currency"
              >
                <a-input
                  v-model:value="bookForm.currency"
                  placeholder="如 CNY"
                  :maxlength="16"
                />
              </a-form-item>
              <a-form-item
                label="状态"
                name="status"
              >
                <a-radio-group v-model:value="bookForm.status">
                  <a-radio :value="1">
                    启用
                  </a-radio>
                  <a-radio :value="0">
                    未启用
                  </a-radio>
                </a-radio-group>
              </a-form-item>
              <a-form-item
                label="备注"
                name="remark"
              >
                <a-textarea
                  v-model:value="bookForm.remark"
                  :rows="2"
                  :maxlength="500"
                />
              </a-form-item>
            </a-form>
          </a-modal>
        </a-tab-pane>
      </PageTabs>

      <!-- 组织新建 / 编辑 -->
      <a-modal
        v-model:open="orgFormVisible"
        :title="orgEditingId ? '编辑组织' : '新增组织'"
        :confirm-loading="orgSaving"
        :width="680"
        @ok="onSubmitOrg"
      >
        <a-form
          ref="orgFormRef"
          :model="orgForm"
          :rules="orgRules"
          :label-col="{ span: 6 }"
          :wrapper-col="{ span: 17 }"
        >
          <a-tabs v-model:active-key="orgFormTab">
            <a-tab-pane
              key="base"
              tab="组织信息"
            >
              <a-form-item
                label="上级组织"
                name="parentId"
              >
                <a-tree-select
                  v-model:value="orgForm.parentId"
                  :tree-data="parentOptions"
                  :dropdown-style="{ maxHeight: '320px', overflow: 'auto' }"
                  placeholder="不选则为顶级组织"
                  allow-clear
                  tree-default-expand-all
                />
              </a-form-item>
              <a-form-item
                label="组织名称"
                name="name"
              >
                <a-input
                  v-model:value="orgForm.name"
                  placeholder="如：华东分公司"
                  :maxlength="100"
                />
              </a-form-item>
              <a-form-item
                label="组织编码"
                name="code"
              >
                <a-input
                  v-model:value="orgForm.code"
                  placeholder="同租户内唯一，如 C001"
                  :maxlength="64"
                />
              </a-form-item>
              <a-form-item
                label="组织类型"
                name="orgType"
              >
                <a-select
                  v-model:value="orgForm.orgType"
                  :options="ORG_TYPE_OPTIONS"
                  placeholder="请选择组织类型"
                  @change="onOrgTypeChange"
                />
              </a-form-item>
              <a-form-item
                label="状态"
                name="status"
              >
                <a-radio-group v-model:value="orgForm.status">
                  <a-radio :value="1">
                    启用
                  </a-radio>
                  <a-radio :value="0">
                    停用
                  </a-radio>
                </a-radio-group>
              </a-form-item>
              <a-form-item
                label="排序号"
                name="sortNo"
              >
                <a-input-number
                  v-model:value="orgForm.sortNo"
                  :min="0"
                  :max="9999"
                  style="width: 160px"
                />
              </a-form-item>
              <a-form-item
                label="备注"
                name="remark"
              >
                <a-textarea
                  v-model:value="orgForm.remark"
                  :rows="2"
                  :maxlength="500"
                />
              </a-form-item>
            </a-tab-pane>

            <a-tab-pane
              key="legal"
              tab="法人信息"
            >
              <a-alert
                v-if="orgForm.orgType !== 'COMPANY'"
                type="info"
                show-icon
                class="org-form-hint"
                message="仅「公司(法人)」类型可维护法人信息"
                description="其他类型的组织会归属到树上最近的「公司(法人)」节点。"
              />
              <template v-else>
                <a-form-item
                  label="法人代表"
                  name="legalPerson"
                >
                  <a-input
                    v-model:value="orgForm.legalPerson"
                    :maxlength="64"
                  />
                </a-form-item>
                <a-form-item
                  label="统一社会信用代码"
                  name="taxNo"
                >
                  <a-input
                    v-model:value="orgForm.taxNo"
                    :maxlength="64"
                  />
                </a-form-item>
                <a-form-item
                  label="注册地址"
                  name="regAddress"
                >
                  <a-input
                    v-model:value="orgForm.regAddress"
                    :maxlength="255"
                  />
                </a-form-item>
                <a-form-item
                  label="开票抬头"
                  name="invoiceTitle"
                >
                  <a-input
                    v-model:value="orgForm.invoiceTitle"
                    :maxlength="200"
                  />
                </a-form-item>
                <a-form-item
                  label="开户行"
                  name="bankName"
                >
                  <a-input
                    v-model:value="orgForm.bankName"
                    :maxlength="128"
                  />
                </a-form-item>
                <a-form-item
                  label="银行账号"
                  name="bankAccount"
                >
                  <a-input
                    v-model:value="orgForm.bankAccount"
                    :maxlength="64"
                  />
                </a-form-item>
                <a-form-item
                  v-if="orgEditingId"
                  label="所属法人"
                >
                  <span class="dept-readonly-legal">{{ orgForm.legalEntityName || '（自身）' }}</span>
                </a-form-item>
              </template>
            </a-tab-pane>
          </a-tabs>
        </a-form>
      </a-modal>

      <!-- 部门新建 / 编辑 -->
      <a-modal
        v-model:open="deptFormVisible"
        :title="deptEditingId ? '编辑部门' : '新增部门'"
        :confirm-loading="deptSaving"
        :width="620"
        @ok="onSubmitDept"
      >
        <a-form
          ref="deptFormRef"
          :model="deptForm"
          :rules="deptRules"
          :label-col="{ span: 5 }"
          :wrapper-col="{ span: 18 }"
        >
          <a-form-item
            label="上级部门"
            name="parentId"
          >
            <a-tree-select
              v-model:value="deptForm.parentId"
              :tree-data="deptParentOptions"
              :dropdown-style="{ maxHeight: '320px', overflow: 'auto' }"
              placeholder="不选则为顶级部门"
              allow-clear
              tree-default-expand-all
            />
          </a-form-item>
          <a-form-item
            label="部门名称"
            name="departmentName"
          >
            <a-input
              v-model:value="deptForm.departmentName"
              placeholder="如：财务部"
              :maxlength="50"
            />
          </a-form-item>
          <a-form-item
            label="部门编码"
            name="departmentCode"
          >
            <a-input
              v-model:value="deptForm.departmentCode"
              placeholder="分级编码，如 10（一级）、1001（二级）"
              :maxlength="30"
            />
          </a-form-item>
          <a-form-item
            label="负责人"
            name="leaderName"
          >
            <a-input
              v-model:value="deptForm.leaderName"
              placeholder="选填"
              :maxlength="50"
            />
          </a-form-item>
          <a-form-item
            label="排序号"
            name="sort"
          >
            <a-input-number
              v-model:value="deptForm.sort"
              :min="0"
              :max="9999"
              style="width: 160px"
            />
          </a-form-item>
          <a-form-item
            label="状态"
            name="status"
          >
            <a-radio-group v-model:value="deptForm.status">
              <a-radio :value="0">
                启用
              </a-radio>
              <a-radio :value="1">
                停用
              </a-radio>
            </a-radio-group>
          </a-form-item>
          <a-form-item
            label="备注"
            name="description"
          >
            <a-textarea
              v-model:value="deptForm.description"
              :rows="2"
              :maxlength="200"
            />
          </a-form-item>
        </a-form>
      </a-modal>

      <!-- 组织授权：用户 ↔ 组织多选 + 默认组织单选 -->
      <a-modal
        v-model:open="authVisible"
        title="组织授权"
        :confirm-loading="authSaving"
        :width="560"
        @ok="onSubmitAuth"
      >
        <a-form :label-col="{ span: 5 }" :wrapper-col="{ span: 18 }">
          <a-form-item label="用户">
            <a-select
              v-model:value="authForm.userId"
              show-search
              option-filter-prop="label"
              :options="userOptions"
              placeholder="请选择用户"
              :loading="userLoading"
              @change="loadUserAuth"
            />
          </a-form-item>
          <a-form-item label="授权组织">
            <a-tree
              v-if="orgTreeForAuth.length"
              v-model:checked-keys="authForm.checkedKeys"
              checkable
              :tree-data="orgTreeForAuth"
              :field-names="authFieldNames"
              :default-expand-all="true"
            />
            <a-empty
              v-else
              description="暂无组织，请先新增组织"
            />
          </a-form-item>
          <a-form-item label="默认组织">
            <a-radio-group v-model:value="authForm.defaultOrgId">
              <a-radio
                v-for="oid in authForm.checkedKeys"
                :key="oid"
                :value="oid"
              >
                {{ orgNameOf(oid) }}
              </a-radio>
            </a-radio-group>
            <div class="org-form-hint">
              默认组织决定新建单据时的默认归属。
            </div>
          </a-form-item>
        </a-form>
      </a-modal>
    </PageContainer>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import ArVxeTable from '@/components/ArVxeTable/index.vue'
import { computed, onMounted, reactive, ref } from 'vue'
import { message, type FormInstance } from 'ant-design-vue'
import type { RuleObject } from 'ant-design-vue/es/form'
import { PlusOutlined, ReloadOutlined } from '@ant-design/icons-vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import PageTabs from '@/components/PageTabs/PageTabs.vue'
import ColumnConfigTable from '@/components/ColumnConfigTable/index.vue'
import departmentApi, { type DepartmentInfo } from '@/api/department'
import orgApi, { ORG_TYPE_OPTIONS, type OrgInfo, type OrgTreeNode } from '@/api/org'
import accountingBookApi, { type AccountingBook } from '@/api/accountingBook'
import { userApi } from '@/api/user'

/* ── 合并树 ── */
const loading = ref(false)
const treeData = ref<OrgTreeNode[]>([])
const expandedKeys = ref<Array<string | number>>([])
const expandAll = ref(true)
const orgTree = ref<OrgInfo[]>([])

const columns = [
  { title: '名称', key: 'name', dataIndex: 'name', width: 300 },
  { title: '编码', key: 'code', dataIndex: 'code', width: 140 },
  { title: '所属法人', key: 'legalEntity', width: 180 },
  { title: '操作', key: 'action', width: 240, fixed: 'right' as const },
]

/** 后端统一响应经拦截器拆包后可能直接是数组，也可能是 `{ data: [...] }`。两种都兼容。 */
function unwrapList<T>(res: unknown): T[] {
  if (Array.isArray(res)) return res as T[]
  const anyRes = res as Record<string, unknown> | null
  if (anyRes && Array.isArray(anyRes.data)) return anyRes.data as T[]
  return []
}

function collectKeys(list: OrgTreeNode[], out: Array<string | number> = []) {
  for (const node of list) {
    out.push(node.key)
    if (node.children?.length) collectKeys(node.children, out)
  }
  return out
}

async function load() {
  loading.value = true
  try {
    const merged = unwrapList<OrgTreeNode>(await orgApi.getMergedTree())
    treeData.value = merged
    const orgOnly = unwrapList<OrgInfo>(await orgApi.getTree())
    orgTree.value = orgOnly
    if (expandAll.value) {
      expandedKeys.value = collectKeys(treeData.value)
    }
  } catch (err) {
    console.warn('[组织架构] 加载失败', err)
    message.error('组织架构加载失败')
    treeData.value = []
  } finally {
    loading.value = false
  }
}

function toggleExpandAll() {
  expandAll.value = !expandAll.value
  expandedKeys.value = expandAll.value ? collectKeys(treeData.value) : []
}

/* ── 选中与详情 ── */
const selectedNode = ref<OrgTreeNode | null>(null)
const activeTab = ref('org')
const detailLoading = ref(false)
const orgDetail = ref<OrgInfo | null>(null)
const deptDetail = ref<DepartmentInfo | null>(null)

function customRow(record: OrgTreeNode) {
  return { onClick: () => selectNode(record) }
}

/** 表格 slot 的 record 由 antdv 推断为 Record<string, any>，此处收窄回 OrgTreeNode（运行时即同一对象）。 */
function asNode(record: Record<string, any>): OrgTreeNode {
  return record as OrgTreeNode
}

/** 账套表格 slot 的 record 同样收窄回 AccountingBook（运行时即同一对象）。 */
function asBook(record: Record<string, any>): AccountingBook {
  return record as AccountingBook
}

function isDisabled(record: Partial<OrgTreeNode>) {
  if (record.nodeType === 'DEPT') return record.status === 1
  return record.status === 0
}

async function selectNode(node: OrgTreeNode) {
  selectedNode.value = node
  orgDetail.value = null
  deptDetail.value = null
  if (node.nodeType === 'ORG') {
    activeTab.value = 'org'
    detailLoading.value = true
    try {
      orgDetail.value = (await orgApi.getById(node.id)) as unknown as OrgInfo
    } catch (err) {
      message.error((err as Error)?.message || '组织详情加载失败')
    } finally {
      detailLoading.value = false
    }
  } else if (node.nodeType === 'DEPT') {
    activeTab.value = 'dept'
    detailLoading.value = true
    try {
      deptDetail.value = (await departmentApi.getById(node.id)) as unknown as DepartmentInfo
    } catch (err) {
      message.error((err as Error)?.message || '部门详情加载失败')
    } finally {
      detailLoading.value = false
    }
  }
}

/* ── 组织表单 ── */
const orgFormVisible = ref(false)
const orgFormTab = ref('base')
const orgEditingId = ref<number | null>(null)
const orgSaving = ref(false)
const orgFormRef = ref<FormInstance>()
const orgForm = reactive({
  parentId: undefined as number | undefined,
  name: '',
  code: '',
  orgType: 'DEPT' as OrgInfo['orgType'],
  status: 1,
  sortNo: 0,
  remark: '',
  legalEntityName: '',
  legalPerson: '',
  taxNo: '',
  regAddress: '',
  invoiceTitle: '',
  bankName: '',
  bankAccount: '',
})

const orgRules: Record<string, RuleObject | RuleObject[]> = {
  name: [{ required: true, message: '请填写组织名称', trigger: 'blur' }],
  code: [{ required: true, message: '请填写组织编码', trigger: 'blur' }],
  orgType: [{ required: true, message: '请选择组织类型', trigger: 'change' }],
}

/** 合并树里的组织节点（供上级组织树选择用）。 */
function orgTreeNodes(list: OrgTreeNode[], excludeId: number | null): any[] {
  return list
    .filter(node => node.nodeType === 'ORG' && node.id !== excludeId)
    .map(node => ({
      label: node.name,
      value: node.id,
      children: node.children?.length ? orgTreeNodes(node.children, excludeId) : undefined,
    }))
}

const parentOptions = computed(() => orgTreeNodes(treeData.value, orgEditingId.value))

function resetOrgForm() {
  orgForm.parentId = undefined
  orgForm.name = ''
  orgForm.code = ''
  orgForm.orgType = 'DEPT'
  orgForm.status = 1
  orgForm.sortNo = 0
  orgForm.remark = ''
  orgForm.legalEntityName = ''
  orgForm.legalPerson = ''
  orgForm.taxNo = ''
  orgForm.regAddress = ''
  orgForm.invoiceTitle = ''
  orgForm.bankName = ''
  orgForm.bankAccount = ''
}

function onOrgTypeChange() {
  orgFormTab.value = 'base'
}

function openOrgCreate(parent: OrgTreeNode | null) {
  orgEditingId.value = null
  resetOrgForm()
  if (parent) orgForm.parentId = parent.id
  orgFormTab.value = 'base'
  orgFormVisible.value = true
}

async function openOrgEdit(record: OrgTreeNode) {
  orgEditingId.value = record.id
  resetOrgForm()
  orgFormTab.value = 'base'
  orgFormVisible.value = true
  try {
    const detail = (await orgApi.getById(record.id)) as unknown as OrgInfo
    orgDetail.value = detail
    orgForm.parentId = detail.parentId && detail.parentId !== 0 ? detail.parentId : undefined
    orgForm.name = detail.name || ''
    orgForm.code = detail.code || ''
    orgForm.orgType = detail.orgType || 'DEPT'
    orgForm.status = detail.status ?? 1
    orgForm.sortNo = detail.sortNo ?? 0
    orgForm.remark = detail.remark || ''
    orgForm.legalEntityName = detail.legalEntityName || ''
    orgForm.legalPerson = detail.legalPerson || ''
    orgForm.taxNo = detail.taxNo || ''
    orgForm.regAddress = detail.regAddress || ''
    orgForm.invoiceTitle = detail.invoiceTitle || ''
    orgForm.bankName = detail.bankName || ''
    orgForm.bankAccount = detail.bankAccount || ''
  } catch (err) {
    message.error((err as Error)?.message || '组织详情加载失败')
  }
}

async function onSubmitOrg() {
  try {
    await orgFormRef.value?.validate()
  } catch {
    return
  }
  orgSaving.value = true
  try {
    const isCompany = orgForm.orgType === 'COMPANY'
    const payload: Partial<OrgInfo> = {
      parentId: orgForm.parentId ?? 0,
      name: orgForm.name.trim(),
      code: orgForm.code.trim(),
      orgType: orgForm.orgType,
      status: orgForm.status,
      sortNo: orgForm.sortNo,
      remark: orgForm.remark.trim() || undefined,
      legalPerson: isCompany ? (orgForm.legalPerson.trim() || undefined) : undefined,
      taxNo: isCompany ? (orgForm.taxNo.trim() || undefined) : undefined,
      regAddress: isCompany ? (orgForm.regAddress.trim() || undefined) : undefined,
      invoiceTitle: isCompany ? (orgForm.invoiceTitle.trim() || undefined) : undefined,
      bankName: isCompany ? (orgForm.bankName.trim() || undefined) : undefined,
      bankAccount: isCompany ? (orgForm.bankAccount.trim() || undefined) : undefined,
    }
    if (orgEditingId.value !== null) {
      await orgApi.update(orgEditingId.value, payload)
      message.success('组织已更新')
    } else {
      await orgApi.create(payload)
      message.success('组织已创建')
    }
    orgFormVisible.value = false
    await load()
    if (orgEditingId.value !== null) await refreshSelected()
  } catch (err) {
    message.error((err as Error)?.message || '保存失败')
  } finally {
    orgSaving.value = false
  }
}

async function onToggleOrgStatus(record: OrgTreeNode) {
  const next = isDisabled(record) ? 1 : 0
  try {
    await orgApi.updateStatus(record.id, next)
    message.success(next === 1 ? '组织已启用' : '组织已停用')
    await load()
    await refreshSelected()
  } catch (err) {
    message.error((err as Error)?.message || '状态更新失败')
  }
}

async function onDeleteOrg(record: OrgTreeNode) {
  try {
    await orgApi.delete(record.id)
    message.success('组织已删除')
    if (selectedNode.value?.key === record.key) selectedNode.value = null
    await load()
  } catch (err) {
    // 有子组织 / 已绑定用户时后端会拒绝，把它的话原样给用户（比「删除失败」有用）
    message.error((err as Error)?.message || '删除失败')
  }
}

/* ── 部门表单（沿用既有 departmentApi，语义未改动） ── */
const deptFormVisible = ref(false)
const deptEditingId = ref<number | null>(null)
const deptSaving = ref(false)
const deptFormRef = ref<FormInstance>()
const deptForm = reactive({
  parentId: undefined as number | undefined,
  departmentName: '',
  departmentCode: '',
  leaderName: '',
  sort: 0,
  status: 0,
  description: '',
})

const deptRules: Record<string, RuleObject | RuleObject[]> = {
  departmentName: [{ required: true, message: '请填写部门名称', trigger: 'blur' }],
}

function deptTreeNodes(list: OrgTreeNode[], excludeId: number | null): any[] {
  return list
    .filter(node => node.nodeType === 'DEPT' && node.id !== excludeId)
    .map(node => ({
      label: node.name,
      value: node.id,
      children: node.children?.length ? deptTreeNodes(node.children, excludeId) : undefined,
    }))
}

const deptParentOptions = computed(() => deptTreeNodes(treeData.value, deptEditingId.value))

function resetDeptForm() {
  deptForm.parentId = undefined
  deptForm.departmentName = ''
  deptForm.departmentCode = ''
  deptForm.leaderName = ''
  deptForm.sort = 0
  deptForm.status = 0
  deptForm.description = ''
}

function openDeptCreate(parent: OrgTreeNode | null) {
  deptEditingId.value = null
  resetDeptForm()
  if (parent && parent.nodeType === 'DEPT') deptForm.parentId = parent.id
  deptFormVisible.value = true
}

async function openDeptEdit(record: OrgTreeNode) {
  deptEditingId.value = record.id
  resetDeptForm()
  deptFormVisible.value = true
  try {
    const detail = (await departmentApi.getById(record.id)) as unknown as DepartmentInfo
    deptDetail.value = detail
    deptForm.parentId = detail.parentId && detail.parentId !== 0 ? detail.parentId : undefined
    deptForm.departmentName = detail.departmentName || ''
    deptForm.departmentCode = detail.departmentCode || ''
    deptForm.leaderName = detail.leaderName || ''
    deptForm.sort = detail.sort ?? 0
    deptForm.status = detail.status ?? 0
    deptForm.description = detail.description || ''
  } catch (err) {
    message.error((err as Error)?.message || '部门详情加载失败')
  }
}

async function onSubmitDept() {
  try {
    await deptFormRef.value?.validate()
  } catch {
    return
  }
  deptSaving.value = true
  try {
    const payload = {
      parentId: deptForm.parentId ?? 0,
      departmentName: deptForm.departmentName.trim(),
      departmentCode: deptForm.departmentCode.trim() || undefined,
      leaderName: deptForm.leaderName.trim() || undefined,
      sort: deptForm.sort,
      status: deptForm.status,
      description: deptForm.description.trim() || undefined,
    }
    if (deptEditingId.value !== null) {
      await departmentApi.update(deptEditingId.value, payload)
      message.success('部门已更新')
    } else {
      await departmentApi.create(payload)
      message.success('部门已创建')
    }
    deptFormVisible.value = false
    await load()
    await refreshSelected()
  } catch (err) {
    message.error((err as Error)?.message || '保存失败')
  } finally {
    deptSaving.value = false
  }
}

async function onDeleteDept(record: OrgTreeNode) {
  try {
    await departmentApi.delete(record.id)
    message.success('部门已删除')
    if (selectedNode.value?.key === record.key) selectedNode.value = null
    await load()
  } catch (err) {
    message.error((err as Error)?.message || '删除失败')
  }
}

/** 刷新右侧详情（树重载后，选中项仍是同一 key）。 */
async function refreshSelected() {
  const key = selectedNode.value?.key
  if (!key) return
  const found = findByKey(treeData.value, key)
  if (found) await selectNode(found)
  else selectedNode.value = null
}

function findByKey(list: OrgTreeNode[], key: string): OrgTreeNode | null {
  for (const node of list) {
    if (node.key === key) return node
    if (node.children?.length) {
      const hit = findByKey(node.children, key)
      if (hit) return hit
    }
  }
  return null
}

/* ── 组织授权 ── */
const authVisible = ref(false)
const authSaving = ref(false)
const userLoading = ref(false)
const userOptions = ref<Array<{ label: string, value: number }>>([])
const orgTreeForAuth = ref<any[]>([])
const authFieldNames = { children: 'children', title: 'name', key: 'id' }
const authForm = reactive({
  userId: undefined as number | undefined,
  checkedKeys: [] as number[],
  defaultOrgId: undefined as number | undefined,
})

async function openAuth() {
  authForm.userId = undefined
  authForm.checkedKeys = []
  authForm.defaultOrgId = undefined
  authVisible.value = true
  await loadUsers()
  await loadAuthOrgTree()
}

async function loadUsers() {
  if (userOptions.value.length) return
  userLoading.value = true
  try {
    const list = unwrapList<any>(await userApi.getList())
    userOptions.value = list.map(u => ({
      label: u.realName || u.nickname || u.username || String(u.id),
      value: u.id,
    }))
  } catch (err) {
    console.warn('[组织授权] 用户列表加载失败', err)
  } finally {
    userLoading.value = false
  }
}

async function loadAuthOrgTree() {
  try {
    orgTreeForAuth.value = unwrapList<OrgInfo>(await orgApi.getTree())
  } catch (err) {
    console.warn('[组织授权] 组织树加载失败', err)
    orgTreeForAuth.value = []
  }
}

async function loadUserAuth(userId: number) {
  authForm.checkedKeys = []
  authForm.defaultOrgId = undefined
  try {
    const auth = (await orgApi.getUserOrgs(userId)) as unknown as {
      orgIds?: number[]
      defaultOrgId?: number
    }
    authForm.checkedKeys = auth?.orgIds ?? []
    authForm.defaultOrgId = auth?.defaultOrgId ?? undefined
  } catch (err) {
    message.error((err as Error)?.message || '授权信息加载失败')
  }
}

function orgNameMap(list: any[], out: Record<number, string> = {}) {
  for (const node of list) {
    out[node.id] = node.name
    if (node.children?.length) orgNameMap(node.children, out)
  }
  return out
}

const authOrgNames = computed<Record<number, string>>(() => orgNameMap(orgTreeForAuth.value))

function orgNameOf(orgId: number) {
  return authOrgNames.value[orgId] || String(orgId)
}

async function onSubmitAuth() {
  if (!authForm.userId) {
    message.warning('请先选择用户')
    return
  }
  const orgIds = [...authForm.checkedKeys]
  let defaultOrgId = authForm.defaultOrgId
  if (orgIds.length && (!defaultOrgId || !orgIds.includes(defaultOrgId))) {
    defaultOrgId = orgIds[0]
  }
  if (!orgIds.length) defaultOrgId = undefined
  authSaving.value = true
  try {
    await orgApi.assignUserOrgs(authForm.userId, { orgIds, defaultOrgId })
    message.success('组织授权已保存')
    authVisible.value = false
  } catch (err) {
    message.error((err as Error)?.message || '保存失败')
  } finally {
    authSaving.value = false
  }
}

const PAGE_TABS = [
  { key: 'org', label: '组织架构' },
  { key: 'book', label: '账套管理' },
]

/* ── 账套管理（B7-3） ── */
const pageTab = ref('org')
const bookLoading = ref(false)
const books = ref<AccountingBook[]>([])

const bookColumns = [
  { title: '所属法人', key: 'orgName', width: 200 },
  { title: '账套编码', dataIndex: 'code', key: 'code', width: 160 },
  { title: '账套名称', dataIndex: 'name', key: 'name', width: 180 },
  { title: '科目表', dataIndex: 'chartOfAccounts', key: 'chartOfAccounts', width: 160 },
  { title: '会计年度起始', dataIndex: 'fiscalYearStart', key: 'fiscalYearStart', width: 130 },
  { title: '本位币', dataIndex: 'currency', key: 'currency', width: 100 },
  { title: '状态', key: 'status', width: 100 },
  { title: '操作', key: 'action', width: 200, fixed: 'right' as const },
]

/** 可选法人（仅 COMPANY 节点，账套必须绑法人）。 */
function legalOrgNodes(list: OrgInfo[]): any[] {
  return list
    .filter(node => node.orgType === 'COMPANY')
    .map(node => ({
      label: node.name,
      value: node.id,
      children: node.children?.length ? legalOrgNodes(node.children) : undefined,
    }))
}

const legalOrgOptions = computed(() => legalOrgNodes(orgTree.value))

async function loadBooks() {
  bookLoading.value = true
  try {
    books.value = unwrapList<AccountingBook>(await accountingBookApi.list())
  } catch (err) {
    console.warn('[账套管理] 加载失败', err)
    message.error('账套加载失败')
    books.value = []
  } finally {
    bookLoading.value = false
  }
}

const bookFormVisible = ref(false)
const bookSaving = ref(false)
const bookEditingId = ref<number | null>(null)
const bookFormRef = ref<FormInstance>()
const bookForm = reactive({
  orgId: undefined as number | undefined,
  code: '',
  name: '',
  chartOfAccounts: '',
  fiscalYearStart: '01-01',
  currency: 'CNY',
  status: 1,
  remark: '',
})

const bookRules: Record<string, RuleObject | RuleObject[]> = {
  orgId: [{ required: true, message: '请选择所属法人', trigger: 'change' }],
  code: [{ required: true, message: '请填写账套编码', trigger: 'blur' }],
  name: [{ required: true, message: '请填写账套名称', trigger: 'blur' }],
}

function resetBookForm() {
  bookForm.orgId = undefined
  bookForm.code = ''
  bookForm.name = ''
  bookForm.chartOfAccounts = ''
  bookForm.fiscalYearStart = '01-01'
  bookForm.currency = 'CNY'
  bookForm.status = 1
  bookForm.remark = ''
}

function openBookCreate() {
  if (!orgTree.value.length) {
    message.warning('请先在「组织架构」页签维护组织（法人）')
    return
  }
  bookEditingId.value = null
  resetBookForm()
  bookFormVisible.value = true
}

async function openBookEdit(record: AccountingBook) {
  bookEditingId.value = record.id
  resetBookForm()
  try {
    const detail = await accountingBookApi.getById(record.id)
    bookForm.orgId = detail.orgId
    bookForm.code = detail.code
    bookForm.name = detail.name
    bookForm.chartOfAccounts = detail.chartOfAccounts || ''
    bookForm.fiscalYearStart = detail.fiscalYearStart || '01-01'
    bookForm.currency = detail.currency || 'CNY'
    bookForm.status = detail.status ?? 0
    bookForm.remark = detail.remark || ''
    bookFormVisible.value = true
  } catch (err) {
    message.error((err as Error)?.message || '账套详情加载失败')
  }
}

async function onSubmitBook() {
  try {
    await bookFormRef.value?.validate()
  } catch {
    return
  }
  bookSaving.value = true
  try {
    const payload = { ...bookForm }
    if (bookEditingId.value) {
      await accountingBookApi.update(bookEditingId.value, payload)
      message.success('账套已更新')
    } else {
      await accountingBookApi.create(payload)
      message.success('账套已创建')
    }
    bookFormVisible.value = false
    await loadBooks()
  } catch (err) {
    message.error((err as Error)?.message || '保存失败')
  } finally {
    bookSaving.value = false
  }
}

async function onToggleBook(record: AccountingBook) {
  const next = record.status === 1 ? 0 : 1
  try {
    await accountingBookApi.updateStatus(record.id, next)
    message.success(next === 1 ? '账套已启用' : '账套已停用')
    await loadBooks()
  } catch (err) {
    message.error((err as Error)?.message || '操作失败')
  }
}

async function onDeleteBook(record: AccountingBook) {
  try {
    await accountingBookApi.delete(record.id)
    message.success('账套已删除')
    await loadBooks()
  } catch (err) {
    message.error((err as Error)?.message || '删除失败')
  }
}

onMounted(() => {
  load()
  loadBooks()
})
</script>

<style scoped>
.dept-page-header {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
}

.dept-page-header-title {
  margin: 6px 0 0;
  font-size: 18px;
  font-weight: 600;
}

.dept-hint {
  margin-bottom: 12px;
}

.org-layout {
  display: flex;
  gap: 16px;
  align-items: stretch;
}

.org-tree-pane {
  flex: 1 1 auto;
  min-width: 0;
}

.org-detail-pane {
  flex: 0 0 380px;
  border-left: 1px solid var(--border-subtle);
  padding-left: 16px;
}

.dept-name {
  font-weight: 500;
}

.dept-tag {
  margin-left: 8px;
}

.dept-code {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  color: var(--text-2);
}

.dept-readonly-legal {
  color: var(--brand-500);
  font-weight: 500;
}

.dept-danger {
  color: var(--danger-500);
}

.org-form-hint {
  margin-bottom: 12px;
  color: var(--text-3);
  font-size: 12px;
}

.dept-page-tabs {
  margin-top: -4px;
}

.book-toolbar {
  margin-bottom: 12px;
  display: flex;
  justify-content: flex-end;
}
</style>
