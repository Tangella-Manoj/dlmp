package com.dlmp.payment.service;

import com.dlmp.common.stream.RedisStreamPublisher;
import com.dlmp.payment.domain.entity.PaymentOutbox;
import com.dlmp.payment.repository.PaymentOutboxRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Publishes PENDING payment_outbox rows to Redis Streams.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentOutboxRelay {

    private static final int BATCH = 50;

    private final PaymentOutboxRepository outboxRepo;
    private final RedisStreamPublisher publisher;
    private final PaymentOutboxStateUpdater stateUpdater;

    @Scheduled(fixedDelayString = "${dlmp.outbox.relay-delay-ms:10000}")
    public void relay() {
        List<PaymentOutbox> pending = outboxRepo.findPendingEvents(BATCH);
        if (pending.isEmpty()) return;
        log.debug("Payment outbox relay: {} event(s) pending", pending.size());

        for (PaymentOutbox event : pending) {
            try {
                publisher.publish(event.getKafkaTopic(), event.getAggregateId(), event.getPayload());
                stateUpdater.markPublished(event.getId());
            } catch (Exception e) {
                stateUpdater.recordFailure(event.getId(), e.getMessage());
            }
        }
    }
}
