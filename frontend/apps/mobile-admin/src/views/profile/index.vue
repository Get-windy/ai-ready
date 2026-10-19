<template>
  <div class="profile-page">
    <van-nav-bar title="个人中心" />

    <div class="profile-header">
      <van-image
        round
        width="80"
        height="80"
        :src="userInfo.avatar || defaultAvatar"
      />
      <div class="user-name">{{ userInfo.name }}</div>
      <div class="user-role">{{ userInfo.roleName }}</div>
      <div class="user-department">{{ userInfo.department }}</div>
    </div>

    <van-cell-group inset title="个人信息">
      <van-cell title="用户名" :value="userInfo.username" />
      <van-cell title="姓名" :value="userInfo.name" />
      <van-cell title="手机号" :value="userInfo.phone" />
      <van-cell title="邮箱" :value="userInfo.email" />
      <van-cell title="部门" :value="userInfo.department" />
      <van-cell title="角色" :value="userInfo.roleName" />
    </van-cell-group>

    <van-cell-group inset title="常用功能">
      <van-cell title="修改密码" is-link @click="changePassword" />
      <van-cell title="我的审批" is-link :value="pendingCount > 0 ? String(pendingCount) : ''" @click="goMyApproval" />
      <van-cell title="我的订单" is-link @click="goMyOrder" />
      <van-cell title="我的客户" is-link @click="goMyCustomer" />
    </van-cell-group>

    <van-cell-group inset title="系统设置">
      <van-cell title="语言设置" is-link :value="language" @click="showLanguagePicker = true" />
      <van-cell title="主题设置" is-link :value="theme" @click="showThemePicker = true" />
      <van-cell title="清除缓存" is-link @click="clearCache" />
    </van-cell-group>

    <van-cell-group inset title="其他">
      <van-cell title="关于我们" is-link @click="goAbout" />
    </van-cell-group>

    <div class="logout-btn">
      <van-button block type="danger" plain @click="handleLogout">退出登录</van-button>
    </div>

    <van-popup v-model:show="showLanguagePicker" position="bottom" round>
      <van-picker
        title="选择语言"
        :columns="languageOptions"
        @confirm="onLanguageConfirm"
        @cancel="showLanguagePicker = false"
      />
    </van-popup>

    <van-popup v-model:show="showThemePicker" position="bottom" round>
      <van-picker
        title="选择主题"
        :columns="themeOptions"
        @confirm="onThemeConfirm"
        @cancel="showThemePicker = false"
      />
    </van-popup>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { showConfirmDialog, showSuccessToast } from 'vant'
import { api, unwrap } from '@/api'

const router = useRouter()

const defaultAvatar = 'https://fastly.jsdelivr.net/npm/@vant/assets/cat.jpeg'
const pendingCount = ref(0)
const language = ref('简体中文')
const theme = ref('浅色模式')
const showLanguagePicker = ref(false)
const showThemePicker = ref(false)

const languageOptions = [
  { text: '简体中文', value: 'zh-CN' },
  { text: '繁体中文', value: 'zh-TW' },
  { text: 'English', value: 'en-US' }
]

const themeOptions = [
  { text: '浅色模式', value: 'light' },
  { text: '深色模式', value: 'dark' },
  { text: '跟随系统', value: 'auto' }
]

/**
 * 2026-10-02 T5 接线：本页原先 `userInfo` 是**写死的假资料**（张三/销售部/销售经理 +
 * 四个假工作统计），且读的是 `userStore.userInfo` —— 这个属性**根本不存在**
 * （store 暴露的是 `user`），所以连"覆盖假数据"那一步都没生效。
 *
 * 现改读真实端点 `GET /api/profile`（ProfileController:33），并删除三处**无后端能力**的内容：
 *   · 「工作统计」四个数 —— `GET /api/user-statistics` 一类端点不存在（api/index.ts 已标 notImplemented）；
 *   · 头像上传 —— `POST /api/profile/avatar` 只是拼了个 URL 字符串返回，**文件并不落盘**
 *     （后端注释自认"简单实现，生产应使用 OSS/MinIO"），接上等于显示一个必然 404 的头像；
 *   · 「消息通知 / 通知设置 / 帮助中心 / 意见反馈」—— 对应页面与路由都已移除（T5/D6）。
 * 「我的审批」的角标改用真实待办数（WorkflowController:358 `/workflow/pending/count`）。
 */
const userInfo = ref({
  id: '',
  name: '',
  username: '',
  phone: '',
  email: '',
  department: '',
  roleName: '',
  avatar: ''
})

const dash = (v: any) => (v === null || v === undefined || v === '' ? '—' : String(v))

const loadUserInfo = async () => {
  try {
    const p: any = unwrap(await api.user.getInfo())
    if (!p) return
    const roles: string[] = Array.isArray(p.roleNames) ? p.roleNames : []
    userInfo.value = {
      id: String(p.id ?? ''),
      name: dash(p.nickname),
      username: dash(p.username),
      phone: dash(p.phone),
      email: dash(p.email),
      department: p.deptName ? String(p.deptName) : '—',
      roleName: roles.length ? roles.join(' / ') : '—',
      avatar: p.avatar || ''
    }
  } catch (e) {
    console.warn('[移动端个人中心] 资料加载失败', e)
  }

  // 待办角标独立 try/catch：拿不到不该影响资料展示
  try {
    const c: any = unwrap(await api.approval.getPendingCount())
    pendingCount.value = Number(c?.count ?? c ?? 0) || 0
  } catch (e) {
    console.warn('[移动端个人中心] 待办数加载失败', e)
    pendingCount.value = 0
  }
}

onMounted(loadUserInfo)

const changePassword = () => {
  router.push('/profile/change-password')
}

const goMyApproval = () => {
  router.push('/approval?tab=mine')
}

const goMyOrder = () => {
  router.push('/order')
}

const goMyCustomer = () => {
  router.push('/customer')
}

const clearCache = async () => {
  try {
    await showConfirmDialog({
      title: '清除缓存',
      message: '确定要清除缓存吗？'
    })
    localStorage.clear()
    showSuccessToast('缓存已清除')
  } catch {
    // 用户取消
  }
}

const goAbout = () => {
  router.push('/about')
}

const handleLogout = async () => {
  try {
    await showConfirmDialog({
      title: '退出登录',
      message: '确定要退出登录吗？'
    })
    localStorage.removeItem('token')
    router.replace('/login')
  } catch {
    // 用户取消
  }
}

const onLanguageConfirm = ({ selectedOptions }: any) => {
  language.value = selectedOptions[0].text
  showLanguagePicker.value = false
}

const onThemeConfirm = ({ selectedOptions }: any) => {
  theme.value = selectedOptions[0].text
  showThemePicker.value = false
}
</script>

<style scoped lang="scss">
.profile-page {
  min-height: 100vh;
  background: var(--surface-sunken, #f5f7fb);
}

.profile-header {
  padding: 32px 16px;
  background: linear-gradient(135deg, var(--brand-500, #2f6bff) 0%, var(--brand-600, #1f55e0) 100%);
  text-align: center;
  color: #fff;

  .user-name {
    font-size: 20px;
    font-weight: 500;
    margin-top: 12px;
  }

  .user-role {
    font-size: 14px;
    opacity: 0.8;
    margin-top: 4px;
  }

  .user-department {
    font-size: 12px;
    opacity: 0.6;
    margin-top: 4px;
  }
}

.stat-value {
  font-size: 16px;
  font-weight: 600;
  color: var(--text-1, #0f172a);
}

.stat-label {
  font-size: 12px;
  color: var(--text-3, #64748b);
  margin-top: 4px;
}

.logout-btn {
  padding: 16px;
  margin-top: 16px;
}
</style>