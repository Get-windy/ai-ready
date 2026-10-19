<template>
  <div class="user-page">
    <van-nav-bar title="用户管理" />

    <van-search
      v-model="searchText"
      placeholder="搜索用户名"
      show-action
      @search="onSearch"
      @cancel="onCancel"
    />

    <van-dropdown-menu>
      <van-dropdown-item v-model="filter.status" :options="statusOptions" title="状态" @change="reload" />
    </van-dropdown-menu>

    <van-pull-refresh v-model="refreshing" @refresh="onRefresh">
      <van-list
        v-model:loading="loading"
        :finished="finished"
        :finished-text="userList.length ? '没有更多了' : ''"
        @load="onLoad"
      >
        <van-empty v-if="!loading && !userList.length" description="没有符合条件的用户" />
        <van-cell-group v-else inset>
          <van-cell v-for="user in userList" :key="user.id">
            <template #icon>
              <van-image
                round
                width="40"
                height="40"
                :src="user.avatar || defaultAvatar"
              />
            </template>
            <template #title>
              <div class="user-title">
                <span class="user-name">{{ user.name }}</span>
                <van-tag :type="getStatusType(user.status)">
                  {{ user.statusLabel }}
                </van-tag>
                <van-tag v-if="user.isTenantAdmin" type="primary">管理员</van-tag>
              </div>
            </template>
            <template #label>
              <div class="user-info">
                <div class="info-row">
                  <van-icon name="user-o" />
                  <span>{{ user.username }}</span>
                </div>
                <div class="info-row">
                  <van-icon name="phone-o" />
                  <span>{{ user.phone }}</span>
                </div>
              </div>
            </template>
            <template #value>
              <div class="user-role">{{ user.lastLoginTime }}</div>
            </template>
          </van-cell>
        </van-cell-group>
      </van-list>
    </van-pull-refresh>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive } from 'vue'
import { api, unwrap } from '@/api'

const defaultAvatar = 'https://fastly.jsdelivr.net/npm/@vant/assets/cat.jpeg'
const searchText = ref('')
const refreshing = ref(false)
const loading = ref(false)
const finished = ref(false)
const pageNum = ref(1)

/**
 * 2026-10-02 T5 接线：本页原先 `loadData()` 是**五条写死的假员工**
 * （张三/李四/王五…），筛选下拉也是自造的。现改读真实端点
 * `GET /api/user/page`（SysUserController:195）。
 *
 * 两处下拉**删除**而不是保留，原因是后端给不出对应事实：
 *   · 「角色」—— `/user/page` 返回的是 `SysUser` 实体，**不含角色名**（角色在
 *     `sys_user_role` 关联表里，列表接口不 join）⇒ 按角色筛选无从谈起；
 *   · 「部门」—— 返回 `deptId`（本租户用户该列为 null），没有部门名，也没有可用的
 *     移动端部门接口 ⇒ 保留了也是"选了必然查空"的静默筛选错。
 * 状态口径与 pc-admin `views/system/user/index.vue` 一致：**1=正常 0=停用**（与 sys_role 相反）。
 */
const filter = reactive({ status: -1 })

const statusOptions = [
  { text: '全部', value: -1 },
  { text: '正常', value: 1 },
  { text: '停用', value: 0 }
]

const userList = ref<any[]>([])

const dash = (v: any) => (v === null || v === undefined || v === '' ? '—' : String(v))

const loadData = async (reset = false) => {
  if (reset) {
    pageNum.value = 1
    finished.value = false
  }
  loading.value = true
  try {
    const res: any = unwrap(await api.user.getList({
      pageNum: pageNum.value,
      pageSize: 20,
      username: searchText.value || undefined,
      status: filter.status >= 0 ? filter.status : undefined
    }))
    const records = res?.records ?? []
    const rows = records.map((u: any) => ({
      id: u.id,
      name: dash(u.nickname || u.realName || u.username),
      username: dash(u.username),
      phone: dash(u.phone),
      avatar: u.avatar || '',
      status: u.status ?? null,
      statusLabel: u.status === 1 ? '正常' : '停用',
      isTenantAdmin: !!u.isTenantAdmin,
      lastLoginTime: u.lastLoginTime ? `最近登录 ${String(u.lastLoginTime).slice(0, 10)}` : ''
    }))
    userList.value = reset ? rows : userList.value.concat(rows)
    const total = Number(res?.total ?? rows.length)
    finished.value = userList.value.length >= total || rows.length === 0
    if (!finished.value) pageNum.value += 1
  } catch (e) {
    console.warn('[移动端用户] 加载失败', e)
    if (reset) userList.value = []
    finished.value = true
  } finally {
    loading.value = false
  }
}

const reload = () => loadData(true)

const onRefresh = async () => {
  await loadData(true)
  refreshing.value = false
}

const onLoad = () => {
  if (finished.value) {
    loading.value = false
    return
  }
  loadData()
}

const onSearch = () => loadData(true)

const onCancel = () => {
  searchText.value = ''
  loadData(true)
}

const getStatusType = (status: number): 'success' | 'default' => (status === 1 ? 'success' : 'default')
</script>

<style scoped lang="scss">
.user-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
}

.user-title {
  display: flex;
  align-items: center;
  gap: 8px;

  .user-name {
    font-size: 15px;
    font-weight: 500;
  }
}

.user-info {
  margin-top: 4px;

  .info-row {
    display: flex;
    align-items: center;
    gap: 4px;
    font-size: 12px;
    color: var(--text-3, #64748b);
    margin-top: 2px;
  }
}

.user-role {
  font-size: 12px;
  color: var(--text-3, #64748b);
}
</style>
