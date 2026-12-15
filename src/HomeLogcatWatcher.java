package com.firehome.manager;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.util.Log;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lightweight in-process HOME observer hosted by the system-bound AccessibilityService.
 * It intentionally is not an Android Service/foreground service: this avoids Android 12+
 * background-FGS start restrictions, Android 14 special-use FGS policy and the
 * persistent service notification. A logcat utility child process is still used while
 * observation is enabled. The observer exists only while Guard is connected and READ_LOGS is granted.
 */
final class HomeLogcatWatcher {
    static final String ACTION_HOME_SIGNAL = "com.firehome.manager.action.EARLY_HOME_SIGNAL";
    static final String ACTION_RESTART = "com.firehome.manager.action.RESTART_HOME_WATCH";
    static final String ACTION_START = "com.firehome.manager.action.START_HOME_WATCH";
    static final String ACTION_STOP = "com.firehome.manager.action.STOP_HOME_WATCH";
    static final String ACTION_STATUS = "com.firehome.manager.action.HOME_WATCH_STATUS";
    // Persisted preference file name from earlier releases; do not change the value.
    static final String LEGACY_PREFS = "bridge_controls";
    static final String KEY_WATCH_ENABLED = "logcat_watch_enabled";
    static final String KEY_WINDOWS_CHANGED_ENABLED = "windows_changed_enabled";
    static final String INTERNAL_PERMISSION = "com.firehome.manager.permission.INTERNAL";
    private static final String TAG = ProductIdentity.LOG_TAG;
    private static final long MIN_SIGNAL_INTERVAL_MS = HomeRequestGate.EARLY_DEBOUNCE_MS;
    private static final Object LOCK = new Object();
    private static final AtomicInteger GENERATION = new AtomicInteger(0);
    private static volatile Context appContext;
    private static volatile boolean running;
    private static volatile Process process;
    private static volatile Thread reader;

    private HomeLogcatWatcher() { }

    static void start(Context context, boolean restart) {
        if (context == null) return;
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        synchronized (LOCK) {
            if (running && !restart) return;
            stopReaderLocked();
            appContext = app;
            if (app.checkPermission("android.permission.READ_LOGS", android.os.Process.myPid(), android.os.Process.myUid())
                    != PackageManager.PERMISSION_GRANTED) {
                updateStatus(app, "READ_LOGS não concedida; usando fallback de Acessibilidade");
                Log.w(TAG, "homewatch: READ_LOGS não concedida; fallback de Acessibilidade permanece ativo");
                return;
            }
            final int token = GENERATION.incrementAndGet();
            running = true;
            updateStatus(app, "iniciando leitor logcat");
            Log.i(TAG, "homewatch: leitor em processo Guard ativo; READ_LOGS concedida");
            Thread thread = new Thread(() -> readLoop(app, token), "PB-HomeLogcat-" + token);
            thread.setDaemon(true);
            reader = thread;
            thread.start();
        }
    }

    static void stop(Context context) {
        Context app = context == null ? appContext
                : (context.getApplicationContext() != null ? context.getApplicationContext() : context);
        synchronized (LOCK) {
            stopReaderLocked();
            if (app != null) updateStatus(app, "desativado");
        }
    }

    private static void stopReaderLocked() {
        running = false;
        GENERATION.incrementAndGet();
        Process currentProcess = process;
        process = null;
        try { if (currentProcess != null) currentProcess.destroy(); } catch (Throwable ignored) { }
        Thread currentReader = reader;
        reader = null;
        if (currentReader != null && currentReader != Thread.currentThread()) currentReader.interrupt();
    }

    private static void readLoop(Context app, int token) {
        long lastSignal = 0L;
        int consecutiveFailures = 0;
        while (isCurrent(token)) {
            Process child = null;
            try {
                ProcessBuilder pb = new ProcessBuilder("logcat", "-b", "system", "-v", "threadtime",
                        "-v", "epoch", "-v", "uid", "-T", "1",
                        "ActivityManager:I", "ActivityTaskManager:I", "*:S");
                child = pb.redirectErrorStream(true).start();
                if (!isCurrent(token)) {
                    child.destroy();
                    break;
                }
                process = child;
                updateStatus(app, "ativo; aguardando HOME");
                BufferedReader in = new BufferedReader(new InputStreamReader(child.getInputStream(), "UTF-8"));
                String line;
                while (isCurrent(token) && (line = in.readLine()) != null) {
                    HomeLogParser.Entry entry = HomeLogParser.parse(line);
                    if (!HomeLogParser.isAmazonHomeStart(entry) || isSettingsOnlyCaller(app, entry.callerUid)) continue;
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastSignal < MIN_SIGNAL_INTERVAL_MS) continue;
                    lastSignal = now;
                    Intent signal = new Intent(ACTION_HOME_SIGNAL).setPackage(app.getPackageName());
                    signal.putExtra("source", "activity-manager-log");
                    signal.putExtra("elapsed", now);
                    signal.putExtra("log_epoch", entry.epochSeconds);
                    signal.putExtra("writer_uid", entry.writerUid);
                    signal.putExtra("caller_uid", entry.callerUid);
                    signal.putExtra("component", entry.component);
                    app.sendBroadcast(signal, INTERNAL_PERMISSION);
                    updateStatus(app, "HOME antecipado detectado");
                    Log.i(TAG, "homewatch: HOME antecipado validado; writerUid=" + entry.writerUid
                            + " callerUid=" + entry.callerUid + " component=" + entry.component);
                }
                int exitCode = child.waitFor();
                if (!isCurrent(token)) break;
                consecutiveFailures++;
                String detail = "logcat encerrou com código " + exitCode;
                Log.w(TAG, "homewatch: " + detail + "; tentativa " + consecutiveFailures + "/3");
                if (consecutiveFailures >= 3) {
                    stopAfterFailure(app, token, detail + "; fallback de Acessibilidade ativo");
                    break;
                }
                updateStatus(app, detail + "; tentando reiniciar o leitor");
            } catch (InterruptedException interrupted) {
                if (isCurrent(token)) {
                    Thread.currentThread().interrupt();
                    stopAfterFailure(app, token, "leitor interrompido; fallback de Acessibilidade ativo");
                }
                break;
            } catch (Exception failure) {
                if (!isCurrent(token)) break;
                consecutiveFailures++;
                Log.w(TAG, "homewatch: falha " + consecutiveFailures + "/3 ao iniciar/ler logcat", failure);
                if (consecutiveFailures >= 3) {
                    stopAfterFailure(app, token, "falha repetida no logcat; fallback de Acessibilidade ativo");
                    break;
                }
                updateStatus(app, "falha no logcat; tentando novamente (" + consecutiveFailures + "/3)");
            } finally {
                if (child != null) {
                    try { child.destroy(); } catch (Throwable ignored) { }
                    if (process == child) process = null;
                }
            }
            if (isCurrent(token)) {
                try { Thread.sleep(650L); }
                catch (InterruptedException interrupted) {
                    if (isCurrent(token)) {
                        Thread.currentThread().interrupt();
                        stopAfterFailure(app, token, "leitor interrompido; fallback de Acessibilidade ativo");
                    }
                    break;
                }
            }
        }
        if (GENERATION.get() == token) running = false;
    }

    private static boolean isCurrent(int token) {
        return running && GENERATION.get() == token;
    }

    private static void stopAfterFailure(Context app, int token, String status) {
        if (GENERATION.get() != token) return;
        running = false;
        updateStatus(app, status);
    }

    private static boolean isSettingsOnlyCaller(Context app, int uid) {
        if (uid <= HomeLogParser.SYSTEM_UID) return false;
        try {
            return HomeLogParser.isSettingsOnlyCaller(uid, app.getPackageManager().getPackagesForUid(uid));
        } catch (Throwable lookupFailure) {
            Log.w(TAG, "homewatch: não foi possível mapear UID chamador " + uid + "; mantendo o sinal", lookupFailure);
            return false;
        }
    }

    private static void updateStatus(Context app, String value) {
        try {
            app.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE).edit().putString("watcher_status", value).apply();
            Intent status = new Intent(ACTION_STATUS).setPackage(app.getPackageName());
            status.putExtra("status", value);
            app.sendBroadcast(status, INTERNAL_PERMISSION);
        } catch (Throwable failure) {
            Log.w(TAG, "homewatch: não foi possível comunicar o status", failure);
        }
    }
}
