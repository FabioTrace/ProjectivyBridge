[CmdletBinding()]
param(
    [string]$Device = '',
    [string]$AdbPath = ''
)
$ErrorActionPreference = 'Stop'
$Package = 'com.firehome.manager'
$ApkCandidates = @(
    (Join-Path $PSScriptRoot 'FireHomeBridge.apk'),
    (Join-Path $PSScriptRoot 'SAIDA\FireHomeBridge.apk')
)
$Apk = $ApkCandidates | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
if (-not $Apk) { throw 'FireHomeBridge.apk não encontrado ao lado do instalador nem em SAIDA\.' }
$HashFile = Join-Path (Split-Path -Parent $Apk) 'SHA256.txt'
if (-not (Test-Path -LiteralPath $HashFile -PathType Leaf)) { throw 'SHA256.txt não encontrado junto ao APK.' }
$ActualHash = (Get-FileHash -LiteralPath $Apk -Algorithm SHA256).Hash.ToLowerInvariant()
$ExpectedHash = (Get-Content -LiteralPath $HashFile -Raw).Trim().ToLowerInvariant()
if ($ActualHash -ne $ExpectedHash) { throw 'SHA-256 divergente. Instalação cancelada.' }

if (-not $AdbPath) {
    $candidates = @(
        (Join-Path $PSScriptRoot 'FireHomeBridge-Dependencies\android-sdk\platform-tools\adb.exe'),
        (Join-Path $PSScriptRoot 'FireHomeBridge-Dependencies\platform-tools\adb.exe'),
        'C:\ProjectivyBridge-Dependencias\android-sdk\platform-tools\adb.exe',
        'C:\ProjectivyBridge-Dependencias\platform-tools\adb.exe',
        'C:\FireHomeBridge-Dependencies\android-sdk\platform-tools\adb.exe'
    )
    $AdbPath = $candidates | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
    if (-not $AdbPath) {
        $command = Get-Command adb.exe -ErrorAction SilentlyContinue
        if ($command) { $AdbPath = $command.Source }
    }
}
if (-not $AdbPath -or -not (Test-Path -LiteralPath $AdbPath -PathType Leaf)) {
    throw 'ADB não encontrado. Instale as Android SDK Platform Tools ou informe -AdbPath com o caminho de adb.exe.'
}

function Invoke-Adb {
    param([string[]]$Arguments, [switch]$AllowFailure)
    $old = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        $output = & $AdbPath @Arguments 2>&1
        $code = $LASTEXITCODE
    } finally { $ErrorActionPreference = $old }
    if ($output) { $output | ForEach-Object { Write-Host $_ } }
    if ($code -ne 0 -and -not $AllowFailure) { throw "ADB falhou (código $code): adb $($Arguments -join ' ')" }
    return $code
}

if (-not $Device) {
    $online = @(& $AdbPath devices | Select-Object -Skip 1 | Where-Object { $_ -match '^\S+\s+device$' })
    if ($online.Count -eq 1) {
        $Device = ($online[0] -split '\s+')[0]
    } else {
        $Device = Read-Host 'IP do Fire TV (ex.: 192.168.1.8:5555)'
    }
}
if ([string]::IsNullOrWhiteSpace($Device)) { throw 'Nenhum dispositivo foi informado.' }
if ($Device -notmatch ':\d+$') { $Device = $Device + ':5555' }
Write-Host "Conectando ao Fire TV: $Device" -ForegroundColor Cyan
Invoke-Adb @('connect',$Device) -AllowFailure | Out-Null
$state = (& $AdbPath -s $Device get-state 2>&1 | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $state -ne 'device') { throw "Fire TV não está disponível via ADB em $Device. Confirme depuração ADB e aceite a autorização na TV." }

Write-Host 'Instalando Fire Home Bridge sem remover o pacote anterior...' -ForegroundColor Cyan
Invoke-Adb @('-s',$Device,'install','-r',$Apk)

foreach ($permission in @('android.permission.READ_LOGS','android.permission.WRITE_SECURE_SETTINGS')) {
    Write-Host "Concedendo $permission ..." -ForegroundColor Cyan
    Invoke-Adb @('-s',$Device,'shell','pm','grant',$Package,$permission) -AllowFailure | Out-Null
}
Write-Host 'Adicionando o aplicativo à lista de processos em espera (quando suportado)...' -ForegroundColor Cyan
Invoke-Adb @('-s',$Device,'shell','dumpsys','deviceidle','whitelist',('+' + $Package)) -AllowFailure | Out-Null
Write-Host 'Abrindo o aplicativo...' -ForegroundColor Cyan
Invoke-Adb @('-s',$Device,'shell','am','start','-n',($Package + '/.ManagerActivity')) | Out-Null
Write-Host ''
Write-Host 'INSTALAÇÃO CONCLUÍDA.' -ForegroundColor Green
Write-Host 'A instalação antiga foi mantida. Não a desinstale até validar o novo aplicativo.'
Write-Host 'MIGRAÇÃO IMPORTANTE: antes de ativar o novo Guard, desative SOMENTE o Guard antigo em Acessibilidade, sem forçar parada nem desinstalar o app antigo. Isso permite que ele restaure sua configuração original do AlarmManager.'
Write-Host 'Depois de desativar o Guard antigo, confira: adb shell settings get global alarm_manager_constants. Se ainda aparecer min_futurity=0, NÃO ative o novo Guard até restaurar o valor original. Não altere esse parâmetro por tentativa.'
Write-Host 'Só então ative o serviço Fire Home Bridge em Acessibilidade e conceda Uso de Apps se solicitado.'
Write-Host 'O application ID novo exige configurar novamente READ_LOGS, WRITE_SECURE_SETTINGS e Acessibilidade.'
