package com.finagent.backend.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GmailAttachmentClientTest {
    private static GmailAttachmentClient.Mail mail(String first, String second) throws Exception {
        return GmailAttachmentClient.parse(new ObjectMapper().readTree("""
                {"id":"m","internalDate":"1000","payload":{"mimeType":"multipart/mixed","headers":[
                  {"name":"Authentication-Results","value":"%s"},{"name":"Authentication-Results","value":"%s"},
                  {"name":"From","value":"a@sbi.bank.in"},{"name":"Subject","value":"Statement"}],
                 "parts":[{"mimeType":"text/plain","filename":"","body":{"data":"SGVsbG8"}},
                  {"mimeType":"message/rfc822","filename":"","parts":[{"partId":"9","mimeType":"application/pdf","filename":"x.pdf","body":{"size":1}}]},
                  {"partId":"2","mimeType":"application/octet-stream","filename":"S.PDF","body":{"size":7,"attachmentId":"att"}}]}}
                """.formatted(first, second)));
    }

    @Test
    void readsPdfPartsAndTrustsOnlyGooglesOwnCheck() throws Exception {
        var good = mail("mx.google.com; dkim=pass; dmarc=pass (p=REJECT)", "x");
        assertThat(good.authenticated()).isTrue();
        assertThat(good.text()).contains("Hello");
        assertThat(good.pdfs()).singleElement().satisfies(p -> {
            assertThat(p.partId()).isEqualTo("2");
            assertThat(p.attachmentId()).isEqualTo("att");
            assertThat(p.data()).isNull();
        });
        assertThat(mail("mx.google.com; dmarc=fail", "mx.google.com; dmarc=pass").authenticated()).isFalse();
        assertThat(mail("evil.example; dmarc=pass", "x").authenticated()).isFalse();
    }
}
