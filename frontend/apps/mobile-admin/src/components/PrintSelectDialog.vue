<template>
  <van-popup
    v-model:show="visible"
    position="bottom"
    round
    :style="{ maxHeight: '82%' }"
    closeable
  >
    <div class="print-dialog">
      <h3 class="title">选择打印模板</h3>

      <van-loading v-if="loading" class="loading" vertical>加载模板与打印链…</van-loading>

      <template v-else>
        <div class="section-title">打印模板</div>
        <van-radio-group v-model="templateId">
          <van-cell-group inset>
            <van-cell
              v-for="tpl in templates"
              :key="tpl.templateId"
              :title="tpl.templateName"
              :label="`${tpl.paperSize || 'A4'}${tpl.isDefault ? ' · 默认' : ''}`"
              clickable
              @click="templateId = tpl.templateId"
            >
              <template #right-icon>
                <van-radio :name="tpl.templateId" />
              </template>
            </van-cell>
          </van-cell-group>
        </van-radio-group>
        <van-empty v-if="!templates.length" image-size="56" description="该单据没有已发布模板" />

        <div class="section-title">打印目标（打印链）</div>
        <van-radio-group v-model="chainId">
          <van-cell-group inset>
            <van-cell
              v-for="c in chains"
              :key="c.chainId"
              :title="c.chainName || `打印链 ${c.chainId}`"
              :label="chainLabel(c)"
              clickable
              @click="chainId = c.chainId"
            >
              <template #right-icon>
                <van-radio :name="c.chainId" />
              </template>
            </van-cell>
          </van-cell-group>
        </van-radio-group>
        <van-empty v-if="!chains.length" image-size="56" description="该页面尚未配置启用的打印链（需在 PC 端「打印管理 → 打印链路」配置）" />

        <div class="section-title">份数</div>
        <div class="copies">
          <van-stepper v-model="copies" :min="1" :max="99" integer />
        </div>

        <div class="actions">
          <van-button
            block
            round
            type="primary"
            :loading="rendering"
            :disabled="!templateId"
            @click="openPreview"
          >
            预览
          </van-button>
          <p v-if="!chainId" class="actions-hint">
            没有可用打印链时可以预览，但不能发送到打印客户端
          </p>
        </div>
      </template>
    </div>
  </van-popup>

  <!-- 先预览，再打印：预览用 iframe(srcdoc)，渲染结果是完整 HTML 文档 -->
  <van-popup
    v-model:show="previewVisible"
    position="fullscreen"
    class="preview-popup"
  >
    <div class="preview-head">
      <span>打印预览</span>
      <van-icon name="cross" role="button" tabindex="0" aria-label="关闭打印预览"
        @click="previewVisible = false" @keyup.enter="previewVisible = false" />
    </div>
    <van-loading v-if="rendering" class="preview-loading" vertical>正在生成预览…</van-loading>
    <iframe
      v-else
      class="preview-frame"
      :srcdoc="previewHtml"
      title="打印预览"
    />
    <div class="preview-actions">
      <van-button block round @click="previewVisible = false">返回</van-button>
      <van-button
        block
        round
        type="primary"
        :loading="submitting"
        :disabled="!chainId"
        @click="printNow"
      >
        打印（{{ copies }} 份）
      </van-button>
    </div>
  </van-popup>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { showToast, showSuccessToast } from 'vant'
import { api, unwrap } from '@/api'
import { useUserStore } from '@/stores/user'

const props = defineProps<{
  pageCode: string
  documentId: string
  documentNo?: string
}>()

const userStore = useUserStore()

const visible = ref(false)
const loading = ref(false)
const submitting = ref(false)
const templates = ref<any[]>([])
const chains = ref<any[]>([])
const templateId = ref<number | null>(null)
const chainId = ref<number | null>(null)
const copies = ref(1)

// 预览优先：先渲染单据，确认无误后再发送到打印客户端
const previewVisible = ref(false)
const previewHtml = ref('')
const rendering = ref(false)

const chainLabel = (c: any) => {
  const count = Array.isArray(c.items) ? c.items.length : 0
  return `${c.status === 'ENABLED' || c.status === '1' ? '启用' : c.status || ''}${count ? ` · ${count} 个节点` : ''}`
}

async function load() {
  loading.value = true
  templates.value = []
  chains.value = []
  try {
    const tplRes: any = await api.print.getDocumentTemplates(props.pageCode)
    const tplData = unwrap(tplRes) || {}
    templates.value = Array.isArray(tplData.templates) ? tplData.templates : []
    templateId.value = tplData.defaultTemplateId || templates.value[0]?.templateId || null

    const chainRes: any = await api.print.getChains({ page: 1, size: 50, pageCode: props.pageCode })
    const page = unwrap(chainRes) || {}
    const records = Array.isArray(page.records) ? page.records : Array.isArray(page) ? page : []
    chains.value = records.filter((c: any) => c.status === 'ENABLED' || c.status === '1')
    chainId.value = chains.value[0]?.chainId || null
  } catch (e: any) {
    showToast(e?.response?.data?.message || '打印配置加载失败')
  } finally {
    loading.value = false
  }
}

function open() {
  visible.value = true
  void load()
}

/** 第一步：按所选模板渲染单据，弹出全屏预览。 */
async function openPreview() {
  if (!templateId.value) {
    showToast('请选择打印模板')
    return
  }
  rendering.value = true
  previewHtml.value = ''
  try {
    const res: any = await api.print.renderDocument(props.pageCode, props.documentId, templateId.value)
    const data = unwrap(res) || {}
    previewHtml.value = data.html || ''
    if (!previewHtml.value) {
      showToast('预览内容为空，请检查模板与单据数据')
      return
    }
    previewVisible.value = true
  } catch (e: any) {
    showToast(e?.response?.data?.message || '预览生成失败')
  } finally {
    rendering.value = false
  }
}

/** 第二步：确认预览后再发送到打印客户端。 */
async function printNow() {
  const ok = await submit()
  if (ok) {
    previewVisible.value = false
  }
}

async function submit(): Promise<boolean> {
  if (!templateId.value || !chainId.value) {
    showToast('请选择打印模板和打印目标')
    return false
  }
  const userId = String(userStore.user?.id || '')
  const tenantId = String(userStore.tenantId || '')
  if (!userId || !tenantId) {
    showToast('登录信息未就绪，请重新登录后再试')
    return false
  }
  submitting.value = true
  try {
    let chain: any = chains.value.find(c => Number(c.chainId) === Number(chainId.value))
    // 列表可能不带节点明细：按需取详情，算出连续步骤区间
    if (!Array.isArray(chain?.items) || !chain.items.length) {
      const detail: any = await api.print.getChain(String(chainId.value))
      chain = unwrap(detail) || chain
    }
    const items = Array.isArray(chain?.items) ? chain.items : []
    const steps = items.map((it: any) => Number(it.stepOrder)).filter((n: number) => Number.isFinite(n))
    const startStep = steps.length ? Math.min(...steps) : 0
    const endStep = steps.length ? Math.max(...steps) : 0

    const res: any = await api.print.executeChain({
      chainId: Number(chainId.value),
      dataJson: {},
      pageCode: props.pageCode,
      documentType: props.pageCode,
      documentId: props.documentId,
      documentNo: props.documentNo,
      startStep,
      endStep,
      copies: copies.value,
    }, userId, tenantId)
    const tasks = unwrap(res)
    const count = Array.isArray(tasks) ? tasks.length : 0
    showSuccessToast(count ? `已分发 ${count} 个打印任务` : '已发送到打印客户端')
    visible.value = false
    return true
  } catch (e: any) {
    showToast(e?.response?.data?.message || e?.message || '打印提交失败')
    return false
  } finally {
    submitting.value = false
  }
}

defineExpose({ open })
</script>

<style scoped lang="scss">
.print-dialog {
  padding: 20px 16px calc(20px + env(safe-area-inset-bottom, 0px));
  overflow-y: auto;
  max-height: 78vh;

  .title {
    margin: 0 0 12px;
    font-size: 17px;
    text-align: center;
    color: var(--text-1);
  }

  .loading {
    padding: 40px 0;
  }

  .section-title {
    margin: 16px 8px 8px;
    font-size: 13px;
    color: var(--text-3);
  }

  .copies {
    padding: 0 16px;
  }

  .actions {
    padding: 24px 8px 0;
  }

  .actions-hint {
    margin: 8px 0 0;
    font-size: 12px;
    color: var(--text-3);
    text-align: center;
  }
}

.preview-popup {
  display: flex;
  flex-direction: column;
  height: 100vh;
  /* 100dvh 跟随真实视口，避免全屏预览被地址栏/工具栏裁切 */
  height: 100dvh;
  background: var(--surface-sunken);

  .preview-head {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: 12px 16px;
    background: var(--surface);
    border-bottom: 1px solid #eef0f3;
    font-size: 15px;
    font-weight: 600;
  }

  .preview-loading {
    flex: 1;
    display: flex;
    align-items: center;
    justify-content: center;
  }

  .preview-frame {
    flex: 1;
    width: 100%;
    border: 0;
    background: var(--surface);
  }

  .preview-actions {
    display: flex;
    gap: 10px;
    padding: 10px 12px calc(10px + env(safe-area-inset-bottom, 0px));
    background: var(--surface);
    border-top: 1px solid #eef0f3;
  }
}
</style>
