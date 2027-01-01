package com.dlmp.loan.consumer;

import com.dlmp.common.event.PaymentEvent;
import com.dlmp.common.stream.DlmpStreams;
import com.dlmp.common.stream.StreamEventHandler;
import com.dlmp.loan.service.command.LoanRepaymentService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Consumes payment events so loan state (EMI schedule, outstanding principal,
 * closure) reflects repayments. Failures are retried by the stream consumer
 * and then dead-lettered.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PaymentEventConsumer implements StreamEventHandler {

    private final LoanRepaymentService repaymentService;
    private final ObjectMapper objectMapper;

    @Override
    public String group() {
        return "loan-service-group";
    }

    @Override
    public List<String> streams() {
        return List.of(DlmpStreams.PAYMENT_EVENTS);
    }

    @Override
    public void onEvent(String stream, String recordId, String payload) throws Exception {
        PaymentEvent event = objectMapper.readValue(payload, PaymentEvent.class);
        if ("PAYMENT_COMPLETED".equals(event.getEventType())) {
            repaymentService.applyPayment(event);
        }
    }
}
