<script setup lang="ts">
/**
 * PDA 批次详情 —— 真实读取 ERP 批次台账（`GET /api/erp/batch-sn/batches/{id}`）。
 *
 * 原实现依赖一个浏览器环境不存在的 preload 桥接对象，取数失败后回落硬编码演示数据。
 * 现统一走 `api.batch`（带 Sa-Token），只展示后端 `BatchNumber` 实际存在的字段；
 * 后端没有的供应商、库位编码、追溯流水一律不编造。
 */
import { ref, onMounted, computed } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { showToast } from 'vant'
import { api } from '@/api'

const router = useRouter()
const route = useRoute()

interface BatchDetail {
  id: string
  batchNo: string
  productId: string
  productCode: string
  productName: string
  productSpec: string
  unit: string
  totalQuantity: number
  availableQuantity: number
  productionDate: string
  expiryDate: string
  shelfLifeDays: number | null
  status: 'normal' | 'warning' | 'expired' | 'locked'
  warehouseName: string
  locationId: string
  qualityStatus: 'qualified' | 'pending' | 'rejected' | 'unknown'
  qualityCheckDate: string
  qualityChecker: string
  sourceType: string
  sourceRefNo: string
  batchRuleName: string
  createdByName: string
  createdAt: string
  /** 后端原始 batchStatus，用于锁定/解锁按钮的可用性判断 */
  rawStatus: string
}

const batch = ref<BatchDetail | null>(null)
const loading = ref(false)
const locking = ref(false)
const error = ref('')
const activeTab = ref('info')

const statusMap = {
  // 状态色统一走设计 token（暗色主题下自动跟随），底色用混合色而非写死浅色
  normal: { label: '正常', color: 'var(--success-500)', bg: 'var(--success-50)' },
  warning: { label: '临期', color: 'var(--warning-500)', bg: 'var(--warning-50)' },
  expired: { label: '过期', color: 'var(--danger-500)', bg: 'var(--danger-50)' },
  locked: { label: '锁定', color: 'var(--text-3)', bg: 'var(--surface-sunken)' }
}

const qualityMap = {
  qualified: { label: '合格', color: 'var(--success-500)', icon: '✓', bg: 'var(--success-50)' },
  pending: { label: '待检', color: 'var(--brand-500)', icon: '?', bg: 'var(--brand-50)' },
  rejected: { label: '不合格', color: 'var(--danger-500)', icon: '✗', bg: 'var(--danger-50)' },
  unknown: { label: '未知', color: 'var(--text-3)', icon: '-', bg: 'var(--surface-sunken)' }
}

const sourceTypeMap: Record<string, string> = {
  PURCHASE: '采购入库',
  PRODUCTION: '生产入库',
  SALE_RETURN: '销售退货'
}

/** 与后端实体注释/建表默认值一致：NORMAL-正常, QUARANTINED-待检, DEFECTIVE-不合格 */
const mapQuality = (qualityStatus: string): BatchDetail['qualityStatus'] => {
  if (qualityStatus === 'NORMAL') return 'qualified'
  if (qualityStatus === 'QUARANTINED') return 'pending'
  if (qualityStatus === 'DEFECTIVE') return 'rejected'
  return 'unknown'
}

/** BatchStatusEnum: ACTIVE / EXPIRED / QUARANTINED / CANCELLED；临期由有效期推导 */
const mapStatus = (row: any): BatchDetail['status'] => {
  if (row.batchStatus === 'EXPIRED') return 'expired'
  if (row.batchStatus === 'QUARANTINED' || row.batchStatus === 'CANCELLED') return 'locked'
  if (row.batchStatus === 'ACTIVE') {
    const remain = daysUntil(row.expirationDate)
    if (remain !== null && remain <= 0) return 'expired'
    if (remain !== null && remain <= 30) return 'warning'
    return 'normal'
  }
  return 'locked'
}

const daysBetween = (from: string, to: string): number | null => {
  if (!from || !to) return null
  const start = new Date(from)
  const end = new Date(to)
  if (Number.isNaN(start.getTime()) || Number.isNaN(end.getTime())) return null
  return Math.round((end.getTime() - start.getTime()) / 86400000)
}

const daysUntil = (date: string): number | null => {
  if (!date) return null
  const target = new Date(date)
  if (Number.isNaN(target.getTime())) return null
  const today = new Date()
  today.setHours(0, 0, 0, 0)
  target.setHours(0, 0, 0, 0)
  return Math.round((target.getTime() - today.getTime()) / 86400000)
}

const normalize = (row: any): BatchDetail => ({
  id: String(row.id ?? ''),
  batchNo: row.batchNo || '-',
  productId: row.productId ? String(row.productId) : '-',
  productCode: row.productCode || '-',
  productName: row.productName || '-',
  productSpec: row.specification || '-',
  unit: row.unit || '',
  totalQuantity: Number(row.totalQuantity ?? 0),
  availableQuantity: Number(row.availableQuantity ?? 0),
  productionDate: row.productionDate || '',
  expiryDate: row.expirationDate || '',
  shelfLifeDays: daysBetween(row.productionDate, row.expirationDate),
  status: mapStatus(row),
  warehouseName: row.warehouseName || '-',
  locationId: row.locationId ? String(row.locationId) : '-',
  qualityStatus: mapQuality(row.qualityStatus),
  qualityCheckDate: row.qualityInspectionDate || '',
  qualityChecker: row.qualityInspectorName || '-',
  sourceType: row.sourceType || '',
  sourceRefNo: row.sourceRefNo || '-',
  batchRuleName: row.batchRuleName || '-',
  createdByName: row.createdByName || '-',
  createdAt: row.createdAt || '',
  rawStatus: row.batchStatus || ''
})

const daysUntilExpiry = computed<number | null>(() => {
  if (!batch.value) return null
  return daysUntil(batch.value.expiryDate)
})

const expiryPercent = computed(() => {
  if (!batch.value) return 0
  const totalDays = batch.value.shelfLifeDays
  const remaining = daysUntilExpiry.value
  if (!totalDays || totalDays <= 0 || remaining === null) return 0
  return Math.max(0, Math.min(100, (remaining / totalDays) * 100))
})

onMounted(async () => {
  const batchId = route.params.id as string
  await loadBatchDetail(batchId)
})

const loadBatchDetail = async (batchId: string) => {
  loading.value = true
  error.value = ''
  try {
    const res: any = await api.batch.getDetail(batchId)
    const row = res?.data ?? res
    if (!row || !row.id) {
      throw new Error(res?.message || '批次不存在')
    }
    batch.value = normalize(row)
  } catch (e: any) {
    batch.value = null
    error.value = e?.response?.data?.message || e?.message || '批次详情加载失败'
    showToast(error.value)
    console.error('[批次详情] 加载失败', e)
  } finally {
    loading.value = false
  }
}

const retryLoad = () => loadBatchDetail(route.params.id as string)

const handleQualityCheck = () => {
  router.push(`/batch/${route.params.id}/check`)
}

/** 锁定/解锁走真实状态接口（QUARANTINED / ACTIVE），成功后重新拉取详情 */
const changeStatus = async (newStatus: 'QUARANTINED' | 'ACTIVE', label: string) => {
  if (!batch.value || locking.value) return
  if (!confirm(`确定${label}该批次？`)) return
  locking.value = true
  try {
    await api.batch.updateStatus([batch.value.id], newStatus)
    showToast({ type: 'success', message: `批次已${label}` })
    await loadBatchDetail(batch.value.id)
  } catch (e: any) {
    showToast(e?.response?.data?.message || e?.message || `${label}失败`)
  } finally {
    locking.value = false
  }
}

const handleLock = () => changeStatus('QUARANTINED', '锁定')
const handleUnlock = () => changeStatus('ACTIVE', '解锁')

const handleBack = () => {
  router.push('/batch')
}

const formatDate = (date: string): string => {
  if (!date) return '-'
  return date.slice(0, 10).replace(/-/g, '/')
}

const formatDateTime = (date: string): string => {
  if (!date) return '-'
  return date.replace('T', ' ').slice(0, 16)
}
</script>

<template>
  <div class="batch-detail-page">
    <div class="page-header">
      <button class="back-btn" @click="handleBack">
        <svg viewBox="0 0 24 24" width="20" height="20">
          <path fill="currentColor" d="M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20v-2z"/>
        </svg>
        返回
      </button>
      <h1>批次详情</h1>
      <div class="header-actions">
        <button
          v-if="batch && batch.rawStatus === 'ACTIVE'"
          class="action-btn lock"
          :disabled="locking"
          @click="handleLock"
        >
          锁定
        </button>
        <button
          v-if="batch && batch.rawStatus === 'QUARANTINED'"
          class="action-btn unlock"
          :disabled="locking"
          @click="handleUnlock"
        >
          解锁
        </button>
      </div>
    </div>
    
    <div class="loading-state" v-if="loading">
      <div class="loading-spinner"></div>
      <p>加载中...</p>
    </div>

    <div class="error-state" v-else-if="error">
      <p>{{ error }}</p>
      <button class="retry-btn" @click="retryLoad">重新加载</button>
    </div>

    <div class="detail-content" v-else-if="batch">
      <div class="status-banner" :style="{ background: statusMap[batch.status].bg }">
        <div class="batch-info">
          <span class="batch-no">{{ batch.batchNo }}</span>
          <span class="batch-status" :style="{ color: statusMap[batch.status].color }">
            {{ statusMap[batch.status].label }}
          </span>
        </div>
        <div class="expiry-info">
          <div class="expiry-progress" v-if="daysUntilExpiry !== null">
            <div class="progress-bar">
              <div
                class="progress-fill"
                :style="{
                  width: expiryPercent + '%',
                  background: daysUntilExpiry > 30 ? 'var(--success-500)' : daysUntilExpiry > 0 ? 'var(--warning-500)' : 'var(--danger-500)'
                }"
              ></div>
            </div>
            <span class="progress-text">
              剩余 {{ daysUntilExpiry }} 天
            </span>
          </div>
          <span class="progress-text" v-else>有效期未设置</span>
        </div>
      </div>
      
      <div class="tabs">
        <button 
          :class="['tab', { active: activeTab === 'info' }]"
          @click="activeTab = 'info'"
        >
          基本信息
        </button>
        <button 
          :class="['tab', { active: activeTab === 'product' }]"
          @click="activeTab = 'product'"
        >
          商品信息
        </button>
        <button 
          :class="['tab', { active: activeTab === 'quality' }]"
          @click="activeTab = 'quality'"
        >
          质量状态
        </button>
        <button 
          :class="['tab', { active: activeTab === 'trace' }]"
          @click="activeTab = 'trace'"
        >
          追溯记录
        </button>
      </div>
      
      <div class="tab-content">
        <div v-show="activeTab === 'info'" class="info-section">
          <div class="info-card">
            <h3>批次基本信息</h3>
            <div class="info-grid">
              <div class="info-item">
                <span class="label">批次号</span>
                <span class="value">{{ batch.batchNo }}</span>
              </div>
              <div class="info-item">
                <span class="label">总数量</span>
                <span class="value">{{ batch.totalQuantity }} {{ batch.unit }}</span>
              </div>
              <div class="info-item">
                <span class="label">可用数量</span>
                <span class="value">{{ batch.availableQuantity }} {{ batch.unit }}</span>
              </div>
              <div class="info-item">
                <span class="label">仓库</span>
                <span class="value">{{ batch.warehouseName }}</span>
              </div>
              <div class="info-item">
                <span class="label">库位ID</span>
                <span class="value">{{ batch.locationId }}</span>
              </div>
              <div class="info-item">
                <span class="label">生产日期</span>
                <span class="value">{{ formatDate(batch.productionDate) }}</span>
              </div>
              <div class="info-item">
                <span class="label">有效期至</span>
                <span class="value expiry" :class="{ warning: daysUntilExpiry !== null && daysUntilExpiry <= 30 && daysUntilExpiry > 0, expired: daysUntilExpiry !== null && daysUntilExpiry <= 0 }">
                  {{ formatDate(batch.expiryDate) }}
                </span>
              </div>
              <div class="info-item">
                <span class="label">保质期</span>
                <span class="value">{{ batch.shelfLifeDays !== null ? batch.shelfLifeDays + ' 天' : '-' }}</span>
              </div>
            </div>
          </div>

          <div class="info-card">
            <h3>来源信息</h3>
            <div class="info-grid">
              <div class="info-item">
                <span class="label">来源类型</span>
                <span class="value">{{ sourceTypeMap[batch.sourceType] || '-' }}</span>
              </div>
              <div class="info-item">
                <span class="label">来源单据号</span>
                <span class="value">{{ batch.sourceRefNo }}</span>
              </div>
              <div class="info-item">
                <span class="label">批次规则</span>
                <span class="value">{{ batch.batchRuleName }}</span>
              </div>
              <div class="info-item">
                <span class="label">创建人</span>
                <span class="value">{{ batch.createdByName }}</span>
              </div>
              <div class="info-item">
                <span class="label">创建时间</span>
                <span class="value">{{ formatDateTime(batch.createdAt) }}</span>
              </div>
            </div>
          </div>
        </div>
        
        <div v-show="activeTab === 'product'" class="info-section">
          <div class="info-card">
            <h3>商品信息</h3>
            <div class="info-grid">
              <div class="info-item">
                <span class="label">商品名称</span>
                <span class="value highlight">{{ batch.productName }}</span>
              </div>
              <div class="info-item">
                <span class="label">商品编码</span>
                <span class="value">{{ batch.productCode }}</span>
              </div>
              <div class="info-item">
                <span class="label">规格</span>
                <span class="value">{{ batch.productSpec }}</span>
              </div>
              <div class="info-item">
                <span class="label">商品ID</span>
                <span class="value">{{ batch.productId }}</span>
              </div>
              <div class="info-item">
                <span class="label">单位</span>
                <span class="value">{{ batch.unit }}</span>
              </div>
            </div>
          </div>
        </div>
        
        <div v-show="activeTab === 'quality'" class="info-section">
          <div class="quality-card">
            <div class="quality-header">
              <div class="quality-icon" :style="{ background: qualityMap[batch.qualityStatus].bg }">
                <span :style="{ color: qualityMap[batch.qualityStatus].color }">
                  {{ qualityMap[batch.qualityStatus].icon }}
                </span>
              </div>
              <div class="quality-status">
                <span class="status-label" :style="{ color: qualityMap[batch.qualityStatus].color }">
                  {{ qualityMap[batch.qualityStatus].label }}
                </span>
                <span class="check-date">检测日期: {{ formatDateTime(batch.qualityCheckDate) }}</span>
              </div>
            </div>

            <div class="quality-details">
              <div class="detail-item">
                <span class="label">检测人员</span>
                <span class="value">{{ batch.qualityChecker }}</span>
              </div>
              <div class="detail-item">
                <span class="label">质量状态</span>
                <span class="value">{{ qualityMap[batch.qualityStatus].label }}</span>
              </div>
            </div>
            
            <button 
              v-if="batch.qualityStatus === 'pending'"
              class="check-btn"
              @click="handleQualityCheck"
            >
              进行质检
            </button>
          </div>
        </div>
        
        <div v-show="activeTab === 'trace'" class="info-section">
          <div class="trace-list">
            <div class="empty-trace">
              <p>后端暂未提供批次流水查询接口，暂无追溯记录</p>
            </div>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.batch-detail-page {
  padding: 16px;
  background: var(--surface-sunken);
  min-height: 100vh;
  min-height: 100dvh;
}

.page-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 16px;
  
  h1 {
    font-size: 18px;
    font-weight: 600;
    color: var(--text-1);
    flex: 1;
    text-align: center;
  }
  
  .back-btn {
    display: flex;
    align-items: center;
    gap: 4px;
    padding: 8px 12px;
    background: none;
    color: var(--text-1);
    border: none;
    cursor: pointer;
  }
  
  .header-actions {
    display: flex;
    gap: 8px;
    
    .action-btn {
      padding: 8px 16px;
      border: none;
      border-radius: var(--radius-xs);
      font-size: 14px;
      cursor: pointer;
      &:disabled {
        opacity: 0.6;
        cursor: not-allowed;
      }

      &.lock {
        background: var(--surface-sunken);
        color: var(--text-1);
        border: 1px solid var(--border-default);
      }
      
      &.unlock {
        background: var(--success-500);
        color: #fff;
      }
    }
  }
}

.status-banner {
  padding: 16px;
  border-radius: var(--radius-control);
  margin-bottom: 16px;
  
  .batch-info {
    display: flex;
    justify-content: space-between;
    align-items: center;
    margin-bottom: 12px;
    
    .batch-no {
      font-size: 16px;
      font-weight: 600;
      color: var(--text-1);
    }
    
    .batch-status {
      font-size: 14px;
      font-weight: 600;
    }
  }
  
  .expiry-info {
    .expiry-progress {
      display: flex;
      align-items: center;
      gap: 12px;
      
      .progress-bar {
        flex: 1;
        height: 8px;
        background: var(--border-subtle);
        border-radius: var(--radius-xs);
        overflow: hidden;
        
        .progress-fill {
          height: 100%;
          border-radius: var(--radius-xs);
          transition: width 0.3s;
        }
      }
      
      .progress-text {
        font-size: 14px;
        color: var(--text-2);
      }
    }
  }
}

.tabs {
  display: flex;
  gap: 8px;
  margin-bottom: 16px;
  background: var(--surface);
  padding: 8px;
  border-radius: var(--radius-control);
  
  .tab {
    flex: 1;
    padding: 10px;
    background: none;
    border: none;
    font-size: 14px;
    color: var(--text-2);
    cursor: pointer;
    border-radius: var(--radius-xs);
    
    &.active {
      background: var(--brand-500);
      color: #fff;
    }
  }
}

.tab-content {
  .info-section {
    .info-card {
      background: var(--surface);
      border-radius: var(--radius-control);
      padding: 16px;
      margin-bottom: 12px;
      
      h3 {
        font-size: 14px;
        font-weight: 600;
        color: var(--text-1);
        margin-bottom: 12px;
        padding-bottom: 8px;
        border-bottom: 1px solid var(--border-subtle);
      }
      
      .info-grid {
        display: grid;
        grid-template-columns: repeat(2, 1fr);
        gap: 12px;
        
        .info-item {
          display: flex;
          flex-direction: column;
          gap: 4px;
          
          .label {
            font-size: 14px;
            color: var(--text-3);
          }
          
          .value {
            font-size: 14px;
            color: var(--text-1);
            
            &.highlight {
              font-weight: 600;
            }
            
            &.expiry {
              &.warning { color: var(--warning-500); }
              &.expired { color: var(--danger-500); }
            }
          }
        }
      }
    }
    
    .quality-card {
      background: var(--surface);
      border-radius: var(--radius-control);
      padding: 16px;
      
      .quality-header {
        display: flex;
        align-items: center;
        gap: 12px;
        margin-bottom: 16px;
        
        .quality-icon {
          width: 48px;
          height: 48px;
          border-radius: 50%;
          display: flex;
          align-items: center;
          justify-content: center;
          
          span {
            font-size: 24px;
            font-weight: 600;
          }
        }
        
        .quality-status {
          .status-label {
            font-size: 18px;
            font-weight: 600;
          }
          
          .check-date {
            font-size: 14px;
            color: var(--text-3);
            margin-top: 4px;
          }
        }
      }
      
      .quality-details {
        margin-bottom: 16px;
        
        .detail-item {
          display: flex;
          margin-bottom: 8px;
          
          .label {
            width: 80px;
            font-size: 14px;
            color: var(--text-3);
          }
          
          .value {
            font-size: 14px;
            color: var(--text-1);
          }
        }
      }
      
      .check-btn {
        width: 100%;
        padding: 12px;
        background: var(--brand-500);
        color: #fff;
        border: none;
        border-radius: var(--radius-xs);
        font-size: 14px;
        cursor: pointer;
      }
    }
    
    .trace-list {
      .trace-item {
        display: flex;
        gap: 12px;
        padding: 12px;
        background: var(--surface);
        border-radius: var(--radius-control);
        margin-bottom: 8px;
        
        .trace-icon {
          width: 32px;
          height: 32px;
          border-radius: 50%;
          display: flex;
          align-items: center;
          justify-content: center;
        }
        
        .trace-content {
          flex: 1;
          
          .trace-header {
            display: flex;
            justify-content: space-between;
            margin-bottom: 4px;
            
            .action-type {
              font-size: 14px;
              font-weight: 600;
            }
            
            .action-time {
              font-size: 14px;
              color: var(--text-3);
            }
          }
          
          .trace-details {
            display: flex;
            gap: 12px;
            font-size: 14px;
            color: var(--text-2);
            margin-bottom: 4px;
          }
          
          .trace-remark {
            font-size: 14px;
            color: var(--text-3);
          }
        }
      }
      
      .empty-trace {
        padding: 40px;
        text-align: center;
        color: var(--text-3);
      }
    }
  }
}

.loading-state,
.error-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 60px;
  color: var(--text-3);

  .loading-spinner {
    width: 32px;
    height: 32px;
    border: 3px solid var(--border-subtle);
    border-top-color: var(--brand-500);
    border-radius: 50%;
    animation: spin 1s linear infinite;
  }

  p {
    margin-top: 12px;
    font-size: 14px;
    text-align: center;
  }

  .retry-btn {
    margin-top: 16px;
    padding: 8px 20px;
    background: var(--brand-500);
    color: #fff;
    border: none;
    border-radius: var(--radius-xs);
    font-size: 14px;
    cursor: pointer;
  }
}

@keyframes spin {
  to { transform: rotate(360deg); }
}
</style>