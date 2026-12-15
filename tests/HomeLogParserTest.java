package com.firehome.manager;

/** Parser fixtures matching the Android logcat threadtime+epoch+uid header. */
public final class HomeLogParserTest {
    private static final String VALID = "1796860099.512 1000 529 529 I ActivityManager: START u0 {act=android.intent.action.MAIN cat=[android.intent.category.HOME] flg=0x10200000 cmp=com.amazon.tv.launcher/.ui.HomeActivity_vNext (has extras)} from uid 1000";

    public static void main(String[] args) {
        HomeLogParser.Entry parsed = HomeLogParser.parse(VALID);
        check(parsed != null, "full epoch+uid+pid+tid threadtime header parses");
        check(parsed.writerUid == 1000, "writer UID extracted");
        check(parsed.pid == 529 && parsed.tid == 529, "PID and TID extracted");
        check(parsed.callerUid == 1000, "caller UID extracted from message");
        check("ActivityManager".equals(parsed.tag), "tag extracted");
        check(HomeLogParser.isAmazonHomeStart(parsed), "system Amazon HOME START accepted");
        check(HomeLogParser.isAmazonHomeStart(VALID), "string classifier accepts the same fixture");
        String padded = VALID.replace(" 1000 529 529 I", "  1000   529   529 I");
        check(HomeLogParser.isAmazonHomeStart(padded), "real logcat column padding is tolerated");
        String namedSystemUid = VALID.replace(" 1000 529 529 I", " system 529 529 I");
        check(HomeLogParser.isAmazonHomeStart(namedSystemUid), "system username maps to system UID");
        String fireStarter = VALID.replace("ActivityManager:", "ActivityTaskManager:")
                .replace("com.amazon.tv.launcher/.ui.HomeActivity_vNext", "com.amazon.firehomestarter/.HomeStarterActivity");
        check(HomeLogParser.isAmazonHomeStart(fireStarter), "FireHomeStarter HOME component is recognized");
        check(!HomeLogParser.isSettingsOnlyCaller(1000, new String[] {"com.amazon.tv.settings"}),
                "system_server UID is never classified as Settings");
        check(HomeLogParser.isSettingsOnlyCaller(10123, new String[] {"com.amazon.tv.settings"}),
                "dedicated Amazon Settings caller is filtered");
        check(HomeLogParser.isSettingsOnlyCaller(10124, new String[] {"com.android.settings"}),
                "dedicated Android Settings caller is filtered");
        check(!HomeLogParser.isSettingsOnlyCaller(10125, new String[] {"com.amazon.tv.settings", "com.amazon.tv.launcher"}),
                "shared UID with non-Settings package is not filtered");
        check(!HomeLogParser.isSettingsOnlyCaller(10126, null),
                "unknown caller UID mapping fails open");

        check(!HomeLogParser.isAmazonHomeStart(VALID.replace(" 1000 529 529 I", " 10318 529 529 I")),
                "non-system log writer rejected");
        check(!HomeLogParser.isAmazonHomeStart(VALID.replace(" 1000 529 529 I", " shell 529 529 I")),
                "non-system named log writer rejected");
        check(!HomeLogParser.isAmazonHomeStart(VALID.replace("ActivityManager:", "OtherTag:")),
                "unrelated tag rejected");
        check(!HomeLogParser.isAmazonHomeStart(VALID.replace("android.intent.category.HOME", "android.intent.category.LEANBACK_LAUNCHER")),
                "non-HOME category rejected");
        check(!HomeLogParser.isAmazonHomeStart(VALID.replace("com.amazon.tv.launcher/.ui.HomeActivity_vNext", "com.amazon.tv.launcher/.ui.SettingsActivity")),
                "non-home Amazon activity rejected");
        check(!HomeLogParser.isAmazonHomeStart(VALID.replace("from uid 1000", "from uid missing")),
                "missing caller UID rejected");
        check(HomeLogParser.parse("1796860099.512 1000 529 I ActivityManager: incomplete") == null,
                "malformed header without TID rejected");
        check(HomeLogParser.parse("not-an-epoch 1000 529 529 I ActivityManager: message") == null,
                "invalid epoch timestamp rejected");
        System.out.println("HomeLogParserTest: OK (header, UIDs, pid/tid, tag, HOME, Settings filter, component, malformed input)");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
