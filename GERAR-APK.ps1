[CmdletBinding()]
param(
    [switch]$UnsignedOnly,
    [string]$DependencyRoot = 'C:\FireHomeBridge-Dependencies'
)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$Base = $PSScriptRoot
$Work = Join-Path $Base 'FireHomeBridge-work'
$Tools = Join-Path $Work 'tools'
New-Item -ItemType Directory -Force -Path $Work,$Tools,(Join-Path $Base 'SAIDA') | Out-Null
function Say([string]$Message) { Write-Host "`n== $Message ==" -ForegroundColor Cyan }
function Fail([string]$Message) { throw $Message }
function Run-Exe([string]$Exe, [string[]]$ArgList) {
    $oldPreference = $ErrorActionPreference
    try {
        # Alguns executáveis Java escrevem mensagens normais no STDERR. Isso não pode
        # interromper a execução antes de verificarmos o código de saída real.
        $ErrorActionPreference = 'Continue'
        & $Exe @ArgList
        $exitCode = $LASTEXITCODE
    } finally { $ErrorActionPreference = $oldPreference }
    if ($exitCode -ne 0) { Fail "Falha ao executar: $Exe $($ArgList -join ' ') (código $exitCode)." }
}
function Test-ZipArchive([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path)) { return $false }
    try {
        Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction SilentlyContinue
        $archive = [System.IO.Compression.ZipFile]::OpenRead($Path)
        try { return ($archive.Entries.Count -gt 0) }
        finally { $archive.Dispose() }
    } catch { return $false }
}
function Get-FirstFile([string]$Root, [string]$Name) {
    return Get-ChildItem -LiteralPath $Root -Filter $Name -File -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty FullName
}
function Download-File([string]$Url, [string]$Path, [string]$ExpectedSha256 = '') {
    $validExisting = $false
    if (Test-ZipArchive $Path) {
        $validExisting = $true
        if ($ExpectedSha256) {
            $existingHash = (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
            $validExisting = ($existingHash -eq $ExpectedSha256.ToLowerInvariant())
        }
    }
    if ($validExisting) {
        Write-Host "Arquivo já disponível: $Path" -ForegroundColor DarkGreen
        return
    }
    if (Test-Path -LiteralPath $Path) { Remove-Item -LiteralPath $Path -Force }
    $part = $Path + '.part'
    if (Test-Path -LiteralPath $part) { Remove-Item -LiteralPath $part -Force }
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Path) | Out-Null
    Write-Host "Baixando: $Url" -ForegroundColor Yellow
    $downloaded = $false
    $downloadErrors = New-Object System.Collections.Generic.List[string]

    # curl.exe é preferido porque lida bem com redirecionamentos grandes. --noproxy * evita
    # reutilizar variáveis de proxy antigas: a conexão é direta, sem proxy configurado pelo script.
    $curl = Get-Command curl.exe -ErrorAction SilentlyContinue
    if ($curl) {
        $oldPreference = $ErrorActionPreference
        try {
            $ErrorActionPreference = 'Continue'
            & $curl.Source '--noproxy' '*' '--fail' '--location' '--silent' '--show-error' '--retry' '3' '--retry-delay' '2' '--connect-timeout' '30' '--output' $part $Url 2>&1 | ForEach-Object { Write-Host $_ }
            $curlCode = $LASTEXITCODE
            if ($curlCode -eq 0 -and (Test-ZipArchive $part)) { $downloaded = $true }
            else { $downloadErrors.Add("curl.exe terminou com código $curlCode ou recebeu um ZIP inválido.") }
        } catch { $downloadErrors.Add($_.Exception.Message) }
        finally { $ErrorActionPreference = $oldPreference }
    }

    if (-not $downloaded) {
        if (Test-Path -LiteralPath $part) { Remove-Item -LiteralPath $part -Force }
        try {
            [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
            Invoke-WebRequest -UseBasicParsing -Uri $Url -OutFile $part
            if (Test-ZipArchive $part) { $downloaded = $true }
            else { throw 'O servidor respondeu, mas o arquivo recebido não é um ZIP válido.' }
        } catch { $downloadErrors.Add($_.Exception.Message) }
    }

    if (-not $downloaded) {
        if (Test-Path -LiteralPath $part) { Remove-Item -LiteralPath $part -Force }
        throw ("Falha ao baixar a dependência. Verifique a conexão direta com a internet, TLS e espaço em disco. Detalhes: " + ($downloadErrors -join ' | '))
    }

    if ($ExpectedSha256) {
        $actualHash = (Get-FileHash -LiteralPath $part -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($actualHash -ne $ExpectedSha256.ToLowerInvariant()) {
            Remove-Item -LiteralPath $part -Force
            throw "SHA-256 divergente para o download de $Url. O arquivo foi descartado por segurança."
        }
    }
    Move-Item -LiteralPath $part -Destination $Path -Force
    Write-Host "Download validado: $Path" -ForegroundColor Green
}
function Test-Jdk17([string]$CandidateJavac, [ref]$JdkHomeRef, [ref]$VersionTextRef) {
    if (-not $CandidateJavac -or $CandidateJavac -notmatch '[\\/]bin[\\/]javac\.exe$') { return $false }
    $candidateHome = Split-Path (Split-Path $CandidateJavac -Parent) -Parent
    $candidateJava = Join-Path $candidateHome 'bin\java.exe'
    $candidateKeytool = Join-Path $candidateHome 'bin\keytool.exe'
    if (-not (Test-Path -LiteralPath $candidateJava) -or -not (Test-Path -LiteralPath $candidateKeytool)) { return $false }

    # java -version escreve normalmente no STDERR. Start-Process captura o canal sem
    # deixar o PowerShell interpretar a versão como um erro terminante.
    $stdoutFile = Join-Path $Work 'java-version.stdout.txt'
    $stderrFile = Join-Path $Work 'java-version.stderr.txt'
    Remove-Item -LiteralPath $stdoutFile,$stderrFile -Force -ErrorAction SilentlyContinue
    try {
        $process = Start-Process -FilePath $candidateJava -ArgumentList @('-version') -PassThru -Wait -NoNewWindow `
            -RedirectStandardOutput $stdoutFile -RedirectStandardError $stderrFile
        $versionOutput = ''
        if (Test-Path $stderrFile) { $versionOutput += Get-Content -LiteralPath $stderrFile -Raw }
        if (Test-Path $stdoutFile) { $versionOutput += Get-Content -LiteralPath $stdoutFile -Raw }
        if ($process.ExitCode -ne 0 -or $versionOutput -notmatch '(?i)\b(?:openjdk|java)(?:\s+version)?\s+"?17(?:\.|\b)') { return $false }
        $JdkHomeRef.Value = $candidateHome
        $VersionTextRef.Value = $versionOutput.Trim()
        return $true
    } catch { return $false }
    finally { Remove-Item -LiteralPath $stdoutFile,$stderrFile -Force -ErrorAction SilentlyContinue }
}
try {
    Say 'Preparando dependências de compilação'
    $candidateRoots = @(
        $DependencyRoot,
        (Join-Path $Base 'FireHomeBridge-Dependencies'),
        (Join-Path $Base 'ProjectivyBridge-Dependencias'),
        (Join-Path $Base 'DEPENDENCIAS'),
        'C:\FireHomeBridge-Dependencies',
        'C:\ProjectivyBridge-Dependencias'
    ) | Where-Object { $_ } | Select-Object -Unique
    $depRoot = $candidateRoots | Where-Object { Test-Path -LiteralPath $_ -PathType Container } | Select-Object -First 1
    if (-not $depRoot) { $depRoot = $DependencyRoot }
    if (-not (Test-Path -LiteralPath $depRoot -PathType Container)) {
        New-Item -ItemType Directory -Force -Path $depRoot | Out-Null
    }
    $downloadsRoot = Join-Path $depRoot '_downloads'
    New-Item -ItemType Directory -Force -Path $downloadsRoot | Out-Null
    Write-Host "Pasta de dependências: $depRoot" -ForegroundColor Green

    # JDK 17: primeiro reutiliza qualquer JDK válido na pasta. Se não houver, baixa Temurin oficial.
    Say 'Verificando JDK 17'
    $jdkHome = $null
    $javaVersion = $null
    $javacCandidates = @()
    if ($env:JAVA_HOME) { $javacCandidates += (Join-Path $env:JAVA_HOME 'bin\javac.exe') }
    $pathJavac = Get-Command javac.exe -ErrorAction SilentlyContinue
    if ($pathJavac) { $javacCandidates += $pathJavac.Source }
    $javacCandidates += @(Get-ChildItem -LiteralPath $depRoot -Filter 'javac.exe' -File -Recurse -ErrorAction SilentlyContinue |
        Where-Object { $_.FullName -match '[\\/]bin[\\/]javac\.exe$' } | ForEach-Object { $_.FullName })
    $javacCandidates = @($javacCandidates | Where-Object { $_ -and (Test-Path -LiteralPath $_) } | Select-Object -Unique)
    foreach ($candidateJavac in $javacCandidates) {
        if (Test-Jdk17 $candidateJavac ([ref]$jdkHome) ([ref]$javaVersion)) { break }
        $jdkHome = $null
        $javaVersion = $null
    }
    if (-not $jdkHome) {
        $jdkZip = Join-Path $downloadsRoot 'temurin-jdk17-windows-x64.zip'
        $jdkSha = 'eafba0944f777abdc74d5aad16049c9b5a1275b6ce99e2939ba9f7f3e6f08c87'
        Download-File 'https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.21.1%2B2/OpenJDK17U-jdk_x64_windows_hotspot_17.0.21.1_2.zip' $jdkZip $jdkSha
        $jdkExtract = Join-Path $depRoot 'jdk17'
        if (Test-Path $jdkExtract) { Remove-Item -LiteralPath $jdkExtract -Recurse -Force }
        New-Item -ItemType Directory -Force -Path $jdkExtract | Out-Null
        Expand-Archive -LiteralPath $jdkZip -DestinationPath $jdkExtract -Force
        $downloadedJavac = Get-FirstFile $jdkExtract 'javac.exe'
        if (-not (Test-Jdk17 $downloadedJavac ([ref]$jdkHome) ([ref]$javaVersion))) { Fail 'O JDK 17 baixado não passou na validação de versão/ferramentas.' }
    }
    $java = Join-Path $jdkHome 'bin\java.exe'
    $javac = Join-Path $jdkHome 'bin\javac.exe'
    $keytool = Join-Path $jdkHome 'bin\keytool.exe'
    $env:JAVA_HOME = $jdkHome
    $env:Path = (Join-Path $jdkHome 'bin') + ';' + $env:Path
    Write-Host "JDK validado: $javaVersion" -ForegroundColor Green
    Write-Host "Local: $jdkHome"

    # SDK: reutiliza um SDK existente. Se estiver incompleto, instala os componentes oficiais ausentes.
    Say 'Verificando Android SDK e Build Tools'
    $sdkCandidates = @($env:ANDROID_SDK_ROOT, $env:ANDROID_HOME, (Join-Path $depRoot 'android-sdk')) |
        Where-Object { $_ -and (Test-Path -LiteralPath $_ -PathType Container) } | Select-Object -Unique
    $Sdk = $sdkCandidates | Select-Object -First 1
    if (-not $Sdk) {
        $sdkManagerFound = Get-FirstFile $depRoot 'sdkmanager.bat'
        if ($sdkManagerFound -and $sdkManagerFound -match '[\\/]cmdline-tools[\\/]') {
            $Sdk = Split-Path (Split-Path (Split-Path (Split-Path $sdkManagerFound -Parent) -Parent) -Parent) -Parent
        } else { $Sdk = Join-Path $depRoot 'android-sdk' }
    }
    New-Item -ItemType Directory -Force -Path $Sdk | Out-Null
    $androidJar = Join-Path $Sdk 'platforms\android-36\android.jar'
    $buildTools = Join-Path $Sdk 'build-tools\36.0.0'
    $aapt2 = Join-Path $buildTools 'aapt2.exe'
    $d8Jar = Join-Path $buildTools 'lib\d8.jar'
    $apksignerJar = Join-Path $buildTools 'lib\apksigner.jar'
    $zipalign = Join-Path $buildTools 'zipalign.exe'
    $sdkMissing = @($androidJar,$aapt2,$d8Jar,$apksignerJar,$zipalign) | Where-Object { -not (Test-Path -LiteralPath $_) }

    $sdkManager = Join-Path $Sdk 'cmdline-tools\latest\bin\sdkmanager.bat'
    if ($sdkMissing) {
        if (-not (Test-Path -LiteralPath $sdkManager)) {
            Say 'Baixando ferramentas oficiais do Android'
            $cmdZip = Join-Path $downloadsRoot 'android-commandlinetools-win.zip'
            $cmdSha = '90ae805d20434428bffcb699c290860f19bb5f66a67e6b330067e3de801fb04a'
            Download-File 'https://dl.google.com/android/repository/commandlinetools-win-15859902_latest.zip' $cmdZip $cmdSha
            $cmdTemp = Join-Path $Work 'android-commandlinetools-extract'
            if (Test-Path $cmdTemp) { Remove-Item -LiteralPath $cmdTemp -Recurse -Force }
            Expand-Archive -LiteralPath $cmdZip -DestinationPath $cmdTemp -Force
            $cmdSource = Join-Path $cmdTemp 'cmdline-tools'
            if (-not (Test-Path (Join-Path $cmdSource 'bin\sdkmanager.bat'))) { Fail 'O ZIP do Android SDK não contém cmdline-tools\bin\sdkmanager.bat.' }
            $cmdLatest = Join-Path $Sdk 'cmdline-tools\latest'
            New-Item -ItemType Directory -Force -Path (Split-Path -Parent $cmdLatest) | Out-Null
            if (Test-Path $cmdLatest) { Remove-Item -LiteralPath $cmdLatest -Recurse -Force }
            Move-Item -LiteralPath $cmdSource -Destination $cmdLatest
            Remove-Item -LiteralPath $cmdTemp -Recurse -Force
        }
        if (-not (Test-Path -LiteralPath $sdkManager)) { Fail "sdkmanager.bat não encontrado após preparar as ferramentas: $sdkManager" }
        $env:ANDROID_HOME = $Sdk
        $env:ANDROID_SDK_ROOT = $Sdk
        Say 'Instalando Android API 36 e Build Tools 36.0.0'
        $yesInput = ((1..60 | ForEach-Object { 'y' }) -join "`n") + "`n"
        $oldPreference = $ErrorActionPreference
        try {
            $ErrorActionPreference = 'Continue'
            $yesInput | & $sdkManager "--sdk_root=$Sdk" '--licenses' 2>&1 | ForEach-Object { Write-Host $_ }
            $licenseExit = $LASTEXITCODE
            if ($licenseExit -ne 0) { Fail "O Android SDK não conseguiu registrar as licenças (código $licenseExit)." }
            & $sdkManager "--sdk_root=$Sdk" 'platforms;android-36' 'build-tools;36.0.0' 2>&1 | ForEach-Object { Write-Host $_ }
            $installExit = $LASTEXITCODE
            if ($installExit -ne 0) { Fail "O Android SDK não conseguiu instalar API 36/Build Tools 36.0.0 (código $installExit)." }
        } finally { $ErrorActionPreference = $oldPreference }
    }
    foreach ($required in @($androidJar,$aapt2,$d8Jar,$apksignerJar,$zipalign)) {
        if (-not (Test-Path -LiteralPath $required)) { Fail "Componente Android ausente após instalação: $required" }
    }
    $env:ANDROID_HOME = $Sdk
    $env:ANDROID_SDK_ROOT = $Sdk
    Write-Host "Android SDK validado: $Sdk" -ForegroundColor Green
    Write-Host 'Compile SDK API 36 + Build Tools 36.0.0: OK (minSdk 25 / targetSdk 36; Fire OS 6–16 Android-based)' -ForegroundColor Green

    # Projeto Android independente contido neste pacote (sem baixar ou compilar fontes de launcher de terceiros).
    Say 'Preparando código-fonte independente do Fire Home Bridge'
    $appRoot = Join-Path $Work 'app'
    if (Test-Path $appRoot) { Remove-Item -LiteralPath $appRoot -Recurse -Force }
    $appSrcDir = Join-Path $appRoot 'src\com\firehome\manager'
    $appResDir = Join-Path $appRoot 'res'
    New-Item -ItemType Directory -Force -Path $appSrcDir,(Join-Path $appResDir 'drawable'),(Join-Path $appResDir 'values'),(Join-Path $appResDir 'xml') | Out-Null

    $baseManifest = Join-Path $Base 'AndroidManifest.xml'
    $baseStrings = Join-Path $Base 'res\values\strings.xml'
    $baseGuardXml = Join-Path $Base 'res\xml\guard.xml'
    foreach ($requiredFile in @($baseManifest,$baseStrings,$baseGuardXml)) {
        if (-not (Test-Path -LiteralPath $requiredFile)) { Fail "Arquivo obrigatório ausente: $requiredFile" }
    }
    Copy-Item -LiteralPath $baseManifest -Destination (Join-Path $appRoot 'AndroidManifest.xml') -Force
    Copy-Item -LiteralPath $baseStrings -Destination (Join-Path $appResDir 'values\strings.xml') -Force
    Copy-Item -LiteralPath $baseGuardXml -Destination (Join-Path $appResDir 'xml\guard.xml') -Force

    foreach ($assetName in @('fire_home_manager_icon.xml','fire_home_manager_banner.xml','ic_fhm_home.xml','ic_fhm_launchers.xml','ic_fhm_perf.xml','ic_fhm_update.xml','ic_fhm_settings.xml','ic_fhm_logs.xml','ic_fhm_ram.xml')) {
        $assetSource = Join-Path $Base ('res\drawable\' + $assetName)
        if (-not (Test-Path -LiteralPath $assetSource)) { Fail "Recurso visual obrigatório ausente: $assetSource" }
        Copy-Item -LiteralPath $assetSource -Destination (Join-Path $appResDir ('drawable\' + $assetName)) -Force
    }

    $requiredJavaSources = @(
        'Guard.java','AlarmTuning.java','AlarmConfig.java','HomeLaunchPolicy.java',
        'HomeRequestGate.java','HomeLogParser.java','HomeLogcatWatcher.java',
        'LauncherCatalog.java','LauncherController.java','Keeper.java','BootReceiver.java',
        'ApkProvider.java','RamCleanupPolicy.java','RamGuardian.java','ManagerActivity.java','ProductIdentity.java'
    )
    foreach ($sourceName in $requiredJavaSources) {
        $sourcePath = Join-Path $Base ('src\' + $sourceName)
        if (-not (Test-Path -LiteralPath $sourcePath)) { Fail "Fonte Java obrigatória ausente: $sourcePath" }
        Copy-Item -LiteralPath $sourcePath -Destination (Join-Path $appSrcDir $sourceName) -Force
    }

    Say 'Executando validações estáticas do projeto independente'
    $guardSource = Get-Content -LiteralPath (Join-Path $appSrcDir 'Guard.java') -Raw
    $launcherControllerSource = Get-Content -LiteralPath (Join-Path $appSrcDir 'LauncherController.java') -Raw
    $watchSource = Get-Content -LiteralPath (Join-Path $appSrcDir 'HomeLogcatWatcher.java') -Raw
    $parserSource = Get-Content -LiteralPath (Join-Path $appSrcDir 'HomeLogParser.java') -Raw
    $gateSource = Get-Content -LiteralPath (Join-Path $appSrcDir 'HomeRequestGate.java') -Raw
    $keeperSource = Get-Content -LiteralPath (Join-Path $appSrcDir 'Keeper.java') -Raw
    $bootSource = Get-Content -LiteralPath (Join-Path $appSrcDir 'BootReceiver.java') -Raw
    $providerSource = Get-Content -LiteralPath (Join-Path $appSrcDir 'ApkProvider.java') -Raw
    $ramPolicyCheck = Get-Content -LiteralPath (Join-Path $appSrcDir 'RamCleanupPolicy.java') -Raw
    $guardianCheck = Get-Content -LiteralPath (Join-Path $appSrcDir 'RamGuardian.java') -Raw
    $managerCheck = Get-Content -LiteralPath (Join-Path $appSrcDir 'ManagerActivity.java') -Raw
    $productIdentitySource = Get-Content -LiteralPath (Join-Path $appSrcDir 'ProductIdentity.java') -Raw
    $manifestIdentityText = Get-Content -LiteralPath (Join-Path $appRoot 'AndroidManifest.xml') -Raw
    $appIdContract = [regex]::Match($productIdentitySource, 'ANDROID_APPLICATION_ID\s*=\s*"([^"]+)"')
    $manifestAppId = [regex]::Match($manifestIdentityText, '<manifest[^>]+package="([^"]+)"')
    if (-not $appIdContract.Success -or -not $manifestAppId.Success -or $appIdContract.Groups[1].Value -ne $manifestAppId.Groups[1].Value) { Fail 'O applicationId do manifesto diverge da identidade independente do produto.' }
    if (-not $manifestIdentityText.Contains('com.firehome.manager.apkprovider') -or -not $manifestIdentityText.Contains('com.firehome.manager.permission.INTERNAL')) { Fail 'A autoridade do provider ou a permissão interna legada foi alterada.' }
    if (-not $watchSource.Contains('"bridge_controls"') -or -not $guardianCheck.Contains('"bridge_settings"') -or -not (Get-Content -LiteralPath (Join-Path $appSrcDir 'Keeper.java') -Raw).Contains('"projectivy_bridge_keeper"')) { Fail 'Um identificador persistido legado foi alterado sem migração.' }
    $appStringsContract = Get-Content -LiteralPath (Join-Path $appResDir 'values\strings.xml') -Raw
    $appNameMatch = [regex]::Match($appStringsContract, '<string\s+name="app_name">([^<]+)</string>')
    $productNameMatch = [regex]::Match($productIdentitySource, 'NAME\s*=\s*"([^"]+)"')
    if (-not $appNameMatch.Success -or -not $productNameMatch.Success -or $appNameMatch.Groups[1].Value -ne $productNameMatch.Groups[1].Value) { Fail 'O nome visível no launcher diverge da marca definida em ProductIdentity.' }
    $allJavaText = (Get-ChildItem -LiteralPath $appSrcDir -Filter '*.java' -File -Recurse | ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw }) -join "`n"
    if ($allJavaText -match '\bLauncherBridge\b|isValidBridgeTarget|homeBridgeStateValue|settingsBridgeStateValue|latestBridgeCpuPercent') { Fail 'Identificador antigo de implementação permaneceu após a refatoração.' }

    if (-not $guardSource.Contains('HomeRequestGate') -or -not $guardSource.Contains('ACTION_HOME_SIGNAL') -or -not $guardSource.Contains('ACTION_CLOSE_SYSTEM_DIALOGS') -or -not $guardSource.Contains('KEY_WINDOWS_CHANGED_ENABLED')) { Fail 'O Guard universal precisa conter o gate HOME e os sinais antecipados.' }
    if ($guardSource.Contains('Home.inFront') -or $guardSource.Contains('Home.woke') -or $guardSource.Contains('OwnWindow')) { Fail 'O Guard ainda contém referências legadas removidas do código independente.' }
    if ($gateSource.Contains('MAX_EARLY_REQUESTS_PER_BURST')) { Fail 'HomeRequestGate ainda contém teto global que bloqueava pressionamentos repetidos de HOME.' }
    $homePolicySource = Get-Content -LiteralPath (Join-Path $appSrcDir 'HomeLaunchPolicy.java') -Raw
    if ($homePolicySource -notmatch '(?s)void\s+request\s*\(long\s+now\)\s*\{[^}]*attempts\s*=\s*0\s*;[^}]*nextAttemptAt\s*=\s*now\s*;') { Fail 'Todo HOME aprovado pelo gate precisa iniciar imediatamente uma nova tentativa.' }
    if ($homePolicySource.Contains('NEW_REQUEST_GUARD_MS') -or $homePolicySource.Contains('lastAttemptAt > 0L && now - lastAttemptAt')) { Fail 'HomeLaunchPolicy não pode aplicar um segundo bloqueio temporal após o gate.' }
    if ($guardSource -match 'TYPE_ACCESSIBILITY_OVERLAY|TYPE_APPLICATION_OVERLAY|MediaProjection|PixelFormat|WindowManager.LayoutParams') { Fail 'O caminho HOME não pode criar overlay preto ou captura visual sintética.' }
    if ($managerCheck -match 'Testar cobertura escura|Cobertura escura experimental|instant_cover_v2') { Fail 'A interface não pode oferecer cobertura preta como substituto da transição real.' }
    if ($guardSource.Contains('alarmInFlight') -or $guardSource.Contains('alarmWatchdog')) { Fail 'O caminho AlarmManager ainda pode descartar pressionamentos por um bloqueio in-flight.' }
    if ($watchSource -notmatch 'threadtime' -or $watchSource -notmatch 'epoch' -or $watchSource -notmatch 'uid' -or -not $watchSource.Contains('isSettingsOnlyCaller') -or -not $parserSource.Contains('writerUid != SYSTEM_UID') -or -not $parserSource.Contains('android\\.intent\\.category\\.HOME')) { Fail 'Formato/validação do watcher logcat não corresponde ao parser testado.' }
    foreach ($requiredGuardToken in @('KEYCODE_HOME','targetAvailable()','tryDirectLaunch(','scheduleAlarmLaunch(','HomeLaunchPolicy','ACTION_START','ACTION_STATUS','ACTION_TARGET_CHANGED','LauncherController.buildLaunchIntent','AlarmTuning.engage(this)','AlarmTuning.release(this)','recordTargetArrival()','RamGuardian.scheduleAfterHome(this)','RamGuardian.recordForegroundApp','RamGuardian.onSystemTrimMemory')) {
        if (-not $guardSource.Contains($requiredGuardToken)) { Fail "Guard imediato incompleto; token ausente: $requiredGuardToken" }
    }
    if (-not $launcherControllerSource.Contains('FLAG_ACTIVITY_NO_ANIMATION')) { Fail 'LauncherController precisa manter FLAG_ACTIVITY_NO_ANIMATION na montagem do Intent.' }
    if ($guardSource -notmatch '(?s)if\s*\(Build\.VERSION\.SDK_INT\s*==\s*28\s*&&\s*enabled\)\s*\{\s*AlarmTuning\.engage\(this\);\s*\}\s*else\s*\{\s*AlarmTuning\.release\(this\);\s*\}') {
        Fail 'O Guard precisa restaurar ajustes globais órfãos em APIs diferentes da 28 ao conectar.'
    }
    if ($guardSource -notmatch 'HomeRequestGate\.SignalKind' -or -not $guardSource.Contains('SignalKind.WINDOW') -or -not $guardSource.Contains('SignalKind.RECOVERY')) { Fail 'O Guard precisa separar sinais EARLY, WINDOW e RECOVERY no gate.' }
    if ($guardSource.Contains('Filter.watch(this)') -or $guardSource.Contains('HomeRetry')) { Fail 'O Guard ainda contém dependências removidas do caminho HOME antigo.' }
    if ($guardSource.Contains('startForegroundService(i)') -or $guardSource.Contains('event.getWindowChanges()')) { Fail 'O Guard contém chamadas diretas de API 26/28 incompatíveis com android-25.' }
    if (-not $guardSource.Contains('isActiveWindowChange') -or -not $guardSource.Contains('hasCompetingAccessibilityOverride')) { Fail 'O Guard universal precisa incluir reflexão API 28 e detector de concorrência Override.' }
    if ($watchSource -match 'extends\s+Service|startForeground\s*\(|NotificationChannel|Notification\.Builder') { Fail 'O watcher HOME deve ser um worker leve dentro do Guard, sem FGS/notification.' }
    if ($watchSource -notmatch 'static\s+void\s+start\s*\(Context\s+context,\s*boolean\s+restart\)' -or $watchSource -notmatch 'ProcessBuilder' -or $watchSource -notmatch 'READ_LOGS') { Fail 'O watcher HOME não contém inicialização in-process, leitura logcat e verificação READ_LOGS.' }
    if ($guardSource -notmatch 'HomeLogcatWatcher\.start\(this,\s*restart\)' -or $guardSource -notmatch 'HomeLogcatWatcher\.stop\(this\)') { Fail 'Guard deve hospedar e encerrar o watcher HOME sem iniciar outro Service.' }
    if ($guardSource -notmatch '(?s)private\s+void\s+startHomeWatcher\(boolean\s+restart\)\s*\{\s*//.*?Build\.VERSION\.SDK_INT\s*<\s*28.*?HomeLogcatWatcher\.stop\(this\);\s*return;') { Fail 'Fire OS 6/API 25–27 deve usar Keeper sem iniciar o processo utilitário logcat.' }

    # Política HOME, parser logcat, catálogo e política de RAM são testados sem Android, dispositivo ou sleeps.
    Say 'Validando política HOME, gate repetido, parser do logcat, catálogo e política de RAM'
    $homeTestDir = Join-Path $Work 'home-tests'
    if (Test-Path $homeTestDir) { Remove-Item -LiteralPath $homeTestDir -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $homeTestDir | Out-Null
    $policySources = @(
        (Join-Path $Base 'src\HomeLaunchPolicy.java'),
        (Join-Path $Base 'src\HomeRequestGate.java'),
        (Join-Path $Base 'src\HomeLogParser.java'),
        (Join-Path $Base 'src\AlarmConfig.java'),
        (Join-Path $Base 'src\LauncherCatalog.java'),
        (Join-Path $Base 'src\RamCleanupPolicy.java'),
        (Join-Path $Base 'src\ProductIdentity.java'),
        (Join-Path $Base 'tests\HomeLaunchPolicyTest.java'),
        (Join-Path $Base 'tests\HomeRequestGateTest.java'),
        (Join-Path $Base 'tests\HomeLogParserTest.java'),
        (Join-Path $Base 'tests\AlarmConfigTest.java'),
        (Join-Path $Base 'tests\LauncherCatalogTest.java'),
        (Join-Path $Base 'tests\RamCleanupPolicyTest.java'),
        (Join-Path $Base 'tests\ProductIdentityTest.java')
    )
    foreach ($policySource in $policySources) {
        if (-not (Test-Path -LiteralPath $policySource)) { Fail "Teste obrigatório ausente: $policySource" }
    }
    Run-Exe $javac (@('--release','8','-Xlint:-options','-encoding','UTF-8','-d',$homeTestDir) + $policySources)
    Run-Exe $java @('-cp',$homeTestDir,'com.firehome.manager.HomeLaunchPolicyTest')
    Run-Exe $java @('-cp',$homeTestDir,'com.firehome.manager.HomeRequestGateTest')
    Run-Exe $java @('-cp',$homeTestDir,'com.firehome.manager.HomeLogParserTest')
    Run-Exe $java @('-cp',$homeTestDir,'com.firehome.manager.AlarmConfigTest')
    Run-Exe $java @('-cp',$homeTestDir,'com.firehome.manager.LauncherCatalogTest')
    Run-Exe $java @('-cp',$homeTestDir,'com.firehome.manager.RamCleanupPolicyTest')
    Run-Exe $java @('-cp',$homeTestDir,'com.firehome.manager.ProductIdentityTest')

    if ($keeperSource -notmatch 'LauncherController\.resolveActiveOrFallback' -or $keeperSource -notmatch 'GET_USAGE_STATS|UsageStatsManager' -or $keeperSource -notmatch 'isMasterEnabled' -or $keeperSource -notmatch 'static void stop' -or $keeperSource -match 'firstStart\(\)') { Fail 'O fallback Keeper não passou na validação estática.' }
    if ($keeperSource -notmatch 'NotificationChannel' -or $keeperSource -notmatch 'startForegroundService' -or $keeperSource -notmatch 'LEGACY_NOTIFICATION_CHANNEL_ID') { Fail 'Keeper não contém o canal/arranque foreground necessário para API 26/27.' }
    if ($bootSource -notmatch 'ACTION_MY_PACKAGE_REPLACED') { Fail 'BootReceiver precisa reiniciar o Keeper após boot e atualização do aplicativo.' }
    if (-not $providerSource.Contains('isSafeApkFilename')) { Fail 'ApkProvider precisa validar nomes de arquivo APK.' }

    foreach ($requiredPolicyToken in @('supportsCrossAppBackgroundCleanup','com.amazon.minitv.android.app','com.amazon.bueller.music','com.amazon.gamehub','com.amazon.spiderpork','com.amazon.webview.chromium','com.google.android.gms','com.android.providers.tv','computePressureFloorBytes','computeAutoRestartCooldownMs','isBatchSafeCandidate','isEligibleAutoTarget','isActiveWorkerReason','isChannelSyncPackage','classifyKillOutcome')) {
        if (-not $ramPolicyCheck.Contains($requiredPolicyToken)) { Fail "Política de RAM incompleta; token ausente: $requiredPolicyToken" }
    }
    if (-not $ramPolicyCheck.Contains('return sdkInt < 34;')) { Fail 'A política de RAM precisa bloquear encerramentos de terceiros no Android 14/API 34+.' }
    if ($ramPolicyCheck -notmatch '(?s)if\s*\(activeWorker\)\s*return\s*false;.*if\s*\(tier\s*==\s*TIER_CACHED\)\s*return\s*true;') { Fail 'RamCleanupPolicy precisa proteger activeWorker antes de liberar TIER_CACHED.' }
    if ($ramPolicyCheck.Contains('com.amazon.hedwig') -or $ramPolicyCheck.Contains('com.amazon.tahoe') -or $ramPolicyCheck.Contains('com.amazon.recess') -or $ramPolicyCheck.Contains('com.amazon.firebat')) { Fail 'Pacote não verificado encontrado em RamCleanupPolicy.' }

    foreach ($requiredGuardianToken in @('recordForegroundApp','scheduleAfterHome','onSystemTrimMemory','lastUserAppPkg','isProtectedCriticalPackage','isAmazonFamily','measureBackgroundPss','isActiveWorkerProcess','snapshotBackgroundPids','android.net.VpnService','TRANSPORT_VPN','hasLauncherEntry','FLAG_PERSISTENT','blockedActivePkgs','RamCleanupPolicy','PID não verificável no API 29+')) {
        if (-not $guardianCheck.Contains($requiredGuardianToken)) { Fail "Guardião de RAM incompleto; token ausente: $requiredGuardianToken" }
    }
    if (-not $guardianCheck.Contains('supportsCrossAppBackgroundCleanup(Build.VERSION.SDK_INT)')) { Fail 'RamGuardian precisa ser somente passivo no Android 14/API 34+.' }
    if ($guardianCheck.Contains('System.gc()') -or $guardianCheck.Contains('force-stop') -or $guardianCheck.Contains('com.amazon.hedwig') -or $guardianCheck.Contains('com.amazon.tahoe') -or $guardianCheck.Contains('com.amazon.recess') -or $guardianCheck.Contains('com.amazon.firebat')) { Fail 'Operação ou pacote não verificado encontrado no RamGuardian.' }

    foreach ($requiredManagerToken in @('performanceTicker','FrameMetrics','frameDeadlineNs','samplePerformance','startBenchmark','homeLatencySummary','thermalSummary','scanBackgroundProcesses','measureCurrentBackgroundPss','isSafeOptionalAmazonPackage','isProtectedCriticalPackage','executeSafeCleanup','workerExecutor','RamBarView','processCleanupResult','Keeper.start(this)','Keeper.stop(this)','Settings.ACTION_USAGE_ACCESS_SETTINGS','protectedRecent','overrideContentionSummary','LauncherController','inspectCatalog','snapshotBackgroundPids','PID não verificável no API 29+')) {
        if (-not $managerCheck.Contains($requiredManagerToken)) { Fail "Gerenciador incompleto; token ausente: $requiredManagerToken" }
    }
    if (-not $managerCheck.Contains('supportsCrossAppBackgroundCleanup(Build.VERSION.SDK_INT)')) { Fail 'ManagerActivity precisa bloquear limpeza manual no Android 14/API 34+.' }
    if ($managerCheck.Contains('System.gc()') -or $managerCheck.Contains('force-stop') -or $managerCheck.Contains('CLEANUP_ALLOWLIST')) { Fail 'Foi encontrada limpeza genérica não permitida no gerenciador.' }
    if ($managerCheck.Contains('killBackgroundProcesses') -and (-not $managerCheck.Contains('isProtectedCriticalPackage') -or -not $ramPolicyCheck.Contains('com.amazon.minitv.android.app') -or -not $ramPolicyCheck.Contains('com.amazon.bueller.music') -or -not $ramPolicyCheck.Contains('com.amazon.gamehub') -or -not $ramPolicyCheck.Contains('com.amazon.spiderpork') -or -not $managerCheck.Contains('measureCurrentBackgroundPss'))) { Fail 'A limpeza seletiva não está protegida com denylist e revalidação.' }
    if ($managerCheck -notmatch '(?s)isActiveWorkerAtCleanup\(am, candidate\).*?killBackgroundProcesses\(candidate\.packageName\)') { Fail 'A limpeza manual precisa revalidar workers imediatamente antes da solicitação.' }
    if ($guardianCheck -notmatch '(?s)hasActiveWorkerPackageNow\(am, pkg\).*?killBackgroundProcesses\(pkg\)') { Fail 'RamGuardian precisa revalidar workers imediatamente antes da solicitação automática.' }
    if ($managerCheck.Contains('setEllipsize(') -or $managerCheck.Contains('button.setSingleLine(true)') -or $managerCheck.Contains('label.setSingleLine(true)')) { Fail 'ManagerActivity ainda contém truncamento forçado em textos da interface.' }

    $strings = Get-Content -LiteralPath (Join-Path $appResDir 'values\strings.xml') -Raw
    if ($strings -match '(?<!\\)''(?![^<]*>)') { Fail 'Encontrado apóstrofo não escapado em strings.xml; o aapt2 rejeitaria o recurso.' }
    if ($strings -notmatch 'Fire Home Bridge - Serviço HOME' -or $strings -notmatch 'Fire Home Bridge') { Fail 'Strings obrigatórias de marca ausentes em strings.xml.' }

    $manifestFile = Join-Path $appRoot 'AndroidManifest.xml'
    [xml]$manifestXml = Get-Content -LiteralPath $manifestFile -Raw
    $androidNs = 'http://schemas.android.com/apk/res/android'
    $nsMgr = [System.Xml.XmlNamespaceManager]::new($manifestXml.NameTable)
    $nsMgr.AddNamespace('android',$androidNs)
    if (-not $manifestXml.SelectSingleNode('/manifest/queries/intent/category[@android:name="android.intent.category.HOME"]',$nsMgr)) { Fail 'O manifesto precisa declarar visibilidade de atividades HOME para package discovery em Android 11+.' }
    if (-not $manifestXml.SelectSingleNode('/manifest/queries/intent/category[@android:name="android.intent.category.LEANBACK_LAUNCHER"]',$nsMgr) -or -not $manifestXml.SelectSingleNode('/manifest/queries/intent/category[@android:name="android.intent.category.LAUNCHER"]',$nsMgr)) { Fail 'O manifesto precisa permitir descoberta de launchers Leanback e Android comuns em Android 11+.' }
    if ($manifestXml.SelectSingleNode('/manifest/application/activity[@android:name=".Home"]',$nsMgr)) { Fail 'Atividade .Home legada não deve existir no manifesto independente.' }
    if (-not $manifestXml.SelectSingleNode('/manifest/application/activity[@android:name=".ManagerActivity"]/intent-filter',$nsMgr)) { Fail 'ManagerActivity não foi registrada como aplicativo de TV.' }
    if (-not $manifestXml.SelectSingleNode('/manifest/application/provider[@android:name=".ApkProvider"]',$nsMgr)) { Fail 'ApkProvider não foi registrado; o instalador interno não funcionaria.' }
    $applicationNode = $manifestXml.SelectSingleNode('/manifest/application')
    if ($applicationNode.GetAttribute('icon',$androidNs) -ne '@drawable/fire_home_manager_icon' -or $applicationNode.GetAttribute('banner',$androidNs) -ne '@drawable/fire_home_manager_banner') { Fail 'Ícone ou banner do gerenciador não foi configurado.' }
    if (-not $manifestXml.SelectSingleNode('/manifest/uses-permission[@android:name="android.permission.KILL_BACKGROUND_PROCESSES"]',$nsMgr)) { Fail 'Permissão necessária à limpeza seletiva ausente.' }
    if (-not $manifestXml.SelectSingleNode('/manifest/uses-permission[@android:name="android.permission.READ_LOGS"]',$nsMgr)) { Fail 'Permissão READ_LOGS não foi declarada; o detector antecipado não funcionaria.' }
    $watchNodeFinal = $manifestXml.SelectSingleNode('/manifest/application/service[@android:name=".HomeLogcatWatcher"]',$nsMgr)
    if ($watchNodeFinal) { Fail 'HomeLogcatWatcher não deve ser um FGS separado; o watcher roda dentro do Guard para evitar restrições de início em Android 12+.' }
    if (-not $manifestXml.SelectSingleNode('/manifest/uses-permission[@android:name="android.permission.WRITE_SECURE_SETTINGS"]',$nsMgr)) { Fail 'Permissão WRITE_SECURE_SETTINGS ausente; a otimização do alarme HOME não ficaria disponível.' }
    if (-not $manifestXml.SelectSingleNode('/manifest/permission[@android:name="com.firehome.manager.permission.INTERNAL"]',$nsMgr) -or -not $manifestXml.SelectSingleNode('/manifest/uses-permission[@android:name="com.firehome.manager.permission.INTERNAL"]',$nsMgr)) { Fail 'A permissão interna de broadcasts não foi declarada/solicitada.' }
    $bootNodeFinal = $manifestXml.SelectSingleNode('/manifest/application/receiver[@android:name=".BootReceiver"]',$nsMgr)
    if (-not $bootNodeFinal -or $bootNodeFinal.SelectSingleNode('intent-filter/action[@android:name="android.intent.action.MY_PACKAGE_REPLACED"]',$nsMgr) -eq $null) { Fail 'BootReceiver precisa reiniciar o Keeper após boot e atualização do aplicativo.' }
    $guardXmlFinal = Get-Content -LiteralPath (Join-Path $appResDir 'xml\guard.xml') -Raw
    if ($guardXmlFinal -notmatch 'canRequestFilterKeyEvents="true"' -or $guardXmlFinal -notmatch 'flagRequestFilterKeyEvents') { Fail 'O Guard não habilita o caminho HOME por tecla.' }
    $usagePermissionFinal = $manifestXml.SelectSingleNode('/manifest/uses-permission[@android:name="android.permission.PACKAGE_USAGE_STATS"]',$nsMgr)
    if (-not $usagePermissionFinal -or $usagePermissionFinal.HasAttribute('maxSdkVersion',$androidNs)) { Fail 'PACKAGE_USAGE_STATS precisa permanecer disponível em API 25, 28 e 30.' }
    if ($manifestXml.SelectSingleNode('/manifest/uses-permission[@android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE"]',$nsMgr)) { Fail 'O aplicativo não deve solicitar FGS specialUse para o watcher HOME; isso evita política e permissões desnecessárias.' }
    if ($guardSource -notmatch 'registerReceiverCompat' -or -not $guardSource.Contains('Integer.valueOf(exported ? 2 : 4)')) { Fail 'Receivers dinâmicos precisam definir RECEIVER_EXPORTED/NOT_EXPORTED em API33+.' }
    if ($guardSource -notmatch 'setPendingIntentCreatorBackgroundActivityStartMode') { Fail 'PendingIntent precisa declarar o privilégio BAL do criador em API35+.' }
    if ($managerCheck -notmatch 'applySafeInsets' -or $managerCheck -notmatch 'registerPredictiveBackCallback') { Fail 'ManagerActivity precisa tratar edge-to-edge e Predictive Back em API35/36.' }
    if ($manifestXml.SelectSingleNode('/manifest/application', $nsMgr).GetAttribute('enableOnBackInvokedCallback',$androidNs) -ne 'true') { Fail 'Predictive Back precisa estar habilitado no manifesto para API33+.' }

    Say 'Compilando o APK independente do Fire Home Bridge'
    $buildDir = Join-Path $Work 'build'
    $genDir = Join-Path $Work 'gen'
    $classesDir = Join-Path $Work 'classes'
    if (Test-Path $buildDir) { Remove-Item $buildDir -Recurse -Force }
    foreach ($dir in @($buildDir,$genDir,$classesDir)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
    $resZip = Join-Path $Work 'resources.zip'
    $unsignedApk = Join-Path $Work 'unsigned.apk'
    $alignedApk = Join-Path $Work 'aligned.apk'
    $finalApk = Join-Path $buildDir 'FireHomeBridge.apk'
    $identitySource = Get-Content -LiteralPath (Join-Path $appSrcDir 'ProductIdentity.java') -Raw
    $identityVersionMatch = [regex]::Match($identitySource, '(?m)static\s+final\s+String\s+VERSION\s*=\s*"([^"]+)"')
    $identityVersionNameMatch = [regex]::Match($identitySource, '(?m)static\s+final\s+String\s+VERSION_NAME\s*=\s*"([^"]+)"')
    $identityVersionCodeMatch = [regex]::Match($identitySource, '(?m)static\s+final\s+int\s+VERSION_CODE\s*=\s*(\d+)\s*;')
    $identityApplicationIdMatch = [regex]::Match($identitySource, '(?m)static\s+final\s+String\s+ANDROID_APPLICATION_ID\s*=\s*"([^"]+)"')
    if (-not $identityVersionMatch.Success -or -not $identityVersionNameMatch.Success -or -not $identityVersionCodeMatch.Success -or -not $identityApplicationIdMatch.Success) {
        Fail 'ProductIdentity.java não contém metadados completos de versão e applicationId.'
    }
    $versionName = $identityVersionNameMatch.Groups[1].Value
    $versionCode = [int]$identityVersionCodeMatch.Groups[1].Value
    if ($versionCode -lt 43 -or $versionName -ne $identityVersionMatch.Groups[1].Value) {
        Fail 'ProductIdentity possui versionCode regressivo ou versionName inconsistente para 4.0.0.'
    }
    $manifestPackageMatch = [regex]::Match((Get-Content -LiteralPath $manifestFile -Raw), '(?m)<manifest[^>]+package="([^"]+)"')
    if (-not $manifestPackageMatch.Success -or $manifestPackageMatch.Groups[1].Value -ne $identityApplicationIdMatch.Groups[1].Value) {
        Fail 'applicationId do manifesto diverge da identidade independente em ProductIdentity.'
    }
    Run-Exe $aapt2 @('compile','--dir',$appResDir,'-o',$resZip)
    Run-Exe $aapt2 @('link','-I',$androidJar,'--manifest',$manifestFile,$resZip,'--min-sdk-version','25','--target-sdk-version','36','--version-code',[string]$versionCode,'--version-name',$versionName,'--java',$genDir,'-o',$unsignedApk)

    # Os arquivos de resposta usam caminhos relativos em ASCII, para funcionar também quando
    # a pasta do usuário do Windows contém acentos.
    $generatedCopy = Join-Path $appRoot 'generated-src'
    if (Test-Path $generatedCopy) { Remove-Item $generatedCopy -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $generatedCopy | Out-Null
    Copy-Item -Path (Join-Path $genDir '*') -Destination $generatedCopy -Recurse -Force
    $javaFiles = @()
    $javaFiles += Get-ChildItem (Join-Path $appRoot 'src') -Recurse -File -Filter '*.java' | ForEach-Object { $_.FullName.Substring($appRoot.Length + 1).Replace('\','/') }
    $javaFiles += Get-ChildItem $generatedCopy -Recurse -File -Filter '*.java' | ForEach-Object { $_.FullName.Substring($appRoot.Length + 1).Replace('\','/') }
    $sourceList = Join-Path $Work 'java-sources.txt'
    $javaFiles | Set-Content -LiteralPath $sourceList -Encoding ASCII
    Push-Location $appRoot
    try { Run-Exe $javac @('--release','8','-Xlint:-options','-encoding','UTF-8','-classpath',$androidJar,'-d',$classesDir,('@' + $sourceList)) }
    finally { Pop-Location }

    $classFiles = Get-ChildItem $classesDir -Recurse -File -Filter '*.class' | ForEach-Object { $_.FullName.Substring($classesDir.Length + 1).Replace('\','/') }
    $classList = Join-Path $Work 'java-classes.txt'
    $classFiles | Set-Content -LiteralPath $classList -Encoding ASCII
    Push-Location $classesDir
    try { Run-Exe $java @('-cp',$d8Jar,'com.android.tools.r8.D8','--release','--min-api','25','--lib',$androidJar,'--output',$Work,('@' + $classList)) }
    finally { Pop-Location }
    $dex = Join-Path $Work 'classes.dex'
    if (-not (Test-Path $dex)) { Fail 'A compilação não gerou classes.dex.' }
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = [System.IO.Compression.ZipFile]::Open($unsignedApk,[System.IO.Compression.ZipArchiveMode]::Update)
    try {
        $oldDex = $archive.GetEntry('classes.dex')
        if ($oldDex) { $oldDex.Delete() }
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,$dex,'classes.dex',[System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    } finally { $archive.Dispose() }
    Run-Exe $zipalign @('-f','-p','4',$unsignedApk,$alignedApk)

    if ($UnsignedOnly) { return }
    $keystore = Join-Path $Tools 'projectivy-bridge.keystore'
    $previousKeyPassword = [Environment]::GetEnvironmentVariable('PB_KEYSTORE_PASS','Process')
    $secureKeyPassword = $null
    $keyPassword = $env:PB_KEYSTORE_PASS
    # Conveniência local: permite gerar o APK sem digitar a senha toda vez.
    # O arquivo é opcional, fica fora do controle de versão e não deve ser compartilhado.
    $localPasswordFile = Join-Path $Base 'projectivy-bridge.pass'
    if ([string]::IsNullOrWhiteSpace($keyPassword) -and (Test-Path -LiteralPath $localPasswordFile -PathType Leaf)) {
        $keyPassword = (Get-Content -LiteralPath $localPasswordFile -Raw).Trim()
    }
    if ([string]::IsNullOrWhiteSpace($keyPassword)) {
        $secureKeyPassword = Read-Host 'Digite a senha da chave de assinatura do Fire Home Bridge' -AsSecureString
        if ($null -eq $secureKeyPassword -or $secureKeyPassword.Length -eq 0) {
            Fail 'A senha da keystore não foi informada.'
        }
        $passwordPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secureKeyPassword)
        try { $keyPassword = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($passwordPointer) }
        finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($passwordPointer) }
        $env:PB_KEYSTORE_PASS = $keyPassword
    }
    # Depois de resolver a senha (arquivo local, ambiente ou prompt), exporta para os
    # executáveis Java. Sem isso, -storepass:env falha mesmo com o arquivo .pass presente.
    if (-not [string]::IsNullOrWhiteSpace($keyPassword)) {
        $env:PB_KEYSTORE_PASS = $keyPassword
    }
    $legacyCandidates = @(
        (Join-Path $Work 'projectivy-bridge.keystore'),
        (Join-Path $Base 'FireHomeManager-work\tools\projectivy-bridge.keystore'),
        (Join-Path $Base 'ProjectivyBridge-work\tools\projectivy-bridge.keystore'),
        (Join-Path $Base 'FireHomeManager-work\projectivy-bridge.keystore'),
        (Join-Path $Base 'ProjectivyBridge-work\projectivy-bridge.keystore'),
        (Join-Path $depRoot 'projectivy-bridge.keystore'),
        (Join-Path $depRoot 'chaves\projectivy-bridge.keystore'),
        (Join-Path $env:USERPROFILE 'Downloads\ProjectivyBridge-Pacote\ProjectivyBridge-work\tools\projectivy-bridge.keystore'),
        (Join-Path $env:USERPROFILE 'Downloads\ProjectivyBridge-Pacote\ProjectivyBridge-work\projectivy-bridge.keystore')
    )
    if (-not (Test-Path $keystore)) {
        $legacyKey = $legacyCandidates | Where-Object { $_ -and (Test-Path -LiteralPath $_ -PathType Leaf) } | Select-Object -First 1
        if ($legacyKey) {
            Copy-Item -LiteralPath $legacyKey -Destination $keystore -Force
            Write-Host 'Chave de assinatura localizada e reutilizada.' -ForegroundColor Green
        }
    }
    if (-not (Test-Path $keystore)) {
        Fail 'A keystore de assinatura original não foi encontrada. Geração cancelada para evitar criar uma assinatura incompatível. Copie projectivy-bridge.keystore para FireHomeBridge-work\tools ou para a pasta de dependências (o caminho antigo ProjectivyBridge-work também é reconhecido). NÃO desinstale a versão existente.'
    }
    # Confirma que a keystore abre e contém o alias esperado antes de assinar.
    # Usa variáveis de ambiente suportadas pelo keytool/apksigner para não gravar a senha
    # em argumentos de linha de comando nem mantê-la hardcoded no repositório.
    try {
        Run-Exe $keytool @('-list','-keystore',$keystore,'-alias','projectivybridge','-storepass:env','PB_KEYSTORE_PASS')
        Run-Exe $java @('-cp',$apksignerJar,'com.android.apksigner.ApkSignerTool','sign','--ks',$keystore,'--ks-key-alias','projectivybridge','--ks-pass','env:PB_KEYSTORE_PASS','--key-pass','env:PB_KEYSTORE_PASS','--out',$finalApk,$alignedApk)
        $oldVerifyPreference = $ErrorActionPreference
        try {
            $ErrorActionPreference = 'Continue'
            $verifyOutput = & $java '-cp' $apksignerJar 'com.android.apksigner.ApkSignerTool' 'verify' '--verbose' '--print-certs' $finalApk 2>&1
            $verifyExitCode = $LASTEXITCODE
        } finally { $ErrorActionPreference = $oldVerifyPreference }
        $verifyText = ($verifyOutput | Out-String)
        if ($verifyExitCode -ne 0) { Fail 'O apksigner não conseguiu verificar a assinatura do APK.' }
        $signerMatch = [regex]::Match($verifyText,'(?im)Signer #1 certificate SHA-256 digest:\s*([0-9a-f]{64})')
        if (-not $signerMatch.Success) { Fail 'Não foi possível obter a impressão digital SHA-256 do certificado do APK.' }
        $actualSigner = $signerMatch.Groups[1].Value.ToLowerInvariant()
        $expectedSignerFile = Join-Path $Base 'CERTIFICADO-REFERENCIA-SHA256.txt'
        if (-not (Test-Path $expectedSignerFile)) { Fail 'Arquivo de certificado de referência ausente; não é seguro publicar o APK.' }
        $expectedSignerMatch = [regex]::Match((Get-Content -LiteralPath $expectedSignerFile -Raw),'(?im)SHA-256 do certificado:\s*([0-9a-f]{64})')
        if (-not $expectedSignerMatch.Success) { Fail 'Certificado de referência inválido.' }
        $expectedSigner = $expectedSignerMatch.Groups[1].Value.ToLowerInvariant()
        if ($actualSigner -ne $expectedSigner) {
            Fail "O certificado do APK não corresponde à referência de assinatura do Fire Home Bridge. Esperado: $expectedSigner; encontrado: $actualSigner. Não instale esta atualização."
        }
        $verifyOutput | ForEach-Object { Write-Host $_ }
    } finally {
        if ([string]::IsNullOrEmpty($previousKeyPassword)) {
            Remove-Item Env:PB_KEYSTORE_PASS -ErrorAction SilentlyContinue
        } else {
            $env:PB_KEYSTORE_PASS = $previousKeyPassword
        }
        $keyPassword = $null
        if ($null -ne $secureKeyPassword) { $secureKeyPassword.Dispose() }
    }
    Write-Host "APK criado: $finalApk" -ForegroundColor Green



    Say 'Validando e publicando o APK'
    $outputDir = Join-Path $Base 'SAIDA'
    New-Item -ItemType Directory -Force -Path $outputDir | Out-Null
    $published = Join-Path $outputDir 'FireHomeBridge.apk'
    Copy-Item -LiteralPath $finalApk -Destination $published -Force
    $apkHash = (Get-FileHash -LiteralPath $published -Algorithm SHA256).Hash.ToLowerInvariant()
    Set-Content -LiteralPath (Join-Path $outputDir 'SHA256.txt') -Value $apkHash -Encoding ASCII
    $apkSize = (Get-Item $published).Length
    if ($apkSize -lt 50000) { Fail 'O APK final ficou pequeno demais; publicação cancelada.' }
    Write-Host "APK: $published" -ForegroundColor Green
    Write-Host "Tamanho: $apkSize bytes"
    Write-Host "SHA-256: $apkHash"
    Write-Host 'Perfis projetados: Fire OS 6/API 25–27, Fire OS 7/API 28, Fire OS 8/API 29–30, Fire OS 14/API 31–34 e Fire OS 16/API 35–36.'
    Write-Host 'Nenhum dispositivo foi procurado, conectado ou alterado durante a geração.' -ForegroundColor Green

} catch {
    Write-Host "`nERRO NA GERAÇÃO: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
