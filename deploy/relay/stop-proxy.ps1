# 停止本地出口转发：先杀 SSH 反向隧道，再停 Docker 容器。
#
# 只处理本目录的 tunnel.pid 与 proxy/ 下的 compose 服务，
# 不再调用 supervisor / 本地引擎等旧脚本。
$ErrorActionPreference = "SilentlyContinue"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path

# 1. 反向隧道
$tunnelPid = Join-Path $here "tunnel.pid"
if (Test-Path $tunnelPid) {
  $procId = (Get-Content $tunnelPid | Select-Object -First 1)
  if ($procId) {
    Stop-Process -Id $procId -Force -ErrorAction SilentlyContinue
    Write-Host "已停止隧道 pid=$procId"
  }
  Remove-Item $tunnelPid -Force -ErrorAction SilentlyContinue
} else {
  Write-Host "没有 tunnel.pid，跳过隧道停止"
}

# 2. 容器
Push-Location (Join-Path $here "proxy")
try {
  docker compose down
} finally {
  Pop-Location
}

Write-Host "本地出口转发（容器 + 隧道）已停止"
