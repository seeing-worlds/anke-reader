param(
  [int]$Port = 7788
)
# 一键体检：构建 debug 包 -> 装到设备 -> 开调试服务 -> 跑 selftest
# 用法: powershell -ExecutionPolicy Bypass -File tools\release\smoke.ps1
$ErrorActionPreference = "Continue"
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location $root

Write-Output "== 1/5 构建 debug 包 =="
& cmd /c "android\build-apk.bat :app:assembleDebug" 2>&1 | Select-String -Pattern "BUILD|error" | Select-Object -Last 3

Write-Output "== 2/5 找设备 =="
# adb 位置：ANKE_ADB 环境变量 > PATH > 常见 SDK 路径（避免把某台机器的绝对路径写进仓库）
if ($env:ANKE_ADB) { $adb = $env:ANKE_ADB }
elseif (Get-Command adb -ErrorAction SilentlyContinue) { $adb = (Get-Command adb).Source }
elseif ($env:ANDROID_HOME -and (Test-Path "$env:ANDROID_HOME\platform-tools\adb.exe")) { $adb = "$env:ANDROID_HOME\platform-tools\adb.exe" }
elseif ($env:ANDROID_SDK_ROOT -and (Test-Path "$env:ANDROID_SDK_ROOT\platform-tools\adb.exe")) { $adb = "$env:ANDROID_SDK_ROOT\platform-tools\adb.exe" }
else { Write-Output "[x] 找不到 adb：设置 ANKE_ADB 或把 platform-tools 加进 PATH"; exit 1 }
if (-not (Test-Path $adb)) { $adb = "adb" }
& $adb start-server | Out-Null
$dev = (& $adb devices | Select-String "device$" | Select-Object -First 1)
if (-not $dev) {
  $hit = (& $adb mdns services 2>&1) | Where-Object { $_ -match "_adb-tls-connect" } | Select-Object -First 1
  if ($hit) {
    $addr = ($hit -split "\s+")[-1]
    & $adb connect $addr | Out-Null
    $dev = (& $adb devices | Select-String "device$" | Select-Object -First 1)
  }
}
if (-not $dev) { Write-Output "[x] 没找到设备（adb devices 为空），先连上再跑"; exit 1 }
$serial = ($dev -split "\s+")[0]
Write-Output ("   设备: " + $serial)

Write-Output "== 3/5 安装 debug 包 =="
& $adb -s $serial install -r "android\app\build\outputs\apk\debug\app-debug.apk" 2>&1 | Select-Object -Last 2
& $adb -s $serial shell am force-stop com.anke.reader | Out-Null
& $adb -s $serial shell am start -n com.anke.reader/.MainActivity | Out-Null
Start-Sleep -Seconds 6

Write-Output "== 4/5 端口转发 =="
& $adb -s $serial forward "tcp:$Port" "tcp:$Port" | Out-Null

Write-Output "== 5/5 selftest =="
try {
  $r = Invoke-WebRequest -Uri ("http://127.0.0.1:" + $Port + "/debug/selftest") -Method POST -Headers @{ 'X-Anke-Debug' = '1' } -UseBasicParsing -TimeoutSec 120
  $j = $r.Content | ConvertFrom-Json
  Write-Output ("   通过 " + $j.pass + " / 失败 " + $j.fail + " / ok=" + $j.ok)
  foreach ($it in $j.items) {
    if ($it.ok -eq $false) {
      Write-Output ("   [x] " + $it.title + "  " + ($it.checks | ConvertTo-Json -Compress))
    }
  }
} catch {
  Write-Output ("[x] 调不到调试服务: " + $_.Exception.Message)
  Write-Output "    确认装的是 debug 包，并且 app 在前台跑着"
  exit 1
}
Write-Output "== 完成 =="
