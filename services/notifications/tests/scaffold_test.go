package tests

import (
	"encoding/json"
	"net/http"
	"strings"
	"testing"
)

func TestScaffoldHealthMetricsAndDeliveryStatus(t *testing.T) {
	env := newTestEnv(t)
	for _, path := range []string{"/health/live", "/api/v1/notifications/health/live", "/health/ready", "/api/v1/notifications/health/ready"} {
		rec := env.request(http.MethodGet, path)
		if rec.Code != http.StatusOK {
			t.Fatalf("%s returned %d: %s", path, rec.Code, rec.Body.String())
		}
	}
	if got := env.request(http.MethodGet, "/metrics").Body.String(); !strings.Contains(got, "http_requests_total") {
		t.Fatalf("metrics missing http_requests_total: %s", got)
	}
	if got := env.request(http.MethodGet, "/api/v1/notifications/metrics").Body.String(); !strings.Contains(got, "http_requests_total") {
		t.Fatalf("prefixed metrics missing http_requests_total: %s", got)
	}

	deliveryID := "11111111-1111-4111-8111-111111111111"
	payload, _ := json.Marshal(map[string]any{"code": "123456"})
	tx := mustTx(t, env)
	if err := env.repo.InsertDelivery(env.ctx, tx, deliveryRow(deliveryID, env.now(), payload)); err != nil {
		t.Fatalf("insert delivery: %v", err)
	}
	if err := tx.Commit(env.ctx); err != nil {
		t.Fatalf("commit delivery: %v", err)
	}
	rec := env.request(http.MethodGet, "/api/v1/notifications/deliveries/"+deliveryID)
	if rec.Code != http.StatusOK {
		t.Fatalf("delivery status returned %d: %s", rec.Code, rec.Body.String())
	}
	var body map[string]any
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil {
		t.Fatalf("decode status: %v", err)
	}
	if body["status"] != "pending" || body["recipient_redacted"] != "a***@example.com" {
		t.Fatalf("unexpected status body: %v", body)
	}
	if strings.Contains(rec.Body.String(), "alice@example.com") || strings.Contains(rec.Body.String(), "123456") {
		t.Fatalf("status leaked recipient or payload: %s", rec.Body.String())
	}

	missing := env.request(http.MethodGet, "/api/v1/notifications/deliveries/22222222-2222-4222-8222-222222222222")
	if missing.Code != http.StatusNotFound {
		t.Fatalf("missing delivery returned %d", missing.Code)
	}
	bad := env.request(http.MethodGet, "/api/v1/notifications/deliveries/not-a-uuid")
	if bad.Code != http.StatusBadRequest {
		t.Fatalf("bad delivery id returned %d", bad.Code)
	}
}
