# 把本地出包目录里的 APK 与 版本记录.txt 传到 N100 的 apk 目录，
# 直接覆盖 /download 下同名文件。NAS 不再参与分发（见 docs/决策记录.md §10 2026-11-28 条）。
#
# 用法（在仓库根目录）：
#   pwsh -File deploy/upload-apk.ps1 -SourceDir D:\留光\.tmp\apk-out
#   pwsh -File deploy/upload-apk.ps1 -SourceDir D:\留光\.tmp\apk-out -DryRun
#
# 传完即生效：Caddy 用 handle_path /download/* 直接出这个目录里的文件，
# 不需要重建容器，也不用发网页版。下载页的版本/大小/日期会自己跟着变。
param(
  [Parameter(Mandatory = $true, Position = 0)][string]$SourceDir,
  [string]$HostName = 'lumo@192.168.31.26',
  [string]$KeyPath = "$env:USERPROFILE\.ssh\id_ed25519_n100",
  [string]$RemoteDir = '/home/lumo/lumo-data/apk',
  [switch]$DryRun,
  # 目录里只有裸包（如 app-debug.apk）时，额外把它复制一份成 liuguang-latest.apk
  [switch]$AsLatest
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path -LiteralPath $SourceDir -PathType Container)) {
  throw "目录不存在：$SourceDir"
}
$dir = (Resolve-Path -LiteralPath $SourceDir).Path

$apks = @(Get-ChildItem -LiteralPath $dir -Filter *.apk -File)
if ($apks.Count -eq 0) { throw "$dir 里没有 .apk 文件" }
$log = Join-Path $dir '版本记录.txt'

$sshArgs = @('-o', 'BatchMode=yes', '-o', 'ConnectTimeout=10')
if (Test-Path -LiteralPath $KeyPath) {
  $sshArgs += @('-i', $KeyPath, '-o', 'IdentitiesOnly=yes')
}
$scpArgs = @('-o', 'BatchMode=yes', '-o', 'ConnectTimeout=10')
if (Test-Path -LiteralPath $KeyPath) {
  $scpArgs += @('-i', $KeyPath, '-o', 'IdentitiesOnly=yes')
}

Write-Host "→ $dir"
foreach ($f in $apks) { Write-Host ("   {0}（{1} 字节）" -f $f.Name, $f.Length) }
if (Test-Path -LiteralPath $log) { Write-Host '   版本记录.txt' }

if ($DryRun) {
  Write-Host '（-DryRun：没有传）'
  return
}

# 先传到隐藏的临时名，再在服务器上 mv 到目标名。
# mv 是同目录原子操作：正在下载的人不会读到半个文件。
function Send-One {
  param([string]$LocalFile, [string]$Name)
  & scp.exe @scpArgs -- $LocalFile "${HostName}:$RemoteDir/.uploading.tmp"
  if ($LASTEXITCODE -ne 0) { throw "scp 失败：$Name" }
  & ssh.exe @sshArgs $HostName "mv -f '$RemoteDir/.uploading.tmp' '$RemoteDir/$Name' && chmod 644 '$RemoteDir/$Name'"
  if ($LASTEXITCODE -ne 0) { throw "服务器替换失败：$Name" }
}

foreach ($f in $apks) {
  Write-Host "   传 $($f.Name)"
  Send-One -LocalFile $f.FullName -Name $f.Name
}
if (Test-Path -LiteralPath $log) {
  Write-Host '   传 版本记录.txt'
  Send-One -LocalFile $log -Name '版本记录.txt'
}

# 下载页的按钮固定指向 liuguang-latest.apk，没有它就等于没换包。
$hasLatest = @($apks | Where-Object { $_.Name -eq 'liuguang-latest.apk' }).Count -gt 0
if (-not $hasLatest) {
  if ($AsLatest) {
    if ($apks.Count -ne 1) {
      throw '目录里有多个 APK 又没有 liuguang-latest.apk，不知道该把哪个设成最新包'
    }
    $name = $apks[0].Name
    & ssh.exe @sshArgs $HostName "cp -f '$RemoteDir/$name' '$RemoteDir/liuguang-latest.apk' && chmod 644 '$RemoteDir/liuguang-latest.apk'"
    if ($LASTEXITCODE -ne 0) { throw '设置 liuguang-latest.apk 失败' }
    Write-Host "   已把 $name 复制为 liuguang-latest.apk"
  }
  else {
    Write-Warning '目录里没有 liuguang-latest.apk：下载页按钮仍指向旧包；如果这就是新包，加 -AsLatest 重跑。'
  }
}

Write-Host ''
& ssh.exe @sshArgs $HostName "ls -l '$RemoteDir'"
Write-Host ''
Write-Host '下载页：https://n100.tiantianyaoheshui.cn/download'
Write-Host '安装包：https://n100.tiantianyaoheshui.cn/download/liuguang-latest.apk'
