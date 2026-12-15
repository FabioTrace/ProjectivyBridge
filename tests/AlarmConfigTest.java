package com.firehome.manager;

/** Deterministic alarm constant parser tests; no Android runtime required. */
public final class AlarmConfigTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        check(AlarmConfig.minFuturity(null) == null, "null setting");
        check(AlarmConfig.minFuturity("") == null, "empty setting");
        check("5000".equals(AlarmConfig.minFuturity("min_futurity=5000,min_interval=1000")),
                "reads existing value");
        check("0".equals(AlarmConfig.minFuturity(" min_futurity = 0 , other=1 ")),
                "trims whitespace");
        check("other=1,min_futurity=0".equals(
                        AlarmConfig.withZeroMinFuturity("other=1,min_futurity=5000")),
                "preserves other constants and order");
        check("other=1,min_futurity=0".equals(AlarmConfig.withZeroMinFuturity("other=1")),
                "adds missing constant");
        check("min_futurity=0".equals(AlarmConfig.withZeroMinFuturity(null)),
                "creates setting when absent");
        check("other=1,min_futurity=0".equals(AlarmConfig.withZeroMinFuturity(
                        "other=1,min_futurity=5000,min_futurity=9000")),
                "collapses duplicate min_futurity entries safely");
        System.out.println("AlarmConfigTest passed (parse, preserve, add, duplicate)");
    }
}
