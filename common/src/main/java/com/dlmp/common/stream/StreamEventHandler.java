package com.dlmp.common.stream;

import java.util.List;

/**
 * One consumer-group subscription. Implementations run on a dedicated thread
 * that blocking-reads the listed streams.
 */
public interface StreamEventHandler {

    /** Consumer group name — unique per service, shared by replicas of that service. */
    String group();

    /** Stream keys this group consumes. */
    List<String> streams();

    /**
     * Handle one record. Throw to trigger retry / dead-letter.
     * Must be idempotent: Redis Streams delivery is at-least-once.
     */
    void onEvent(String stream, String recordId, String payload) throws Exception;
}
