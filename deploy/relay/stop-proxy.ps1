# 停止本地出口转发：先停 SSH 隧道守护/当前 ssh，再停 Docker 容器。
#
# 只处理本目录的 tunnel.pid / tunnel.ssh.pid 与 proxy/ 下的 compose 服务。
$ErrorActionPreference = "SilentlyContinue"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path

# 1. 隧道守护（tunnel-loop）与当前 ssh
$loopPidFile = Join-Path $here "tunnel.pid"
$sshPidFile = Join-Path $here "tunnel.ssh.pid"
foreach ($file in @($loopPidFile, $sshPidFile)) {
  if (Test-Path $file) {
    $procId = (Get-Content $file | Select-Object -First 1)
    if ($procId) {
      # /T 连子进程一起杀：守护进程被杀后，正在跑的 ssh 不能留下来占 7890
      & taskkill.exe /PID $procId /T /F 2>$null | Out-Null
      Stop-Process -Id $procId -Force -ErrorAction SilentlyContinue
    }
    Remove-Item $file -Force -ErrorAction SilentlyContinue
  }
}

# 2. 容器
Push-Location (Join-Path $here "proxy")
try {
  docker compose down
} finally {
  Pop-Location
}

Write-Host "本地出口转发（容器 + 隧道守护）已停止"
