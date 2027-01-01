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
	IdentityRPCURL    string
	BookingRPCURL     string
	BillingRPCURL     string
	TicketingRPCURL   string
	OutboxPollMS      int
	CompletionPollMS  int
	AuthDisabled      bool
	AuthJWKSURL       string
	AuthJWTHMACSecret string
	AuthIssuer        string
	DevOrgID          string
	DevUserID         string
}

func FromEnv() (Config, error) {
	cfg := Config{
		HTTPAddr:          envOr("EVENTS_HTTP_ADDR", "0.0.0.0:8080"),
		DatabaseURL:       os.Getenv("DATABASE_URL"),
		RabbitMQURL:       os.Getenv("RABBITMQ_URL"),
		RabbitMQExchange:  envOr("RABBITMQ_EXCHANGE", ".events"),
		IdentityRPCURL:    envOr("IDENTITY_RPC_URL", "http://localhost:8082"),
		BookingRPCURL:     envOr("BOOKING_RPC_URL", "http://localhost:8081"),
		BillingRPCURL:     envOr("BILLING_RPC_URL", "http://localhost:8083"),
		TicketingRPCURL:   envOr("TICKETING_RPC_URL", "http://localhost:8085"),
		AuthJWKSURL:       strings.TrimSpace(os.Getenv("AUTH_JWKS_URL")),
		AuthJWTHMACSecret: strings.TrimSpace(os.Getenv("AUTH_JWT_HMAC_SECRET")),
		AuthIssuer:        strings.TrimSpace(os.Getenv("AUTH_ISSUER")),
		DevOrgID:          envOr("DEV_ORG_ID", "00000000-0000-4000-8000-000000000001"),
		DevUserID:         envOr("DEV_USER_ID", "00000000-0000-4000-8000-000000000002"),
	}
	var err error
	if cfg.OutboxPollMS, err = intEnv("OUTBOX_POLL_MS", 500); err != nil {
		return Config{}, err
	}
	if cfg.CompletionPollMS, err = intEnv("COMPLETION_POLL_MS", 5000); err != nil {
		return Config{}, err
	}
	if cfg.AuthDisabled, err = boolEnv("AUTH_DISABLED", false); err != nil {
		return Config{}, err
	}
	if err := cfg.Validate(); err != nil {
		return Config{}, err
	}
	return cfg, nil
}

func (c Config) Validate() error {
	if strings.TrimSpace(c.HTTPAddr) == "" {
		return fmt.Errorf("EVENTS_HTTP_ADDR is required")
	}
	if strings.TrimSpace(c.DatabaseURL) == "" {
		return fmt.Errorf("DATABASE_URL is required")
	}
	if strings.TrimSpace(c.RabbitMQURL) == "" {
		return fmt.Errorf("RABBITMQ_URL is required")
	}
	if c.OutboxPollMS <= 0 {
		return fmt.Errorf("OUTBOX_POLL_MS must be positive")
	}
	if c.CompletionPollMS <= 0 {
		return fmt.Errorf("COMPLETION_POLL_MS must be positive")
	}
	if !c.AuthDisabled && c.AuthJWKSURL == "" && c.AuthJWTHMACSecret == "" {
		return fmt.Errorf("AUTH_JWKS_URL or AUTH_JWT_HMAC_SECRET is required unless AUTH_DISABLED=true")
	}
	return nil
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

func boolEnv(name string, fallback bool) (bool, error) {
	value := strings.ToLower(strings.TrimSpace(os.Getenv(name)))
	if value == "" {
		return fallback, nil
	}
	switch value {
	case "1", "true", "yes":
		return true, nil
	case "0", "false", "no":
		return false, nil
	default:
		return false, fmt.Errorf("%s must be a boolean", name)
	}
}
