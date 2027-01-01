package tests

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"
	"time"

	"github.com/f18charles/nafapass/services/events/internal/adapters/broker"
	"github.com/f18charles/nafapass/services/events/internal/adapters/postgres"
	"github.com/f18charles/nafapass/services/events/internal/app"
	"github.com/f18charles/nafapass/services/events/internal/config"
	"github.com/f18charles/nafapass/services/events/internal/domain"
	httpapi "github.com/f18charles/nafapass/services/events/internal/transport/http"
	"github.com/golang-jwt/jwt/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

const (
	eventsDBURL = "postgres://events_user:events_user_pw@localhost:5432/nafapass"
	rabbitURL   = "amqp://guest:guest@localhost:5672/%2f"
	testSecret  = "events-test-secret"
	orgA        = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
	orgB        = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
	userA       = "11111111-1111-4111-8111-111111111111"
	userB       = "22222222-2222-4222-8222-222222222222"
	staffUser   = "33333333-3333-4333-8333-333333333333"
)

type fakeIdentity struct {
	mutex    sync.Mutex
	approved bool
	verified map[string]bool
	err      error
}

func (f *fakeIdentity) CheckOrganiserApproval(_ context.Context, _ string, _ string) (bool, error) {
	f.mutex.Lock()
	defer f.mutex.Unlock()
	return f.approved, f.err
}

func (f *fakeIdentity) VerifyStaff(_ context.Context, _ string, userID string, _ string) (bool, error) {
	f.mutex.Lock()
	defer f.mutex.Unlock()
	if f.err != nil {
		return false, f.err
	}
	return f.verified[userID], nil
}

type fakeBilling struct {
	mutex   sync.Mutex
	cleared bool
	err     error
}

func (f *fakeBilling) CheckDepositCleared(_ context.Context, _ string, _ string) (bool, error) {
	f.mutex.Lock()
	defer f.mutex.Unlock()
	return f.cleared, f.err
}

type fakeCapacity struct {
	mutex    sync.Mutex
	response app.CapacityResponse
	err      error
	requests []app.CapacityRequest
}

func (f *fakeCapacity) CheckCapacity(_ context.Context, request app.CapacityRequest) (app.CapacityResponse, error) {
	f.mutex.Lock()
	defer f.mutex.Unlock()
	f.requests = append(f.requests, request)
	return f.response, f.err
}

func (f *fakeCapacity) EventSales(_ context.Context, _ string, _ string) (app.EventSalesResponse, error) {
	if f.err != nil {
		return app.EventSalesResponse{}, f.err
	}
	return app.EventSalesResponse{}, nil
}

type fakeTicketing struct{}

func (f *fakeTicketing) EventCheckins(_ context.Context, _ string, _ string) (app.EventCheckinsResponse, error) {
	return app.EventCheckinsResponse{}, nil
}

type testEnv struct {
	t        *testing.T
	ctx      context.Context
	pool     *pgxpool.Pool
	repo     *postgres.Repository
	identity *fakeIdentity
	billing  *fakeBilling
	capacity *fakeCapacity
	service  *app.Service
	router   http.Handler
}

func newTestEnv(t *testing.T) *testEnv {
	t.Helper()
	ctx := context.Background()
	pool, err := postgres.Connect(ctx, eventsDBURL)
	if err != nil {
		t.Fatalf("connect postgres: %v", err)
	}
	t.Cleanup(func() { pool.Close() })
	if err := postgres.Migrate(ctx, pool); err != nil {
		t.Fatalf("migrate: %v", err)
	}
	if _, err := pool.Exec(ctx,
		"TRUNCATE event_staff, ticket_types, events, outbox, inbox RESTART IDENTITY CASCADE"); err != nil {
		t.Fatalf("truncate: %v", err)
	}
	repo := postgres.NewRepository(pool)
	identity := &fakeIdentity{approved: true, verified: map[string]bool{staffUser: true}}
	billing := &fakeBilling{cleared: true}
	capacity := &fakeCapacity{response: app.CapacityResponse{Allowed: true, Message: "capacity updated"}}
	service := &app.Service{Repo: repo, Identity: identity, Billing: billing, Capacity: capacity, Ticketing: &fakeTicketing{}}
	cfg := config.Config{
		AuthJWTHMACSecret: testSecret,
		DevOrgID:          orgA,
		DevUserID:         userA,
	}
	auth := httpapi.NewAuthVerifier(cfg)
	router := httpapi.NewRouter(httpapi.Deps{Service: service, Auth: auth})
	return &testEnv{
		t: t, ctx: ctx, pool: pool, repo: repo,
		identity: identity, billing: billing, capacity: capacity,
		service: service, router: router,
	}
}

func (e *testEnv) token(orgID, userID string) string {
	e.t.Helper()
	claims := httpapi.Claims{
		OrgID: orgID,
		RegisteredClaims: jwt.RegisteredClaims{
			Subject:   userID,
			ExpiresAt: jwt.NewNumericDate(time.Now().Add(time.Hour)),
		},
	}
	signed, err := jwt.NewWithClaims(jwt.SigningMethodHS256, claims).SignedString([]byte(testSecret))
	if err != nil {
		e.t.Fatalf("sign token: %v", err)
	}
	return signed
}

func (e *testEnv) do(method, path, token string, body any) *httptest.ResponseRecorder {
	e.t.Helper()
	var buf bytes.Buffer
	if body != nil {
		if err := json.NewEncoder(&buf).Encode(body); err != nil {
			e.t.Fatalf("encode body: %v", err)
		}
	}
	req := httptest.NewRequest(method, path, &buf)
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	req.Header.Set("X-Request-Id", "44444444-4444-4444-8444-444444444444")
	rec := httptest.NewRecorder()
	e.router.ServeHTTP(rec, req)
	return rec
}

func (e *testEnv) createDraft(token string) string {
	e.t.Helper()
	now := time.Now().UTC()
	rec := e.do(http.MethodPost, "/api/v1/events/events", token, map[string]any{
		"name":       "Test Event",
		"venue_name": "Main Hall",
		"timezone":   "Africa/Nairobi",
		"starts_at":  now.Add(24 * time.Hour).Format(time.RFC3339),
		"ends_at":    now.Add(26 * time.Hour).Format(time.RFC3339),
	})
	if rec.Code != http.StatusCreated {
		e.t.Fatalf("create draft returned %d: %s", rec.Code, rec.Body.String())
	}
	var response struct {
		ID      string `json:"id"`
		Version int64  `json:"version"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &response); err != nil {
		e.t.Fatalf("decode event: %v", err)
	}
	return response.ID
}

func (e *testEnv) addTicketType(token, eventID string, price int64) string {
	e.t.Helper()
	now := time.Now().UTC()
	rec := e.do(http.MethodPost, "/api/v1/events/events/"+eventID+"/ticket-types", token, map[string]any{
		"name":          "General",
		"price_cents":   price,
		"currency_code": "KES",
		"capacity":      50,
		"on_sale_from":  now.Add(-time.Hour).Format(time.RFC3339),
		"on_sale_to":    now.Add(48 * time.Hour).Format(time.RFC3339),
	})
	if rec.Code != http.StatusCreated {
		e.t.Fatalf("add ticket type returned %d: %s", rec.Code, rec.Body.String())
	}
	var response struct {
		ID string `json:"id"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &response); err != nil {
		e.t.Fatalf("decode ticket type: %v", err)
	}
	return response.ID
}

func (e *testEnv) publishFreeEvent(token string) (string, string) {
	e.t.Helper()
	eventID := e.createDraft(token)
	ticketTypeID := e.addTicketType(token, eventID, 0)
	rec := e.do(http.MethodPost, "/api/v1/events/events/"+eventID+"/publish", token, nil)
	if rec.Code != http.StatusOK {
		e.t.Fatalf("publish returned %d: %s", rec.Code, rec.Body.String())
	}
	return eventID, ticketTypeID
}

type outboxEntry struct {
	RoutingKey string
	Payload    map[string]any
}

func (e *testEnv) outbox() []outboxEntry {
	e.t.Helper()
	rows, err := e.pool.Query(e.ctx, "SELECT routing_key, payload::text FROM outbox ORDER BY id ASC")
	if err != nil {
		e.t.Fatalf("query outbox: %v", err)
	}
	defer rows.Close()
	var entries []outboxEntry
	for rows.Next() {
		var routingKey, payloadText string
		if err := rows.Scan(&routingKey, &payloadText); err != nil {
			e.t.Fatalf("scan outbox: %v", err)
		}
		var payload map[string]any
		if err := json.Unmarshal([]byte(payloadText), &payload); err != nil {
			e.t.Fatalf("decode outbox payload: %v", err)
		}
		entries = append(entries, outboxEntry{RoutingKey: routingKey, Payload: payload})
	}
	return entries
}

func (e *testEnv) countOutbox(routingKey string) int {
	count := 0
	for _, entry := range e.outbox() {
		if entry.RoutingKey == routingKey {
			count++
		}
	}
	return count
}

func TestPublishRulesAndPayloadContract(t *testing.T) {
	env := newTestEnv(t)
	token := env.token(orgA, userA)
	eventID := env.createDraft(token)

	rec := env.do(http.MethodPost, "/api/v1/events/events/"+eventID+"/publish", token, nil)
	if rec.Code != http.StatusConflict {
		t.Fatalf("publish without ticket types: want 409, got %d: %s", rec.Code, rec.Body.String())
	}
	ticketTypeID := env.addTicketType(token, eventID, 0)
	env.identity.approved = false
	rec = env.do(http.MethodPost, "/api/v1/events/events/"+eventID+"/publish", token, nil)
	if rec.Code != http.StatusConflict {
		t.Fatalf("publish without approval: want 409, got %d", rec.Code)
	}
	env.identity.approved = true
	rec = env.do(http.MethodPost, "/api/v1/events/events/"+eventID+"/publish", token, nil)
	if rec.Code != http.StatusOK {
		t.Fatalf("publish: want 200, got %d: %s", rec.Code, rec.Body.String())
	}
	if env.countOutbox("event.published") != 1 {
		t.Fatalf("expected one event.published outbox row")
	}
	entry := env.outbox()[0]
	if entry.Payload["event_type"] != "event.published" {
		t.Fatalf("unexpected event_type: %v", entry.Payload["event_type"])
	}
	data := entry.Payload["data"].(map[string]any)
	if data["event_id"] != eventID || data["venue_name"] != "Main Hall" {
		t.Fatalf("unexpected event data: %v", data)
	}
	ticketTypes := data["ticket_types"].([]any)
	if len(ticketTypes) != 1 || ticketTypes[0].(map[string]any)["id"] != ticketTypeID {
		t.Fatalf("unexpected ticket_types: %v", ticketTypes)
	}
	if _, ok := data["staff_user_ids"].([]any); !ok {
		t.Fatalf("staff_user_ids must be an array: %v", data["staff_user_ids"])
	}
	if data["is_free"] != true {
		t.Fatalf("expected free event: %v", data["is_free"])
	}
}

func TestPublishPaidEventRequiresDeposit(t *testing.T) {
	env := newTestEnv(t)
	token := env.token(orgA, userA)
	eventID := env.createDraft(token)
	env.addTicketType(token, eventID, 10000)
	env.billing.cleared = false
	rec := env.do(http.MethodPost, "/api/v1/events/events/"+eventID+"/publish", token, nil)
	if rec.Code != http.StatusConflict {
		t.Fatalf("publish without deposit: want 409, got %d: %s", rec.Code, rec.Body.String())
	}
	env.billing.cleared = true
	rec = env.do(http.MethodPost, "/api/v1/events/events/"+eventID+"/publish", token, nil)
	if rec.Code != http.StatusOK {
		t.Fatalf("publish with deposit: want 200, got %d: %s", rec.Code, rec.Body.String())
	}
	data := env.outbox()[0].Payload["data"].(map[string]any)
	if data["is_free"] != false {
		t.Fatalf("paid event must have is_free false")
	}
}

func TestOrganiserCannotReadOrMutateAnotherOrgsEvent(t *testing.T) {
	env := newTestEnv(t)
	tokenA := env.token(orgA, userA)
	tokenB := env.token(orgB, userB)
	eventID := env.createDraft(tokenA)

	if rec := env.do(http.MethodGet, "/api/v1/events/events/"+eventID, "", nil); rec.Code != http.StatusUnauthorized {
		t.Fatalf("anonymous draft read: want 401, got %d", rec.Code)
	}
	if rec := env.do(http.MethodGet, "/api/v1/events/events/"+eventID, tokenB, nil); rec.Code != http.StatusForbidden {
		t.Fatalf("other org draft read: want 403, got %d", rec.Code)
	}
	if rec := env.do(http.MethodPatch, "/api/v1/events/events/"+eventID, tokenB, map[string]any{
		"version": 1, "name": "Hijacked",
	}); rec.Code != http.StatusForbidden {
		t.Fatalf("other org update: want 403, got %d", rec.Code)
	}
	if rec := env.do(http.MethodPost, "/api/v1/events/events/"+eventID+"/publish", tokenB, nil); rec.Code != http.StatusForbidden {
		t.Fatalf("other org publish: want 403, got %d", rec.Code)
	}
}

func TestValidationFailures(t *testing.T) {
	env := newTestEnv(t)
	token := env.token(orgA, userA)
	now := time.Now().UTC()
	rec := env.do(http.MethodPost, "/api/v1/events/events", token, map[string]any{
		"name":      "Bad",
		"starts_at": now.Format(time.RFC3339),
		"ends_at":   now.Add(-time.Hour).Format(time.RFC3339),
	})
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("end before start: want 400, got %d", rec.Code)
	}
	eventID := env.createDraft(token)
	base := map[string]any{
		"name":          "General",
		"price_cents":   0,
		"currency_code": "KES",
		"capacity":      10,
		"on_sale_from":  now.Format(time.RFC3339),
		"on_sale_to":    now.Add(time.Hour).Format(time.RFC3339),
	}
	negativePrice := map[string]any{}
	for k, v := range base {
		negativePrice[k] = v
	}
	negativePrice["price_cents"] = -1
	if rec := env.do(http.MethodPost, "/api/v1/events/events/"+eventID+"/ticket-types", token, negativePrice); rec.Code != http.StatusBadRequest {
		t.Fatalf("negative price: want 400, got %d", rec.Code)
	}
	negativeCapacity := map[string]any{}
	for k, v := range base {
		negativeCapacity[k] = v
	}
	negativeCapacity["capacity"] = -1
	if rec := env.do(http.MethodPost, "/api/v1/events/events/"+eventID+"/ticket-types", token, negativeCapacity); rec.Code != http.StatusBadRequest {
		t.Fatalf("negative capacity: want 400, got %d", rec.Code)
	}
}

func TestCancelTwiceEmitsOnce(t *testing.T) {
	env := newTestEnv(t)
	token := env.token(orgA, userA)
	eventID, _ := env.publishFreeEvent(token)
	rec := env.do(http.MethodPost, "/api/v1/events/events/"+eventID+"/cancel", token, map[string]string{"reason": "venue closed"})
	if rec.Code != http.StatusOK {
		t.Fatalf("cancel: want 200, got %d: %s", rec.Code, rec.Body.String())
	}
	rec = env.do(http.MethodPost, "/api/v1/events/events/"+eventID+"/cancel", token, nil)
	if rec.Code != http.StatusConflict {
		t.Fatalf("second cancel: want 409, got %d", rec.Code)
	}
	if env.countOutbox("event.cancelled") != 1 {
		t.Fatalf("expected exactly one event.cancelled message")
	}
}

func TestConcurrentEditsOneWins(t *testing.T) {
	env := newTestEnv(t)
	token := env.token(orgA, userA)
	eventID := env.createDraft(token)
	results := make(chan int, 2)
	var wg sync.WaitGroup
	for _, name := range []string{"Name One", "Name Two"} {
		wg.Add(1)
		go func(name string) {
			defer wg.Done()
			rec := env.do(http.MethodPatch, "/api/v1/events/events/"+eventID, token, map[string]any{
				"version": 1, "name": name,
			})
			results <- rec.Code
		}(name)
	}
	wg.Wait()
	close(results)
	okCount, conflictCount := 0, 0
	for code := range results {
		switch code {
		case http.StatusOK:
			okCount++
		case http.StatusConflict:
			conflictCount++
		}
	}
	if okCount != 1 || conflictCount != 1 {
		t.Fatalf("expected one 200 and one 409, got ok=%d conflict=%d", okCount, conflictCount)
	}
}

func TestRemoveTicketTypeWithSalesStopsSale(t *testing.T) {
	env := newTestEnv(t)
	token := env.token(orgA, userA)
	eventID, ticketTypeID := env.publishFreeEvent(token)
	env.capacity.response = app.CapacityResponse{Allowed: true, CurrentSold: 5, Message: "capacity updated"}
	rec := env.do(http.MethodDelete, "/api/v1/events/events/"+eventID+"/ticket-types/"+ticketTypeID, token, nil)
	if rec.Code != http.StatusNoContent {
		t.Fatalf("remove ticket type: want 204, got %d: %s", rec.Code, rec.Body.String())
	}
	tt, err := env.repo.GetTicketType(env.ctx, eventID, ticketTypeID)
	if err != nil {
		t.Fatalf("ticket type should still exist: %v", err)
	}
	if tt.OnSale {
		t.Fatal("expected ticket type sale to be stopped")
	}
	entries := env.outbox()
	last := entries[len(entries)-1]
	if last.RoutingKey != "event.updated" {
		t.Fatalf("expected event.updated, got %s", last.RoutingKey)
	}
	data := last.Payload["data"].(map[string]any)
	ticketTypes := data["ticket_types"].([]any)
	if len(ticketTypes) != 1 || ticketTypes[0].(map[string]any)["on_sale"] != false {
		t.Fatalf("expected stopped ticket type in event.updated: %v", ticketTypes)
	}
}

func TestCapacityUpdateRefusesWhenBookingUnavailable(t *testing.T) {
	env := newTestEnv(t)
	token := env.token(orgA, userA)
	eventID, ticketTypeID := env.publishFreeEvent(token)
	env.capacity.err = errors.New("booking down")
	rec := env.do(http.MethodPatch, "/api/v1/events/events/"+eventID+"/ticket-types/"+ticketTypeID,
		token, map[string]any{"capacity": 20})
	if rec.Code != http.StatusServiceUnavailable {
		t.Fatalf("booking unavailable: want 503, got %d: %s", rec.Code, rec.Body.String())
	}
	tt, err := env.repo.GetTicketType(env.ctx, eventID, ticketTypeID)
	if err != nil {
		t.Fatalf("read ticket type: %v", err)
	}
	if tt.Capacity != 50 {
		t.Fatalf("capacity must be unchanged, got %d", tt.Capacity)
	}
	env.capacity.err = nil
	env.capacity.response = app.CapacityResponse{Allowed: false, CurrentSold: 40, CurrentHeld: 15, Message: "proposed capacity is below sold plus held"}
	rec = env.do(http.MethodPatch, "/api/v1/events/events/"+eventID+"/ticket-types/"+ticketTypeID,
		token, map[string]any{"capacity": 20})
	if rec.Code != http.StatusConflict {
		t.Fatalf("capacity below sold plus held: want 409, got %d", rec.Code)
	}
}

func TestStaffAssignmentVerifiedOnlyAndSyncs(t *testing.T) {
	env := newTestEnv(t)
	token := env.token(orgA, userA)
	eventID, _ := env.publishFreeEvent(token)
	env.identity.verified = map[string]bool{}
	rec := env.do(http.MethodPost, "/api/v1/events/events/"+eventID+"/staff", token, map[string]string{"user_id": staffUser})
	if rec.Code != http.StatusBadRequest {
		t.Fatalf("unverified staff: want 400, got %d: %s", rec.Code, rec.Body.String())
	}
	env.identity.verified[staffUser] = true
	rec = env.do(http.MethodPost, "/api/v1/events/events/"+eventID+"/staff", token, map[string]string{"user_id": staffUser})
	if rec.Code != http.StatusCreated {
		t.Fatalf("verified staff: want 201, got %d: %s", rec.Code, rec.Body.String())
	}
	if env.countOutbox("event.updated") != 1 {
		t.Fatalf("expected one event.updated outbox row")
	}
	entries := env.outbox()
	data := entries[len(entries)-1].Payload["data"].(map[string]any)
	staff := data["staff_user_ids"].([]any)
	if len(staff) != 1 || staff[0] != staffUser {
		t.Fatalf("unexpected staff_user_ids: %v", staff)
	}
	rec = env.do(http.MethodPost, "/api/v1/events/events/"+eventID+"/staff", token, map[string]string{"user_id": staffUser})
	if rec.Code != http.StatusCreated {
		t.Fatalf("idempotent staff assignment: want 201, got %d", rec.Code)
	}
	if env.countOutbox("event.updated") != 1 {
		t.Fatalf("repeat assignment must not emit another event.updated")
	}
}

func TestUpdatePublishedEventEmitsDateChange(t *testing.T) {
	env := newTestEnv(t)
	token := env.token(orgA, userA)
	eventID, _ := env.publishFreeEvent(token)
	event, err := env.repo.GetEvent(env.ctx, eventID)
	if err != nil {
		t.Fatalf("load event: %v", err)
	}
	newStart := event.StartsAt.Add(24 * time.Hour)
	newEnd := event.EndsAt.Add(24 * time.Hour)
	rec := env.do(http.MethodPatch, "/api/v1/events/events/"+eventID, token, map[string]any{
		"version":   event.Version,
		"starts_at": newStart.Format(time.RFC3339),
		"ends_at":   newEnd.Format(time.RFC3339),
	})
	if rec.Code != http.StatusOK {
		t.Fatalf("update published event: want 200, got %d: %s", rec.Code, rec.Body.String())
	}
	entries := env.outbox()
	last := entries[len(entries)-1]
	if last.RoutingKey != "event.updated" {
		t.Fatalf("expected event.updated, got %s", last.RoutingKey)
	}
	data := last.Payload["data"].(map[string]any)
	if data["starts_at"] != newStart.UTC().Format(time.RFC3339) {
		t.Fatalf("unexpected starts_at: %v", data["starts_at"])
	}
}

func TestCompleteDueEventsAndRefuseCancel(t *testing.T) {
	env := newTestEnv(t)
	token := env.token(orgA, userA)
	now := time.Now().UTC()
	rec := env.do(http.MethodPost, "/api/v1/events/events", token, map[string]any{
		"name":      "Past Event",
		"starts_at": now.Add(-2 * time.Hour).Format(time.RFC3339),
		"ends_at":   now.Add(-time.Hour).Format(time.RFC3339),
	})
	if rec.Code != http.StatusCreated {
		t.Fatalf("create past draft: want 201, got %d", rec.Code)
	}
	var created struct {
		ID string `json:"id"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &created); err != nil {
		t.Fatalf("decode: %v", err)
	}
	env.addTicketType(token, created.ID, 0)
	if rec := env.do(http.MethodPost, "/api/v1/events/events/"+created.ID+"/publish", token, nil); rec.Code != http.StatusOK {
		t.Fatalf("publish past event: want 200, got %d: %s", rec.Code, rec.Body.String())
	}
	completed, err := env.service.CompleteDueEvents(env.ctx, now)
	if err != nil {
		t.Fatalf("complete due events: %v", err)
	}
	if completed != 1 {
		t.Fatalf("expected one completed event, got %d", completed)
	}
	event, err := env.repo.GetEvent(env.ctx, created.ID)
	if err != nil {
		t.Fatalf("load event: %v", err)
	}
	if event.Status != domain.StatusCompleted {
		t.Fatalf("expected completed, got %s", event.Status)
	}
	if env.countOutbox("event.completed") != 1 {
		t.Fatalf("expected one event.completed message")
	}
	if rec := env.do(http.MethodPost, "/api/v1/events/events/"+created.ID+"/cancel", token, nil); rec.Code != http.StatusConflict {
		t.Fatalf("cancel completed event: want 409, got %d", rec.Code)
	}
}

func TestOutboxPublisherPublishesToRabbit(t *testing.T) {
	env := newTestEnv(t)
	token := env.token(orgA, userA)
	env.publishFreeEvent(token)

	exchange := fmt.Sprintf("events.test.exchange.%d", time.Now().UnixNano())
	conn, err := broker.Connect(rabbitURL, exchange)
	if err != nil {
		t.Fatalf("connect rabbit: %v", err)
	}
	defer conn.Close()
	channel, err := conn.Channel()
	if err != nil {
		t.Fatalf("open channel: %v", err)
	}
	defer channel.Close()
	queue, err := channel.QueueDeclare("", false, true, true, false, nil)
	if err != nil {
		t.Fatalf("declare temp queue: %v", err)
	}
	if err := channel.QueueBind(queue.Name, "event.published", exchange, false, nil); err != nil {
		t.Fatalf("bind queue: %v", err)
	}

	published, err := broker.PublishPendingOnce(env.ctx, env.pool, conn, exchange)
	if err != nil {
		t.Fatalf("publish pending: %v", err)
	}
	if published != 1 {
		t.Fatalf("expected 1 published message, got %d", published)
	}
	delivery, ok, err := channel.Get(queue.Name, true)
	if err != nil {
		t.Fatalf("get delivery: %v", err)
	}
	if !ok {
		t.Fatal("expected message on queue")
	}
	var payload map[string]any
	if err := json.Unmarshal(delivery.Body, &payload); err != nil {
		t.Fatalf("decode delivered payload: %v", err)
	}
	if payload["event_type"] != "event.published" {
		t.Fatalf("unexpected delivered event_type: %v", payload["event_type"])
	}
	var unpublished int
	if err := env.pool.QueryRow(env.ctx, "SELECT COUNT(*) FROM outbox WHERE published_at IS NULL").Scan(&unpublished); err != nil {
		t.Fatalf("count unpublished: %v", err)
	}
	if unpublished != 0 {
		t.Fatalf("expected no unpublished outbox rows, got %d", unpublished)
	}
}
