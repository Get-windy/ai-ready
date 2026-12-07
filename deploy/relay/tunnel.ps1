# 启动 SSH 反向隧道（带自动重连）：生产 host 127.0.0.1:7890 -> 本机 127.0.0.1:7890。
#
# 只有这一条反向隧道。本地是移动宽带、公网 IP 会变，所以真正的 SSH 连接交给
# tunnel-loop.ps1 循环：连接一断，5 秒后自动重连，不需要手工重启。
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File .\tunnel.ps1
#   powershell -ExecutionPolicy Bypass -File .\stop-proxy.ps1   # 停止隧道 + 容器
param(
  [string]$Server = "root@120.27.207.158",
  [int]$SshPort = 2222,
  [string]$KeyPath = "$HOME/.ssh/ai-ready-ed25519",
  [int]$ProxyPort = 7890
)

$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$pidFile = Join-Path $here "tunnel.pid"
$sshPidFile = Join-Path $here "tunnel.ssh.pid"

# 已有守护进程存活，则要求先停，避免同端口重复 -R 冲突
if (Test-Path $pidFile) {
  $old = (Get-Content $pidFile -ErrorAction SilentlyContinue | Select-Object -First 1)
  if ($old -and (Get-Process -Id $old -ErrorAction SilentlyContinue)) {
    throw "隧道守护已在运行 (pid=$old)。先执行 .\stop-proxy.ps1 再启动。"
  }
  Remove-Item $pidFile -ErrorAction SilentlyContinue
}

$loopScript = Join-Path $here "tunnel-loop.ps1"
if (-not (Test-Path $loopScript)) {
  throw "缺少 $loopScript"
}

$loopArgs = @(
  "-NoProfile",
  "-ExecutionPolicy", "Bypass",
  "-File", $loopScript,
  "-Server", $Server,
  "-SshPort", "$SshPort",
  "-KeyPath", $KeyPath,
  "-ProxyPort", "$ProxyPort"
)
$p = Start-Process -FilePath "powershell.exe" -ArgumentList $loopArgs -WindowStyle Hidden -PassThru
$p.Id | Set-Content -Encoding ascii $pidFile

Start-Sleep -Seconds 3
if ($p.HasExited) {
  Remove-Item $pidFile -ErrorAction SilentlyContinue
  throw "隧道守护启动失败（powershell 已退出）。查看 $sshPidFile 对应的 ssh 日志。"
}

Write-Host "隧道守护已启动 pid=$($p.Id)：remote 127.0.0.1:${ProxyPort} -> 本地 127.0.0.1:${ProxyPort}"
Write-Host "（本地公网 IP 变化时，守护进程会自动重连；当前 ssh pid 见 tunnel.ssh.pid）"
