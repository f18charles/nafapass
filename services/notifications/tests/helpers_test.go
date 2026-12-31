package tests

import (
	"bytes"
	"context"
	"database/sql"
	"encoding/json"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"
	"time"

	"github.com/f18charles/nafapass/services/notifications/internal/adapters/broker"
	"github.com/f18charles/nafapass/services/notifications/internal/adapters/email"
	"github.com/f18charles/nafapass/services/notifications/internal/adapters/postgres"
	"github.com/f18charles/nafapass/services/notifications/internal/adapters/sms"
	"github.com/f18charles/nafapass/services/notifications/internal/app"
	"github.com/f18charles/nafapass/services/notifications/internal/domain"
	"github.com/f18charles/nafapass/services/notifications/internal/templates"
	httpapi "github.com/f18charles/nafapass/services/notifications/internal/transport/http"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

const (
	notificationsDBURL = "postgres://notifications_user:notifications_user_pw@localhost:5432/nafapass"
	rabbitURL          = "amqp://guest:guest@localhost:5672/%2f"
)

type fakeDLQ struct {
	mu      sync.Mutex
	records []broker.DLQRecord
}

func (f *fakeDLQ) PublishDLQ(_ context.Context, record broker.DLQRecord) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.records = append(f.records, record)
	return nil
}

func (f *fakeDLQ) Records() []broker.DLQRecord {
	f.mu.Lock()
	defer f.mu.Unlock()
	out := make([]broker.DLQRecord, len(f.records))
	copy(out, f.records)
	return out
}

type testEnv struct {
	t       *testing.T
	ctx     context.Context
	pool    *pgxpool.Pool
	repo    *postgres.Repository
	service *app.Service
	email   *email.Fake
	sms     *sms.Fake
	dlq     *fakeDLQ
	logs    *bytes.Buffer
	router  http.Handler
	clock   time.Time
}

func newTestEnv(t *testing.T) *testEnv {
	t.Helper()
	ctx := context.Background()
	pool, err := postgres.Connect(ctx, notificationsDBURL)
	if err != nil {
		t.Fatalf("connect postgres: %v", err)
	}
	t.Cleanup(func() { pool.Close() })
	if err := postgres.Migrate(ctx, pool); err != nil {
		t.Fatalf("migrate: %v", err)
	}
	if _, err := pool.Exec(ctx,
		"TRUNCATE deliveries, recipient_links, outbox, inbox RESTART IDENTITY CASCADE"); err != nil {
		t.Fatalf("truncate: %v", err)
	}
	repo := postgres.NewRepository(pool)
	emailFake := email.NewFake()
	smsFake := sms.NewFake()
	dlq := &fakeDLQ{}
	logs := &bytes.Buffer{}
	logger := slog.New(slog.NewJSONHandler(logs, nil))
	service := &app.Service{
		Repo:              repo,
		Email:             emailFake,
		SMS:               smsFake,
		Renderer:          templates.NewRenderer(),
		DLQ:               dlq,
		Logger:            logger,
		MaxAttempts:       5,
		RetryBaseMS:       1000,
		RetryMaxMS:        60000,
		TicketLinkBaseURL: "https://tickets.test/tickets",
	}
	router := httpapi.NewRouter(httpapi.Deps{Repo: repo, Logger: logger})
	env := &testEnv{
		t: t, ctx: ctx, pool: pool, repo: repo, service: service,
		email: emailFake, sms: smsFake, dlq: dlq, logs: logs, router: router,
		clock: time.Date(2026, 12, 31, 12, 0, 0, 0, time.UTC),
	}
	service.Now = func() time.Time { return env.clock }
	return env
}

func (e *testEnv) advance(d time.Duration) {
	e.clock = e.clock.Add(d)
}

func (e *testEnv) sendEnvelope(messageID, eventType string, data any) {
	e.t.Helper()
	if messageID == "" {
		messageID = domain.NewUUID()
	}
	envelope := map[string]any{
		"message_id":        messageID,
		"event_type":        eventType,
		"version":           1,
		"occurred_at":       e.clock.Format(time.RFC3339),
		"aggregate_id":      domain.NewUUID(),
		"aggregate_version": 1,
		"data":              data,
	}
	body, err := json.Marshal(envelope)
	if err != nil {
		e.t.Fatalf("encode envelope: %v", err)
	}
	if err := e.service.HandleEnvelope(e.ctx, body); err != nil {
		e.t.Fatalf("handle envelope: %v", err)
	}
}

func (e *testEnv) deliveries() []domain.Delivery {
	e.t.Helper()
	rows, err := e.pool.Query(e.ctx, `
		SELECT id::text, message_id::text, channel, template, recipient, payload::text, status,
		       priority, attempts, bounce_reason, bounce_at, expires_at, next_attempt_at,
		       sent_at, last_error, created_at, updated_at
		FROM deliveries ORDER BY created_at, id`)
	if err != nil {
		e.t.Fatalf("query deliveries: %v", err)
	}
	defer rows.Close()
	var out []domain.Delivery
	for rows.Next() {
		var d domain.Delivery
		var payload string
		var bounceReason, lastError sql.NullString
		var bounceAt, expiresAt, nextAttemptAt, sentAt sql.NullTime
		if err := rows.Scan(&d.ID, &d.MessageID, &d.Channel, &d.Template, &d.Recipient, &payload,
			&d.Status, &d.Priority, &d.Attempts, &bounceReason, &bounceAt, &expiresAt,
			&nextAttemptAt, &sentAt, &lastError, &d.CreatedAt, &d.UpdatedAt); err != nil {
			e.t.Fatalf("scan delivery: %v", err)
		}
		d.Payload = []byte(payload)
		if bounceReason.Valid {
			s := bounceReason.String
			d.BounceReason = &s
		}
		if lastError.Valid {
			s := lastError.String
			d.LastError = &s
		}
		if bounceAt.Valid {
			t := bounceAt.Time
			d.BounceAt = &t
		}
		if expiresAt.Valid {
			t := expiresAt.Time
			d.ExpiresAt = &t
		}
		if nextAttemptAt.Valid {
			t := nextAttemptAt.Time
			d.NextAttemptAt = &t
		}
		if sentAt.Valid {
			t := sentAt.Time
			d.SentAt = &t
		}
		out = append(out, d)
	}
	if err := rows.Err(); err != nil {
		e.t.Fatalf("iterate deliveries: %v", err)
	}
	return out
}

func (e *testEnv) request(method, path string) *httptest.ResponseRecorder {
	e.t.Helper()
	req := httptest.NewRequest(method, path, nil)
	req.Header.Set("X-Request-Id", "44444444-4444-4444-8444-444444444444")
	rec := httptest.NewRecorder()
	e.router.ServeHTTP(rec, req)
	return rec
}

func (e *testEnv) now() time.Time {
	return e.clock
}

func mustTx(t *testing.T, env *testEnv) pgx.Tx {
	t.Helper()
	tx, err := env.pool.Begin(env.ctx)
	if err != nil {
		t.Fatalf("begin tx: %v", err)
	}
	t.Cleanup(func() { _ = tx.Rollback(context.Background()) })
	return tx
}

func deliveryRow(id string, now time.Time, payload []byte) domain.Delivery {
	return domain.Delivery{
		ID:            id,
		MessageID:     "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
		Channel:       domain.ChannelEmail,
		Template:      domain.TemplateEmailVerify,
		Recipient:     "alice@example.com",
		Payload:       payload,
		Status:        domain.StatusPending,
		Priority:      true,
		Attempts:      0,
		ExpiresAt:     ptrTime(now.Add(time.Hour)),
		NextAttemptAt: ptrTime(now),
		CreatedAt:     now,
		UpdatedAt:     now,
	}
}

func ptrTime(t time.Time) *time.Time {
	return &t
}
