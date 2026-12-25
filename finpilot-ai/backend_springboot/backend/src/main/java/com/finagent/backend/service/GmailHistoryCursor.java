package com.finagent.backend.service;

import java.math.BigInteger;
import java.time.Instant;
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

    // Initial scope remains 90 days. In a recovery, expand only as far as
    // needed to cover a saved checkpoint or previous successful synchronization,
    // with a one-day overlap for clock skew and boundary precision.
    public static Instant recoveryAfter(Instant now, Instant priorCheckpoint,
                                        Instant lastSuccessfulSync) {
        Instant lowerBound = now.minus(90, ChronoUnit.DAYS);
        Instant previous = priorCheckpoint != null ? priorCheckpoint : lastSuccessfulSync;
        if (previous != null) {
            Instant overlap = previous.minus(1, ChronoUnit.DAYS);
            if (overlap.isBefore(lowerBound)) {
                lowerBound = overlap;
            }
        }
        return lowerBound;
    }
}
