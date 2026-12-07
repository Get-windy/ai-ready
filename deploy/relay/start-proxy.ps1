# 启动本地出口转发：Docker Desktop 里的 CONNECT 代理 + SSH 反向隧道。
#
# 链路：
#   sync-engine --HTTPS_PROXY--> 172.17.0.1:7890（生产 socat）
#     -> 生产 127.0.0.1:7890（SSH -R）
#     -> 本机 127.0.0.1:7890（本代理）-> 本地出口 -> ql361
#
# 健康检查：http://127.0.0.1:7891/health
param(
  [switch]$SkipTunnel
)

$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path

# 登录自启时 Docker Desktop 可能还没就绪：先等它（最多 120 秒）
$dockerReady = $false
for ($i = 0; $i -lt 60; $i++) {
  docker info *> $null
  if ($LASTEXITCODE -eq 0) { $dockerReady = $true; break }
  Start-Sleep -Seconds 2
}
if (-not $dockerReady) {
  throw "Docker Desktop 在 120 秒内仍未就绪，无法启动本地中转"
}

Push-Location (Join-Path $here "proxy")
try {
  Write-Host "==> docker compose up -d --build"
  docker compose up -d --build
  if ($LASTEXITCODE -ne 0) { throw "docker compose up 失败（exit=$LASTEXITCODE）" }
  docker compose ps
} finally {
  Pop-Location
}

if (-not $SkipTunnel) {
  Write-Host "==> 启动 SSH 反向隧道"
  & (Join-Path $here "tunnel.ps1")
}

Write-Host ""
Write-Host "本地出口转发已启动："
Write-Host "  代理     127.0.0.1:7890（只允许 .ql361.com / ql361.com）"
Write-Host "  健康检查 http://127.0.0.1:7891/health"
Write-Host "  隧道     remote 127.0.0.1:7890 -> 本地 127.0.0.1:7890"
