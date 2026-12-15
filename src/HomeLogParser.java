package com.firehome.manager;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Strict parser for logcat output produced with:
 *   logcat -b system -v threadtime -v epoch -v uid ...
 *
 * Expected header: epoch writerUid pid tid priority tag: message
 * Requiring the writer UID prevents accepting a look-alike line emitted by an app.
 */
final class HomeLogParser {
    private static final Pattern HEADER = Pattern.compile(
            "^(\\d{9,}(?:\\.\\d+)?)\\s+([A-Za-z0-9_]+)\\s+(\\d+)\\s+(\\d+)\\s+([VDIWEF])\\s+([A-Za-z0-9_.$-]+):\\s?(.*)$");
    private static final Pattern HOME_CATEGORY = Pattern.compile(
            "\\bcat=\\[[^]]*android\\.intent\\.category\\.HOME[^]]*\\]");
    private static final Pattern COMPONENT = Pattern.compile(
            "\\bcmp=(com\\.amazon\\.tv\\.launcher/[^\\s}]+|com\\.amazon\\.firehomestarter/[^\\s}]+)");
    private static final Pattern CALLER_UID = Pattern.compile("\\bfrom uid (\\d+)\\b");

    static final int SYSTEM_UID = 1000;

    static final class Entry {
        final double epochSeconds;
        final int writerUid;
        final int pid;
        final int tid;
        final char priority;
        final String tag;
        final String message;
        final int callerUid;
        final String component;

        Entry(double epochSeconds, int writerUid, int pid, int tid, char priority,
              String tag, String message, int callerUid, String component) {
            this.epochSeconds = epochSeconds;
            this.writerUid = writerUid;
            this.pid = pid;
            this.tid = tid;
            this.priority = priority;
            this.tag = tag;
            this.message = message;
            this.callerUid = callerUid;
            this.component = component;
        }
    }

    private HomeLogParser() { }

    static Entry parse(String line) {
        if (line == null) return null;
        Matcher header = HEADER.matcher(line.trim());
        if (!header.matches()) return null;
        try {
            double epoch = Double.parseDouble(header.group(1));
            int writerUid = parseUid(header.group(2));
            int pid = Integer.parseInt(header.group(3));
            int tid = Integer.parseInt(header.group(4));
            String message = header.group(7);
            Matcher caller = CALLER_UID.matcher(message);
            Matcher component = COMPONENT.matcher(message);
            int callerUid = -1;
            String componentName = null;
            if (caller.find()) callerUid = Integer.parseInt(caller.group(1));
            if (component.find()) componentName = component.group(1);
            return new Entry(epoch, writerUid, pid, tid, header.group(5).charAt(0),
                    header.group(6), message, callerUid, componentName);
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    private static int parseUid(String uid) {
        try { return Integer.parseInt(uid); }
        catch (NumberFormatException notNumeric) {
            return "system".equalsIgnoreCase(uid) ? SYSTEM_UID : -1;
        }
    }

    /** True only for a system-authored HOME launch targeting a known Amazon HOME component. */
    static boolean isAmazonHomeStart(Entry entry) {
        if (entry == null || entry.writerUid != SYSTEM_UID) return false;
        if (!"ActivityManager".equals(entry.tag) && !"ActivityTaskManager".equals(entry.tag)) return false;
        String message = entry.message;
        if (!message.startsWith("START u0 {")) return false;
        if (!message.contains("act=android.intent.action.MAIN")) return false;
        if (!HOME_CATEGORY.matcher(message).find()) return false;
        if (entry.callerUid < 0 || entry.component == null) return false;
        if (entry.component.startsWith("com.amazon.tv.launcher/")) {
            String activity = entry.component.substring("com.amazon.tv.launcher/".length());
            return activity.contains("HomeActivity") || activity.contains("HomeStarterActivity");
        }
        if (entry.component.startsWith("com.amazon.firehomestarter/")) {
            String activity = entry.component.substring("com.amazon.firehomestarter/".length());
            return activity.contains("HomeStarterActivity") || activity.contains("HomeActivity");
        }
        return false;
    }

    /**
     * Excludes a HOME launch requested exclusively by a Settings package. System UID callers
     * are never classified this way: on the AFTSSS logs, the physical HOME key is reported as
     * "from uid 1000", and UID 1000 must not be mistaken for Amazon Settings.
     * Unknown/shared UID mappings fail open so a PackageManager lookup cannot suppress recovery.
     */
    static boolean isSettingsOnlyCaller(int callerUid, String[] packages) {
        if (callerUid <= SYSTEM_UID || packages == null || packages.length == 0) return false;
        for (String pkg : packages) {
            if (pkg == null || !(pkg.startsWith("com.android.settings")
                    || pkg.startsWith("com.amazon.tv.settings"))) return false;
        }
        return true;
    }

    static boolean isAmazonHomeStart(String line) {
        return isAmazonHomeStart(parse(line));
    }
}
