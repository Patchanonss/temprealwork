package projection

import (
	"context"
	"log"
	"strings"
	"time"

	"github.com/twmb/franz-go/pkg/kgo"
)

func StartKafkaConsumer(ctx context.Context, bootstrapServers, groupID string, topics []string, store *Store) {
	seeds := strings.Split(bootstrapServers, ",")
	client, err := kgo.NewClient(
		kgo.SeedBrokers(seeds...),
		kgo.ConsumerGroup(groupID),
		kgo.ConsumeTopics(topics...),
		kgo.ConsumeResetOffset(kgo.NewOffset().AtStart()),
	)
	if err != nil {
		log.Printf("reporting-worker kafka client init failed: %v", err)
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
					log.Printf("reporting-worker kafka fetch error (%s): %v", e.Topic, e.Err)
				}
				select {
				case <-time.After(time.Second):
				case <-ctx.Done():
					return
				}
				continue
			}
			fetches.EachRecord(func(r *kgo.Record) {
				store.ApplyEnvelope(r.Value)
			})
		}
	}()
}
