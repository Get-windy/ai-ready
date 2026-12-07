# 停止本地同步节点：容器 -> 隧道 -> 控制代理。
$ErrorActionPreference = "SilentlyContinue"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path

Push-Location $here
docker compose --env-file .env -f docker-compose.yml down
Pop-Location

$tunnelPid = Join-Path $here "tunnel.pid"
if (Test-Path $tunnelPid) {
  $procId = Get-Content $tunnelPid
  Stop-Process -Id $procId -Force -ErrorAction SilentlyContinue
  Remove-Item $tunnelPid -Force -ErrorAction SilentlyContinue
}

& (Join-Path $here "stop-supervisor.ps1")
Write-Host "本地同步节点已停止"
