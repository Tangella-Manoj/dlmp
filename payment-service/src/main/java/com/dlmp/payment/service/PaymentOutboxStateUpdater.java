package com.dlmp.payment.service;

import com.dlmp.payment.domain.entity.PaymentOutbox;
import com.dlmp.payment.repository.PaymentOutboxRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Isolated bean for updating payment_outbox row status after a Redis Stream publish.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentOutboxStateUpdater {

    private static final int MAX_RETRIES = 5;

    private final PaymentOutboxRepository outboxRepo;

    @Transactional
    public void markPublished(String id) {
        outboxRepo.findById(id).ifPresent(e -> {
            e.setStatus("PUBLISHED");
            outboxRepo.save(e);
            log.debug("Payment outbox event {} PUBLISHED", id);
        });
    }

    @Transactional
    public void recordFailure(String id, String error) {
        outboxRepo.findById(id).ifPresent(e -> {
            e.setRetryCount(e.getRetryCount() + 1);
            e.setLastError(error != null && error.length() > 500 ? error.substring(0, 500) : error);
            if (e.getRetryCount() >= MAX_RETRIES) {
                e.setStatus("DEAD_LETTER");
                log.error("⚠️ Payment outbox DEAD_LETTER: eventId={} type={} agg={}",
                        id, e.getEventType(), e.getAggregateId());
            }
            outboxRepo.save(e);
        });
    }
}
