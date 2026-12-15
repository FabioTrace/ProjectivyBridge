package com.firehome.manager;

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

/** Fire OS 6 fallback: UsageStats detects Amazon HOME; an exact alarm opens the chosen launcher. */
public final class Keeper extends Service {
    private static final String AMAZON = "com.amazon.tv.launcher";
    private static final String AMAZON_HOME = "com.amazon.tv.launcher.ui.HomeActivity_vNext";
    private static final String AMAZON_HOME_LEGACY = "com.amazon.tv.launcher.ui.HomeActivity";
    private static final String FIRE_HOME_STARTER = "com.amazon.firehomestarter";
    private static final String LEGACY_NOTIFICATION_CHANNEL_ID = "projectivy_bridge_keeper";
    private static final long POLL_MS = 150L;
    private static final long DEBOUNCE_MS = 500L;
    static final String ACTION_STOP = "com.firehome.manager.action.STOP_KEEPER";
    private HandlerThread thread;
    private Handler worker;
    private UsageStatsManager usage;
    private long lastLaunch;
    private String topClass;
    private static volatile boolean paused;

    static boolean isMasterEnabled(Context context) {
        if (context == null) return true;
        return context.getApplicationContext()
                .getSharedPreferences(HomeLogcatWatcher.LEGACY_PREFS, Context.MODE_PRIVATE)
                .getBoolean("master_enabled", true);
    }

    static void pause() { paused = true; }

    static void start(Context context) {
        if (context == null || Build.VERSION.SDK_INT >= 28) return;
        final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        if (!isMasterEnabled(app)) {
            Log.i(ProductIdentity.LOG_TAG, "Keeper pausado pelo usuário (master_enabled=false).");
            return;
        }
        if (!RamGuardian.hasUsageAccess(app)) {
            Log.w(ProductIdentity.LOG_TAG, "Keeper aguardando a permissão Uso de Apps.");
            return;
        }
        paused = false;
        Intent serviceIntent = new Intent(app, Keeper.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                java.lang.reflect.Method startForegroundService =
                        Context.class.getMethod("startForegroundService", Intent.class);
                startForegroundService.invoke(app, serviceIntent);
            } else {
                app.startService(serviceIntent);
            }
        } catch (Throwable t) {
            Log.e(ProductIdentity.LOG_TAG, "Keeper start failed", t);
        }
    }

    static void stop(Context context) {
        paused = true;
        if (context == null || Build.VERSION.SDK_INT >= 28) return;
        final Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        try {
            LauncherCatalog.Target target = LauncherController.resolveActiveOrFallback(app);
            if (target != null) {
                Intent intent = LauncherController.buildLaunchIntent(app, target);
                int flags = PendingIntent.FLAG_NO_CREATE;
                if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
                PendingIntent pending = PendingIntent.getActivity(app, 31, intent, flags);
                if (pending != null) {
                    AlarmManager alarms = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
                    if (alarms != null) alarms.cancel(pending);
                    pending.cancel();
                }
            }
        } catch (Throwable ignored) { }
        try { app.stopService(new Intent(app, Keeper.class)); }
        catch (Throwable ignored) { }
    }

    private Notification buildForegroundNotification() {
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                Class<?> channelType = Class.forName("android.app.NotificationChannel");
                Object channel = channelType.getConstructor(String.class, CharSequence.class, int.class)
                        .newInstance(LEGACY_NOTIFICATION_CHANNEL_ID, "Proteção do botão HOME", 2 /* IMPORTANCE_LOW */);
                channelType.getMethod("setDescription", String.class)
                        .invoke(channel, "Serviço necessário para detectar o HOME e abrir o launcher selecionado.");
                channelType.getMethod("setShowBadge", boolean.class).invoke(channel, false);
                Object notificationManager = getSystemService(Context.NOTIFICATION_SERVICE);
                if (notificationManager == null) throw new IllegalStateException("NotificationManager indisponível.");
                Class<?> managerType = Class.forName("android.app.NotificationManager");
                managerType.getMethod("createNotificationChannel", channelType)
                        .invoke(notificationManager, channel);
                java.lang.reflect.Constructor<?> builderConstructor =
                        Notification.Builder.class.getConstructor(Context.class, String.class);
                builder = (Notification.Builder) builderConstructor.newInstance(this, LEGACY_NOTIFICATION_CHANNEL_ID);
            } catch (Throwable t) {
                Log.e(ProductIdentity.LOG_TAG, "Não foi possível criar o canal de notificação do Keeper.", t);
                throw new IllegalStateException("Canal de notificação do Keeper indisponível em API 26+.", t);
            }
        } else {
            builder = new Notification.Builder(this);
        }
        return builder
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle(ProductIdentity.NAME)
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
        startForeground(1, buildForegroundNotification());
        if (!isMasterEnabled(this)) {
            paused = true;
            stopForeground(true);
            stopSelf();
            return;
        }
        thread = new HandlerThread("projectivy-home-keeper");
        thread.start();
        worker = new Handler(thread.getLooper());
        worker.post(poll);
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            try { check(); } catch (Throwable t) { Log.w(ProductIdentity.LOG_TAG, "Keeper poll failed", t); }
            if (worker != null && isMasterEnabled(Keeper.this)) worker.postDelayed(this, POLL_MS);
        }
    };

    private boolean isLauncherPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        LauncherCatalog.Target active = LauncherController.getActiveTarget(this);
        if (active != null && pkg.equals(active.packageName)) return true;
        LauncherCatalog.Target fallback = LauncherController.getFallbackTarget(this);
        return fallback != null && pkg.equals(fallback.packageName);
    }

    private void check() {
        if (!isMasterEnabled(this)) {
            paused = true;
            stopForeground(true);
            stopSelf();
            return;
        }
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
                if (isLauncherPackage(top)) RamGuardian.scheduleAfterHome(this);
                else if (!getPackageName().equals(top)) RamGuardian.recordForegroundApp(this, top);
            }
            return;
        }
        if (!paused && isMasterEnabled(this) && isAmazonHome(top, topClass)) launchIfNeeded();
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
        if (!isMasterEnabled(this) || paused) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastLaunch < DEBOUNCE_MS) return;
        LauncherCatalog.Target target = LauncherController.resolveActiveOrFallback(this);
        if (target == null) return;
        lastLaunch = now;
        Intent intent = LauncherController.buildLaunchIntent(this, target);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pending = PendingIntent.getActivity(this, 31, intent, flags,
                ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle());
        AlarmManager alarms = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
        if (alarms != null) {
            alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, now, pending);
            Log.i(ProductIdentity.LOG_TAG, "Keeper queued launcher: " + target.packageName);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if ((intent != null && ACTION_STOP.equals(intent.getAction())) || !isMasterEnabled(this)) {
            paused = true;
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        RamGuardian.onSystemTrimMemory(this, level);
    }

    @Override public void onDestroy() {
        if (worker != null) worker.removeCallbacksAndMessages(null);
        if (thread != null) thread.quitSafely();
        stopForeground(true);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
