# 注册「登录自启」任务：PC 登录后自动启动本地中转（Docker 代理 + SSH 隧道）。
#
# 目的：远端「本地中转同步」开关只负责让引擎走不走中转；本地服务必须先在 PC 上起来。
# 登录自启后，只要 PC 开着且 Docker Desktop 在运行，远端启用中转即可直接使用。
#
# 运行一次即可（需要当前用户有权限注册计划任务）：
#   powershell -ExecutionPolicy Bypass -File .\register-autostart.ps1
$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$script = Join-Path $here "start-proxy.ps1"
$taskName = "AI-Ready-Local-Relay"

$action = New-ScheduledTaskAction -Execute "powershell.exe" `
  -Argument "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$script`""
$trigger = New-ScheduledTaskTrigger -AtLogOn
$settings = New-ScheduledTaskSettingsSet `
  -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable

Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger `
  -Settings $settings -Force | Out-Null

Write-Host "已注册登录自启任务：$taskName"
Write-Host "现在立即启动一次："
Start-ScheduledTask -TaskName $taskName
Write-Host "启动完成（Docker 未就绪时脚本会自动等待最多 120 秒）"
