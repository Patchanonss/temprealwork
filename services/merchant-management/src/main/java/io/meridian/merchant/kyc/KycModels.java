package io.meridian.merchant.kyc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class KycModels {
    private KycModels() {}

    public enum DocumentStatus { SUBMITTED, VERIFIED, REJECTED, EXPIRED }

    public record CountryRule(String country, List<String> requiredDocuments, boolean requireTaxId,
                              int maxDocumentAgeDays, boolean enforceOnApprove, String notes, Instant updatedAt) {}

    public record Document(UUID id, String merchantId, String documentType, String referenceNumber,
                           String issuingCountry, String storageUri, Instant issuedAt, Instant expiresAt,
                           DocumentStatus status, String reviewerId, String reviewReason,
                           Instant submittedAt, Instant reviewedAt) {}

    public record Evaluation(String merchantId, String country, boolean enforced, boolean complete,
                             boolean taxIdPresent, boolean taxIdRequired, List<String> requiredDocuments,
                             List<String> verifiedDocuments, List<String> missingDocuments,
                             List<String> expiredDocuments, List<String> rejectedDocuments) {}
}
