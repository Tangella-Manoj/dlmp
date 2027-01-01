package com.dlmp.report.consumer;

import com.dlmp.common.event.LoanEvent;
import com.dlmp.common.event.PaymentEvent;
import com.dlmp.common.stream.DlmpStreams;
import com.dlmp.common.stream.StreamEventHandler;
import com.dlmp.report.domain.entity.LoanStatSnapshot;
import com.dlmp.report.domain.entity.ProcessedEvent;
import com.dlmp.report.repository.LoanStatSnapshotRepository;
import com.dlmp.report.repository.ProcessedEventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZoneId;
import java.util.List;

/**
 * CQRS Read-Side Materializer — builds LoanStatSnapshot from stream events.
 * Never queries operational databases — data comes exclusively from events.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ReportEventConsumer implements StreamEventHandler {

    private final LoanStatSnapshotRepository snapshotRepo;
    private final ProcessedEventRepository processedEventRepository;
    private final ObjectMapper objectMapper;

    @Override
    public String group() {
        return "report-service-group";
    }

    @Override
    public List<String> streams() {
        return List.of(DlmpStreams.LOAN_EVENTS, DlmpStreams.PAYMENT_EVENTS);
    }

    @Override
    @Transactional
    public void onEvent(String stream, String recordId, String payload) throws Exception {
        if (stream.contains("loan")) {
            materializeLoan(objectMapper.readValue(payload, LoanEvent.class));
        } else if (stream.contains("payment")) {
            materializePayment(objectMapper.readValue(payload, PaymentEvent.class));
        }
    }

    private boolean markProcessedIfNew(String eventId) {
        if (eventId == null || eventId.isBlank()) {
            return true;
        }
        if (processedEventRepository.existsById(eventId)) {
            log.debug("[REPORT] Event {} already processed — skipping", eventId);
            return false;
        }
        processedEventRepository.save(new ProcessedEvent(eventId));
        return true;
    }

    private void materializeLoan(LoanEvent e) {
        if (!markProcessedIfNew(e.getEventId())) {
            return;
        }
        LoanStatSnapshot snap = snapshotRepo.findByLoanId(e.getLoanId())
                .orElse(LoanStatSnapshot.builder()
                        .loanId(e.getLoanId())
                        .loanNumber(e.getLoanNumber())
                        .userId(e.getUserId())
                        .loanType(e.getLoanType())
                        .principalAmount(e.getPrincipalAmount())
                        .build());

        switch (e.getEventType()) {
            case "LOAN_APPLICATION_SUBMITTED" -> {
                snap.setCurrentStatus("PENDING_REVIEW");
                snap.setCreditScore(e.getCreditScore());
                snap.setRiskCategory(e.getRiskCategory());
                snap.setEmiAmount(e.getEmiAmount());
                snap.setTenureMonths(e.getTenureMonths());
                if (e.getOccurredAt() != null)
                    snap.setApplicationDate(e.getOccurredAt().atZone(ZoneId.systemDefault()).toLocalDate());
            }
            case "LOAN_APPROVED"  -> snap.setCurrentStatus("APPROVED");
            case "LOAN_REJECTED"  -> { snap.setCurrentStatus("REJECTED"); snap.setRejectionReason(e.getRejectionReason()); }
            case "LOAN_DISBURSED" -> {
                snap.setCurrentStatus("ACTIVE");
                snap.setDisbursedAmount(e.getPrincipalAmount());
                if (e.getOccurredAt() != null)
                    snap.setDisbursementDate(e.getOccurredAt().atZone(ZoneId.systemDefault()).toLocalDate());
            }
            case "LOAN_CLOSED" -> snap.setCurrentStatus("CLOSED");
        }

        snap.setLastEventType(e.getEventType());
        if (e.getOccurredAt() != null)
            snap.setLastEventAt(e.getOccurredAt().atZone(ZoneId.systemDefault()).toLocalDateTime());
        snapshotRepo.save(snap);
        log.debug("[REPORT] Materialized loanId={} event={}", e.getLoanId(), e.getEventType());
    }

    private void materializePayment(PaymentEvent e) {
        if (e.getLoanId() == null) return;
        if (!markProcessedIfNew(e.getEventId())) {
            return;
        }
        snapshotRepo.findByLoanId(e.getLoanId()).ifPresent(snap -> {
            if (e.getAmount() != null) {
                snap.setTotalPaidAmount(snap.getTotalPaidAmount() == null
                        ? e.getAmount() : snap.getTotalPaidAmount().add(e.getAmount()));
            }
            snap.setPaymentCount(snap.getPaymentCount() + 1);
            snap.setLastPaymentDate(e.getPaymentDate());
            snap.setLastPaymentAmount(e.getAmount());
            snapshotRepo.save(snap);
        });
    }
}
