package delivery

import (
	"context"
	"log"
	"sync"
	"time"
)

type Deliverer interface {
	Send(context.Context, Lease) Outcome
}

type Worker struct {
	Queue    Queue
	Sender   Deliverer
	Batch    int
	Interval time.Duration
}

func (w Worker) Run(ctx context.Context) {
	ticker := time.NewTicker(w.Interval)
	defer ticker.Stop()
	for {
		w.runBatch(ctx)
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
	}
}

func (w Worker) runBatch(ctx context.Context) {
	leases, err := w.Queue.Claim(ctx, w.Batch)
	if err != nil {
		if ctx.Err() == nil {
			log.Printf("claim notifications: %v", err)
		}
		return
	}
	var pending sync.WaitGroup
	for _, lease := range leases {
		pending.Add(1)
		go func(l Lease) {
			defer pending.Done()
			outcome := w.Sender.Send(ctx, l)
			// A lost acknowledgement leaves a durable lease for recovery.
			if err := w.Queue.Complete(ctx, l.DeliveryID, outcome); err != nil && ctx.Err() == nil {
				log.Printf("delivery %s acknowledgement: %v", l.DeliveryID, err)
			}
		}(lease)
	}
	pending.Wait()
}
