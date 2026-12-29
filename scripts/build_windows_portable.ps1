[CmdletBinding()]
param(
  [ValidateRange(1, 64)][int]$Jobs = 4,
  [switch]$Test,
  [string]$RtcProfile,
  [ValidatePattern('^[a-zA-Z0-9][a-zA-Z0-9._-]{0,96}$')][string]$OutputName
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$work = Join-Path $root 'build\windows-tools'
$localXmake = Join-Path $work 'bin\xmake\xmake'
$release = Join-Path $root 'build\windows\x64\release'

function Invoke-QianLiMuBuildStep {
  param([string]$Program, [string[]]$Arguments)
  & $Program @Arguments
  if ($LASTEXITCODE -ne 0) { throw "$Program 退出码为 $LASTEXITCODE" }
}

# 只给本次构建设置环境变量，结束后恢复调用方的会话。
$original = @{}
function Set-QianLiMuBuildVariable([string]$Name, [AllowNull()][object]$Value) {
  if (!$original.ContainsKey($Name)) {
    $original[$Name] = [Environment]::GetEnvironmentVariable($Name, 'Process')
  }
  [Environment]::SetEnvironmentVariable($Name, $Value, 'Process')
}

Push-Location -LiteralPath $root
try {
  if (!(Test-Path -LiteralPath 'deps\submodules\minirtc\xmake.lua')) {
    throw '未找到 MiniRTC，请先初始化项目子模块。'
  }
  # 在工作树中使用本地依赖缓存时，避免 git apply 误用父仓库并静默跳过第三方补丁。
  $ceiling = @((Join-Path $root 'build'), $env:GIT_CEILING_DIRECTORIES) | Where-Object { $_ }
  Set-QianLiMuBuildVariable 'GIT_CEILING_DIRECTORIES' ($ceiling -join ';')
  Set-QianLiMuBuildVariable 'XMAKE_STATS' 'false'
  Set-QianLiMuBuildVariable 'CMAKE_BUILD_PARALLEL_LEVEL' "$Jobs"
  Set-QianLiMuBuildVariable 'CARGO_BUILD_JOBS' "$Jobs"
  Set-QianLiMuBuildVariable 'PYTHONUTF8' '1'
  $paths = @()
  # 开发机可使用 build 下的独立工具链。普通检出使用已安装的 Xmake 和默认缓存。
  if (Test-Path -LiteralPath "$localXmake\xmake.exe") {
    $paths += @("$work\pyTools\Scripts", $localXmake, "$localXmake\winenv\bin",
                "$work\bin\nasm-2.16.03", "$work\bin", "$env:ProgramFiles\7-Zip")
    Set-QianLiMuBuildVariable 'XMAKE_GLOBALDIR' "$work\xhome"
    Set-QianLiMuBuildVariable 'XMAKE_PKG_CACHEDIR' "$work\xhome\.xmake\cache\packages"
    Set-QianLiMuBuildVariable 'XMAKE_PKG_INSTALLDIR' "$root\build\wp"
    $repo = "$work\xhome\.xmake\repositories\xmake-repo"
    if (Test-Path -LiteralPath $repo) { Set-QianLiMuBuildVariable 'XMAKE_MAIN_REPO' $repo }
    if (Test-Path -LiteralPath "$work\corrosion") {
      Set-QianLiMuBuildVariable 'Corrosion_ROOT' "$work\corrosion"
      Set-QianLiMuBuildVariable 'CMAKE_PREFIX_PATH' "$work\corrosion;$env:CMAKE_PREFIX_PATH"
    }
  }
  $vswhere = Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio\Installer\vswhere.exe'
  if (Test-Path -LiteralPath $vswhere) {
    $vs = & $vswhere -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
    if ($vs) {
      $cmakeTools = "$vs\Common7\IDE\CommonExtensions\Microsoft\CMake"
      $paths += @("$cmakeTools\CMake\bin", "$cmakeTools\Ninja", "$vs\VC\Tools\Llvm\x64\bin")
    }
  }
  Set-QianLiMuBuildVariable 'PATH' (($paths + $env:PATH) -join ';')
  $xmake = (Get-Command xmake.exe -CommandType Application).Source
  $version = & python.exe -B scripts/version.py show desktop --field version
  if ($LASTEXITCODE -ne 0 -or $version -notmatch '^\d+(\.\d+){1,3}(-\d+)*$') {
    throw '读取桌面版本失败。'
  }
  $tests = @(
    'account_client_test', 'recent_favorites_test', 'transfer_progress_test', 'network_defaults_test',
    'path_manager_portable_test', 'windows_manifest_resource_test',
    'repository_structure_test', 'connection_status_protocol_test', 'version_checker_test',
    'update_checker_test', 'crossdesk_wire_test', 'keyboard_state_wire_test',
    'cursor_position_test', 'video_callback_lifetime_test', 'windows_unattended_policy_test',
    'slint_ui_smoke_test', 'slint_popup_render_test'
  )
  # 预设服务使用独立输出目录，避免覆盖仅使用自建服务的构建。
  Set-QianLiMuBuildVariable 'QIANLIMU_RTC_PROFILE' $null
  # 让资源编译器识别共享图标和版本模板的变化，只对当前构建生效。
  $windowsResources = Join-Path $root 'apps\desktop\resources\windows'
  $iconDigest = (Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $windowsResources 'crossdesk.ico')).Hash
  $versionDigest = (Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $windowsResources 'version_info.rcinc')).Hash
  Set-QianLiMuBuildVariable 'QIANLIMU_WIN_RESOURCE_DIGEST' ($iconDigest + $versionDigest)
  $targets = @('qianlimu')
  if ($RtcProfile) {
    if (!$OutputName) { throw '公网内测包必须使用独立的 OutputName。' }
    $profileRoot = (Resolve-Path -LiteralPath $RtcProfile).Path
    if (!$profileRoot.StartsWith("$root\build\", [StringComparison]::OrdinalIgnoreCase)) {
      throw '请使用本项目 build 目录内生成的配置。'
    }
    Set-QianLiMuBuildVariable 'QIANLIMU_RTC_PROFILE' $profileRoot
    # 这里只编译公网联测程序。使用单独的测试命令才会建立连接。
    if ($Test) {
      $targets += 'qianlimu_rtc_pair_test'
      $tests += 'qianlimu_rtc_pin_test'
    }
  }
  if ($Test) { $targets += $tests }
  Invoke-QianLiMuBuildStep $xmake @('f', '-y', '-p', 'windows', '-a', 'x64', '-m', 'release',
      '--CROSSDESK_BUILD_DESKTOP=true', "--CROSSDESK_VERSION=$version",
      '--CROSSDESK_PORTABLE=true', '--USE_CUDA=false')
  Invoke-QianLiMuBuildStep $xmake (@('b', '-y', '-j', "$Jobs") + $targets)
  if ($Test) {
    Set-QianLiMuBuildVariable 'SLINT_BACKEND' 'winit-software'
    Set-QianLiMuBuildVariable 'SLINT_SCALE_FACTOR' '1'
    Set-QianLiMuBuildVariable 'CROSSDESK_UI_CAPTURE' '0'
    # 让测试日志留在构建目录，防止项目根目录出现运行数据。
    $testWork = Join-Path $root 'build\tests\windows-x64'
    New-Item -Path $testWork -ItemType Directory -Force | Out-Null
    Push-Location -LiteralPath $testWork
    try {
      foreach ($name in $tests) {
        Invoke-QianLiMuBuildStep "$release\$name.exe" @()
        Write-Host "PASS $name"
      }
    } finally {
      Pop-Location
    }
  }
  $out = Join-Path $root 'build\outputs'
  # 预览构建可指定单独的输出子目录，避免替换上一版便携包。
  if ($OutputName) {
    if ($OutputName.EndsWith('.') -or $OutputName -match '^(CON|NUL|PRN|AUX|COM[1-9]|LPT[1-9])(\.|$)') {
      throw '请提供有效的输出目录名。'
    }
    $out = Join-Path $out $OutputName
    if ((Test-Path -LiteralPath $out) -and
        ((Get-Item -LiteralPath $out -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
      throw '构建输出子目录不能是链接。'
    }
  }
  if (!(Test-Path -LiteralPath $out)) { New-Item -Path $out -ItemType Directory | Out-Null }
  $archive = Join-Path $out "QianLiMu-$version-windows-x64-portable.zip"
  & .\apps\desktop\scripts\windows\pkg.ps1 -Arch x64 -Version "v$version" -Portable -PortableArchive $archive
  $result = Get-FileHash -LiteralPath $archive -Algorithm SHA256
  if ($Test) {
    Invoke-QianLiMuBuildStep 'python.exe' @('-X', 'utf8', '-B', 'scripts/sign_windows_portable.py',
      '--zip', $archive, '--sha256', $result.Hash)
  }
  $result
} finally {
  Pop-Location
  foreach ($item in $original.GetEnumerator()) {
    [Environment]::SetEnvironmentVariable($item.Key, $item.Value, 'Process')
  }
}
