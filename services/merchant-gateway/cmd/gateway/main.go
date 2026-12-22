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

	"meridian.local/merchant-gateway/internal/gateway"
)

func env(key, fallback string) string {
	if value := os.Getenv(key); value != "" {
		return value
	}
	return fallback
}

func main() {
	handler, err := gateway.New(gateway.Config{
		CoreURL:             env("FINANCIAL_CORE_URL", "http://127.0.0.1:8080"),
		ReportingURL:        env("REPORTING_URL", "http://127.0.0.1:8082"),
		MerchantURL:         env("MERCHANT_MANAGEMENT_URL", "http://127.0.0.1:8085"),
		RiskURL:             env("RISK_ENGINE_URL", "http://127.0.0.1:8086"),
		SettlementURL:       env("SETTLEMENT_OPERATIONS_URL", "http://127.0.0.1:8087"),
		MerchantDirectory:   env("MERCHANT_PORTAL_DIR", "apps/merchant-portal/dist"),
		OperationsDirectory: env("OPERATIONS_PORTAL_DIR", "apps/operations-portal/dist"),
	})
	if err != nil {
		log.Fatal(err)
	}
	server := &http.Server{
		Addr:              env("GATEWAY_BIND", "127.0.0.1:8083"),
		Handler:           handler,
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       15 * time.Second,
		WriteTimeout:      30 * time.Second,
		IdleTimeout:       60 * time.Second,
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	go func() {
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = server.Shutdown(shutdown)
	}()
	log.Printf("merchant gateway listening on %s", server.Addr)
	if err := server.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
		log.Fatal(err)
	}
}
