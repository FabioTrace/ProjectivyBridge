[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$generatorPath = Join-Path $PSScriptRoot 'GERAR-APK.ps1'
if (-not (Test-Path -LiteralPath $generatorPath -PathType Leaf)) {
    throw 'GERAR-APK.ps1 não foi encontrado. Extraia primeiro o pacote beta2 nesta pasta.'
}

$source = [System.IO.File]::ReadAllText($generatorPath)
$startMarker = '        $yesInput = '
$endMarker = '        } finally { $ErrorActionPreference = $oldPreference }'
$start = $source.IndexOf($startMarker, [StringComparison]::Ordinal)
$end = if ($start -ge 0) { $source.IndexOf($endMarker, $start, [StringComparison]::Ordinal) } else { -1 }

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
            # O sdkmanager lê as respostas do console/STDIN do processo Java.
            # O CMD cria uma entrada real; o pipeline PowerShell anterior não era consumido.
            $ErrorActionPreference = 'Continue'
            $licenseCommand = '"' + $licenseScript + '"'
            $licenseOutput = @(& $env:ComSpec /d /c $licenseCommand 2>&1)
            $licenseExit = $LASTEXITCODE
            $licenseOutput | ForEach-Object { Write-Host $_ }
            $licenseText = $licenseOutput -join [Environment]::NewLine
            if ($licenseExit -ne 0 -or $licenseText -match '(?i)Skipping following packages|licenses? not accepted|Review licenses that have not been accepted') {
                Fail "O Android SDK não conseguiu aceitar/registrar as licenças (código $licenseExit)."
            }
            & $sdkManager "--sdk_root=$Sdk" 'platforms;android-25' 'build-tools;34.0.0' 2>&1 | ForEach-Object { Write-Host $_ }
            $installExit = $LASTEXITCODE
            if ($installExit -ne 0) { Fail "O Android SDK não conseguiu instalar API 25/Build Tools 34.0.0 (código $installExit)." }
        } finally {
            $ErrorActionPreference = $oldPreference
            Remove-Item -LiteralPath $licenseScript -Force -ErrorAction SilentlyContinue
        }
'@
    $source = $source.Substring(0, $start) + $replacement + $source.Substring($end)
    [System.IO.File]::WriteAllText($generatorPath, $source, [System.Text.UTF8Encoding]::new($true))
    Write-Host 'Correção do stdin de licenças do Android SDK aplicada.' -ForegroundColor Green
}
elseif ($source.Contains('$licenseScript = Join-Path $Work')) {
    Write-Host 'O gerador já contém a correção do stdin de licenças.' -ForegroundColor Green
}
else {
    throw 'Não reconheci o bloco de licenças da beta2; o gerador não foi alterado.'
}

& $generatorPath
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
