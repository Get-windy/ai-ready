# 停止本地控制代理。
$ErrorActionPreference = "SilentlyContinue"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$pidFile = Join-Path $here "supervisor.pid"
if (Test-Path $pidFile) {
  $procId = Get-Content $pidFile
  Stop-Process -Id $procId -Force -ErrorAction SilentlyContinue
  Remove-Item $pidFile -Force -ErrorAction SilentlyContinue
}
Write-Host "控制代理已停止"
