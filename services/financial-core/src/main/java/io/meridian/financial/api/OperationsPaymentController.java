package io.meridian.financial.api;

import io.meridian.financial.application.PaymentService;
import io.meridian.financial.domain.Payment;
import io.meridian.financial.merchant.OpsAccess;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@OpsAccess
@RequestMapping("/ops/v1/merchants/{merchantId}/payments")
public class OperationsPaymentController {
    private final PaymentService payments;
    public OperationsPaymentController(PaymentService payments) { this.payments=payments; }

    @GetMapping
    public List<Payment> list(@PathVariable String merchantId,@RequestParam(required=false) Payment.Status status,
                              @RequestParam(defaultValue="100") int limit) {
        return payments.list(merchantId,status,limit);
    }
}
