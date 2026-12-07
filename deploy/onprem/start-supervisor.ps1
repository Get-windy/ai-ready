# 启动本地控制代理（生产端「启动/停止同步」靠它真正启停容器）。
# 代理只监听 127.0.0.1:9801，必须通过 SSH 反向隧道访问。
$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$pidFile = Join-Path $here "supervisor.pid"
$outLog = Join-Path $here "supervisor.out.log"
$errLog = Join-Path $here "supervisor.err.log"

if (Test-Path $pidFile) {
  $old = Get-Content $pidFile -ErrorAction SilentlyContinue
  if ($old -and (Get-Process -Id $old -ErrorAction SilentlyContinue)) {
    Write-Host "控制代理已在运行 pid=$old"
    exit 0
  }
}

$p = Start-Process -FilePath "python" -ArgumentList "supervisor.py" -WorkingDirectory $here `
  -NoNewWindow -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru
$p.Id | Set-Content -Encoding ascii $pidFile

Start-Sleep -Seconds 1
if ($p.HasExited) {
  Remove-Item $pidFile -ErrorAction SilentlyContinue
  throw "控制代理启动失败，查看 $errLog"
}
Write-Host "控制代理已启动 pid=$($p.Id)  http://127.0.0.1:9801"
