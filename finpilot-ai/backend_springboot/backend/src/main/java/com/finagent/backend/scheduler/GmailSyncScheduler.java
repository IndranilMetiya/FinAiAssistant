package com.finagent.backend.scheduler;

import com.finagent.backend.service.GmailSyncService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(
        name = "finpilot.gmail.sync.scheduler-enabled",
        havingValue = "true"
)
public class GmailSyncScheduler {

    private final GmailSyncService gmailSyncService;

    @Scheduled(
            cron = "${finpilot.gmail.sync.cron:0 0 2 * * *}",
            zone = "Asia/Kolkata"
    )
    public void synchronizeGmail() {

        log.info("Scheduled Gmail synchronization started");

        var users = gmailSyncService.getEnabledUsers();

        for (Long userId : users) {

            try {

                var result =
                        gmailSyncService.syncUser(userId);

                log.info(
                        "Gmail sync: userId={}, status={}, " +
                                "scanned={}, imported={}, duplicates={}",
                        userId,
                        result.status(),
                        result.scanned(),
                        result.importedForReview(),
                        result.duplicates()
                );

            } catch (RuntimeException ex) {

                log.warn(
                        "Scheduled sync failed: userId={}, type={}",
                        userId,
                        ex.getClass().getSimpleName()
                );
            }
        }

        log.info("Scheduled Gmail synchronization finished");
    }
}