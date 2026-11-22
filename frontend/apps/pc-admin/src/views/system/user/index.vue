<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <template #header>
        <div class="user-page-header">
          <div class="user-page-header-left">
            <a-breadcrumb>
              <a-breadcrumb-item>
                <router-link to="/">
                  首页
                </router-link>
              </a-breadcrumb-item>
              <a-breadcrumb-item>用户管理</a-breadcrumb-item>
            </a-breadcrumb>
            <h2 class="user-page-header-title">
              用户管理
            </h2>
          </div>
          <div class="user-page-header-right">
            <span
              v-if="lastUpdateTime"
              class="update-time"
            >更新于 {{ lastUpdateTime }}</span>
            <span
              v-if="autoRefreshCountdown > 0"
              class="auto-refresh-badge"
            >
              <SyncOutlined /> {{ autoRefreshCountdown }}s
            </span>
            <!-- 权限码用 `tenant-admin:user:list`：页面的数据来源就是 GET /user/page，
                 而该端点由 SysUserController 上的 @SaCheckPermission("tenant-admin:user:list") 守卫。
                 原值 `system:user:query` 在 sys_permission 里**不存在**（实测），而 v-permission 是
                 全等匹配 + fail-closed ⇒ 除超管（`*`）外**所有人都看不到这个刷新按钮**。 -->
            <a-button
              v-permission="'tenant-admin:user:list'"
              size="small"
              :loading="refreshLoading"
              @click="debounceClick('refresh', fetchData)"
            >
              <template #icon>
                <ReloadOutlined />
              </template>
              刷新
            </a-button>
            <span class="shortcut-hints">
              <span class="shortcut-hint"><kbd>F5</kbd> 刷新</span>
              <span class="shortcut-hint"><kbd>Ctrl+N</kbd> 新增</span>
              <span class="shortcut-hint"><kbd>双击</kbd> 查看详情</span>
            </span>
          </div>
        </div>
      </template>

      <div
        ref="tableWrap"
        class="user-management"
      >
        <!-- 统计卡片 -->
        <div class="stat-cards">
          <div class="stat-card stat-total">
            <div class="stat-card-body">
              <div class="stat-card-value">
                {{ pagination.total }}
              </div>
              <div class="stat-card-label">
                用户总数
              </div>
            </div>
            <TeamOutlined class="stat-card-icon" />
          </div>
          <div class="stat-card stat-active">
            <div class="stat-card-body">
              <div class="stat-card-value">
                {{ activeCount }}
              </div>
              <div class="stat-card-label">
                正常用户
              </div>
            </div>
            <CheckCircleOutlined class="stat-card-icon" />
          </div>
          <div class="stat-card stat-disabled">
            <div class="stat-card-body">
              <div class="stat-card-value">
                {{ disabledCount }}
              </div>
              <div class="stat-card-label">
                停用用户
              </div>
            </div>
            <StopOutlined class="stat-card-icon" />
          </div>
        </div>

        <a-skeleton
          v-if="loading && tableDataSource.length === 0"
          active
          :paragraph="{ rows: 8 }"
          style="padding: 20px;"
        />
        <BillTableList
          v-else
          ref="tableRef"
          :columns="vxeColumns"
          :data-source="tableDataSource"
          :loading="loading"
          :pagination="pagination"
          :row-key="'id'"
          :filter-fields="filterFields"
          :show-search="false"
          :selectable="true"
          :min-empty-rows="12"
          add-text="新增用户"
          add-permission="tenant-admin:user:create"
          @add="handleAdd"
          @edit="handleEdit"
          @delete="handleDelete"
          @batch-delete="handleBatchDelete"
          @refresh="debounceClick('refresh', fetchData)"
          @page-change="handlePageChange"
          @filter-change="handleFilterChange"
          @selection-change="setSelectedRowKeys"
        >
          <template #empty>
            <div class="empty-state-wrapper">
              <a-empty
                v-if="!hasError"
                description="暂无用户数据"
              >
                <template #image>
                  <TeamOutlined style="font-size: 48px; color: #d9d9d9;" />
                </template>
                <a-button
                  v-permission="'tenant-admin:user:create'"
                  type="primary"
                  size="small"
                  @click="handleAdd"
                >
                  <template #icon>
                    <PlusOutlined />
                  </template>
                  新增第一个用户
                </a-button>
              </a-empty>
              <a-result
                v-else
                status="error"
                title="数据加载失败"
              >
                <template #extra>
                  <a-button
                    type="primary"
                    @click="debounceClick('refresh', fetchData)"
                  >
                    <template #icon>
                      <ReloadOutlined />
                    </template>
                    重新加载
                  </a-button>
                </template>
              </a-result>
            </div>
          </template>

          <template #usernameCell="{ record }">
            <a-space>
              <a-avatar
                :src="record.avatar"
                :size="32"
              >
                {{ record.nickname?.charAt(0) || record.username?.charAt(0) }}
              </a-avatar>
              <div>
                <div class="user-name">
                  {{ record.username }}
                </div>
                <div class="user-nickname">
                  {{ record.nickname }}
                </div>
              </div>
            </a-space>
          </template>
          <template #employeeCell="{ record }">
            <template v-if="employeeBindings[String(record.id)]">
              <div class="user-name">
                {{ employeeBindings[String(record.id)].employeeNo }}
              </div>
              <div class="user-nickname">
                {{ employeeBindings[String(record.id)].employeeName }}
              </div>
            </template>
            <span
              v-else
              style="color: #999;"
            >未绑定</span>
          </template>
          <template #statusCell="{ record }">
            <!-- 状态口径见 AGENTS.md「状态字段规范」：sys_user.status 1=启用/正常、0=停用（与 sys_role 相反） -->
            <a-tag :color="record.status === 1 ? 'success' : 'warning'">
              {{ record.status === 1 ? '正常' : '停用' }}
            </a-tag>
          </template>
          <template #userTypeCell="{ record }">
            <a-tag :color="getUserTypeColor(record.userType)">
              {{ getUserTypeName(record.userType) }}
            </a-tag>
          </template>
          <template #aiCell="{ record }">
            <a-tag
              v-if="record.aiEnabled"
              color="purple"
            >
              AI
            </a-tag>
            <span v-else>-</span>
          </template>
          <template #tenantNameCell="{ record }">
            <span>{{ tenantMap[record.tenantId] || `租户${record.tenantId}` }}</span>
          </template>

          <!-- 7 类数据权限列：列值是可点链接，点击进入该维度的授权设置（行为与 ql361 一致） -->
          <template
            v-for="c in DATA_SCOPE_COLUMNS"
            :key="c.key"
            #[`scope_${c.key}`]="{ record }"
          >
            <a
              class="scope-link"
              @click="handleOpenScope(record, c.key)"
            >{{ scopeText(record.id, c.key) }}</a>
          </template>

          <template #action="{ record }">
            <a-space>
              <a-button
                v-permission="'tenant-admin:user:update'"
                type="link"
                size="small"
                @click="handleEdit(record)"
              >
                编辑
              </a-button>
              <a-button
                v-permission="'tenant-admin:user:assign-role'"
                type="link"
                size="small"
                @click="handleAssignRole(record)"
              >
                分配角色
              </a-button>
              <a-dropdown>
                <a-button
                  type="link"
                  size="small"
                >
                  更多<DownOutlined />
                </a-button>
                <template #overlay>
                  <a-menu>
                    <!--
                      ⚠️ 这里必须用 v-if 而不是 v-permission：a-menu-item 的根节点是
                      Tooltip 组件（非元素根），Vue 的自定义指令挂在组件上不会生效，
                      只会刷「Runtime directive used on component with non-element root node」
                      警告 —— 结果是任何人（含无 system:simulate 的租户管理员）都能看到
                      受限菜单项，点了才被后端 403 拦下。
                    -->
                    <a-menu-item
                      v-if="userStore.hasPermission('tenant-admin:user:reset-password')"
                      @click="handleResetPassword(record)"
                    >
                      <KeyOutlined /> 重置密码
                    </a-menu-item>
                    <!-- 权限预览：以该用户身份查看菜单/按钮/数据可见范围（后端按被模拟用户判定权限） -->
                    <a-menu-item
                      v-if="userStore.hasPermission('system:simulate')"
                      @click="handleSimulate(record)"
                    >
                      <EyeOutlined /> 以该用户身份预览
                    </a-menu-item>
                    <!-- 操作员 ↔ 员工映射：绑定后该账号的操作以员工名义留痕 -->
                    <a-menu-item
                      v-if="userStore.hasPermission('hr:employee:update')"
                      @click="handleOpenBindEmployee(record)"
                    >
                      <TeamOutlined /> {{ employeeBindings[String(record.id)] ? '更换绑定员工' : '绑定员工' }}
                    </a-menu-item>
                    <a-menu-item
                      v-if="userStore.hasPermission('tenant-admin:user:update-status')"
                      @click="handleToggleStatus(record)"
                    >
                      <!-- 1=启用中 ⇒ 该按钮的动作是「停用」；0=已停用 ⇒ 动作是「启用」 -->
                      <StopOutlined /> {{ record.status === 1 ? '停用' : '启用' }}
                    </a-menu-item>
                    <a-menu-divider />
                    <a-menu-item
                      v-if="userStore.hasPermission('tenant-admin:user:delete')"
                      danger
                      @click="handleDelete(record)"
                    >
                      <DeleteOutlined /> 删除
                    </a-menu-item>
                  </a-menu>
                </template>
              </a-dropdown>
            </a-space>
          </template>
        </BillTableList>

        <!-- 用户表单弹窗 -->
        <FullScreenDetail
          :visible="modalVisible"
          :title="modalTitle"
          :save-loading="submittingLoading"
          :show-save-and-new="!isEdit"
          :dirty="formDirty"
          @save="handleModalOk"
          @close="handleFormClose"
          @save-and-new="handleFormSaveAndNew"
        >
          <a-form
            ref="formRef"
            :model="formState"
            :rules="formRules"
            :label-col="{ span: 6 }"
            :wrapper-col="{ span: 16 }"
          >
            <a-form-item
              label="用户名"
              name="username"
            >
              <a-input
                v-model:value="formState.username"
                placeholder="请输入用户名"
                :disabled="isEdit"
              />
            </a-form-item>
            <a-form-item
              label="昵称"
              name="nickname"
            >
              <a-input
                v-model:value="formState.nickname"
                placeholder="请输入昵称"
              />
            </a-form-item>
            <a-form-item
              v-if="!isEdit"
              label="密码"
              name="password"
            >
              <a-input-password
                v-model:value="formState.password"
                placeholder="请输入密码"
              />
            </a-form-item>
            <a-form-item
              label="邮箱"
              name="email"
            >
              <a-input
                v-model:value="formState.email"
                placeholder="请输入邮箱"
              />
            </a-form-item>
            <a-form-item
              label="手机号"
              name="phone"
            >
              <a-input
                v-model:value="formState.phone"
                placeholder="请输入手机号"
              />
            </a-form-item>
            <a-form-item
              label="性别"
              name="gender"
            >
              <a-radio-group v-model:value="formState.gender">
                <a-radio :value="0">
                  未知
                </a-radio>
                <a-radio :value="1">
                  男
                </a-radio>
                <a-radio :value="2">
                  女
                </a-radio>
              </a-radio-group>
            </a-form-item>
            <a-form-item
              label="用户类型"
              name="userType"
            >
              <a-select
                v-model:value="formState.userType"
                size="small"
                placeholder="请选择用户类型"
              >
                <a-select-option
                  v-for="opt in userTypeOptions"
                  :key="opt.value"
                  :value="opt.value"
                >
                  {{ opt.label }}
                </a-select-option>
              </a-select>
            </a-form-item>
            <a-form-item
              label="AI 操作员"
              name="aiEnabled"
            >
              <a-switch v-model:checked="formState.aiEnabled" />
              <span
                style="margin-left: 8px; color: #999; font-size: 12px"
              >开启后，该账号登录会返回能力清单与调用指南入口；一个租户可建多个 AI 操作员；用户名全局唯一，密码由管理员设置</span>
            </a-form-item>
            <a-form-item
              label="状态"
              name="status"
            >
              <!-- 与列表/后端同口径：1=启用/正常、0=停用（AGENTS.md「状态字段规范」） -->
              <a-radio-group v-model:value="formState.status">
                <a-radio :value="1">
                  正常
                </a-radio>
                <a-radio :value="0">
                  停用
                </a-radio>
              </a-radio-group>
            </a-form-item>
          </a-form>
        </FullScreenDetail>

        <!-- 分配角色弹窗 -->
        <a-modal
          v-model:open="roleModalVisible"
          title="分配角色"
          :confirm-loading="roleModalLoading"
          @ok="handleRoleModalOk"
        >
          <a-transfer
            v-model:target-keys="targetRoleKeys"
            :data-source="roleList"
            :titles="['可选角色', '已选角色']"
            :render="(item: any) => item.title"
            show-search
            :filter-option="filterRoleOption"
          />
        </a-modal>

        <!-- 数据权限设置弹窗（对标 ql361「XX数据权限设置」：左侧分类 + 名称/已授权 勾选表） -->
        <a-modal
          v-model:open="scopeModalVisible"
          :title="`${scopeModalTitle}（${scopeTargetUserName}）`"
          width="760px"
          :confirm-loading="scopeSaving"
          ok-text="保存"
          cancel-text="关闭"
          @ok="handleScopeOk"
        >
          <a-spin :spinning="scopeModalLoading">
            <div class="scope-dialog">
              <!-- 左侧分类（维度无分类数据时不显示） -->
              <div
                v-if="scopeCategories.length"
                class="scope-dialog__side"
              >
                <div class="scope-dialog__side-title">
                  分类
                </div>
                <ul class="scope-dialog__categories">
                  <li
                    :class="{ active: scopeCategoryId === '' }"
                    @click="scopeCategoryId = ''"
                  >
                    <span>全部</span>
                    <span class="cnt">{{ scopeTargets.length }}</span>
                  </li>
                  <li
                    v-for="c in scopeCategories"
                    :key="c.name"
                    :class="{ active: scopeCategoryId === c.name }"
                    @click="scopeCategoryId = c.name"
                  >
                    <span>{{ c.name }}</span>
                    <span class="cnt">{{ c.count }}</span>
                  </li>
                </ul>
              </div>

              <div class="scope-dialog__main">
                <div class="scope-dialog__toolbar">
                  <a-space :size="8">
                    <a-input
                      v-model:value="scopeKeyword"
                      placeholder="名称/编号"
                      size="small"
                      style="width: 180px"
                      allow-clear
                    />
                    <a-button
                      size="small"
                      @click="toggleAllScope(true)"
                    >
                      全选
                    </a-button>
                    <a-button
                      size="small"
                      @click="toggleAllScope(false)"
                    >
                      清空
                    </a-button>
                  </a-space>
                  <span class="scope-dialog__summary">已授权 <b>{{ scopeChecked.size }}</b> 项</span>
                </div>
                <div class="scope-dialog__table-wrap">
                  <table class="scope-dialog__table">
                    <thead>
                      <tr>
                        <th>名称</th>
                        <th class="col-auth">
                          已授权
                        </th>
                      </tr>
                    </thead>
                    <tbody>
                      <tr
                        v-for="t in scopeFilteredTargets"
                        :key="t.id"
                      >
                        <td>{{ t.name }}</td>
                        <td class="col-auth">
                          <a-checkbox
                            :checked="scopeChecked.has(t.id)"
                            @change="(e: any) => toggleScopeTarget(t.id, !!e.target.checked)"
                          />
                        </td>
                      </tr>
                      <tr v-if="!scopeFilteredTargets.length">
                        <td
                          colspan="2"
                          class="scope-dialog__empty"
                        >
                          无可授权的对象
                        </td>
                      </tr>
                    </tbody>
                  </table>
                </div>
              </div>
            </div>
          </a-spin>
        </a-modal>

        <!-- 用户详情抽屉（只读）：双击行打开，不提供任何写操作 -->
        <a-drawer
          v-model:open="detailVisible"
          title="用户详情"
          placement="right"
          width="60vw"
          :footer="null"
          destroy-on-close
        >
          <a-spin :spinning="detailLoading">
            <!-- 取数失败：给出错误态与重试入口，不静默显示空 -->
            <a-result
              v-if="detailError"
              status="error"
              title="用户详情加载失败"
              :sub-title="detailError"
            >
              <template #extra>
                <a-button
                  type="primary"
                  @click="loadDetail()"
                >
                  <template #icon>
                    <ReloadOutlined />
                  </template>
                  重新加载
                </a-button>
              </template>
            </a-result>

            <template v-else-if="detailData">
              <div class="detail-user-head">
                <a-avatar
                  :src="detailData.avatar"
                  :size="40"
                >
                  {{ detailData.nickname?.charAt(0) || detailData.username?.charAt(0) }}
                </a-avatar>
                <div>
                  <div class="user-name">
                    {{ detailData.username }}
                  </div>
                  <div class="user-nickname">
                    {{ detailData.nickname || '-' }}
                  </div>
                </div>
              </div>

              <!-- 账号信息：GET /user/{id} -->
              <a-descriptions
                class="detail-block"
                title="账号信息"
                bordered
                :column="2"
                size="small"
              >
                <a-descriptions-item label="用户名">
                  {{ detailData.username || '-' }}
                </a-descriptions-item>
                <a-descriptions-item label="昵称">
                  {{ detailData.nickname || '-' }}
                </a-descriptions-item>
                <a-descriptions-item label="姓名">
                  {{ detailData.realName || '-' }}
                </a-descriptions-item>
                <a-descriptions-item label="手机号">
                  {{ detailData.phone || '-' }}
                </a-descriptions-item>
                <a-descriptions-item label="邮箱">
                  {{ detailData.email || '-' }}
                </a-descriptions-item>
                <a-descriptions-item label="性别">
                  {{ getGenderName(detailData.gender) }}
                </a-descriptions-item>
                <a-descriptions-item label="状态">
                  <a-tag :color="detailData.status === 1 ? 'success' : 'warning'">
                    {{ getStatusName(detailData.status) }}
                  </a-tag>
                </a-descriptions-item>
                <a-descriptions-item label="用户类型">
                  <a-tag :color="getUserTypeColor(detailData.userType ?? -1)">
                    {{ getUserTypeName(detailData.userType ?? -1) }}
                  </a-tag>
                </a-descriptions-item>
              </a-descriptions>

              <!-- 归属信息 -->
              <a-descriptions
                class="detail-block"
                title="归属信息"
                bordered
                :column="2"
                size="small"
              >
                <a-descriptions-item label="所属租户">
                  {{ tenantLabel(detailData.tenantId) }}
                </a-descriptions-item>
                <a-descriptions-item label="所属部门">
                  {{ deptLabel }}
                </a-descriptions-item>
                <!-- 超管身份**按角色**判（2026-09-28 用户裁定：「都应该是角色，不是标记」）。
                     原先读的是 sys_user.is_super_admin / is_tenant_admin 两个字段，
                     而鉴权链早已按角色判（SuperAdminConfig / TenantAdminConfig），
                     字段只在开通时写一次 ⇒ 摘掉角色后这里仍显示"是"，与实际权限相反。 -->
                <a-descriptions-item label="超级管理员">
                  {{ isSuperAdminByRole ? '是' : '否' }}
                </a-descriptions-item>
                <a-descriptions-item label="租户管理员">
                  {{ isTenantAdminByRole ? '是' : '否' }}
                </a-descriptions-item>
              </a-descriptions>

              <!-- 角色：GET /user-permission/user/{id}/role-ids + GET /role/list -->
              <a-descriptions
                class="detail-block"
                title="角色"
                bordered
                :column="1"
                size="small"
              >
                <a-descriptions-item label="已分配角色">
                  <a-spin
                    :spinning="rolesLoading"
                    size="small"
                  >
                    <template v-if="rolesError">
                      <span style="color: #f5222d;">{{ rolesError }}</span>
                      <a-button
                        type="link"
                        size="small"
                        @click="loadDetail(currentDetailId)"
                      >
                        重试
                      </a-button>
                    </template>
                    <a-space
                      v-else-if="roleTags.length"
                      wrap
                    >
                      <a-tag
                        v-for="role in roleTags"
                        :key="role.id"
                        color="blue"
                      >
                        {{ role.name }}
                      </a-tag>
                    </a-space>
                    <!-- 仍在加载时不要断言「暂未分配」，避免把加载中误报成空态 -->
                    <span
                      v-else-if="!rolesLoading"
                      style="color: #999;"
                    >该用户暂未分配任何角色</span>
                  </a-spin>
                </a-descriptions-item>
              </a-descriptions>

              <!-- 时间信息 -->
              <a-descriptions
                class="detail-block"
                title="时间信息"
                bordered
                :column="2"
                size="small"
              >
                <a-descriptions-item label="创建时间">
                  {{ formatDateTime(detailData.createTime) }}
                </a-descriptions-item>
                <a-descriptions-item label="更新时间">
                  {{ formatDateTime(detailData.updateTime) }}
                </a-descriptions-item>
                <a-descriptions-item label="最后登录时间">
                  {{ formatDateTime(detailData.lastLoginTime) }}
                </a-descriptions-item>
                <a-descriptions-item label="最后登录IP">
                  {{ detailData.lastLoginIp || '-' }}
                </a-descriptions-item>
              </a-descriptions>
            </template>

            <a-empty
              v-else-if="!detailLoading"
              description="未找到该用户的信息"
            />
          </a-spin>
        </a-drawer>

        <!-- 重置密码：可随机生成，也可手动输入 -->
        <a-modal
          v-model:open="resetPwdVisible"
          title="重置密码"
          :width="460"
          :confirm-loading="resetPwdLoading"
          ok-text="确认重置"
          cancel-text="取消"
          @ok="handleResetPasswordOk"
        >
          <p style="margin-bottom: 12px;">
            确定要重置用户 "<b>{{ resetPwdUser?.username }}</b>" 的密码吗？
          </p>
          <div style="display: flex; gap: 8px;">
            <a-input
              v-model:value="resetPwdValue"
              placeholder="请输入新密码"
              :maxlength="64"
              @change="resetPwdError = ''"
            />
            <a-button @click="handleGenerateResetPassword">
              随机生成
            </a-button>
          </div>
          <div
            :style="{ marginTop: '6px', fontSize: '12px', color: resetPwdError ? '#f5222d' : '#999' }"
          >
            {{ resetPwdError || '至少 8 位，且包含字母、数字、特殊字符中的至少两种；请重置后立即告知用户' }}
          </div>
        </a-modal>

        <!-- 操作员 ↔ 员工映射：可绑定/换绑/解绑 -->
        <a-modal
          v-model:open="bindEmployeeVisible"
          title="绑定员工"
          :width="520"
          :confirm-loading="bindEmployeeSubmitting"
          ok-text="保存绑定"
          cancel-text="取消"
          @ok="handleBindEmployeeOk"
        >
          <p style="margin-bottom: 12px;">
            操作员：<b>{{ bindEmployeeTarget?.username }}</b>
            <span style="margin-left: 8px; color: #999; font-size: 12px;">（操作员账号全平台唯一，绑定后其操作以员工名义留痕）</span>
          </p>
          <div
            v-if="bindEmployeeCurrent"
            style="margin-bottom: 12px; padding: 8px 12px; background: #f5f5f5; border-radius: 4px;"
          >
            当前绑定：{{ bindEmployeeCurrent.employeeNo }} {{ bindEmployeeCurrent.employeeName }}
            <a-button
              type="link"
              danger
              size="small"
              @click="handleUnbindEmployee"
            >
              解绑
            </a-button>
          </div>
          <a-select
            v-model:value="bindEmployeeSelected"
            show-search
            allow-clear
            placeholder="选择要绑定的员工（可按工号/姓名搜索）"
            style="width: 100%;"
            :options="bindEmployeeOptions"
            :filter-option="filterEmployeeOption"
            :loading="bindEmployeeLoading"
          />
          <div style="margin-top: 6px; font-size: 12px; color: #999;">
            员工允许重名，请按工号区分；一名操作员同一时间只能绑定一名员工。
          </div>
        </a-modal>
      </div>
    </PageContainer>
  </ErrorBoundary>
</template>

<script setup lang="ts">
import { ref, reactive, computed, nextTick, onMounted, onUnmounted } from 'vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import { useRowDblclick } from '@/composables/useRowDblclick'
import { useRouter, useRoute, onBeforeRouteLeave } from 'vue-router'
const route = useRoute()
import { message, Modal } from 'ant-design-vue'
import type { FormInstance } from 'ant-design-vue'
import { DownOutlined, KeyOutlined, StopOutlined, DeleteOutlined, PlusOutlined, TeamOutlined, CheckCircleOutlined, ReloadOutlined, SyncOutlined, WarningOutlined, EyeOutlined } from '@ant-design/icons-vue'
import { useSimulation } from '@/composables/useSimulation'
import BillTableList, { type FilterField } from '@/components/BillTableList/BillTableList.vue'
import { userApi, type UserInfo, type TenantInfo } from '@/api/user'
import { hrEmployeeApi, type HrEmployee } from '@/api/hr'
import { roleApi, type RoleInfo } from '@/api/role'
import { permissionApi } from '@/api/permission'
import { dictItemApi } from '@/api/dict'
import { departmentApi } from '@/api/department'
import { userDataScopeApi, type DataScopeKey, type DataScopeTarget } from '@/api/userDataScope'
import { useSubmitLock, useOptimisticUpdate } from '@/composables'
import { useUserStore } from '@/stores/user'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import FullScreenDetail from '@/components/FullScreenDetail/FullScreenDetail.vue'

const userStore = useUserStore()
const lastUpdateTime = ref('')
const autoRefreshCountdown = ref(0)
const refreshLoading = ref(false)
const hasError = ref(false)
let refreshTimer: ReturnType<typeof setInterval> | null = null
let countdownTimer: ReturnType<typeof setInterval> | null = null
const searchForm = reactive({ username: '', phone: '', status: undefined as number | undefined, tenantId: undefined as number | undefined })

const tableData = ref<UserInfo[]>([])
const loading = ref(false)
// ⚠️ 勾选必须回填到 .value：原先 `@selection-change` 写的是 `(selectedRowKeys as any) = keys`
//    （给表达式赋值，TS 非法且运行期不生效）⇒ 勾选永远为空、工具栏「批量删除」点了只提示"请先选择"。
//    见 tools/audit-selection-binding.py
const selectedRowKeys = ref<number[]>([])
/** 勾选回填：模板中 ref 被 vue-tsc 视作已解包，`selectedRowKeys.value = ...` 在模板里类型不通过，故收敛为脚本方法（运行期等价） */
function setSelectedRowKeys(keys: any) {
  selectedRowKeys.value = (keys || []) as number[]
}
const { isSubmitting: batchDeleteLoading } = useSubmitLock()

const { executeOptimistic, isUndoing: isUndoInProgress } = useOptimisticUpdate<UserInfo>({
  dataList: tableData, showUndo: true, undoTimeout: 5000,
})

const pagination = reactive({ current: 1, pageSize: 20, total: 0, showSizeChanger: true, showQuickJumper: true, showTotal: (total: number) => `共 ${total} 条` })

// ── 统计数据 ────────────────────────────────────────────
// 口径见 AGENTS.md「状态字段规范」：sys_user.status 1=启用/正常、0=停用/禁用
const activeCount = computed(() => tableData.value.filter(r => r.status === 1).length)
const disabledCount = computed(() => tableData.value.filter(r => r.status === 0).length)

// ── 数据源 ────────────────────────────────────────────
const tableDataSource = tableData

// ═══ 数据权限维度（对标 ql361「全部操作员」7 类数据权限，2026-09-19 实抓） ═══
// 列顺序与 ql361 一致：仓库 / 调拨 / 部门 / 往来单位 / 商品 / 现金银行 / 客户级别
const DATA_SCOPE_COLUMNS: Array<{ key: DataScopeKey; title: string }> = [
  { key: 'warehouse', title: '仓库权限' },
  { key: 'transfer', title: '调拨权限' },
  { key: 'department', title: '部门权限' },
  { key: 'region', title: '区域权限' },
  { key: 'employee', title: '员工权限' },
  { key: 'customer', title: '客户权限' },
  { key: 'supplier', title: '供应商权限' },
  { key: 'logistics', title: '物流权限' },
  { key: 'other', title: '其他往来权限' },
  { key: 'partner', title: '往来单位权限' },
  { key: 'product', title: '商品权限' },
  { key: 'fund', title: '现金银行权限' },
  { key: 'customer_level', title: '客户级别权限' },
]

const vxeColumns = computed(() => [
  { field: 'username', title: '用户信息', width: 200, slotName: 'usernameCell' },
  // 操作员 → 员工映射（hr_employee.user_id）。员工允许重名，故同时显示工号
  { field: 'employeeName', title: '绑定员工', width: 150, slotName: 'employeeCell' },
  { field: 'phone', title: '手机号', width: 120 },
  { field: 'email', title: '邮箱', width: 180, showOverflow: 'tooltip' },
  { field: 'userType', title: '用户类型', width: 100, slotName: 'userTypeCell' },
  { field: 'aiEnabled', title: 'AI', width: 60, align: 'center', slotName: 'aiCell' },
  // 7 类数据权限列（列值是可点链接，点击进入该维度的授权设置，行为与 ql361 一致）
  ...DATA_SCOPE_COLUMNS.map(c => ({
    field: `scope_${c.key}`,
    title: c.title,
    width: 132,
    slotName: `scope_${c.key}`,
  })),
  { field: 'tenantName', title: '所属租户', width: 120, slotName: 'tenantNameCell' },
  { field: 'status', title: '状态', width: 80, align: 'center', slotName: 'statusCell' },
  { field: 'createTime', title: '创建时间', width: 160 },
  { type: 'action', title: '操作', width: 200, fixed: 'right' }
])

const tenantFilterOptions = computed(() => tenantList.value.map(t => ({ label: t.tenantName, value: t.id })))
const filterFields = computed<FilterField[]>(() => {
  const fields: FilterField[] = [
    { key: 'username', label: '用户名', type: 'input', placeholder: '请输入用户名' },
    { key: 'phone', label: '手机号', type: 'input', placeholder: '请输入手机号' },
    { key: 'status', label: '状态', type: 'select', options: [{ label: '正常', value: 1 }, { label: '停用', value: 0 }] },
  ]
  if (userStore.isSystemUser) {
    fields.push({ key: 'tenantId', label: '所属租户', type: 'select', options: tenantFilterOptions.value })
  }
  return fields
})

// ═══ 数据权限（对标 ql361「全部操作员」7 类数据权限设置） ═══════════════════════
// ql361 形态：列表 7 列各显示授权摘要，列值是可点链接 → 打开「XX数据权限设置」面板
// （左侧分类 + 「名称 ｜ 已授权」勾选表）。后端表 sys_user_data_scope（user_id + scope_key + target_ids）。
/** userId(字符串) → scopeKey → 已授权对象数（用于列表列上的摘要） */
const scopeSummary = ref<Record<string, Record<string, number>>>({})
const scopeModalVisible = ref(false)
const scopeModalLoading = ref(false)
const scopeSaving = ref(false)
const scopeTargetUserId = ref('')
const scopeTargetUserName = ref('')
const scopeModalKey = ref<DataScopeKey>('warehouse')
const scopeTargets = ref<DataScopeTarget[]>([])
const scopeChecked = ref<Set<string>>(new Set())
const scopeKeyword = ref('')
const scopeCategoryId = ref('')

const scopeModalTitle = computed(() => {
  const hit = DATA_SCOPE_COLUMNS.find(c => c.key === scopeModalKey.value)
  return `${hit?.title || '数据权限'}设置`
})

/** 左侧分类（由候选对象自带的 categoryName 派生，无分类的维度不显示该栏） */
const scopeCategories = computed(() => {
  const map = new Map<string, number>()
  for (const t of scopeTargets.value) {
    const key = t.categoryName || ''
    if (!key) continue
    map.set(key, (map.get(key) || 0) + 1)
  }
  return Array.from(map.entries()).map(([name, count]) => ({ name, count }))
})

const scopeFilteredTargets = computed(() => {
  const kw = scopeKeyword.value.trim().toLowerCase()
  return scopeTargets.value.filter(t => {
    if (scopeCategoryId.value && (t.categoryName || '') !== scopeCategoryId.value) return false
    if (!kw) return true
    return (t.name || '').toLowerCase().includes(kw) || (t.code || '').toLowerCase().includes(kw)
  })
})

/** 列上展示的授权摘要文案 */
function scopeText(userId: unknown, key: DataScopeKey): string {
  const n = scopeSummary.value[String(userId)]?.[key]
  if (!n) return '未设置'
  return `${n} 个`
}

/** 列表加载后拉当前页各操作员的授权摘要（并发、失败不阻断列表） */
async function loadScopeSummary(rows: UserInfo[]) {
  if (!rows?.length) {
    scopeSummary.value = {}
    return
  }
  const next: Record<string, Record<string, number>> = {}
  await Promise.allSettled(rows.map(async (r) => {
    const uid = String(r.id)
    try {
      const res = await userDataScopeApi.getUserScopes(uid)
      // 拦截器已拆包：res 即 { 维度key: [id…] } 本体；旧写法只读 res.data 恒空 → 摘要列恒显示「未设置」
      const map = ((res as unknown as { data?: Record<string, string[]> })?.data ?? res ?? {}) as Record<string, string[]>
      const counts: Record<string, number> = {}
      for (const [k, v] of Object.entries(map)) counts[k] = Array.isArray(v) ? v.length : 0
      next[uid] = counts
    } catch {
      // 单个用户取不到摘要不影响列表展示，保持「未设置」
      next[uid] = {}
    }
  }))
  scopeSummary.value = next
}

// ═══ 操作员 ↔ 员工映射（hr_employee.user_id） ═════════════════════════════
// 操作员 = 租户允许登录的账号；员工 = 租户内用于人事/绩效管理的档案。
// 一名操作员同一时间只能绑定一名员工；员工允许重名，绑定按员工ID而非姓名。
/** userId(字符串) → 绑定的员工 */
const employeeBindings = ref<Record<string, HrEmployee>>({})
const bindEmployeeVisible = ref(false)
const bindEmployeeLoading = ref(false)
const bindEmployeeSubmitting = ref(false)
const bindEmployeeTarget = ref<UserInfo | null>(null)
const bindEmployeeList = ref<HrEmployee[]>([])
const bindEmployeeSelected = ref<string | undefined>()

const bindEmployeeCurrent = computed(() => {
  const uid = bindEmployeeTarget.value ? String(bindEmployeeTarget.value.id) : ''
  return uid ? employeeBindings.value[uid] || null : null
})

const bindEmployeeOptions = computed(() => bindEmployeeList.value.map(e => ({
  value: String(e.id),
  label: `${e.employeeNo || ''} ${e.employeeName || ''}${e.status === 0 ? '（离职）' : ''}`.trim(),
})))

function filterEmployeeOption(input: string, option?: { label?: string }) {
  return String(option?.label || '').toLowerCase().includes(input.toLowerCase())
}

/** 列表加载后批量取当前页操作员的绑定关系（失败不阻断列表） */
async function loadEmployeeBindings(rows: UserInfo[]) {
  if (!rows?.length || !userStore.hasPermission('hr:employee:list')) {
    employeeBindings.value = {}
    return
  }
  try {
    const res = await hrEmployeeApi.bindings(rows.map(r => r.id))
    employeeBindings.value = (res || {}) as Record<string, HrEmployee>
  } catch (err) {
    // 未开通 HR 模块 / 无员工查看权限时静默降级：绑定列显示「未绑定」
    employeeBindings.value = {}
    console.warn('[系统管理] 加载操作员绑定员工失败', err)
  }
}

async function handleOpenBindEmployee(record: UserInfo) {
  bindEmployeeTarget.value = record
  bindEmployeeSelected.value = undefined
  bindEmployeeList.value = []
  bindEmployeeVisible.value = true
  bindEmployeeLoading.value = true
  try {
    const res = await hrEmployeeApi.bindable(record.id)
    bindEmployeeList.value = (Array.isArray(res) ? res : ((res as any)?.data ?? [])) as HrEmployee[]
    const current = employeeBindings.value[String(record.id)]
    if (current) bindEmployeeSelected.value = String(current.id)
  } catch (err) {
    console.warn('[系统管理] 加载可绑定员工失败', err)
  } finally {
    bindEmployeeLoading.value = false
  }
}

async function handleBindEmployeeOk() {
  if (!bindEmployeeTarget.value) return
  if (!bindEmployeeSelected.value) {
    message.warning('请选择要绑定的员工')
    return
  }
  bindEmployeeSubmitting.value = true
  try {
    await hrEmployeeApi.bindUser(bindEmployeeSelected.value, bindEmployeeTarget.value.id)
    message.success('已绑定员工，该账号后续操作将以员工名义留痕')
    bindEmployeeVisible.value = false
    await loadEmployeeBindings(tableData.value)
  } finally {
    bindEmployeeSubmitting.value = false
  }
}

function handleUnbindEmployee() {
  const current = bindEmployeeCurrent.value
  const target = bindEmployeeTarget.value
  if (!current || !target) return
  Modal.confirm({
    title: '解绑员工',
    content: `确定要解除操作员 "${target.username}" 与员工 "${current.employeeNo} ${current.employeeName}" 的绑定吗？`,
    okText: '解绑',
    cancelText: '取消',
    async onOk() {
      await hrEmployeeApi.unbindUser(current.id)
      message.success('已解绑')
      bindEmployeeVisible.value = false
      await loadEmployeeBindings(tableData.value)
    },
  })
}

/** 打开某操作员的某维度数据权限设置面板 */
async function handleOpenScope(record: UserInfo, key: DataScopeKey) {
  scopeTargetUserId.value = String(record.id)
  scopeTargetUserName.value = record.username || ''
  scopeModalKey.value = key
  scopeKeyword.value = ''
  scopeCategoryId.value = ''
  scopeTargets.value = []
  scopeChecked.value = new Set()
  scopeModalVisible.value = true
  scopeModalLoading.value = true
  try {
    const [targetsRes, scopesRes] = await Promise.all([
      userDataScopeApi.getTargets(key),
      userDataScopeApi.getUserScopes(scopeTargetUserId.value),
    ])
    // 同上：拦截器已拆包，`?.data` 兜底写法必须回落到 res 本体，否则候选对象列表恒空
    scopeTargets.value = (((targetsRes as unknown as { data?: DataScopeTarget[] })?.data ?? targetsRes ?? []) as DataScopeTarget[])
    const map = (((scopesRes as unknown as { data?: Record<string, string[]> })?.data ?? scopesRes ?? {}) as Record<string, string[]>)
    scopeChecked.value = new Set((map?.[key] || []).map(id => String(id)))
  } catch (err) {
    console.warn('[用户管理] 加载数据权限失败', err)
    message.error('加载数据权限失败')
  } finally {
    scopeModalLoading.value = false
  }
}

function toggleScopeTarget(id: string, checked: boolean) {
  const next = new Set(scopeChecked.value)
  if (checked) next.add(id)
  else next.delete(id)
  scopeChecked.value = next
}

function toggleAllScope(checked: boolean) {
  const next = new Set(scopeChecked.value)
  for (const t of scopeFilteredTargets.value) {
    if (checked) next.add(t.id)
    else next.delete(t.id)
  }
  scopeChecked.value = next
}

async function handleScopeOk() {
  if (!scopeTargetUserId.value) return
  scopeSaving.value = true
  try {
    await userDataScopeApi.saveScope(scopeTargetUserId.value, scopeModalKey.value, Array.from(scopeChecked.value))
    message.success(`${scopeModalTitle.value}保存成功，共 ${scopeChecked.value.size} 项`)
    scopeModalVisible.value = false
    await loadScopeSummary(tableData.value)
  } catch (err) {
    console.warn('[用户管理] 保存数据权限失败', err)
    message.error('保存数据权限失败')
  } finally {
    scopeSaving.value = false
  }
}

const modalVisible = ref(false)
const { isSubmitting: submittingLoading, withSubmitLock } = useSubmitLock()
const modalTitle = computed(() => isEdit.value ? '编辑用户' : '新增用户')
const isEdit = ref(false)
const formRef = ref<FormInstance>()

// ── 用户类型选项（从API加载） ──────────────────────────
const userTypeOptions = ref<{ label: string; value: number }[]>([])

async function loadUserTypeOptions() {
  try {
    const res = await dictItemApi.getByDictCode('USER_TYPE')
    // ⚠️ 响应拦截器已拆包：res 即数组本体，旧写法 `if (res.data)` 恒 false → 用户类型下拉恒空
    const items = (Array.isArray(res) ? res : ((res as any)?.data ?? [])) as Array<{ sortOrder: number; itemText: string; itemValue: string }>
    userTypeOptions.value = items
      .sort((a, b) => a.sortOrder - b.sortOrder)
      .map(item => ({ label: item.itemText, value: Number(item.itemValue) }))
  } catch (err) {
    console.warn('[用户管理] 加载用户类型失败', err)
  }
}

// 新增用户默认 status=1（启用/正常，AGENTS.md「状态字段规范」）
const formState = reactive({ id: 0, username: '', nickname: '', password: '', email: '', phone: '', gender: 0, userType: 2, tenantId: userStore.tenantId, status: 1, aiEnabled: false })
const formRules: any = {
  username: { required: true, message: '请输入用户名', trigger: 'blur' },
  nickname: { required: true, message: '请输入昵称', trigger: 'blur' },
  password: { required: true, message: '请输入密码', min: 6, trigger: 'blur' },
  email: [{ required: false, type: 'email', message: '请输入有效邮箱地址', trigger: 'blur' }],
  phone: [{ required: false, pattern: /^1[3-9]\d{9}$/, message: '请输入有效手机号', trigger: 'blur' }],
}

const roleModalVisible = ref(false)
const roleModalLoading = ref(false)
const roleList = ref<{ key: string; title: string }[]>([])
const targetRoleKeys = ref<string[]>([])
/**
 * 「分配角色」弹窗的回显是否成功。
 * 回显失败（接口异常/无权限）时禁止提交 —— `POST /user/{id}/roles` 是全量覆盖语义，
 * 后端收到空数组会清空该用户全部角色（见 SysUserServiceImpl.assignRoles 的空列表分支）。
 */
const roleModalLoaded = ref(false)
// 雪花 ID 超出 JS Number 安全范围，必须以字符串原样保存/提交（见 api/user.ts assignRoles）
const currentUserId = ref<string | number>('')

// ── debounceClick ──────────────────────────────────────────
const clickLocks = new Map<string, boolean>()
function debounceClick(key: string, fn: () => void) {
  if (clickLocks.get(key)) return
  clickLocks.set(key, true)
  try { fn() } finally { setTimeout(() => clickLocks.set(key, false), 300) }
}

// ── Keyboard shortcuts ─────────────────────────────────────
function handleKeydown(e: KeyboardEvent) {
  const tag = (e.target as HTMLElement)?.tagName
  if (['INPUT', 'TEXTAREA', 'SELECT'].includes(tag)) return
  if (e.key === 'F5' || (e.ctrlKey && e.key === 'r')) { e.preventDefault(); debounceClick('refresh', fetchData) }
  if ((e.ctrlKey || e.metaKey) && e.key === 'n') { e.preventDefault(); handleAdd() }
}

// ── Form dirty tracking ────────────────────────────────────
const initialFormSnapshot = ref('')
const watchReady = ref(false)
const formDirty = computed(() => {
  if (!watchReady.value) return false
  return initialFormSnapshot.value !== JSON.stringify(formState)
})
function saveFormSnapshot() {
  initialFormSnapshot.value = JSON.stringify(formState)
}

onBeforeRouteLeave((to, from, next) => {
  if (formDirty.value) {
    Modal.confirm({
      title: '确认离开', content: '当前表单未保存，确定要离开吗？', okText: '确定', cancelText: '取消',
      onOk() { next() }, onCancel() { next(false) }
    })
  } else { next() }
})

const tenantList = ref<TenantInfo[]>([])
const tenantMap = computed(() => {
  const map: Record<number, string> = {}
  tenantList.value.forEach((t) => { map[t.id] = t.tenantName })
  return map
})

const loadTenants = async () => {
  try { const res = await userApi.getTenants(); tenantList.value = (Array.isArray(res) ? res : ((res as any)?.data ?? [])) as TenantInfo[] } catch (err) { tenantList.value = []; console.warn('[系统管理] 加载租户列表失败', err); message.error('加载租户列表失败') }
}

const fetchData = async () => {
  loading.value = true
  hasError.value = false
  try {
    const res = await userApi.getPage({ tenantId: userStore.tenantId, ...searchForm, pageNum: pagination.current, pageSize: pagination.pageSize })
    if (res) { tableData.value = res.records || []; pagination.total = res.total || 0 }
    // 列表就绪后并行拉 7 类数据权限摘要 + 操作员绑定的员工（失败不阻断列表）
    loadScopeSummary(tableData.value)
    loadEmployeeBindings(tableData.value)
  } catch (err) {
    hasError.value = true
    console.warn('[系统管理] 加载用户数据失败', err)
    tableData.value = []
    pagination.total = 0
    employeeBindings.value = {}
  } finally { loading.value = false; lastUpdateTime.value = new Date().toLocaleTimeString('zh-CN'); refreshLoading.value = false }
}

const handleFilterChange = (filters: Record<string, any>) => {
  if (Object.keys(filters).length === 0) Object.assign(searchForm, { username: '', phone: '', status: undefined, tenantId: undefined })
  else Object.assign(searchForm, filters)
  pagination.current = 1; fetchData()
}

const handlePageChange = (page: number, pageSize: number) => {
  pagination.current = page; pagination.pageSize = pageSize; fetchData()
}

const handleAdd = () => {
  isEdit.value = false
  // 重置为新增态：status 默认 1（启用/正常），与 formState 初始值一致
  Object.assign(formState, { id: 0, username: '', nickname: '', password: '', email: '', phone: '', gender: 0, userType: 2, tenantId: userStore.tenantId, status: 1, aiEnabled: false })
  modalVisible.value = true
  nextTick(() => { saveFormSnapshot(); watchReady.value = true })
}

const handleEdit = (record: UserInfo) => {
  isEdit.value = true
  Object.assign(formState, { id: record.id, username: record.username, nickname: record.nickname, email: record.email, phone: record.phone, gender: record.gender, userType: record.userType, tenantId: record.tenantId, status: record.status, aiEnabled: record.aiEnabled ?? false })
  modalVisible.value = true
  nextTick(() => { saveFormSnapshot(); watchReady.value = true })
}

const handleModalOk = async () => {
  try {
    const result = await withSubmitLock(async () => {
      await formRef.value?.validate()
      if (isEdit.value) { await userApi.update(formState.id, formState); message.success('更新成功') }
      else { await userApi.create(formState as any); message.success('创建成功') }
      modalVisible.value = false; fetchData()
    })
    void result
  } catch (error: any) { console.warn('[用户管理] 提交用户表单失败', error); if (error) message.error(error?.message || '操作失败') }
}

const handleFormClose = () => {
  if (formDirty.value) {
    Modal.confirm({
      title: '确认关闭', content: '当前表单未保存，确定要关闭吗？', okText: '确定', cancelText: '取消',
      onOk() { modalVisible.value = false; watchReady.value = false; formRef.value?.resetFields() }
    })
  } else {
    modalVisible.value = false
    watchReady.value = false
    formRef.value?.resetFields()
  }
}

const handleFormSaveAndNew = async () => {
  try {
    const result = await withSubmitLock(async () => {
      await formRef.value?.validate()
      await userApi.create(formState as any)
      message.success('创建成功')
      fetchData()
      handleAdd()
    })
    void result
  } catch (error: any) { if (error) message.error(error?.message || '操作失败') }
}

const handleDelete = (record: UserInfo) => {
  const savedRecord = { ...record }
  Modal.confirm({
    title: '确认删除', content: `确定要删除用户 "${record.username}" 吗？`,
    async onOk() {
      return executeOptimistic(
        (list) => list.filter((item) => item.id !== record.id),
        (originalList) => { tableData.value = originalList },
        () => userApi.delete(record.id),
        async () => { const createData = { ...savedRecord, password: '123456' } as Record<string, any>; delete createData.id; await userApi.create(createData as any); await fetchData() },
        '删除'
      )
    },
  })
}

const handleBatchDelete = (deleteKeys?: number[]) => {
  if (batchDeleteLoading.value) return
  const idsToDelete = deleteKeys || [...selectedRowKeys.value] as number[]
  const deletedItems = tableData.value.filter((item) => idsToDelete.includes(item.id))
  Modal.confirm({
    title: '确认删除', content: `确定要删除选中的 ${idsToDelete.length} 个用户吗？`,
    async onOk() {
      batchDeleteLoading.value = true
      const result = await executeOptimistic(
        (list) => list.filter((item) => !idsToDelete.includes(item.id)),
        (originalList) => { tableData.value = originalList },
        () => userApi.batchDelete(idsToDelete),
        async () => { for (const item of deletedItems) { try { const createData = { ...item, password: '123456' } as Record<string, any>; delete createData.id; await userApi.create(createData as any) } catch (err) { console.warn('[系统管理] 恢复用户失败', err) } } await fetchData() },
        '删除'
      )
      if (result) selectedRowKeys.value = []
      batchDeleteLoading.value = false
    },
  })
}

// ── 权限预览（以该用户身份查看） ──────────────────────────────
const { start: startSimulation } = useSimulation()

/**
 * 以该用户身份预览权限。
 *
 * 开启后**全局**按该用户的权限判定（后端 StpInterfaceImpl 以被模拟用户计算权限），
 * 顶栏出现「结束预览」横幅 —— 用于验证「某人到底能看哪些菜单/按钮/数据」，
 * 而不是靠管理员猜。需 system:simulate 权限。
 */
async function handleSimulate(record: UserInfo) {
  try {
    // 传用户名给横幅：顶栏提示要能直接说清「在模拟谁」，不能只给一个数字 ID
    await startSimulation(
      String(record.id),
      `用户管理预览：${record.username}`,
      record.nickname || record.username,
    )
  } catch {
    // 失败提示已在 useSimulation 内完成
  }
}

/** 随机生成 12 位密码：字母 + 数字 + 特殊字符各至少 1 个（满足后端复杂度校验） */
const generatePassword = (len = 12) => {
  const uppers = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ'
  const lowers = 'abcdefghijklmnopqrstuvwxyz'
  const digits = '0123456789'
  const specials = '!@#$%'
  const all = uppers + lowers + digits + specials
  let pwd = ''
  pwd += uppers[Math.floor(Math.random() * uppers.length)]
  pwd += lowers[Math.floor(Math.random() * lowers.length)]
  pwd += digits[Math.floor(Math.random() * digits.length)]
  pwd += specials[Math.floor(Math.random() * specials.length)]
  for (let i = pwd.length; i < len; i++) pwd += all[Math.floor(Math.random() * all.length)]
  return pwd.split('').sort(() => Math.random() - 0.5).join('')
}

/** 密码复杂度：与后端 UserServiceImpl#validatePasswordComplexity 保持一致 */
const validatePassword = (pwd: string): string => {
  if (!pwd) return '请输入新密码'
  if (pwd.length < 8) return '密码长度不能少于8位'
  let categoryCount = 0
  if (/[a-zA-Z]/.test(pwd)) categoryCount++
  if (/\d/.test(pwd)) categoryCount++
  if (/[!@#$%^&*()_+\-=[\]{};':"\\|,.<>/?]/.test(pwd)) categoryCount++
  if (categoryCount < 2) return '密码必须包含字母、数字、特殊字符中的至少两种'
  return ''
}

const resetPwdVisible = ref(false)
const resetPwdLoading = ref(false)
const resetPwdUser = ref<UserInfo | null>(null)
const resetPwdValue = ref('')
const resetPwdError = ref('')

const handleResetPassword = (record: UserInfo) => {
  resetPwdUser.value = record
  // 默认预填随机密码，管理员可直接确认，也可改成自己指定的密码
  resetPwdValue.value = generatePassword()
  resetPwdError.value = ''
  resetPwdVisible.value = true
}

const handleGenerateResetPassword = () => {
  resetPwdValue.value = generatePassword()
  resetPwdError.value = ''
}

const handleResetPasswordOk = async () => {
  const pwd = resetPwdValue.value.trim()
  const err = validatePassword(pwd)
  if (err) {
    resetPwdError.value = err
    return
  }
  if (!resetPwdUser.value) return
  resetPwdLoading.value = true
  try {
    await userApi.resetPassword(resetPwdUser.value.id, pwd)
    message.success('密码已重置')
    resetPwdVisible.value = false
  } finally {
    resetPwdLoading.value = false
  }
}

const handleToggleStatus = async (record: UserInfo) => {
  // 当前 1（启用中）⇒ 切为 0（停用）；当前 0（已停用）⇒ 切回 1（启用）
  const newStatus = record.status === 1 ? 0 : 1
  await executeOptimistic(
    (list) => list.map((item) => item.id === record.id ? { ...item, status: newStatus } : item),
    (originalList) => { tableData.value = originalList },
    () => userApi.updateStatus(record.id, newStatus),
    undefined,
    '更新状态'
  )
}

const handleAssignRole = async (record: UserInfo) => {
  currentUserId.value = record.id
  roleModalLoaded.value = false
  targetRoleKeys.value = []
  // 根据当前用户类型过滤角色 scope：系统用户看到 PLATFORM，租户用户看到 TENANT
  const scope = userStore.isSystemUser ? 'PLATFORM' : 'TENANT'
  const res = await roleApi.getPage({ tenantId: userStore.tenantId, scope, size: 100 } as any)
  if (res?.records) roleList.value = res.records.map((r: RoleInfo) => ({ key: String(r.id), title: r.roleName }))
  try {
    // ⚠️ 回显必须走 /permission/user/{id}/role-ids：
    //    `GET /user/{id}` 返回 SysUser，**没有 roleIds 字段**，旧写法读 `userRes.data?.roleIds`
    //    恒为空数组 → 弹窗全不勾 → 点确定走全量覆盖接口 → 该用户已有角色被静默清空。
    const roleIdsRes = await permissionApi.getUserRoleIds(record.id)
    const ids = Array.isArray(roleIdsRes) ? roleIdsRes : ((roleIdsRes as any)?.data ?? [])
    targetRoleKeys.value = (ids as Array<string | number>).map(String)
    roleModalLoaded.value = true
  } catch (err) {
    console.warn('[系统管理] 获取用户角色失败', err)
    message.error('用户角色回显失败，已禁止保存以免清空其已有角色')
    targetRoleKeys.value = []
    roleModalLoaded.value = false
  }
  roleModalVisible.value = true
}

const handleRoleModalOk = async () => {
  // 回显失败时禁止提交：assignRoles 是全量覆盖语义，空数组 = 清空该用户全部角色
  if (!roleModalLoaded.value) {
    message.error('角色列表未成功加载，已禁止保存（避免清空该用户已有角色）。请关闭弹窗后重试。')
    return
  }
  roleModalLoading.value = true
  try {
    // ⚠️ 必须原样提交字符串：roleIds 是雪花 ID，`.map(Number)` 会丢精度，
    //    后端查不到角色 → 「部分角色不存在」（HTTP 404）。
    await userApi.assignRoles(currentUserId.value, targetRoleKeys.value)
    message.success('分配成功')
    roleModalVisible.value = false
  } catch (error: any) {
    // 不 catch 的话后端业务提示（如职责分离冲突）会被 ErrorBoundary 吞成「组件错误」
    message.error(error?.response?.data?.message || '分配角色失败')
  } finally {
    roleModalLoading.value = false
  }
}

const filterRoleOption = (input: string, option: any) => option.title.toLowerCase().includes(input.toLowerCase())
const userTypeColorPalette = ['gold', 'blue', 'green']
const getUserTypeColor = (type: number) => {
  const idx = userTypeOptions.value.findIndex(o => o.value === type)
  return idx >= 0 ? userTypeColorPalette[idx % userTypeColorPalette.length] : 'default'
}
const getUserTypeName = (type: number) => {
  const found = userTypeOptions.value.find(o => o.value === type)
  return found ? found.label : '未知'
}

onMounted(() => {
  // 从配送员表单「关联系统账号 → 去新建」跳入时自动打开新增弹窗
  if (route.query.create === '1') {
    handleAdd()
  }
  fetchData()
  loadTenants()
  loadUserTypeOptions()
  autoRefreshCountdown.value = 30
  refreshTimer = setInterval(() => {
    fetchData()
    autoRefreshCountdown.value = 30
  }, 30000)
  countdownTimer = setInterval(() => {
    if (autoRefreshCountdown.value > 0) autoRefreshCountdown.value--
  }, 1000)
  document.addEventListener('keydown', handleKeydown)
})

onUnmounted(() => {
  if (refreshTimer) clearInterval(refreshTimer)
  if (countdownTimer) clearInterval(countdownTimer)
  document.removeEventListener('keydown', handleKeydown)
})

defineExpose({ handleQuery: fetchData })

function handleError(err: any) { console.warn('[ErrorBoundary]', err) }

// ── 用户详情（只读）──────────────────────────────────────
// 数据来源（全部为真实接口，无写操作）：
//   · 账号/归属/时间：GET /api/user/{id}（SysUser 实体，含 tenantId / userType / lastLoginTime）
//   · 角色：GET /api/user-permission/user/{id}/role-ids（直查 sys_user_role 关联表）
//          + GET /api/role/list（把 roleId 映射成角色名）
//   · 部门名：GET /api/department/{id}（详情只返回 deptId；取不到名时降级显示部门ID）
const detailVisible = ref(false)
const detailLoading = ref(false)
const detailError = ref('')
const detailData = ref<UserInfo | null>(null)
/** 当前正在查看的用户ID（字符串口径，雪花ID不做数值转换） */
const currentDetailId = ref<any>(null)
const rolesLoading = ref(false)
const rolesError = ref('')
const roleTags = ref<{ id: string; name: string; code?: string }[]>([])
const deptName = ref('')


/** 性别取值口径与编辑表单一致（0-未知 1-男 2-女） */
const GENDER_NAMES: Record<number, string> = { 0: '未知', 1: '男', 2: '女' }
function getGenderName(gender?: number) {
  if (gender === undefined || gender === null) return '-'
  return GENDER_NAMES[gender] || '未知'
}

/**
 * 状态口径：**1=启用/正常、0=停用/禁用、2=锁定**（`sys_user.status`，列表页只出现 0/1）。
 *
 * 依据 `AGENTS.md` 的「状态字段规范（遵循国内ERP惯例）」：status 0=停用/禁用、1=启用/正常；
 * 后端登录门 `SysUserServiceImpl#verifyCredentials` 亦为 `getStatus() != 1` 即拒绝登录。
 *
 * ⚠️ 注意与 `sys_role.status` **相反**（角色是 0=启用 / 1=停用，见本文件 `RoleMapper.selectByUserId`
 * 那段注释）。旧版本此处按 0=正常 写，并把后端 `SysUser.status` 的错误注释当作依据，已纠正。
 */
function getStatusName(status?: number) {
  if (status === 1) return '正常'
  if (status === 0) return '停用'
  if (status === 2) return '锁定'
  return '-'
}

/** 所属租户：与列表「所属租户」列同口径（tenantMap 来自 /auth/tenants） */
function tenantLabel(tenantId?: number) {
  if (tenantId === undefined || tenantId === null) return '-'
  return tenantMap.value[tenantId] || `租户${tenantId}`
}

/** 后端 LocalDateTime 形如 2026-06-12T01:22:49.946885 */
function formatDateTime(value?: string) {
  if (!value) return '-'
  return String(value).replace('T', ' ').slice(0, 19)
}

const deptLabel = computed(() => {
  const deptId = detailData.value?.deptId
  // String(deptId) === '' 等价于原 `deptId === ''`（类型上 deptId 为 number，后端可能下发空串，运行时行为不变）
  if (deptId === undefined || deptId === null || String(deptId) === '') return '-'
  return deptName.value || `部门ID ${deptId}`
})

/**
 * 加载详情主数据（失败即整块错误态 + 重试）
 * @param id 不传时沿用当前正在查看的用户
 */
async function loadDetail(id?: any) {
  const userId = id ?? currentDetailId.value
  if (userId === undefined || userId === null || userId === '') return
  currentDetailId.value = userId
  detailVisible.value = true
  detailLoading.value = true
  detailError.value = ''
  detailData.value = null
  deptName.value = ''
  rolesLoading.value = true
  try {
    const res: any = await userApi.getById(userId)
    if (!res) {
      detailError.value = '接口未返回该用户的数据'
      return
    }
    detailData.value = res as UserInfo
    // 角色随详情一并返回（后端 /api/v2/user/{id} 的 roles/roleIds），无需再发请求
    resolveRoles(res as UserInfo)
    // 部门名是分块数据：失败只影响本块，不拖垮整个详情
    void loadDeptName(res.deptId)
  } catch (err: any) {
    console.warn('[用户管理] 加载用户详情失败', err)
    detailError.value = err?.message || '请求失败，请稍后重试'
  } finally {
    detailLoading.value = false
  }
}

/**
 * 解析该用户已分配的角色 → 角色名标签
 *
 * 数据源：**`GET /api/v2/user/{id}` 自带的 `roles` / `roleIds`**（后端 `UserServiceImpl`
 * 已把角色随详情一并返回），不再单开一个端点。
 *
 * ⚠️ 历史弯路（勿再走回）：本页曾改调 `GET /api/user-permission/user/{id}/role-ids`，
 * 那条路径要 `tenant-admin:role:view` 权限（仅授 SUPER_ADMIN）→ **租户管理员调用会 500**，
 * 且还要再发一次 `/role/list` 做 id→名映射。真正的根因在**后端**：
 * `RoleMapper.selectByUserId` 的状态过滤写成 `r.status = 1`，而 `sys_role.status`
 * 是 **0 = 启用 / 1 = 停用**（见 `PermissionInitializationConfig` 的 `setStatus(0); // 启用`）
 * → 该查询恒返回空 → 用户详情的角色恒为空。**已于 2026-09-19 修正为 `status = 0`**，
 * 故本页直接用详情自带字段即可：少一次请求，且不再受权限码限制。
 */
function resolveRoles(detail: UserInfo | null) {
  rolesError.value = ''
  roleTags.value = []
  if (!detail) return
  const roles = (detail as any).roles as RoleInfo[] | undefined
  const roleIds = (detail as any).roleIds as any[] | undefined
  if (Array.isArray(roles) && roles.length > 0) {
    roleTags.value = roles.map(r => ({
      id: String(r.id),
      name: r.roleName || `角色ID ${r.id}`,
      code: String((r as any).roleCode || ''),
    }))
    return
  }
  // 后端只回 id 时（理论上不会，留兜底）用 id 展示，不静默隐藏
  if (Array.isArray(roleIds) && roleIds.length > 0) {
    roleTags.value = roleIds.map(id => ({ id: String(id), name: `角色ID ${id}` }))
  }
}

/**
 * 超管身份：**按角色**判，不再读 sys_user 的两个历史标记字段。
 *
 * 角色码与后端 `SuperAdminConfig`（默认 SUPER_ADMIN）/ `TenantAdminConfig`（默认 TENANT_ADMIN）
 * 的默认值一致；这里只用于**展示**，权限判定始终在后端。
 */
const isSuperAdminByRole = computed(() => roleTags.value.some(t => t.code === 'SUPER_ADMIN'))
const isTenantAdminByRole = computed(() => roleTags.value.some(t => t.code === 'TENANT_ADMIN'))

/** 部门名（详情只返回 deptId，取名字失败时降级显示部门ID，不影响其它块） */
async function loadDeptName(deptId?: any) {
  if (deptId === undefined || deptId === null || deptId === '') return
  try {
    const res: any = await departmentApi.getById(deptId)
    deptName.value = res?.departmentName || ''
  } catch (err) {
    console.warn('[用户管理] 加载部门名称失败', err)
    deptName.value = ''
  }
}

// 查看详情：双击行时由 useRowDblclick 回调，行为只读（不修改任何数据）
const handleView = (record: any) => {
  if (!record?.id) return
  void loadDetail(record.id)
}

// 双击行查看用户详情 —— 页面侧自行实现（不依赖共享表格组件派发事件）
// 行标识由表格行上的 data-row-key（= row-key 指定的 id）反查得到；占位空行不带该属性
const tableWrap = ref<HTMLElement | null>(null)
useRowDblclick(tableWrap, () => tableDataSource.value, handleView, 'id')
</script>

<style scoped>
/* ═══ 数据权限设置面板（对标 ql361「XX数据权限设置」） ═══ */
.scope-link {
  color: #1677ff;
  cursor: pointer;
}
.scope-link:hover {
  text-decoration: underline;
}
.scope-dialog {
  display: flex;
  gap: 12px;
  min-height: 360px;
}
.scope-dialog__side {
  width: 160px;
  flex-shrink: 0;
  border: 1px solid var(--border-subtle, #eef2f7);
  border-radius: 4px;
  padding: 8px;
  max-height: 420px;
  overflow-y: auto;
}
.scope-dialog__side-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--text-1, #0f172a);
  margin-bottom: 8px;
}
.scope-dialog__categories {
  list-style: none;
  margin: 0;
  padding: 0;
}
.scope-dialog__categories li {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 5px 8px;
  font-size: 13px;
  color: var(--text-1, #0f172a);
  border-radius: 4px;
  cursor: pointer;
}
.scope-dialog__categories li:hover {
  background: var(--surface-sunken, #f5f7fb);
}
.scope-dialog__categories li.active {
  background: #e6f4ff;
  color: #1677ff;
  font-weight: 600;
}
.scope-dialog__categories .cnt {
  font-size: 12px;
  color: var(--text-3, #64748b);
}
.scope-dialog__main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}
.scope-dialog__toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}
.scope-dialog__summary {
  font-size: 13px;
  color: #606266;
}
.scope-dialog__summary b {
  color: #1677ff;
  padding: 0 2px;
}
.scope-dialog__table-wrap {
  flex: 1;
  overflow: auto;
  border: 1px solid var(--border-subtle, #eef2f7);
  border-radius: 4px;
  max-height: 380px;
}
.scope-dialog__table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}
.scope-dialog__table th,
.scope-dialog__table td {
  border-bottom: 1px solid var(--border-subtle, #eef2f7);
  padding: 6px 10px;
  text-align: left;
  color: var(--text-1, #0f172a);
}
.scope-dialog__table thead th {
  position: sticky;
  top: 0;
  background: var(--surface-sunken, #f5f7fb);
  font-weight: 600;
  z-index: 1;
}
.scope-dialog__table .col-auth {
  width: 80px;
  text-align: center;
}
/* 主题的 colorBorder 是 #e2e8f0，白底弹窗里未选中的勾选框几乎看不见；
   这里只把数据权限弹窗的复选框边框加深，不改全局 token，沿用默认选中/悬停色。 */
.scope-dialog__table :deep(.ant-checkbox-inner) {
  border-color: #94a3b8;
}
.scope-dialog__table :deep(.ant-checkbox:hover .ant-checkbox-inner),
.scope-dialog__table :deep(.ant-checkbox-wrapper:hover .ant-checkbox-inner) {
  border-color: #1677ff;
}
.scope-dialog__table :deep(.ant-checkbox-checked .ant-checkbox-inner),
.scope-dialog__table :deep(.ant-checkbox-indeterminate .ant-checkbox-inner) {
  background-color: #1677ff;
  border-color: #1677ff;
}
.scope-dialog__empty {
  text-align: center;
  color: var(--text-3, #64748b);
  padding: 32px 0;
}

.user-page-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  width: 100%;
}
.user-page-header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}
.user-page-header-title {
  font-size: 18px;
  font-weight: 600;
  color: var(--text-1, #0f172a);
  margin: 0;
}
.user-page-header-right {
  display: flex;
  align-items: center;
  gap: 12px;
}
.update-time {
  font-size: 12px;
  color: var(--text-3, #64748b);
}
.auto-refresh-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--text-3, #64748b);
  padding: 2px 8px;
  border-radius: 4px;
  background: var(--surface-sunken, #f5f7fb);
  user-select: none;
}

.user-management {
  height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  min-height: 0;
}

.user-management > :deep(.vxe-table-list-container) {
  flex: 1;
  min-height: 0;
}

/* 统计卡片 */
.stat-cards {
  display: flex;
  gap: 16px;
  padding: 16px 0 16px 0;
  flex-shrink: 0;
}

.empty-state-wrapper {
  display: flex;
  justify-content: center;
  align-items: center;
  min-height: 300px;
  width: 100%;
}

.stat-card {
  flex: 1;
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 16px;
  border-radius: 8px;
}

.stat-total { background: linear-gradient(135deg, #e6f7ff 0%, #bae7ff 100%); }
.stat-active { background: linear-gradient(135deg, #f6ffed 0%, #d9f7be 100%); }
.stat-disabled { background: linear-gradient(135deg, #fff7e6 0%, #ffe7ba 100%); }

.stat-card-value {
  font-size: 20px;
  font-weight: 600;
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  color: var(--text-1, #0f172a);
}

.stat-card-label {
  font-size: 12px;
  color: var(--text-2, #475569);
  margin-top: 4px;
}

.stat-card-icon {
  font-size: 28px;
  color: rgba(0, 0, 0, 0.15);
}

.user-name { font-weight: 500; }
.user-nickname { font-size: 12px; color: var(--text-3, #64748b); }

/* ── 用户详情抽屉（只读）─────────────── */
.detail-user-head {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 16px;
}
.detail-block + .detail-block {
  margin-top: 16px;
}




/* 响应式 */
@media (max-width: 768px) {
  .stat-cards { flex-wrap: wrap; }
  .stat-card { flex: 1 1 45%; min-width: 120px; }
}

/* ── 紧凑尺寸覆盖：28px 输入框 ──────────────────────── */
.user-management :deep(.ant-input-sm),
.user-management :deep(.ant-input-number-sm),
.user-management :deep(.ant-select-single.ant-select-sm .ant-select-selector),
.user-management :deep(.ant-picker-small),
.user-management :deep(.ant-btn-sm) {
  height: 28px; line-height: 28px;
}
.user-management :deep(.ant-select-single.ant-select-sm .ant-select-selector) { line-height: 26px; }
.user-management :deep(.ant-input-number-sm input) { height: 26px; }

/* ── FullScreenDetail form compact overrides ── */
.fsd-body .ant-form-item {
  margin-bottom: 12px !important;
}
.fsd-body .ant-form-item:last-child {
  margin-bottom: 0 !important;
}
.fsd-body .ant-input,
.fsd-body .ant-input-password,
.fsd-body .ant-input-number,
.fsd-body .ant-select,
.fsd-body .ant-picker,
.fsd-body .ant-tree-select,
.fsd-body .ant-cascader-picker {
  min-height: 28px !important;
  font-size: 13px !important;
}
.fsd-body .ant-form-item-label > label {
  font-size: 13px !important;
}

/* ── 快捷键提示 ──────────────────────── */
.shortcut-hints {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--text-3, #64748b);
  user-select: none;
}
.shortcut-hint {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 1px 4px;
  border-radius: 3px;
  background: var(--surface-sunken, #f5f7fb);
}
.shortcut-hint kbd {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 3px;
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', Menlo, monospace;
  font-size: 11px;
  color: #606266;
  background: var(--surface, #fff);
  border: 1px solid #d0d5dd;
  border-radius: 3px;
  box-shadow: 0 1px 0 #d0d5dd;
  line-height: 18px;
}

/* ── vxe-table 表头 2px 粗边框 ──────────────────── */
.user-management :deep(.vxe-table-list-container .vxe-header--row .vxe-header--column) {
  border-bottom: 2px solid #d0d5dd !important;
}

</style>
