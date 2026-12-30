package net.kroia.banksystem.util;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Spec A.4 / A.7 (v2.1.0) — human-readable durations from game ticks and
 * timestamps from epoch millis.
 */
public final class TimeFormat {

    private static final DateTimeFormatter TIMESTAMP_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);
    private static final DateTimeFormatter SECONDS_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
    private static final DateTimeFormatter SHORT_FORMAT =
            DateTimeFormatter.ofPattern("dd.MM. HH:mm", Locale.ROOT);
    private static final DateTimeFormatter AXIS_DAY = DateTimeFormatter.ofPattern("dd.MM.", Locale.ROOT);
    private static final DateTimeFormatter AXIS_TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);

    private TimeFormat() {}

    /**
     * Format a tick count as a compact duration, e.g. {@code "12m 43s"},
     * {@code "1d 2h"}, {@code "5s"}. Negative or zero ticks render as {@code "0s"}.
     * 20 ticks = 1 second.
     */
    public static String formatTickDuration(long ticks) {
        long totalSeconds = Math.max(0L, ticks / 20L);
        long days = totalSeconds / 86400L;
        long hours = (totalSeconds % 86400L) / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (days > 0) return days + "d" + (hours > 0 ? " " + hours + "h" : "");
        if (hours > 0) return hours + "h" + (minutes > 0 ? " " + minutes + "m" : "");
        if (minutes > 0) return minutes + "m" + (seconds > 0 ? " " + seconds + "s" : "");
        return seconds + "s";
    }

    /** Lists and labels: {@code yyyy-MM-dd HH:mm} in the local time zone. */
    public static String formatTimestamp(long epochMillis) {
        return format(TIMESTAMP_FORMAT, epochMillis);
    }

    /** Audit list and exports only: {@code yyyy-MM-dd HH:mm:ss} in the local time zone. */
    public static String formatTimestampSeconds(long epochMillis) {
        return format(SECONDS_FORMAT, epochMillis);
    }

    /** A narrow audit list: {@code dd.MM. HH:mm} in the local time zone. */
    public static String formatTimestampShort(long epochMillis) {
        return format(SHORT_FORMAT, epochMillis);
    }

    /**
     * One chart axis tick, numbers only: {@code HH:mm}, with a {@code dd.MM.} line above it when the day differs from
     * the previous tick.
     *
     * @param previousMillis the tick left of this one, {@link Long#MIN_VALUE} for the first
     * @param oneDay         the whole axis lies inside one day: the time alone
     */
    public static String[] axisLabels(long epochMillis, long previousMillis, boolean oneDay) {
        String time = format(AXIS_TIME, epochMillis);
        String day = format(AXIS_DAY, epochMillis);
        if (oneDay || previousMillis != Long.MIN_VALUE && day.equals(format(AXIS_DAY, previousMillis)))
            return new String[]{time};
        return new String[]{day, time};
    }

    /** Whether both instants fall on the same local day. */
    public static boolean sameDay(long a, long b) {
        ZoneId zone = ZoneId.systemDefault();
        return Instant.ofEpochMilli(a).atZone(zone).toLocalDate().equals(Instant.ofEpochMilli(b).atZone(zone).toLocalDate());
    }

    private static String format(DateTimeFormatter format, long epochMillis) {
        try {
            return format.format(LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault()));
        } catch (Exception e) {
            return String.valueOf(epochMillis);
        }
    }
}
