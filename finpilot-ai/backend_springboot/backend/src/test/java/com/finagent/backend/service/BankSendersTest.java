package com.finagent.backend.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BankSendersTest {
    @Test
    void onlyBankDomainsCount() {
        for (String ok : new String[]{"alerts@axis.bank.in", "SBI <x@alerts.sbi.co.in>", "HDFC Bank <alerts@hdfcbank.net>"}) {
            assertThat(BankSenders.isBank(ok)).as(ok).isTrue();
        }
        for (String bad : new String[]{null, "", "x@gmail.com", "x@axis.bank.in.evil.com", "x@notsbi.co.in",
                "alerts@axis.bank.in <x@evil.com>", "x@bank.in"}) {
            assertThat(BankSenders.isBank(bad)).as(bad).isFalse();
        }
    }
}
