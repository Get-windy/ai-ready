# 启动本地无状态同步节点（方案 B）。
#
# 默认只启动：控制代理 + SSH 隧道，不启动 sync-engine 容器。
# 容器由生产端「启动同步」通过控制代理拉起；需要本地先验证时加 -StartEngine。
#
# 前置：
#   1. 生产 sync-engine 容器已停止、backend 已切到本节点
#   2. 本目录 .env 已填好生产库口令、SYNC_CRED_KEY、ONPREM_CONTROL_TOKEN
#   3. 本地镜像 ai-ready-sync-engine:0.6.35 已存在
param(
  [switch]$StartEngine
)
$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path

& (Join-Path $here "start-supervisor.ps1")
& (Join-Path $here "tunnel.ps1")

if ($StartEngine) {
  Push-Location $here
  try {
    docker compose --env-file .env -f docker-compose.yml up -d
    docker compose --env-file .env -f docker-compose.yml ps
  } finally {
    Pop-Location
  }
}

Write-Host "本地节点已就绪：控制代理 127.0.0.1:9801，隧道 9800/9801"
