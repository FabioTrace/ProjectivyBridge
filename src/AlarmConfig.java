package com.firehome.manager;

/** Pure-Java parser for the Fire OS alarm_manager_constants string. */
final class AlarmConfig {
    private static final String MIN_FUTURITY = "min_futurity";

    private AlarmConfig() { }

    static String minFuturity(String raw) {
        if (raw == null) return null;
        String[] parts = raw.split(",", -1);
        for (String part : parts) {
            String trimmed = part.trim();
            int equals = trimmed.indexOf('=');
            if (equals <= 0) continue;
            if (MIN_FUTURITY.equals(trimmed.substring(0, equals).trim())) {
                return trimmed.substring(equals + 1).trim();
            }
        }
        return null;
    }

    /** Replaces or adds min_futurity=0 while preserving every other key/value pair. */
    static String withZeroMinFuturity(String raw) {
        StringBuilder out = new StringBuilder();
        boolean replaced = false;
        if (raw != null) {
            String[] parts = raw.split(",", -1);
            for (String part : parts) {
                String trimmed = part.trim();
                int equals = trimmed.indexOf('=');
                String key = equals > 0 ? trimmed.substring(0, equals).trim() : "";
                if (MIN_FUTURITY.equals(key)) {
                    if (!replaced) {
                        if (out.length() > 0) out.append(',');
                        out.append(MIN_FUTURITY).append("=0");
                        replaced = true;
                    }
                } else if (!trimmed.isEmpty()) {
                    if (out.length() > 0) out.append(',');
                    out.append(trimmed);
                }
            }
        }
        if (!replaced) {
            if (out.length() > 0) out.append(',');
            out.append(MIN_FUTURITY).append("=0");
        }
        return out.toString();
    }
}
