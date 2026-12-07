# 启动 SSH 反向隧道：生产 host 127.0.0.1:7890 -> 本机 127.0.0.1:7890（本地 CONNECT 代理）。
#
# 只有这一条反向隧道，不再有 DB/API/control 的 -L/-R。
# 生产侧 socat（ai-ready-onprem-proxy-relay.service）再把 172.17.0.1:7890
# 桥到 127.0.0.1:7890，供 sync-engine 容器用 HTTPS_PROXY 访问。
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
$outLog = Join-Path $here "tunnel.out.log"
$errLog = Join-Path $here "tunnel.err.log"

# 已有 pid 且进程存活，则要求先停，避免同端口重复 -R 冲突
if (Test-Path $pidFile) {
  $old = (Get-Content $pidFile -ErrorAction SilentlyContinue | Select-Object -First 1)
  if ($old -and (Get-Process -Id $old -ErrorAction SilentlyContinue)) {
    throw "隧道已在运行 (pid=$old)。先执行 .\stop-proxy.ps1 再启动。"
  }
  Remove-Item $pidFile -ErrorAction SilentlyContinue
}

# 恢复可能残留的日志，避免 Redirect 报文件占用
Remove-Item $outLog, $errLog -Force -ErrorAction SilentlyContinue

$sshArgs = @(
  "-N",
  "-p", "$SshPort",
  "-i", $KeyPath,
  "-o", "ExitOnForwardFailure=yes",
  "-o", "ServerAliveInterval=30",
  "-o", "ServerAliveCountMax=3",
  "-R", "127.0.0.1:${ProxyPort}:127.0.0.1:${ProxyPort}",
  $Server
)

$p = Start-Process -FilePath "ssh" -ArgumentList $sshArgs -WindowStyle Hidden `
  -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru
$p.Id | Set-Content -Encoding ascii $pidFile

Start-Sleep -Seconds 2
if ($p.HasExited) {
  Remove-Item $pidFile -ErrorAction SilentlyContinue
  throw "隧道启动失败（ssh 已退出，exit=$($p.ExitCode)），查看 $errLog"
}

Write-Host "隧道已启动 pid=$($p.Id)：remote 127.0.0.1:${ProxyPort} -> 本地 127.0.0.1:${ProxyPort}"
