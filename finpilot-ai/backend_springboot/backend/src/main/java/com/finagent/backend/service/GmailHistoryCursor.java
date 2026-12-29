package com.finagent.backend.service;

import java.math.BigInteger;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

public final class GmailHistoryCursor {
    private GmailHistoryCursor() {}

    public static String requireId(String id) {
        if (id == null || !id.matches("[1-9][0-9]{0,19}")) {
            throw new IllegalArgumentException("Invalid Gmail history ID");
        }
        return id;
    }

    public static int compare(String a, String b) {
        return new BigInteger(requireId(a)).compareTo(new BigInteger(requireId(b)));
    }

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    // Alerts from the last days of a month still arrive when the next sync is in the new month.
    private static final int GRACE_DAYS = 7;

    public static Instant monthStart(Instant now) {
        return now.atZone(IST).toLocalDate().withDayOfMonth(1).atStartOfDay(IST).toInstant();
    }

    /** True when continuing from this point would not bring in old months. */
    public static boolean isRecent(Instant now, Instant previous) {
        return previous != null && !previous.isBefore(monthStart(now).minus(GRACE_DAYS, ChronoUnit.DAYS));
    }

    /**
     * A sync covers the current month. It starts earlier only to continue from a sync a few days
     * before the month began. Anything older is fetched on request, month by month.
     */
    public static Instant syncStart(Instant now, Instant priorCheckpoint, Instant lastSuccessfulSync) {
        Instant month = monthStart(now);
        Instant previous = priorCheckpoint != null ? priorCheckpoint : lastSuccessfulSync;
        // One day of overlap covers clock differences; known emails are skipped.
        return isRecent(now, previous) && previous.isBefore(month) ? previous.minus(1, ChronoUnit.DAYS) : month;
    }
}
