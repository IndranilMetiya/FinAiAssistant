package com.finagent.backend.service;

import java.time.Instant;
import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class GmailTransactionFilter {

    private GmailTransactionFilter() {
    }

    private static final String[] SUBJECT_KEYWORDS = {

            "transaction",
            "payment",
            "debited",
            "credited",
            "debit",
            "credit",
            "spent",
            "paid",
            "received",
            "refund",
            "withdrawal",
            "withdrawn",
            "transfer",
            "transferred",
            "UPI",
            "NEFT",
            "IMPS",
            "RTGS",
            "salary",
            "purchase",
            "cashback",
            "bank alert",
            "account alert"
    };


    private static final Pattern CANDIDATE_SUBJECT =
            Pattern.compile(

                    "\\b(?:"
                            + Arrays.stream(SUBJECT_KEYWORDS)
                            .map(Pattern::quote)
                            .collect(Collectors.joining("|"))
                            + ")\\b",

                    Pattern.CASE_INSENSITIVE
            );


    private static final Pattern EXCLUDED_SUBJECT =
            Pattern.compile(

                    "\\b(?:otp|verification code|"
                            + "one.time password|failed|"
                            + "declined|unsuccessful|"
                            + "payment request|payment due|"
                            + "bill due|statement|reminder|"
                            + "advertisement|offer|invoice|"
                            + "scheduled|pending)\\b",

                    Pattern.CASE_INSENSITIVE
            );


    public static String baseQuery() {

        String subjects = Arrays.stream(SUBJECT_KEYWORDS)

                .map(keyword ->
                        keyword.contains(" ")
                                ? "subject:\"" + keyword + "\""
                                : "subject:" + keyword
                )

                .collect(Collectors.joining(" "));


        return "{" + subjects + "} -in:sent";
    }


    public static String initialQuery() {

        return baseQuery() + " newer_than:90d";
    }


    public static String querySince(Instant after) {

        return baseQuery()
                + " after:"
                + after.getEpochSecond();
    }


    public static boolean isCandidate(
            String sender,
            String subject) {

        if (
                sender == null
                        || !sender.contains("@")
                        || subject == null
                        || subject.isBlank()
        ) {

            return false;
        }


        if (EXCLUDED_SUBJECT.matcher(subject).find()) {

            return false;
        }


        return CANDIDATE_SUBJECT
                .matcher(subject)
                .find();
    }
}