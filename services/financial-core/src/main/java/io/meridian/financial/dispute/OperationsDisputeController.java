package io.meridian.financial.dispute;

import io.meridian.financial.merchant.OpsAccess;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@OpsAccess
@RequestMapping("/ops/v1/merchants/{merchantId}/disputes")
public class OperationsDisputeController {
    public record OpenRequest(UUID paymentId,String providerReference,long amountMinor,String reason,Instant deadline) {}
    public record ResolutionRequest(Dispute.Outcome outcome,String reason) {}
    private final DisputeService disputes;
    public OperationsDisputeController(DisputeService disputes) { this.disputes=disputes; }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Dispute open(@PathVariable String merchantId,@RequestBody OpenRequest request) {
        return disputes.open(merchantId,request.paymentId(),request.providerReference(),request.amountMinor(),request.reason(),request.deadline());
    }

    @GetMapping
    public List<Dispute> list(@PathVariable String merchantId,@RequestParam(required=false) Dispute.Status status,
                              @RequestParam(defaultValue="100") int limit) { return disputes.list(merchantId,status,limit); }

    @PostMapping("/{id}/resolve")
    public Dispute resolve(@PathVariable String merchantId,@PathVariable UUID id,@RequestBody ResolutionRequest request) {
        return disputes.resolve(merchantId,id,request.outcome(),request.reason(),false);
    }
}
