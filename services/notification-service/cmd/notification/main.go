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
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	worker := delivery.Worker{Queue: queue, Sender: sender, Batch: 10, Interval: time.Second}
	go worker.Run(ctx)
	mux := http.NewServeMux()
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(map[string]string{"status": "UP"})
	})
	simulator.New(secret).Register(mux)
	server := &http.Server{Addr: env("NOTIFICATION_BIND", "127.0.0.1:8084"), Handler: mux,
		ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 10 * time.Second, WriteTimeout: 10 * time.Second}
	go func() {
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = server.Shutdown(shutdown)
	}()
	log.Printf("notification service listening on %s", server.Addr)
	if err := server.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
		log.Fatal(err)
	}
}
