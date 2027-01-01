package com.dlmp.notification.consumer;

import com.dlmp.common.event.LoanEvent;
import com.dlmp.common.event.PaymentEvent;
import com.dlmp.common.event.UserEvent;
import com.dlmp.common.stream.DlmpStreams;
import com.dlmp.common.stream.StreamEventHandler;
import com.dlmp.notification.service.EmailService;
import com.dlmp.notification.service.NotificationPersistenceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Event-driven notification consumer. Reads Redis Streams only — no coupling
 * to other services. If this process is down, events stay in the stream and
 * are consumed after restart (consumer group + pending list).
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class DlmpEventConsumer implements StreamEventHandler {

    private final EmailService emailService;
    private final NotificationPersistenceService persistenceService;
    private final ObjectMapper objectMapper;

    @Override
    public String group() {
        return "notification-service-group";
    }

    @Override
    public List<String> streams() {
        return List.of(DlmpStreams.LOAN_EVENTS, DlmpStreams.PAYMENT_EVENTS, DlmpStreams.USER_EVENTS);
    }

    @Override
    public void onEvent(String stream, String recordId, String payload) throws Exception {
        if (stream.contains("loan")) {
            handleLoan(objectMapper.readValue(payload, LoanEvent.class));
        } else if (stream.contains("payment")) {
            handlePayment(objectMapper.readValue(payload, PaymentEvent.class));
        } else if (stream.contains("user")) {
            handleUser(objectMapper.readValue(payload, UserEvent.class));
        }
    }

    private void handleUser(UserEvent event) {
        if ("USER_REGISTERED".equals(event.getEventType())) {
            boolean isNew = persistenceService.save(event.getEventId(), event.getUserId(), "Welcome to DLMP! 🎉",
                    "Your account has been created. You can now apply for loans and track repayments.", "SYSTEM");
            if (isNew) emailService.sendWelcomeEmail(event.getEmail(), event.getFirstName());
        } else if ("OTP_REQUESTED".equals(event.getEventType())) {
            if (persistenceService.markProcessedIfNew(event.getEventId())) {
                emailService.sendOtpEmail(event.getEmail(), event.getFirstName(), event.getOtpCode(), event.getOtpPurpose());
            }
        }
    }

    private void handleLoan(LoanEvent e) {
        switch (e.getEventType()) {
            case "LOAN_APPLICATION_SUBMITTED" -> {
                boolean isNew = persistenceService.save(e.getEventId(), e.getUserId(), "Application Received — " + e.getLoanNumber(),
                        "Your loan application has been received and is under review.", "LOAN");
                if (isNew) emailService.sendLoanApplicationEmail(e);
            }
            case "LOAN_APPROVED" -> {
                boolean isNew = persistenceService.save(e.getEventId(), e.getUserId(), "🎉 Loan Approved — " + e.getLoanNumber(),
                        "Your loan has been approved!", "LOAN");
                if (isNew) emailService.sendLoanApprovedEmail(e);
            }
            case "LOAN_REJECTED" -> {
                boolean isNew = persistenceService.save(e.getEventId(), e.getUserId(), "Application Update — " + e.getLoanNumber(),
                        "Your loan application could not be approved. Reason: " + e.getRejectionReason(), "LOAN");
                if (isNew) emailService.sendLoanRejectedEmail(e);
            }
            case "LOAN_DISBURSED" -> {
                boolean isNew = persistenceService.save(e.getEventId(), e.getUserId(), "💰 Loan Disbursed — " + e.getLoanNumber(),
                        "Your loan of ₹" + e.getPrincipalAmount() + " has been disbursed.", "LOAN");
                if (isNew) emailService.sendLoanDisbursedEmail(e);
            }
            case "LOAN_CLOSED" ->
                persistenceService.save(e.getEventId(), e.getUserId(), "🎉 Loan Closed — " + e.getLoanNumber(),
                        "Congratulations! Your loan is fully repaid and closed.", "LOAN");
            default -> log.debug("[NOTIF] Ignoring: {}", e.getEventType());
        }
    }

    private void handlePayment(PaymentEvent e) {
        switch (e.getEventType()) {
            case "PAYMENT_COMPLETED" -> {
                boolean isNew = persistenceService.save(e.getEventId(), e.getUserId(), "✅ Payment Received — " + e.getPaymentReference(),
                        "Payment of ₹" + e.getAmount() + " received.", "PAYMENT");
                if (isNew) emailService.sendPaymentConfirmationEmail(e);
            }
            case "PAYMENT_FAILED" ->
                persistenceService.save(e.getEventId(), e.getUserId(), "⚠️ Payment Failed",
                        "Your payment could not be processed. Please retry.", "PAYMENT");
            default -> log.debug("[NOTIF] Ignoring: {}", e.getEventType());
        }
    }
}
