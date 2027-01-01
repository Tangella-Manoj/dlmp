package com.dlmp.loan.service.outbox;

import com.dlmp.common.event.DomainEvent;
import com.dlmp.common.stream.RedisStreamPublisher;
import com.dlmp.loan.domain.entity.OutboxEvent;
import com.dlmp.loan.repository.OutboxEventRepository;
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
 * Pattern: Transactional Outbox (at-least-once)
 *   - Business TX: save entity + outbox row atomically
 *   - Relay TX: read PENDING → XADD → mark PUBLISHED
 *   - Dead letter after maxRetries failures
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OutboxRelayService {

    private final OutboxEventRepository outboxRepo;
    private final RedisStreamPublisher publisher;
    private final ObjectMapper objectMapper;
    private final OutboxStateUpdater stateUpdater;

    private static final int BATCH = 50;

    @Scheduled(fixedDelayString = "${dlmp.outbox.relay-delay-ms:10000}")
    public void relay() {
        List<OutboxEvent> pending = outboxRepo.findPendingForPublishing(BATCH);
        if (pending.isEmpty()) return;
        log.debug("Outbox relay: {} event(s) pending", pending.size());

        for (OutboxEvent event : pending) {
            try {
                publisher.publish(event.getKafkaTopic(), event.getAggregateId(), event.getPayload());
                stateUpdater.markPublished(event.getId());
            } catch (Exception e) {
                stateUpdater.recordFailure(event.getId(), e.getMessage());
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
