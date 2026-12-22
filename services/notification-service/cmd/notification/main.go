package main

import (
	"context"
	"encoding/json"
	"errors"
	"log"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"meridian.local/notification-service/internal/delivery"
	"meridian.local/notification-service/internal/email"
	"meridian.local/notification-service/internal/kafka"
	"meridian.local/notification-service/internal/observability"
	"meridian.local/notification-service/internal/simulator"
)

func env(key, fallback string) string {
	if value := os.Getenv(key); value != "" {
		return value
	}
	return fallback
}

func main() {
	secret := env("NOTIFICATION_SECRET", "local-notification-secret")
	queue, err := delivery.NewClient(env("FINANCIAL_CORE_URL", "http://127.0.0.1:8080"), secret)
	if err != nil {
		log.Fatal(err)
	}
	sender, err := delivery.NewSender(env("WEBHOOK_ALLOWED_ORIGINS", "http://127.0.0.1:8084"))
	if err != nil {
		log.Fatal(err)
	}
	emails := email.NewSimulator(secret)

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	worker := delivery.Worker{Queue: queue, Sender: sender, Batch: 10, Interval: time.Second}
	go worker.Run(ctx)

	if env("KAFKA_ENABLED", "false") == "true" {
		kafka.StartConsumer(
			ctx,
			env("KAFKA_BOOTSTRAP_SERVERS", "127.0.0.1:9092"),
			env("KAFKA_GROUP_ID", "notification-service-events"),
			[]string{"meridian.payment.events.v1", "meridian.risk.events.v1", "meridian.settlement.events.v1"},
			emails,
		)
	}

	mux := http.NewServeMux()
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(map[string]string{"status": "UP"})
	})
	mux.HandleFunc("GET /internal/v1/circuit-breakers", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(sender.Breaker().Snapshot())
	})
	simulator.New(secret).Register(mux)
	emails.Register(mux)
	server := &http.Server{
		Addr:              env("NOTIFICATION_BIND", "127.0.0.1:8084"),
		Handler:           observability.NewRegistry("notification-service").Wrap(mux),
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       10 * time.Second,
		WriteTimeout:      10 * time.Second,
	}
	go func() {
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if err := server.Shutdown(shutdown); err != nil {
			log.Printf("shutdown: %v", err)
		}
	}()
	log.Printf("notification service listening on %s", server.Addr)
	if err := server.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
		log.Fatal(err)
	}
}
