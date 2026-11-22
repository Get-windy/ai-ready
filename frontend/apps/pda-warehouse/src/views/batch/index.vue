<script setup lang="ts">
/**
 * PDA 批次管理 —— 真实读取 ERP 批次台账（`GET /api/erp/batch-sn/batches/page`）。
 *
 * 2026-11-15：原实现 `fetch('/api/v1/erp-batch-sn/batches')` 打的是不存在的端点，
 * 且页面自造 normal/warning/expired/locked 状态。现统一走 `api.batch`（带 Sa-Token），
 * 状态对齐后端 `BatchStatusEnum`：ACTIVE / EXPIRED / QUARANTINED / CANCELLED，
 * 质量状态对齐 `QualityStatusEnum`：NORMAL / QUARANTINED / DEFECTIVE。
 */
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { showToast } from 'vant'
import { api } from '@/api'

const router = useRouter()

interface BatchInfo {
  id: string
  batchNo: string
  productName: string
  productCode: string
  availableQuantity: number
  totalQuantity: number
  productionDate: string
  expiryDate: string
  status: string
  warehouseName: string
  qualityStatus: string
  remark?: string
}

const batches = ref<BatchInfo[]>([])
const loading = ref(false)
const searchKeyword = ref('')
const filterStatus = ref('')
const scanMode = ref(false)
const scannedBatchNo = ref('')

const statusMap: Record<string, { label: string; color: string }> = {
  ACTIVE: { label: '正常', color: '#07c160' },
  EXPIRED: { label: '已过期', color: '#f44' },
  QUARANTINED: { label: '隔离中', color: '#ff976a' },
  CANCELLED: { label: '已取消', color: '#969799' },
}

const qualityMap: Record<string, { label: string; color: string }> = {
  NORMAL: { label: '正常', color: '#07c160' },
  QUARANTINED: { label: '待检', color: '#ff976a' },
  DEFECTIVE: { label: '不合格', color: '#f44' },
}

const statusOf = (status: string) => statusMap[status] || { label: status || '-', color: '#969799' }
const qualityOf = (status: string) => qualityMap[status] || { label: status || '-', color: '#969799' }

/** 卡片左边框配色沿用原样式类 */
const statusClass = (status: string) => {
  if (status === 'ACTIVE') return 'normal'
  if (status === 'EXPIRED') return 'expired'
  if (status === 'QUARANTINED') return 'locked'
  return 'locked'
}

const normalize = (row: any): BatchInfo => ({
  id: String(row.id),
  batchNo: row.batchNo || '',
  productName: row.productName || '-',
  productCode: row.productCode || '-',
  availableQuantity: Number(row.availableQuantity || 0),
  totalQuantity: Number(row.totalQuantity || 0),
  productionDate: row.productionDate || '',
  expiryDate: row.expirationDate || '',
  status: row.batchStatus || '',
  warehouseName: row.warehouseName || '-',
  qualityStatus: row.qualityStatus || '',
  remark: row.remark,
})

const loadBatches = async () => {
  loading.value = true
  try {
    const res: any = await api.batch.page({
      batchNo: searchKeyword.value || undefined,
      status: filterStatus.value || undefined,
      page: 1,
      // 后端 BatchQueryRequest.size 上限 100，超出会被截断/拒绝
      size: 100,
    })
    const page = res?.data ?? res
    batches.value = (page?.records || []).map(normalize)
  } catch (error: any) {
    batches.value = []
    showToast(error?.message || '批次加载失败')
    console.error('[批次] 加载失败', error)
  } finally {
    loading.value = false
  }
}

onMounted(loadBatches)

const handleScan = () => {
  scanMode.value = true
}

const handleScanComplete = (result: string) => {
  scannedBatchNo.value = result
  searchKeyword.value = result
  loadBatches()
  scanMode.value = false
}

const handleDetail = (batch: BatchInfo) => {
  router.push(`/batch/${batch.id}`)
}

const handleQualityCheck = (batch: BatchInfo) => {
  router.push(`/batch/${batch.id}/check`)
}

const changeStatus = async (batch: BatchInfo, newStatus: string, label: string) => {
  if (!confirm(`确定${label}批次 ${batch.batchNo}？`)) return
  try {
    await api.batch.updateStatus([batch.id], newStatus)
    showToast({ type: 'success', message: `${label}成功` })
    loadBatches()
  } catch (e: any) {
    showToast(e?.message || `${label}失败`)
  }
}

const handleLock = (batch: BatchInfo) => changeStatus(batch, 'QUARANTINED', '锁定')
const handleUnlock = (batch: BatchInfo) => changeStatus(batch, 'ACTIVE', '解锁')
const handleDispose = (batch: BatchInfo) => changeStatus(batch, 'CANCELLED', '处理')

const getDaysUntilExpiry = (expiryDate: string): number => {
  const expiry = new Date(expiryDate)
  if (Number.isNaN(expiry.getTime())) return 0
  return Math.ceil((expiry.getTime() - Date.now()) / (1000 * 60 * 60 * 24))
}

const formatDate = (date: string): string => (date ? date.replace(/-/g, '/') : '-')
</script>

<template>
  <div class="batch-page">
    <div class="page-header">
      <button class="back-btn" @click="router.back()">&larr;</button>
      <h1>批次管理</h1>
      <button class="scan-btn" @click="handleScan">
        <svg viewBox="0 0 24 24" width="20" height="20">
          <path fill="currentColor" d="M3 11h8V3H3v8zm2-6h4v4H5V5zm8-2v8h8V3h-8zm6 6h-4V5h4v4zM3 21h8v-8H3v8zm2-6h4v4H5v-4zm13-2h-2v3h-3v2h3v3h2v-3h3v-2h-3v-3z"/>
        </svg>
        扫码查询
      </button>
    </div>
    
    <div class="search-bar">
      <input 
        v-model="searchKeyword"
        type="text"
        placeholder="输入批次号/商品名称搜索"
        class="search-input"
        @keyup.enter="loadBatches"
      />
      <select v-model="filterStatus" class="status-filter" @change="loadBatches">
        <option value="">全部状态</option>
        <option value="ACTIVE">正常</option>
        <option value="EXPIRED">已过期</option>
        <option value="QUARANTINED">隔离中</option>
        <option value="CANCELLED">已取消</option>
      </select>
      <button class="search-btn" @click="loadBatches">搜索</button>
    </div>
    
    <div class="batch-stats">
      <div class="stat-item normal">
        <span class="stat-value">{{ batches.filter(b => b.status === 'ACTIVE').length }}</span>
        <span class="stat-label">正常</span>
      </div>
      <div class="stat-item warning">
        <span class="stat-value">{{ batches.filter(b => b.status === 'QUARANTINED').length }}</span>
        <span class="stat-label">隔离中</span>
      </div>
      <div class="stat-item expired">
        <span class="stat-value">{{ batches.filter(b => b.status === 'EXPIRED').length }}</span>
        <span class="stat-label">已过期</span>
      </div>
      <div class="stat-item locked">
        <span class="stat-value">{{ batches.filter(b => b.status === 'CANCELLED').length }}</span>
        <span class="stat-label">已取消</span>
      </div>
    </div>
    
    <div class="batch-list" v-if="!loading">
      <div 
        v-for="batch in batches"
        :key="batch.id"
        class="batch-card"
        :class="statusClass(batch.status)"
      >
        <div class="batch-header">
          <span class="batch-no">{{ batch.batchNo }}</span>
          <span
            class="batch-status"
            :style="{ color: statusOf(batch.status).color }"
          >
            {{ statusOf(batch.status).label }}
          </span>
        </div>
        
        <div class="batch-body">
          <div class="product-info">
            <span class="product-name">{{ batch.productName }}</span>
            <span class="product-code">{{ batch.productCode }}</span>
          </div>
          
          <div class="batch-details">
            <div class="detail-row">
              <span class="label">可用数量:</span>
              <span class="value">{{ batch.availableQuantity }} / {{ batch.totalQuantity }}</span>
            </div>
            <div class="detail-row">
              <span class="label">仓库:</span>
              <span class="value">{{ batch.warehouseName }}</span>
            </div>
            <div class="detail-row">
              <span class="label">生产日期:</span>
              <span class="value">{{ formatDate(batch.productionDate) }}</span>
            </div>
            <div class="detail-row expiry">
              <span class="label">有效期至:</span>
              <span class="value" :class="{ warning: batch.status === 'QUARANTINED', expired: batch.status === 'EXPIRED' }">
                {{ formatDate(batch.expiryDate) }}
                <span v-if="batch.status === 'ACTIVE' && batch.expiryDate" class="days-left">
                  (剩余{{ getDaysUntilExpiry(batch.expiryDate) }}天)
                </span>
              </span>
            </div>
            <div class="detail-row">
              <span class="label">质量状态:</span>
              <span
                class="value quality"
                :style="{ color: qualityOf(batch.qualityStatus).color }"
              >
                {{ qualityOf(batch.qualityStatus).label }}
              </span>
            </div>
          </div>
        </div>
        
        <div class="batch-actions">
          <button class="action-btn detail" @click="handleDetail(batch)">
            详情
          </button>
          <button
            v-if="batch.qualityStatus === 'QUARANTINED'"
            class="action-btn check"
            @click="handleQualityCheck(batch)"
          >
            质检
          </button>
          <button
            v-if="batch.status !== 'QUARANTINED' && batch.status !== 'CANCELLED'"
            class="action-btn lock"
            @click="handleLock(batch)"
          >
            锁定
          </button>
          <button
            v-if="batch.status === 'QUARANTINED'"
            class="action-btn unlock"
            @click="handleUnlock(batch)"
          >
            解锁
          </button>
          <button
            v-if="batch.status === 'EXPIRED'"
            class="action-btn dispose"
            @click="handleDispose(batch)"
          >
            处理
          </button>
        </div>
      </div>
      
      <div v-if="batches.length === 0" class="empty-state">
        <svg viewBox="0 0 24 24" width="48" height="48">
          <path fill="#969799" d="M19 5v14H5V5h14m0-2H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2z"/>
        </svg>
        <p>暂无批次数据</p>
      </div>
    </div>
    
    <div class="loading-state" v-if="loading">
      <div class="loading-spinner"></div>
      <p>加载中...</p>
    </div>
    
    <Teleport to="body">
      <Transition name="fade">
        <div v-if="scanMode" class="scan-overlay">
          <div class="scan-container">
            <div class="scan-header">
              <span>扫描批次条码</span>
              <button @click="scanMode = false">×</button>
            </div>
            <div class="scan-area">
              <video 
                ref="scanVideo"
                class="scan-video"
                autoplay
                playsinline
              ></video>
              <div class="scan-frame">
                <div class="corner tl"></div>
                <div class="corner tr"></div>
                <div class="corner bl"></div>
                <div class="corner br"></div>
              </div>
            </div>
            <div class="scan-tip">将条码放入框内自动扫描</div>
            <div class="manual-input">
              <input 
                v-model="scannedBatchNo"
                type="text"
                placeholder="手动输入批次号"
                @keyup.enter="handleScanComplete(scannedBatchNo)"
              />
              <button @click="handleScanComplete(scannedBatchNo)">确定</button>
            </div>
          </div>
        </div>
      </Transition>
    </Teleport>
  </div>
</template>

<style lang="scss" scoped>
.batch-page {
  padding: 16px;
  background: var(--surface-sunken, #f5f7fb);
  min-height: 100vh;
}

.page-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 16px;
  
  h1 {
    flex: 1;
    margin-left: 8px;
    font-size: 18px;
    font-weight: 600;
    color: var(--text-1, #0f172a);
  }

  .back-btn {
    padding: 0 8px;
    background: none;
    border: none;
    font-size: 20px;
    color: var(--text-1, #0f172a);
    cursor: pointer;
  }

  .scan-btn {
    display: flex;
    align-items: center;
    gap: 4px;
    padding: 8px 16px;
    background: var(--brand-500, #2f6bff);
    color: #fff;
    border: none;
    border-radius: 4px;
    cursor: pointer;
    
    &:active {
      background: #0e7cd3;
    }
  }
}

.search-bar {
  display: flex;
  gap: 8px;
  margin-bottom: 16px;
  
  .search-input {
    flex: 1;
    padding: 10px 12px;
    border: 1px solid #dcdfe6;
    border-radius: 4px;
    font-size: 14px;
    
    &:focus {
      border-color: var(--brand-500, #2f6bff);
    }
  }
  
  .status-filter {
    padding: 10px 12px;
    border: 1px solid #dcdfe6;
    border-radius: 4px;
    background: var(--surface, #fff);
  }
  
  .search-btn {
    padding: 10px 20px;
    background: var(--brand-500, #2f6bff);
    color: #fff;
    border: none;
    border-radius: 4px;
    cursor: pointer;
  }
}

.batch-stats {
  display: flex;
  gap: 12px;
  margin-bottom: 16px;
  
  .stat-item {
    flex: 1;
    padding: 12px;
    background: var(--surface, #fff);
    border-radius: 8px;
    text-align: center;
    
    .stat-value {
      font-size: 24px;
      font-weight: 600;
    }
    
    .stat-label {
      font-size: 12px;
      color: var(--text-3, #64748b);
    }
    
    &.normal .stat-value { color: var(--success-500, #16a34a); }
    &.warning .stat-value { color: var(--warning-500, #f59e0b); }
    &.expired .stat-value { color: var(--danger-500, #e5484d); }
    &.locked .stat-value { color: var(--text-3, #64748b); }
  }
}

.batch-list {
  .batch-card {
    background: var(--surface, #fff);
    border-radius: 8px;
    margin-bottom: 12px;
    overflow: hidden;
    
    &.warning { border-left: 4px solid var(--warning-500, #f59e0b); }
    &.expired { border-left: 4px solid var(--danger-500, #e5484d); }
    &.locked { border-left: 4px solid #969799; opacity: 0.7; }
    
    .batch-header {
      display: flex;
      justify-content: space-between;
      padding: 12px 16px;
      background: var(--surface-sunken, #f5f7fb);
      
      .batch-no {
        font-size: 14px;
        font-weight: 600;
        color: var(--text-1, #0f172a);
      }
      
      .batch-status {
        font-size: 12px;
        font-weight: 600;
      }
    }
    
    .batch-body {
      padding: 16px;
      
      .product-info {
        margin-bottom: 12px;
        
        .product-name {
          font-size: 16px;
          font-weight: 600;
          color: var(--text-1, #0f172a);
        }
        
        .product-code {
          font-size: 12px;
          color: var(--text-3, #64748b);
          margin-left: 8px;
        }
      }
      
      .batch-details {
        .detail-row {
          display: flex;
          margin-bottom: 8px;
          
          .label {
            width: 80px;
            font-size: 12px;
            color: var(--text-3, #64748b);
          }
          
          .value {
            font-size: 12px;
            color: var(--text-1, #0f172a);
            
            &.warning { color: var(--warning-500, #f59e0b); }
            &.expired { color: var(--danger-500, #e5484d); }
            
            .days-left {
              font-size: 10px;
              color: var(--warning-500, #f59e0b);
            }
            
            &.quality {
              font-weight: 600;
            }
          }
        }
      }
    }
    
    .batch-actions {
      display: flex;
      gap: 8px;
      padding: 12px 16px;
      border-top: 1px solid var(--border-subtle, #eef2f7);
      
      .action-btn {
        flex: 1;
        padding: 8px;
        border: none;
        border-radius: 4px;
        font-size: 12px;
        cursor: pointer;
        
        &.detail {
          background: var(--brand-500, #2f6bff);
          color: #fff;
        }
        
        &.check {
          background: var(--success-500, #16a34a);
          color: #fff;
        }
        
        &.lock {
          background: var(--surface-sunken, #f5f7fb);
          color: var(--text-1, #0f172a);
          border: 1px solid #dcdfe6;
        }
        
        &.unlock {
          background: var(--success-500, #16a34a);
          color: #fff;
        }
        
        &.dispose {
          background: var(--danger-500, #e5484d);
          color: #fff;
        }
      }
    }
  }
}

.empty-state, .loading-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 40px;
  color: var(--text-3, #64748b);
  
  p {
    margin-top: 12px;
    font-size: 14px;
  }
}

.loading-spinner {
  width: 32px;
  height: 32px;
  border: 3px solid var(--border-subtle, #eef2f7);
  border-top-color: var(--brand-500, #2f6bff);
  border-radius: 50%;
  animation: spin 1s linear infinite;
}

@keyframes spin {
  to { transform: rotate(360deg); }
}

.scan-overlay {
  position: fixed;
  top: 0;
  left: 0;
  right: 0;
  bottom: 0;
  background: #000;
  z-index: 1000;
  display: flex;
  align-items: center;
  justify-content: center;
}

.scan-container {
  width: 100%;
  height: 100%;
  display: flex;
  flex-direction: column;
  
  .scan-header {
    display: flex;
    justify-content: space-between;
    padding: 16px;
    color: #fff;
    
    span {
      font-size: 16px;
    }
    
    button {
      background: none;
      border: none;
      color: #fff;
      font-size: 24px;
    }
  }
  
  .scan-area {
    flex: 1;
    position: relative;
    
    .scan-video {
      width: 100%;
      height: 100%;
      object-fit: cover;
    }
    
    .scan-frame {
      position: absolute;
      top: 50%;
      left: 50%;
      transform: translate(-50%, -50%);
      width: 200px;
      height: 100px;
      
      .corner {
        position: absolute;
        width: 20px;
        height: 20px;
        border: 3px solid var(--success-500, #16a34a);
        
        &.tl { top: 0; left: 0; border-right: none; border-bottom: none; }
        &.tr { top: 0; right: 0; border-left: none; border-bottom: none; }
        &.bl { bottom: 0; left: 0; border-right: none; border-top: none; }
        &.br { bottom: 0; right: 0; border-left: none; border-top: none; }
      }
    }
  }
  
  .scan-tip {
    padding: 16px;
    color: #fff;
    text-align: center;
    font-size: 14px;
  }
  
  .manual-input {
    padding: 16px;
    background: var(--surface, #fff);
    display: flex;
    gap: 8px;
    
    input {
      flex: 1;
      padding: 12px;
      border: 1px solid #dcdfe6;
      border-radius: 4px;
    }
    
    button {
      padding: 12px 24px;
      background: var(--brand-500, #2f6bff);
      color: #fff;
      border: none;
      border-radius: 4px;
    }
  }
}

.fade-enter-active, .fade-leave-active {
  transition: opacity 0.3s;
}

.fade-enter-from, .fade-leave-to {
  opacity: 0;
}
</style>