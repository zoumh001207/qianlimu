# 在专用 Slint 测试进程中渲染样例数据，只保存应用自身绘制的画面。
# 不启动千里目主程序，不捕获桌面、真实账号、剪贴板或远程画面。
[CmdletBinding()]
param([switch]$AllLanguages)
$ErrorActionPreference = 'Stop'
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$qa = Join-Path $root 'build\qianlimu-checks'
$release = Join-Path $root 'build\windows\x64\release'
$exe = Join-Path $release 'slint_ui_smoke_test.exe'
$snapshots = Join-Path $qa 'snapshots'
if (-not (Test-Path -LiteralPath $exe -PathType Leaf)) { throw '请先编译 Windows Release 测试程序。' }
foreach ($path in @((Join-Path $root 'build'), $qa, $snapshots)) {
    $folder = [IO.Directory]::CreateDirectory($path)
    if ($folder.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw '输出目录不能为符号链接或目录联接。' }
}
$scenes = @(
    'main-code-recent,0,portal-home,1.5'
    'main-code-workspace,0,assist-wide,1.25'
    'main-code-devices,0,devices-compact,1.5'
    'main-code-workspace-devices,0,devices-wide,1.25'
    'main-code-workspace-history,0,history-wide,1.25'
    'main-code-workspace-join,0,join-wide,1.25'
    'main-code-computer-empty,0,devices-empty,1.5'
    'main-code-signed-out,0,devices-sign-in,1.5'
    'main-code-account-email,0,login-qq,1.5'
    'main-code-account-email-sent,0,login-code,1.5'
    'main-code-account,0,portal-intro,1.5'
    'main-code-account-named,0,portal-named,1.5'
    'main-code-account-name-error,0,portal-name-error,1.5'
    'main-code-account-checked,0,portal-checked,1.5'
    'main-code-account-qq,0,portal-qq,1.5'
    'main-code-account-disabled,0,portal-disabled,1.5'
    'main-code-account-edited,0,portal-edited,1.5'
    'main-code-account-wait,0,portal-wait,1.5'
    'main-code-account-ready,0,portal-ready,1.5'
    'main-code-account-confirming,0,portal-confirming,1.5'
    'main-code-account-error,0,portal-error,1.5'
    'main-code-account-slow,0,portal-slow,1.5'
    'main-code-account-capacity,0,portal-capacity,1.5'
    'main-code,0,portal-empty,2'
)
if ($AllLanguages) {
    $langs = Get-Content -LiteralPath (Join-Path $root 'localization\catalog.json') -Raw -Encoding utf8 | ConvertFrom-Json -AsHashtable
    for ($i = 1; $i -lt $langs.languages.Count; $i++) {
        $scenes += "main-code-account-wait,$i,portal-lang-$i,1"
        $scenes += "main-code-account-email,$i,login-qq-$i,1"
        $scenes += "main-code-devices,$i,devices-compact-$i,1"
        $scenes += "main-code-account,$i,portal-edit-$i,1.25"
        $scenes += "main-code-account-checked,$i,portal-checked-$i,1"
        $scenes += "main-code-account-name-error,$i,portal-name-error-$i,1"
        $scenes += "main-code-account-capacity,$i,portal-capacity-$i,1"
    }
}
$keep = @{}
foreach ($name in @('NODE_PATH','SLINT_BACKEND','SLINT_STYLE','SLINT_SCALE_FACTOR','CROSSDESK_UI_CAPTURE',
        'CROSSDESK_UI_CAPTURE_PAGE','CROSSDESK_UI_CAPTURE_LANGUAGE','CROSSDESK_UI_CAPTURE_SNAPSHOT')) {
    $keep[$name] = [Environment]::GetEnvironmentVariable($name,'Process')
}
Push-Location -LiteralPath $release
try {
    $modules = Join-Path $qa 'icon-tools\node_modules'
    if (Test-Path -LiteralPath (Join-Path $modules 'sharp')) { $env:NODE_PATH = $modules }
    $env:SLINT_BACKEND = 'winit-software'
    $env:SLINT_STYLE = 'fluent-light'
    $env:CROSSDESK_UI_CAPTURE = '1'
    foreach ($row in $scenes) {
        $page, $language, $tag, $scale = $row -split ','
        $target = Join-Path $snapshots $tag
        foreach ($ext in @('.ppm','.png','.log')) {
            $file = [IO.FileInfo]::new($target + $ext)
            if ($file.LinkTarget) { throw '拒绝写入链接文件。' }
        }
        $env:CROSSDESK_UI_CAPTURE_PAGE = $page
        $env:CROSSDESK_UI_CAPTURE_LANGUAGE = $language
        $env:SLINT_SCALE_FACTOR = $scale
        $env:CROSSDESK_UI_CAPTURE_SNAPSHOT = "$target.ppm"
        $started = [DateTime]::UtcNow
        & $exe *> "$target.log"
        if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath "$target.ppm") -or
                (Get-Item -LiteralPath "$target.ppm").LastWriteTimeUtc -lt $started.AddSeconds(-1)) {
            throw "样例画面渲染失败，查看 $target.log"
        }
        # 无损转换测试程序写出的 RGB 数据，不对图像进行修饰。
        $convert = @"
const fs = require('node:fs'), sharp = require('sharp');
const base = process.argv[2], data = fs.readFileSync(base + '.ppm');
const header = /^P6\s+(\d+)\s+(\d+)\s+255\r?\n/.exec(data.subarray(0,60).toString('ascii'));
if (!header) throw Error('PPM header');
const width = +header[1], height = +header[2], rgb = data.subarray(header[0].length);
if (rgb.length !== width * height * 3) throw Error('PPM length');
sharp(rgb, {raw:{width,height,channels:3}}).png().toFile(base + '.png')
    .then(() => console.log('PASS', require('node:path').basename(base), width, height))
    .catch(error => { console.error(error.message); process.exitCode = 1; });
"@
        $convert | node.exe - $target
        if ($LASTEXITCODE -ne 0) { throw "PNG 转换失败，检查 Node.js 和 sharp 模块。样例为 $tag" }
    }
} finally {
    Pop-Location
    foreach ($name in $keep.Keys) { [Environment]::SetEnvironmentVariable($name,$keep[$name],'Process') }
}
