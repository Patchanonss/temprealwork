package io.meridian.financial.movement;

import io.meridian.financial.domain.JournalEntry;
import io.meridian.financial.merchant.MerchantAccess;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/merchants/{merchantId}")
public class MovementController {
    public record RefundRequest(long amountMinor,String scenario) {}
    public record BeneficiaryRequest(String name,String bankReference,String currency) {}
    public record PayoutRequest(UUID beneficiaryId,long amountMinor,String scenario) {}
    private final MovementService movements;

    public MovementController(MovementService movements) { this.movements=movements; }

    @MerchantAccess
    @GetMapping("/balances/{currency}")
    public Balance balance(@PathVariable String merchantId,@PathVariable String currency) {
        return movements.balance(merchantId,currency);
    }

    @MerchantAccess(write=true)
    @PostMapping("/payments/{id}/refunds")
    public Movement refund(@PathVariable String merchantId,@PathVariable UUID id,
                           @RequestHeader("Idempotency-Key") String key,@RequestBody RefundRequest request) {
        return movements.refund(merchantId,key,id,request.amountMinor(),request.scenario());
    }

    @MerchantAccess
    @GetMapping("/payments/{id}/refunds")
    public List<Movement> refunds(@PathVariable String merchantId,@PathVariable UUID id) {
        return movements.refunds(merchantId,id);
    }

    @MerchantAccess
    @GetMapping("/movements/{id}")
    public Movement movement(@PathVariable String merchantId,@PathVariable UUID id) {
        return movements.get(merchantId,id);
    }

    @MerchantAccess
    @GetMapping("/movements/{id}/journal")
    public List<JournalEntry> journal(@PathVariable String merchantId,@PathVariable UUID id) {
        return movements.journal(merchantId,id);
    }

    @MerchantAccess(admin=true)
    @PostMapping("/beneficiaries")
    @ResponseStatus(HttpStatus.CREATED)
    public MovementStore.Beneficiary beneficiary(@PathVariable String merchantId,
                          @RequestHeader("Idempotency-Key") String key,@RequestBody BeneficiaryRequest request) {
        return movements.addBeneficiary(merchantId,key,request.name(),request.bankReference(),request.currency());
    }

    @MerchantAccess
    @GetMapping("/beneficiaries")
    public List<MovementStore.Beneficiary> beneficiaries(@PathVariable String merchantId) {
        return movements.beneficiaries(merchantId);
    }

    @MerchantAccess(admin=true)
    @PostMapping("/payouts")
    @ResponseStatus(HttpStatus.CREATED)
    public Movement payout(@PathVariable String merchantId,@RequestHeader("Idempotency-Key") String key,
                           @RequestBody PayoutRequest request) {
        return movements.requestPayout(merchantId,key,request.beneficiaryId(),request.amountMinor(),request.scenario());
    }

    @MerchantAccess
    @GetMapping("/payouts")
    public List<Movement> payouts(@PathVariable String merchantId,@RequestParam(defaultValue="50") int limit) {
        return movements.list(merchantId,Movement.Type.PAYOUT,limit);
    }

    @MerchantAccess
    @GetMapping("/settlements")
    public List<Movement> settlements(@PathVariable String merchantId,@RequestParam(defaultValue="50") int limit) {
        return movements.list(merchantId,Movement.Type.SETTLEMENT,limit);
    }

    @MerchantAccess
    @GetMapping("/settlements/{id}/items")
    public List<MovementStore.SettlementItem> settlementItems(@PathVariable String merchantId,@PathVariable UUID id) {
        return movements.settlementItems(merchantId,id);
    }
}
