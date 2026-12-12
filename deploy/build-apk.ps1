# 出 Android 安装包的标准链路（一条命令跑完，避免漏步骤）：
#   1) 前端构建      cd frontend && vite build              → frontend/dist
#   2) 拷进壳        npx cap copy android                   → assets/public
#   3) 注入启动垫片  node android/scripts/inject-assets.mjs → liuguang-boot.js + index.html 标签
#   4) 编译 APK      gradlew assembleDebug
#   5) 收集产物      node android/scripts/publish-apk.mjs --dir .tmp\apk-out
#   6)（可选）上传   deploy/upload-apk.ps1 -SourceDir .tmp\apk-out
#
# 第 3 步最容易漏：漏了包里没有垫片，App 登录会报
# `Unexpected token '<', "<!doctype "... is not valid JSON`（见 docs/决策记录.md §5 第 21 条）。
#
# 用法（在仓库根目录，普通 PowerShell 即可，不需要 danger-full-access）：
#   powershell -ExecutionPolicy Bypass -File deploy/build-apk.ps1
#   powershell -ExecutionPolicy Bypass -File deploy/build-apk.ps1 -Upload
#   powershell -ExecutionPolicy Bypass -File deploy/build-apk.ps1 -SkipBuild -Upload   # 只重打包上传
#
# 前置：D:\AndroidDev 下有 jdk21 / sdk / gradle-home（脚本会自动设 JAVA_HOME 等三个变量），
#       仓库根有 node_modules（cap 的 CLI 在这里）与 android/app/build.gradle。
# 版本号：出包前自行改 android/app/build.gradle 的 versionCode / versionName；
#         项目版本号（frontend/src/version.ts 等四处）与 App 版本号是两套，互不占用。
param(
  [string]$Server = 'https://n100.tiantianyaoheshui.cn:8443',
  [string]$AndroidDev = 'D:\AndroidDev',
  [string]$OutDir = '',
  [switch]$SkipBuild,
  [switch]$Upload,
  [switch]$SkipTests
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location -LiteralPath $root
if (-not $OutDir) { $OutDir = Join-Path $root '.tmp\apk-out' }

function Step($n, $text) { Write-Host "`n[$n] $text" -ForegroundColor Cyan }
function Run($exe, [string[]]$argv, $cwd = $root) {
  Push-Location -LiteralPath $cwd
  try {
    & $exe @argv
    if ($LASTEXITCODE -ne 0) { throw "命令失败（exit $LASTEXITCODE）：$exe $($argv -join ' ')" }
  } finally { Pop-Location }
}

$node = 'C:\node\node.exe'
if (-not (Test-Path -LiteralPath $node)) { $node = (Get-Command node).Source }

foreach ($name in 'jdk21', 'sdk', 'gradle-home') {
  if (-not (Test-Path -LiteralPath (Join-Path $AndroidDev $name))) { throw "缺少 $AndroidDev\$name" }
}
$env:JAVA_HOME = Join-Path $AndroidDev 'jdk21'
$env:ANDROID_HOME = Join-Path $AndroidDev 'sdk'
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:GRADLE_USER_HOME = Join-Path $AndroidDev 'gradle-home'
# vite/esbuild 在受限沙箱下会 EPERM，临时目录指到工作区内
$env:TEMP = Join-Path $root '.tmp'
$env:TMP = $env:TEMP

if (-not $SkipBuild) {
  Step 1 '前端构建（vite build）'
  Run $node @('node_modules\vite\bin\vite.js', 'build') (Join-Path $root 'frontend')
}

Step 2 '把 dist 拷进 Android 壳（cap copy）'
Run $node @('node_modules\@capacitor\cli\bin\capacitor', 'copy', 'android')

Step 3 "注入启动垫片（服务器 $Server）"
Run $node @('android\scripts\inject-assets.mjs', '--server', $Server)
$shim = Join-Path $root 'android\app\src\main\assets\public\liuguang-boot.js'
$index = Join-Path $root 'android\app\src\main\assets\public\index.html'
if (-not (Test-Path -LiteralPath $shim)) { throw '垫片没生成，别继续打包' }
$serverLine = (Select-String -LiteralPath $shim -Pattern 'var SERVER').Line
if ($serverLine -notmatch ':\d+') { throw "垫片里的服务器地址不带端口：$serverLine" }
if (-not (Select-String -LiteralPath $index -Pattern 'data-luiguang-shim' -Quiet)) { throw 'index.html 里没有垫片标签' }
Write-Host "    垫片 OK：$($serverLine.Trim())"

Step 4 '编译 APK（gradlew assembleDebug）'
Run (Join-Path $root 'android\gradlew.bat') @('--no-daemon', 'assembleDebug') (Join-Path $root 'android')

Step 5 "收集产物到 $OutDir"
Run $node @('android\scripts\publish-apk.mjs', '--dir', $OutDir)

if ($Upload) {
  Step 6 '上传到 N100（deploy/upload-apk.ps1）'
  Run 'powershell' @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', 'deploy\upload-apk.ps1', '-SourceDir', $OutDir)
  Write-Host '    下载页：https://n100.tiantianyaoheshui.cn/download'
}

$apk = Get-ChildItem -LiteralPath $OutDir -Filter '*latest.apk' | Select-Object -First 1
if ($apk) {
  Write-Host "`n完成：$($apk.FullName)  $([math]::Round($apk.Length / 1MB, 2)) MB" -ForegroundColor Green
  Write-Host ('sha256 ' + (Get-FileHash -LiteralPath $apk.FullName -Algorithm SHA256).Hash.ToLower())
}
