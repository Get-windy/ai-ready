<template>
  <div class="remote-target-select">
    <div class="remote-target-head">
      <span class="option-label">远程打印目标</span>
      <a-button
        type="link"
        size="small"
        :loading="loading"
        @click="loadAll"
      >
        刷新
      </a-button>
    </div>

    <a-spin :spinning="loading">
      <!-- 有已启用打印链：按节点勾选分发 -->
      <template v-if="chains.length">
        <a-select
          v-model:value="selectedChainId"
          size="small"
          style="width: 100%"
          :options="chainOptions"
          placeholder="选择打印链"
          @change="handleChainChange"
        />

        <div
          v-if="chainLoading"
          class="target-loading"
        >
          正在加载链路节点…
        </div>
        <template v-else-if="chainItems.length">
          <div class="target-toolbar">
            <a-checkbox
              :checked="allChainChecked"
              :indeterminate="chainIndeterminate"
              @change="toggleAllChain"
            >
              全选节点
            </a-checkbox>
            <span class="target-count">
              已选 {{ selectedStepOrders.length }} / {{ chainItems.length }} 个节点
            </span>
          </div>

          <div class="target-list">
            <a-checkbox
              v-for="item in chainItems"
              :key="item.itemId"
              class="target-item"
              :checked="selectedStepOrders.includes(item.stepOrder)"
              @change="toggleStep(item, $event)"
            >
              <div class="target-row">
                <span class="target-client">
                  {{ item.clientName || `客户端 #${item.clientId}` }}
                </span>
                <a-tag color="blue">
                  {{ item.printerName || '默认打印机' }}
                </a-tag>
                <a-tag
                  v-if="item.screenshotMode === 'MANUAL_CONFIRM'"
                  color="orange"
                >
                  人工确认截图
                </a-tag>
                <a-tag
                  v-else-if="item.screenshotMode === 'AUTO_CONFIRM'"
                  color="cyan"
                >
                  自动截图
                </a-tag>
                <span class="target-step">第 {{ item.stepOrder }} 步</span>
              </div>
            </a-checkbox>
          </div>

          <div class="target-hint">
            勾选的节点会按连续步骤分批提交；非连续节点会拆成多次请求。
          </div>
        </template>
        <a-empty
          v-else
          :image="simpleImage"
          description="该打印链没有配置节点"
        />
      </template>

      <!-- 没有打印链：列出在线客户端 + 默认打印机，提示先配置链 -->
      <template v-else>
        <a-alert
          type="warning"
          show-icon
          message="本页未配置已启用的打印链"
          description="远程打印按打印链分发到各客户端。可先勾选在线客户端，再到「打印链路」配置后即可一次分发；PC / PDA / 移动端调用的是同一套后端接口。"
        />

        <div
          v-if="onlineClients.length"
          class="target-toolbar target-toolbar--clients"
        >
          <a-checkbox
            :checked="allClientChecked"
            :indeterminate="clientIndeterminate"
            @change="toggleAllClients"
          >
            全选在线客户端
          </a-checkbox>
          <span class="target-count">
            在线 {{ onlineClients.length }} 台，已选 {{ selectedClientIds.length }} 台
          </span>
        </div>

        <div
          v-if="onlineClients.length"
          class="target-list"
        >
          <a-checkbox
            v-for="client in onlineClients"
            :key="client.clientId"
            class="target-item"
            :checked="selectedClientIds.includes(client.clientId)"
            @change="toggleClient(client, $event)"
          >
            <div class="target-row">
              <span class="target-client">{{ client.clientName }}</span>
              <!-- 客户端心跳上报的打印机列表（只读展示）；老客户端没有该字段时回落 defaultPrinter -->
              <a-tag
                color="blue"
                :title="printerNames(client)"
              >
                {{ printerLabel(client) }}
              </a-tag>
              <a-tag color="green">
                在线
              </a-tag>
            </div>
          </a-checkbox>
        </div>
        <a-empty
          v-else
          :image="simpleImage"
          description="没有在线打印客户端"
        />
      </template>
    </a-spin>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, watch, onMounted } from 'vue'
import { Empty } from 'ant-design-vue'
import {
  printingApi,
  type PrintChainVO,
  type ChainItemVO,
  type PrintClientVO,
} from '@/api/printing'

defineOptions({ name: 'RemoteTargetSelect' })

const props = defineProps<{
  /** 业务页面编码，用于筛选该页面的打印链 */
  pageCode: string
}>()

// 空态图（避免每个空列表都用默认大图）
const simpleImage = Empty.PRESENTED_IMAGE_SIMPLE

/** 客户端心跳上报的打印机（服务端 GET /api/v2/print/clients/{id} 返回 printers） */
interface PrintClientPrinter {
  name: string
  displayName?: string
  isDefault?: boolean
  status?: string
}
type PrintClientWithPrinters = PrintClientVO & { printers?: PrintClientPrinter[] }

const loading = ref(false)
const chainLoading = ref(false)
const chains = ref<PrintChainVO[]>([])
const chainItems = ref<ChainItemVO[]>([])
const selectedChainId = ref<number | undefined>(undefined)
const selectedStepOrders = ref<number[]>([])
const onlineClients = ref<PrintClientVO[]>([])
const selectedClientIds = ref<number[]>([])

const chainOptions = computed(() =>
  chains.value.map(chain => ({
    label: chain.chainName || `链路 #${chain.chainId}`,
    value: chain.chainId,
  })),
)

const allChainChecked = computed(() =>
  chainItems.value.length > 0 && selectedStepOrders.value.length === chainItems.value.length,
)
const chainIndeterminate = computed(() =>
  selectedStepOrders.value.length > 0 && selectedStepOrders.value.length < chainItems.value.length,
)
const allClientChecked = computed(() =>
  onlineClients.value.length > 0 && selectedClientIds.value.length === onlineClients.value.length,
)
const clientIndeterminate = computed(() =>
  selectedClientIds.value.length > 0 && selectedClientIds.value.length < onlineClients.value.length,
)

/** 可用打印机名称，用于 tag 的 title 悬浮提示 */
function printerNames(client: PrintClientVO): string {
  const printers = (client as PrintClientWithPrinters).printers || []
  if (!printers.length) return client.defaultPrinter || ''
  return printers.map(p => p.displayName || p.name).join('、')
}

/** 一台时直接显示名称，多台时显示数量（完整列表见悬浮提示） */
function printerLabel(client: PrintClientVO): string {
  const printers = (client as PrintClientWithPrinters).printers || []
  if (printers.length === 0) return client.defaultPrinter || '默认打印机'
  if (printers.length === 1) return printers[0].displayName || printers[0].name
  return `${printers.length} 台打印机`
}

/** 兼容包装响应与直接返回两种解包形态 */
function unwrap<T = any>(res: any): T {
  return (res && 'data' in res ? res.data : res) as T
}

async function loadAll() {
  loading.value = true
  try {
    const res = await printingApi.getChains({
      page: 1,
      size: 100,
      pageCode: props.pageCode,
    })
    const body: any = unwrap(res) || {}
    const records: PrintChainVO[] = body.records || []
    // 只有启用中的链才能被 by-chain 执行
    chains.value = records.filter(chain => chain.status === 'ACTIVE')

    if (chains.value.length) {
      onlineClients.value = []
      selectedClientIds.value = []
      const first = chains.value[0]
      selectedChainId.value = first.chainId
      await loadChainItems(first.chainId)
    } else {
      chainItems.value = []
      selectedStepOrders.value = []
      selectedChainId.value = undefined
      await loadOnlineClients()
    }
  } catch (e: any) {
    chains.value = []
    chainItems.value = []
    onlineClients.value = []
    selectedStepOrders.value = []
    selectedClientIds.value = []
  } finally {
    loading.value = false
  }
}

async function loadOnlineClients() {
  try {
    const res = await printingApi.getClients({ page: 1, size: 100, status: 'ONLINE' })
    const body: any = unwrap(res) || {}
    onlineClients.value = (body.records || []).filter(
      (client: PrintClientVO) => client.status === 'ONLINE',
    )
    // 默认全选在线客户端，用户可取消
    selectedClientIds.value = onlineClients.value.map(client => client.clientId)
  } catch {
    onlineClients.value = []
    selectedClientIds.value = []
  }
}

async function loadChainItems(chainId: number) {
  chainLoading.value = true
  try {
    // 列表接口不带节点，必须按链路 id 取详情
    const res = await printingApi.getChain(chainId)
    const body: any = unwrap(res) || {}
    chainItems.value = body.items || []
    // 默认全选，避免用户每次都要点一遍
    selectedStepOrders.value = chainItems.value.map(item => item.stepOrder)
  } catch {
    chainItems.value = []
    selectedStepOrders.value = []
  } finally {
    chainLoading.value = false
  }
}

async function handleChainChange(value: number) {
  selectedChainId.value = value
  selectedStepOrders.value = []
  if (value) await loadChainItems(value)
  else chainItems.value = []
}

function toggleStep(item: ChainItemVO, event: any) {
  const checked = !!event?.target?.checked
  if (checked) {
    if (!selectedStepOrders.value.includes(item.stepOrder)) {
      selectedStepOrders.value = [...selectedStepOrders.value, item.stepOrder]
    }
  } else {
    selectedStepOrders.value = selectedStepOrders.value.filter(step => step !== item.stepOrder)
  }
}

function toggleAllChain(event: any) {
  selectedStepOrders.value = event?.target?.checked
    ? chainItems.value.map(item => item.stepOrder)
    : []
}

function toggleClient(client: PrintClientVO, event: any) {
  const checked = !!event?.target?.checked
  if (checked) {
    if (!selectedClientIds.value.includes(client.clientId)) {
      selectedClientIds.value = [...selectedClientIds.value, client.clientId]
    }
  } else {
    selectedClientIds.value = selectedClientIds.value.filter(id => id !== client.clientId)
  }
}

function toggleAllClients(event: any) {
  selectedClientIds.value = event?.target?.checked
    ? onlineClients.value.map(client => client.clientId)
    : []
}

/** 把勾选的步骤号合并成连续区间（后端 by-chain 用 startStep/endStep） */
function toRanges(steps: number[]): Array<{ startStep: number; endStep: number }> {
  const sorted = [...steps].sort((a, b) => a - b)
  const ranges: Array<{ startStep: number; endStep: number }> = []
  for (const step of sorted) {
    const last = ranges[ranges.length - 1]
    if (last && step === last.endStep + 1) last.endStep = step
    else ranges.push({ startStep: step, endStep: step })
  }
  return ranges
}

interface RemoteDispatchPlan {
  /** null = 本页没有可执行打印链 */
  chainId: number | null
  ranges: Array<{ startStep: number; endStep: number }>
  /** 勾选节点涉及的客户端数量（按 clientId 去重） */
  clientCount: number
  /** 无链路时用户勾选的在线客户端（用于提示） */
  clientIds: number[]
  stepCount: number
}

/**
 * 供父组件提交时读取的分发计划。
 * 返回 null 表示用户什么都没选。
 */
function getDispatchPlan(): RemoteDispatchPlan | null {
  if (chains.value.length) {
    if (!selectedChainId.value || !selectedStepOrders.value.length) return null
    const selectedItems = chainItems.value.filter(item =>
      selectedStepOrders.value.includes(item.stepOrder),
    )
    return {
      chainId: selectedChainId.value,
      ranges: toRanges(selectedStepOrders.value),
      clientCount: new Set(selectedItems.map(item => item.clientId)).size,
      clientIds: selectedItems.map(item => item.clientId),
      stepCount: selectedItems.length,
    }
  }
  if (!selectedClientIds.value.length) return null
  return {
    chainId: null,
    ranges: [],
    clientCount: selectedClientIds.value.length,
    clientIds: [...selectedClientIds.value],
    stepCount: 0,
  }
}

/** 无链路时用于提示的客户端名称 */
function getSelectedClientNames(): string[] {
  return onlineClients.value
    .filter(client => selectedClientIds.value.includes(client.clientId))
    .map(client => client.clientName)
}

watch(() => props.pageCode, loadAll)
onMounted(loadAll)

defineExpose({ reload: loadAll, getDispatchPlan, getSelectedClientNames })
</script>

<style scoped>
.remote-target-select {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px;
  border: 1px solid var(--border-subtle, #eef2f7);
  border-radius: 6px;
  background: var(--surface-sunken, #f8fafc);
}

.remote-target-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.option-label {
  font-size: 13px;
  font-weight: 500;
  color: #262626;
}

.target-loading {
  font-size: 12px;
  color: var(--text-3, #64748b);
  padding: 8px 0;
}

.target-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
}

.target-toolbar--clients {
  margin-top: 4px;
}

.target-count {
  color: var(--text-3, #64748b);
}

.target-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
  max-height: 190px;
  overflow: auto;
  padding-right: 2px;
}

.target-item {
  margin: 0;
  padding: 4px 6px;
  border-radius: 4px;
  background: var(--surface, #fff);
}

.target-row {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
  margin-left: 4px;
  font-size: 12px;
}

.target-client {
  font-weight: 500;
  color: var(--text-1, #0f172a);
}

.target-step {
  color: var(--text-3, #94a3b8);
}

.target-hint {
  font-size: 12px;
  line-height: 1.5;
  color: var(--text-3, #64748b);
}
</style>
