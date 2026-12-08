[CmdletBinding()]
param(
    [string]$DependencyRoot = 'C:\ProjectivyBridge-Dependencias'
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
    Write-Host "Pasta de dependências: $depRoot" -ForegroundColor Green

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
    Write-Host "JDK validado: $javaVersion" -ForegroundColor Green
    Write-Host "Local: $jdkHome"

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
        $yesInput = ((1..60 | ForEach-Object { 'y' }) -join "`n") + "`n"
        $oldPreference = $ErrorActionPreference
        try {
            $ErrorActionPreference = 'Continue'
            $yesInput | & $sdkManager "--sdk_root=$Sdk" '--licenses' 2>&1 | ForEach-Object { Write-Host $_ }
            $licenseExit = $LASTEXITCODE
            if ($licenseExit -ne 0) { Fail "O Android SDK não conseguiu registrar as licenças (código $licenseExit)." }
            & $sdkManager "--sdk_root=$Sdk" 'platforms;android-25' 'build-tools;34.0.0' 2>&1 | ForEach-Object { Write-Host $_ }
            $installExit = $LASTEXITCODE
            if ($installExit -ne 0) { Fail "O Android SDK não conseguiu instalar API 25/Build Tools 34.0.0 (código $installExit)." }
        } finally { $ErrorActionPreference = $oldPreference }
    }
    foreach ($required in @($androidJar,$aapt2,$d8Jar,$apksignerJar,$zipalign)) {
        if (-not (Test-Path -LiteralPath $required)) { Fail "Componente Android ausente após instalação: $required" }
    }
    $env:ANDROID_HOME = $Sdk
    $env:ANDROID_SDK_ROOT = $Sdk
    Write-Host "Android SDK validado: $Sdk" -ForegroundColor Green
    Write-Host 'API 25 + Build Tools 34.0.0: OK' -ForegroundColor Green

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
    Write-Host "Fonte validada: $repo" -ForegroundColor Green

    Say 'Adaptando o Guard do dumbtv (fonte local)'
    $guardFile = Join-Path $repo 'launcher\src\tv\dumbtv\home\Guard.java'
    $guardSource = Get-Content -LiteralPath $guardFile -Raw

    # O Guard original também acorda um filtro DNS que não faz parte desta adaptação.
    # Retiramos essa chamada e o alarme periódico associado, mantendo apenas a função HOME.
    $filterCall = '        Filter.watch(this);'
    if (-not $guardSource.Contains($filterCall)) { Fail 'Não encontrei a chamada Filter.watch esperada no Guard.' }
    $guardSource = $guardSource.Replace($filterCall, '        // Projectivy Bridge: somente redirecionamento HOME; sem watchdog DNS.')

    $oldConstant = 'private static final String AMAZON_HOME = "com.amazon.tv.launcher.ui.HomeActivity_vNext";'
    if (-not $guardSource.Contains($oldConstant)) { Fail 'Não encontrei o ponto de inserção do pacote Projectivy no Guard.' }
    $guardSource = $guardSource.Replace($oldConstant, $oldConstant + "`r`n    private static final String PROJECTIVY = `"com.spocky.projengmenu`";`r`n    private static final String PERF_PREFS = `"home_performance`";")

    $oldCover = 'private static final long COVER_MAX_MS = 1500;'
    if (-not $guardSource.Contains($oldCover)) { Fail 'Não encontrei o tempo de cobertura esperado no Guard.' }
    $guardSource = $guardSource.Replace($oldCover, 'private static final long COVER_MAX_MS = 1200;')

    $coverFieldPattern = 'private View cover;'
    if (-not $guardSource.Contains($coverFieldPattern)) { Fail 'Não encontrei o campo cover no Guard.' }
    $guardSource = $guardSource.Replace($coverFieldPattern, "private View cover;`r`n    private WindowManager.LayoutParams coverParams;`r`n    private boolean isBlackCoverEnabled() { return getSharedPreferences(PERF_PREFS, MODE_PRIVATE).getBoolean(`"black_cover_enabled`", false); }")

    $overlayPattern = 'WindowManager\.LayoutParams lp = new WindowManager\.LayoutParams\(\s*WindowManager\.LayoutParams\.MATCH_PARENT, WindowManager\.LayoutParams\.MATCH_PARENT,\s*WindowManager\.LayoutParams\.TYPE_ACCESSIBILITY_OVERLAY,\s*WindowManager\.LayoutParams\.FLAG_NOT_FOCUSABLE\s*\|\s*WindowManager\.LayoutParams\.FLAG_NOT_TOUCHABLE\s*\|\s*WindowManager\.LayoutParams\.FLAG_LAYOUT_IN_SCREEN,\s*PixelFormat\.OPAQUE\);\s*lp\.windowAnimations = 0;\s*\(\(WindowManager\) getSystemService\(WINDOW_SERVICE\)\)\.addView\(view, lp\);\s*cover = view;'
    $overlayReplacement = @'
boolean blackCover = isBlackCoverEnabled();
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                blackCover ? WindowManager.LayoutParams.MATCH_PARENT : 1,
                blackCover ? WindowManager.LayoutParams.MATCH_PARENT : 1,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
        lp.windowAnimations = 0;
        ((WindowManager) getSystemService(WINDOW_SERVICE)).addView(view, lp);
        coverParams = lp;
        cover = view;
'@
    if ([regex]::Matches($guardSource,$overlayPattern).Count -ne 1) { Fail 'Não encontrei os parâmetros da janela overlay no Guard.' }
    $guardSource = [regex]::Replace($guardSource,$overlayPattern,[System.Text.RegularExpressions.MatchEvaluator]{ param($m) $overlayReplacement.TrimEnd("`r","`n") },[System.Text.RegularExpressions.RegexOptions]::None)

    $launchPattern = 'Intent i = new Intent\(Intent\.ACTION_MAIN\)\.addCategory\(Intent\.CATEGORY_HOME\)\s+\.setClass\(c, Home\.class\)\s+\.addFlags\(Intent\.FLAG_ACTIVITY_NEW_TASK \| Intent\.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED\);'
    $launchReplacement = @'
Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                .setClassName("com.spocky.projengmenu", "com.spocky.projengmenu.ui.home.MainActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP
                        | Intent.FLAG_ACTIVITY_NO_ANIMATION);
'@
    $launchMatches = [regex]::Matches($guardSource,$launchPattern)
    if ($launchMatches.Count -ne 1) { Fail "Esperava encontrar exatamente um destino Home.class; encontrei $($launchMatches.Count)." }
    $guardSource = [regex]::Replace($guardSource,$launchPattern,[System.Text.RegularExpressions.MatchEvaluator]{ param($m) $launchReplacement.TrimEnd("`r","`n") },[System.Text.RegularExpressions.RegexOptions]::None)

    $eventPattern = 'if \(!AMAZON\.contentEquals\(pkg\)\) \{\s*if \("com\.android\.systemui"\.contentEquals\(pkg\) \|\| "android"\.contentEquals\(pkg\)\) return;'
    $eventReplacement = @'
if (!AMAZON.contentEquals(pkg)) {
            if (PROJECTIVY.contentEquals(pkg)) {
                recordProjectivyArrival();
                cancelRetry();
                onAmazonHome = false;
                paused = false;
                arrived(this);
                uncover();
                RamGuardian.scheduleAfterHome(this);
                log("Projectivy is visible; cover removed");
                return;
            }
            if ("com.android.systemui".contentEquals(pkg) || "android".contentEquals(pkg)) return;
'@
    $eventMatches = [regex]::Matches($guardSource,$eventPattern)
    if ($eventMatches.Count -ne 1) { Fail "Esperava encontrar exatamente um ponto de interceptação da janela; encontrei $($eventMatches.Count)." }
    $guardSource = [regex]::Replace($guardSource,$eventPattern,[System.Text.RegularExpressions.MatchEvaluator]{ param($m) $eventReplacement.TrimEnd("`r","`n") },[System.Text.RegularExpressions.RegexOptions]::None)

    $pendingClearPattern = '(?m)(^\s*boolean own = getPackageName\(\)\.contentEquals\(pkg\);\r?\n)(^\s*if \(own && !OwnWindow\.showsWhatIsInFront\(cls, View\.class\.getName\(\),\r?\n\s*Home\.class\.getName\(\), Home\.inFront\)\) return;\r?\n)(^\s*cancelRetry\(\);)'
    $pendingClearMatches = [regex]::Matches($guardSource,$pendingClearPattern)
    if ($pendingClearMatches.Count -ne 1) { Fail "Não encontrei exatamente um ponto para limpar a medição HOME cancelada; encontrei $($pendingClearMatches.Count)." }
    $guardSource = [regex]::Replace($guardSource,$pendingClearPattern,[System.Text.RegularExpressions.MatchEvaluator]{
        param($m)
        $m.Groups[1].Value + $m.Groups[2].Value + '            clearPendingHomeTiming();' + "`r`n" + $m.Groups[3].Value
    },[System.Text.RegularExpressions.RegexOptions]::None)

    # Marca o instante em que o redirecionamento HOME é enfileirado e mede até o evento
    # de janela do Projectivy. Isso fornece latência real, sem estimativa artificial.
    $homePattern = 'private static void home\(Context c, long delayMs\) \{\s*AlarmManager alarms = \(AlarmManager\) c\.getSystemService\(Context\.ALARM_SERVICE\);\s*alarms\.setExact\(AlarmManager\.ELAPSED_REALTIME_WAKEUP, SystemClock\.elapsedRealtime\(\) \+ delayMs,\s*launch\(c\)\);\s*\}'
    $homeReplacement = @'
private static void home(Context c, long delayMs) {
        long now = SystemClock.elapsedRealtime();
        long launchAt = now + Math.max(0L, delayMs);
        android.content.SharedPreferences prefs = c.getSharedPreferences(PERF_PREFS, Context.MODE_PRIVATE);
        long pending = prefs.getLong("pending_elapsed", 0L);
        if (pending <= 0L || now < pending || now - pending > 15000L) {
            prefs.edit().putLong("pending_elapsed", launchAt)
                    .putLong("pending_wall", System.currentTimeMillis()).apply();
        }
        AlarmManager alarms = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, launchAt, launch(c));
    }
'@
    $homeMatches = [regex]::Matches($guardSource,$homePattern)
    if ($homeMatches.Count -ne 1) { Fail "Esperava encontrar o método home(Context,long) para medir o tempo; encontrei $($homeMatches.Count)." }
    $guardSource = [regex]::Replace($guardSource,$homePattern,[System.Text.RegularExpressions.MatchEvaluator]{ param($m) $homeReplacement.TrimEnd("`r","`n") },[System.Text.RegularExpressions.RegexOptions]::None)

    $timingAnchor = '    /** Drops a queued launch, so it cannot pull the user back after they opened an app. */'
    $timingMethods = @'
    private void startHomeTiming() {
        android.content.SharedPreferences prefs = getSharedPreferences(PERF_PREFS, MODE_PRIVATE);
        long now = SystemClock.elapsedRealtime();
        long pending = prefs.getLong("pending_elapsed", 0L);
        if (pending <= 0L || now < pending || now - pending > 15000L) {
            prefs.edit().putLong("pending_elapsed", now)
                    .putLong("pending_wall", System.currentTimeMillis()).apply();
        }
    }

    private void recordProjectivyArrival() {
        android.content.SharedPreferences prefs = getSharedPreferences(PERF_PREFS, MODE_PRIVATE);
        long started = prefs.getLong("pending_elapsed", 0L);
        long now = SystemClock.elapsedRealtime();
        if (started > 0L && now >= started && now - started <= 15000L) {
            long duration = now - started;
            int samples = prefs.getInt("samples", 0);
            long average = prefs.getLong("average_ms", duration);
            long nextAverage = samples <= 0 ? duration : Math.round(((double) average * samples + duration) / (samples + 1));
            prefs.edit().putLong("last_ms", duration).putLong("last_wall_ms", System.currentTimeMillis())
                    .putLong("average_ms", nextAverage).putInt("samples", samples + 1)
                    .remove("pending_elapsed").remove("pending_wall").apply();
        } else {
            clearPendingHomeTiming();
        }
    }

    private void clearPendingHomeTiming() {
        getSharedPreferences(PERF_PREFS, MODE_PRIVATE).edit()
                .remove("pending_elapsed").remove("pending_wall").apply();
    }

'@
    if (-not $guardSource.Contains($timingAnchor)) { Fail 'Não encontrei o ponto de inserção da medição HOME -> Projectivy.' }
    $guardSource = $guardSource.Replace($timingAnchor, $timingMethods + $timingAnchor)

    $guardSource = $guardSource.Replace('log("bringing dumbtv home up");', 'log("opening Projectivy");')
    $coverLogicPattern = 'if \(cover == null\) \{\s*home\(this\);\s*return;\s*\}\s*boolean shown = cover\.getVisibility\(\) == View\.VISIBLE;\s*cover\(\);'
    $coverLogicReplacement = @'
if (cover == null) {
            home(this);
            return;
        }
        boolean blackCover = isBlackCoverEnabled();
        if (!blackCover && Build.VERSION.SDK_INT < 29) {
            home(this);
            return;
        }
        boolean shown = cover.getVisibility() == View.VISIBLE;
        cover();
'@
    if ([regex]::Matches($guardSource,$coverLogicPattern).Count -ne 1) { Fail 'Não encontrei a lógica de cobertura em launchWhenCovered().' }
    $guardSource = [regex]::Replace($guardSource,$coverLogicPattern,[System.Text.RegularExpressions.MatchEvaluator]{ param($m) $coverLogicReplacement.TrimEnd("`r","`n") },[System.Text.RegularExpressions.RegexOptions]::None)

    $coverMethodPattern = 'private void cover\(\) \{\s*if \(cover == null\) return;\s*cover\.setBackgroundColor\(Config\.get\(this\)\.background\(\)\);\s*cover\.setVisibility\(View\.VISIBLE\);\s*handler\.removeCallbacks\(uncover\);\s*handler\.postDelayed\(uncover, COVER_MAX_MS\);\s*\}'
    $coverMethodReplacement = @'
private void cover() {
        if (cover == null) return;
        boolean blackCover = isBlackCoverEnabled();
        int targetSize = blackCover ? WindowManager.LayoutParams.MATCH_PARENT : 1;
        if (coverParams != null && (coverParams.width != targetSize || coverParams.height != targetSize)) {
            coverParams.width = targetSize;
            coverParams.height = targetSize;
            try { ((WindowManager) getSystemService(WINDOW_SERVICE)).updateViewLayout(cover, coverParams); }
            catch (Throwable ignored) {}
        }
        cover.setBackgroundColor(blackCover ? Config.get(this).background() : 0x00000000);
        cover.setVisibility(View.VISIBLE);
        handler.removeCallbacks(uncover);
        handler.postDelayed(uncover, COVER_MAX_MS);
    }
'@
    if ([regex]::Matches($guardSource,$coverMethodPattern).Count -ne 1) { Fail 'Não encontrei o método cover() no Guard.' }
    $guardSource = [regex]::Replace($guardSource,$coverMethodPattern,[System.Text.RegularExpressions.MatchEvaluator]{ param($m) $coverMethodReplacement.TrimEnd("`r","`n") },[System.Text.RegularExpressions.RegexOptions]::None)

    $launchTimingPattern = '(?m)(private void launchWhenCovered\(\) \{\s*)log\("opening Projectivy"\);'
    if ([regex]::Matches($guardSource,$launchTimingPattern).Count -ne 1) { Fail 'Não encontrei o ponto exato para iniciar a medição do redirecionamento HOME.' }
    $guardSource = [regex]::Replace($guardSource,$launchTimingPattern,'$1startHomeTiming();' + "`r`n        " + 'log("opening Projectivy");',1)
    $guardSource = $guardSource.Replace('if (!own) arrived(this);', 'if (!own) { arrived(this); RamGuardian.recordForegroundApp(this, pkg.toString()); }')
    $interruptPattern = '(?m)@Override\s+public void onInterrupt\(\) \{\}'
    if ([regex]::Matches($guardSource,$interruptPattern).Count -ne 1) { Fail 'Não encontrei onInterrupt() no Guard para conectar onTrimMemory.' }
    $guardSource = [regex]::Replace($guardSource,$interruptPattern,"@Override`r`n    public void onTrimMemory(int level) {`r`n        super.onTrimMemory(level);`r`n        RamGuardian.onSystemTrimMemory(this, level);`r`n    }`r`n`r`n    @Override`r`n    public void onInterrupt() {}",1)
    $guardSource = $guardSource.Replace('Log.i("dumbtv",', 'Log.i("ProjectivyBridge",')
    foreach ($requiredGuardToken in @('PERF_PREFS','startHomeTiming();','recordProjectivyArrival();','clearPendingHomeTiming();','RamGuardian.scheduleAfterHome(this);','RamGuardian.recordForegroundApp','RamGuardian.onSystemTrimMemory','isBlackCoverEnabled','PixelFormat.TRANSLUCENT','FLAG_ACTIVITY_NO_ANIMATION','uncover();')) {
        if (-not $guardSource.Contains($requiredGuardToken)) { Fail "Medição de desempenho HOME / Guardião incompleto; token ausente: $requiredGuardToken" }
    }
    [IO.File]::WriteAllText($guardFile,$guardSource,[System.Text.UTF8Encoding]::new($false))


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
    private static final String PROJECTIVY = "com.spocky.projengmenu";
    private static final String PROJECTIVY_ACTIVITY = "com.spocky.projengmenu.ui.home.MainActivity";
    private static final String NOTIFICATION_CHANNEL_ID = "projectivy_bridge_keeper";
    private static final long POLL_MS = 250L;
    private static final long DEBOUNCE_MS = 1600L;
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
        if (!AMAZON.equals(top)) {
            paused = false;
            if (top != null) {
                if (PROJECTIVY.equals(top)) RamGuardian.scheduleAfterHome(this);
                else if (!getPackageName().equals(top)) RamGuardian.recordForegroundApp(this, top);
            }
            return;
        }
        if (!paused && AMAZON_HOME.equals(topClass)) launchIfNeeded();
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
    foreach ($permissionName in @('android.permission.INTERNET','android.permission.REQUEST_INSTALL_PACKAGES','android.permission.KILL_BACKGROUND_PROCESSES')) {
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
    $versionCode = 24
    $versionName = '1.20-ProjectivyBridge-2.7.1'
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
    $previousKeyPassword = [Environment]::GetEnvironmentVariable('PB_KEYSTORE_PASS','Process')
    $secureKeyPassword = $null
    $keyPassword = $env:PB_KEYSTORE_PASS
    if ([string]::IsNullOrWhiteSpace($keyPassword)) {
        $secureKeyPassword = Read-Host 'Digite a senha da chave projectivybridge' -AsSecureString
        if ($null -eq $secureKeyPassword -or $secureKeyPassword.Length -eq 0) {
            Fail 'A senha da keystore não foi informada.'
        }
        $passwordPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secureKeyPassword)
        try { $keyPassword = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($passwordPointer) }
        finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($passwordPointer) }
        $env:PB_KEYSTORE_PASS = $keyPassword
    }
    $legacyCandidates = @(
        (Join-Path $Work 'projectivy-bridge.keystore'),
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
        Fail 'A chave de assinatura do Bridge v6 não foi encontrada. Geração cancelada para evitar criar uma assinatura incompatível. Copie projectivy-bridge.keystore para ProjectivyBridge-work\tools ou para a pasta de dependências. NÃO desinstale o Bridge existente.'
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
            Fail "O certificado do APK não corresponde ao Projectivy Bridge 2.7.0. Esperado: $expectedSigner; encontrado: $actualSigner. Não instale esta atualização."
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
    $published = Join-Path $outputDir 'ProjectivyBridge.apk'
    Copy-Item -LiteralPath $finalApk -Destination $published -Force
    $apkHash = (Get-FileHash -LiteralPath $published -Algorithm SHA256).Hash.ToLowerInvariant()
    Set-Content -LiteralPath (Join-Path $outputDir 'SHA256.txt') -Value $apkHash -Encoding ASCII
    $apkSize = (Get-Item $published).Length
    if ($apkSize -lt 50000) { Fail 'O APK final ficou pequeno demais; publicação cancelada.' }
    Write-Host "APK: $published" -ForegroundColor Green
    Write-Host "Tamanho: $apkSize bytes"
    Write-Host "SHA-256: $apkHash"
    Write-Host 'Perfis incluídos: Fire OS 6/API 25 (Keeper) e Fire OS 7/API 28 + Fire OS 8/API 30 (Guard).'
    Write-Host 'Nenhum dispositivo foi procurado, conectado ou alterado durante a geração.' -ForegroundColor Green

} catch {
    Write-Host "`nERRO NA GERAÇÃO: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
