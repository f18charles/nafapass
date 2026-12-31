package tests

import (
	"strings"
	"testing"
	"time"

	"github.com/f18charles/nafapass/services/notifications/internal/app"
	"github.com/f18charles/nafapass/services/notifications/internal/config"
	"github.com/f18charles/nafapass/services/notifications/internal/domain"
	"github.com/f18charles/nafapass/services/notifications/internal/templates"
)

func TestTemplateRenderingEscapesUntrustedEmailFields(t *testing.T) {
	renderer := templates.NewRenderer()
	_, body, err := renderer.Render(domain.ChannelEmail, domain.TemplateEventCancelled,
		[]byte(`{"event_id":"<img src=x onerror=alert(1)>","reason":"<script>alert('x')</script>"}`))
	if err != nil {
		t.Fatalf("render: %v", err)
	}
	if strings.Contains(body, "<script>") || strings.Contains(body, "<img") {
		t.Fatalf("untrusted HTML was not escaped: %s", body)
	}
	if !strings.Contains(body, "&lt;script&gt;") || !strings.Contains(body, "&lt;img") {
		t.Fatalf("expected escaped entities: %s", body)
	}
	_, linkBody, err := renderer.Render(domain.ChannelEmail, domain.TemplateEmailVerify,
		[]byte(`{"link":"javascript:alert(1)","token":"<b>tok</b>"}`))
	if err != nil {
		t.Fatalf("render link: %v", err)
	}
	if strings.Contains(linkBody, "javascript:") || strings.Contains(linkBody, "<b>") {
		t.Fatalf("unsafe link or token rendered: %s", linkBody)
	}
}

func TestTemplatesRejectUnknownTemplateOrChannel(t *testing.T) {
	renderer := templates.NewRenderer()
	if _, _, err := renderer.Render(domain.ChannelEmail, "nope", []byte(`{}`)); err == nil {
		t.Fatalf("expected unknown template error")
	}
	if _, _, err := renderer.Render(domain.ChannelSMS, domain.TemplateEmailVerify, []byte(`{"link":"x"}`)); err == nil {
		t.Fatalf("expected channel/template mismatch error")
	}
}

func TestTemplateCatalogRendersEverySupportedTemplate(t *testing.T) {
	renderer := templates.NewRenderer()
	payloads := map[string]string{
		domain.TemplateGuestOTP:        `{"code":"123456"}`,
		domain.TemplateEmailVerify:     `{"link":"https://example.test/verify","token":"tok"}`,
		domain.TemplatePasswordReset:   `{"link":"https://example.test/reset","token":"tok"}`,
		domain.TemplateTicketsIssued:   `{"order_id":"o","event_id":"e","tickets":[{"code":"ABCDEFGHIJKL"}],"link":"https://example.test/t"}`,
		domain.TemplateEventUpdated:    `{"event_id":"e","name":"N","venue_name":"V","starts_at":"T","ends_at":"T"}`,
		domain.TemplateEventCancelled:  `{"event_id":"e","reason":"R"}`,
		domain.TemplateRefundCompleted: `{"refund_id":"r","order_id":"o","amount_cents":100,"currency_code":"KES"}`,
	}
	for _, name := range []string{
		domain.TemplateEmailVerify, domain.TemplatePasswordReset, domain.TemplateTicketsIssued,
		domain.TemplateEventUpdated, domain.TemplateEventCancelled, domain.TemplateRefundCompleted,
	} {
		if _, body, err := renderer.Render(domain.ChannelEmail, name, []byte(payloads[name])); err != nil || body == "" {
			t.Fatalf("email template %s failed: body=%q err=%v", name, body, err)
		}
	}
	for _, name := range []string{
		domain.TemplateGuestOTP, domain.TemplateTicketsIssued, domain.TemplateEventUpdated,
		domain.TemplateEventCancelled, domain.TemplateRefundCompleted,
	} {
		if _, body, err := renderer.Render(domain.ChannelSMS, name, []byte(payloads[name])); err != nil || body == "" {
			t.Fatalf("sms template %s failed: body=%q err=%v", name, body, err)
		}
	}
}

func TestRetryBackoffGrowsAndCaps(t *testing.T) {
	cases := []struct {
		attempts int
		want     time.Duration
	}{
		{1, time.Second},
		{2, 2 * time.Second},
		{3, 3 * time.Second},
		{4, 3 * time.Second},
	}
	for _, tc := range cases {
		if got := app.Backoff(tc.attempts, 1000, 3000); got != tc.want {
			t.Fatalf("attempts %d: got %s want %s", tc.attempts, got, tc.want)
		}
	}
}

func TestRecipientRedaction(t *testing.T) {
	if got := domain.RedactRecipient(domain.ChannelEmail, "alice@example.com"); got != "a***@example.com" {
		t.Fatalf("email redaction: %s", got)
	}
	if got := domain.RedactRecipient(domain.ChannelSMS, "+254712345678"); got != "***678" {
		t.Fatalf("sms redaction: %s", got)
	}
}

func TestConfigDefaultsAndValidation(t *testing.T) {
	t.Setenv("DATABASE_URL", "postgres://example")
	t.Setenv("RABBITMQ_URL", "amqp://example")
	for _, key := range []string{
		"NOTIFICATIONS_HTTP_ADDR", "RABBITMQ_EXCHANGE", "RABBITMQ_PRIORITY_QUEUE",
		"RABBITMQ_BULK_QUEUE", "RABBITMQ_DLQ_EXCHANGE", "RABBITMQ_DLQ_QUEUE",
		"RABBITMQ_DLQ_ROUTING_KEY", "NOTIFICATIONS_EMAIL_PROVIDER",
		"NOTIFICATIONS_SMS_PROVIDER", "NOTIFICATIONS_DISPATCH_POLL_MS",
		"NOTIFICATIONS_MAX_ATTEMPTS", "NOTIFICATIONS_RETRY_BASE_MS",
		"NOTIFICATIONS_RETRY_MAX_MS", "NOTIFICATIONS_BULK_RATE_PER_SECOND",
		"NOTIFICATIONS_PRIORITY_BATCH",
	} {
		t.Setenv(key, "")
	}
	cfg, err := config.FromEnv()
	if err != nil {
		t.Fatalf("default config: %v", err)
	}
	if cfg.MaxAttempts != 5 || cfg.RetryBaseMS != 1000 || cfg.RetryMaxMS != 60000 ||
		cfg.BulkRatePerSecond != 10 || cfg.PriorityBatch != 50 || cfg.DispatchPollMS != 200 {
		t.Fatalf("unexpected defaults: %+v", cfg)
	}
	if cfg.BulkBatchPerTick() != 2 {
		t.Fatalf("expected 2 bulk per 200ms at 10/s, got %d", cfg.BulkBatchPerTick())
	}
	t.Setenv("DATABASE_URL", "")
	if _, err := config.FromEnv(); err == nil {
		t.Fatalf("expected missing database url error")
	}
}
