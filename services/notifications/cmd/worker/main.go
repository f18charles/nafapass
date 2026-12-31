package main

import (
	"context"
	"errors"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"sync"
	"syscall"
	"time"

	"github.com/f18charles/nafapass/services/notifications/internal/adapters/broker"
	"github.com/f18charles/nafapass/services/notifications/internal/adapters/email"
	"github.com/f18charles/nafapass/services/notifications/internal/adapters/postgres"
	"github.com/f18charles/nafapass/services/notifications/internal/adapters/sms"
	"github.com/f18charles/nafapass/services/notifications/internal/app"
	"github.com/f18charles/nafapass/services/notifications/internal/config"
	"github.com/f18charles/nafapass/services/notifications/internal/templates"
	httpapi "github.com/f18charles/nafapass/services/notifications/internal/transport/http"
	"github.com/prometheus/client_golang/prometheus"
	"github.com/prometheus/client_golang/prometheus/promauto"
)

func main() {
	logger := slog.New(slog.NewJSONHandler(os.Stdout, nil))
	slog.SetDefault(logger)

	cfg, err := config.FromEnv()
	if err != nil {
		logger.Error("invalid configuration", "error", err)
		os.Exit(1)
	}
	ctx := context.Background()
	pool, err := postgres.Connect(ctx, cfg.DatabaseURL)
	if err != nil {
		logger.Error("failed to connect to postgres", "error", err)
		os.Exit(1)
	}
	defer pool.Close()
	if err := postgres.Migrate(ctx, pool); err != nil {
		logger.Error("failed to run migrations", "error", err)
		os.Exit(1)
	}
	topo := broker.Topology{
		Exchange:      cfg.RabbitMQExchange,
		PriorityQueue: cfg.PriorityQueue,
		BulkQueue:     cfg.BulkQueue,
		DLQExchange:   cfg.DLQExchange,
		DLQQueue:      cfg.DLQQueue,
		DLQRoutingKey: cfg.DLQRoutingKey,
	}
	rabbit, err := broker.Connect(cfg.RabbitMQURL, topo)
	if err != nil {
		logger.Error("failed to connect to rabbitmq", "error", err)
		os.Exit(1)
	}
	defer rabbit.Close()

	promauto.NewGaugeVec(prometheus.GaugeOpts{
		Name: "outbox_backlog",
		Help: "Number of unpublished outbox messages per topic.",
	}, []string{"topic"}).WithLabelValues("message.requested").Set(0)

	service := &app.Service{
		Repo:              postgres.NewRepository(pool),
		Email:             email.NewFake(),
		SMS:               sms.NewFake(),
		Renderer:          templates.NewRenderer(),
		DLQ:               broker.DLQPublisher{Conn: rabbit, Topo: topo},
		Logger:            logger,
		MaxAttempts:       cfg.MaxAttempts,
		RetryBaseMS:       cfg.RetryBaseMS,
		RetryMaxMS:        cfg.RetryMaxMS,
		TicketLinkBaseURL: cfg.TicketLinkBaseURL,
	}
	router := httpapi.NewRouter(httpapi.Deps{
		Repo:   service.Repo,
		Logger: logger,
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
	var workers sync.WaitGroup
	workers.Add(3)
	go func() {
		defer workers.Done()
		if err := broker.Consume(workerCtx, rabbit, cfg.PriorityQueue, logger, service.HandleEnvelope); err != nil && workerCtx.Err() == nil {
			logger.Error("priority consumer stopped", "error", err)
		}
	}()
	go func() {
		defer workers.Done()
		if err := broker.Consume(workerCtx, rabbit, cfg.BulkQueue, logger, service.HandleEnvelope); err != nil && workerCtx.Err() == nil {
			logger.Error("bulk consumer stopped", "error", err)
		}
	}()
	go func() {
		defer workers.Done()
		runDispatchWorker(workerCtx, service, cfg, logger)
	}()

	server := &http.Server{
		Addr:              cfg.HTTPAddr,
		Handler:           router,
		ReadHeaderTimeout: 5 * time.Second,
	}
	shutdown := make(chan os.Signal, 1)
	signal.Notify(shutdown, syscall.SIGINT, syscall.SIGTERM)
	go func() {
		logger.Info("notifications service listening", "addr", cfg.HTTPAddr)
		if err := server.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			logger.Error("http server failed", "error", err)
			os.Exit(1)
		}
	}()
	<-shutdown
	logger.Info("notifications service shutting down")
	stopWorkers()
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	if err := server.Shutdown(shutdownCtx); err != nil {
		logger.Error("graceful shutdown failed", "error", err)
	}
	workers.Wait()
}

func runDispatchWorker(ctx context.Context, service *app.Service, cfg config.Config, logger *slog.Logger) {
	interval := time.Duration(cfg.DispatchPollMS) * time.Millisecond
	ticker := time.NewTicker(interval)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			processed, err := service.DispatchDue(ctx, time.Now().UTC(), cfg.PriorityBatch, cfg.BulkBatchPerTick())
			if err != nil {
				logger.Warn("dispatch worker failed", "error", err)
			} else if processed > 0 {
				logger.Info("dispatch cycle complete", "processed", processed)
			}
		}
	}
}
