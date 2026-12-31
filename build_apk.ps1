# 自动刷视频 APK 一键构建脚本
# 用法：
#   powershell -ExecutionPolicy Bypass -File build_apk.ps1            # 仅构建
#   powershell -ExecutionPolicy Bypass -File build_apk.ps1 -Install   # 构建并安装到 MuMu
#   powershell -ExecutionPolicy Bypass -File build_apk.ps1 -Install -Launch  # 构建安装并启动
# 说明：aapt2 不支持中文路径，构建在 ASCII 工作区进行，产物拷回项目 out 目录
param(
    [switch]$Install,
    [switch]$Launch
)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$out = Join-Path $root 'out'
New-Item -ItemType Directory -Force -Path $out | Out-Null

# ---------- JDK ----------
$javaExe = (Get-Command java.exe).Source
$jdk = Split-Path (Split-Path $javaExe)
$env:JAVA_HOME = $jdk
$env:PATH = "$jdk\bin;$env:PATH"
Write-Host "[1/7] JDK: $jdk"

# ---------- SDK（首次自动下载，放在 ASCII 路径） ----------
$sdk = "$env:LOCALAPPDATA\autoswipe-sdk"
if (-not (Test-Path (Join-Path $sdk '.done'))) {
    Write-Host "[2/7] 首次运行：下载 Android 构建工具（约 250MB，请耐心等待）..."
    New-Item -ItemType Directory -Force -Path "$sdk\_dl" | Out-Null
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    $btZip = "$sdk\_dl\bt.zip"
    $pfZip = "$sdk\_dl\pf.zip"
    if (-not (Test-Path $btZip)) {
        Invoke-WebRequest -Uri 'https://dl.google.com/android/repository/build-tools_r34-windows.zip' -OutFile $btZip -UseBasicParsing
    }
    if (-not (Test-Path $pfZip)) {
        Invoke-WebRequest -Uri 'https://dl.google.com/android/repository/platform-34-ext7_r03.zip' -OutFile $pfZip -UseBasicParsing
    }
    if (-not (Test-Path "$sdk\bt_x")) { Expand-Archive -Path $btZip -DestinationPath "$sdk\bt_x" -Force }
    if (-not (Test-Path "$sdk\pf_x")) { Expand-Archive -Path $pfZip -DestinationPath "$sdk\pf_x" -Force }

    $btEx = Get-ChildItem "$sdk\bt_x" -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'aapt2.exe') } | Select-Object -First 1
    if ($null -eq $btEx) { throw 'aapt2.exe not found' }
    Move-Item $btEx.FullName "$sdk\build-tools-34"

    $pfEx = Get-ChildItem "$sdk\pf_x" -Directory | Where-Object { Test-Path (Join-Path $_.FullName 'android.jar') } | Select-Object -First 1
    if ($null -eq $pfEx) { throw 'android.jar not found' }
    Move-Item $pfEx.FullName "$sdk\platform-34"

    Remove-Item "$sdk\bt_x", "$sdk\pf_x" -Recurse -Force -ErrorAction SilentlyContinue
    Set-Content (Join-Path $sdk '.done') 'ok'
}
$bt = "$sdk\build-tools-34"
$androidJar = (Get-ChildItem "$sdk\platform-34" -Recurse -Filter android.jar | Select-Object -First 1).FullName
Write-Host "[2/7] SDK ready: $bt"

# ---------- ASCII 工作区 ----------
$work = "$env:LOCALAPPDATA\autoswipe-build"
New-Item -ItemType Directory -Force -Path $work | Out-Null
Copy-Item "$root\AndroidManifest.xml" $work -Force
Remove-Item "$work\res", "$work\src" -Recurse -Force -ErrorAction SilentlyContinue
Copy-Item "$root\res" "$work\res" -Recurse -Force
Copy-Item "$root\src" "$work\src" -Recurse -Force

# ---------- 编译资源 ----------
Write-Host "[3/7] aapt2 compile/link ..."
& "$bt\aapt2.exe" compile --dir "$work\res" -o "$work\res.zip"
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }
& "$bt\aapt2.exe" link -o "$work\base.apk" -I $androidJar --manifest "$work\AndroidManifest.xml" -R "$work\res.zip" --java "$work\gen" --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

# ---------- 编译 Java ----------
Write-Host "[4/7] javac ..."
$srcFiles = @(Get-ChildItem "$work\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$srcFiles += @(Get-ChildItem "$work\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
Remove-Item "$work\classes" -Recurse -Force -ErrorAction SilentlyContinue
& "$jdk\bin\javac.exe" --release 8 -encoding UTF-8 -Xlint:-options -classpath $androidJar -d "$work\classes" @srcFiles
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }

# ---------- 转 DEX ----------
Write-Host "[5/7] d8 ..."
Remove-Item "$work\classes.jar" -Force -ErrorAction SilentlyContinue
& "$jdk\bin\jar.exe" cf "$work\classes.jar" -C "$work\classes" .
Remove-Item "$work\dex" -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path "$work\dex" | Out-Null
& java -cp "$sdk\r8-8.3.37.jar" com.android.tools.r8.D8 --release --lib $androidJar --min-api 24 --output "$work\dex" "$work\classes.jar"
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }

# ---------- 合并 dex 进 APK 并签名 ----------
Write-Host "[6/7] merge + sign ..."
Copy-Item "$work\base.apk" "$work\unsigned.apk" -Force
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open("$work\unsigned.apk", 'Update')
try {
    $entry = $zip.CreateEntry('classes.dex')
    $es = $entry.Open()
    $bytes = [System.IO.File]::ReadAllBytes("$work\dex\classes.dex")
    $es.Write($bytes, 0, $bytes.Length)
    $es.Close()
} finally { $zip.Dispose() }

& "$bt\zipalign.exe" -f -p 4 "$work\unsigned.apk" "$work\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }

$ks = Join-Path $work 'debug.keystore'
if (-not (Test-Path $ks)) {
    & "$jdk\bin\keytool.exe" -genkeypair -keystore $ks -alias autoswipe -keyalg RSA -keysize 2048 -validity 10000 -storepass autoswipe123 -keypass autoswipe123 -dname "CN=AutoSwipe,O=Auto,C=US" 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'keytool failed' }
}
$apk = "$work\AutoSwipe.apk"
& "$bt\apksigner.bat" sign --ks $ks --ks-key-alias autoswipe --ks-pass pass:autoswipe123 --key-pass pass:autoswipe123 --out $apk "$work\aligned.apk" 2>&1 | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'apksigner failed' }

Copy-Item $apk (Join-Path $out 'AutoSwipe.apk') -Force
Write-Host "[7/7] BUILD OK -> $out\AutoSwipe.apk"

# ---------- 可选：安装到 MuMu ----------
if ($Install) {
    $adb = 'C:\Program Files\Netease\MuMu\nx_main\adb.exe'
    & $adb connect 127.0.0.1:16384
    & $adb -s 127.0.0.1:16384 install -r -t (Join-Path $out 'AutoSwipe.apk')
    if ($LASTEXITCODE -ne 0) { throw 'adb install failed' }
    Write-Host 'INSTALL OK'
    if ($Launch) {
        & $adb -s 127.0.0.1:16384 shell am start -n com.autoswipe/.MainActivity
    }
}
