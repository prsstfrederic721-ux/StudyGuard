# 编译「电脑学习监督.exe」（纯系统 .NET Framework 4.8 csc.exe，零第三方依赖，全程仅写 G 盘）
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$tmp = 'G:\Antigravity\temp\sgpc_build'
if (-not (Test-Path -LiteralPath $tmp)) { New-Item -ItemType Directory -Path $tmp -Force | Out-Null }
$env:TEMP = $tmp
$env:TMP = $tmp

$fw = "$env:windir\Microsoft.NET\Framework64\v4.0.30319"
$exe = Join-Path $root '电脑学习监督.exe'
$ico = Join-Path $root 'assets\app.ico'

& "$fw\csc.exe" @(
    '/nologo', '/optimize+', '/codepage:65001', '/target:winexe', '/platform:x64',
    "/win32icon:$ico",
    "/out:$exe",
    "/r:$fw\WPF\WindowsBase.dll",
    "/r:$fw\WPF\PresentationCore.dll",
    "/r:$fw\WPF\PresentationFramework.dll",
    '/r:System.Xaml.dll',
    '/r:System.Windows.Forms.dll',
    '/r:System.Drawing.dll',
    '/r:System.Web.Extensions.dll',
    (Join-Path $root 'src\Models.cs'),
    (Join-Path $root 'src\WindowScanner.cs'),
    (Join-Path $root 'src\UsageEngine.cs'),
    (Join-Path $root 'src\FloatingMascotWindow.cs'),
    (Join-Path $root 'src\DashboardWindow.cs'),
    (Join-Path $root 'src\App.cs')
)
if ($LASTEXITCODE -ne 0) { throw "编译失败 (exit $LASTEXITCODE)" }

$size = (Get-Item -LiteralPath $exe).Length
Write-Output ("编译成功：{0} ({1:N1} KB)" -f $exe, ($size / 1KB))
