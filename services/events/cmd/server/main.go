package main

import (
	"context"
	"errors"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/f18charles/nafapass/services/events/internal/adapters/broker"
	"github.com/f18charles/nafapass/services/events/internal/adapters/clients"
	"github.com/f18charles/nafapass/services/events/internal/adapters/postgres"
	"github.com/f18charles/nafapass/services/events/internal/app"
	"github.com/f18charles/nafapass/services/events/internal/config"
	httpapi "github.com/f18charles/nafapass/services/events/internal/transport/http"
	"github.com/jackc/pgx/v5/pgxpool"
	amqp "github.com/rabbitmq/amqp091-go"
)

func main() {
	logger := slog.New(slog.NewJSONHandler(os.Stdout, nil))
	slog.SetDefault(logger)

	cfg, err := config.FromEnv()
	if err != nil {
		slog.Error("invalid configuration", "error", err)
		os.Exit(1)
	}
	ctx := context.Background()
	pool, err := postgres.Connect(ctx, cfg.DatabaseURL)
	if err != nil {
		slog.Error("failed to connect to postgres", "error", err)
		os.Exit(1)
	}
	defer pool.Close()
	if err := postgres.Migrate(ctx, pool); err != nil {
		slog.Error("failed to run migrations", "error", err)
		os.Exit(1)
	}
	rabbit, err := broker.Connect(cfg.RabbitMQURL, cfg.RabbitMQExchange)
	if err != nil {
		slog.Error("failed to connect to rabbitmq", "error", err)
		os.Exit(1)
	}
	defer rabbit.Close()

	service := &app.Service{
		Repo:      postgres.NewRepository(pool),
		Identity:  clients.NewIdentity(cfg.IdentityRPCURL),
		Billing:   clients.NewBilling(cfg.BillingRPCURL),
		Capacity:  clients.NewBooking(cfg.BookingRPCURL),
		Ticketing: clients.NewTicketing(cfg.TicketingRPCURL),
	}
	auth := httpapi.NewAuthVerifier(cfg)
	router := httpapi.NewRouter(httpapi.Deps{
		Service: service,
		Auth:    auth,
		Ready: func(ctx context.Context) error {
			if err := postgres.Ping(ctx, pool); err != nil {
				return err
			}
			if !broker.Healthy(rabbit) {
				return errors.New("rabbitmq connection is closed")
			}
			return nil
		},
	})

	workerCtx, stopWorkers := context.WithCancel(context.Background())
	defer stopWorkers()
	go runOutboxWorker(workerCtx, pool, rabbit, cfg)
	go runCompletionWorker(workerCtx, service, cfg)

	server := &http.Server{
		Addr:              cfg.HTTPAddr,
		Handler:           router,
		ReadHeaderTimeout: 5 * time.Second,
	}

	shutdown := make(chan os.Signal, 1)
	signal.Notify(shutdown, syscall.SIGINT, syscall.SIGTERM)
	go func() {
		slog.Info("events service listening", "addr", cfg.HTTPAddr)
		if err := server.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			slog.Error("http server failed", "error", err)
			os.Exit(1)
		}
	}()
	<-shutdown
	slog.Info("events service shutting down")
	stopWorkers()
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if err := server.Shutdown(shutdownCtx); err != nil {
		slog.Error("graceful shutdown failed", "error", err)
	}
}

func runOutboxWorker(ctx context.Context, pool *pgxpool.Pool, rabbit *amqp.Connection, cfg config.Config) {
	interval := time.Duration(cfg.OutboxPollMS) * time.Millisecond
	ticker := time.NewTicker(interval)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			published, err := broker.PublishPendingOnce(ctx, pool, rabbit, cfg.RabbitMQExchange)
			if err != nil {
				slog.Warn("outbox publish failed", "error", err)
			} else if published > 0 {
				slog.Info("published outbox messages", "count", published)
			}
		}
	}
}

func runCompletionWorker(ctx context.Context, service *app.Service, cfg config.Config) {
	interval := time.Duration(cfg.CompletionPollMS) * time.Millisecond
	ticker := time.NewTicker(interval)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			completed, err := service.CompleteDueEvents(ctx, time.Now().UTC())
			if err != nil {
				slog.Warn("event completion worker failed", "error", err)
			} else if completed > 0 {
				slog.Info("completed events", "count", completed)
			}
		}
	}
}
