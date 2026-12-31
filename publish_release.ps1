# 一键发布 GitHub Release（构建 + tag + release + 上传 APK）
# 用法：
#   powershell -ExecutionPolicy Bypass -File publish_release.ps1 -Version 1.2.0 -Notes "更新内容"
# 依赖：git（凭据管理器中已保存 GitHub 账号）
param(
    [Parameter(Mandatory = $true)][string]$Version,
    [string]$Notes = ""
)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
# git 把进度写到 stderr，PowerShell5 Stop 模式会误判为异常，转发到 stdout 规避
$env:GIT_REDIRECT_STDERR = '2>&1'

if ($Version -match '^v?[0-9]+\.[0-9]+\.[0-9]+$') { $Version = $Version.TrimStart('v') } else { throw "版本号格式应为 1.2.3" }
$tag = "v$Version"

# ---------- 读取 GitHub 凭据（来自 Git Credential Manager） ----------
$credIn = Join-Path $env:TEMP 'gitcred.txt'
[System.IO.File]::WriteAllText($credIn, "protocol=https`r`nhost=github.com`r`n`r`n", [System.Text.Encoding]::ASCII)
$credLines = cmd /c "git credential fill < `"$credIn`""
Remove-Item $credIn -Force -ErrorAction SilentlyContinue
if ($LASTEXITCODE -ne 0) { throw '未找到 GitHub 凭据，请先 git push 一次完成登录' }
$token = ($credLines | Where-Object { $_ -match '^password=' }) -replace '^password=', ''
$user = ($credLines | Where-Object { $_ -match '^username=' }) -replace '^username=', ''
if ([string]::IsNullOrWhiteSpace($token)) { throw '凭据中缺少 token' }
Write-Host "[1/6] GitHub 凭据 OK (user: $user)"

# ---------- 构建 ----------
Write-Host "[2/6] 构建 APK..."
& powershell -ExecutionPolicy Bypass -File (Join-Path $root 'build_apk.ps1')
if ($LASTEXITCODE -ne 0) { throw 'build failed' }
$apk = Join-Path $root 'out\AutoSwipe.apk'
if (-not (Test-Path $apk)) { throw "APK not found: $apk" }

# ---------- 提交并推送 ----------
Write-Host "[3/6] git commit + push..."
git -C $root add -A
$hasStaged = git -C $root status --porcelain
if ($hasStaged) { git -C $root commit -m "release $tag" }
else { Write-Host "  (无待提交变更)" }
git -C $root push origin HEAD
if ($LASTEXITCODE -ne 0) { throw 'git push failed' }

# ---------- 打 tag 并推送 ----------
Write-Host "[4/6] tag $tag..."
$exists = git -C $root tag -l $tag
if (-not $exists) {
    git -C $root tag $tag
}
git -C $root push origin $tag
if ($LASTEXITCODE -ne 0) { throw 'git push tag failed' }

# ---------- 创建 Release ----------
Write-Host "[5/6] 创建 Release $tag..."
$headers = @{
    Authorization = "Bearer $token"
    Accept        = 'application/vnd.github+json'
    'User-Agent'  = 'publish_release.ps1'
}
if ([string]::IsNullOrWhiteSpace($Notes)) {
    $Notes = "自动发布 $tag"
}
$body = @{ tag_name = $tag; name = $tag; body = $Notes; draft = $false; prerelease = $false } | ConvertTo-Json
$rel = Invoke-RestMethod -Method Post -Uri "https://api.github.com/repos/$user/AutoSwipe/releases" -Headers $headers -ContentType 'application/json; charset=utf-8' -Body ([System.Text.Encoding]::UTF8.GetBytes($body))
$relId = $rel.id
Write-Host "  release id: $relId"

# ---------- 上传 APK ----------
Write-Host "[6/6] 上传 APK..."
$up = Invoke-RestMethod -Method Post `
    -Uri "https://uploads.github.com/repos/$user/AutoSwipe/releases/$relId/assets?name=AutoSwipe.apk" `
    -Headers $headers `
    -ContentType 'application/vnd.android.package-archive' `
    -InFile $apk
Write-Host "RELEASE OK"
Write-Host "  页面: $($rel.html_url)"
Write-Host "  直链: https://github.com/$user/AutoSwipe/releases/download/$tag/AutoSwipe.apk"
