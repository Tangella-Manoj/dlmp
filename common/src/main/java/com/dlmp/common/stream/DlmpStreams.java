package com.dlmp.common.stream;

/**
 * Redis Stream keys. Names match the former Kafka topics so outbox rows and
 * consumer semantics stay unchanged.
 */
public final class DlmpStreams {

    public static final String LOAN_EVENTS = "dlmp.loan.events";
    public static final String PAYMENT_EVENTS = "dlmp.payment.events";
    public static final String USER_EVENTS = "dlmp.user.events";

    public static final String FIELD_PAYLOAD = "payload";
    public static final String FIELD_AGGREGATE_ID = "aggregateId";

    private DlmpStreams() {}

    public static String deadLetter(String stream) {
        return stream + ".dlq";
    }
}
