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

	"meridian.local/provider-gateway/internal/httpapi"
	"meridian.local/provider-gateway/internal/processor"
)

func env(key, fallback string) string {
	if value := os.Getenv(key); value != "" {
		return value
	}
	return fallback
}

func main() {
	p, err := processor.Open(env("PROVIDER_STATE_FILE", ".local/provider-state.json"))
	if err != nil {
		log.Fatal(err)
	}
	handler := httpapi.New(p, env("PROVIDER_SECRET", "local-simulation-secret"),
		env("CALLBACK_URL", "http://127.0.0.1:8080/internal/v1/provider-callbacks"))
	srv := &http.Server{Addr: env("PROVIDER_BIND", "127.0.0.1:8081"), Handler: handler,
		ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 10 * time.Second, WriteTimeout: 15 * time.Second}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	go func() {
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if err := srv.Shutdown(shutdown); err != nil {
			log.Printf("shutdown: %v", err)
		}
	}()
	log.Printf("provider gateway listening on %s", srv.Addr)
	if err := srv.ListenAndServe(); !errors.Is(err, http.ErrServerClosed) {
		log.Fatal(err)
	}
}
