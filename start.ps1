<#
  start.ps1 — 「留光」开发环境一键启停

  用法（在 D:\留光 下）：
    .\start.ps1              启动前后端（已经在跑的端口会跳过，不重复启动）
    .\start.ps1 -Restart     先停再启
    .\start.ps1 -Stop        停止前后端
    .\start.ps1 -Status      只看当前状态，不做任何改动

  做的事：
    - 后端 .venv 里的 uvicorn，--host 0.0.0.0 --port 8000（外部能否连进来由防火墙按来源决定）
    - 前端直接用 node 跑 vite（vite.config.ts 里已经是 host: true，监听全部网卡）
    - 日志写到 D:\留光\logs\，每次启动覆盖上一次
    - 起完做健康检查，并把可用的访问地址列出来

  注意：两个服务都是独立后台进程，关掉这个窗口不影响；停服务用 .\start.ps1 -Stop
#>
[CmdletBinding()]
param(
    [switch]$Stop,
    [switch]$Restart,
    [switch]$Status
)

$ErrorActionPreference = 'Stop'

$Root      = Split-Path -Parent $MyInvocation.MyCommand.Path
$Backend   = Join-Path $Root 'backend'
$Frontend  = Join-Path $Root 'frontend'
$LogDir    = Join-Path $Root 'logs'
$Python    = Join-Path $Backend '.venv\Scripts\python.exe'
$BackPort  = 8000
$FrontPort = 5173

function Write-Step([string]$Msg)   { Write-Host "  $Msg" -ForegroundColor DarkGray }
function Write-Ok([string]$Msg)     { Write-Host "  $Msg" -ForegroundColor Green }
function Write-Warn2([string]$Msg)  { Write-Host "  $Msg" -ForegroundColor Yellow }
function Write-Bad([string]$Msg)    { Write-Host "  $Msg" -ForegroundColor Red }

# 返回占用该端口（LISTENING）的进程 PID，没有则返回 $null
function Get-PortOwner([int]$Port) {
    $pattern = '[:.]' + $Port + '\s'
    foreach ($line in (& netstat.exe -ano -p TCP)) {
        if ($line -match 'LISTENING' -and $line -match $pattern -and $line -match 'LISTENING\s+(\d+)\s*$') {
            return [int]$Matches[1]
        }
    }
    return $null
}

function Stop-ListenPort([int]$Port, [string]$Name, [string]$CmdLike = '') {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'

    $ownerPid = Get-PortOwner $Port
    $killed   = @()

    if ($ownerPid) {
        & taskkill.exe /PID $ownerPid /T /F 2>&1 | Out-Null
        $killed += $ownerPid
        Start-Sleep -Milliseconds 600
    }

    # uvicorn --reload / vite 的子进程会继承监听套接字，netstat 上显示的 PID 可能已经退出，
    # 这时按命令行把它真正的子进程找出来再杀一次。
    if (Get-PortOwner $Port) {
        $cimFilters = @()
        if ($ownerPid) { $cimFilters += "CommandLine LIKE '%parent_pid=$ownerPid%'" }
        if ($CmdLike)  { $cimFilters += "CommandLine LIKE '%$CmdLike%'" }
        foreach ($filter in $cimFilters) {
            $targets = Get-CimInstance Win32_Process -Filter $filter -ErrorAction SilentlyContinue
            foreach ($t in $targets) {
                if ($t.ProcessId -eq $PID) { continue }
                & taskkill.exe /PID $t.ProcessId /T /F 2>&1 | Out-Null
                $killed += $t.ProcessId
            }
            Start-Sleep -Milliseconds 600
            if (-not (Get-PortOwner $Port)) { break }
        }
    }

    $ErrorActionPreference = $prev

    if (Get-PortOwner $Port) {
        Write-Bad "$Name 停止失败，还有进程占着 :$Port"
    } elseif ($killed.Count -gt 0) {
        Write-Warn2 "$Name 已停止（PID $($killed -join ', ')）"
    } else {
        Write-Step "$Name :$Port 本来就没在跑"
    }
}

# 端口空着却残留了上次的子进程时，先清掉，避免占着数据库/文件锁
function Clear-Orphans([string]$CmdLike, [string]$Name) {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    $targets = Get-CimInstance Win32_Process -Filter "CommandLine LIKE '%$CmdLike%'" -ErrorAction SilentlyContinue
    $count = 0
    foreach ($t in $targets) {
        if ($t.ProcessId -eq $PID) { continue }
        & taskkill.exe /PID $t.ProcessId /T /F 2>&1 | Out-Null
        $count++
    }
    $ErrorActionPreference = $prev
    if ($count -gt 0) { Write-Step "清掉 $Name 的残留进程 $count 个" }
}

function Wait-Url([string]$Url, [int]$TimeoutSec = 90) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        try {
            $resp = Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec 3
            if ($resp.StatusCode -ge 200 -and $resp.StatusCode -lt 500) { return $true }
        } catch { }
        Start-Sleep -Milliseconds 700
    }
    return $false
}

function Show-LogTail([string]$Path, [int]$Lines = 15) {
    if (Test-Path $Path) {
        $tail = Get-Content -Path $Path -Tail $Lines -Encoding UTF8 -ErrorAction SilentlyContinue
        if ($tail) {
            Write-Step "—— $Path 最后 $Lines 行 ——"
            foreach ($l in $tail) { Write-Host "    $l" -ForegroundColor DarkGray }
        }
    }
}

function Get-LocalIPv4 {
    $results = @()
    try {
        $found = Get-NetIPAddress -AddressFamily IPv4 -ErrorAction Stop
        foreach ($item in $found) {
            $ip    = $item.IPAddress
            $alias = $item.InterfaceAlias
            if ($ip -like '127.*' -or $ip -like '169.254.*') { continue }
            if ($alias -like 'vEthernet*' -or $alias -like 'Loopback*' -or $alias -like 'Bluetooth*') { continue }
            if ($alias -like '*Npcap*' -or $alias -like '*VMware*' -or $alias -like '*VirtualBox*') { continue }
            $results += [pscustomobject]@{ Ip = $ip; Alias = $alias }
        }
    } catch {
        foreach ($line in (& ipconfig.exe)) {
            if ($line -match 'IPv4[^:]*:\s*([0-9]{1,3}(\.[0-9]{1,3}){3})') {
                $ip = $Matches[1]
                if ($ip -like '127.*' -or $ip -like '169.254.*') { continue }
                $results += [pscustomobject]@{ Ip = $ip; Alias = '未知网卡' }
            }
        }
    }
    return @($results | Sort-Object Ip -Unique)
}

function Get-AddressLabel([string]$Ip) {
    if ($Ip -like '10.10.10.*') { return 'ZeroTier' }
    if ($Ip -like '192.168.*')  { return 'WiFi/局域网' }
    if ($Ip -like '10.*')       { return '局域网' }
    return '其他网卡'
}

function Start-Backend {
    if (-not (Test-Path $Python)) {
        throw "找不到虚拟环境解释器：$Python （先按 README 建 backend\.venv）"
    }
    if (-not (Test-Path (Join-Path $Backend '.env'))) {
        Write-Warn2 "backend\.env 不存在，后端大概率起不来，先复制 .env.example"
    }
    $out = Join-Path $LogDir 'backend.out.log'
    $err = Join-Path $LogDir 'backend.err.log'
    # 日志里有中文，固定 UTF-8，免得重定向到文件后变成乱码
    $env:PYTHONIOENCODING = 'utf-8'
    $proc = Start-Process -FilePath $Python `
        -ArgumentList '-m','uvicorn','app.main:app','--reload','--host','0.0.0.0','--port',"$BackPort" `
        -WorkingDirectory $Backend `
        -RedirectStandardOutput $out -RedirectStandardError $err `
        -PassThru -WindowStyle Hidden
    Write-Step "后端已拉起，PID $($proc.Id)，日志 $out"
    return $proc.Id
}

function Start-Frontend {
    $nodeModules = Join-Path $Frontend 'node_modules'
    if (-not (Test-Path $nodeModules)) {
        throw "frontend\node_modules 不存在，先 cd frontend; npm install"
    }
    $viteBin = Join-Path $nodeModules 'vite\bin\vite.js'
    if (-not (Test-Path $viteBin)) { throw "找不到 vite：$viteBin" }
    $node = 'C:\node\node.exe'
    if (-not (Test-Path $node)) { $node = (Get-Command node -ErrorAction SilentlyContinue).Source }
    if (-not $node) { throw '找不到 node.exe（预期在 C:\node\node.exe）' }
    $out = Join-Path $LogDir 'frontend.out.log'
    $err = Join-Path $LogDir 'frontend.err.log'
    # 直接用 node 跑 vite，比经 npm.cmd/cmd.exe 少一层，输出重定向也更可靠
    $proc = Start-Process -FilePath $node `
        -ArgumentList $viteBin `
        -WorkingDirectory $Frontend `
        -RedirectStandardOutput $out -RedirectStandardError $err `
        -PassThru -WindowStyle Hidden
    Write-Step "前端已拉起，PID $($proc.Id)，日志 $out"
    return $proc.Id
}

function Show-Status {
    $frontPid = Get-PortOwner $FrontPort
    $backPid  = Get-PortOwner $BackPort
    if ($frontPid) { Write-Ok "前端 :$FrontPort 运行中（PID $frontPid）" } else { Write-Warn2 "前端 :$FrontPort 未运行" }
    if ($backPid)  { Write-Ok "后端 :$BackPort 运行中（PID $backPid）" }  else { Write-Warn2 "后端 :$BackPort 未运行" }

    if ($backPid) {
        $h = if (Wait-Url "http://127.0.0.1:$BackPort/api/health" 5) { "OK" } else { "无响应" }
        Write-Step "后端健康检查：$h"
    }
    if ($frontPid) {
        $h = if (Wait-Url "http://127.0.0.1:$FrontPort/" 5) { "OK" } else { "无响应" }
        Write-Step "前端页面检查：$h"
    }
    foreach ($addr in Get-LocalIPv4) {
        Write-Step ("http://{0}:{1}   {2}（{3}）" -f $addr.Ip, $FrontPort, (Get-AddressLabel $addr.Ip), $addr.Alias)
    }
}

Write-Host ''
Write-Host '  「留光」开发环境' -ForegroundColor Cyan
Write-Host '  ─────────────────' -ForegroundColor DarkGray

if ($Status) {
    Show-Status
    Write-Host ''
    exit 0
}

if ($Stop) {
    Stop-ListenPort $FrontPort '前端' 'vite'
    Stop-ListenPort $BackPort '后端' 'uvicorn app.main'
    Write-Host ''
    exit 0
}

if ($Restart) {
    Write-Host '  先停掉旧的：' -ForegroundColor Cyan
    Stop-ListenPort $FrontPort '前端' 'vite'
    Stop-ListenPort $BackPort '后端' 'uvicorn app.main'
    Start-Sleep -Seconds 1
    Write-Host '  重新启动：' -ForegroundColor Cyan
}

New-Item -ItemType Directory -Force -Path $LogDir | Out-Null

$startedSomething = $false

# ---- 后端 ----
if (Get-PortOwner $BackPort) {
    Write-Step "后端 :$BackPort 已在运行，跳过（要重启用 -Restart）"
} else {
    Clear-Orphans 'uvicorn app.main' '后端'
    Start-Backend | Out-Null
    $startedSomething = $true
}

# ---- 前端 ----
if (Get-PortOwner $FrontPort) {
    Write-Step "前端 :$FrontPort 已在运行，跳过（要重启用 -Restart）"
} else {
    Clear-Orphans 'node_modules\vite' '前端'
    Start-Frontend | Out-Null
    $startedSomething = $true
}

if ($startedSomething) {
    Write-Host '  等待服务就绪…' -ForegroundColor Cyan
    $backOk  = Wait-Url "http://127.0.0.1:$BackPort/api/health" 90
    $frontOk = Wait-Url "http://127.0.0.1:$FrontPort/" 90

    if ($backOk)  { Write-Ok "后端就绪：http://127.0.0.1:$BackPort/api/health" }
    else {
        Write-Bad "后端 90 秒内没起来，看日志："
        Show-LogTail (Join-Path $LogDir 'backend.err.log') 20
    }
    if ($frontOk) { Write-Ok "前端就绪：http://127.0.0.1:$FrontPort/" }
    else {
        Write-Bad "前端 90 秒内没起来，看日志："
        Show-LogTail (Join-Path $LogDir 'frontend.out.log') 20
        Show-LogTail (Join-Path $LogDir 'frontend.err.log') 20
    }
}

Write-Host ''
Write-Host '  访问地址' -ForegroundColor Cyan
Write-Host ("    本机        http://127.0.0.1:{0}" -f $FrontPort) -ForegroundColor White
foreach ($addr in Get-LocalIPv4) {
    Write-Host ("    其他设备    http://{0}:{1}   {2}" -f $addr.Ip, $FrontPort, (Get-AddressLabel $addr.Ip)) -ForegroundColor White
}
Write-Host ''
Write-Host '  停止服务：.\start.ps1 -Stop' -ForegroundColor DarkGray
Write-Host '  查看状态：.\start.ps1 -Status' -ForegroundColor DarkGray
Write-Host ("  日志目录：$LogDir") -ForegroundColor DarkGray
Write-Host ''
