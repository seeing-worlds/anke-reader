<#
  把当前提交导出成一个「无父提交」的源码快照，推到公开仓库。
  公开仓库只保留单条提交（不暴露开发历史），本地仓库照旧。

  用法：
    powershell -ExecutionPolicy Bypass -File tools\publish.ps1
    powershell -ExecutionPolicy Bypass -File tools\publish.ps1 -DryRun
    powershell -ExecutionPolicy Bypass -File tools\publish.ps1 -Message "v1.7.9"
#>
param(
  [string]$Remote = "origin",
  [string]$Branch = "main",
  [string]$Message = "",
  [switch]$DryRun
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

$dirty = git status --porcelain
if ($dirty) {
  Write-Output "[x] 工作区还有未提交的改动，先 commit 再发快照："
  Write-Output $dirty
  exit 1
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