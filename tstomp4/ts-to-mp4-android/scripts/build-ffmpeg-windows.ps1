param(
    [ValidateSet('arm64-v8a', 'armeabi-v7a', 'x86_64')]
    [string]$Abi = 'arm64-v8a',
    [string]$AndroidSdk = 'D:\devSoftware\AndroidSdk'
)

$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$toolsRoot = Join-Path $projectRoot '.tools'
$cygwinRoot = Join-Path $toolsRoot 'cygwin64'
$setupPath = Join-Path $toolsRoot 'cygwin-setup-x86_64.exe'
$packageCache = Join-Path $toolsRoot 'cygwin-packages'
$ffmpegArchive = Join-Path $projectRoot '.ffmpeg-build\ffmpeg-9.0.1.tar.xz'
$ffmpegSha256 = 'cf38e0e28c7e5605942c4a77755349b0145804a397af37eb1fb4c77cb237f635'

New-Item -ItemType Directory -Force -Path $toolsRoot, $packageCache | Out-Null
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $ffmpegArchive) | Out-Null

if (-not (Test-Path -LiteralPath $ffmpegArchive)) {
    Invoke-WebRequest -UseBasicParsing -Uri 'https://ffmpeg.org/releases/ffmpeg-9.0.1.tar.xz' -OutFile $ffmpegArchive
}
$actualHash = (Get-FileHash -LiteralPath $ffmpegArchive -Algorithm SHA256).Hash.ToLowerInvariant()
if ($actualHash -ne $ffmpegSha256) {
    Remove-Item -LiteralPath $ffmpegArchive -Force
    throw "FFmpeg source SHA-256 mismatch: $actualHash"
}

if (-not (Test-Path -LiteralPath $setupPath)) {
    Invoke-WebRequest -UseBasicParsing -Uri 'https://cygwin.com/setup-x86_64.exe' -OutFile $setupPath
}

if (-not (Test-Path -LiteralPath (Join-Path $cygwinRoot 'bin\make.exe')) -or
    -not (Test-Path -LiteralPath (Join-Path $cygwinRoot 'bin\gcc.exe'))) {
    & $setupPath -q -B -n -N -d `
        -R $cygwinRoot `
        -l $packageCache `
        -s 'https://mirrors.tuna.tsinghua.edu.cn/cygwin/' `
        -P 'make,diffutils,perl,gcc-core' | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "Cygwin setup failed with code $LASTEXITCODE" }
}

$junctionRoot = Join-Path $env:LOCALAPPDATA 'Temp\ts2mp4-build-root'
if (Test-Path -LiteralPath $junctionRoot) {
    $existing = Get-Item -LiteralPath $junctionRoot -Force
    if ($existing.LinkType -ne 'Junction' -or $existing.Target -notcontains $projectRoot) {
        throw "Temporary build path already exists and is not the expected project junction: $junctionRoot"
    }
} else {
    New-Item -ItemType Junction -Path $junctionRoot -Target $projectRoot | Out-Null
}

$cygwinProject = & (Join-Path $cygwinRoot 'bin\cygpath.exe') -u $junctionRoot
$cygwinSdk = & (Join-Path $cygwinRoot 'bin\cygpath.exe') -u $AndroidSdk
$command = "cd '$cygwinProject' && ANDROID_SDK_ROOT='$cygwinSdk' bash scripts/build-ffmpeg.sh --abi '$Abi'"

try {
    & (Join-Path $cygwinRoot 'bin\bash.exe') -lc $command
    if ($LASTEXITCODE -ne 0) { throw "FFmpeg build failed with code $LASTEXITCODE" }
} finally {
    if (Test-Path -LiteralPath $junctionRoot) {
        $junction = Get-Item -LiteralPath $junctionRoot -Force
        if ($junction.LinkType -ne 'Junction' -or $junction.Target -notcontains $projectRoot) {
            throw "Refusing to remove an unexpected temporary build path: $junctionRoot"
        }
        $junction.Delete()
    }
}
