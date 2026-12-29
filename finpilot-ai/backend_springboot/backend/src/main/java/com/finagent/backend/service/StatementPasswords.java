package com.finagent.backend.service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Password patterns banks commonly use for emailed statements. Only used to open the user's own files. */
final class StatementPasswords {
    private StatementPasswords() {}

    static Set<String> candidates(String name, String phone, LocalDate born, String pan, List<String> cards) {
        Set<String> all = new LinkedHashSet<>();
        String day = format(born, "ddMMyyyy"), shortDay = format(born, "ddMMyy"), dayMonth = format(born, "ddMM");
        String last5 = phone == null ? null : phone.substring(phone.length() - 5);
        String last4 = phone == null ? null : phone.substring(phone.length() - 4);

        add(all, last5, shortDay);
        add(all, last5, day);
        add(all, dayMonth, "@", last4);
        add(all, last4, dayMonth);
        add(all, dayMonth, last4);

        for (String start : starts(name)) {
            for (String text : List.of(start.toUpperCase(Locale.ROOT), start.toLowerCase(Locale.ROOT),
                    start.charAt(0) + start.substring(1).toLowerCase(Locale.ROOT))) {
                add(all, text, dayMonth);
                add(all, text, day);
                add(all, text, shortDay);
                add(all, text, format(born, "yyyy"));
                add(all, text, last4);
                for (String card : cards) add(all, text, card);
            }
        }
        for (String pattern : List.of("ddMMyyyy", "ddMMyy", "dd-MM-yyyy", "dd/MM/yyyy", "yyyyMMdd", "ddMMMyyyy")) {
            add(all, format(born, pattern));
        }
        if (born != null) add(all, format(born, "ddMMMyyyy").toUpperCase(Locale.ROOT));
        for (String card : cards) add(all, day, card);
        add(all, phone);
        if (pan != null) {
            add(all, pan);
            add(all, pan.toLowerCase(Locale.ROOT));
            add(all, pan, shortDay);
            add(all, pan, day);
        }
        return all;
    }

    // Banks disagree on whether "first four letters" of "Raj Kumar" is RAJK or RAJ.
    private static Set<String> starts(String name) {
        Set<String> starts = new LinkedHashSet<>();
        if (name == null) return starts;
        String upper = name.strip().toUpperCase(Locale.ROOT);
        for (String text : List.of(upper.replaceAll("[^A-Z]", ""), upper.split("\\s+")[0].replaceAll("[^A-Z]", ""))) {
            if (!text.isEmpty()) starts.add(text.substring(0, Math.min(4, text.length())));
        }
        return starts;
    }

    private static String format(LocalDate date, String pattern) {
        return date == null ? null : DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH).format(date);
    }

    private static void add(Set<String> all, String... parts) {
        List<String> known = new ArrayList<>();
        for (String part : parts) {
            if (part == null) return;
            known.add(part);
        }
        all.add(String.join("", known));
    }
}
