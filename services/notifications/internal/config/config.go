package config

import (
	"fmt"
	"os"
	"strconv"
	"strings"
)

type Config struct {
	HTTPAddr          string
	DatabaseURL       string
	RabbitMQURL       string
	RabbitMQExchange  string
	PriorityQueue     string
	BulkQueue         string
	DLQExchange       string
	DLQQueue          string
	DLQRoutingKey     string
	EmailProvider     string
	SMSProvider       string
	TicketLinkBaseURL string
	DispatchPollMS    int
	MaxAttempts       int
	RetryBaseMS       int
	RetryMaxMS        int
	BulkRatePerSecond int
	PriorityBatch     int
}

func FromEnv() (Config, error) {
	cfg := Config{
		HTTPAddr:          envOr("NOTIFICATIONS_HTTP_ADDR", "0.0.0.0:8080"),
		DatabaseURL:       os.Getenv("DATABASE_URL"),
		RabbitMQURL:       os.Getenv("RABBITMQ_URL"),
		RabbitMQExchange:  envOr("RABBITMQ_EXCHANGE", ".events"),
		PriorityQueue:     envOr("RABBITMQ_PRIORITY_QUEUE", "notifications.priority"),
		BulkQueue:         envOr("RABBITMQ_BULK_QUEUE", "notifications.bulk"),
		DLQExchange:       envOr("RABBITMQ_DLQ_EXCHANGE", ".notifications"),
		DLQQueue:          envOr("RABBITMQ_DLQ_QUEUE", ".notifications.dlq"),
		DLQRoutingKey:     envOr("RABBITMQ_DLQ_ROUTING_KEY", "notifications.dlq"),
		EmailProvider:     envOr("NOTIFICATIONS_EMAIL_PROVIDER", "fake"),
		SMSProvider:       envOr("NOTIFICATIONS_SMS_PROVIDER", "fake"),
		TicketLinkBaseURL: strings.TrimSpace(os.Getenv("NOTIFICATIONS_TICKET_LINK_BASE_URL")),
	}
	var err error
	if cfg.DispatchPollMS, err = intEnv("NOTIFICATIONS_DISPATCH_POLL_MS", 200); err != nil {
		return Config{}, err
	}
	if cfg.MaxAttempts, err = intEnv("NOTIFICATIONS_MAX_ATTEMPTS", 5); err != nil {
		return Config{}, err
	}
	if cfg.RetryBaseMS, err = intEnv("NOTIFICATIONS_RETRY_BASE_MS", 1000); err != nil {
		return Config{}, err
	}
	if cfg.RetryMaxMS, err = intEnv("NOTIFICATIONS_RETRY_MAX_MS", 60000); err != nil {
		return Config{}, err
	}
	if cfg.BulkRatePerSecond, err = intEnv("NOTIFICATIONS_BULK_RATE_PER_SECOND", 10); err != nil {
		return Config{}, err
	}
	if cfg.PriorityBatch, err = intEnv("NOTIFICATIONS_PRIORITY_BATCH", 50); err != nil {
		return Config{}, err
	}
	if err := cfg.Validate(); err != nil {
		return Config{}, err
	}
	return cfg, nil
}

func (c Config) Validate() error {
	if strings.TrimSpace(c.HTTPAddr) == "" {
		return fmt.Errorf("NOTIFICATIONS_HTTP_ADDR is required")
	}
	if strings.TrimSpace(c.DatabaseURL) == "" {
		return fmt.Errorf("DATABASE_URL is required")
	}
	if strings.TrimSpace(c.RabbitMQURL) == "" {
		return fmt.Errorf("RABBITMQ_URL is required")
	}
	if strings.TrimSpace(c.RabbitMQExchange) == "" {
		return fmt.Errorf("RABBITMQ_EXCHANGE is required")
	}
	for name, value := range map[string]string{
		"RABBITMQ_PRIORITY_QUEUE":  c.PriorityQueue,
		"RABBITMQ_BULK_QUEUE":      c.BulkQueue,
		"RABBITMQ_DLQ_EXCHANGE":    c.DLQExchange,
		"RABBITMQ_DLQ_QUEUE":       c.DLQQueue,
		"RABBITMQ_DLQ_ROUTING_KEY": c.DLQRoutingKey,
	} {
		if strings.TrimSpace(value) == "" {
			return fmt.Errorf("%s is required", name)
		}
	}
	if c.EmailProvider != "fake" {
		return fmt.Errorf("NOTIFICATIONS_EMAIL_PROVIDER must be fake")
	}
	if c.SMSProvider != "fake" {
		return fmt.Errorf("NOTIFICATIONS_SMS_PROVIDER must be fake")
	}
	if c.DispatchPollMS <= 0 {
		return fmt.Errorf("NOTIFICATIONS_DISPATCH_POLL_MS must be positive")
	}
	if c.MaxAttempts <= 0 {
		return fmt.Errorf("NOTIFICATIONS_MAX_ATTEMPTS must be positive")
	}
	if c.RetryBaseMS <= 0 {
		return fmt.Errorf("NOTIFICATIONS_RETRY_BASE_MS must be positive")
	}
	if c.RetryMaxMS < c.RetryBaseMS {
		return fmt.Errorf("NOTIFICATIONS_RETRY_MAX_MS must be at least NOTIFICATIONS_RETRY_BASE_MS")
	}
	if c.BulkRatePerSecond <= 0 {
		return fmt.Errorf("NOTIFICATIONS_BULK_RATE_PER_SECOND must be positive")
	}
	if c.PriorityBatch <= 0 {
		return fmt.Errorf("NOTIFICATIONS_PRIORITY_BATCH must be positive")
	}
	return nil
}

func (c Config) BulkBatchPerTick() int {
	batch := c.BulkRatePerSecond * c.DispatchPollMS / 1000
	if batch < 1 {
		return 1
	}
	return batch
}

func envOr(name, fallback string) string {
	value := strings.TrimSpace(os.Getenv(name))
	if value == "" {
		return fallback
	}
	return value
}

func intEnv(name string, fallback int) (int, error) {
	value := strings.TrimSpace(os.Getenv(name))
	if value == "" {
		return fallback, nil
	}
	parsed, err := strconv.Atoi(value)
	if err != nil {
		return 0, fmt.Errorf("%s must be an integer", name)
	}
	return parsed, nil
}
