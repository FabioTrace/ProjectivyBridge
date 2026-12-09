package tv.dumbtv.home;

import android.accessibilityservice.AccessibilityService;
import android.app.ActivityOptions;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

/**
 * Immediate HOME bridge for Projectivy on Fire OS 7/8.
 *
 * Fire OS normally handles HOME before an accessibility key filter sees it. In that case the
 * Amazon home window is the earliest observable signal: the Guard covers it immediately and
 * launches Projectivy without waiting for the old one-second retry window. On firmware that does
 * deliver KEYCODE_HOME, the key is consumed and Projectivy is launched before Amazon can appear.
 *
 * Fire OS 8 (API 29+) accepts direct activity starts from a system-bound AccessibilityService.
 * Fire OS 7 (API 28) still needs a system-sent alarm PendingIntent to escape APP_SWITCH_DELAY_TIME;
 * when WRITE_SECURE_SETTINGS has been granted, AlarmTuning removes the alarm's min_futurity wait.
 */
public final class Guard extends AccessibilityService {
    static final String AMAZON = "com.amazon.tv.launcher";
    private static final String AMAZON_HOME = "com.amazon.tv.launcher.ui.HomeActivity_vNext";
    private static final String AMAZON_HOME_LEGACY = "com.amazon.tv.launcher.ui.HomeActivity";
    private static final String FIRE_HOME_STARTER = "com.amazon.firehomestarter";
    private static final String AMAZON_FALLBACK_HOME = "com.amazon.tv.settings.v2.system.FallbackHome";

    private static final String PROJECTIVY = "com.spocky.projengmenu";
    private static final String PROJECTIVY_ACTIVITY = "com.spocky.projengmenu.ui.home.MainActivity";
    private static final String PERF_PREFS = "home_performance";
    private static final String COVER_PREFS_KEY = "instant_cover_v2";

    private static final long COVER_MAX_MS = 2500L;
    private static final long UNTUNED_ALARM_COVER_MAX_MS = 7500L;
    private static final long NO_COVER_MAX_MS = 1200L;
    private static final long TIMING_MAX_MS = 15000L;

    private static volatile boolean paused;
    private static Guard running;
    static volatile long wokeAt;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable uncover = this::uncover;
    private final Runnable retry = this::retryHome;
    private final Runnable alarmWatchdog = () -> alarmInFlight = false;

    private View cover;
    private WindowManager.LayoutParams coverParams;
    private HomeLaunchPolicy launchPolicy;
    private PendingIntent launchPendingIntent;
    private boolean alarmInFlight;
    private boolean keyHomeHandled;
    private boolean retriesEnabled;
    private boolean onAmazonHome;
    private boolean homeRequested;

    private final BroadcastReceiver screenOn = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            wokeAt = SystemClock.elapsedRealtime();
            log("screen on");
            if (Home.inFront) Home.woke();
            else if (!paused && (onAmazonHome || homeRequested)) requestHome("screen-on", false);
        }
    };

    /** Lets Amazon's home stay on screen until the user leaves it. */
    static void pause() {
        paused = true;
        if (running != null) {
            running.cancelRetry();
            running.cancelAlarm();
            running.homeRequested = false;
            running.onAmazonHome = false;
            running.keyHomeHandled = false;
            running.clearPendingHomeTiming();
            running.uncover();
        }
        Keeper.pause();
    }

    /** Called by the bundled legacy Home when it becomes visible. */
    static void arrived(Context context) {
        if (running != null) running.onProjectivyVisible("legacy-home");
        else cancelPendingLaunch(context);
    }

    /** Called once the bundled legacy Home has completed its entrance animation. */
    static void shown() {
        if (running != null) running.uncover();
    }

    static void amazon(Context context) {
        pause();
        Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .setPackage(AMAZON).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException e) {
            paused = false;
        }
    }

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        running = this;
        paused = false;
        if (Build.VERSION.SDK_INT == 28) {
            AlarmTuning.engage(this);
        } else {
            // Fire OS 8+ uses direct launch. Restore a global AlarmManager value that
            // an older Bridge version may have left behind before this service starts.
            AlarmTuning.release(this);
        }
        retriesEnabled = Build.VERSION.SDK_INT >= 29 || AlarmTuning.isOptimized(this);
        launchPolicy = new HomeLaunchPolicy(retriesEnabled);
        createCover();
        try {
            registerReceiver(screenOn, new IntentFilter(Intent.ACTION_SCREEN_ON));
        } catch (Throwable t) {
            Log.w("ProjectivyBridge", "guard: screen-on receiver unavailable", t);
        }
        log("service connected; direct=" + (Build.VERSION.SDK_INT >= 29)
                + " retries=" + retriesEnabled + " alarm=" + AlarmTuning.describe(this));
    }

    /** Refreshes the running service after WRITE_SECURE_SETTINGS is granted or tuning changes. */
    static void refreshAlarmTuning() {
        Guard guard = running;
        if (guard != null) guard.applyAlarmTuningState();
    }

    private void applyAlarmTuningState() {
        boolean nextRetries = Build.VERSION.SDK_INT >= 29 || AlarmTuning.isOptimized(this);
        if (retriesEnabled == nextRetries) return;
        retriesEnabled = nextRetries;
        if (launchPolicy != null) launchPolicy.setRetriesEnabled(retriesEnabled);
        if (homeRequested && launchPolicy != null) {
            cover();
            long now = SystemClock.elapsedRealtime();
            if (launchPolicy.delay(now) == 0L) pump(now);
            else scheduleRetry(now);
        }
        log("alarm tuning changed; retries=" + retriesEnabled
                + " alarm=" + AlarmTuning.describe(this));
    }

    private void createCover() {
        try {
            View view = new View(this);
            view.setVisibility(View.GONE);
            view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.OPAQUE);
            params.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
            params.windowAnimations = 0;
            ((WindowManager) getSystemService(WINDOW_SERVICE)).addView(view, params);
            cover = view;
            coverParams = params;
        } catch (Throwable t) {
            cover = null;
            coverParams = null;
            Log.w("ProjectivyBridge", "guard: cover unavailable", t);
        }
    }

    @Override public void onDestroy() {
        cancelRetry();
        cancelAlarm();
        handler.removeCallbacks(uncover);
        handler.removeCallbacks(alarmWatchdog);
        try {
            unregisterReceiver(screenOn);
        } catch (Throwable ignored) { }
        if (cover != null) {
            try { ((WindowManager) getSystemService(WINDOW_SERVICE)).removeView(cover); }
            catch (Throwable ignored) { }
            cover = null;
            coverParams = null;
        }
        AlarmTuning.release(this);
        if (running == this) running = null;
        super.onDestroy();
    }

    @Override public boolean onKeyEvent(KeyEvent event) {
        if (event == null || event.getKeyCode() != KeyEvent.KEYCODE_HOME || paused) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            startHomeTiming("key");
            cover();
            if (!projectivyAvailable()) {
                clearPendingHomeTiming();
                uncover();
                keyHomeHandled = false;
                return false;
            }
            requestHome("key", true);
            keyHomeHandled = true;
        }
        if (event.getAction() == KeyEvent.ACTION_UP) {
            boolean handled = keyHomeHandled;
            keyHomeHandled = false;
            return handled;
        }
        // Consume HOME only on firmware that actually delivers it to this service. Fire OS
        // normally consumes it earlier, in which case the window-state fallback below is used.
        return keyHomeHandled;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkgValue = event.getPackageName();
        CharSequence clsValue = event.getClassName();
        if (pkgValue == null) return;
        String pkg = pkgValue.toString();
        String cls = clsValue == null ? null : clsValue.toString();
        log("window " + pkg + "/" + cls);

        if (PROJECTIVY.equals(pkg)) {
            onProjectivyVisible("window");
            return;
        }
        if (isAmazonHomeEvent(pkg, cls)) {
            onAmazonHome();
            return;
        }
        if (AMAZON.equals(pkg) || FIRE_HOME_STARTER.equals(pkg)) {
            onAmazonNonHome();
            return;
        }
        if ("com.android.systemui".equals(pkg) || "android".equals(pkg)) return;

        boolean own = getPackageName().equals(pkg);
        if (own && !OwnWindow.showsWhatIsInFront(cls, View.class.getName(),
                Home.class.getName(), Home.inFront)) return;
        onUserWindow(pkg);
    }

    private void onAmazonHome() {
        onAmazonHome = true;
        if (paused) {
            cancelRetry();
            cancelAlarm();
            homeRequested = false;
            clearPendingHomeTiming();
            uncover();
            return;
        }
        // Start timing and queue the cover before the package-manager query so Amazon is hidden
        // as early as the firmware allows; requestHome() refreshes the timeout and launches.
        startHomeTiming("window");
        cover();
        requestHome("window", false);
    }

    private void requestHome(String source, boolean availabilityChecked) {
        if (paused || launchPolicy == null) return;
        if (!availabilityChecked && !projectivyAvailable()) {
            log("Projectivy not installed; leaving Amazon home visible");
            cancelRetry();
            cancelAlarm();
            homeRequested = false;
            clearPendingHomeTiming();
            uncover();
            return;
        }
        homeRequested = true;
        startHomeTiming(source);
        cover();
        long now = SystemClock.elapsedRealtime();
        launchPolicy.request(now);
        log("HOME requested by " + source + "; attempts=" + launchPolicy.getAttempts());
        pump(now);
    }

    private void pump(long now) {
        if (!homeRequested || paused || launchPolicy == null) return;
        if (!launchPolicy.take(now)) {
            scheduleRetry(now);
            return;
        }

        boolean launched;
        String path;
        if (Build.VERSION.SDK_INT >= 29 && tryDirectLaunch()) {
            cancelAlarm();
            launched = true;
            path = "direct";
        } else {
            launched = scheduleAlarmLaunch();
            path = "alarm";
        }
        log("launch attempt " + launchPolicy.getAttempts() + " via " + path
                + "; accepted=" + launched);
        scheduleRetry(now);
    }

    private void retryHome() {
        if (!homeRequested || paused || launchPolicy == null || !launchPolicy.isActive()) return;
        long now = SystemClock.elapsedRealtime();
        pump(now);
    }

    private void scheduleRetry(long now) {
        handler.removeCallbacks(retry);
        if (launchPolicy == null) return;
        long delay = launchPolicy.delay(now);
        if (delay >= 0L) handler.postDelayed(retry, delay);
    }

    private void cancelRetry() {
        handler.removeCallbacks(retry);
        if (launchPolicy != null) launchPolicy.cancel();
    }

    private boolean tryDirectLaunch() {
        try {
            startActivity(projectivyIntent(), ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle());
            return true;
        } catch (Throwable t) {
            log("direct launch failed: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            return false;
        }
    }

    private boolean scheduleAlarmLaunch() {
        // Never keep pushing an already queued alarm into the future. A retry may only replace it
        // after the watchdog proves that the previous alarm did not deliver.
        if (alarmInFlight) return true;
        try {
            AlarmManager alarms = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (alarms == null) return tryDirectLaunch();
            PendingIntent pending = launch(this);
            launchPendingIntent = pending;
            alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime(), pending);
            alarmInFlight = true;
            handler.removeCallbacks(alarmWatchdog);
            handler.postDelayed(alarmWatchdog, 1500L);
            return true;
        } catch (Throwable t) {
            log("alarm launch failed: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            launchPendingIntent = null;
            alarmInFlight = false;
            return tryDirectLaunch();
        }
    }

    private void cancelAlarm() {
        handler.removeCallbacks(alarmWatchdog);
        alarmInFlight = false;
        if (launchPendingIntent == null) return;
        try {
            AlarmManager alarms = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (alarms != null) alarms.cancel(launchPendingIntent);
        } catch (Throwable ignored) { }
        launchPendingIntent = null;
    }

    private static PendingIntent launch(Context context) {
        Intent intent = projectivyIntent(context);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(context, 0, intent, flags,
                ActivityOptions.makeCustomAnimation(context, 0, 0).toBundle());
    }

    private static void cancelPendingLaunch(Context context) {
        try {
            AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (alarms != null) alarms.cancel(launch(context));
        } catch (Throwable ignored) { }
    }

    private static Intent projectivyIntent(Context context) {
        return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                .setClassName(PROJECTIVY, PROJECTIVY_ACTIVITY)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP
                        | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                        | Intent.FLAG_ACTIVITY_NO_ANIMATION);
    }

    private Intent projectivyIntent() {
        return projectivyIntent(this);
    }

    private boolean projectivyAvailable() {
        try {
            return getPackageManager().resolveActivity(projectivyIntent(), 0) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void onProjectivyVisible(String source) {
        recordProjectivyArrival();
        finishHomeRequest();
        RamGuardian.scheduleAfterHome(this);
        log("Projectivy visible via " + source + "; cover removed");
    }

    private void onUserWindow(String pkg) {
        boolean hadRequest = homeRequested || onAmazonHome;
        finishHomeRequest();
        clearPendingHomeTiming();
        if (hadRequest) log("HOME cancelled because " + pkg + " is in front");
        if (!getPackageName().equals(pkg)) RamGuardian.recordForegroundApp(this, pkg);
    }

    private void onAmazonNonHome() {
        boolean hadRequest = homeRequested || onAmazonHome;
        finishHomeRequest();
        clearPendingHomeTiming();
        if (hadRequest) log("HOME cancelled because Amazon non-home window is in front");
    }

    private void finishHomeRequest() {
        cancelRetry();
        cancelAlarm();
        homeRequested = false;
        onAmazonHome = false;
        paused = false;
        uncover();
    }

    private static boolean isAmazonHomeEvent(String pkg, String cls) {
        if (cls == null) return false;
        if (AMAZON_HOME.equals(cls) || AMAZON_HOME_LEGACY.equals(cls)) return true;
        if (AMAZON_FALLBACK_HOME.equals(cls) && "com.amazon.tv.settings.v2".equals(pkg)) return true;
        if (FIRE_HOME_STARTER.equals(pkg)) {
            String lower = cls.toLowerCase(java.util.Locale.US);
            return lower.contains("homestarter") || lower.contains("homeactivity");
        }
        if (AMAZON.equals(pkg)) {
            String lower = cls.toLowerCase(java.util.Locale.US);
            return lower.contains("homeactivity") || lower.contains("homestarter");
        }
        return false;
    }

    private boolean isBlackCoverEnabled() {
        return getSharedPreferences(PERF_PREFS, MODE_PRIVATE)
                .getBoolean(COVER_PREFS_KEY, true);
    }

    private void cover() {
        if (cover == null || coverParams == null) return;
        boolean black = isBlackCoverEnabled();
        int targetSize = black ? WindowManager.LayoutParams.MATCH_PARENT : 1;
        if (coverParams.width != targetSize || coverParams.height != targetSize) {
            coverParams.width = targetSize;
            coverParams.height = targetSize;
            try { ((WindowManager) getSystemService(WINDOW_SERVICE)).updateViewLayout(cover, coverParams); }
            catch (Throwable ignored) { }
        }
        cover.setBackgroundColor(black ? 0xFF000000 : 0x00000000);
        cover.setVisibility(View.VISIBLE);
        handler.removeCallbacks(uncover);
        long timeout = black ? (retriesEnabled ? COVER_MAX_MS : UNTUNED_ALARM_COVER_MAX_MS)
                : NO_COVER_MAX_MS;
        handler.postDelayed(uncover, timeout);
    }

    private void uncover() {
        handler.removeCallbacks(uncover);
        if (cover != null) cover.setVisibility(View.GONE);
    }

    private void startHomeTiming(String source) {
        SharedPreferences prefs = getSharedPreferences(PERF_PREFS, MODE_PRIVATE);
        long now = SystemClock.elapsedRealtime();
        long pending = prefs.getLong("pending_elapsed", 0L);
        if (pending <= 0L || now < pending || now - pending > TIMING_MAX_MS) {
            prefs.edit().putLong("pending_elapsed", now)
                    .putLong("pending_wall", System.currentTimeMillis())
                    .putString("pending_source", source).apply();
        }
    }

    private void recordProjectivyArrival() {
        SharedPreferences prefs = getSharedPreferences(PERF_PREFS, MODE_PRIVATE);
        long started = prefs.getLong("pending_elapsed", 0L);
        long now = SystemClock.elapsedRealtime();
        if (started > 0L && now >= started && now - started <= TIMING_MAX_MS) {
            long duration = now - started;
            int samples = prefs.getInt("samples", 0);
            long average = prefs.getLong("average_ms", duration);
            long nextAverage = samples <= 0 ? duration
                    : Math.round(((double) average * samples + duration) / (samples + 1));
            prefs.edit().putLong("last_ms", duration)
                    .putLong("last_wall_ms", System.currentTimeMillis())
                    .putLong("average_ms", nextAverage)
                    .putInt("samples", samples + 1)
                    .remove("pending_elapsed").remove("pending_wall")
                    .remove("pending_source").apply();
        } else {
            clearPendingHomeTiming();
        }
    }

    private void clearPendingHomeTiming() {
        getSharedPreferences(PERF_PREFS, MODE_PRIVATE).edit()
                .remove("pending_elapsed").remove("pending_wall")
                .remove("pending_source").apply();
    }

    private void log(String message) {
        Log.i("ProjectivyBridge", "guard: " + message + " (amazonHome=" + onAmazonHome
                + " requested=" + homeRequested + " paused=" + paused + ")");
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        RamGuardian.onSystemTrimMemory(this, level);
    }

    @Override public void onInterrupt() { }
}
