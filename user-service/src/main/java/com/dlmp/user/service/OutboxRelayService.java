package com.dlmp.user.service;

import com.dlmp.common.event.DomainEvent;
import com.dlmp.common.stream.RedisStreamPublisher;
import com.dlmp.user.domain.entity.OutboxEvent;
import com.dlmp.user.repository.OutboxEventRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Outbox Relay — polls PENDING outbox events and publishes to Redis Streams.
 *
 * The business transaction only writes to MySQL; this scheduled job is the
 * sole publisher. Redis I/O never sits on the HTTP request path.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OutboxRelayService {

    private static final int BATCH = 50;

    private final OutboxEventRepository outboxRepo;
    private final RedisStreamPublisher publisher;
    private final ObjectMapper objectMapper;

    @Scheduled(fixedDelayString = "${dlmp.outbox.relay-delay-ms:10000}")
    @Transactional
    public void relay() {
        List<OutboxEvent> pending = outboxRepo.findPendingForPublishing(BATCH);
        if (pending.isEmpty()) return;
        log.debug("Outbox relay: {} event(s) pending", pending.size());

        for (OutboxEvent event : pending) {
            try {
                publisher.publish(event.getKafkaTopic(), event.getAggregateId(), event.getPayload());
                event.markPublished();
                outboxRepo.save(event);
            } catch (Exception e) {
                event.recordFailure(e.getMessage());
                outboxRepo.save(event);
                if ("DEAD_LETTER".equals(event.getStatus())) {
                    log.error("DEAD_LETTER: eventId={} type={} agg={}", event.getId(), event.getEventType(), event.getAggregateId());
                }
            }
        }
    }

    /** Creates an OutboxEvent record — call within the same business @Transactional */
    public OutboxEvent create(DomainEvent event, String topic) {
        try {
            return OutboxEvent.builder()
                    .aggregateType(event.getAggregateType())
                    .aggregateId(event.getAggregateId())
                    .eventType(event.getEventType())
                    .kafkaTopic(topic)
                    .payload(objectMapper.writeValueAsString(event))
                    .build();
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Cannot serialize event: " + event.getEventType(), e);
        }
    }
}
