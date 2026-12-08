<#
  把当前提交导出成一个「无父提交」的源码快照，推到公开仓库。
  公开仓库只保留单条提交（不暴露开发历史），本地仓库照旧。

  用法：
    powershell -ExecutionPolicy Bypass -File tools\release\publish.ps1
    powershell -ExecutionPolicy Bypass -File tools\release\publish.ps1 -DryRun
    powershell -ExecutionPolicy Bypass -File tools\release\publish.ps1 -Message "v1.7.9"
#>
param(
  [string]$Remote = "origin",
  [string]$Branch = "main",
  [string]$Message = "",
  [switch]$DryRun
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
Set-Location $root

$dirty = git status --porcelain
if ($dirty) {
  Write-Output "[x] 工作区还有未提交的改动，先 commit 再发快照："
  Write-Output $dirty
  exit 1
}

# ---------------------------------------------------------------- 发布守卫
# 防止把调试面 / 临时产物 / 凭据推上公开仓库
$gradle = Get-Content (Join-Path $root "android/app/build.gradle.kts") -Raw
if ($gradle -notmatch 'DIAG_SERVER\",\s*\"false') {
  Write-Output "[x] release 的 DIAG_SERVER 不是 false，调试服务会被打进发布包，拒绝发布"
  exit 1
}
$trackedBad = git ls-files | Where-Object { $_ -match '\.(apk|zip|jks|log|ab)$' -or $_ -match 'keystore/' }
if ($trackedBad) {
  Write-Output "[x] 跟踪文件里有不该发布的文件："
  $trackedBad | ForEach-Object { Write-Output ("    " + $_) }
  exit 1
}
$apk = Join-Path $root "android/app/build/outputs/apk/release/app-release.apk"
if (Test-Path $apk) {
  Add-Type -AssemblyName System.IO.Compression.FileSystem
  $hasDiag = $false
  $zip = [System.IO.Compression.ZipFile]::OpenRead($apk)
  try {
    foreach ($e in $zip.Entries) {
      if ($e.FullName -notlike 'classes*.dex') { continue }
      $ms = New-Object System.IO.MemoryStream
      $s = $e.Open(); $s.CopyTo($ms); $s.Close()
      $bytes = $ms.ToArray()
      $pat = [System.Text.Encoding]::ASCII.GetBytes('DiagServerImpl')
      for ($i = 0; $i -le $bytes.Length - $pat.Length; $i++) {
        if ($bytes[$i] -eq $pat[0] -and [System.Text.Encoding]::ASCII.GetString($bytes, $i, $pat.Length) -eq 'DiagServerImpl') { $hasDiag = $true; break }
      }
      if ($hasDiag) { break }
    }
  } finally { $zip.Dispose() }
  if ($hasDiag) { Write-Output "[x] release APK 里出现了 DiagServerImpl，拒绝发布"; exit 1 }
  Write-Output "[ok] release APK 不含调试服务"
} else {
  Write-Output "[!] 没找到 release APK，跳过 dex 检查"
}

if (-not $Message) { $Message = "源码快照 " + (Get-Date -Format "yyyy-MM-dd") }

$tree = (git rev-parse "HEAD^{tree}").Trim()
$commit = ($Message | git commit-tree $tree).Trim()
Write-Output ("快照提交: " + $commit)
Write-Output ("文件数: " + (git ls-tree -r --name-only $commit | Measure-Object).Count)

if ($DryRun) {
  Write-Output "[dry-run] 未推送。确认后去掉 -DryRun 再跑一次。"
  exit 0
}

git push --force $Remote ("{0}:refs/heads/{1}" -f $commit, $Branch)
Write-Output ("[ok] 已推送到 " + $Remote + "/" + $Branch + "（公开仓库只有这一条提交）")