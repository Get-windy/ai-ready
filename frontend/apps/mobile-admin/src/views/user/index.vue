<template>
  <div class="user-page">
    <van-nav-bar title="用户管理">
      <template #right>
        <span v-if="canCreate" class="nav-action" @click="openCreateForm">新增</span>
      </template>
    </van-nav-bar>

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
          <van-cell
            v-for="user in userList"
            :key="user.id"
            :clickable="canAnyWrite"
            @click="openActions(user)"
          >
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
                <div v-if="user.email" class="info-row">
                  <van-icon name="envelop-o" />
                  <span>{{ user.email }}</span>
                </div>
              </div>
            </template>
            <template #value>
              <div class="user-role">{{ user.lastLoginTime }}</div>
            </template>
            <template v-if="canAnyWrite" #right-icon>
              <van-icon name="ellipsis" class="more-icon" />
            </template>
          </van-cell>
        </van-cell-group>
      </van-list>
    </van-pull-refresh>

    <!-- 行操作：编辑 / 启用停用 / 重置密码，按权限逐项出现 -->
    <van-action-sheet
      v-model:show="actionSheetVisible"
      :actions="actionItems"
      cancel-text="取消"
      close-on-click-action
      @select="onActionSelect"
    />

    <!-- 新增 / 编辑用户 -->
    <van-popup v-model:show="formVisible" position="bottom" round :style="{ maxHeight: '88%' }">
      <div class="form-panel">
        <div class="form-header">{{ formMode === 'create' ? '新增用户' : '编辑用户' }}</div>
        <van-form @submit="submitForm">
          <van-cell-group inset>
            <van-field
              v-model="form.username"
              label="用户名"
              :required="formMode === 'create'"
              :readonly="formMode === 'edit'"
              :placeholder="formMode === 'edit' ? '用户名创建后不可修改' : '3-50 个字符'"
            />
            <van-field v-model="form.nickname" label="昵称" placeholder="选填" />
            <van-field v-model="form.phone" type="tel" label="手机号" placeholder="选填" />
            <van-field v-model="form.email" type="email" label="邮箱" placeholder="选填" />
            <van-field
              v-if="formMode === 'create'"
              v-model="form.password"
              type="password"
              label="初始密码"
              required
              placeholder="至少 8 位，含大写/小写/数字/特殊字符中 3 类"
            />
            <van-field label="状态">
              <template #input>
                <van-radio-group v-model="form.status" direction="horizontal" :disabled="formMode === 'edit' && !canUpdateStatus">
                  <van-radio :name="1">正常</van-radio>
                  <van-radio :name="0">停用</van-radio>
                </van-radio-group>
              </template>
            </van-field>
          </van-cell-group>
          <div class="form-actions">
            <van-button block round type="primary" native-type="submit" :loading="saving" :disabled="saving">
              {{ formMode === 'create' ? '创建' : '保存' }}
            </van-button>
          </div>
        </van-form>
      </div>
    </van-popup>

    <!-- 重置密码：输入新密码 + 二次确认 -->
    <van-popup v-model:show="resetVisible" position="bottom" round>
      <div class="form-panel">
        <div class="form-header">重置密码</div>
        <p v-if="resetTarget" class="form-hint">用户：{{ resetTarget.name }}（{{ resetTarget.username }}）</p>
        <van-form @submit="submitReset">
          <van-cell-group inset>
            <van-field
              v-model="resetForm.newPassword"
              type="password"
              label="新密码"
              required
              placeholder="至少 8 位，含大写/小写/数字/特殊字符中 3 类"
            />
            <van-field
              v-model="resetForm.confirmPassword"
              type="password"
              label="确认密码"
              required
              placeholder="再次输入新密码"
            />
          </van-cell-group>
          <div class="form-actions">
            <van-button block round type="danger" native-type="submit" :loading="resetting" :disabled="resetting">
              重置密码
            </van-button>
          </div>
        </van-form>
      </div>
    </van-popup>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted } from 'vue'
import { showToast, showSuccessToast, showConfirmDialog, showLoadingToast } from 'vant'
import { api, unwrap } from '@/api'
import { useUserStore } from '@/stores/user'

const defaultAvatar = 'https://fastly.jsdelivr.net/npm/@vant/assets/cat.jpeg'
const searchText = ref('')
const refreshing = ref(false)
const loading = ref(false)
const finished = ref(false)
const pageNum = ref(1)

/**
 * 2026-10-02 T5 接线：本页原先 `loadData()` 是**五条写死的假员工**
 * （张三/李四/王五…），筛选下拉也是自造的。现改读真实端点
 * `GET /api/user/page`（SysUserController:202）。
 *
 * 两处下拉**删除**而不是保留，原因是后端给不出对应事实：
 *   · 「角色」—— `/user/page` 返回的是 `SysUser` 实体，**不含角色名**（角色在
 *     `sys_user_role` 关联表里，列表接口不 join）⇒ 按角色筛选无从谈起；
 *   · 「部门」—— 返回 `deptId`（本租户用户该列为 null），没有部门名，也没有可用的
 *     移动端部门接口 ⇒ 保留了也是"选了必然查空"的静默筛选错。
 * 状态口径与服务层一致：**1=正常/启用 0=停用**（见 SysUserServiceImpl#updateUserStatus）。
 */
const filter = reactive({ status: -1 })

const statusOptions = [
  { text: '全部', value: -1 },
  { text: '正常', value: 1 },
  { text: '停用', value: 0 }
]

const userList = ref<any[]>([])

const dash = (v: any) => (v === null || v === undefined || v === '' ? '—' : String(v))

/**
 * 权限码与后端注解逐条对齐（SysUserController）：
 *   POST   /api/user                    → tenant-admin:user:create
 *   PUT    /api/user/{id}               → tenant-admin:user:update
 *   PUT    /api/user/{id}/status        → tenant-admin:user:update-status
 *   PUT    /api/user/{id}/password/reset→ tenant-admin:user:reset-password
 */
const PERM = {
  create: 'tenant-admin:user:create',
  update: 'tenant-admin:user:update',
  updateStatus: 'tenant-admin:user:update-status',
  resetPassword: 'tenant-admin:user:reset-password'
} as const

const userStore = useUserStore()

/**
 * 移动端 user store 的 `fetchUserInfo()` 只映射了角色名，`permissions` 恒为空数组
 * （见 stores/user.ts:135），因此单靠 `hasPermission` 会让所有写按钮永久隐藏。
 * 这里补拉一次真实权限码（PermissionController:36 `GET /api/user-permission/current/permissions`），
 * 并回填到 store，之后判断仍以 `userStore.hasPermission` 为准。
 */
const permissionCodes = ref<string[]>([])

const loadPermissions = async () => {
  try {
    const res: any = await api.user.getPermissions()
    const list = unwrap(res)
    const codes = Array.isArray(list) ? list.map((c: any) => String(c)) : []
    permissionCodes.value = codes
    if (userStore.user) userStore.user.permissions = codes
  } catch {
    // 拉不到权限就保持隐藏写操作（后端仍有 403 兜底），不猜测放行
    permissionCodes.value = []
  }
}

const can = (code: string) => {
  return (
    userStore.hasPermission(code) ||
    permissionCodes.value.includes(code) ||
    permissionCodes.value.includes('*') ||
    !!userStore.user?.permissions?.includes('*')
  )
}

const canCreate = computed(() => can(PERM.create))
const canUpdate = computed(() => can(PERM.update))
const canUpdateStatus = computed(() => can(PERM.updateStatus))
const canResetPassword = computed(() => can(PERM.resetPassword))
const canAnyWrite = computed(() => canUpdate.value || canUpdateStatus.value || canResetPassword.value)

/** 后端失败响应装在 `{code, message}` 信封里且 HTTP 状态为 4xx/5xx；这里统一取出真实 message */
const errMessage = (e: any, fallback: string) => e?.response?.data?.message || e?.message || fallback

/** 成功信封 code=200（Result.Success）；非 200 时不能当成功，必须把后端 message 抛出去 */
const ensureSuccess = (res: any, fallback: string) => {
  if (res && typeof res === 'object' && 'code' in res && Number(res.code) !== 200) {
    throw new Error(res.message || fallback)
  }
  return res
}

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
      // 雪花 ID 一律字符串承载，禁止 Number()（超过 2^53 会丢精度）
      id: String(u.id ?? ''),
      name: dash(u.nickname || u.realName || u.username),
      username: dash(u.username),
      rawUsername: String(u.username ?? ''),
      nickname: String(u.nickname ?? ''),
      phone: String(u.phone ?? ''),
      email: String(u.email ?? ''),
      avatar: u.avatar || '',
      status: Number(u.status) === 1 ? 1 : 0,
      statusLabel: Number(u.status) === 1 ? '正常' : '停用',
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

// ==================== 行操作 ====================

const actionSheetVisible = ref(false)
const actionTarget = ref<any>(null)

const actionItems = computed<any[]>(() => {
  const items: any[] = []
  if (canUpdate.value) items.push({ name: '编辑资料', key: 'edit' })
  if (canUpdateStatus.value) {
    items.push({ name: actionTarget.value?.status === 1 ? '停用账号' : '启用账号', key: 'toggle' })
  }
  if (canResetPassword.value) items.push({ name: '重置密码', key: 'reset', color: '#ee0a24' })
  return items
})

const openActions = (user: any) => {
  if (!canAnyWrite.value) return
  actionTarget.value = user
  actionSheetVisible.value = true
}

const onActionSelect = (action: any) => {
  const user = actionTarget.value
  if (!user) return
  if (action?.key === 'edit') openEditForm(user)
  else if (action?.key === 'toggle') void toggleStatus(user)
  else if (action?.key === 'reset') openResetForm(user)
}

// ==================== 新增 / 编辑 ====================

type FormMode = 'create' | 'edit'
const formVisible = ref(false)
const formMode = ref<FormMode>('create')
const editingId = ref('')
const originalStatus = ref(1)
const saving = ref(false)

const form = reactive({
  username: '',
  nickname: '',
  phone: '',
  email: '',
  password: '',
  status: 1 as number
})

const resetFormState = () => {
  form.username = ''
  form.nickname = ''
  form.phone = ''
  form.email = ''
  form.password = ''
  form.status = 1
}

const openCreateForm = () => {
  formMode.value = 'create'
  editingId.value = ''
  originalStatus.value = 1
  resetFormState()
  formVisible.value = true
}

const openEditForm = (user: any) => {
  formMode.value = 'edit'
  editingId.value = String(user.id)
  originalStatus.value = user.status === 1 ? 1 : 0
  form.username = user.rawUsername || ''
  form.nickname = user.nickname || ''
  form.phone = user.phone || ''
  form.email = user.email || ''
  form.password = ''
  form.status = user.status === 1 ? 1 : 0
  formVisible.value = true
}

const validateForm = () => {
  if (formMode.value === 'create') {
    const username = form.username.trim()
    if (username.length < 3 || username.length > 50) {
      showToast('用户名长度需 3-50 个字符')
      return false
    }
    if (!form.password) {
      showToast('请输入初始密码')
      return false
    }
  }
  const email = form.email.trim()
  if (email && !/^\S+@\S+\.\S+$/.test(email)) {
    showToast('邮箱格式不正确')
    return false
  }
  return true
}

const submitForm = async () => {
  if (saving.value || !validateForm()) return
  saving.value = true
  const toast = showLoadingToast({ message: formMode.value === 'create' ? '创建中...' : '保存中...', forbidClick: true, duration: 0 })
  let saved = false
  try {
    if (formMode.value === 'create') {
      ensureSuccess(
        await api.user.create({
          username: form.username.trim(),
          password: form.password,
          nickname: form.nickname.trim() || undefined,
          phone: form.phone.trim() || undefined,
          email: form.email.trim() || undefined,
          status: form.status
        }),
        '新增用户失败'
      )
      showSuccessToast('用户已创建')
    } else {
      // UserUpdateRequest 只接受 nickname/email/phone 等资料字段，**不含 status**；
      // 状态变化必须单独走 PUT /{id}/status，否则界面显示改了、库里头没改。
      ensureSuccess(
        await api.user.update(editingId.value, {
          nickname: form.nickname.trim() || undefined,
          phone: form.phone.trim() || undefined,
          email: form.email.trim() || undefined
        }),
        '保存用户失败'
      )
      saved = true
      if (canUpdateStatus.value && originalStatus.value !== form.status) {
        ensureSuccess(await api.user.updateStatus(editingId.value, form.status), '状态更新失败')
      }
      showSuccessToast('已保存')
    }
    formVisible.value = false
    await loadData(true)
  } catch (e: any) {
    // 资料已保存但状态失败时，也要刷新列表，避免界面停留在旧状态
    if (saved) {
      await loadData(true)
      showToast(`资料已保存，状态更新失败：${errMessage(e, '状态更新失败')}`)
    } else {
      showToast(errMessage(e, formMode.value === 'create' ? '新增用户失败' : '保存用户失败'))
    }
  } finally {
    toast.close()
    saving.value = false
  }
}

// ==================== 启用 / 停用 ====================

const toggleStatus = async (user: any) => {
  if (!canUpdateStatus.value) return
  const next = user.status === 1 ? 0 : 1
  try {
    await showConfirmDialog({
      title: next === 1 ? '启用账号' : '停用账号',
      message: next === 1
        ? `确认启用用户「${user.name}」？`
        : `确认停用用户「${user.name}」？停用后该账号将被立即踢下线。`,
      confirmButtonText: '确认'
    })
  } catch {
    return
  }
  const toast = showLoadingToast({ message: '处理中...', forbidClick: true, duration: 0 })
  try {
    ensureSuccess(await api.user.updateStatus(String(user.id), next), '状态更新失败')
    showSuccessToast(next === 1 ? '已启用' : '已停用')
    await loadData(true)
  } catch (e: any) {
    showToast(errMessage(e, '状态更新失败'))
  } finally {
    toast.close()
  }
}

// ==================== 重置密码 ====================

const resetVisible = ref(false)
const resetTarget = ref<any>(null)
const resetting = ref(false)
const resetForm = reactive({ newPassword: '', confirmPassword: '' })

const openResetForm = (user: any) => {
  resetTarget.value = user
  resetForm.newPassword = ''
  resetForm.confirmPassword = ''
  resetVisible.value = true
}

const submitReset = async () => {
  if (resetting.value || !resetTarget.value) return
  const user = resetTarget.value
  if (!resetForm.newPassword) {
    showToast('请输入新密码')
    return
  }
  if (resetForm.newPassword !== resetForm.confirmPassword) {
    showToast('两次输入的密码不一致')
    return
  }
  // 二次确认：重置密码不可逆，且会让该用户旧密码立即失效
  try {
    await showConfirmDialog({
      title: '确认重置密码',
      message: `确认将用户「${user.name}」的密码重置为新密码？该用户需使用新密码重新登录。`,
      confirmButtonText: '确认重置'
    })
  } catch {
    return
  }
  resetting.value = true
  const toast = showLoadingToast({ message: '重置中...', forbidClick: true, duration: 0 })
  try {
    ensureSuccess(await api.user.resetPassword(String(user.id), resetForm.newPassword), '密码重置失败')
    showSuccessToast('密码已重置')
    resetVisible.value = false
    await loadData(true)
  } catch (e: any) {
    showToast(errMessage(e, '密码重置失败'))
  } finally {
    toast.close()
    resetting.value = false
  }
}

onMounted(async () => {
  await loadPermissions()
})
</script>

<style scoped lang="scss">
.user-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
}

.nav-action {
  font-size: 14px;
  color: var(--brand-500, #2f6bff);
}

.more-icon {
  color: var(--text-3, #64748b);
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

.form-panel {
  padding: 16px 0 24px;
}

.form-header {
  padding: 4px 16px 12px;
  font-size: 16px;
  font-weight: 600;
  text-align: center;
}

.form-hint {
  padding: 0 16px 8px;
  margin: 0;
  font-size: 12px;
  color: var(--text-3, #64748b);
}

.form-actions {
  padding: 16px;
}
</style>
