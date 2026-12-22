package io.meridian.merchant.kyc;

import io.meridian.merchant.domain.DomainException;
import io.meridian.merchant.merchant.Merchant;
import io.meridian.merchant.merchant.MerchantStore;
import io.meridian.merchant.operator.OperatorPrincipal;
import io.meridian.merchant.outbox.OutboxStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class KycService {
    private static final Set<String> COUNTRIES = Set.of(Locale.getISOCountries());
    private final KycStore store;
    private final MerchantStore merchants;
    private final OutboxStore outbox;
    private final TransactionTemplate tx;

    public KycService(KycStore store, MerchantStore merchants, OutboxStore outbox, TransactionTemplate tx) {
        this.store = store;
        this.merchants = merchants;
        this.outbox = outbox;
        this.tx = tx;
    }

    public List<KycModels.CountryRule> listRules() {
        return store.listRules();
    }

    public KycModels.CountryRule getRule(String country) {
        String code = normalizeCountry(country);
        return store.findRule(code).orElseThrow(() -> new DomainException("kyc_rule_not_found", "KYC rule not found for " + code, 404));
    }

    public KycModels.CountryRule saveRule(String country, List<String> requiredDocuments, boolean requireTaxId,
                                          int maxDocumentAgeDays, boolean enforceOnApprove, String notes) {
        String code = normalizeCountry(country);
        if (requiredDocuments == null || requiredDocuments.isEmpty() || maxDocumentAgeDays < 1 || maxDocumentAgeDays > 3650) {
            throw new DomainException("invalid_kyc_rule", "Required document types and positive maxDocumentAgeDays required", 400);
        }
        List<String> normalized = requiredDocuments.stream()
                .filter(Objects::nonNull)
                .map(s -> s.strip().toUpperCase(Locale.ROOT))
                .filter(s -> s.matches("[A-Z0-9_]{2,60}"))
                .distinct()
                .toList();
        if (normalized.isEmpty()) {
            throw new DomainException("invalid_kyc_rule", "At least one valid document type required", 400);
        }
        return store.saveRule(code, normalized, requireTaxId, maxDocumentAgeDays, enforceOnApprove,
                notes == null ? null : notes.strip());
    }

    public KycModels.Document submitDocument(String merchantId, String documentType, String referenceNumber,
                                             String issuingCountry, String storageUri, Instant issuedAt,
                                             Instant expiresAt, OperatorPrincipal actor) {
        requireMerchant(merchantId);
        String type = documentType == null ? "" : documentType.strip().toUpperCase(Locale.ROOT);
        if (!type.matches("[A-Z0-9_]{2,60}") || referenceNumber == null || referenceNumber.isBlank()
                || referenceNumber.length() > 120 || storageUri == null || storageUri.isBlank() || storageUri.length() > 500) {
            throw new DomainException("invalid_kyc_document", "Valid documentType, referenceNumber and storageUri required", 400);
        }
        String country = normalizeCountry(issuingCountry);
        Instant issued = issuedAt == null ? Instant.now() : issuedAt;
        if (expiresAt != null && !expiresAt.isAfter(issued)) {
            throw new DomainException("invalid_kyc_document", "Document expiry must be after issuedAt", 400);
        }
        return tx.execute(t -> {
            KycModels.Document doc = store.insertDocument(merchantId, type, referenceNumber.strip(), country,
                    storageUri.strip(), issued, expiresAt);
            outbox.append(merchantId, "merchant.kyc_document_submitted", "KYC_DOCUMENT", doc.id().toString(),
                    actor.actorId(), actor.role().name(), Map.of(
                            "documentType", doc.documentType(),
                            "documentStatus", doc.status().name()));
            return doc;
        });
    }

    public List<KycModels.Document> documents(String merchantId) {
        requireMerchant(merchantId);
        return store.documents(merchantId);
    }

    public KycModels.Document review(String merchantId, UUID documentId, boolean verify, String reason, OperatorPrincipal actor) {
        if (!verify && (reason == null || reason.isBlank())) {
            throw new DomainException("invalid_reason", "Rejection reason is required", 400);
        }
        return tx.execute(t -> {
            KycModels.Document current = store.findDocument(merchantId, documentId, true)
                    .orElseThrow(() -> new DomainException("kyc_document_not_found", "KYC document not found", 404));
            if (current.status() != KycModels.DocumentStatus.SUBMITTED) {
                throw new DomainException("invalid_document_status", "Only SUBMITTED documents can be reviewed", 409);
            }
            KycModels.DocumentStatus next = verify ? KycModels.DocumentStatus.VERIFIED : KycModels.DocumentStatus.REJECTED;
            KycModels.Document updated = store.reviewDocument(documentId, next, actor.actorId(), reason == null ? null : reason.strip());
            outbox.append(merchantId, verify ? "merchant.kyc_document_verified" : "merchant.kyc_document_rejected",
                    "KYC_DOCUMENT", updated.id().toString(), actor.actorId(), actor.role().name(), Map.of(
                            "documentType", updated.documentType(),
                            "documentStatus", updated.status().name(),
                            "reason", reason == null ? "" : reason.strip()));
            return updated;
        });
    }

    public KycModels.Evaluation evaluate(String merchantId) {
        return evaluate(requireMerchant(merchantId), Instant.now());
    }

    public KycModels.Evaluation evaluate(Merchant merchant, Instant now) {
        Optional<KycModels.CountryRule> ruleOpt = store.findRule(merchant.country());
        List<String> required = ruleOpt.map(KycModels.CountryRule::requiredDocuments).orElse(List.of());
        boolean taxIdRequired = ruleOpt.map(KycModels.CountryRule::requireTaxId).orElse(false);
        boolean taxIdPresent = merchant.taxId() != null && !merchant.taxId().isBlank();
        int maxAgeDays = ruleOpt.map(KycModels.CountryRule::maxDocumentAgeDays).orElse(365);
        boolean enforced = merchant.kycEnforcementOverride() != null
                ? merchant.kycEnforcementOverride()
                : ruleOpt.map(KycModels.CountryRule::enforceOnApprove).orElse(false);

        List<KycModels.Document> docs = store.documents(merchant.merchantId());
        Instant oldestAllowed = now.minus(maxAgeDays, ChronoUnit.DAYS);

        Set<String> verified = new LinkedHashSet<>();
        Set<String> expired = new LinkedHashSet<>();
        Set<String> rejected = new LinkedHashSet<>();

        for (KycModels.Document doc : docs) {
            boolean isExpired = (doc.expiresAt() != null && !doc.expiresAt().isAfter(now))
                    || doc.issuedAt().isBefore(oldestAllowed);
            if (doc.status() == KycModels.DocumentStatus.VERIFIED) {
                if (isExpired) expired.add(doc.documentType());
                else verified.add(doc.documentType());
            } else if (doc.status() == KycModels.DocumentStatus.EXPIRED) {
                expired.add(doc.documentType());
            } else if (doc.status() == KycModels.DocumentStatus.REJECTED) {
                rejected.add(doc.documentType());
            }
        }

        List<String> missing = new ArrayList<>();
        for (String req : required) {
            if (!verified.contains(req)) missing.add(req);
        }
        expired.removeAll(verified);
        rejected.removeAll(verified);

        boolean complete = missing.isEmpty() && (!taxIdRequired || taxIdPresent);
        return new KycModels.Evaluation(merchant.merchantId(), merchant.country(), enforced, complete,
                taxIdPresent, taxIdRequired, required, List.copyOf(verified), List.copyOf(missing),
                List.copyOf(expired), List.copyOf(rejected));
    }

    public void assertCanApprove(Merchant merchant) {
        KycModels.Evaluation eval = evaluate(merchant, Instant.now());
        if (eval.enforced() && !eval.complete()) {
            StringBuilder msg = new StringBuilder("KYC requirements incomplete for " + merchant.country());
            if (!eval.missingDocuments().isEmpty()) msg.append("; missing documents: ").append(eval.missingDocuments());
            if (eval.taxIdRequired() && !eval.taxIdPresent()) msg.append("; taxId required");
            throw new DomainException("kyc_incomplete", msg.toString(), 409);
        }
    }

    private Merchant requireMerchant(String merchantId) {
        return merchants.find(merchantId, false)
                .orElseThrow(() -> new DomainException("merchant_not_found", "Merchant not found", 404));
    }

    private static String normalizeCountry(String value) {
        if (value == null) throw new DomainException("invalid_country", "ISO country code required", 400);
        String code = value.strip().toUpperCase(Locale.ROOT);
        if (!COUNTRIES.contains(code)) throw new DomainException("invalid_country", "Valid ISO country code required", 400);
        return code;
    }
}
