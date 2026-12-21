package io.meridian.financial.dispute;

import io.meridian.financial.merchant.MerchantAccess;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1/merchants/{merchantId}/disputes")
public class DisputeController {
    public record EvidenceRequest(String reference,String description) {}
    private final DisputeService disputes;
    public DisputeController(DisputeService disputes) { this.disputes=disputes; }

    @MerchantAccess
    @GetMapping
    public List<Dispute> list(@PathVariable String merchantId,@RequestParam(required=false) Dispute.Status status,
                              @RequestParam(defaultValue="100") int limit) { return disputes.list(merchantId,status,limit); }

    @MerchantAccess
    @GetMapping("/{id}")
    public Dispute get(@PathVariable String merchantId,@PathVariable UUID id) { return disputes.get(merchantId,id); }

    @MerchantAccess(write=true)
    @PostMapping("/{id}/evidence")
    @ResponseStatus(HttpStatus.CREATED)
    public DisputeStore.Evidence evidence(@PathVariable String merchantId,@PathVariable UUID id,@RequestBody EvidenceRequest request) {
        return disputes.addEvidence(merchantId,id,request.reference(),request.description());
    }

    @MerchantAccess
    @GetMapping("/{id}/evidence")
    public List<DisputeStore.Evidence> evidence(@PathVariable String merchantId,@PathVariable UUID id) { return disputes.evidence(merchantId,id); }

    @MerchantAccess(write=true)
    @PostMapping("/{id}/submit")
    public Dispute submit(@PathVariable String merchantId,@PathVariable UUID id) { return disputes.submit(merchantId,id); }

    @MerchantAccess(admin=true)
    @PostMapping("/{id}/accept")
    public Dispute accept(@PathVariable String merchantId,@PathVariable UUID id) {
        return disputes.resolve(merchantId,id,Dispute.Outcome.LOST,"Merchant accepted liability",true);
    }

    @MerchantAccess
    @GetMapping("/{id}/history")
    public List<DisputeStore.Event> history(@PathVariable String merchantId,@PathVariable UUID id) { return disputes.history(merchantId,id); }

    @MerchantAccess
    @GetMapping("/{id}/accounting")
    public List<DisputeStore.Accounting> accounting(@PathVariable String merchantId,@PathVariable UUID id) { return disputes.accounting(merchantId,id); }
}
