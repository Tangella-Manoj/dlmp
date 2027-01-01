package com.dlmp.common.stream;

import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Publishes JSON event payloads onto a Redis Stream. Used by the transactional
 * outbox relays — one XADD per event.
 */
public class RedisStreamPublisher {

    private final StringRedisTemplate redis;
    private final DlmpStreamProperties properties;

    public RedisStreamPublisher(StringRedisTemplate redis, DlmpStreamProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    public String publish(String stream, String aggregateId, String payload) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put(DlmpStreams.FIELD_PAYLOAD, payload);
        body.put(DlmpStreams.FIELD_AGGREGATE_ID, aggregateId != null ? aggregateId : "");
        RecordId id = redis.opsForStream().add(stream, body);
        if (id == null) {
            throw new IllegalStateException("XADD returned null for stream " + stream);
        }
        // Approximate trim keeps the 256 MB Upstash cap safe. One extra command
        // per published event is cheap next to idle XREADGROUP traffic.
        redis.opsForStream().trim(stream, properties.getMaxLen(), true);
        return id.getValue();
    }
}
