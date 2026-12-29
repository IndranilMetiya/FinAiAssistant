package com.finagent.backend.service;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

class SyncWindowTest {
    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");
    private static final Instant DECEMBER = Instant.parse("2026-11-30T18:30:00Z"); // midnight in India

    @Test
    void syncCoversTheCurrentMonth() {
        assertThat(GmailHistoryCursor.syncStart(NOW, null, null)).isEqualTo(DECEMBER);
        assertThat(GmailHistoryCursor.syncStart(NOW, Instant.parse("2026-12-20T00:00:00Z"), null)).isEqualTo(DECEMBER);
        assertThat(GmailHistoryCursor.syncStart(NOW, null, Instant.parse("2026-10-01T00:00:00Z"))).isEqualTo(DECEMBER);
        // Synced on the evening of the 30th: the last alerts of November are not lost.
        assertThat(GmailHistoryCursor.syncStart(NOW, Instant.parse("2026-11-30T15:00:00Z"), null))
                .isEqualTo(Instant.parse("2026-11-29T15:00:00Z"));
        assertThat(GmailHistoryCursor.isRecent(NOW, Instant.parse("2026-11-20T00:00:00Z"))).isFalse();
        assertThat(GmailHistoryCursor.isRecent(NOW, Instant.parse("2026-11-28T00:00:00Z"))).isTrue();
        assertThat(GmailHistoryCursor.isRecent(NOW, null)).isFalse();
    }

    @Test
    void monthQueryUsesIndianTime() {
        assertThat(GmailTransactionFilter.queryMonth(YearMonth.of(2026, 11)))
                .endsWith(" after:" + (Instant.parse("2026-10-31T18:30:00Z").getEpochSecond() - 1) + " before:" + DECEMBER.getEpochSecond());
    }
}
