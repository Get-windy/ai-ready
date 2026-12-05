import { defineStore } from 'pinia'
import { partnerApi, type PartnerProfile } from '@/api/partner'
import { getPartnerToken, setPartnerToken } from '@/api/request'

function readProfile(): PartnerProfile | null {
  try {
    const raw = localStorage.getItem('partner_profile')
    return raw ? JSON.parse(raw) : null
  } catch {
    return null
  }
}

export const useAuthStore = defineStore('partnerAuth', {
  state: () => ({
    token: getPartnerToken(),
    profile: readProfile() as PartnerProfile | null
  }),
  getters: {
    isLoggedIn: (state) => !!state.token,
    partnerName: (state) => state.profile?.partnerName || '推广伙伴',
    displayName: (state) => state.profile?.displayName || state.profile?.username || ''
  },
  actions: {
    async login(username: string, password: string) {
      const res = await partnerApi.login(username, password)
      this.token = res.token
      this.profile = res.profile
      return res
    },
    async refreshProfile() {
      const profile = await partnerApi.me()
      this.profile = profile
      localStorage.setItem('partner_profile', JSON.stringify(profile))
      return profile
    },
    async logout() {
      try {
        await partnerApi.logout()
      } catch {
        // 忽略登出接口异常，本地状态必须清干净
      }
      this.token = ''
      this.profile = null
      setPartnerToken('')
      localStorage.removeItem('partner_profile')
    }
  }
})
