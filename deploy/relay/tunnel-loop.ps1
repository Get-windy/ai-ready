# SSH 反向隧道守护循环：移动宽带公网 IP 变化/网络抖动导致 SSH 断开后，自动重连。
#
# 由 tunnel.ps1 以隐藏窗口启动；不要直接运行（前台会一直循环）。
param(
  [string]$Server = "root@120.27.207.158",
  [int]$SshPort = 2222,
  [string]$KeyPath = "$HOME/.ssh/ai-ready-ed25519",
  [int]$ProxyPort = 7890
)

$ErrorActionPreference = "Continue"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$outLog = Join-Path $here "tunnel.out.log"
$errLog = Join-Path $here "tunnel.err.log"
$sshPidFile = Join-Path $here "tunnel.ssh.pid"

$sshArgs = @(
  "-N",
  "-p", "$SshPort",
  "-i", $KeyPath,
  "-o", "ExitOnForwardFailure=yes",
  # 移动宽带换 IP 时连接会断；这两个参数让它更快感知并退出，交给循环重连
  "-o", "ServerAliveInterval=15",
  "-o", "ServerAliveCountMax=2",
  "-R", "127.0.0.1:${ProxyPort}:127.0.0.1:${ProxyPort}",
  $Server
)

while ($true) {
  try {
    $p = Start-Process -FilePath "ssh" -ArgumentList $sshArgs -WindowStyle Hidden `
      -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru
    $p.Id | Set-Content -Encoding ascii $sshPidFile
    $p.WaitForExit()
  } catch {
    # ssh 启动失败（缺 key / 网络不可达）也继续循环，等网络恢复
  }
  Start-Sleep -Seconds 5
}
