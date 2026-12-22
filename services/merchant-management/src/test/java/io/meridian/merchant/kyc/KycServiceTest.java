package io.meridian.merchant.kyc;

import io.meridian.merchant.domain.DomainException;
import io.meridian.merchant.merchant.Merchant;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class KycServiceTest {
    private static class FakeKycStore extends KycStore {
        private final KycModels.CountryRule rule;
        private final List<KycModels.Document> docs;

        FakeKycStore(KycModels.CountryRule rule, List<KycModels.Document> docs) {
            super(null);
            this.rule = rule;
            this.docs = docs;
        }

        @Override
        public Optional<KycModels.CountryRule> findRule(String country) {
            return Optional.ofNullable(rule).filter(r -> r.country().equals(country));
        }

        @Override
        public List<KycModels.Document> documents(String merchantId) {
            return docs;
        }
    }

    @Test
    void blocksApprovalWhenEnforcedRuleHasMissingOrExpiredDocuments() {
        Instant now = Instant.now();
        Merchant merchant = new Merchant("m-cy", "Cyprus Co", "CY", Merchant.Status.SUBMITTED,
                Merchant.RiskTier.STANDARD, "CY123", null, now, now);
        KycModels.CountryRule rule = new KycModels.CountryRule(
                "CY", List.of("CERT_INC", "DIRECTOR_ID"), true, 180, true, "EDD", now);
        List<KycModels.Document> docs = List.of(
                new KycModels.Document(UUID.randomUUID(), "m-cy", "CERT_INC", "REF-1", "CY", "s3://doc/1",
                        now.minus(30, ChronoUnit.DAYS), now.plus(300, ChronoUnit.DAYS),
                        KycModels.DocumentStatus.VERIFIED, "ops@meridian.local", "ok", now, now),
                new KycModels.Document(UUID.randomUUID(), "m-cy", "DIRECTOR_ID", "REF-2", "CY", "s3://doc/2",
                        now.minus(200, ChronoUnit.DAYS), now.minus(1, ChronoUnit.DAYS),
                        KycModels.DocumentStatus.VERIFIED, "ops@meridian.local", "old", now, now));

        KycService service = new KycService(new FakeKycStore(rule, docs), null, null, null);
        KycModels.Evaluation eval = service.evaluate(merchant, now);
        assertTrue(eval.enforced());
        assertFalse(eval.complete());
        assertEquals(List.of("CERT_INC"), eval.verifiedDocuments());
        assertEquals(List.of("DIRECTOR_ID"), eval.missingDocuments());
        assertEquals(List.of("DIRECTOR_ID"), eval.expiredDocuments());

        DomainException ex = assertThrows(DomainException.class, () -> service.assertCanApprove(merchant));
        assertEquals("kyc_incomplete", ex.code());
        assertEquals(409, ex.status());
    }
}
