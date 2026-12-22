package main

import (
	"context"
	"errors"
	"log"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"meridian.local/reporting-worker/internal/httpapi"
	"meridian.local/reporting-worker/internal/projection"
	"meridian.local/reporting-worker/internal/statement"
)

func env(key, fallback string) string {
	if value := os.Getenv(key); value != "" {
		return value
	}
	return fallback
}

func main() {
	client, err := statement.NewClient(env("FINANCIAL_CORE_URL", "http://127.0.0.1:8080"), 10*time.Second)
	if err != nil {
		log.Fatal(err)
	}
	projections := projection.NewStore()
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	if env("KAFKA_ENABLED", "false") == "true" {
		projection.StartKafkaConsumer(
			ctx,
			env("KAFKA_BOOTSTRAP_SERVERS", "127.0.0.1:9092"),
			env("KAFKA_GROUP_ID", "reporting-worker-projections"),
			[]string{"meridian.payment.events.v1", "meridian.settlement.events.v1"},
			projections,
		)
	}

	server := &http.Server{
		Addr:              env("REPORTING_BIND", "127.0.0.1:8082"),
		Handler:           httpapi.NewWithOptions(client, projections),
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       10 * time.Second,
		WriteTimeout:      30 * time.Second,
		IdleTimeout:       30 * time.Second,
	}
	go func() {
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if err := server.Shutdown(shutdown); err != nil {
			log.Printf("shutdown: %v", err)
		}
	}()
	log.Printf("reporting worker listening on %s", server.Addr)
	if err := server.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
		log.Fatal(err)
	}
}
