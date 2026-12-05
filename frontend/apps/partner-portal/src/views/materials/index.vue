<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">推广素材</h1>
        <p class="page-subtitle">把专属链接发给目标企业；通过链接注册并审批通过后，客户自动归属到你名下。</p>
      </div>
      <a-button :loading="loading" @click="load">刷新</a-button>
    </div>

    <a-spin :spinning="loading">
      <div class="panel panel-pad">
        <div class="toolbar">
          <a-input v-model:value="newCodeName" placeholder="推广码名称，如「华东区-12月」" style="width: 240px" />
          <a-button type="primary" :disabled="!canCreate" @click="createCode">
            生成新的专属推广码
          </a-button>
          <span v-if="!canCreate" class="muted small">仅伙伴负责人 / 财务可生成</span>
        </div>

        <div v-if="codes.length" class="code-grid">
          <div v-for="item in codes" :key="item.id" class="code-card">
            <div class="code-head">
              <div>
                <div class="code-name">{{ item.name || '专属推广码' }}</div>
                <div class="code-value">{{ item.code }}</div>
              </div>
              <a-tag :color="item.status === 1 ? 'green' : 'default'">
                {{ item.status === 1 ? '有效' : '停用' }}
              </a-tag>
            </div>

            <div class="link-box">
              <span class="link-text">{{ item.url }}</span>
            </div>

            <div class="code-actions">
              <a-button size="small" @click="copy(item.url, '链接')">复制链接</a-button>
              <a-button size="small" @click="copy(item.code, '推广码')">复制推广码</a-button>
            </div>

            <div class="code-foot">
              {{ item.expireTime ? `有效期至 ${formatDateTime(item.expireTime)}` : '长期有效' }}
            </div>
          </div>
        </div>
        <a-empty v-else description="还没有推广码，先生成一个吧" />
      </div>

      <div class="tips panel panel-pad mt-16">
        <div class="tips-title">归属与结算规则</div>
        <ul>
          <li>客户通过专属链接或注册时填写推广码，审批通过即绑定到你名下。</li>
          <li>一个客户只能归属一个推广伙伴；平台可在注册后 30 天内手工调整。</li>
          <li>首年按档位实收 50% 计提，续费每年 10%；计费基数含税/不含税以合同配置为准。</li>
          <li>追加操作员席位、专业服务、AI Token 与平台赠送首版暂不分佣。</li>
          <li>客户退款后佣金自动冲回：未结算的作废，已结算的在下一期结算中抵扣。</li>
          <li>合作终止后不再产生新的续费佣金；存量数据保留审计。</li>
        </ul>
      </div>
    </a-spin>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { message } from 'ant-design-vue'
import dayjs from 'dayjs'
import { partnerApi } from '@/api/partner'
import { useAuthStore } from '@/stores/auth'

defineOptions({ name: 'PartnerMaterials' })

const auth = useAuthStore()
const loading = ref(false)
const codes = ref<any[]>([])
const newCodeName = ref('')

const canCreate = computed(() => ['OWNER', 'FINANCE'].includes(auth.profile?.roleCode || ''))

function formatDateTime(value?: string) {
  return value ? dayjs(value).format('YYYY-MM-DD HH:mm') : '-'
}

async function load() {
  loading.value = true
  try {
    const res: any = await partnerApi.materials()
    codes.value = res?.codes || []
  } finally {
    loading.value = false
  }
}

async function createCode() {
  await partnerApi.createReferralCode(newCodeName.value || undefined)
  message.success('推广码已生成')
  newCodeName.value = ''
  await load()
}

async function copy(text: string, label: string) {
  try {
    await navigator.clipboard.writeText(text)
    message.success(`${label}已复制`)
  } catch {
    const input = document.createElement('textarea')
    input.value = text
    document.body.appendChild(input)
    input.select()
    document.execCommand('copy')
    document.body.removeChild(input)
    message.success(`${label}已复制`)
  }
}

onMounted(load)
</script>

<style scoped>
.small {
  font-size: 12px;
}

.code-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
  margin-top: 18px;
}

.code-card {
  border: 1px solid var(--border);
  border-radius: 14px;
  padding: 18px;
  background: linear-gradient(180deg, #fbfdff 0%, #ffffff 100%);
}

.code-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.code-name {
  font-size: 13px;
  color: var(--text-2);
  font-weight: 600;
}

.code-value {
  font-size: 22px;
  font-weight: 800;
  letter-spacing: 0.04em;
  margin-top: 4px;
  color: var(--brand-600);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

.link-box {
  margin: 14px 0 12px;
  padding: 10px 12px;
  border-radius: 10px;
  background: #f1f5f9;
  border: 1px dashed #cbd5e1;
  overflow: hidden;
}

.link-text {
  font-size: 12px;
  color: var(--text-2);
  word-break: break-all;
}

.code-actions {
  display: flex;
  gap: 10px;
}

.code-foot {
  margin-top: 12px;
  font-size: 11px;
  color: var(--text-3);
}

.tips-title {
  font-size: 14px;
  font-weight: 700;
  margin-bottom: 10px;
}

.tips ul {
  margin: 0;
  padding-left: 18px;
  color: var(--text-2);
  font-size: 12px;
  line-height: 1.9;
}

@media (max-width: 900px) {
  .code-grid {
    grid-template-columns: 1fr;
  }
}
</style>
