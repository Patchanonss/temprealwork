package io.meridian.merchant.kyc;

import io.meridian.merchant.operator.Operator;
import io.meridian.merchant.operator.OperatorPrincipal;
import io.meridian.merchant.operator.OpsAccess;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/ops/v1")
public class KycController {
    public record RuleRequest(List<String> requiredDocuments, boolean requireTaxId, int maxDocumentAgeDays,
                              boolean enforceOnApprove, String notes) {}
    public record SubmitDocumentRequest(String documentType, String referenceNumber, String issuingCountry,
                                        String storageUri, Instant issuedAt, Instant expiresAt) {}
    public record ReviewRequest(String reason) {}

    private final KycService kyc;

    public KycController(KycService kyc) {
        this.kyc = kyc;
    }

    @GetMapping("/kyc-rules")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_SUPPORT, Operator.Role.OPS_READ_ONLY})
    public List<KycModels.CountryRule> listRules() {
        return kyc.listRules();
    }

    @GetMapping("/kyc-rules/{country}")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_SUPPORT, Operator.Role.OPS_READ_ONLY})
    public KycModels.CountryRule getRule(@PathVariable String country) {
        return kyc.getRule(country);
    }

    @PutMapping("/kyc-rules/{country}")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK})
    public KycModels.CountryRule saveRule(@PathVariable String country, @RequestBody RuleRequest request) {
        return kyc.saveRule(country, request.requiredDocuments(), request.requireTaxId(),
                request.maxDocumentAgeDays(), request.enforceOnApprove(), request.notes());
    }

    @GetMapping("/merchants/{merchantId}/kyc/status")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_FINANCE,
            Operator.Role.OPS_SUPPORT, Operator.Role.OPS_READ_ONLY})
    public KycModels.Evaluation status(@PathVariable String merchantId) {
        return kyc.evaluate(merchantId);
    }

    @GetMapping("/merchants/{merchantId}/kyc/documents")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_FINANCE,
            Operator.Role.OPS_SUPPORT, Operator.Role.OPS_READ_ONLY})
    public List<KycModels.Document> documents(@PathVariable String merchantId) {
        return kyc.documents(merchantId);
    }

    @PostMapping("/merchants/{merchantId}/kyc/documents")
    @ResponseStatus(HttpStatus.CREATED)
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK, Operator.Role.OPS_SUPPORT})
    public KycModels.Document submit(@PathVariable String merchantId, @RequestBody SubmitDocumentRequest request,
                                     HttpServletRequest http) {
        OperatorPrincipal actor = (OperatorPrincipal) http.getAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE);
        return kyc.submitDocument(merchantId, request.documentType(), request.referenceNumber(),
                request.issuingCountry(), request.storageUri(), request.issuedAt(), request.expiresAt(), actor);
    }

    @PostMapping("/merchants/{merchantId}/kyc/documents/{documentId}/verify")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK})
    public KycModels.Document verify(@PathVariable String merchantId, @PathVariable UUID documentId,
                                     @RequestBody(required = false) ReviewRequest request, HttpServletRequest http) {
        OperatorPrincipal actor = (OperatorPrincipal) http.getAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE);
        return kyc.review(merchantId, documentId, true, request == null ? null : request.reason(), actor);
    }

    @PostMapping("/merchants/{merchantId}/kyc/documents/{documentId}/reject")
    @OpsAccess(roles = {Operator.Role.OPS_ADMIN, Operator.Role.OPS_RISK})
    public KycModels.Document reject(@PathVariable String merchantId, @PathVariable UUID documentId,
                                     @RequestBody ReviewRequest request, HttpServletRequest http) {
        OperatorPrincipal actor = (OperatorPrincipal) http.getAttribute(OperatorPrincipal.REQUEST_ATTRIBUTE);
        return kyc.review(merchantId, documentId, false, request.reason(), actor);
    }
}
