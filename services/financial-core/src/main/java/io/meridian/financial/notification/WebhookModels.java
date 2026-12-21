package io.meridian.financial.notification;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class WebhookModels {
    private WebhookModels() {}

    public enum Status { QUEUED, IN_FLIGHT, RETRYING, DELIVERED, DEAD, CANCELED }

    public record Subscription(UUID id,String merchantId,String name,String url,List<String> eventTypes,
                               boolean active,Instant createdAt,Instant disabledAt) {}
    public record CreatedSubscription(UUID id,String merchantId,String name,String url,List<String> eventTypes,
                                      boolean active,Instant createdAt,String signingSecret) {
        static CreatedSubscription from(Subscription s,String secret) {
            return new CreatedSubscription(s.id(),s.merchantId(),s.name(),s.url(),s.eventTypes(),s.active(),s.createdAt(),secret);
        }
    }
    public record Delivery(UUID id,UUID subscriptionId,UUID eventId,String eventType,Status status,
                           int attemptCount,int cycleAttempts,Instant nextAttemptAt,Integer lastStatusCode,
                           String lastError,Instant deliveredAt,Instant createdAt) {}
    public record Attempt(int attemptNumber,Instant startedAt,Instant finishedAt,String outcome,Integer statusCode,String error) {}
    public record Lease(UUID deliveryId,UUID leaseToken,UUID eventId,String eventType,String url,
                        String signingSecret,String body,int attemptNumber) {}
    public record Result(UUID leaseToken,Integer statusCode,String error) {
        public boolean successful() { return statusCode!=null && statusCode>=200 && statusCode<300; }
    }
}
