# 一条命令跑完所有静态检查与单测：前端语法 + 前端纯逻辑测试 + Kotlin 单测
# 用法: powershell -ExecutionPolicy Bypass -File tools\check.ps1
$ErrorActionPreference = "Continue"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$fail = 0

Write-Output "== 1/3 前端语法 =="
foreach ($f in @("web/core.js", "web/app.js")) {
  node --check $f
  if ($LASTEXITCODE -ne 0) { Write-Output ("  [x] " + $f); $fail = 1 } else { Write-Output ("  [ok] " + $f) }
}

Write-Output "== 2/3 前端逻辑测试 =="
$out = (node --test --test-reporter=tap "web/tests/*.test.mjs" 2>&1) -join "`n"
$ok = ([regex]::Matches($out, "(?m)^ok ")).Count
$bad = ([regex]::Matches($out, "(?m)^not ok ")).Count
Write-Output ("  通过 " + $ok + " / 失败 " + $bad)
if ($bad -gt 0 -or $LASTEXITCODE -ne 0) { $fail = 1; Write-Output $out }

Write-Output "== 3/3 Kotlin 单测 =="
& cmd /c "android\build-apk.bat :app:testDebugUnitTest" 2>&1 | Select-String -Pattern "BUILD|error:|FAILED" | Select-Object -Last 2 | ForEach-Object { Write-Output ("  " + $_.Line) }
if ($LASTEXITCODE -ne 0) { $fail = 1 }

$sum = 0
Get-ChildItem "android/app/build/test-results/testDebugUnitTest" -Filter *.xml -ErrorAction SilentlyContinue | ForEach-Object {
  [xml]$x = Get-Content $_.FullName
  $sum += [int]$x.testsuite.tests
  if ([int]$x.testsuite.failures -gt 0 -or [int]$x.testsuite.errors -gt 0) { Write-Output ("  [x] " + $x.testsuite.name); $fail = 1 }
}
Write-Output ("  Kotlin 用例: " + $sum)

if ($fail -ne 0) { Write-Output "== 有问题，见上 =="; exit 1 }
Write-Output "== 全部通过 =="
