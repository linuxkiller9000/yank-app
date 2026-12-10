$ErrorActionPreference = 'Stop'

# Run from any location; all paths are anchored to this script's folder.
$Project = Split-Path $PSScriptRoot -Parent
$Icon = Join-Path $Project 'assets\icon.ico'
$Source = Join-Path $Project 'yank-mb3.py'
$IconMaster = Join-Path $Project 'assets\icon-master.png'
$IconVector = Join-Path $Project 'assets\icon.svg'
$Requirements = Join-Path $Project 'requirements.txt'
$Version = '1.1.0'
$Releases = Join-Path $Project 'releases'
$BuildDir = Join-Path $Project "build\pyinstaller-$Version"
$DistDir = Join-Path $Releases "Yank-MB3-$Version-windows"
$ZipPath = Join-Path $Releases "Yank-MB3-$Version-windows.zip"

foreach ($RequiredPath in @($Source, $IconMaster, $IconVector, $Requirements)) {
    if (-not (Test-Path -LiteralPath $RequiredPath -PathType Leaf)) {
        throw "Required project file not found: $RequiredPath"
    }
}
if (-not (Test-Path -LiteralPath $Icon -PathType Leaf)) {
    throw "Expected icon at assets\icon.ico, then run it again: $Icon"
}
$IconBytes = [System.IO.File]::ReadAllBytes($Icon)
if ($IconBytes.Length -lt 6 -or $IconBytes[0] -ne 0 -or $IconBytes[1] -ne 0 -or $IconBytes[2] -ne 1 -or $IconBytes[3] -ne 0) {
    throw "icon.ico is not a valid Windows icon file: $Icon"
}
$Ffmpeg = Get-Command ffmpeg.exe -ErrorAction SilentlyContinue
$Ffprobe = Get-Command ffprobe.exe -ErrorAction SilentlyContinue
if (-not $Ffmpeg -or -not $Ffprobe) {
    throw 'FFmpeg and FFprobe must be installed and available on PATH so the app can process audio. Install FFmpeg, then run this script again.'
}

$PythonCommand = Get-Command py -ErrorAction SilentlyContinue
if ($PythonCommand) {
    $Python = $PythonCommand.Source
    $PythonPrefix = @('-3')
} else {
    $PythonCommand = Get-Command python -ErrorAction SilentlyContinue
    if (-not $PythonCommand) {
        throw 'Python 3 is required to build Yank. Install Python, then run this script again.'
    }
    $Python = $PythonCommand.Source
    $PythonPrefix = @()
}

Push-Location $Project
try {
    & $Python @PythonPrefix -c 'import PyQt6, yt_dlp, spotdl, pykakasi, PyInstaller' 2>$null
    if ($LASTEXITCODE -ne 0) {
        Write-Host 'Installing the app and build dependencies…'
        & $Python @PythonPrefix -m pip install -r $Requirements pyinstaller
        if ($LASTEXITCODE -ne 0) {
            throw 'Dependency installation failed. Fix the pip error above and run this script again.'
        }
    }

    & $Python @PythonPrefix -c "compile(open(r'$Source', encoding='utf-8').read(), 'yank-mb3.py', 'exec')"
    if ($LASTEXITCODE -ne 0) { throw 'The app source has a syntax error; build stopped.' }

    New-Item -ItemType Directory -Path $Releases -Force | Out-Null
    New-Item -ItemType Directory -Path $BuildDir -Force | Out-Null
    $PyInstallerArgs = @(
        '-m', 'PyInstaller',
        '--noconfirm', '--clean', '--onedir', '--windowed',
        '--name', 'Yank',
        '--icon', $Icon,
        '--add-data', "$Icon;.",
        '--add-data', "$IconMaster;.",
        '--add-data', "$IconVector;.",
        '--add-data', "$($Ffmpeg.Source);.",
        '--add-data', "$($Ffprobe.Source);.",
        '--collect-all', 'yt_dlp',
        '--collect-all', 'spotdl',
        '--collect-data', 'pykakasi',
        '--distpath', $DistDir,
        '--workpath', $BuildDir,
        '--specpath', $BuildDir,
        $Source
    )
    & $Python @PythonPrefix @PyInstallerArgs
    if ($LASTEXITCODE -ne 0) { throw 'PyInstaller could not build Yank. See the build output above.' }

    $AppDir = Join-Path $DistDir 'Yank'
    # Optional HEIF/PDF runtime DLLs can shadow Qt's own Windows libraries.
    # The downloader does not use those codecs, so remove only those collected
    # from the unrelated codec stacks before packaging the portable release.
    $CollectToc = Join-Path $BuildDir 'Yank\COLLECT-00.toc'
    if (Test-Path -LiteralPath $CollectToc -PathType Leaf) {
        $CleanupScript = "import ast,pathlib; rows=ast.literal_eval(pathlib.Path(r'$CollectToc').read_text(encoding='utf-8'))[0]; [print(row[0]) for row in rows if len(row)>1 and any(marker in str(row[1]).lower() for marker in ('libheif','poppler'))]"
        $OptionalRuntimeFiles = & $Python @PythonPrefix -c $CleanupScript
        if ($LASTEXITCODE -ne 0) { throw 'Could not check optional runtime files in the build.' }
        $InternalDir = Join-Path $AppDir '_internal'
        foreach ($RelativeFile in $OptionalRuntimeFiles) {
            $OptionalFile = Join-Path $InternalDir $RelativeFile
            if (Test-Path -LiteralPath $OptionalFile -PathType Leaf) {
                Remove-Item -LiteralPath $OptionalFile -Force
            }
        }
    }
    if (-not (Test-Path -LiteralPath (Join-Path $AppDir 'Yank.exe') -PathType Leaf)) {
        throw "Build finished without the expected app: $(Join-Path $AppDir 'Yank.exe')"
    }
    Copy-Item -LiteralPath (Join-Path $Project 'README.md') -Destination (Join-Path $DistDir 'README.md') -Force
    $Launcher = Join-Path $DistDir 'Launch-Yank.bat'
    Set-Content -LiteralPath $Launcher -Encoding Ascii -Value @(
        '@echo off',
        'start "" "%~dp0Yank\Yank.exe"'
    )
    if (Test-Path -LiteralPath $ZipPath -PathType Leaf) { Remove-Item -LiteralPath $ZipPath -Force }
    Compress-Archive -Path (Join-Path $DistDir '*') -DestinationPath $ZipPath -CompressionLevel Fastest
    Write-Host "Yank app ready: $(Join-Path $AppDir 'Yank.exe')"
    Write-Host "Portable release ready: $ZipPath"
} finally {
    Pop-Location
}
