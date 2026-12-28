package com.finagent.backend.service;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Email domains that belong to Indian banks. Only banks can register names under bank.in. */
final class BankSenders {
    private static final Pattern ADDRESS = Pattern.compile("(?:^|<)\\s*[^\\s<>@]+@([A-Za-z0-9.-]+)\\s*>?$");
    private static final Set<String> OLDER = Set.of("sbi.co.in", "sbicard.com", "hdfcbank.net", "hdfcbank.com",
            "icicibank.com", "axisbank.com", "kotak.com");

    private BankSenders() {}

    static boolean isBank(String sender) {
        if (sender == null) return false;
        var match = ADDRESS.matcher(sender.strip());
        if (!match.find()) return false;
        String domain = match.group(1).toLowerCase(Locale.ROOT);
        return domain.endsWith(".bank.in") || OLDER.stream().anyMatch(d -> domain.equals(d) || domain.endsWith("." + d));
    }
}
