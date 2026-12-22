package kafka

import (
	"context"
	"encoding/json"
	"fmt"
	"log"
	"strings"
	"time"

	"github.com/twmb/franz-go/pkg/kgo"
	"meridian.local/notification-service/internal/email"
)

type Envelope struct {
	EventID    string          `json:"eventId"`
	EventType  string          `json:"eventType"`
	MerchantID string          `json:"merchantId"`
	Payload    json.RawMessage `json:"payload"`
}

func HandleEvent(raw []byte, emails *email.Simulator) bool {
	var env Envelope
	if err := json.Unmarshal(raw, &env); err != nil || env.EventID == "" || env.MerchantID == "" {
		return false
	}
	switch env.EventType {
	case "payment.captured", "payment.reversed", "payment.expired", "risk.review", "settlement.batch_completed":
		_, sent := emails.Send(email.Message{
			EventID:    env.EventID,
			MerchantID: env.MerchantID,
			Recipient:  fmt.Sprintf("ops+%s@meridian.local", env.MerchantID),
			Subject:    fmt.Sprintf("[Meridian Pay] %s", env.EventType),
			Body:       string(env.Payload),
			EventType:  env.EventType,
		})
		return sent
	default:
		return false
	}
}

func StartConsumer(ctx context.Context, bootstrapServers, groupID string, topics []string, emails *email.Simulator) {
	seeds := strings.Split(bootstrapServers, ",")
	client, err := kgo.NewClient(
		kgo.SeedBrokers(seeds...),
		kgo.ConsumerGroup(groupID),
		kgo.ConsumeTopics(topics...),
		kgo.ConsumeResetOffset(kgo.NewOffset().AtStart()),
	)
	if err != nil {
		log.Printf("notification-service kafka client init failed: %v", err)
		return
	}
	go func() {
		defer client.Close()
		for {
			fetches := client.PollFetches(ctx)
			if ctx.Err() != nil {
				return
			}
			if errs := fetches.Errors(); len(errs) > 0 {
				for _, e := range errs {
					log.Printf("notification-service kafka fetch error (%s): %v", e.Topic, e.Err)
				}
				select {
				case <-time.After(time.Second):
				case <-ctx.Done():
					return
				}
				continue
			}
			fetches.EachRecord(func(r *kgo.Record) {
				HandleEvent(r.Value, emails)
			})
		}
	}()
}
