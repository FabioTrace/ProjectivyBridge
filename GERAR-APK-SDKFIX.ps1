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
        $licenseScript = Join-Path $Work 'accept-android-sdk-licenses.cmd'
        $licenseScriptContent = @"
@echo off
(for /L %%i in (1,1,60) do @echo y) | call "$sdkManager" "--sdk_root=$Sdk" --licenses
exit /b %ERRORLEVEL%
"@
        [System.IO.File]::WriteAllText($licenseScript, $licenseScriptContent, [System.Text.Encoding]::ASCII)
        $oldPreference = $ErrorActionPreference
        try {
            # sdkmanager reads license replies from the Java process STDIN.
            # CMD supplies real stdin; the previous PowerShell pipeline was ignored.
            $ErrorActionPreference = 'Continue'
            $licenseCommand = '"' + $licenseScript + '"'
            $licenseOutput = @(& $env:ComSpec /d /c $licenseCommand 2>&1)
            $licenseExit = $LASTEXITCODE
            $licenseOutput | ForEach-Object { Write-Host $_ }
            $licenseText = $licenseOutput -join [Environment]::NewLine
            if ($licenseExit -ne 0 -or $licenseText -match '(?i)Skipping following packages|licenses? not accepted|Review licenses that have not been accepted') {
                Fail "Android SDK could not accept/register licenses (exit code $licenseExit)."
            }
            & $sdkManager "--sdk_root=$Sdk" 'platforms;android-25' 'build-tools;34.0.0' 2>&1 | ForEach-Object { Write-Host $_ }
            $installExit = $LASTEXITCODE
            if ($installExit -ne 0) { Fail "Android SDK could not install API 25/Build Tools 34.0.0 (exit code $installExit)." }
        } finally {
            $ErrorActionPreference = $oldPreference
            Remove-Item -LiteralPath $licenseScript -Force -ErrorAction SilentlyContinue
        }
'@
    $source = $source.Substring(0, $start) + $replacement + $source.Substring($end)
    [System.IO.File]::WriteAllText($generatorPath, $source, [System.Text.UTF8Encoding]::new($true))
    Write-Host 'Android SDK license stdin fix applied.' -ForegroundColor Green
}
elseif ($source.Contains('$licenseScript = Join-Path $Work')) {
    Write-Host 'The generator already contains the Android SDK license stdin fix.' -ForegroundColor Green
}
else {
    throw 'The beta2 SDK license block was not recognized; the generator was not modified.'
}

& $generatorPath
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
