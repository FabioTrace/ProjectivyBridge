[CmdletBinding()]
param(
    [string]$DependencyRoot = 'C:\ProjectivyBridge-Dependencias',
    [switch]$NovaChave
)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$Base = $PSScriptRoot
$Work = Join-Path $Base 'ProjectivyBridge-work'
$Tools = Join-Path $Work 'tools'
New-Item -ItemType Directory -Force -Path $Work,$Tools,(Join-Path $Base 'SAIDA') | Out-Null
function Say([string]$Message) { Write-Host "`n== $Message ==" -ForegroundColor Cyan }
function Fail([string]$Message) { throw $Message }
function Run-Exe([string]$Exe, [string[]]$ArgList) {
    $oldPreference = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        $commandOutput = & $Exe @ArgList 2>&1
        $exitCode = $LASTEXITCODE
    } finally { $ErrorActionPreference = $oldPreference }
    if ($exitCode -ne 0) {
        if ($commandOutput) { $commandOutput | ForEach-Object { Write-Host $_ -ForegroundColor DarkRed } }
        Fail "Falha ao executar $([IO.Path]::GetFileName($Exe)) (código $exitCode)."
    }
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
        return
    }
    if (Test-Path -LiteralPath $Path) { Remove-Item -LiteralPath $Path -Force }
    $part = $Path + '.part'
    if (Test-Path -LiteralPath $part) { Remove-Item -LiteralPath $part -Force }
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Path) | Out-Null
    Write-Host ("Baixando dependência: " + [IO.Path]::GetFileName($Path)) -ForegroundColor DarkGray
    $downloaded = $false
    $downloadErrors = New-Object System.Collections.Generic.List[string]

    # curl.exe é preferido porque lida bem com redirecionamentos grandes. --noproxy * evita
    # reutilizar variáveis de proxy antigas: a conexão é direta, sem proxy configurado pelo script.
    $curl = Get-Command curl.exe -ErrorAction SilentlyContinue
    if ($curl) {
        $oldPreference = $ErrorActionPreference
        try {
            $ErrorActionPreference = 'Continue'
            $curlOutput = & $curl.Source '--noproxy' '*' '--fail' '--location' '--silent' '--show-error' '--retry' '3' '--retry-delay' '2' '--connect-timeout' '30' '--output' $part $Url 2>&1
            $curlCode = $LASTEXITCODE
            if ($curlCode -eq 0 -and (Test-ZipArchive $part)) { $downloaded = $true }
            else {
                $detail = ($curlOutput | Out-String).Trim()
                $downloadErrors.Add("curl.exe terminou com código $curlCode. $detail")
            }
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
        (Join-Path $Base 'ProjectivyBridge-Dependencias'),
        (Join-Path $Base 'DEPENDENCIAS'),
        'C:\ProjectivyBridge-Dependencias'
    ) | Where-Object { $_ } | Select-Object -Unique
    $depRoot = $candidateRoots | Where-Object { Test-Path -LiteralPath $_ -PathType Container } | Select-Object -First 1
    if (-not $depRoot) { $depRoot = $DependencyRoot }
    if (-not (Test-Path -LiteralPath $depRoot -PathType Container)) {
        New-Item -ItemType Directory -Force -Path $depRoot | Out-Null
    }
    $downloadsRoot = Join-Path $depRoot '_downloads'
    New-Item -ItemType Directory -Force -Path $downloadsRoot | Out-Null

    # JDK 17: primeiro reutiliza qualquer JDK válido na pasta. Se não houver, baixa Temurin oficial.
    Say 'Verificando JDK 17'
    $jdkHome = $null
    $javaVersion = $null
    $javacCandidates = @(Get-ChildItem -LiteralPath $depRoot -Filter 'javac.exe' -File -Recurse -ErrorAction SilentlyContinue |
        Where-Object { $_.FullName -match '[\\/]bin[\\/]javac\.exe$' } | ForEach-Object { $_.FullName })
    foreach ($candidateJavac in $javacCandidates) {
        if (Test-Jdk17 $candidateJavac ([ref]$jdkHome) ([ref]$javaVersion)) { break }
        $jdkHome = $null
        $javaVersion = $null
    }
    if (-not $jdkHome) {
        $jdkZip = Join-Path $downloadsRoot 'temurin-jdk17-windows-x64.zip'
        Download-File 'https://api.adoptium.net/v3/binary/latest/17/ga/windows/x64/jdk/hotspot/normal/eclipse' $jdkZip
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
    Write-Host 'JDK 17: OK' -ForegroundColor DarkGreen

    # SDK: reutiliza um SDK existente. Se estiver incompleto, instala os componentes oficiais ausentes.
    Say 'Verificando Android SDK e Build Tools'
    $androidJarFound = Get-ChildItem -LiteralPath $depRoot -Filter 'android.jar' -File -Recurse -ErrorAction SilentlyContinue |
        Where-Object { $_.Directory.Name -eq 'android-25' -and $_.Directory.Parent.Name -eq 'platforms' } |
        Select-Object -First 1 -ExpandProperty FullName
    $sdkManagerFound = Get-FirstFile $depRoot 'sdkmanager.bat'
    if ($androidJarFound) {
        $Sdk = Split-Path (Split-Path (Split-Path $androidJarFound -Parent) -Parent) -Parent
    } elseif ($sdkManagerFound -and $sdkManagerFound -match '[\\/]cmdline-tools[\\/]') {
        $Sdk = Split-Path (Split-Path (Split-Path (Split-Path $sdkManagerFound -Parent) -Parent) -Parent) -Parent
    } else {
        $Sdk = Join-Path $depRoot 'android-sdk'
    }
    New-Item -ItemType Directory -Force -Path $Sdk | Out-Null
    $androidJar = Join-Path $Sdk 'platforms\android-25\android.jar'
    $buildTools = Join-Path $Sdk 'build-tools\34.0.0'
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
        Say 'Instalando API 25 e Build Tools 34.0.0'
        $oldPreference = $ErrorActionPreference
        $installOutput = @()
        $licenseInput = Join-Path $Work 'sdkmanager-licenses.txt'
        try {
            $ErrorActionPreference = 'Continue'

            # O sdkmanager.bat pode ignorar stdin vindo do pipeline nativo do PowerShell.
            # Um arquivo ASCII via redirecionamento do cmd garante que os prompts recebam "y".
            $yesInput = (('y' + "`r`n") * 120)
            [IO.File]::WriteAllText($licenseInput,$yesInput,[Text.Encoding]::ASCII)
            $licenseCommand = '/d /s /c ""{0}" --sdk_root="{1}" --licenses < "{2}""' -f $sdkManager,$Sdk,$licenseInput
            $licenseOutput = @(& $env:ComSpec $licenseCommand 2>&1)
            $licenseExit = $LASTEXITCODE
            Remove-Item -LiteralPath $licenseInput -Force -ErrorAction SilentlyContinue
            $licenseText = ($licenseOutput | Out-String)
            if ($licenseExit -ne 0 -or $licenseText -match '(?i)Skipping following packages|license.*not accepted') {
                $licenseOutput | ForEach-Object { Write-Host $_ -ForegroundColor DarkRed }
                Fail "O Android SDK não conseguiu aceitar/registrar as licenças (código $licenseExit)."
            }

            # API 25 é uma plataforma antiga/obsoleta no repositório Android.
            # --include_obsolete é necessário para disponibilizar esse pacote.
            $installOutput = @(& $sdkManager "--sdk_root=$Sdk" '--include_obsolete' 'platforms;android-25' 'build-tools;34.0.0' 2>&1)
            $installExit = $LASTEXITCODE
            if ($installExit -ne 0) {
                $installOutput | ForEach-Object { Write-Host $_ -ForegroundColor DarkRed }
                Fail "O Android SDK não conseguiu instalar API 25/Build Tools 34.0.0 (código $installExit)."
            }
        } finally {
            Remove-Item -LiteralPath $licenseInput -Force -ErrorAction SilentlyContinue
            $ErrorActionPreference = $oldPreference
        }
    }
    $missingComponents = @($androidJar,$aapt2,$d8Jar,$apksignerJar,$zipalign) | Where-Object { -not (Test-Path -LiteralPath $_) }
    if ($missingComponents.Count -gt 0) {
        if ($installOutput.Count -gt 0) {
            Write-Host 'Saída do sdkmanager:' -ForegroundColor Yellow
            $installOutput | ForEach-Object { Write-Host $_ -ForegroundColor DarkYellow }
        }
        Fail ("Componentes Android ausentes após a instalação: " + ($missingComponents -join ', '))
    }
    $env:ANDROID_HOME = $Sdk
    $env:ANDROID_SDK_ROOT = $Sdk
    Write-Host 'Android SDK API 25 / Build Tools 34: OK' -ForegroundColor DarkGreen

    # Código-fonte: aceita fonte local; se ausente, baixa a tag oficial usada pelo patch.
    Say 'Verificando código-fonte DumbTV v1.13'
    $sourceZip = Get-ChildItem -LiteralPath $depRoot -File -Recurse -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -in @('dumbtv-launcher-v1.13-source.zip','launcher-v1.13.zip') -and (Test-ZipArchive $_.FullName) } |
        Select-Object -First 1 -ExpandProperty FullName
    if (-not $sourceZip) {
        $sourceRepoCheck = Get-ChildItem -LiteralPath $depRoot -Filter 'version.env' -File -Recurse -ErrorAction SilentlyContinue |
            Where-Object { $_.Directory.Name -eq 'launcher' } | Select-Object -First 1
        if (-not $sourceRepoCheck) {
            $sourceZip = Join-Path $downloadsRoot 'dumbtv-launcher-v1.13-source.zip'
            Download-File 'https://github.com/humblemuzzu/dumbtv/archive/refs/tags/launcher-v1.13.zip' $sourceZip
        }
    }
    $srcExtract = Join-Path $Work 'source'
    if (Test-Path $srcExtract) { Remove-Item $srcExtract -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $srcExtract | Out-Null
    if ($sourceZip -and (Test-Path -LiteralPath $sourceZip)) {
        Expand-Archive -LiteralPath $sourceZip -DestinationPath $srcExtract -Force
        $zipVersionFile = Get-ChildItem -LiteralPath $srcExtract -Filter 'version.env' -File -Recurse -ErrorAction SilentlyContinue |
            Where-Object { $_.Directory.Name -eq 'launcher' } | Select-Object -First 1
        if ($zipVersionFile) { $repo = Split-Path $zipVersionFile.Directory.FullName -Parent }
    } else {
        $versionFile = Get-ChildItem -LiteralPath $depRoot -Filter 'version.env' -File -Recurse -ErrorAction SilentlyContinue |
            Where-Object { $_.Directory.Name -eq 'launcher' } | Select-Object -First 1
        if (-not $versionFile) { Fail "Não consegui localizar nem baixar o código-fonte DumbTV v1.13. Verifique o acesso à internet e tente novamente." }
        $sourceRepo = Split-Path $versionFile.Directory.FullName -Parent
        $repo = Join-Path $srcExtract (Split-Path $sourceRepo -Leaf)
        Copy-Item -LiteralPath $sourceRepo -Destination $repo -Recurse -Force
    }
    if (-not $repo -or -not (Test-Path (Join-Path $repo 'launcher\version.env'))) { Fail 'Não encontrei launcher\version.env dentro do código-fonte preparado.' }
    $versionText = Get-Content -LiteralPath (Join-Path $repo 'launcher\version.env') -Raw
    if ($versionText -notmatch '(?m)^VERSION=1\.13\s*$') { Fail 'A versão-fonte não é a 1.13 esperada; não vou aplicar um patch a código diferente.' }
    Write-Host 'Fonte DumbTV launcher-v1.13: OK' -ForegroundColor DarkGreen

    Say 'Instalando o Guard imediato do Projectivy Bridge'
    $guardFile = Join-Path $repo 'launcher\src\tv\dumbtv\home\Guard.java'
    foreach ($templateName in @('Guard.java','AlarmTuning.java','AlarmConfig.java','HomeLaunchPolicy.java')) {
        $template = Join-Path $Base ('src\' + $templateName)
        if (-not (Test-Path -LiteralPath $template)) { Fail "Fonte HOME obrigatória ausente: $template" }
        Copy-Item -LiteralPath $template -Destination (Join-Path (Split-Path $guardFile -Parent) $templateName) -Force
    }
    $guardSource = Get-Content -LiteralPath $guardFile -Raw
    foreach ($requiredGuardToken in @('KEYCODE_HOME','projectivyAvailable()','tryDirectLaunch()','scheduleAlarmLaunch()','HomeLaunchPolicy','AlarmTuning.engage(this)','AlarmTuning.release(this)','instant_cover_v2','recordProjectivyArrival()','RamGuardian.scheduleAfterHome(this)','RamGuardian.recordForegroundApp','RamGuardian.onSystemTrimMemory','FLAG_ACTIVITY_NO_ANIMATION','uncover();')) {
        if (-not $guardSource.Contains($requiredGuardToken)) { Fail "Guard imediato incompleto; token ausente: $requiredGuardToken" }
    }
    if ($guardSource -notmatch '(?s)if\s*\(Build\.VERSION\.SDK_INT\s*==\s*28\)\s*\{\s*AlarmTuning\.engage\(this\);\s*\}\s*else\s*\{[^}]*AlarmTuning\.release\(this\);') {
        Fail 'O Guard precisa restaurar ajustes globais órfãos em APIs diferentes da 28 ao conectar.'
    }
    if ($guardSource.Contains('Filter.watch(this)') -or $guardSource.Contains('HomeRetry')) { Fail 'O Guard ainda contém dependências removidas do caminho HOME antigo.' }

    # A política HOME e o parser do alarme são testados sem Android, dispositivo ou sleeps.
    Say 'Validando a política HOME e o parser do alarme'
    $homeTestDir = Join-Path $Work 'home-tests'
    if (Test-Path $homeTestDir) { Remove-Item -LiteralPath $homeTestDir -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $homeTestDir | Out-Null
    $policySources = @(
        (Join-Path $Base 'src\HomeLaunchPolicy.java'),
        (Join-Path $Base 'src\AlarmConfig.java'),
        (Join-Path $Base 'tests\HomeLaunchPolicyTest.java'),
        (Join-Path $Base 'tests\AlarmConfigTest.java')
    )
    foreach ($policySource in $policySources) {
        if (-not (Test-Path -LiteralPath $policySource)) { Fail "Teste HOME obrigatório ausente: $policySource" }
    }
    Run-Exe $javac (@('--release','8','-Xlint:-options','-encoding','UTF-8','-d',$homeTestDir) + $policySources)
    Run-Exe $java @('-cp',$homeTestDir,'tv.dumbtv.home.HomeLaunchPolicyTest')
    Run-Exe $java @('-cp',$homeTestDir,'tv.dumbtv.home.AlarmConfigTest')
    Write-Host 'Testes HOME/alarme: OK' -ForegroundColor DarkGreen

    # Fire OS 6 (API 25-27): Guard de acessibilidade não é aceito em alguns firmwares.
    # Nesses sistemas, Keeper usa UsageStats + PendingIntent/AlarmManager para abrir o Projectivy.
    $keeperFile = Join-Path $repo 'launcher\src\tv\dumbtv\home\Keeper.java'
    if (-not (Test-Path $keeperFile)) { Fail 'Fonte Keeper.java ausente; não é seguro gerar o APK sem o fallback Fire OS 6.' }
    $keeperSource = @'
package tv.dumbtv.home;

import android.app.ActivityOptions;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

/** Fire OS 6 fallback: UsageStats detects Amazon HOME; an exact alarm opens Projectivy. */
public final class Keeper extends Service {
    private static final String AMAZON = "com.amazon.tv.launcher";
    private static final String AMAZON_HOME = "com.amazon.tv.launcher.ui.HomeActivity_vNext";
    private static final String AMAZON_HOME_LEGACY = "com.amazon.tv.launcher.ui.HomeActivity";
    private static final String FIRE_HOME_STARTER = "com.amazon.firehomestarter";
    private static final String PROJECTIVY = "com.spocky.projengmenu";
    private static final String PROJECTIVY_ACTIVITY = "com.spocky.projengmenu.ui.home.MainActivity";
    private static final String NOTIFICATION_CHANNEL_ID = "projectivy_bridge_keeper";
    private static final long POLL_MS = 150L;
    private static final long DEBOUNCE_MS = 500L;
    private HandlerThread thread;
    private Handler worker;
    private UsageStatsManager usage;
    private long lastLaunch;
    private String topClass;
    private static volatile boolean paused;

    static void pause() { paused = true; }
    static void note(String message) { Log.i("ProjectivyBridge", message); }

    static void start(Context context) {
        if (context == null || Build.VERSION.SDK_INT >= 28) return;
        final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        if (!RamGuardian.hasUsageAccess(app)) {
            Log.w("ProjectivyBridge", "Keeper aguardando a permissão Uso de Apps.");
            return;
        }
        Intent serviceIntent = new Intent(app, Keeper.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                // Compilamos contra android.jar API 25; a chamada nova é refletida para
                // manter o mesmo APK compatível com API 25 e iniciar como FGS em API 26/27.
                java.lang.reflect.Method startForegroundService =
                        Context.class.getMethod("startForegroundService", Intent.class);
                startForegroundService.invoke(app, serviceIntent);
            } else {
                app.startService(serviceIntent);
            }
        } catch (Throwable t) {
            Log.e("ProjectivyBridge", "Keeper start failed", t);
        }
    }

    private Notification buildForegroundNotification() {
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                // NotificationChannel e Notification.Builder(Context, channelId) só existem
                // em API 26+. Reflection mantém a compilação usando android.jar API 25.
                Class<?> channelType = Class.forName("android.app.NotificationChannel");
                Object channel = channelType.getConstructor(String.class, CharSequence.class, int.class)
                        .newInstance(NOTIFICATION_CHANNEL_ID, "Proteção do botão HOME", 2 /* IMPORTANCE_LOW */);
                channelType.getMethod("setDescription", String.class)
                        .invoke(channel, "Serviço necessário para detectar o HOME e abrir o Projectivy.");
                channelType.getMethod("setShowBadge", boolean.class).invoke(channel, false);
                Object notificationManager = getSystemService(Context.NOTIFICATION_SERVICE);
                if (notificationManager == null) throw new IllegalStateException("NotificationManager indisponível.");
                Class<?> managerType = Class.forName("android.app.NotificationManager");
                managerType.getMethod("createNotificationChannel", channelType)
                        .invoke(notificationManager, channel);
                java.lang.reflect.Constructor<?> builderConstructor =
                        Notification.Builder.class.getConstructor(Context.class, String.class);
                builder = (Notification.Builder) builderConstructor.newInstance(this, NOTIFICATION_CHANNEL_ID);
            } catch (Throwable t) {
                Log.e("ProjectivyBridge", "Não foi possível criar o canal de notificação do Keeper.", t);
                throw new IllegalStateException("Canal de notificação do Keeper indisponível em API 26+.", t);
            }
        } else {
            builder = new Notification.Builder(this);
        }
        return builder
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("Projectivy Bridge")
                .setContentText("Proteção do botão HOME")
                .setCategory(Notification.CATEGORY_SERVICE)
                .setPriority(Notification.PRIORITY_LOW)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setOngoing(true)
                .setShowWhen(false)
                .build();
    }

    @Override public void onCreate() {
        super.onCreate();
        usage = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
        // startForeground é chamado imediatamente; em API 26+ o canal já existe.
        startForeground(1, buildForegroundNotification());
        thread = new HandlerThread("projectivy-home-keeper");
        thread.start();
        worker = new Handler(thread.getLooper());
        worker.post(poll);
        worker.postDelayed(this::firstStart, 2500L);
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            try { check(); } catch (Throwable t) { Log.w("ProjectivyBridge", "Keeper poll failed", t); }
            if (worker != null) worker.postDelayed(this, POLL_MS);
        }
    };

    private void firstStart() { launchIfNeeded(); }

    private void check() {
        if (usage == null) return;
        long now = System.currentTimeMillis();
        UsageEvents events = usage.queryEvents(now - 5000L, now);
        if (events == null) return;
        UsageEvents.Event event = new UsageEvents.Event();
        String top = null;
        String cls = null;
        while (events.hasNextEvent()) {
            events.getNextEvent(event);
            if (event.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                top = event.getPackageName();
                cls = event.getClassName();
            }
        }
        topClass = cls;
        boolean amazonPackage = AMAZON.equals(top) || FIRE_HOME_STARTER.equals(top);
        if (!amazonPackage) {
            paused = false;
            if (top != null) {
                if (PROJECTIVY.equals(top)) RamGuardian.scheduleAfterHome(this);
                else if (!getPackageName().equals(top)) RamGuardian.recordForegroundApp(this, top);
            }
            return;
        }
        if (!paused && isAmazonHome(top, topClass)) launchIfNeeded();
    }

    private static boolean isAmazonHome(String pkg, String cls) {
        if (cls == null) return false;
        if (AMAZON_HOME.equals(cls) || AMAZON_HOME_LEGACY.equals(cls)) return true;
        if (FIRE_HOME_STARTER.equals(pkg)) {
            String lower = cls.toLowerCase(java.util.Locale.US);
            return lower.contains("homestarter") || lower.contains("homeactivity");
        }
        return false;
    }

    private void launchIfNeeded() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastLaunch < DEBOUNCE_MS) return;
        lastLaunch = now;
        Intent intent = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                .setClassName(PROJECTIVY, PROJECTIVY_ACTIVITY)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED | Intent.FLAG_ACTIVITY_SINGLE_TOP
                        | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pending = PendingIntent.getActivity(this, 31, intent, flags,
                ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle());
        AlarmManager alarms = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
        if (alarms != null) {
            alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, now, pending);
            Log.i("ProjectivyBridge", "Keeper queued Projectivy launch");
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) { return START_STICKY; }
    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        RamGuardian.onSystemTrimMemory(this, level);
    }
    @Override public void onDestroy() {
        if (worker != null) worker.removeCallbacksAndMessages(null);
        if (thread != null) thread.quitSafely();
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
'@
    if ($keeperSource -notmatch 'PROJECTIVY_ACTIVITY' -or $keeperSource -notmatch 'GET_USAGE_STATS|UsageStatsManager') { Fail 'O fallback Keeper não passou na validação estática.' }
    [IO.File]::WriteAllText($keeperFile,$keeperSource,[System.Text.UTF8Encoding]::new($false))

    # Boot receiver starts Keeper only on API < 28; on newer Fire OS, Guard is managed by Accessibility.
    $bootFile = Join-Path $repo 'launcher\src\tv\dumbtv\home\BootReceiver.java'
    $bootSource = @'
package tv.dumbtv.home;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.UserManager;
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null || Build.VERSION.SDK_INT >= 28) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        UserManager users = (UserManager) context.getSystemService(Context.USER_SERVICE);
        if (users != null && !users.isUserUnlocked()) return;
        Keeper.start(context);
    }
}
'@
    [IO.File]::WriteAllText($bootFile,$bootSource,[System.Text.UTF8Encoding]::new($false))

    # Guardião de RAM leve compartilhado entre Guard, Keeper e ManagerActivity.
    $guardianFile = Join-Path $repo 'launcher\src\tv\dumbtv\home\RamGuardian.java'
    $guardianTemplate = Join-Path $Base 'src\RamGuardian.java'
    if (-not (Test-Path $guardianTemplate)) { Fail "Fonte do guardião de RAM ausente: $guardianTemplate" }
    New-Item -ItemType Directory -Force -Path (Split-Path $guardianFile -Parent) | Out-Null
    Copy-Item -LiteralPath $guardianTemplate -Destination $guardianFile -Force
    $guardianCheck = Get-Content -LiteralPath $guardianFile -Raw
    foreach ($requiredGuardianToken in @('recordForegroundApp','scheduleAfterHome','onSystemTrimMemory','lastUserAppPkg','isProtectedCriticalPackage','isAmazonFamily','measureBackgroundPss')) {
        if (-not $guardianCheck.Contains($requiredGuardianToken)) { Fail "Guardião de RAM incompleto; token ausente: $requiredGuardianToken" }
    }
    if ($guardianCheck.Contains('System.gc()') -or $guardianCheck.Contains('force-stop')) { Fail 'Operação não permitida encontrada no RamGuardian.' }

    # Gerenciador nativo para controle remoto, sem bibliotecas externas.
    $managerFile = Join-Path $repo 'launcher\src\tv\dumbtv\home\ManagerActivity.java'
    $managerTemplate = Join-Path $Base 'src\ManagerActivity.java'
    if (-not (Test-Path $managerTemplate)) { Fail "Fonte do gerenciador ausente: $managerTemplate" }
    New-Item -ItemType Directory -Force -Path (Split-Path $managerFile -Parent) | Out-Null
    Copy-Item -LiteralPath $managerTemplate -Destination $managerFile -Force
    $managerCheck = Get-Content -LiteralPath $managerFile -Raw
    foreach ($requiredManagerToken in @('performanceTicker','FrameMetrics','frameDeadlineNs','samplePerformance','startBenchmark','homeLatencySummary','thermalSummary','scanBackgroundProcesses','measureCurrentBackgroundPss','isSafeOptionalAmazonPackage','isProtectedCriticalPackage','executeSafeCleanup','workerExecutor','RamBarView','processCleanupResult','Keeper.start(this)','Settings.ACTION_USAGE_ACCESS_SETTINGS','protectedRecent')) {
        if (-not $managerCheck.Contains($requiredManagerToken)) { Fail "Gerenciador incompleto; token ausente: $requiredManagerToken" }
    }
    if ($managerCheck.Contains('System.gc()') -or $managerCheck.Contains('force-stop') -or $managerCheck.Contains('CLEANUP_ALLOWLIST')) { Fail 'Foi encontrada limpeza genérica não permitida no gerenciador.' }
    if ($managerCheck.Contains('killBackgroundProcesses') -and (-not $managerCheck.Contains('isProtectedCriticalPackage') -or -not $managerCheck.Contains('com.amazon.minitv.android.app') -or -not $managerCheck.Contains('com.amazon.bueller.music') -or -not $managerCheck.Contains('com.amazon.bueller.photos') -or -not $managerCheck.Contains('com.amazon.gamehub') -or -not $managerCheck.Contains('com.amazon.spiderpork') -or -not $managerCheck.Contains('measureCurrentBackgroundPss'))) { Fail 'A limpeza seletiva não está protegida com denylist e revalidação.' }


    $providerFile = Join-Path $repo 'launcher\src\tv\dumbtv\home\ApkProvider.java'
    $providerSource = @'
package tv.dumbtv.home;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;

/** Read-only, grant-only provider for the verified Projectivy APK installer handoff. */
public final class ApkProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { return "application/vnd.android.package-archive"; }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sortOrder) {
        File f = apkFile(uri);
        String[] cols = projection == null ? new String[] { OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE } : projection;
        MatrixCursor cursor = new MatrixCursor(cols);
        Object[] row = new Object[cols.length];
        for (int i=0; i<cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = f.getName();
            else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = f.length();
        }
        cursor.addRow(row);
        return cursor;
    }
    private File apkFile(Uri uri) {
        if (uri == null || !"Projectivy-latest.apk".equals(uri.getLastPathSegment())) throw new IllegalArgumentException("Invalid APK URI");
        File dir = getContext().getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        return new File(dir, "Projectivy-latest.apk");
    }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("Read only");
        File f = apkFile(uri);
        if (!f.isFile()) throw new FileNotFoundException(f.getAbsolutePath());
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
'@
    [IO.File]::WriteAllText($providerFile,$providerSource,[System.Text.UTF8Encoding]::new($false))

    # Marca o aplicativo auxiliar e o serviço de acessibilidade com nomes próprios.
    $launcher = Join-Path $repo 'launcher'
    $stringsFile = Join-Path $repo 'launcher\res\values\strings.xml'
    $brandResourceDir = Join-Path $Base 'res\drawable'
    foreach ($assetName in @('projectivy_bridge_icon.xml','projectivy_bridge_banner.xml','ic_pb_home.xml','ic_pb_perf.xml','ic_pb_update.xml','ic_pb_settings.xml','ic_pb_logs.xml','ic_pb_ram.xml')) {
        $assetSource = Join-Path $brandResourceDir $assetName
        if (-not (Test-Path -LiteralPath $assetSource)) { Fail "Recurso visual obrigatório ausente: $assetSource" }
        Copy-Item -LiteralPath $assetSource -Destination (Join-Path $launcher ('res\drawable\' + $assetName)) -Force
    }
    $strings = Get-Content -LiteralPath $stringsFile -Raw
    $strings = $strings.Replace('<string name="app_name">dumbtv</string>','<string name="app_name">Projectivy Bridge</string>')
    $strings = $strings.Replace('<string name="guard_label" translatable="false">dumbtv home button</string>','<string name="guard_label" translatable="false">Projectivy HOME Guard</string>')
    $strings = $strings.Replace("Sends the HOME button to the dumbtv home screen instead of Amazon\'s. It reads no screen content and has no internet access.","Sends the HOME button to Projectivy instead of Amazon\'s home screen. It reads no screen content and has no internet access.")
    if ($strings -match '(?<!\\)''(?![^<]*>)') { Fail 'Encontrado apóstrofo não escapado em strings.xml; o aapt2 rejeitaria o recurso.' }
    [IO.File]::WriteAllText($stringsFile,$strings,[System.Text.UTF8Encoding]::new($false))

    # Habilita o caminho HOME por tecla quando o firmware entrega KEYCODE_HOME. O Fire OS
    # normalmente consome a tecla antes; o fallback por janela continua sendo o caminho principal.
    $guardXmlSource = Join-Path $Base 'res\xml\guard.xml'
    if (-not (Test-Path -LiteralPath $guardXmlSource)) { Fail "Configuração do Guard ausente: $guardXmlSource" }
    $guardXmlTargetDir = Join-Path $launcher 'res\xml'
    New-Item -ItemType Directory -Force -Path $guardXmlTargetDir | Out-Null
    Copy-Item -LiteralPath $guardXmlSource -Destination (Join-Path $guardXmlTargetDir 'guard.xml') -Force

    # O Bridge não deve exibir um segundo launcher no carrossel de aplicativos.
    # Mantemos a classe Home no APK porque o Guard referencia alguns membros estáticos,
    # mas removemos seus filtros HOME/LEANBACK e a deixamos não exportada.
    $manifestFile = Join-Path $launcher 'AndroidManifest.xml'
    [xml]$manifestXml = Get-Content -LiteralPath $manifestFile -Raw
    $androidNs = 'http://schemas.android.com/apk/res/android'
    $nsMgr = [System.Xml.XmlNamespaceManager]::new($manifestXml.NameTable)
    $nsMgr.AddNamespace('android',$androidNs)
    $homeNode = $manifestXml.SelectSingleNode('/manifest/application/activity[@android:name=".Home"]',$nsMgr)
    if (-not $homeNode) { Fail 'Não encontrei a atividade Home no manifesto para ocultar a interface dumbtv.' }
    foreach ($intentFilter in @($homeNode.SelectNodes('intent-filter'))) { [void]$homeNode.RemoveChild($intentFilter) }
    $homeNode.SetAttribute('exported',$androidNs,'false')
    $applicationNode = $manifestXml.SelectSingleNode('/manifest/application')
    if (-not $applicationNode) { Fail 'Elemento application ausente no manifesto.' }
    $applicationNode.SetAttribute('icon',$androidNs,'@drawable/projectivy_bridge_icon')
    $applicationNode.SetAttribute('banner',$androidNs,'@drawable/projectivy_bridge_banner')

    # Manager visível na lista de aplicativos da Fire TV, compatível com TV horizontal e telas verticais.
    $managerNode = $manifestXml.SelectSingleNode('/manifest/application/activity[@android:name=".ManagerActivity"]',$nsMgr)
    if (-not $managerNode) {
        $managerNode = $manifestXml.CreateElement('activity')
        $managerNode.SetAttribute('name',$androidNs,'.ManagerActivity')
        $managerNode.SetAttribute('exported',$androidNs,'true')
        $managerNode.SetAttribute('launchMode',$androidNs,'singleTop')
        $filter = $manifestXml.CreateElement('intent-filter')
        $mainAction = $manifestXml.CreateElement('action'); $mainAction.SetAttribute('name',$androidNs,'android.intent.action.MAIN')
        $launcherCategory = $manifestXml.CreateElement('category'); $launcherCategory.SetAttribute('name',$androidNs,'android.intent.category.LAUNCHER')
        $leanbackCategory = $manifestXml.CreateElement('category'); $leanbackCategory.SetAttribute('name',$androidNs,'android.intent.category.LEANBACK_LAUNCHER')
        [void]$filter.AppendChild($mainAction); [void]$filter.AppendChild($launcherCategory); [void]$filter.AppendChild($leanbackCategory)
        [void]$managerNode.AppendChild($filter); [void]$applicationNode.AppendChild($managerNode)
    }
    $managerNode.SetAttribute('screenOrientation',$androidNs,'unspecified')
    $managerNode.SetAttribute('configChanges',$androidNs,'orientation|screenSize|screenLayout|smallestScreenSize')
    $providerNode = $manifestXml.SelectSingleNode('/manifest/application/provider[@android:name=".ApkProvider"]',$nsMgr)
    if (-not $providerNode) {
        $providerNode = $manifestXml.CreateElement('provider')
        $providerNode.SetAttribute('name',$androidNs,'.ApkProvider')
        $providerNode.SetAttribute('authorities',$androidNs,'tv.dumbtv.home.apkprovider')
        $providerNode.SetAttribute('exported',$androidNs,'false')
        $providerNode.SetAttribute('grantUriPermissions',$androidNs,'true')
        [void]$applicationNode.AppendChild($providerNode)
    }
    $bootNode = $manifestXml.SelectSingleNode('/manifest/application/receiver[@android:name=".BootReceiver"]',$nsMgr)
    if (-not $bootNode) {
        $bootNode = $manifestXml.CreateElement('receiver')
        $bootNode.SetAttribute('name',$androidNs,'.BootReceiver')
        $bootNode.SetAttribute('exported',$androidNs,'true')
        [void]$applicationNode.AppendChild($bootNode)
    }
    $bootNode.SetAttribute('exported',$androidNs,'true')
    $bootFilter = $bootNode.SelectSingleNode('intent-filter')
    if (-not $bootFilter) {
        $bootFilter = $manifestXml.CreateElement('intent-filter')
        [void]$bootNode.AppendChild($bootFilter)
    }
    foreach ($bootActionName in @('android.intent.action.BOOT_COMPLETED','android.intent.action.MY_PACKAGE_REPLACED')) {
        $hasBootAction = $false
        foreach ($existingAction in $bootFilter.SelectNodes('action')) {
            if ($existingAction.GetAttribute('name',$androidNs) -eq $bootActionName) { $hasBootAction = $true; break }
        }
        if (-not $hasBootAction) {
            $actionNode = $manifestXml.CreateElement('action')
            $actionNode.SetAttribute('name',$androidNs,$bootActionName)
            [void]$bootFilter.AppendChild($actionNode)
        }
    }
    $bootPermission = $manifestXml.SelectSingleNode('/manifest/uses-permission[@android:name="android.permission.RECEIVE_BOOT_COMPLETED"]',$nsMgr)
    if (-not $bootPermission) {
        $bootPermission = $manifestXml.CreateElement('uses-permission')
        $bootPermission.SetAttribute('name',$androidNs,'android.permission.RECEIVE_BOOT_COMPLETED')
        [void]$manifestXml.DocumentElement.InsertBefore($bootPermission,$manifestXml.DocumentElement.FirstChild)
    }
    $usagePermission = $manifestXml.SelectSingleNode('/manifest/uses-permission[@android:name="android.permission.PACKAGE_USAGE_STATS"]',$nsMgr)
    if (-not $usagePermission) { Fail 'Permissão PACKAGE_USAGE_STATS ausente; Keeper e proteção de apps recentes não funcionarão.' }
    # A permissão também é usada para preservar apps recentes e analisar processos no API 28/30.
    # O manifesto upstream limita a API 27; removemos esse teto para que o usuário possa concedê-la.
    if ($usagePermission.HasAttribute('maxSdkVersion',$androidNs)) {
        [void]$usagePermission.RemoveAttribute('maxSdkVersion',$androidNs)
    }
    $fgPermission = $manifestXml.SelectSingleNode('/manifest/uses-permission[@android:name="android.permission.FOREGROUND_SERVICE"]',$nsMgr)
    if (-not $fgPermission) {
        $fgPermission = $manifestXml.CreateElement('uses-permission')
        $fgPermission.SetAttribute('name',$androidNs,'android.permission.FOREGROUND_SERVICE')
        [void]$manifestXml.DocumentElement.InsertBefore($fgPermission,$applicationNode)
    }
    foreach ($permissionName in @('android.permission.INTERNET','android.permission.REQUEST_INSTALL_PACKAGES','android.permission.KILL_BACKGROUND_PROCESSES','android.permission.WRITE_SECURE_SETTINGS')) {
        $existingPermission = $manifestXml.SelectSingleNode("/manifest/uses-permission[@android:name='$permissionName']",$nsMgr)
        if (-not $existingPermission) {
            $newPermission = $manifestXml.CreateElement('uses-permission')
            $newPermission.SetAttribute('name',$androidNs,$permissionName)
            [void]$manifestXml.DocumentElement.InsertBefore($newPermission,$applicationNode)
        }
    }
    $manifestXml.Save($manifestFile)

    if ($strings -notmatch 'Projectivy HOME Guard' -or $manifestXml.SelectSingleNode('/manifest/application/activity[@android:name=".Home"]/intent-filter',$nsMgr)) { Fail 'A preparação do aplicativo auxiliar não concluiu as alterações de marca/manifesto.' }
    if (-not $manifestXml.SelectSingleNode('/manifest/application/activity[@android:name=".ManagerActivity"]/intent-filter',$nsMgr)) { Fail 'ManagerActivity não foi registrada como aplicativo de TV.' }
    if (-not $manifestXml.SelectSingleNode('/manifest/application/provider[@android:name=".ApkProvider"]',$nsMgr)) { Fail 'ApkProvider não foi registrado; o instalador do Projectivy não funcionaria.' }
    if ($applicationNode.GetAttribute('icon','http://schemas.android.com/apk/res/android') -ne '@drawable/projectivy_bridge_icon' -or $applicationNode.GetAttribute('banner','http://schemas.android.com/apk/res/android') -ne '@drawable/projectivy_bridge_banner') { Fail 'Ícone ou banner do gerenciador não foi configurado.' }
    if (-not $manifestXml.SelectSingleNode('/manifest/uses-permission[@android:name="android.permission.KILL_BACKGROUND_PROCESSES"]',$nsMgr)) { Fail 'Permissão necessária à limpeza seletiva ausente.' }
    if (-not $manifestXml.SelectSingleNode('/manifest/uses-permission[@android:name="android.permission.WRITE_SECURE_SETTINGS"]',$nsMgr)) { Fail 'Permissão WRITE_SECURE_SETTINGS ausente; a otimização do alarme HOME não ficaria disponível.' }
    $guardXmlFinal = Get-Content -LiteralPath (Join-Path $launcher 'res\xml\guard.xml') -Raw
    if ($guardXmlFinal -notmatch 'canRequestFilterKeyEvents="true"' -or $guardXmlFinal -notmatch 'flagRequestFilterKeyEvents') { Fail 'O Guard não habilita o caminho HOME por tecla.' }
    $usagePermissionFinal = $manifestXml.SelectSingleNode('/manifest/uses-permission[@android:name="android.permission.PACKAGE_USAGE_STATS"]',$nsMgr)
    if (-not $usagePermissionFinal -or $usagePermissionFinal.HasAttribute('maxSdkVersion',$androidNs)) { Fail 'PACKAGE_USAGE_STATS precisa permanecer disponível em API 25, 28 e 30.' }
    if ($keeperSource -notmatch 'NotificationChannel' -or $keeperSource -notmatch 'startForegroundService' -or $keeperSource -notmatch 'NOTIFICATION_CHANNEL_ID') { Fail 'Keeper não contém o canal/arranque foreground necessário para API 26/27.' }
    if ($bootSource -notmatch 'ACTION_MY_PACKAGE_REPLACED' -or $bootNode.SelectSingleNode('intent-filter/action[@android:name="android.intent.action.MY_PACKAGE_REPLACED"]',$nsMgr) -eq $null) { Fail 'BootReceiver precisa reiniciar o Keeper após boot e atualização do aplicativo.' }

    Say 'Compilando o APK auxiliar'
    $buildDir = Join-Path $Work 'build'
    $genDir = Join-Path $Work 'gen'
    $classesDir = Join-Path $Work 'classes'
    if (Test-Path $buildDir) { Remove-Item $buildDir -Recurse -Force }
    foreach ($dir in @($buildDir,$genDir,$classesDir)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
    $resZip = Join-Path $Work 'resources.zip'
    $unsignedApk = Join-Path $Work 'unsigned.apk'
    $alignedApk = Join-Path $Work 'aligned.apk'
    $finalApk = Join-Path $buildDir 'ProjectivyBridge.apk'
    $versionCode = 27
    $versionName = '1.22-ProjectivyBridge-2.8.2'
    Run-Exe $aapt2 @('compile','--dir',(Join-Path $launcher 'res'),'-o',$resZip)
    Run-Exe $aapt2 @('link','-I',$androidJar,'--manifest',(Join-Path $launcher 'AndroidManifest.xml'),$resZip,'--min-sdk-version','25','--target-sdk-version','28','--version-code',[string]$versionCode,'--version-name',$versionName,'--java',$genDir,'-o',$unsignedApk)

    # Os arquivos de resposta usam caminhos relativos em ASCII, para funcionar também quando
    # a pasta do usuário do Windows contém acentos.
    $generatedCopy = Join-Path $launcher 'generated-src'
    if (Test-Path $generatedCopy) { Remove-Item $generatedCopy -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $generatedCopy | Out-Null
    Copy-Item -Path (Join-Path $genDir '*') -Destination $generatedCopy -Recurse -Force
    $javaFiles = @()
    $javaFiles += Get-ChildItem (Join-Path $launcher 'src') -Recurse -File -Filter '*.java' | ForEach-Object { $_.FullName.Substring($launcher.Length + 1).Replace('\','/') }
    $javaFiles += Get-ChildItem $generatedCopy -Recurse -File -Filter '*.java' | ForEach-Object { $_.FullName.Substring($launcher.Length + 1).Replace('\','/') }
    $sourceList = Join-Path $Work 'java-sources.txt'
    $javaFiles | Set-Content -LiteralPath $sourceList -Encoding ASCII
    Push-Location $launcher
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

    $keystore = Join-Path $Tools 'projectivy-bridge.keystore'
    $keyMarker = Join-Path $Tools 'NOVA-CHAVE-INICIALIZADA.txt'
    $previousKeyPassword = [Environment]::GetEnvironmentVariable('PB_KEYSTORE_PASS','Process')
    $secureKeyPassword = $null
    $keyPassword = if ($NovaChave) { $null } else { $env:PB_KEYSTORE_PASS }

    try {
        if ([string]::IsNullOrWhiteSpace($keyPassword)) {
            $prompt = if ($NovaChave) { 'Defina uma senha NOVA para a chave (ASCII, sem acentos)' } else { 'Digite a senha da chave (ASCII, sem acentos)' }
            $secureKeyPassword = Read-Host $prompt -AsSecureString
            if ($null -eq $secureKeyPassword -or $secureKeyPassword.Length -eq 0) {
                Fail 'A senha da chave não foi informada.'
            }
            $passwordPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secureKeyPassword)
            try { $keyPassword = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($passwordPointer) }
            finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($passwordPointer) }
        }
        if ($keyPassword -match '[^\x20-\x7E]') {
            Fail 'Senha inválida para PKCS12: use somente caracteres ASCII imprimíveis (sem acentos, emoji ou caracteres especiais Unicode). Tente novamente com letras sem acento, números e símbolos comuns.'
        }
        $env:PB_KEYSTORE_PASS = $keyPassword

        if ($NovaChave) {
            if (Test-Path -LiteralPath $keyMarker -PathType Leaf) {
                Fail 'Uma nova chave já foi criada neste diretório. O gerador não criará outra automaticamente. Use a chave existente ou faça um reset manual consciente.'
            }
            if (Test-Path -LiteralPath $keystore -PathType Leaf) {
                $archiveDir = Join-Path $Work 'old-keys'
                New-Item -ItemType Directory -Path $archiveDir -Force | Out-Null
                $archivePath = Join-Path $archiveDir ('projectivy-bridge-previous-' + (Get-Date -Format 'yyyyMMdd_HHmmss') + '.keystore')
                Move-Item -LiteralPath $keystore -Destination $archivePath
                Write-Host 'Keystore anterior arquivada localmente; não será reutilizada.' -ForegroundColor DarkYellow
            }
            New-Item -ItemType Directory -Path $Tools -Force | Out-Null
            Say 'Criando nova identidade de assinatura'
            Run-Exe $keytool @(
                '-genkeypair',
                '-alias','projectivybridge',
                '-keyalg','RSA',
                '-keysize','2048',
                '-sigalg','SHA256withRSA',
                '-validity','10000',
                '-storetype','PKCS12',
                '-keystore',$keystore,
                '-dname','CN=ProjectivyBridge, OU=Android, O=ProjectivyBridge, C=BR',
                '-storepass:env','PB_KEYSTORE_PASS',
                '-keypass:env','PB_KEYSTORE_PASS'
            )
            $markerText = @(
                'Uma nova identidade de assinatura foi criada.',
                ('Criada em: ' + (Get-Date -Format 'yyyy-MM-dd HH:mm:ss K')),
                'Alias: projectivybridge',
                'Formato: PKCS12 / RSA 2048 / SHA256withRSA',
                'Não apague nem substitua esta chave; faça backup seguro.'
            ) -join [Environment]::NewLine
            [IO.File]::WriteAllText($keyMarker,$markerText,[Text.UTF8Encoding]::new($false))
            Write-Host 'Nova keystore criada. A identidade será fixada ao certificado desta compilação.' -ForegroundColor Green
        } elseif (-not (Test-Path -LiteralPath $keystore -PathType Leaf)) {
            Fail 'A nova keystore não existe. Na primeira geração, execute: .\GERAR-APK.ps1 -NovaChave'
        }

        $keyInfo = $null
        $oldPreference = $ErrorActionPreference
        try {
            $ErrorActionPreference = 'Continue'
            $keyInfo = & $keytool '-list' '-v' '-keystore' $keystore '-alias' 'projectivybridge' '-storepass:env' 'PB_KEYSTORE_PASS' 2>&1
            $keyInfoExit = $LASTEXITCODE
        } finally { $ErrorActionPreference = $oldPreference }
        if ($keyInfoExit -ne 0) {
            $keyInfo | ForEach-Object { Write-Host $_ -ForegroundColor DarkRed }
            Fail 'Não foi possível abrir a keystore ou localizar o alias projectivybridge. Confira a senha; a chave não será substituída.'
        }
        $keyInfoText = ($keyInfo | Out-String)
        $keySignerMatch = [regex]::Match($keyInfoText,'(?im)^\s*SHA256:\s*([0-9A-F:]{64,95})\s*$')
        if (-not $keySignerMatch.Success) { Fail 'O keytool não retornou a impressão digital SHA-256 do certificado da keystore.' }
        $keystoreSigner = ($keySignerMatch.Groups[1].Value -replace ':','').ToLowerInvariant()
        if ($keystoreSigner -notmatch '^[0-9a-f]{64}$') { Fail 'A impressão digital da keystore tem formato inválido.' }

        $expectedSignerFile = Join-Path $Base 'CERTIFICADO-REFERENCIA-SHA256.txt'
        if ($NovaChave) {
            $referenceText = @(
                'Projectivy Bridge - certificado da nova identidade de assinatura',
                ('Criado localmente em: ' + (Get-Date -Format 'yyyy-MM-dd HH:mm:ss K')),
                'Alias: projectivybridge',
                'Formato: PKCS12 / RSA 2048 / SHA256withRSA',
                ('SHA-256 do certificado: ' + $keystoreSigner),
                'Este certificado passa a identificar as próximas versões do ProjectivyBridge. Preserve a keystore original desta nova identidade.'
            ) -join [Environment]::NewLine
            [IO.File]::WriteAllText($expectedSignerFile,$referenceText,[Text.UTF8Encoding]::new($false))
        } else {
            if (-not (Test-Path -LiteralPath $expectedSignerFile -PathType Leaf)) {
                Fail 'Arquivo de referência do certificado ausente. Execute primeiro GERAR-APK.ps1 -NovaChave.'
            }
            $expectedSignerMatch = [regex]::Match((Get-Content -LiteralPath $expectedSignerFile -Raw),'(?im)SHA-256 do certificado:\s*([0-9a-f]{64})')
            if (-not $expectedSignerMatch.Success) {
                Fail 'A referência da nova assinatura ainda não foi criada. Execute primeiro GERAR-APK.ps1 -NovaChave.'
            }
            $expectedSigner = $expectedSignerMatch.Groups[1].Value.ToLowerInvariant()
            if ($keystoreSigner -ne $expectedSigner) {
                Fail "A keystore local não corresponde ao certificado de referência. Esperado: $expectedSigner; encontrado: $keystoreSigner. Não será usado outro arquivo de chave."
            }
        }

        Say 'Assinando e verificando o APK'
        Run-Exe $java @('-cp',$apksignerJar,'com.android.apksigner.ApkSignerTool','sign','--ks',$keystore,'--ks-key-alias','projectivybridge','--ks-pass','env:PB_KEYSTORE_PASS','--key-pass','env:PB_KEYSTORE_PASS','--out',$finalApk,$alignedApk)
        $oldVerifyPreference = $ErrorActionPreference
        try {
            $ErrorActionPreference = 'Continue'
            $verifyOutput = & $java '-cp' $apksignerJar 'com.android.apksigner.ApkSignerTool' 'verify' '--verbose' '--print-certs' $finalApk 2>&1
            $verifyExitCode = $LASTEXITCODE
        } finally { $ErrorActionPreference = $oldVerifyPreference }
        $verifyText = ($verifyOutput | Out-String)
        if ($verifyExitCode -ne 0) {
            $verifyOutput | ForEach-Object { Write-Host $_ -ForegroundColor DarkRed }
            Fail 'O apksigner não conseguiu verificar a assinatura do APK.'
        }
        $signerMatch = [regex]::Match($verifyText,'(?im)Signer #1 certificate SHA-256 digest:\s*([0-9a-f]{64})')
        if (-not $signerMatch.Success) { Fail 'Não foi possível obter a impressão digital SHA-256 do APK assinado.' }
        $actualSigner = $signerMatch.Groups[1].Value.ToLowerInvariant()
        if ($actualSigner -ne $keystoreSigner) {
            Fail "A assinatura gerada não corresponde à keystore local. Esperado: $keystoreSigner; encontrado: $actualSigner."
        }
        if (-not $NovaChave -and $actualSigner -ne $expectedSigner) {
            Fail 'O certificado do APK não corresponde à referência local. A publicação foi cancelada.'
        }
    } finally {
        if ([string]::IsNullOrEmpty($previousKeyPassword)) {
            Remove-Item Env:PB_KEYSTORE_PASS -ErrorAction SilentlyContinue
        } else {
            $env:PB_KEYSTORE_PASS = $previousKeyPassword
        }
        $keyPassword = $null
        if ($null -ne $secureKeyPassword) { $secureKeyPassword.Dispose() }
    }





    Say 'Validando e publicando o APK'
    $outputDir = Join-Path $Base 'SAIDA'
    New-Item -ItemType Directory -Force -Path $outputDir | Out-Null
    $published = Join-Path $outputDir 'ProjectivyBridge.apk'
    Copy-Item -LiteralPath $finalApk -Destination $published -Force
    $apkHash = (Get-FileHash -LiteralPath $published -Algorithm SHA256).Hash.ToLowerInvariant()
    Set-Content -LiteralPath (Join-Path $outputDir 'SHA256.txt') -Value $apkHash -Encoding ASCII
    $apkSize = (Get-Item $published).Length
    if ($apkSize -lt 50000) { Fail 'O APK final ficou pequeno demais; publicação cancelada.' }
    Write-Host ''
    Write-Host 'BUILD CONCLUÍDO' -ForegroundColor Green
    Write-Host "APK: SAIDA\ProjectivyBridge.apk"
    Write-Host ('Tamanho: ' + [math]::Round($apkSize / 1MB,2) + ' MB')
    Write-Host "SHA-256 APK: $apkHash"
    Write-Host "SHA-256 certificado: $actualSigner"
    Write-Host 'Compatibilidade: Fire OS 6/API 25, Fire OS 7/API 28 e Fire OS 8/API 30.'
    if ($NovaChave) {
        Write-Host "Nova chave privada: $keystore" -ForegroundColor Yellow
        Write-Host 'Faça backup seguro da keystore antes de fechar esta janela.' -ForegroundColor Yellow
        Write-Host 'Publique o novo certificado e configure os segredos antes de usar o build remoto.'
    }

    Write-Host 'Nenhum dispositivo foi procurado, conectado ou alterado durante a geração.' -ForegroundColor Green

} catch {
    Write-Host "`nERRO NA GERAÇÃO: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
