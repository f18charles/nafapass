package config

import "testing"

func TestValidateRequiresDatabaseAndBroker(t *testing.T) {
	cfg := Config{HTTPAddr: "0.0.0.0:8080", AuthDisabled: true, OutboxPollMS: 500, CompletionPollMS: 5000}
	if err := cfg.Validate(); err == nil {
		t.Fatal("expected missing database error")
	}
	cfg.DatabaseURL = "postgres://example"
	if err := cfg.Validate(); err == nil {
		t.Fatal("expected missing broker error")
	}
	cfg.RabbitMQURL = "amqp://example"
	if err := cfg.Validate(); err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
}

func TestValidateRequiresAuthConfiguration(t *testing.T) {
	cfg := Config{
		HTTPAddr:         "0.0.0.0:8080",
		DatabaseURL:      "postgres://example",
		RabbitMQURL:      "amqp://example",
		OutboxPollMS:     500,
		CompletionPollMS: 5000,
	}
	if err := cfg.Validate(); err == nil {
		t.Fatal("expected auth configuration error")
	}
	cfg.AuthJWTHMACSecret = "secret"
	if err := cfg.Validate(); err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
}

func TestValidateRejectsNonPositivePolls(t *testing.T) {
	cfg := Config{
		HTTPAddr:         "0.0.0.0:8080",
		DatabaseURL:      "postgres://example",
		RabbitMQURL:      "amqp://example",
		AuthDisabled:     true,
		OutboxPollMS:     0,
		CompletionPollMS: 5000,
	}
	if err := cfg.Validate(); err == nil {
		t.Fatal("expected poll validation error")
	}
}
