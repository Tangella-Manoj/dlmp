package com.dlmp.loan.service.outbox;

import com.dlmp.loan.repository.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Isolated bean whose sole job is updating outbox row status after a
 * Redis Stream publish. Kept separate so each status update runs in its
 * own transaction.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OutboxStateUpdater {

    private final OutboxEventRepository outboxRepo;

    @Transactional
    public void markPublished(String id) {
        outboxRepo.findById(id).ifPresent(e -> {
            e.markPublished();
            outboxRepo.save(e);
            log.debug("Outbox event {} PUBLISHED", id);
        });
    }

    @Transactional
    public void recordFailure(String id, String error) {
        outboxRepo.findById(id).ifPresent(e -> {
            e.recordFailure(error);
            outboxRepo.save(e);
            if ("DEAD_LETTER".equals(e.getStatus())) {
                log.error("⚠️ DEAD_LETTER: eventId={} type={} agg={}", id, e.getEventType(), e.getAggregateId());
            }
        });
    }
}
