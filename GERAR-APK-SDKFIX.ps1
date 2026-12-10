[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$generatorPath = Join-Path $PSScriptRoot 'GERAR-APK.ps1'
if (-not (Test-Path -LiteralPath $generatorPath -PathType Leaf)) {
    throw 'GERAR-APK.ps1 not found. Extract the beta2 archive into this folder first.'
}

$source = [System.IO.File]::ReadAllText($generatorPath)
$startMarker = '        $yesInput = '
$endMarker = '        } finally { $ErrorActionPreference = $oldPreference }'
$start = $source.IndexOf($startMarker, [System.StringComparison]::Ordinal)
$end = if ($start -ge 0) { $source.IndexOf($endMarker, $start, [System.StringComparison]::Ordinal) } else { -1 }

if ($start -ge 0 -and $end -gt $start) {
    $end += $endMarker.Length
    $replacement = @'
        $licenseAnswers = Join-Path $Work 'android-sdk-license-answers.txt'
        $licenseScript = Join-Path $Work 'accept-android-sdk-licenses.cmd'
        $licenseLines = (1..100 | ForEach-Object { 'y' }) -join [Environment]::NewLine
        [System.IO.File]::WriteAllText($licenseAnswers, $licenseLines + [Environment]::NewLine, [System.Text.Encoding]::ASCII)
        $licenseScriptContent = @"
@echo off
call "$sdkManager" "--sdk_root=$Sdk" --licenses < "$licenseAnswers"
exit /b %ERRORLEVEL%
"@
        [System.IO.File]::WriteAllText($licenseScript, $licenseScriptContent, [System.Text.Encoding]::ASCII)
        $oldPreference = $ErrorActionPreference
        try {
            $ErrorActionPreference = 'Continue'
            # Feed answers through CMD's direct stdin redirection to the SDK Manager.
            $licenseOutput = @(& $env:ComSpec /d /c $licenseScript 2>&1)
            $licenseExit = $LASTEXITCODE
            $licenseOutput | ForEach-Object { Write-Host $_ }
            $licenseText = $licenseOutput -join [Environment]::NewLine
            $licenseDirectory = Join-Path $Sdk 'licenses'
            $licenseFiles = @()
            if (Test-Path -LiteralPath $licenseDirectory -PathType Container) {
                $licenseFiles = @(Get-ChildItem -LiteralPath $licenseDirectory -File -ErrorAction SilentlyContinue | Where-Object { $_.Length -gt 0 })
            }
            $licenseAccepted = $licenseText -match '(?im)All SDK package licenses accepted'
            if ($licenseExit -ne 0 -or -not $licenseAccepted -or $licenseFiles.Count -eq 0) {
                Fail "Android SDK license acceptance was not confirmed (exit code $licenseExit; confirmation: $licenseAccepted; license files: $($licenseFiles.Count))."
            }
            Write-Host "Licenças Android SDK aceitas e verificadas: $($licenseFiles.Count) arquivos." -ForegroundColor Green

            & $sdkManager "--sdk_root=$Sdk" 'platforms;android-25' 'build-tools;34.0.0' 2>&1 | ForEach-Object { Write-Host $_ }
            $installExit = $LASTEXITCODE
            if ($installExit -ne 0) { Fail "Android SDK could not install API 25/Build Tools 34.0.0 (exit code $installExit)." }
        } finally {
            $ErrorActionPreference = $oldPreference
            Remove-Item -LiteralPath $licenseScript,$licenseAnswers -Force -ErrorAction SilentlyContinue
        }
'@
    $source = $source.Substring(0, $start) + $replacement + $source.Substring($end)
    [System.IO.File]::WriteAllText($generatorPath, $source, [System.Text.UTF8Encoding]::new($true))
    Write-Host 'Android SDK license stdin redirection fix applied.' -ForegroundColor Green
}
elseif ($source.Contains('$licenseAnswers = Join-Path $Work')) {
    Write-Host 'The generator already contains the Android SDK license stdin redirection fix.' -ForegroundColor Green
}
else {
    throw 'The beta2 SDK license block was not recognized; the generator was not modified.'
}

& $generatorPath
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
