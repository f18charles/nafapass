package tests

import (
	"bytes"
	"context"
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
	return &testEnv{
		t: t, ctx: ctx, pool: pool, repo: repo, service: service,
		email: emailFake, sms: smsFake, dlq: dlq, logs: logs, router: router,
	}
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
	return time.Date(2026, 12, 31, 12, 0, 0, 0, time.UTC)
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
