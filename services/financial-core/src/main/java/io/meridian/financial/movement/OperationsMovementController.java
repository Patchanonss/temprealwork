package io.meridian.financial.movement;

import io.meridian.financial.merchant.OpsAccess;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@OpsAccess
@RequestMapping("/ops/v1/merchants/{merchantId}")
public class OperationsMovementController {
    public record SettlementRequest(String currency,List<UUID> paymentIds,long feeMinor) {}
    private final MovementService movements;

    public OperationsMovementController(MovementService movements) { this.movements=movements; }

    @PostMapping("/settlements")
    public Movement settle(@PathVariable String merchantId,@RequestHeader("Idempotency-Key") String key,
                           @RequestBody SettlementRequest request) {
        return movements.settle(merchantId,key,request.currency(),request.paymentIds(),request.feeMinor());
    }

    @PostMapping("/payouts/{id}/approve")
    public Movement approve(@PathVariable String merchantId,@PathVariable UUID id) {
        return movements.decidePayout(merchantId,id,true);
    }

    @PostMapping("/payouts/{id}/reject")
    public Movement reject(@PathVariable String merchantId,@PathVariable UUID id) {
        return movements.decidePayout(merchantId,id,false);
    }

    @PostMapping("/payouts/{id}/execute")
    public Movement execute(@PathVariable String merchantId,@PathVariable UUID id) {
        return movements.executePayout(merchantId,id);
    }
}
