<template>
  <ErrorBoundary @error="handleError">
    <PageContainer full-height>
      <template #header>
        <div class="perm-page-header">
          <div class="perm-page-header__left">
            <a-button
              size="small"
              @click="goBack"
            >
              <template #icon>
                <ArrowLeftOutlined />
              </template>
              返回角色列表
            </a-button>
            <h2 class="perm-page-header__title">
              角色权限设置
            </h2>
            <a-tag v-if="role?.roleCode">
              {{ role.roleCode }}
            </a-tag>
            <span class="perm-page-header__name">{{ roleName }}</span>
          </div>
          <div class="perm-page-header__right">
            <span
              v-if="savedAt"
              class="update-time"
            >保存于 {{ savedAt }}</span>
            <a-button
              v-if="canApplyTemplate"
              size="small"
              @click="openTemplateModal"
            >
              <template #icon>
                <AppstoreOutlined />
              </template>
              套用岗位模板
            </a-button>
            <a-button
              size="small"
              :loading="loading"
              @click="loadAll"
            >
              <template #icon>
                <ReloadOutlined />
              </template>
              刷新
            </a-button>
            <a-button
              type="primary"
              :loading="saving"
              @click="handleSave"
            >
              保存
            </a-button>
          </div>
        </div>
      </template>

      <SettingsLayout
        v-model="activeSection"
        :items="NAV_ITEMS"
        title="配置内容"
        :side-width="180"
      >
        <a-spin :spinning="loading">
          <!--
            ⚠️ 数据范围风险常驻提示（2026-10-12，重要）：
            「简化可以简化『看』，不能简化『控』」—— 凡「漏配会导致权限范围变化」的维度，
            即便处在收起状态，也必须在页面上显式给状态。
            这里放的是两条最要命的：data_scope 默认值就是 0（最宽）、data_scope=4 但明细为空（恒假）。
            放在分组之外 ⇒ 无论在哪个分组、无论 ②③ 是否收起，都躲不过去。
          -->
          <a-alert
            v-for="risk in dataScopeRisks"
            :key="risk.key"
            show-icon
            :type="risk.level"
            :message="risk.message"
            :description="risk.description"
            class="data-scope-risk"
          />

          <!-- ══════════════ 概要：只读总览，先回答「这个角色到底能做什么」 ══════════════ -->
          <section v-show="activeSection === 'overview'">
            <a-alert
              type="info"
              show-icon
              class="section-intro"
            >
              <template #message>
                <div class="section-intro__title">
                  这一页是这个角色的「总览」
                </div>
                <div class="section-intro__body">
                  下面的数字是左侧三块配置聚合后的当前值（含从其它角色继承来的权限），只读展示。
                  要改，去「能做什么」「能看哪些数据」「高级」。
                </div>
              </template>
            </a-alert>

            <a-descriptions
              bordered
              size="small"
              :column="2"
              class="overview-desc"
            >
              <a-descriptions-item label="角色名称">
                {{ role?.roleName || roleName || '-' }}
              </a-descriptions-item>
              <a-descriptions-item label="角色编码">
                {{ role?.roleCode || '-' }}
              </a-descriptions-item>
              <a-descriptions-item label="作用域">
                {{ role?.scope === 'PLATFORM' ? '平台级' : role?.scope === 'TENANT' ? '租户级' : '-' }}
              </a-descriptions-item>
              <a-descriptions-item label="状态">
                <a-tag :color="role?.status === 0 ? 'green' : 'default'">
                  {{ role?.status === 0 ? '正常' : '停用' }}
                </a-tag>
              </a-descriptions-item>
              <a-descriptions-item
                label="备注"
                :span="2"
              >
                {{ role?.remark || '-' }}
              </a-descriptions-item>
            </a-descriptions>

            <div class="overview-cards">
              <div
                v-for="card in overviewCards"
                :key="card.key"
                class="overview-card"
              >
                <div class="overview-card__value">
                  {{ card.value }}
                </div>
                <div class="overview-card__label">
                  {{ card.label }}
                </div>
                <div class="overview-card__hint">
                  {{ card.hint }}
                </div>
              </div>
            </div>

            <a-card
              size="small"
              title="这个角色主要能做什么"
              class="overview-block"
            >
              <template v-if="grantedDomainSummary.length">
                <div class="overview-domain-list">
                  <div
                    v-for="d in grantedDomainSummary"
                    :key="d.label"
                    class="overview-domain"
                  >
                    <span class="overview-domain__label">{{ d.label }}</span>
                    <a-progress
                      :percent="d.percent"
                      :show-info="false"
                      size="small"
                      class="overview-domain__bar"
                    />
                    <span class="overview-domain__count">{{ d.count }} 项</span>
                  </div>
                </div>
                <div class="overview-block__hint">
                  按已勾选的功能权限条数取前 6 个业务域；完整清单见「能做什么 → 功能权限」。
                </div>
              </template>
              <a-empty
                v-else
                :image="false"
                description="该角色还没有任何功能权限"
              />
            </a-card>

            <a-card
              size="small"
              title="能看谁的数据"
              class="overview-block"
            >
              <a-descriptions
                size="small"
                :column="1"
              >
                <a-descriptions-item label="数据可见范围">
                  <a-tag :color="role?.dataScope === 0 ? 'default' : 'blue'">
                    {{ DATA_SCOPE_LABELS[role?.dataScope ?? 0] || '全部数据' }}
                  </a-tag>
                  <span class="overview-inline-hint">{{ dataScopeHint }}</span>
                </a-descriptions-item>
                <a-descriptions-item label="逐对象数据范围">
                  {{ dataScopeRuleCountHint }}
                </a-descriptions-item>
                <a-descriptions-item label="逐对象精细规则">
                  {{ recordRuleCountHint }}
                </a-descriptions-item>
                <a-descriptions-item label="敏感信息保护">
                  {{ fieldProtectionHint }}
                </a-descriptions-item>
                <a-descriptions-item label="继承自其它角色">
                  <template v-if="inheritanceParentIds.length">
                    <a-tag
                      v-for="name in inheritanceParentNames"
                      :key="name"
                      color="geekblue"
                    >
                      {{ name }}
                    </a-tag>
                  </template>
                  <span v-else>不继承任何角色（权限全部来自本角色自身勾选）</span>
                </a-descriptions-item>
              </a-descriptions>
            </a-card>
          </section>

          <!-- ══════════════ 能做什么：功能权限 + 菜单权限 + 单据权限（同一关注点，三种粒度） ══════════════ -->
          <section v-show="activeSection === 'capability'">
            <a-alert
              type="info"
              show-icon
              class="section-intro"
            >
              <template #message>
                <div class="section-intro__title">
                  这个岗位「能打开什么、能对单据做到哪一步」
                </div>
                <div class="section-intro__body">
                  三块内容回答的是同一件事，只是粒度不同：
                  <b>功能权限</b>（能打开哪些功能）→ <b>菜单权限</b>（左侧能看到哪些菜单）→
                  <b>单据权限</b>（对各类单据能查看、编辑还是审核）。
                </div>
              </template>
            </a-alert>

            <a-card
              size="small"
              class="group-card"
            >
              <template #title>
                <span class="group-card__title">① 功能权限</span>
                <span class="group-card__subtitle">仅限本租户已开通的模块；勾了才「能做什么」，未勾的一律拒绝</span>
              </template>
              <div class="perm-matrix">
                <!-- 左侧：域列表 -->
                <div class="perm-matrix__side">
                  <div class="perm-matrix__side-title">
                    功能域
                  </div>
                  <a-input
                    v-model:value="permMatrixDomainKeyword"
                    placeholder="筛选域"
                    size="small"
                    allow-clear
                    style="margin-bottom: 8px"
                  />
                  <ul class="perm-matrix__domains">
                    <li
                      v-for="d in filteredDomains"
                      :key="d.key"
                      class="perm-matrix__domain"
                    >
                      <div
                        class="perm-matrix__domain-head"
                        @click="toggleDomainExpand(d.key)"
                      >
                        <span class="perm-matrix__domain-name">{{ d.label }}</span>
                        <span class="perm-matrix__domain-count">{{ d.modules.length }}</span>
                      </div>
                      <ul
                        v-show="permMatrixExpandedDomains.includes(d.key)"
                        class="perm-matrix__modules"
                      >
                        <li
                          v-for="m in d.modules"
                          :key="m.key"
                          :class="{ active: d.key === permMatrixDomainKey && m.key === permMatrixModuleKey }"
                          @click="selectModule(d.key, m.key)"
                        >
                          <span>{{ m.label }}</span>
                          <span class="cnt">{{ m.permCount }}</span>
                        </li>
                      </ul>
                    </li>
                    <li
                      v-if="!filteredDomains.length"
                      class="perm-matrix__domain-empty"
                    >
                      无匹配功能域
                    </li>
                  </ul>
                </div>

                <!-- 右侧：权限矩阵 -->
                <div class="perm-matrix__main">
                  <div class="perm-matrix__toolbar">
                    <span class="perm-matrix__summary">
                      已选 <b>{{ permMatrixCheckedCount }}</b> 项权限
                    </span>
                    <!-- 本模块内「勾了也不会生效」的权限码条数：让管理员一眼知道这页有多少是空挂的 -->
                    <a-tooltip
                      v-if="currentModuleStaleCount > 0"
                      placement="bottom"
                      title="标「未生效」的权限码没有任何后端接口或前端按钮使用，勾选不会控制任何功能（可能是尚未接线的新功能）"
                    >
                      <span class="perm-matrix__stale-hint">
                        本模块 <b>{{ currentModuleStaleCount }}</b> 项未生效
                      </span>
                    </a-tooltip>
                    <a-space :size="8">
                      <a-checkbox
                        :checked="currentModuleAllChecked"
                        :indeterminate="currentModuleIndeterminate"
                        @change="(e: any) => toggleDomain(!!e.target.checked)"
                      >
                        当前模块全选
                      </a-checkbox>
                    </a-space>
                  </div>
                  <div class="perm-matrix__table-wrap">
                    <table class="perm-matrix__table">
                      <thead>
                        <tr>
                          <th class="col-no">
                            行号
                          </th>
                          <th class="col-module">
                            所属模块
                          </th>
                          <th class="col-rowcheck" />
                          <th class="col-menu">
                            菜单
                          </th>
                          <th class="col-feature">
                            功能名称
                          </th>
                          <th
                            v-for="col in ACTION_COLUMNS"
                            :key="col.key"
                            class="col-action"
                          >
                            {{ col.title }}
                          </th>
                        </tr>
                      </thead>
                      <tbody>
                        <tr
                          v-for="(row, idx) in permMatrixRows"
                          :key="row.featureKey"
                        >
                          <td class="col-no">
                            {{ idx + 1 }}
                          </td>
                          <td class="col-module">
                            {{ currentModule?.label || '-' }}
                          </td>
                          <td class="col-rowcheck">
                            <a-checkbox
                              :checked="row.allChecked"
                              :indeterminate="row.allIndeterminate"
                              @change="(e: any) => toggleRow(row, !!e.target.checked)"
                            />
                          </td>
                          <!--
                            菜单列：不是独立配置项，而是这行功能权限的派生结果。
                            勾了该行任一操作权限 ⇒ 对应菜单自动出现并勾选；取消全部 ⇒ 菜单随之取消。
                          -->
                          <td class="col-menu">
                            <template v-if="row.menus.length">
                              <a-checkbox
                                :checked="row.menuChecked"
                                disabled
                              />
                              <span
                                class="col-menu__name"
                                :title="row.menus.map(m => m.title).join(' / ')"
                              >
                                {{ row.menus.map(m => m.title).join(' / ') }}
                              </span>
                            </template>
                            <span
                              v-else
                              class="perm-matrix__none"
                              title="该功能点没有独立菜单（按钮/字段级权限）"
                            >-</span>
                          </td>
                          <td
                            class="col-feature"
                            :class="{ 'col-feature--stale': row.allStale }"
                          >
                            {{ row.featureName }}
                            <!-- 该功能点下所有权限码都没有消费方：勾了不会生效（判定见 isIneffective 注释） -->
                            <a-tag
                              v-if="row.allStale"
                              class="perm-matrix__stale-tag"
                              title="该功能点下没有任何权限码被后端接口或前端按钮使用，勾选不会生效"
                            >
                              未生效
                            </a-tag>
                          </td>
                          <td
                            v-for="col in ACTION_COLUMNS"
                            :key="col.key"
                            class="col-action"
                          >
                            <!-- 悬停显示该格包含的原始权限名：本系统权限码粒度比 ql361 细，
                                 7 列是展示口径，不能因此把 转正离职/审批/规则配置 这类权限藏起来。
                                 同时逐条标注「未生效」（该权限码没有任何接口/按钮消费方）。 -->
                            <a-tooltip
                              v-if="row.cells[col.key].ids.length"
                              placement="bottom"
                            >
                              <template #title>
                                <div
                                  v-for="(label, li) in row.cells[col.key].labels"
                                  :key="li"
                                >
                                  {{ label }}
                                  <span v-if="isIneffective(row.cells[col.key].codes[li])">— 未生效</span>
                                </div>
                              </template>
                              <span
                                class="perm-matrix__cell"
                                :class="{ 'perm-matrix__cell--stale': row.cells[col.key].stale }"
                              >
                                <a-checkbox
                                  :checked="row.cells[col.key].checked"
                                  :indeterminate="row.cells[col.key].indeterminate"
                                  @change="(e: any) => toggleCell(row, col.key, !!e.target.checked)"
                                />
                                <span
                                  v-if="row.cells[col.key].ids.length > 1"
                                  class="perm-matrix__cnt"
                                >{{ row.cells[col.key].ids.length }}</span>
                              </span>
                            </a-tooltip>
                            <span
                              v-else
                              class="perm-matrix__none"
                            >-</span>
                          </td>
                        </tr>
                        <tr v-if="!permMatrixRows.length">
                          <td
                            :colspan="5 + ACTION_COLUMNS.length"
                            class="perm-matrix__empty"
                          >
                            请选择左侧功能域
                          </td>
                        </tr>
                      </tbody>
                    </table>
                  </div>
                </div>
              </div>
            </a-card>

            <a-card
              size="small"
              class="group-card"
            >
              <template #title>
                <span class="group-card__title">② 菜单权限</span>
                <span class="group-card__subtitle">由功能权限自动派生，无需单独勾选</span>
              </template>
              <a-alert
                type="info"
                show-icon
                :closable="false"
                class="section-intro"
                style="margin-bottom: 12px"
              >
                <template #message>
                  菜单可见性由 ① 功能权限自动决定：勾了某个功能域，对应菜单才会出现并选中；取消权限后菜单随之消失。
                  这里只展示结果、不能单独勾选 —— 避免「菜单勾着、接口却 403」这种看起来授权了、实际进不去的情况。
                </template>
              </a-alert>
              <a-tree
                :checked-keys="checkedMenuKeys"
                :tree-data="derivedMenuTree"
                checkable
                :default-expand-all="true"
                :selectable="false"
              />
            </a-card>

            <a-card
              size="small"
              class="group-card"
            >
              <template #title>
                <span class="group-card__title">③ 单据权限</span>
                <span class="group-card__subtitle">设置这个岗位对各类单据能做到哪一步</span>
              </template>
              <a-table
                :data-source="billTypeData"
                :columns="billTypeColumns"
                :pagination="false as any"
                size="small"
                bordered
              >
                <template #bodyCell="{ column, record }">
                  <template v-if="column.key === 'level'">
                    <a-select
                      v-model:value="record.permissionLevel"
                      style="width: 120px"
                      size="small"
                    >
                      <a-select-option :value="0">
                        无权限
                      </a-select-option>
                      <a-select-option :value="1">
                        查看
                      </a-select-option>
                      <a-select-option :value="2">
                        编辑
                      </a-select-option>
                      <a-select-option :value="3">
                        审核
                      </a-select-option>
                    </a-select>
                  </template>
                </template>
              </a-table>
            </a-card>
          </section>

          <!-- ══════════════ 价格与敏感信息：敏感开关按业务名聚合（对标 ql361 的「价格权限」独立分组） ══════════════ -->
          <section v-show="activeSection === 'price'">
            <PriceSensitivePanel
              :pool="permPool"
              :checked-ids="Array.from(permCheckedIds)"
              :ineffective-codes="Array.from(ineffectiveCodes)"
              :module-labels="MODULE_CODE_LABELS"
              @toggle="onSensitiveToggle"
            />
          </section>

          <!-- ══════════════ 能看哪些数据：行级可见范围 + 复杂条件规则 ══════════════ -->
          <section v-show="activeSection === 'data'">
            <a-alert
              type="info"
              show-icon
              class="section-intro"
            >
              <template #message>
                <div class="section-intro__title">
                  这个岗位「能看到谁的数据」
                </div>
                <div class="section-intro__body">
                  「能进这个页面」不等于「能看全部数据」。这一组管的就是<b>行级</b>过滤：
                  先按部门/本人划范围，再用条件规则做更细的限定。
                </div>
              </template>
            </a-alert>

            <a-card
              size="small"
              class="group-card"
            >
              <template #title>
                <span class="group-card__title">① 数据可见范围</span>
                <span class="group-card__subtitle">按业务对象逐条设置</span>
              </template>
              <a-alert
                v-if="readonlyDataScope"
                type="warning"
                show-icon
                style="margin-bottom: 12px"
                message="当前账号没有配置数据可见范围的权限，以下内容仅供查看"
              />
              <RoleDataScopeTab
                ref="dataScopeTabRef"
                :role-id="permMatrixRoleId"
                :readonly="readonlyDataScope"
              />
            </a-card>

            <!--
              渐进披露（2026-10-12）：进这一组常规只动「① 数据可见范围」；
              ②③ 是少数场景才碰的设置，默认收起。
              ⚠️ 必须用 v-show（不能用 v-if / a-collapse 的懒渲染）：
              这两块的子组件挂着 ref，而页面「保存」走 tabRef.value?.save() ——
              组件一旦被卸载，save() 会返回 undefined，而 handleSave 只在
              `ok === false` 时计入失败 ⇒ 会**静默漏存**这两个维度。
            -->
            <a-button
              type="link"
              size="small"
              class="more-toggle"
              @click="showMoreDataPerm = !showMoreDataPerm"
            >
              {{ showMoreDataPerm ? '收起' : '展开' }}
              「② 精细数据规则」「③ 组织 / 法人作业范围」（一般不用改）
            </a-button>

            <a-card
              v-show="showMoreDataPerm"
              size="small"
              class="group-card"
            >
              <template #title>
                <span class="group-card__title">② 精细数据规则</span>
                <span class="group-card__subtitle">更复杂的条件限制</span>
              </template>
              <a-alert
                type="warning"
                show-icon
                style="margin-bottom: 12px"
              >
                <template #message>
                  这一页的修改是即时保存的（新增/编辑点确定即提交），不需要点右上角「保存」。
                </template>
                <template #description>
                  规则<b>已接入查询过滤</b>（读、改、删都会按规则过滤，对齐 Odoo 的 ir.rule）。
                  多条叠加口径：<b>强制规则必须全部满足</b>（永远收窄）、<b>本岗位规则任一满足</b>即可。
                  平台超管不受记录规则限制。
                </template>
              </a-alert>
              <a-alert
                v-if="readonlyRecordRule"
                type="warning"
                show-icon
                style="margin-bottom: 12px"
                message="当前账号没有配置精细数据规则的权限，以下内容仅供查看"
              />
              <RoleRecordRuleTab
                :key="recordRuleKey"
                :role-id="permMatrixRoleId"
                :readonly="readonlyRecordRule"
              />
            </a-card>

            <a-card
              v-show="showMoreDataPerm"
              size="small"
              class="group-card"
            >
              <template #title>
                <span class="group-card__title">③ 组织 / 法人作业范围</span>
                <span class="group-card__subtitle">这个岗位能在哪些组织/法人下开单</span>
              </template>
              <a-alert
                v-if="readonlyRoleOrg"
                type="warning"
                show-icon
                style="margin-bottom: 12px"
                message="当前账号没有配置组织/法人授权的权限，以下内容仅供查看"
              />
              <RoleOrgTab
                ref="roleOrgTabRef"
                :role-id="permMatrixRoleId"
                :readonly="readonlyRoleOrg"
              />
            </a-card>
          </section>

          <!-- ══════════════ 高级：字段级保护 + 复合角色（按需展开） ══════════════ -->
          <section v-show="activeSection === 'advanced'">
            <a-alert
              type="info"
              show-icon
              class="section-intro"
            >
              <template #message>
                <div class="section-intro__title">
                  高级配置（大部分岗位不需要动）
                </div>
                <div class="section-intro__body">
                  <b>敏感信息保护</b>是<b>字段级</b>管控：手机号、成本价这类字段，对别人「看不到」也「提交不上去」。
                  <b>继承角色</b>是让本角色自动获得另一个角色的全部权限，不必重复勾选。
                </div>
              </template>
            </a-alert>

            <a-card
              size="small"
              class="group-card"
            >
              <template #title>
                <span class="group-card__title">① 敏感信息保护</span>
                <span class="group-card__subtitle">打码 / 隐藏，读写双向生效</span>
              </template>
              <a-alert
                v-if="readonlyFieldPerm"
                type="warning"
                show-icon
                style="margin-bottom: 12px"
                message="当前账号没有配置敏感信息保护的权限，以下内容仅供查看"
              />
              <RoleFieldPermissionTab
                ref="fieldPermTabRef"
                :role-id="permMatrixRoleId"
                :readonly="readonlyFieldPerm"
              />
            </a-card>

            <a-card
              size="small"
              class="group-card"
            >
              <template #title>
                <span class="group-card__title">② 继承角色</span>
                <span class="group-card__subtitle">自动获得其它角色的全部权限</span>
              </template>
              <a-alert
                type="info"
                show-icon
                style="margin-bottom: 12px"
              >
                <template #message>
                  让本角色<b>自动获得</b>其他角色的全部权限，不必重复勾选。
                </template>
                <template #description>
                  典型用法：本角色是「销售经理」，则继承「销售主管」—— 主管那套权限日后调整，经理自动跟着变。
                  继承是<b>只读叠加</b>：父角色取消某权限，本角色立即失去它。
                  互相继承（成环）会被后端拒绝，并给出是哪两个角色成的环。
                </template>
              </a-alert>

              <a-form layout="vertical">
                <a-form-item label="继承以下角色的权限">
                  <a-select
                    v-model:value="inheritanceParentIds"
                    mode="multiple"
                    show-search
                    option-filter-prop="label"
                    :disabled="readonlyInheritance"
                    :loading="inheritanceLoading"
                    :options="inheritanceCandidateOptions"
                    placeholder="选择要继承的角色（可多选）"
                  />
                  <span class="form-hint">
                    已选 {{ inheritanceParentIds.length }} 个；保存后本角色立即获得它们（及其祖先角色）的权限
                  </span>
                </a-form-item>
                <a-form-item>
                  <a-space>
                    <a-button
                      type="primary"
                      :disabled="readonlyInheritance"
                      :loading="inheritanceSaving"
                      @click="saveInheritance"
                    >
                      保存继承关系
                    </a-button>
                    <a-button
                      :disabled="readonlyInheritance || !inheritanceDirty"
                      @click="resetInheritance"
                    >
                      撤销改动
                    </a-button>
                  </a-space>
                </a-form-item>
              </a-form>
            </a-card>
          </section>
        </a-spin>
      </SettingsLayout>

      <!--
        套用岗位模板（2026-10-12）：后端 PermissionTemplateController 早就齐了，
        但前端此前零接入 —— 普通用户只能从零勾上百条，没有「先套模板再微调」这条路。
        模板由迁移 V11.630.0 落库：店长（管理员）/ 业务员 / 仓管 / 采购 / 财务 / 客服。
      -->
      <a-modal
        :open="templateModalVisible"
        title="套用岗位模板"
        width="720px"
        :footer="null"
        @cancel="templateModalVisible = false"
      >
        <a-alert
          type="warning"
          show-icon
          class="template-warn"
        >
          <template #message>
            <b>套用是「覆盖」，不是「追加」</b>
          </template>
          <template #description>
            套用后，该角色的<b>功能权限</b>会被模板<b>整体替换</b>（侧栏菜单可见性由功能权限派生，
            所以菜单也会随之变化）。<b>数据可见范围、字段级保护、继承角色、记录规则不受影响</b>，
            仍要另行配置 —— 尤其数据范围，未配时等于「全部数据」。
          </template>
        </a-alert>

        <a-spin :spinning="templateLoading">
          <a-radio-group
            v-model:value="selectedTemplateId"
            class="template-list"
          >
            <div
              v-for="t in templates"
              :key="t.id"
              class="template-item"
            >
              <a-radio :value="String(t.id)">
                <span class="template-item__name">{{ t.templateName }}</span>
                <a-tag class="template-item__count">
                  权限 {{ templateCodeCount(t) }} 项
                </a-tag>
              </a-radio>
              <div class="template-item__desc">
                {{ t.description || '（无说明）' }}
              </div>
            </div>
          </a-radio-group>
          <a-empty
            v-if="!templateLoading && templates.length === 0"
            description="没有可用的系统岗位模板"
          />
        </a-spin>

        <div class="template-footer">
          <a-button @click="templateModalVisible = false">
            取消
          </a-button>
          <a-button
            type="primary"
            :loading="applyingTemplate"
            :disabled="!selectedTemplateId"
            @click="applySelectedTemplate"
          >
            套用到本角色
          </a-button>
        </div>
      </a-modal>
    </PageContainer>
  </ErrorBoundary>
</template>

<script setup lang="ts">
/**
 * 角色权限设置（独立页）
 *
 * <p>2026-09-28 由「角色列表页的 6 个 Tab 大弹窗」改成本页。改版依据（业界控制平面 IA 的三条原则）：
 * ① **分离要按关注点**，不是按技术实现 —— 原弹窗把「功能 / 菜单 / 单据」（本质都是「能做什么」，
 *    只是粒度不同）和「能看哪些数据」「字段可见性」并列成同级 Tab，维度混层了；
 * ② 成熟系统的信息架构按**用户心智模型**组织：角色定义（能做什么）/ 角色分配（谁有这角色）/
 *    有效访问（这人实际能做什么）是三个不同入口。本页只做①的前半（角色定义），
 *    「谁有这角色」在角色列表的行内用户数，「这人实际能做什么」是后续的「有效权限总览」；
 * ③ **一定要有总览屏** —— 这就是本页新增「概要」的原因：配完不必靠脑补，
 *    一眼能看到聚合后的功能/菜单/单据/数据范围/字段保护/继承。
 *
 * <p>分组口径：概要 / 能做什么（功能+菜单+单据）/ 价格与敏感信息（敏感开关聚合）/
 * 能看哪些数据（数据范围+记录规则）/ 高级（字段级保护+继承角色）。
 * 左侧导航复用 `SettingsLayout`，不另造外壳。</p>
 */
import { ref, computed, onMounted, h } from 'vue'
import { useRoute, useRouter, onBeforeRouteLeave } from 'vue-router'
import { message, Modal } from 'ant-design-vue'
import { ArrowLeftOutlined, ReloadOutlined, AppstoreOutlined } from '@ant-design/icons-vue'
import ErrorBoundary from '@/components/ErrorBoundary/ErrorBoundary.vue'
import PageContainer from '@/components/PageContainer/PageContainer.vue'
import SettingsLayout from '@/components/SettingsLayout/SettingsLayout.vue'
import { roleApi, type RoleInfo } from '@/api/role'
import { roleInheritanceApi } from '@/api/roleInheritance'
import menuApi from '@/api/menu'
import { roleBillTypeApi, type BillTypeDetail } from '@/api/roleBillType'
import { permissionApi } from '@/api/permission'
import { permissionTemplateApi, type PermissionTemplateItem } from '@/api/permissionTemplate'
import { recordRuleApi } from '@/api/recordRule'
import { fieldPermissionApi } from '@/api/fieldPermission'
import { dataScopeApi } from '@/api/dataScope'
import { useUserStore } from '@/stores/user'
// 三个细粒度分组（字段级保护 / 数据范围 / 记录规则）：后端与表齐全，此前零前端入口，本页承接
import RoleFieldPermissionTab from './components/RoleFieldPermissionTab.vue'
import RoleDataScopeTab from './components/RoleDataScopeTab.vue'
import RoleOrgTab from './components/RoleOrgTab.vue'
import RoleRecordRuleTab from './components/RoleRecordRuleTab.vue'
// 价格与敏感信息：把散在各业务域里的敏感开关按业务名聚到一处（只读展示层，写的是同一批权限码）
import PriceSensitivePanel from './components/PriceSensitivePanel.vue'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

/**
 * 左侧导航：五个入口 = 五个关注点。
 *
 * 顺序即用户心智模型：先知道是什么 → 能做什么 → 「钱与敏感数据」单独拉出来
 * （对标 ql361 把「价格权限 / 特殊权限」做成独立一级分组）→ 能看哪些数据 → 高级。
 *
 * 为什么「价格与敏感信息」单独成组而不是留在功能矩阵里：这些码散在
 * master-data / sale / purchase / finance / settings 五个模块的矩阵里，
 * 「商品批发价查看」实际叫 `product:wholesale-price:view`，
 * 管理员既找不到也看不懂（详见 `permissionPresets.ts` 顶部说明）。
 */
const NAV_ITEMS = [
  { key: 'overview', label: '概要' },
  { key: 'capability', label: '能做什么' },
  { key: 'price', label: '价格与敏感信息' },
  { key: 'data', label: '能看哪些数据' },
  { key: 'advanced', label: '高级' },
]
/**
 * 当前分组。支持用 `?section=` 深链进来（如「字段可见性矩阵」点某个格子跳到
 * `?section=advanced` 去改该角色的敏感字段规则）；非法的值一律退回默认分组，
 * 不因为一个脏 query 把页面搞成空白。
 *
 * 默认分组 = 「能做什么」（功能矩阵）：这个页面 95% 的使用场景就是「给岗位勾权限」，
 * 一进来就该落在矩阵上，而不是先看一屏只读的「概要」（概要仍在，一次点击可达）。
 * 2026-10-12 按「渐进披露」调整，见 docs/权限配置页-生产级差距与简化建议-20261012.md §8.3。
 */
const activeSection = ref(
  typeof route.query.section === 'string' && NAV_ITEMS.some(i => i.key === route.query.section)
    ? (route.query.section as string)
    : 'capability',
)

const loading = ref(false)
const saving = ref(false)
const savedAt = ref('')

/** 角色 id：雪花 ID 一律按字符串透传，禁止 Number() */
const roleId = computed(() => String(route.params.roleId || ''))
/** 供子组件与接口使用（roleApi 的签名是 number，这里只做类型断言，不做数值转换） */
const permMatrixRoleId = computed(() => roleId.value)
const role = ref<RoleInfo | null>(null)
const roleName = computed(() => role.value?.roleName || '')

/**
 * 拆包：响应拦截器在成功时已把 Result 拆成 data 本体（见 utils/request.ts），
 * 因此运行时拿到的通常就是数据本身；这里同时兼容尚未拆包的 { data: ... } 形态。
 */
function unwrap<T>(res: unknown): T | null {
  if (res === null || res === undefined) return null
  const wrapped = res as { data?: T }
  return wrapped.data !== undefined ? wrapped.data : (res as T)
}

/** 归一化为字符串数组（雪花 ID 一律按字符串处理，禁止 Number()） */
function normalizeIdList(raw: unknown): string[] {
  const list = Array.isArray(raw) ? raw : []
  return list.map((v: unknown) => String(v))
}

function asApiId(id: string | number): number {
  return id as unknown as number
}

/**
 * 返回角色列表页。
 *
 * 列表页的 URL 由 `sys_menu.path` 决定 —— 实测在用的菜单（id 80531，component 指向
 * `views/system/role/index.vue`）path 是 **`md/staff-role`**，不是 `system/role`，
 * 所以这里**不能写死**：
 *   ① 优先用列表页跳转时带上的 `?from=`（100% 准确）；
 *   ② 直接输网址进来时，按 component 反查菜单树重建路径，口径与
 *      `router/dynamicRoutes.ts` 的 `transformMenuToRoutes` / `flattenDisplayGroup` 一致
 *      （display_group 节点不占 URL 层级；子路径以父路径开头时要剥掉父前缀）。
 */
function resolveRoleListPath(): string {
  const target = 'views/system/role/index.vue'
  const walk = (nodes: any[], parentPath: string, segs: string[]): string | null => {
    for (const n of nodes || []) {
      if (n?.displayGroup === 1) {
        const hit = walk(n.children || [], parentPath, segs)
        if (hit) return hit
        continue
      }
      let p = String(n?.path || '')
      if (parentPath && p && p.startsWith(parentPath + '/')) p = p.substring(parentPath.length + 1)
      else if (p.startsWith('/')) p = p.substring(1)
      const next = p ? [...segs, p] : segs
      if (n?.component === target) return '/' + next.join('/')
      const hit = walk(n?.children || [], String(n?.path || parentPath), next)
      if (hit) return hit
    }
    return null
  }
  return walk((userStore.menus as any[]) || [], '', []) || '/md/staff-role'
}

const goBack = () => {
  const from = route.query.from
  // 要求以单个 '/' 开头：排除 '//evil.com' 这类协议相对地址被当成站内路径
  if (typeof from === 'string' && from.startsWith('/') && !from.startsWith('//')) {
    router.push(from)
    return
  }
  router.push(resolveRoleListPath())
}
function handleError(err: any) { console.warn('[ErrorBoundary]', err) }

// ── 权限矩阵（功能权限）：对标 ql361「角色权限设置」 ──────────────────────────
// ql361 形态 = 左侧域树 + 右侧「行号｜所属模块｜☑｜功能名称｜查看｜打印｜增加｜删除｜修改｜导出」勾选矩阵。
// 数据源 sys_permission，permission_code 形如 `hr:employee:create`：
//   · 域（左树一级）= 后端回填的 module_code；功能点（矩阵行）= 去掉动作段的完整前缀；动作 = 最后一段
//   · 动作按 ACTION_COLUMNS 归入 7 列，未列入的动作一律落「允许」列（语义上都是开关型权限）
const permMatrixDomainKey = ref('')
const permMatrixModuleKey = ref('')
const permMatrixExpandedDomains = ref<string[]>([])
const permMatrixDomainKeyword = ref('')

/**
 * 三个细粒度分组的只读态：**按分组各自判断**（各自的权限码）。
 * 原实现是三个权限码取「或」，结果是只有功能权限分配权的人也能编辑字段权限，
 * 用户填完才被后端的 @SaCheckPermission 拒绝 —— 这里改成各分组用各自的权限码。
 */
const readonlyFieldPerm = computed(() => !userStore.hasPermission('tenant-admin:field-permission:assign'))
const readonlyDataScope = computed(() => !userStore.hasPermission('tenant-admin:data-scope:assign'))
const readonlyRoleOrg = computed(() => !userStore.hasPermission('tenant-admin:role-org:assign'))
// 记录规则后端已补齐 system:record-rule:* 权限码（此前该 Controller 无任何权限校验）
const readonlyRecordRule = computed(() => !userStore.hasPermission('tenant-admin:record-rule:update'))
const readonlyInheritance = computed(() => !userStore.hasPermission('tenant-admin:role-inheritance:manage'))

/* ══════════════ 套用岗位模板（2026-10-12 接上后端已有能力）══════════════ */

const templateModalVisible = ref(false)
const templateLoading = ref(false)
const templates = ref<PermissionTemplateItem[]>([])
/** 单选值是字符串（雪花 id 不能过 Number） */
const selectedTemplateId = ref<string>('')
const applyingTemplate = ref(false)
const canApplyTemplate = computed(() => userStore.hasPermission('tenant-admin:permission-template:apply'))

/** 模板里权限项的条数（后端正常给数组；容错字符串形态） */
function templateCodeCount(t: PermissionTemplateItem): number {
  const cfg = t.permissionConfig
  if (Array.isArray(cfg)) return cfg.length
  if (typeof cfg === 'string') {
    try {
      const parsed = JSON.parse(cfg)
      return Array.isArray(parsed) ? parsed.length : 0
    } catch { return 0 }
  }
  return 0
}

async function openTemplateModal() {
  templateModalVisible.value = true
  selectedTemplateId.value = ''
  templateLoading.value = true
  try {
    // 与页内其它接口同口径：响应拦截器已把 Result 拆成 data，这里仍用 unwrap 兼容未拆包的形态
    const res = await permissionTemplateApi.systemTemplates()
    const list = unwrap<PermissionTemplateItem[]>(res)
    templates.value = Array.isArray(list) ? list : []
  } catch (e) {
    templates.value = []
    message.error('加载岗位模板失败')
  } finally {
    templateLoading.value = false
  }
}

async function applySelectedTemplate() {
  const tpl = templates.value.find(t => String(t.id) === selectedTemplateId.value)
  if (!tpl) {
    message.warning('请先选择一个岗位模板')
    return
  }
  // 套用会 reload 整页数据（loadAll 会清空未保存的勾选）⇒ 有未保存改动时先拦下来，
  // 否则用户会以为"套用之后我刚才的勾选还在"，其实被丢了。
  if (hasUnsavedChanges.value) {
    message.warning('本页有未保存的改动：请先点「保存」，或刷新页面放弃改动后再套用模板')
    return
  }
  applyingTemplate.value = true
  try {
    await permissionTemplateApi.applyToRole(tpl.id, roleId.value)
    templateModalVisible.value = false
    message.success(`已套用「${tpl.templateName}」，正在重新加载本角色的权限…`)
    await loadAll()
  } catch (e: any) {
    message.error(e?.message || '套用模板失败')
  } finally {
    applyingTemplate.value = false
  }
}

/**
 * 「敏感信息保护」「数据可见范围」两个分组的子组件引用。
 *
 * 这两个分组是**全量覆盖**式保存（提交时以列表为准），原先各自只有分组内的保存按钮：
 * 用户在分组里改完直接走人，改动就**静默丢失**了。
 * 现在右上角「保存」会一并提交它们，离开页面前也会拦截未保存的改动。
 *
 * 「精细数据规则」不在此列 —— 它是即时提交（新增/编辑点确定即落库），没有暂存态。
 */
const fieldPermTabRef = ref<{ load?: () => Promise<void>; save: () => Promise<boolean>; hasChanges: boolean } | null>(null)
const dataScopeTabRef = ref<{ load?: () => Promise<void>; save: () => Promise<boolean>; hasChanges: boolean } | null>(null)
const roleOrgTabRef = ref<{ load?: () => Promise<void>; save: () => Promise<boolean>; hasChanges: boolean } | null>(null)

/**
 * 「精细数据规则」的自重载钥匙。
 *
 * 该组件是即时保存型（没有暂存态），因此没有暴露 save/load —— 它靠 `watch(roleId, load)`
 * 自加载。点「刷新」时 roleId 没变、watch 不触发，故用 :key 强制重建来重载。
 */
const recordRuleKey = ref(0)

/** 全量覆盖型分组是否有未保存改动（离开页面时据此拦截） */
const hasUnsavedFineGrained = computed(() =>
  !!fieldPermTabRef.value?.hasChanges || !!dataScopeTabRef.value?.hasChanges
    || !!roleOrgTabRef.value?.hasChanges
)

/**
 * 命名空间（`permission_code` 第一段）→ 中文模块名 —— **域内的二级展示名**。
 * 理由：第一段是开发命名空间（`system`/`user`/`erp`…），一个业务域下往往有多个，
 * 二级展示既保住了开发侧的可读性，又不会让用户看到一堆伪业务域。
 */
const MODULE_LABELS: Record<string, string> = {
  system: '系统管理', user: '用户', role: '角色', permission: '权限', department: '组织架构',
  position: '岗位', tenant: '租户', 'data-permission': '数据权限', 'permission-template': '权限模板',
  'role-inheritance': '角色继承', log: '日志', datasource: '数据源', workflow: '工作流', set: '设置',
  platform: '平台管理', hr: '人力资源', crm: '客户关系', erp: 'ERP 通用',
  sale: '销售', purchase: '采购', stock: '库存', finance: '财务',
  payment: '收付款', dms: '配送',
}

/**
 * 模块编码（`sys_permission.module_code`）→ 一级分组展示名。**键序即展示顺序**（对齐主导航）。
 *
 * <p>2026-09-27 改造：一级分组此前靠 `DOMAIN_RULES` 里 13 条正则按权限码前缀现猜
 * （`erp:expense:` 归财务、`erp:product:` 归资料…），属于"客户端推断归属"。
 * 现在归属是**后端数据自带的列**（迁移 V11.529.0 回填，对标 Odoo 的
 * `ir_model_data.module`），前端只做展示名映射，不再持有业务判断。</p>
 */
const MODULE_CODE_LABELS: Record<string, string> = {
  sale: '销售管理', purchase: '采购管理', warehouse: '仓储管理', dms: '配送管理',
  finance: '财务管理', crm: '客户服务', marketing: '营销管理', analytics: '分析',
  'master-data': '资料', trade: '交易', hr: '人力资源', agreement: '协议',
  settings: '设置', system: '系统',
  base: '平台通用',
}

/**
 * 租户可用模块范围。
 *
 * 平台授予租户是**模块级**（`sys_tenant_module`）：租户没开通采购模块，
 * 岗位权限页就不该出现采购的权限码和菜单，更不该能授给员工。
 * `base` 是平台通用（工作台等），不在 sys_tenant_module 里，显式放行。
 *
 * 模块数据未就绪时不过滤（fail-open）：否则一次加载抖动会让整页变空，
 * 而保存接口是全量覆盖语义 —— 那会误清角色已有授权。
 */
function isModuleEntitled(moduleCode?: string): boolean {
  if (!moduleCode || moduleCode === 'base') return true
  // 系统租户（tenantId=1）/ 平台账号不受模块授权约束：平台自身就是全模块，
  // 若也按 sys_tenant_module 过滤，系统租户的配置页会被打成空白。
  if (userStore.isSystemUser || String(userStore.tenantId) === '1') return true
  if (!userStore.moduleCodesLoaded) return true
  return (userStore.validModuleCodes || []).includes(moduleCode)
}

/** 全量权限池（仅正常态：status=0；且只保留本租户已开通模块）。`moduleCode` 来自后端回填的归属列 */
const permPool = ref<Array<{ id: string; code: string; name: string; moduleCode: string }>>([])
/** 工作副本：当前勾选的 permission id 集合（统一字符串，规避雪花 ID 精度丢失） */
const permCheckedIds = ref<Set<string>>(new Set())
/** 打开页面时的原始授权集合：保存前据此算出「本次新增/移除」明细，让改动可见 */
const permOriginalIds = ref<Set<string>>(new Set())

/**
 * 三个维度的「回显是否成功」标记 —— 回显失败的维度**禁止提交**。
 *
 * 原因：`POST /role/{id}/permissions`、`/menus`、`/bill-types` 都是**全量覆盖**语义，
 * 后端收到空数组即执行 delete 清空（见 SysRoleServiceImpl.assignPermissions 的空列表分支）。
 * 若回显失败后仍允许保存，就会把该角色「已有的授权」当成「用户取消勾选」提交上去，
 * 静默清空权限，而界面上看不出删了什么。
 */
const permTabLoaded = ref(false)
const menuTabLoaded = ref(false)
const billTypeTabLoaded = ref(false)

// ── 权限生效性（「勾了到底管不管用」） ───────────────────────────────
/**
 * 无消费方的权限码集合：后端没有 @SaCheckPermission/@RequirePermission 注解、前端也没有
 * v-permission 指令或 checkPermission() 调用 —— 勾进角色不会控制任何东西。
 *
 * 数据来自 `GET /permission/effectivity`（由 tools/gen-permission-effectivity.py 扫描源码生成）。
 * 矩阵据此**只做视觉标注、不禁用勾选**：这些码可能是尚未接线的新功能，禁用会让管理员无法预配置。
 */
const ineffectiveCodes = ref<Set<string>>(new Set())
const effectivityLoaded = ref(false)

/** 该权限码是否「未生效」（无任何消费方） */
function isIneffective(code: string): boolean {
  return !!code && ineffectiveCodes.value.has(code)
}

async function loadPermissionEffectivity() {
  if (effectivityLoaded.value) return
  try {
    const res = await permissionApi.getEffectivity()
    // 兼容两种返回：拦截器已拆包（直接是清单对象）或未拆包（{ data: 清单 }）
    type EffectivityShape = { available?: boolean; ineffective?: string[] }
    const raw = res as unknown as EffectivityShape & { data?: EffectivityShape }
    const payload: EffectivityShape | undefined = Array.isArray(raw?.ineffective) ? raw : raw?.data
    if (payload && payload.available !== false && Array.isArray(payload.ineffective)) {
      ineffectiveCodes.value = new Set(payload.ineffective)
    }
  } catch (err) {
    console.warn('[系统管理] 权限生效性清单加载失败，本次不做「未生效」标注', err)
  } finally {
    effectivityLoaded.value = true
  }
}

// ── 菜单权限 ───────────────────────────────
/**
 * 菜单可见性**由功能权限派生**，不再单独勾选（与后端 MenupPermissionDeriver /
 * SysMenuServiceImpl#getUserMegaMenus 同一口径）：
 *
 *   - 菜单码为空，或权限码库里没有任何权限码以它为前缀 ⇒ fail-open，保持可见；
 *   - 否则「持有以该菜单码为前缀的权限码」才可见。
 *
 * 因此「勾了采购权限 → 采购菜单自动出现/选中；没勾 → 采购菜单不出现」，
 * 管理员不需要也不可能在这里手工维护一套与功能权限不一致的菜单。
 */
const menuTree = ref<any[]>([])

/** 菜单码前缀展开：a:b:c → { a:b:c, a:b, a }（与后端 prefix 语义一致，按冒号边界切） */
function expandMenuPrefixes(codes: Iterable<string>): Set<string> {
  const prefixes = new Set<string>()
  for (const raw of codes) {
    if (!raw) continue
    let code = raw.trim()
    while (code) {
      prefixes.add(code)
      const idx = code.lastIndexOf(':')
      if (idx <= 0) break
      code = code.slice(0, idx)
    }
  }
  return prefixes
}

/** 权限码库里出现过的全部菜单码前缀：不在其中的菜单视为「权限库尚未覆盖」⇒ 保持可见 */
const knownMenuPrefixes = computed(() => expandMenuPrefixes(permPool.value.map(p => p.code)))

/** 当前勾选的功能权限所覆盖的菜单码前缀 */
const heldMenuPrefixes = computed(() => {
  const codes: string[] = []
  for (const p of permPool.value) {
    if (permCheckedIds.value.has(p.id)) codes.push(p.code)
  }
  return expandMenuPrefixes(codes)
})

/** 该菜单是否应显示（口径与后端菜单派生完全一致） */
function isMenuDerivedVisible(menuCode?: string): boolean {
  if (!menuCode) return true
  if (!knownMenuPrefixes.value.has(menuCode)) return true
  return heldMenuPrefixes.value.has(menuCode)
}

/**
 * 派生后的菜单树：无权限的菜单直接不显示（不是置灰）。
 * 目录节点（menuType=0）是否保留取决于是否还有可见子节点，与后端 pruneEmptyDirectories 对齐。
 */
const derivedMenuTree = computed(() => deriveMenuTree(menuTree.value))

function deriveMenuTree(nodes: any[]): any[] {
  const result: any[] = []
  for (const node of nodes) {
    // 模块门：本租户没开通的模块，整棵子树都不出现在岗位权限页
    if (!isModuleEntitled(node.moduleCode)) continue
    const children = node.children?.length ? deriveMenuTree(node.children) : []
    const isDirectory = node.menuType === 0
    if (isDirectory) {
      if (children.length) result.push({ ...node, children, disableCheckbox: true })
    } else if (isMenuDerivedVisible(node.menuCode)) {
      // 复选框只展示派生结果，不允许手工改（手工改出来的值与功能权限必然打架）
      result.push({ ...node, children: undefined, disableCheckbox: true })
    }
  }
  return result
}

/** 菜单勾选状态 = 派生结果中的可见叶子节点（id 可能是字符串，取决于后端 Long 序列化配置） */
const checkedMenuKeys = computed<Array<string | number>>(() => {
  const keys: Array<string | number> = []
  const walk = (nodes: any[]) => {
    for (const n of nodes) {
      if (n.children?.length) walk(n.children)
      else if (isMenuDerivedVisible(n.menuCode)) keys.push(n.id)
    }
  }
  walk(derivedMenuTree.value)
  return keys
})

// ── 单据类型权限 ───────────────────────────
const billTypeData = ref<BillTypeDetail[]>([])
const billTypeColumns = [
  { title: '单据类型', dataIndex: 'billTypeName', key: 'billTypeName', width: 150 },
  { title: '能做什么', key: 'level', width: 180 },
  // 类型编码是开发/实施口径，放在最后，业务管理员一般不需要看
  { title: '类型编码', dataIndex: 'billType', key: 'billType', width: 100 },
]
/** 回显后的单据授权快照：用于判断有无未保存改动 */
const billTypeOriginalJson = ref('[]')
const billTypeDirty = computed(() =>
  JSON.stringify(billTypeData.value.map(d => [d.billType, d.permissionLevel])) !== billTypeOriginalJson.value
)

// ── 继承角色（Odoo 的 res.groups.implied_ids） ─────────────────────────
/** 本角色继承的父角色 id（字符串，规避雪花 ID 精度丢失） */
const inheritanceParentIds = ref<string[]>([])
/** 打开页面时的原始集合：保存前据此算增删明细 */
const inheritanceOriginalIds = ref<string[]>([])
/** 候选角色（可被继承的角色，排除自己） */
const inheritanceAllRoles = ref<Array<{ id: string; label: string }>>([])
const inheritanceLoading = ref(false)
const inheritanceSaving = ref(false)
/** 回显是否成功 —— 与三个权限维度同样的纪律：回显失败禁止提交（否则会误删既有继承） */
const inheritanceTabLoaded = ref(false)

const inheritanceDirty = computed(() => {
  const a = [...inheritanceParentIds.value].sort().join(',')
  const b = [...inheritanceOriginalIds.value].sort().join(',')
  return a !== b
})

const inheritanceCandidateOptions = computed(() =>
  inheritanceAllRoles.value.filter(r => r.id !== permMatrixRoleId.value),
)

/** 概要用：已继承父角色的显示名 */
const inheritanceParentNames = computed(() =>
  inheritanceParentIds.value.map(id =>
    inheritanceAllRoles.value.find(r => r.id === id)?.label || `#${id}`,
  ),
)

/** 三个维度的标准 CRUD 操作 + 1 列「允许」（对齐 ql361 的「特殊权限 / 价格权限」） */
type ActionKey = 'view' | 'print' | 'create' | 'delete' | 'update' | 'export' | 'allow'

const ACTION_COLUMNS: Array<{ key: ActionKey; title: string }> = [
  { key: 'view', title: '查看' },
  { key: 'print', title: '打印' },
  { key: 'create', title: '增加' },
  { key: 'delete', title: '删除' },
  { key: 'update', title: '修改' },
  { key: 'export', title: '导出' },
  { key: 'allow', title: '允许' },
]

/**
 * 动作码 → 矩阵列。**未命中的动作一律归「允许」列**（开关型权限，对齐 ql361 的特殊权限/价格权限）。
 *
 * ⚠️ `update` 必须**显式列出**：它是最高频的动作，一旦兜底改成 allow 就会整列掉进「允许」。
 * 规则：**能表达为"改动既有数据"的都归 update**（含审批/分配/配置/流转），
 * 只有工具类、动作语义无法用 CRUD 表达（manage/check/cache/simulate/test…）才落「允许」。
 */
const ACTION_BUCKETS: Record<Exclude<ActionKey, 'allow'>, string[]> = {
  view: ['list', 'view', 'detail', 'query', 'search', 'stats', 'report', 'analysis', 'diagram', 'detailrefresh', 'candidates', 'auto', 'clock'],
  print: ['print', 'downloadpdf'],
  create: ['create', 'add', 'apply', 'submit', 'import', 'dataimport', 'register', 'generate', 'convert', 'batchconvert', 'convertfromdetail', 'renewapply', 'addtolevel'],
  delete: ['delete', 'remove', 'cancel', 'cancelconfirm', 'clear', 'reset', 'reset-password', 'kickout'],
  update: [
    'update', 'edit', 'modify', 'update-status', 'status',
    'approve', 'approval', 'batchapprove', 'audit', 'confirm',
    'assign', 'assign-role', 'assign-menu', 'assign-permission', 'batchassign', 'reassign',
    'config', 'rule', 'quota', 'policy', 'publish', 'activate', 'deactivate', 'disable', 'enable',
    'complete', 'ship', 'sign', 'transfer', 'move', 'issue', 'process', 'reopen', 'restore', 'operate', 'intervene',
  ],
  export: ['export', 'download'],
}

/**
 * 【兜底口径】按权限码前缀推断业务域。
 *
 * 正常路径已改为读后端回填的 `module_code`（见 `resolveModuleLabel`）——
 * 这一段只在归属列缺失时兜底，避免整棵树塌进「其他」。
 */
const DOMAIN_RULES: Array<{ domain: string; test: (code: string) => boolean }> = [
  { domain: '销售', test: c => c.startsWith('sale:') },
  { domain: '采购', test: c => c.startsWith('purchase:') },
  { domain: '仓储', test: c => c.startsWith('stock:') },
  { domain: '配送', test: c => c.startsWith('dms:') },
  { domain: '财务', test: c => c.startsWith('finance:') || c.startsWith('payment:') || c.startsWith('receipt:') || c.startsWith('erp:expense:') },
  { domain: 'CRM', test: c => c.startsWith('crm:') },
  {
    domain: '资料',
    test: c => c.startsWith('department:') || c.startsWith('position:') || c.startsWith('erp:product:')
      || c.startsWith('product:') || c.startsWith('partner:'),
  },
  { domain: '特殊权限', test: c => c.startsWith('doc:') || c.startsWith('print:') },
  { domain: '人力资源', test: c => c.startsWith('hr:') },
  {
    domain: '设置',
    test: c => /^(set|workflow|datasource|tenant|data-permission|permission-template|role-inheritance):/.test(c),
  },
  {
    domain: '系统',
    test: c => /^(system|user|role|permission|log|platform):/.test(c),
  },
]

function resolveDomainLabel(code: string): string {
  for (const rule of DOMAIN_RULES) {
    if (rule.test(code)) return rule.domain
  }
  return '其他'
}

/**
 * 一级分组的展示名。
 *
 * 主路径：`module_code` —— 后端数据自带的归属（迁移 V11.529.0 回填，对标 Odoo
 * `ir_model_data.module`）。前端因此不再持有「哪个命名空间属于哪个业务域」这类业务判断。
 * 兜底：归属列缺失时退回 `resolveDomainLabel` 的老口径 —— 该状态由
 * `tools/audit-module-ownership.py` 门禁挡着，正常不会出现。
 */
function resolveModuleLabel(moduleCode: string, code: string): string {
  if (moduleCode) return MODULE_CODE_LABELS[moduleCode] || moduleCode
  return resolveDomainLabel(code)
}

/** 取一组中文名的**最长公共前缀**作为功能点显示名（比动作词表剥离更稳） */
function commonPrefix(names: string[]): string {
  const valid = names.filter(n => !!n)
  if (!valid.length) return ''
  let prefix = valid[0]
  for (const n of valid.slice(1)) {
    let i = 0
    while (i < prefix.length && i < n.length && prefix[i] === n[i]) i++
    prefix = prefix.slice(0, i)
    if (!prefix) break
  }
  return prefix.trim()
}

/**
 * 权限池 → 业务域 / 模块（命名空间） / 功能点 / 动作 分组。
 *
 * 左树是**两级**（域 → 模块），与 ql361 的「资料 → 职员权限 → 右侧功能点矩阵」同构；
 * 右侧矩阵始终展示「当前模块」下的功能点 × 7 类操作。
 */
const permDomains = computed(() => {
  type PermEntry = { id: string; code: string; name: string; action: string }
  const byDomain = new Map<string, Map<string, Map<string, PermEntry[]>>>()
  for (const p of permPool.value) {
    const domain = resolveModuleLabel(p.moduleCode, p.code)
    const segs = p.code.split(':')
    const moduleKey = segs[0] || '其他'
    const action = segs.length > 1 ? segs[segs.length - 1] : ''
    const feature = segs.length > 1 ? segs.slice(0, -1).join(':') : segs[0]
    if (!byDomain.has(domain)) byDomain.set(domain, new Map())
    const modules = byDomain.get(domain)!
    if (!modules.has(moduleKey)) modules.set(moduleKey, new Map())
    const features = modules.get(moduleKey)!
    if (!features.has(feature)) features.set(feature, [])
    features.get(feature)!.push({ id: p.id, code: p.code, name: p.name, action })
  }
  // 分组顺序对齐主导航（MODULE_CODE_LABELS 的键序），未登记模块与「其他」恒排最后
  const order = Object.keys(MODULE_CODE_LABELS)
  const sorted = Array.from(byDomain.entries()).sort((a, b) => {
    const ia = order.indexOf(a[0])
    const ib = order.indexOf(b[0])
    return (ia < 0 ? Number.MAX_SAFE_INTEGER : ia) - (ib < 0 ? Number.MAX_SAFE_INTEGER : ib)
  })
  return sorted.map(([domain, modules]) => ({
    key: domain,
    label: domain,
    permCount: Array.from(modules.values()).reduce(
      (sum, features) => sum + Array.from(features.values()).reduce((s, arr) => s + arr.length, 0), 0),
    modules: Array.from(modules.entries()).map(([moduleKey, features]) => ({
      key: moduleKey,
      label: MODULE_LABELS[moduleKey] || moduleKey,
      permCount: Array.from(features.values()).reduce((s, arr) => s + arr.length, 0),
      featureCount: features.size,
      features: Array.from(features.entries()).map(([featureKey, perms]) => {
        const cells: Record<ActionKey, { ids: string[]; labels: string[]; codes: string[]; stale: boolean }> = {
          view: { ids: [], labels: [], codes: [], stale: false },
          print: { ids: [], labels: [], codes: [], stale: false },
          create: { ids: [], labels: [], codes: [], stale: false },
          delete: { ids: [], labels: [], codes: [], stale: false },
          update: { ids: [], labels: [], codes: [], stale: false },
          export: { ids: [], labels: [], codes: [], stale: false },
          allow: { ids: [], labels: [], codes: [], stale: false },
        }
        for (const p of perms) {
          // 命不中 6 类标准动作的（转正离职/审批/反审核/规则配置…）落「允许」列
          const bucket = (Object.keys(ACTION_BUCKETS) as Array<Exclude<ActionKey, 'allow'>>)
            .find(k => ACTION_BUCKETS[k].includes(p.action)) || 'allow'
          cells[bucket].ids.push(p.id)
          cells[bucket].labels.push(p.name || p.code)
          cells[bucket].codes.push(p.code)
        }
        // 该格内的权限码是否**全部**没有消费方（勾了也不生效）
        for (const k of Object.keys(cells) as ActionKey[]) {
          cells[k].stale = cells[k].codes.length > 0 && cells[k].codes.every(c => isIneffective(c))
        }
        return {
          featureKey,
          featureName: commonPrefix(perms.map(p => p.name)) || featureKey,
          cells,
          allIds: perms.map(p => p.id),
          allStale: perms.length > 0 && perms.every(p => isIneffective(p.code)),
        }
      }),
    })),
  }))
})

/** 左树筛选：域或模块名命中即保留 */
const filteredDomains = computed(() => {
  const kw = permMatrixDomainKeyword.value.trim().toLowerCase()
  if (!kw) return permDomains.value
  return permDomains.value
    .map(d => ({
      ...d,
      modules: d.modules.filter(m => m.label.toLowerCase().includes(kw) || m.key.toLowerCase().includes(kw)),
    }))
    .filter(d => d.modules.length > 0 || d.label.toLowerCase().includes(kw) || d.key.toLowerCase().includes(kw))
})

/** 当前选中的模块（右侧矩阵的数据源） */
const currentModule = computed(() => {
  const domain = permDomains.value.find(d => d.key === permMatrixDomainKey.value)
  if (!domain) return null
  return domain.modules.find(m => m.key === permMatrixModuleKey.value) || null
})

/**
 * 菜单码 → 菜单节点。只收本租户已开通模块的菜单，避免矩阵里出现「配了也看不到」的菜单。
 */
const menuByCode = computed(() => {
  const map = new Map<string, any>()
  const walk = (nodes: any[]) => {
    for (const n of nodes) {
      if (!isModuleEntitled(n.moduleCode)) continue
      if (n.menuCode) map.set(n.menuCode, n)
      if (n.children?.length) walk(n.children)
    }
  }
  walk(menuTree.value)
  return map
})

/**
 * 找到一个功能点对应的菜单：先精确匹配菜单码，再按「:」边界做双向包含。
 * 找不到就返回空（按钮/字段级权限本来就没有独立菜单，不强行编一个）。
 */
function menusForFeature(featureKey: string): any[] {
  if (!featureKey) return []
  const exact = menuByCode.value.get(featureKey)
  if (exact) return [exact]
  const hits: any[] = []
  for (const [code, node] of menuByCode.value) {
    if (code.startsWith(featureKey + ':') || featureKey.startsWith(code + ':')) hits.push(node)
  }
  return hits
}

/** 当前模块下的矩阵行（含选中态） */
const permMatrixRows = computed(() => {
  const domain = currentModule.value
  if (!domain) return []
  return domain.features.map(f => {
    const cells: Record<ActionKey, {
      ids: string[]; labels: string[]; codes: string[]
      checked: boolean; indeterminate: boolean; stale: boolean
    }> = {} as any
    for (const col of ACTION_COLUMNS) {
      const ids = f.cells[col.key]?.ids || []
      const labels = f.cells[col.key]?.labels || []
      const hit = ids.filter(id => permCheckedIds.value.has(id)).length
      cells[col.key] = {
        ids,
        labels,
        codes: f.cells[col.key]?.codes || [],
        stale: !!f.cells[col.key]?.stale,
        checked: ids.length > 0 && hit === ids.length,
        indeterminate: hit > 0 && hit < ids.length,
      }
    }
    const hitAll = f.allIds.filter(id => permCheckedIds.value.has(id)).length
    // 菜单列只读：勾了任一操作权限，对应菜单就由权限派生显示为选中
    const menus = menusForFeature(f.featureKey)
    return {
      ...f,
      cells,
      menus,
      menuChecked: menus.length > 0 && menus.every(m => isMenuDerivedVisible(m.menuCode)),
      allChecked: f.allIds.length > 0 && hitAll === f.allIds.length,
      allIndeterminate: hitAll > 0 && hitAll < f.allIds.length,
    }
  })
})

const permMatrixCheckedCount = computed(() => permCheckedIds.value.size)

/** 当前模块下「未生效」的权限码条数（工具栏提示用，不给数字就没法判断这页能不能信） */
const currentModuleStaleCount = computed(() => {
  const mod = currentModule.value
  if (!mod) return 0
  let n = 0
  for (const f of mod.features) {
    for (const k of Object.keys(f.cells) as ActionKey[]) {
      n += (f.cells[k]?.codes || []).filter(c => isIneffective(c)).length
    }
  }
  return n
})

/** 当前模块是否全部选中（用于「当前模块全选」勾选框的三态） */
const currentModuleAllChecked = computed(() => {
  const mod = currentModule.value
  if (!mod || !mod.features.length) return false
  return mod.features.every(f => f.allIds.every(id => permCheckedIds.value.has(id)))
})
const currentModuleIndeterminate = computed(() => {
  const mod = currentModule.value
  if (!mod) return false
  const anyHit = mod.features.some(f => f.allIds.some(id => permCheckedIds.value.has(id)))
  return anyHit && !currentModuleAllChecked.value
})

/**
 * 本次功能权限的变更明细（新增 / 移除）。
 *
 * 为什么要有：授权是「一次点一片」的操作，保存后很难回想刚才到底改了哪几项；
 * 对齐业界的做法（SAP 授权配置文件生成前后对比、用友权限变更结构化日志），
 * 保存前把改动摊开给管理员看一眼。
 */
const permDiff = computed(() => {
  const nameOf = (id: string) => permPool.value.find(p => p.id === id)?.name || `#${id}`
  const added: string[] = []
  const removed: string[] = []
  for (const id of permCheckedIds.value) {
    if (!permOriginalIds.value.has(id)) added.push(nameOf(id))
  }
  for (const id of permOriginalIds.value) {
    if (!permCheckedIds.value.has(id)) removed.push(nameOf(id))
  }
  return { added, removed }
})

/* ══════════════ 加载 ══════════════ */

/**
 * 功能权限数据：全量权限池（仅正常态）+ 该角色已授权权限 id。
 * 失败只提示、不抛出 —— 由 loadAll 汇总后不影响其它分组展示。
 */
async function loadPermissionMatrixData() {
  try {
    // tenantId 是后端 Long 序列化的字符串（雪花 ID 超 2^53），Number() 会丢精度，故保持原值；
    // 0 是「平台级」的哨兵小整数，作为初始值保留
    const tenantIds: Array<number | string> = [0]
    const roleTenantId = role.value?.tenantId
    if (roleTenantId !== null && roleTenantId !== undefined && String(roleTenantId) !== '0') tenantIds.push(roleTenantId)
    const pool: Array<{ id: string; code: string; name: string; moduleCode: string }> = []
    const seen = new Set<string>()
    // 权限池要全量（矩阵按它渲染）：单次 size=1000 在 maxLimit 收紧后会被静默截断成前 500 条，
    // 故逐页拉取后合并（单页 ≤500，MAX_PAGES 兜底防死循环）
    const PAGE_SIZE = 200
    const MAX_PAGES = 25
    const fetchAllPermissions = async (tenantId: number | string) => {
      const rows: any[] = []
      for (let page = 1; page <= MAX_PAGES; page++) {
        const res: any = await permissionApi.getPage({ tenantId, current: page, size: PAGE_SIZE })
        const records: any[] = res?.records || []
        rows.push(...records)
        const total = Number(res?.total) || 0
        if (records.length < PAGE_SIZE || rows.length >= total) break
      }
      return rows
    }
    const results = await Promise.allSettled(tenantIds.map(tenantId => fetchAllPermissions(tenantId)))
    for (const r of results) {
      if (r.status !== 'fulfilled') continue
      for (const p of (r.value || [])) {
        if (p?.id === undefined || p?.id === null) continue
        const id = String(p.id)
        if (seen.has(id)) continue
        if (p.status !== undefined && Number(p.status) !== 0) continue
        seen.add(id)
        pool.push({ id, code: p.permissionCode || '', name: p.permissionName || '', moduleCode: p.moduleCode || '' })
      }
    }
    permPool.value = pool.filter(p => !!p.code && isModuleEntitled(p.moduleCode))
    if (!permPool.value.length) {
      message.warning('当前租户没有可配置的权限码（模块未开通，或权限表为空）')
    }
    const res = await roleApi.getPermissions(asApiId(roleId.value))
    // ⚠️ 响应拦截器已把 Result 拆成 data 本体（utils/request.ts），旧写法读 `res.data` 恒 undefined
    //    → 勾选集合恒为空 → 保存时向「全量覆盖」接口提交空数组 → 静默清空该角色全部权限。
    const authorized = normalizeIdList(unwrap<unknown[]>(res))
    permCheckedIds.value = new Set(authorized)
    permOriginalIds.value = new Set(permCheckedIds.value)
    permTabLoaded.value = true
    // 默认展开第一个域并选中它的第一个模块（ql361 是左树展开状态）
    const first = filteredDomains.value[0]
    const firstModule = first?.modules?.[0]
    permMatrixDomainKey.value = first ? first.key : ''
    permMatrixModuleKey.value = firstModule ? firstModule.key : ''
    permMatrixExpandedDomains.value = first ? [first.key] : []
  } catch (err) {
    console.warn('[角色管理] 加载权限矩阵失败', err)
    message.error('功能权限数据加载失败')
    // 回显失败必须清空并标记：否则会残留「上一个角色」的勾选，或把空集合误当成用户的取消勾选提交
    permCheckedIds.value = new Set()
    permOriginalIds.value = new Set()
    permTabLoaded.value = false
  }
}

/**
 * 菜单权限数据：只需要菜单全集。
 *
 * 不再读取 `GET /role/{id}/menus` —— 菜单可见性由功能权限派生（见 checkedMenuKeys），
 * 回显一份与功能权限无关的 sys_role_menu 勾选只会让两者打架：
 * 之前给角色勾了采购菜单但没给采购权限，页面上菜单照样是勾着的，看起来「已授权」。
 */
async function loadMenuAssignData() {
  try {
    const menuRes = await menuApi.getTree({})
    menuTree.value = menuRes ? buildPermissionTree(menuRes) : []
    menuTabLoaded.value = true
  } catch (err) {
    menuTree.value = []
    console.warn('[系统管理] 加载菜单树失败', err)
    message.error('菜单权限数据加载失败')
    menuTabLoaded.value = false
  }
}

/** 单据类型权限数据 */
async function loadBillTypeAssignData() {
  try {
    const res = await roleBillTypeApi.getRoleBillTypes(asApiId(roleId.value))
    billTypeData.value = unwrap<BillTypeDetail[]>(res) || []
    billTypeOriginalJson.value = JSON.stringify(billTypeData.value.map(d => [d.billType, d.permissionLevel]))
    billTypeTabLoaded.value = true
  } catch (err) {
    console.warn('[系统管理] 加载单据类型权限失败', err)
    message.error('单据类型权限数据加载失败')
    billTypeData.value = []
    billTypeOriginalJson.value = '[]'
    billTypeTabLoaded.value = false
  }
}

/**
 * 继承关系 + 候选角色。
 * 回显失败**不置 loaded 标记** —— 保存时会据此拒绝提交：
 * 差异提交（新增 + 删除）在"原始集合为空但其实有继承"时会把既有继承全删掉。
 */
async function loadInheritanceData() {
  inheritanceLoading.value = true
  inheritanceTabLoaded.value = false
  try {
    const [rolesRes, parentsRes] = await Promise.allSettled([
      roleApi.listAll(),
      roleInheritanceApi.getParents(roleId.value),
    ])
    if (rolesRes.status === 'fulfilled') {
      const list = unwrap<RoleInfo[]>(rolesRes.value) || []
      inheritanceAllRoles.value = list.map(r => ({
        id: String(r.id),
        label: r.roleName || r.roleCode || String(r.id),
      }))
    }
    if (parentsRes.status === 'fulfilled') {
      inheritanceParentIds.value = normalizeIdList(unwrap<unknown[]>(parentsRes.value))
      inheritanceOriginalIds.value = [...inheritanceParentIds.value]
      inheritanceTabLoaded.value = true
    } else {
      message.error('角色继承关系回显失败，该分组已禁止保存')
    }
  } finally {
    inheritanceLoading.value = false
  }
}

/**
 * 概要用计数：精细数据规则 / 敏感信息保护 / 数据可见范围。
 *
 * 这三项的子组件各自已加载过数据，但都未向外暴露条数（各自只暴露 save/hasChanges），
 * 故这里另取一次列表接口。失败一律置 null（界面显示「未取到」），
 * **绝不因为概要取数失败而影响主配置**。
 */
async function loadOverviewCounts() {
  const [ruleRes, fieldRes, scopeRes] = await Promise.allSettled([
    recordRuleApi.listByGroup(roleId.value),
    fieldPermissionApi.list(roleId.value),
    dataScopeApi.list(roleId.value),
  ])
  recordRuleCount.value = ruleRes.status === 'fulfilled' ? (unwrap<unknown[]>(ruleRes.value) || []).length : null
  fieldProtectionCount.value = fieldRes.status === 'fulfilled' ? (unwrap<unknown[]>(fieldRes.value) || []).length : null
  dataScopeRuleCount.value = scopeRes.status === 'fulfilled' ? (unwrap<unknown[]>(scopeRes.value) || []).length : null
}

/**
 * 打开页面（唯一授权入口）：一次性并发加载四个维度 + 概要计数。
 * 用 allSettled + 各自 try/catch：任一维度失败只提示，页面照常可用、其它分组照常展示。
 *
 * ⚠️ 加载失败的维度会被标成「未加载」并**禁止保存**（见 handleSave 的提交前守卫）：
 * 三个 assign* 接口都是全量覆盖语义，未加载成功 = 空集合，提交上去等于清空该维度已有授权。
 */
async function loadAll() {
  if (!roleId.value) {
    message.error('缺少角色 ID，无法打开权限设置')
    return
  }
  loading.value = true
  // 清空旧数据，避免（刷新时）残留上一次的勾选
  role.value = null
  permPool.value = []
  permCheckedIds.value = new Set()
  permOriginalIds.value = new Set()
  menuTree.value = []
  billTypeData.value = []
  billTypeOriginalJson.value = '[]'
  inheritanceParentIds.value = []
  inheritanceOriginalIds.value = []
  inheritanceAllRoles.value = []
  inheritanceTabLoaded.value = false
  // 重置「已加载」标记：上一次成功不代表这一次也成功
  permTabLoaded.value = false
  menuTabLoaded.value = false
  billTypeTabLoaded.value = false
  recordRuleCount.value = null
  fieldProtectionCount.value = null
  dataScopeRuleCount.value = null
  try {
    try {
      role.value = unwrap<RoleInfo>(await roleApi.getById(asApiId(roleId.value)))
    } catch (err) {
      console.warn('[角色管理] 加载角色信息失败', err)
      message.error('角色信息加载失败')
    }
    await Promise.allSettled([
      loadPermissionMatrixData(),
      loadMenuAssignData(),
      loadBillTypeAssignData(),
      loadInheritanceData(),
      loadOverviewCounts(),
      // 生效性清单与权限矩阵并行：它只影响标注，加载失败也不影响矩阵本身
      loadPermissionEffectivity(),
      // 两个全量覆盖型子组件只在 roleId 变化时自加载，点「刷新」得显式叫它们重载；
      // 精细数据规则没有暴露 load，用 :key 重建代替
      Promise.resolve(fieldPermTabRef.value?.load?.()),
      Promise.resolve(dataScopeTabRef.value?.load?.()),
      Promise.resolve(roleOrgTabRef.value?.load?.()),
    ])
    recordRuleKey.value += 1
  } finally {
    loading.value = false
  }
}

/* ══════════════ 勾选交互 ══════════════ */

/** 勾选/取消一个功能点在某一列下的全部权限码 */
function toggleCell(row: { cells: Record<ActionKey, { ids: string[]; checked: boolean }> }, colKey: ActionKey, checked: boolean) {
  const next = new Set(permCheckedIds.value)

  // 🔴「查看」必备规则（对标 ql361 实测行为，2026-09-20）：
  //   · 勾选任一非查看列 → **自动补勾「查看」**（不能操作一个自己看不到的功能）
  //   · 反向：该行还有其它列勾着时，点「查看」想取消会被**强制回勾**（表现为"点不动"），
  //     只有该行只剩「查看」一项时才允许取消
  //   ql361 源码里这条被租户开关 BillPowerSeparate 包裹，对标租户实测生效，故我方默认启用。
  if (colKey === 'view' && !checked) {
    const hasOther = ACTION_COLUMNS
      .filter(c => c.key !== 'view')
      .some(c => (row.cells[c.key]?.ids || []).some(id => permCheckedIds.value.has(id)))
    if (hasOther) {
      // 强制回勾：不改动任何 id，直接返回（与 ql361「点不动」的表现一致）
      return
    }
  }

  for (const id of row.cells[colKey]?.ids || []) {
    if (checked) next.add(id)
    else next.delete(id)
  }
  if (checked && colKey !== 'view') {
    for (const id of row.cells.view?.ids || []) next.add(id)
  }
  permCheckedIds.value = next
}

/** 勾选/取消一整行的全部权限码 */
function toggleRow(row: { allIds: string[]; allChecked: boolean }, checked: boolean) {
  const next = new Set(permCheckedIds.value)
  for (const id of row.allIds) {
    if (checked) next.add(id)
    else next.delete(id)
  }
  permCheckedIds.value = next
}

/** 勾选/取消当前模块的全部权限码 */
function toggleDomain(checked: boolean) {
  const mod = currentModule.value
  if (!mod) return
  const next = new Set(permCheckedIds.value)
  for (const f of mod.features) {
    for (const id of f.allIds) {
      if (checked) next.add(id)
      else next.delete(id)
    }
  }
  permCheckedIds.value = next
}

/** 展开/收起左树的某个业务域 */
function toggleDomainExpand(domainKey: string) {
  const list = permMatrixExpandedDomains.value
  permMatrixExpandedDomains.value = list.includes(domainKey)
    ? list.filter(k => k !== domainKey)
    : [...list, domainKey]
}

/** 选中某个模块（右侧矩阵随之切换） */
function selectModule(domainKey: string, moduleKey: string) {
  permMatrixDomainKey.value = domainKey
  permMatrixModuleKey.value = moduleKey
}

/**
 * 「价格与敏感信息」面板的勾选：与功能矩阵共用同一个 `permCheckedIds`。
 *
 * 这里**不套用矩阵那条「查看必备」联动规则**（勾非查看列自动补勾查看）——
 * 那条规则的前提是「同一功能点下的一行能力」，而本面板是一组**互相独立**的
 * 业务开关（「能看成本价」与「能改销售单价」之间没有依赖），
 * 强行联动会出现「只想给改价权、却被自动授了成本查看」的越权。
 */
function onSensitiveToggle(payload: { ids: string[]; checked: boolean }) {
  const next = new Set(permCheckedIds.value)
  for (const id of payload.ids) {
    if (payload.checked) next.add(id)
    else next.delete(id)
  }
  permCheckedIds.value = next
}

/* ══════════════ 保存 ══════════════ */

/** 变更确认弹窗：列出新增/移除明细，超过 12 项折叠 */
function confirmPermDiff(added: string[], removed: string[]): Promise<boolean> {
  const MAX = 12
  const renderBlock = (title: string, items: string[], color: string) =>
    h('div', { style: { marginBottom: '10px' } }, [
      h('div', { style: { fontWeight: 600, color, marginBottom: '2px' } }, `${title} ${items.length} 项`),
      h('div', { style: { fontSize: '12px', color: '#595959', maxHeight: '120px', overflowY: 'auto' } },
        items.slice(0, MAX).join('、') + (items.length > MAX ? ` … 等共 ${items.length} 项` : '')),
    ])
  return new Promise(resolve => {
    Modal.confirm({
      title: '确认权限变更',
      width: 520,
      content: h('div', [
        added.length ? renderBlock('新增', added, '#389e0d') : null,
        removed.length ? renderBlock('移除', removed, '#cf1322') : null,
      ]),
      okText: '确认保存',
      cancelText: '再检查一下',
      onOk: () => resolve(true),
      onCancel: () => resolve(false),
    })
  })
}

/**
 * 统一保存：依次提交 功能权限 → 菜单权限 → 单据类型权限 → 敏感信息保护 → 数据可见范围。
 * 某一维度失败**不中断**后续维度的提交，最后按维度名汇总提示（不笼统报「保存失败」）；
 * 只要有一处失败就留在本页，便于就地重试。
 */
async function handleSave() {
  if (!roleId.value) return
  const id = asApiId(roleId.value)
  // 保存前把本次改动摊开确认（无变更则不打扰）
  const { added, removed } = permDiff.value
  if (added.length || removed.length) {
    const confirmed = await confirmPermDiff(added, removed)
    if (!confirmed) return
  }
  // ── 提交前守卫：回显失败的维度一律不提交 ────────────────────────────
  // assign* 三个接口都是「全量覆盖」语义，拿一份没加载成功（=空）的集合去提交，
  // 等于把该维度已有授权全部删掉。宁可拒绝保存，也不能静默清空。
  const notLoaded = [
    permTabLoaded.value ? '' : '功能权限',
    menuTabLoaded.value ? '' : '菜单权限',
    billTypeTabLoaded.value ? '' : '单据类型权限',
  ].filter(Boolean)
  if (notLoaded.length) {
    message.error(`${notLoaded.join('、')}未能成功加载，已禁止保存（避免把该角色已有授权清空）。请点「刷新」后重试。`)
    return
  }

  saving.value = true
  const failedDimensions: string[] = []
  // 单据类型权限：0-无权限的不提交（与后端约定一致）
  const billTypeAssignments = billTypeData.value
    .filter(d => d.permissionLevel > 0)
    .map(d => ({ billType: d.billType, permissionLevel: d.permissionLevel }))
  try {
    // ① 功能权限
    try {
      await roleApi.assignPermissions(id, Array.from(permCheckedIds.value) as unknown as number[])
    } catch (err) {
      failedDimensions.push('功能权限')
      console.warn('[角色管理] 分配权限失败', err)
    }
    // ② 菜单权限（提交派生结果，保持 sys_role_menu 与功能权限一致；旧接口 /menu/user/client 仍在读它）
    try {
      await roleApi.assignMenus(id, checkedMenuKeys.value as unknown as number[])
    } catch (err) {
      failedDimensions.push('菜单权限')
      console.warn('[系统管理] 分配菜单失败', err)
    }
    // ③ 单据类型权限
    try {
      await roleBillTypeApi.assignBillTypes(id, billTypeAssignments)
    } catch (err) {
      failedDimensions.push('单据类型权限')
      console.warn('[系统管理] 分配单据类型权限失败', err)
    }
    // ④ 敏感信息保护 / ⑤ 数据可见范围 / ⑥ 组织·法人作业范围：全量覆盖型，由子组件自己校验后回报成败。
    //    这些分组以前只能靠各自分组内的保存按钮，点页面级「保存」不会提交它们，
    //    用户以为存了其实丢了 —— 这里统一纳入。
    for (const [name, tabRef] of [
      ['敏感信息保护', fieldPermTabRef],
      ['数据可见范围', dataScopeTabRef],
      ['组织/法人作业范围', roleOrgTabRef],
    ] as const) {
      try {
        const ok = await tabRef.value?.save()
        if (ok === false) failedDimensions.push(name)
      } catch (err) {
        failedDimensions.push(name)
        console.warn(`[角色权限] 保存${name}失败`, err)
      }
    }
    if (failedDimensions.length) {
      message.error(`${failedDimensions.join('、')}保存失败，请重试`)
      return
    }
    // 保存成功后刷新快照：否则「未保存改动」的拦截会一直误判
    permOriginalIds.value = new Set(permCheckedIds.value)
    billTypeOriginalJson.value = JSON.stringify(billTypeData.value.map(d => [d.billType, d.permissionLevel]))
    savedAt.value = new Date().toLocaleTimeString('zh-CN')
    message.success(`权限配置成功：功能权限 ${permCheckedIds.value.size} 项、菜单 ${checkedMenuKeys.value.length} 项、单据类型 ${billTypeAssignments.length} 项`)
    // 概要里的三项计数可能刚被改过
    void loadOverviewCounts()
  } finally {
    saving.value = false
  }
}

/* ══════════════ 继承角色 ══════════════ */

/** 差异提交：新增走 set，移除走 remove（后端没有"全量覆盖"接口） */
async function saveInheritance() {
  if (!inheritanceTabLoaded.value) {
    message.error('继承关系未成功加载，已禁止保存（避免把已有继承清空）')
    return
  }
  const id = roleId.value
  const before = new Set(inheritanceOriginalIds.value)
  const after = new Set(inheritanceParentIds.value)
  const toAdd = [...after].filter(i => !before.has(i))
  const toRemove = [...before].filter(i => !after.has(i))
  if (!toAdd.length && !toRemove.length) {
    message.info('继承关系没有变化')
    return
  }
  inheritanceSaving.value = true
  try {
    for (const parentId of toAdd) {
      await roleInheritanceApi.set(parentId, id)
    }
    for (const parentId of toRemove) {
      await roleInheritanceApi.remove(parentId, id)
    }
    inheritanceOriginalIds.value = [...inheritanceParentIds.value]
    message.success(`已保存：新增 ${toAdd.length} 个、移除 ${toRemove.length} 个继承`)
  } catch (err) {
    // 后端成环检测会在这里返回 400，把它的文案直接给用户（比"保存失败"有用得多）
    message.error((err as Error)?.message || '保存继承关系失败')
  } finally {
    inheritanceSaving.value = false
  }
}

function resetInheritance() {
  inheritanceParentIds.value = [...inheritanceOriginalIds.value]
}

/**
 * 菜单树 → a-tree 结构（key 是 menu id）。
 * 必须保留 menuCode / menuType：前者用于按功能权限派生可见性，后者用于区分目录与页面。
 */
const buildPermissionTree = (menus: any[]): any[] => {
  return menus.map((m: any) => ({
    title: m.menuName,
    key: m.id,
    menuCode: m.menuCode,
    menuType: m.menuType,
    moduleCode: m.moduleCode,
    children: m.children?.length ? buildPermissionTree(m.children) : undefined
  }))
}

/* ══════════════ 概要（只读总览） ══════════════ */

// 数据范围口径对齐后端 SysRole.dataScope 注释（0-全部 1-本部门 2-本部门及以下 3-仅本人 4-自定义）
const DATA_SCOPE_LABELS: Record<number, string> = {
  0: '全部数据', 1: '本部门', 2: '本部门及以下', 3: '仅本人', 4: '自定义（需另配明细）',
}

const dataScopeHint = computed(() => {
  const v = role.value?.dataScope ?? 0
  if (v === 1 || v === 2) return '非「全部数据」的范围要求成员已挂到部门上，否则会看不到数据（宁可少看，不可多看）'
  if (v === 3) return '只能看到自己创建的记录'
  if (v === 4) return '需在「能看哪些数据 → 数据可见范围」里补明细'
  return '不做部门/本人隔离'
})

/** 概要用计数：null = 未取到（不显示数字，避免"0 条"被误读成"没配"） */
const recordRuleCount = ref<number | null>(null)
const fieldProtectionCount = ref<number | null>(null)
const dataScopeRuleCount = ref<number | null>(null)

const recordRuleCountHint = computed(() =>
  recordRuleCount.value === null ? '未取到（见「能看哪些数据 → 精细数据规则」）' : `${recordRuleCount.value} 条规则`)
const fieldProtectionHint = computed(() =>
  fieldProtectionCount.value === null ? '未取到（见「高级 → 敏感信息保护」）' : `${fieldProtectionCount.value} 个字段被管控`)
const dataScopeRuleCountHint = computed(() =>
  dataScopeRuleCount.value === null ? '未取到' : `${dataScopeRuleCount.value} 条`)

/** 「能看哪些数据」里 ②③ 的展开态（默认收起；必须 v-show，见模板注释） */
const showMoreDataPerm = ref(false)

/**
 * 数据范围风险：**常驻**，不受分组/收起影响（见模板顶部说明）。
 *
 * 两条都来自实证，不是假想：
 * ① `sys_role.data_scope` 的 DDL 默认值就是 0（全部数据）—— 所以「忘了配」的后果是
 *    权限开到**最大**，而不是最小；
 * ② `data_scope=4`（自定义）但 `sys_data_scope` 明细为空时，`DataPermissionInterceptor`
 *    会注入**恒假条件** ⇒ 该角色**什么都看不到**（另一个极端，同样静默）。
 */
const dataScopeRisks = computed(() => {
  const risks: Array<{ key: string; level: 'warning' | 'error'; message: string; description: string }> = []
  // 角色还没加载出来时**不报警**：否则每次进页面都会闪一条假的「未配置」
  // （role 为 null 时 dataScope 取不到，`?? 0` 会把它误判成「全部数据」）。
  if (!role.value) return risks
  const scope = role.value.dataScope ?? 0
  if (scope === 0) {
    risks.push({
      key: 'scope-default',
      level: 'warning',
      message: '数据范围未配置 = 当前为「全部数据」，请确认',
      description:
        '数据范围的库默认值就是「全部数据」，所以「忘了配」的后果是权限开到最大、而不是最小：'
        + '这个岗位目前能操作全公司（不受部门 / 本人限制）的数据。要收窄，去「能看哪些数据 → ① 数据可见范围」。',
    })
  }
  if (scope === 4 && dataScopeRuleCount.value === 0) {
    risks.push({
      key: 'scope-custom-empty',
      level: 'error',
      message: '自定义数据范围但明细为空 ⇒ 该角色将看不到任何数据',
      description:
        '范围选了「自定义」却没有配逐对象明细时，行级过滤器会注入恒假条件 —— '
        + '结果是这个岗位什么都看不到，而不是「看到全部」。请补明细，或把它改回具体范围。',
    })
  }
  return risks
})

/** 单据类型已授权数量（0-无权限的不计） */
const billTypeGrantedCount = computed(() => billTypeData.value.filter(d => d.permissionLevel > 0).length)

/** 已勾选功能权限按业务域聚合，取前 6（概要的「主要能做什么」） */
const grantedDomainSummary = computed(() => {
  const counts = new Map<string, number>()
  for (const p of permPool.value) {
    if (!permCheckedIds.value.has(p.id)) continue
    const label = resolveModuleLabel(p.moduleCode, p.code)
    counts.set(label, (counts.get(label) || 0) + 1)
  }
  const sorted = Array.from(counts.entries()).sort((a, b) => b[1] - a[1]).slice(0, 6)
  const max = sorted.length ? sorted[0][1] : 1
  return sorted.map(([label, count]) => ({
    label,
    count,
    percent: Math.round((count / max) * 100),
  }))
})

const overviewCards = computed(() => [
  {
    key: 'perm',
    value: permMatrixCheckedCount.value,
    label: '功能权限',
    hint: '勾选的功能点数',
  },
  {
    key: 'menu',
    value: checkedMenuKeys.value.length,
    label: '可见菜单',
    hint: '左侧能看到的菜单项',
  },
  {
    key: 'bill',
    value: billTypeGrantedCount.value,
    label: '单据类型',
    hint: '允许操作的单据类型数',
  },
  {
    key: 'scope',
    value: DATA_SCOPE_LABELS[role.value?.dataScope ?? 0] || '全部数据',
    label: '数据可见范围',
    hint: '行级过滤口径',
  },
  {
    key: 'field',
    value: fieldProtectionCount.value === null ? '-' : fieldProtectionCount.value,
    label: '敏感字段管控',
    hint: '打码 / 隐藏的字段数',
  },
  {
    key: 'inherit',
    value: inheritanceParentIds.value.length,
    label: '继承角色',
    hint: '自动获得其全部权限',
  },
])

/* ══════════════ 生命周期与离开拦截 ══════════════ */

/** 页面级的「有未保存改动」判定（不含即时保存的记录规则） */
const hasUnsavedChanges = computed(() => {
  if (hasUnsavedFineGrained.value) return true
  if (inheritanceDirty.value) return true
  const permChanged = permCheckedIds.value.size !== permOriginalIds.value.size
    || [...permCheckedIds.value].some(id => !permOriginalIds.value.has(id))
  if (permChanged) return true
  // 菜单不是独立维度：它随 permCheckedIds 派生，permChanged 已覆盖其变化
  if (billTypeDirty.value) return true
  return false
})

onBeforeRouteLeave(() => {
  if (!hasUnsavedChanges.value) return true
  return new Promise<boolean>(resolve => {
    Modal.confirm({
      title: '有未保存的修改',
      content: '功能权限 / 菜单权限 / 单据权限 / 敏感信息保护 / 数据可见范围 / 继承角色里有尚未保存的修改，直接离开会丢失。',
      okText: '放弃修改并离开',
      okType: 'danger',
      cancelText: '留下继续编辑',
      onOk: () => resolve(true),
      onCancel: () => resolve(false),
    })
  })
})

onMounted(() => {
  void loadAll()
})

</script>

<style scoped>
.perm-page-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  width: 100%;
}
.perm-page-header__left {
  display: flex;
  align-items: center;
  gap: 12px;
}
.perm-page-header__title {
  font-size: 18px;
  font-weight: 600;
  color: var(--text-1, #0f172a);
  margin: 0;
}
.perm-page-header__name {
  font-size: 13px;
  color: #606266;
}
.perm-page-header__right {
  display: flex;
  align-items: center;
  gap: 12px;
}
.update-time {
  font-size: 12px;
  color: var(--text-3, #64748b);
}

/* ── 分组内的白话引导 ─────────────────────────────── */
.section-intro {
  margin-bottom: 12px;
}
/* 数据范围风险提示：常驻在分组之外，位置在所有分组之前 */
.data-scope-risk {
  margin-bottom: 12px;
}
/* 「展开 ②③」的渐进披露开关：低调，不抢矩阵的视线 */
.more-toggle {
  height: auto;
  padding: 0;
  margin-bottom: 12px;
  font-size: 12px;
}
/* ── 套用岗位模板弹窗 ── */
.template-warn { margin-bottom: 12px; }
.template-list { display: block; width: 100%; }
.template-item {
  padding: 8px 10px;
  margin-bottom: 6px;
  border: 1px solid var(--border-subtle, #eef2f7);
  border-radius: 6px;
}
.template-item:hover { background: var(--surface-sunken, #f5f7fb); border-color: var(--border-default, #e2e8f0); }
.template-item__name { font-weight: 600; }
.template-item__count { margin-left: 8px; }
.template-item__desc {
  padding-left: 24px;
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-3, #64748b);
}
.template-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 16px;
}
.section-intro__title {
  font-weight: 600;
}
.section-intro__body {
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.7;
}

/* ── 「能做什么」里的三块内容卡片 ───────────────── */
.group-card {
  margin-bottom: 12px;
}
.group-card__title {
  font-weight: 600;
}
.group-card__subtitle {
  margin-left: 8px;
  font-size: 12px;
  font-weight: 400;
  color: var(--text-3, #64748b);
}

.form-hint {
  display: block;
  margin-top: 4px;
  font-size: 12px;
  color: var(--text-3, #64748b);
}

/* ── 概要：只读总览 ───────────────────────────────── */
.overview-desc {
  margin-bottom: 12px;
}
.overview-cards {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(160px, 1fr));
  gap: 12px;
  margin-bottom: 12px;
}
.overview-card {
  padding: 12px;
  border: 1px solid var(--border-subtle, #eef2f7);
  border-radius: 8px;
  background: var(--surface-sunken, #f5f7fb);
}
.overview-card__value {
  font-size: 20px;
  font-weight: 600;
  color: var(--text-1, #0f172a);
  line-height: 1.3;
}
.overview-card__label {
  margin-top: 2px;
  font-size: 13px;
  color: #606266;
}
.overview-card__hint {
  margin-top: 2px;
  font-size: 12px;
  color: #a0a4ab;
}
.overview-block {
  margin-bottom: 12px;
}
.overview-block__hint {
  margin-top: 8px;
  font-size: 12px;
  color: var(--text-3, #64748b);
}
.overview-domain-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.overview-domain {
  display: flex;
  align-items: center;
  gap: 10px;
}
.overview-domain__label {
  width: 96px;
  flex-shrink: 0;
  font-size: 13px;
  color: var(--text-1, #0f172a);
}
.overview-domain__bar {
  flex: 1;
  min-width: 0;
  margin: 0;
}
.overview-domain__count {
  width: 60px;
  flex-shrink: 0;
  text-align: right;
  font-size: 12px;
  color: var(--text-3, #64748b);
}
.overview-inline-hint {
  margin-left: 8px;
  font-size: 12px;
  color: var(--text-3, #64748b);
}

/* ═══ 功能权限矩阵（对标 ql361「角色权限设置」面板） ═══ */
.perm-matrix {
  display: flex;
  gap: 12px;
  min-height: 420px;
}
.perm-matrix__side {
  width: 190px;
  flex-shrink: 0;
  border: 1px solid var(--border-subtle, #eef2f7);
  border-radius: 4px;
  padding: 8px;
  display: flex;
  flex-direction: column;
  max-height: 460px;
}
.perm-matrix__side-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--text-1, #0f172a);
  margin-bottom: 8px;
}
.perm-matrix__domains {
  list-style: none;
  margin: 0;
  padding: 0;
  overflow-y: auto;
  flex: 1;
}
/* 左树两级：业务域（可展开）→ 模块（可选中） */
.perm-matrix__domain {
  display: block;
  cursor: default;
}
.perm-matrix__domain-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 6px 8px;
  font-size: 13px;
  font-weight: 600;
  color: var(--text-1, #0f172a);
  border-radius: 4px;
  cursor: pointer;
}
.perm-matrix__domain-head:hover {
  background: var(--surface-sunken, #f5f7fb);
}
.perm-matrix__modules {
  list-style: none;
  margin: 0;
  padding: 0 0 0 10px;
}
.perm-matrix__modules li {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 5px 8px;
  font-size: 13px;
  color: var(--text-1, #0f172a);
  border-radius: 4px;
  cursor: pointer;
}
.perm-matrix__modules li:hover {
  background: var(--surface-sunken, #f5f7fb);
}
.perm-matrix__modules li.active {
  background: #e6f4ff;
  color: #1677ff;
  font-weight: 600;
}
.perm-matrix__modules .cnt {
  font-size: 12px;
  color: var(--text-3, #64748b);
}
.perm-matrix__domain-count {
  font-size: 12px;
  color: var(--text-3, #64748b);
}
.perm-matrix__domain-empty {
  justify-content: center;
  color: var(--text-3, #64748b);
  cursor: default;
}
.perm-matrix__main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}
.perm-matrix__toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}
.perm-matrix__summary {
  font-size: 13px;
  color: #606266;
}
.perm-matrix__summary b {
  color: #1677ff;
  padding: 0 2px;
}
.perm-matrix__table-wrap {
  flex: 1;
  overflow: auto;
  border: 1px solid var(--border-subtle, #eef2f7);
  border-radius: 4px;
  max-height: 420px;
}
.perm-matrix__table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}
.perm-matrix__table th,
.perm-matrix__table td {
  border-bottom: 1px solid var(--border-subtle, #eef2f7);
  border-right: 1px solid var(--border-subtle, #eef2f7);
  padding: 6px 8px;
  text-align: center;
  color: var(--text-1, #0f172a);
}
.perm-matrix__table thead th {
  position: sticky;
  top: 0;
  background: var(--surface-sunken, #f5f7fb);
  font-weight: 600;
  z-index: 1;
}
.perm-matrix__table .col-no {
  width: 52px;
}
.perm-matrix__table .col-module {
  width: 110px;
}
.perm-matrix__table .col-rowcheck {
  width: 44px;
}
.perm-matrix__table .col-menu {
  width: 168px;
  text-align: left;
}
.col-menu__name {
  margin-left: 4px;
  color: var(--text-2, #475569);
  display: inline-block;
  max-width: 132px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: middle;
}
.perm-matrix__table .col-feature {
  text-align: left;
  min-width: 130px;
}
.perm-matrix__table .col-action {
  width: 62px;
}
.perm-matrix__none {
  color: #d9d9d9;
}
.perm-matrix__cell {
  display: inline-flex;
  align-items: center;
  gap: 2px;
}
.perm-matrix__cnt {
  font-size: 11px;
  color: var(--text-3, #64748b);
  line-height: 1;
}
/* ── 未生效权限码标注 ───────────────────────────────────────────
   只做视觉降级、不禁用勾选：这些权限码可能是尚未接线的新功能，
   禁用会让管理员无法预配置（判定口径见 isIneffective 注释）。 */
.perm-matrix__cell--stale {
  opacity: 0.5;
}
.perm-matrix__stale-tag {
  margin-left: 6px;
  padding: 0 4px;
  font-size: 11px;
  line-height: 18px;
  color: var(--text-3, #64748b);
  background: var(--surface-sunken, #f5f7fb);
  border-color: var(--border-default, #e2e8f0);
  cursor: help;
}
.perm-matrix__table .col-feature--stale {
  color: var(--text-3, #64748b);
}
.perm-matrix__stale-hint {
  margin-left: 12px;
  font-size: 12px;
  color: #d48806;
  cursor: help;
}
.perm-matrix__empty {
  color: var(--text-3, #64748b);
  padding: 32px 0;
}
</style>
