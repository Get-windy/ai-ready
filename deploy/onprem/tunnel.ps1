# 建立方案 A/B 需要的三条出站隧道（不开放任何入站端口）：
#   -L 127.0.0.1:15432:127.0.0.1:5432   本地引擎 -> 生产 PostgreSQL
#   -R 127.0.0.1:9810:127.0.0.1:9800    生产 host <- 本地引擎 API
#   -R 127.0.0.1:9811:127.0.0.1:9801    生产 host <- 本地控制代理（启停容器）
#
# ⚠️ 远端用 9810/9811 而不是 9800/9801：生产 sync-engine 容器自己占用 host
#    127.0.0.1:9800；两种执行端要能随时切换，隧道不能和它抢端口。
#    生产侧 socat 再把 172.17.0.1:9800/9801 桥到 127.0.0.1:9810/9811。
#
# 前置：生产 sync-engine 容器已停止（否则远端 127.0.0.1:9800 被占用，
#       ExitOnForwardFailure=yes 会让本脚本直接失败，而不是静默半通）。
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File .\tunnel.ps1
#   powershell -ExecutionPolicy Bypass -File .\stop.ps1   # 停止隧道
param(
  [string]$Server = "root@120.27.207.158",
  [int]$SshPort = 2222,
  [string]$KeyPath = "$HOME/.ssh/ai-ready-ed25519",
  [int]$DbPort = 15432,
  [int]$ApiPort = 9800,
  [int]$ControlPort = 9801,
  [int]$RemoteApiPort = 9810,
  [int]$RemoteControlPort = 9811
)

$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$pidFile = Join-Path $here "tunnel.pid"
$outLog = Join-Path $here "tunnel.out.log"
$errLog = Join-Path $here "tunnel.err.log"

if (Test-Path $pidFile) {
  $old = Get-Content $pidFile -ErrorAction SilentlyContinue
  if ($old -and (Get-Process -Id $old -ErrorAction SilentlyContinue)) {
    throw "隧道已在运行 (pid=$old)。先执行 stop.ps1。"
  }
}

$sshArgs = @(
  "-N",
  "-p", "$SshPort",
  "-i", $KeyPath,
  "-o", "ExitOnForwardFailure=yes",
  "-o", "ServerAliveInterval=30",
  "-o", "ServerAliveCountMax=3",
  "-L", "127.0.0.1:${DbPort}:127.0.0.1:5432",
  "-R", "127.0.0.1:${RemoteApiPort}:127.0.0.1:${ApiPort}",
  "-R", "127.0.0.1:${RemoteControlPort}:127.0.0.1:${ControlPort}",
  $Server
)

$p = Start-Process -FilePath "ssh" -ArgumentList $sshArgs -NoNewWindow `
  -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru
$p.Id | Set-Content -Encoding ascii $pidFile

Start-Sleep -Seconds 2
if ($p.HasExited) {
  Remove-Item $pidFile -ErrorAction SilentlyContinue
  throw "隧道启动失败，查看 $errLog（最常见原因：生产 9810/9811 仍被占用）"
}
Write-Host "隧道已启动 pid=$($p.Id)  DB=127.0.0.1:${DbPort}  API=remote:${RemoteApiPort}->本地:${ApiPort}  CTRL=remote:${RemoteControlPort}->本地:${ControlPort}"
