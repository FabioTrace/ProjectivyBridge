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


function Replace-ExactlyOne {
    param(
        [Parameter(Mandatory=$true)][string]$Text,
        [Parameter(Mandatory=$true)][string]$Pattern,
        [Parameter(Mandatory=$true)][AllowEmptyString()][string]$Replacement,
        [Parameter(Mandatory=$true)][string]$Description
    )
    $foundMatches = [regex]::Matches($Text, $Pattern)
    if ($foundMatches.Count -ne 1) {
        throw ($Description + ": expected exactly one source match; found " + $foundMatches.Count + ". No partial source rewrite is accepted.")
    }
    $match = $foundMatches[0]
    return $Text.Substring(0, $match.Index) + $Replacement + $Text.Substring($match.Index + $match.Length)
}

function Write-Utf8NoBom {
    param([string]$Path, [string]$Text)
    [System.IO.File]::WriteAllText($Path, $Text, [System.Text.UTF8Encoding]::new($false))
}

# Apply source-level compatibility adjustments before GERAR-APK.ps1 copies the HOME templates.
$guardPath = Join-Path $PSScriptRoot 'src\Guard.java'
$watchPath = Join-Path $PSScriptRoot 'src\HomeWatchService.java'
if (-not (Test-Path -LiteralPath $guardPath -PathType Leaf)) { throw 'src\Guard.java ausente no pacote beta2.' }
if (-not (Test-Path -LiteralPath $watchPath -PathType Leaf)) { throw 'src\HomeWatchService.java ausente no pacote beta2.' }

$guard = [System.IO.File]::ReadAllText($guardPath)
$guardAlreadyFixed = $guard.Contains('private static boolean isActiveWindowChange(AccessibilityEvent event)') -and $guard.Contains('Context.class.getMethod("startForegroundService", Intent.class).invoke(this, i);') -and $guard.IndexOf('private HomeLaunchPolicy launchPolicy;') -lt $guard.IndexOf('private final Handler handler') -and $guard.IndexOf('private boolean homeRequested;') -lt $guard.IndexOf('private final Handler handler') -and -not $guard.Contains('startForegroundService(i)') -and -not $guard.Contains('event.getWindowChanges()')
if (-not $guardAlreadyFixed) {
    $guard = Replace-ExactlyOne $guard '(?m)^    private HomeLaunchPolicy launchPolicy;\r?\n' '' 'Remove late launchPolicy field'
    $guard = Replace-ExactlyOne $guard '(?m)^    private boolean homeRequested;\r?\n' '' 'Remove late homeRequested field'
    $stateFields = @'
    static volatile long wokeAt;

    // State fields must precede Runnable field initializers that read them.
    private HomeLaunchPolicy launchPolicy;
    private boolean homeRequested;
'@
    $guard = Replace-ExactlyOne $guard '(?m)^    static volatile long wokeAt;\r?\n' $stateFields 'Move HOME state before Runnable initializers'
    $startForeground = @'
            if (Build.VERSION.SDK_INT >= 26) {
                // Reflective lookup keeps this class linkable on API 25.
                Context.class.getMethod("startForegroundService", Intent.class).invoke(this, i);
            } else {
                startService(i);
            }
'@
    $guard = Replace-ExactlyOne $guard '(?m)^            if \(Build\.VERSION\.SDK_INT >= 26\) startForegroundService\(i\); else startService\(i\);' $startForeground 'Replace API-26 foreground-service call'
    $guard = Replace-ExactlyOne $guard '\(event\.getWindowChanges\(\)\s*&\s*AccessibilityEvent\.WINDOWS_CHANGE_ACTIVE\)\s*!=\s*0' 'isActiveWindowChange(event)' 'Replace API-28 window-change call'
    $activeWindowHelper = @'
    /** Reads API-28 window-change details without statically linking API-28 symbols. */
    private static boolean isActiveWindowChange(AccessibilityEvent event) {
        if (event == null || Build.VERSION.SDK_INT < 28) return false;
        try {
            int activeMask = AccessibilityEvent.class.getField("WINDOWS_CHANGE_ACTIVE").getInt(null);
            Object value = AccessibilityEvent.class.getMethod("getWindowChanges").invoke(event);
            return value instanceof Integer && ((((Integer) value).intValue() & activeMask) != 0);
        } catch (Throwable ignored) {
            return false;
        }
    }

'@
    $guard = Replace-ExactlyOne $guard '(?m)^    @Override public void onAccessibilityEvent\(AccessibilityEvent event\) \{' ($activeWindowHelper + '    @Override public void onAccessibilityEvent(AccessibilityEvent event) {') 'Add reflective API-28 window helper'
    if ($guard.IndexOf('private HomeLaunchPolicy launchPolicy;') -gt $guard.IndexOf('private final Handler handler') -or $guard.IndexOf('private boolean homeRequested;') -gt $guard.IndexOf('private final Handler handler')) {
        throw 'Guard HOME state fields remain after Runnable initializers.'
    }
    if ($guard.Contains('startForegroundService(i)') -or $guard.Contains('event.getWindowChanges()')) {
        throw 'Guard still contains direct API 26/28 references after compatibility rewrite.'
    }
    Write-Utf8NoBom $guardPath $guard
    Write-Host 'Guard.java API-25 compatibility adjustments applied.' -ForegroundColor Green
} else {
    Write-Host 'Guard.java API-25 compatibility adjustments already present.' -ForegroundColor Green
}

$watch = [System.IO.File]::ReadAllText($watchPath)
$watchAlreadyFixed = $watch.Contains('private Notification.Builder createNotificationBuilder()') -and $watch.Contains('Class.forName("android.app.NotificationChannel")') -and $watch.Contains('import android.content.Context;') -and -not $watch.Contains('import android.app.NotificationChannel;') -and -not $watch.Contains('new Notification.Builder(this, "pb_home_watch")') -and -not $watch.Contains('new NotificationChannel(') -and -not $watch.Contains('nm.createNotificationChannel(')
if (-not $watchAlreadyFixed) {
    $watch = Replace-ExactlyOne $watch '(?m)^import android\.app\.NotificationChannel;\r?\n' '' 'Remove API-26 NotificationChannel import'
    $contextImports = 'import android.content.Context;' + [Environment]::NewLine + 'import android.content.Intent;' + [Environment]::NewLine
    $watch = Replace-ExactlyOne $watch '(?m)^import android\.content\.Intent;\r?\n' $contextImports 'Add Context import'
    $oldBuilderPattern = '(?m)^        createChannel\(\);\r?\n        Notification\.Builder builder = Build\.VERSION\.SDK_INT >= 26\r?\n                \? new Notification\.Builder\(this, "pb_home_watch"\) : new Notification\.Builder\(this\);'
    $watch = Replace-ExactlyOne $watch $oldBuilderPattern '        Notification.Builder builder = createNotificationBuilder();' 'Replace API-26 notification builder'
    $notificationBuilder = @'
    /**
     * Builds a channel-backed notification on API 26+ without statically linking
     * classes or constructors that are absent from the API 25 compile SDK.
     */
    private Notification.Builder createNotificationBuilder() {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                Class<?> channelClass = Class.forName("android.app.NotificationChannel");
                Object channel = channelClass
                        .getConstructor(String.class, CharSequence.class, Integer.TYPE)
                        .newInstance("pb_home_watch", "Projectivy Bridge HOME", NotificationManager.IMPORTANCE_MIN);
                NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                if (manager == null) throw new IllegalStateException("NotificationManager indisponível.");
                NotificationManager.class.getMethod("createNotificationChannel", channelClass).invoke(manager, channel);
                return (Notification.Builder) Notification.Builder.class
                        .getConstructor(Context.class, String.class).newInstance(this, "pb_home_watch");
            } catch (Throwable error) {
                Log.e(TAG, "homewatch: não foi possível criar canal de notificação", error);
                throw new IllegalStateException("Canal de notificação do HOME indisponível.", error);
            }
        }
        return new Notification.Builder(this);
    }
'@
    $watch = Replace-ExactlyOne $watch '(?ms)^    private void createChannel\(\) \{.*?^    \}' $notificationBuilder 'Replace API-26 notification channel method'
    if ($watch.Contains('import android.app.NotificationChannel;') -or $watch.Contains('new Notification.Builder(this, "pb_home_watch")') -or $watch.Contains('new NotificationChannel(') -or $watch.Contains('nm.createNotificationChannel(')) {
        throw 'HomeWatchService still contains direct API-26 references after compatibility rewrite.'
    }
    Write-Utf8NoBom $watchPath $watch
    Write-Host 'HomeWatchService.java API-25 compatibility adjustments applied.' -ForegroundColor Green
} else {
    Write-Host 'HomeWatchService.java API-25 compatibility adjustments already present.' -ForegroundColor Green
}


& $generatorPath
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
