<template>
  <div class="settings-page">
    <van-nav-bar
      title="系统设置"
      left-arrow
      @click-left="goBack"
    />

    <van-cell-group inset title="显示设置">
      <van-cell title="语言" is-link :value="languageLabel" @click="showLanguagePicker = true" />
      <van-cell title="主题" is-link :value="themeLabel" @click="showThemePicker = true" />
    </van-cell-group>

    <van-cell-group inset title="安全设置">
      <van-cell title="修改密码" is-link @click="changePassword" />
    </van-cell-group>

    <van-cell-group inset title="数据设置">
      <van-cell title="清除缓存" is-link @click="clearCache" />
      <van-cell title="清除数据" is-link @click="clearData" />
    </van-cell-group>

    <van-cell-group inset title="其他设置">
      <van-cell title="检查更新" is-link @click="checkUpdate" />
      <van-cell title="关于我们" is-link @click="goAbout" />
      <van-cell title="隐私政策" is-link @click="goPrivacy" />
      <van-cell title="用户协议" is-link @click="goAgreement" />
    </van-cell-group>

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
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { showConfirmDialog, showSuccessToast, showToast } from 'vant'
import { api, unwrap } from '@/api'

const router = useRouter()

const showLanguagePicker = ref(false)
const showThemePicker = ref(false)
const saving = ref(false)

/**
 * 只保留后端确有能力的设置项。
 * ProfileController#getDefaultPreferences 仅提供 language / theme / layoutMode / primaryColor /
 * tagsView / fixedHeader / sidebarLogo —— 其中移动端有意义的是 language、theme。
 * 推送/审批/订单/系统通知、声音/震动、手势密码、自动锁定、字号、离线模式、数据同步
 * 后端均无端点，已整体移除，避免"开关能点、其实没保存"的假设置。
 */
const language = ref('zh-CN')
const theme = ref('light')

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

const labelOf = (options: { text: string; value: string }[], value: string) =>
  options.find((o) => o.value === value)?.text || value

const languageLabel = computed(() => labelOf(languageOptions, language.value))
const themeLabel = computed(() => labelOf(themeOptions, theme.value))

const loadPreferences = async () => {
  try {
    const data: any = unwrap(await api.user.getPreferences())
    if (data && typeof data === 'object') {
      if (data.language) language.value = String(data.language)
      if (data.theme) theme.value = String(data.theme)
    }
  } catch (e) {
    console.warn('[设置] 偏好加载失败', e)
    showToast('偏好设置加载失败')
  }
}

onMounted(loadPreferences)

/** 先落库再改界面：失败时保持原值并明确提示，绝不假保存 */
const savePreference = async (patch: { language?: string; theme?: string }) => {
  if (saving.value) return
  saving.value = true
  try {
    await api.user.updatePreferences(patch)
    if (patch.language) language.value = patch.language
    if (patch.theme) theme.value = patch.theme
    showSuccessToast('已保存')
  } catch (e) {
    console.warn('[设置] 偏好保存失败', e)
    showToast('保存失败，请稍后重试')
  } finally {
    saving.value = false
  }
}

const goBack = () => router.back()

const changePassword = () => {
  router.push('/profile/change-password')
}

const clearCache = async () => {
  try {
    await showConfirmDialog({
      title: '清除缓存',
      message: '确定要清除缓存吗？'
    })
    localStorage.removeItem('cache_data')
    showSuccessToast('缓存已清除')
  } catch {
    // 用户取消
  }
}

const clearData = async () => {
  try {
    await showConfirmDialog({
      title: '清除数据',
      message: '确定要清除所有本地数据吗？此操作不可恢复，将需要重新登录！'
    })
    localStorage.clear()
    showSuccessToast('数据已清除')
    router.replace('/login')
  } catch {
    // 用户取消
  }
}

const checkUpdate = () => {
  showToast('手机端随管理端统一更新，无需单独升级')
}

const goAbout = () => {
  router.push('/about')
}

const goPrivacy = () => {
  router.push('/privacy')
}

const goAgreement = () => {
  router.push('/agreement')
}

const onLanguageConfirm = ({ selectedOptions }: any) => {
  showLanguagePicker.value = false
  const value = selectedOptions?.[0]?.value
  if (!value || value === language.value) return
  savePreference({ language: String(value) })
}

const onThemeConfirm = ({ selectedOptions }: any) => {
  showThemePicker.value = false
  const value = selectedOptions?.[0]?.value
  if (!value || value === theme.value) return
  savePreference({ theme: String(value) })
}
</script>

<style scoped lang="scss">
.settings-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
}
</style>
