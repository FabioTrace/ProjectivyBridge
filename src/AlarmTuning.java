package com.firehome.manager;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

/**
 * Optional Fire OS 7 (API 28) alarm tuning. Android normally clamps an exact alarm to min_futurity,
 * which turns an otherwise immediate HOME redirect into a multi-second wait.
 *
 * A normal installation cannot grant WRITE_SECURE_SETTINGS to itself. When the user grants that
 * development permission once over ADB, the Guard preserves the other alarm constants, sets only
 * min_futurity=0 while active, and restores the original value when it is disabled.
 */
final class AlarmTuning {
    private static final String ALARM_KEY = "alarm_manager_constants";
    private static final String PREFS = "home_alarm_tuning";
    private static final String KEY_ORIGINAL = "original";
    private static final String KEY_MODIFIED = "modified";
    private static final String KEY_HAD_ORIGINAL = "had_original";
    private static final String KEY_CHANGED = "changed";

    private AlarmTuning() { }

    static boolean isOptimized(Context context) {
        return context != null && Build.VERSION.SDK_INT == 28
                && "0".equals(AlarmConfig.minFuturity(readRaw(context)));
    }

    /** Returns true when min_futurity is zero after the attempt. Only API 28 is supported. */
    static boolean engage(Context context) {
        if (context == null || Build.VERSION.SDK_INT != 28) return false;
        String original = readRaw(context);
        SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if ("0".equals(AlarmConfig.minFuturity(original))) {
            // A new Android application ID cannot read the previous package's private
            // SharedPreferences. Never pretend this external value is ours to restore.
            if (!ownsCurrentValue(context, prefs, original)) {
                Log.w(ProductIdentity.LOG_TAG,
                        "min_futurity=0 já existia sem baseline local; valor externo preservado. " +
                        "Desative o Guard antigo de forma limpa antes de ativar este serviço.");
            }
            return true;
        }

        String modified = AlarmConfig.withZeroMinFuturity(original);
        boolean saved = prefs.edit()
                .putString(KEY_ORIGINAL, original == null ? "" : original)
                .putString(KEY_MODIFIED, modified)
                .putBoolean(KEY_HAD_ORIGINAL, original != null)
                .putBoolean(KEY_CHANGED, true)
                .commit();
        if (!saved) return false;

        try {
            Settings.Global.putString(context.getContentResolver(), ALARM_KEY, modified);
            if ("0".equals(AlarmConfig.minFuturity(readRaw(context)))) return true;
        } catch (Throwable ignored) { }

        // Fail closed: if verification failed, restore only the value this attempt wrote.
        restoreOriginal(context, prefs, modified);
        prefs.edit().clear().commit();
        return false;
    }

    /** Restores only the exact value written by this app, never a later third-party change. */
    static void release(Context context) {
        if (context == null) return;
        SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!prefs.getBoolean(KEY_CHANGED, false)) return;

        String modified = prefs.getString(KEY_MODIFIED, null);
        restoreOriginal(context, prefs, modified);
        prefs.edit().clear().commit();
    }

    private static void restoreOriginal(Context context, SharedPreferences prefs, String modified) {
        String current = readRaw(context);
        if (modified == null || !modified.equals(current)) return;
        try {
            if (prefs.getBoolean(KEY_HAD_ORIGINAL, false)) {
                Settings.Global.putString(context.getContentResolver(), ALARM_KEY,
                        prefs.getString(KEY_ORIGINAL, ""));
            } else {
                Settings.Global.putString(context.getContentResolver(), ALARM_KEY, null);
            }
        } catch (Throwable ignored) { }
    }

    static String describe(Context context) {
        if (context == null) return "Indisponível";
        if (Build.VERSION.SDK_INT >= 29) return "Direto (sem alarme neste perfil)";
        if (Build.VERSION.SDK_INT < 28) return "Não aplicável (Keeper no Fire OS 6)";
        String raw = readRaw(context);
        String value = AlarmConfig.minFuturity(raw);
        if ("0".equals(value)) {
            SharedPreferences prefs = context.getApplicationContext()
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            return ownsCurrentValue(context, prefs, raw)
                    ? "Otimizado pelo Fire Home Bridge (min_futurity=0)"
                    : "min_futurity=0 externo/sem baseline local — confira a migração";
        }
        if (value == null) return "Padrão do Fire OS (alarme pode aguardar)";
        return "min_futurity=" + value + " (alarme pode aguardar)";
    }

    private static boolean ownsCurrentValue(Context context, SharedPreferences prefs, String current) {
        if (context == null || prefs == null || current == null) return false;
        return prefs.getBoolean(KEY_CHANGED, false)
                && current.equals(prefs.getString(KEY_MODIFIED, null));
    }

    private static String readRaw(Context context) {
        try {
            return Settings.Global.getString(context.getContentResolver(), ALARM_KEY);
        } catch (Throwable ignored) {
            return null;
        }
    }

}
