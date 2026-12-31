package tests

import (
	"encoding/json"
	"fmt"
	"net/http"
	"strings"
	"testing"
	"time"

	"github.com/f18charles/nafapass/services/notifications/internal/adapters/email"
	"github.com/f18charles/nafapass/services/notifications/internal/domain"
)

func messageRequested(recipient, channel, template string, payload map[string]any, expiresAt time.Time) map[string]any {
	return map[string]any{
		"recipient":  recipient,
		"channel":    channel,
		"template":   template,
		"payload":    payload,
		"expires_at": expiresAt.Format(time.RFC3339),
	}
}

func emailVerification(recipient string, expiresAt time.Time) map[string]any {
	return messageRequested(recipient, domain.ChannelEmail, domain.TemplateEmailVerify, map[string]any{
		"token": "tok-secret-value",
		"link":  "/api/v1/identity/email/verify?token=tok-secret-value",
	}, expiresAt)
}

func TestDuplicateMessageIsSentOnce(t *testing.T) {
	env := newTestEnv(t)
	messageID := "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
	env.sendEnvelope(messageID, "message.requested", emailVerification("alice@example.com", env.now().Add(time.Hour)))
	env.sendEnvelope(messageID, "message.requested", emailVerification("alice@example.com", env.now().Add(time.Hour)))
	if got := len(env.deliveries()); got != 1 {
		t.Fatalf("expected 1 delivery, got %d", got)
	}
	if _, err := env.service.DispatchDue(env.ctx, env.now(), 50, 10); err != nil {
		t.Fatalf("dispatch: %v", err)
	}
	env.sendEnvelope(messageID, "message.requested", emailVerification("alice@example.com", env.now().Add(time.Hour)))
	if _, err := env.service.DispatchDue(env.ctx, env.now(), 50, 10); err != nil {
		t.Fatalf("dispatch after duplicate: %v", err)
	}
	if got := len(env.email.SentMessages()); got != 1 {
		t.Fatalf("expected 1 email, got %d", got)
	}
}

func TestTemporaryFailuresRetryWithGrowingBackoff(t *testing.T) {
	env := newTestEnv(t)
	env.email.Enqueue(email.Behavior{TemporaryFailure: true})
	env.email.Enqueue(email.Behavior{TemporaryFailure: true})
	env.sendEnvelope("", "message.requested", emailVerification("alice@example.com", env.now().Add(time.Hour)))
	start := env.now()
	if _, err := env.service.DispatchDue(env.ctx, start, 50, 10); err != nil {
		t.Fatalf("dispatch 1: %v", err)
	}
	d := env.deliveries()[0]
	if d.Status != domain.StatusFailed || d.Attempts != 1 || d.NextAttemptAt == nil || !d.NextAttemptAt.Equal(start.Add(time.Second)) {
		t.Fatalf("unexpected first retry state: %+v", d)
	}
	if _, err := env.service.DispatchDue(env.ctx, start, 50, 10); err != nil {
		t.Fatalf("dispatch early: %v", err)
	}
	if got := len(env.email.SentMessages()); got != 1 {
		t.Fatalf("expected no early retry, got %d sends", got)
	}
	env.advance(time.Second)
	if _, err := env.service.DispatchDue(env.ctx, env.now(), 50, 10); err != nil {
		t.Fatalf("dispatch 2: %v", err)
	}
	d = env.deliveries()[0]
	if d.Status != domain.StatusFailed || d.Attempts != 2 || d.NextAttemptAt == nil || !d.NextAttemptAt.Equal(start.Add(3*time.Second)) {
		t.Fatalf("unexpected second retry state: %+v", d)
	}
	env.advance(2 * time.Second)
	if _, err := env.service.DispatchDue(env.ctx, env.now(), 50, 10); err != nil {
		t.Fatalf("dispatch 3: %v", err)
	}
	d = env.deliveries()[0]
	if d.Status != domain.StatusSent || d.Attempts != 3 {
		t.Fatalf("expected sent after retries: %+v", d)
	}
}

func TestPermanentFailureMovesToDLQ(t *testing.T) {
	env := newTestEnv(t)
	env.email.Enqueue(email.Behavior{PermanentFailure: true})
	env.sendEnvelope("", "message.requested", emailVerification("alice@example.com", env.now().Add(time.Hour)))
	if _, err := env.service.DispatchDue(env.ctx, env.now(), 50, 10); err != nil {
		t.Fatalf("dispatch: %v", err)
	}
	d := env.deliveries()[0]
	if d.Status != domain.StatusDLQ || d.Attempts != 1 {
		t.Fatalf("expected dlq after permanent failure: %+v", d)
	}
	records := env.dlq.Records()
	if len(records) != 1 || records[0].Reason != "fake.permanent_failure" || records[0].DeliveryID != d.ID {
		t.Fatalf("unexpected DLQ records: %+v", records)
	}
	raw, _ := json.Marshal(records[0])
	if strings.Contains(string(raw), "alice@example.com") || strings.Contains(string(raw), "tok-secret") {
		t.Fatalf("DLQ record leaked PII or payload: %s", raw)
	}
}

func TestExpiredOTPIsNeverSent(t *testing.T) {
	env := newTestEnv(t)
	expired := env.now().Add(-time.Second)
	env.sendEnvelope("", "message.requested", messageRequested(
		"+254712345678", domain.ChannelSMS, domain.TemplateGuestOTP,
		map[string]any{"code": "654321"}, expired,
	))
	deliveries := env.deliveries()
	if len(deliveries) != 1 || deliveries[0].Status != domain.StatusExpired || deliveries[0].Attempts != 0 {
		t.Fatalf("expected expired delivery, got %+v", deliveries)
	}
	if _, err := env.service.DispatchDue(env.ctx, env.now(), 50, 10); err != nil {
		t.Fatalf("dispatch: %v", err)
	}
	if got := len(env.sms.SentMessages()); got != 0 {
		t.Fatalf("expired OTP called SMS provider %d times", got)
	}
}

func TestLogsNeverContainCodesLinksOrRecipients(t *testing.T) {
	env := newTestEnv(t)
	env.sendEnvelope("", "message.requested", emailVerification("alice@example.com", env.now().Add(time.Hour)))
	env.sendEnvelope("", "message.requested", messageRequested(
		"+254712345678", domain.ChannelSMS, domain.TemplateGuestOTP,
		map[string]any{"code": "654321"}, env.now().Add(time.Hour),
	))
	if _, err := env.service.DispatchDue(env.ctx, env.now(), 50, 10); err != nil {
		t.Fatalf("dispatch: %v", err)
	}
	logs := env.logs.String()
	for _, secret := range []string{"tok-secret-value", "/api/v1/identity/email/verify", "654321", "alice@example.com", "+254712345678"} {
		if strings.Contains(logs, secret) {
			t.Fatalf("logs leaked %q: %s", secret, logs)
		}
	}
	if !strings.Contains(logs, "delivery sent") {
		t.Fatalf("expected delivery log, got: %s", logs)
	}
}

func TestGuestWithoutEmailGetsSMSFallback(t *testing.T) {
	env := newTestEnv(t)
	orderID := "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
	eventID := "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
	ticketID := "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
	env.sendEnvelope("", "tickets.issued", map[string]any{
		"order_id":  orderID,
		"event_id":  eventID,
		"recipient": map[string]any{"phone": "+254712345678"},
		"tickets": []map[string]any{{
			"ticket_id":      ticketID,
			"code":           "ABCDEFGHIJKL",
			"ticket_type_id": "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee",
			"seat_no":        1,
		}},
	})
	if _, err := env.service.DispatchDue(env.ctx, env.now(), 50, 10); err != nil {
		t.Fatalf("dispatch: %v", err)
	}
	if got := len(env.email.SentMessages()); got != 0 {
		t.Fatalf("expected no email, got %d", got)
	}
	sent := env.sms.SentMessages()
	if len(sent) != 1 {
		t.Fatalf("expected 1 SMS, got %d", len(sent))
	}
	if sent[0].To != "+254712345678" || !strings.Contains(sent[0].Text, "ABCDEFGHIJKL") || !strings.Contains(sent[0].Text, ticketID) {
		t.Fatalf("unexpected SMS fallback: %+v", sent[0])
	}
}

func TestEmailBounceIsRecordedAndShownRedacted(t *testing.T) {
	env := newTestEnv(t)
	env.email.Enqueue(email.Behavior{Bounce: true, BounceReason: "mailbox_full"})
	env.sendEnvelope("", "message.requested", emailVerification("alice@example.com", env.now().Add(time.Hour)))
	if _, err := env.service.DispatchDue(env.ctx, env.now(), 50, 10); err != nil {
		t.Fatalf("dispatch: %v", err)
	}
	d := env.deliveries()[0]
	if d.Status != domain.StatusBounced || d.BounceReason == nil || *d.BounceReason != "mailbox_full" || d.BounceAt == nil {
		t.Fatalf("expected bounce recorded: %+v", d)
	}
	if _, err := env.service.DispatchDue(env.ctx, env.now().Add(time.Hour), 50, 10); err != nil {
		t.Fatalf("dispatch after bounce: %v", err)
	}
	if got := len(env.email.SentMessages()); got != 1 {
		t.Fatalf("bounced email was retried: %d sends", got)
	}
	rec := env.request(http.MethodGet, "/api/v1/notifications/deliveries/"+d.ID)
	if rec.Code != http.StatusOK {
		t.Fatalf("status returned %d: %s", rec.Code, rec.Body.String())
	}
	var body map[string]any
	_ = json.Unmarshal(rec.Body.Bytes(), &body)
	if body["status"] != "bounced" || body["bounced"] != true || body["bounce_reason"] != "mailbox_full" || body["recipient_redacted"] != "a***@example.com" {
		t.Fatalf("unexpected status: %v", body)
	}
}

func TestPriorityOTPUnblockedByThrottledCancellationStorm(t *testing.T) {
	env := newTestEnv(t)
	now := env.now()
	tx := mustTx(t, env)
	for i := 0; i < 1000; i++ {
		payload, _ := json.Marshal(map[string]any{"event_id": "event", "reason": "storm"})
		err := env.repo.InsertDelivery(env.ctx, tx, domain.Delivery{
			ID:            domain.NewUUID(),
			MessageID:     domain.NewUUID(),
			Channel:       domain.ChannelEmail,
			Template:      domain.TemplateEventCancelled,
			Recipient:     fmt.Sprintf("user%d@example.com", i),
			Payload:       payload,
			Status:        domain.StatusPending,
			Priority:      false,
			ExpiresAt:     nil,
			NextAttemptAt: ptrTime(now),
			CreatedAt:     now,
			UpdatedAt:     now,
		})
		if err != nil {
			t.Fatalf("insert bulk delivery: %v", err)
		}
	}
	for i := 0; i < 5; i++ {
		payload, _ := json.Marshal(map[string]any{"code": fmt.Sprintf("%06d", i)})
		err := env.repo.InsertDelivery(env.ctx, tx, domain.Delivery{
			ID:            domain.NewUUID(),
			MessageID:     domain.NewUUID(),
			Channel:       domain.ChannelSMS,
			Template:      domain.TemplateGuestOTP,
			Recipient:     fmt.Sprintf("+25470000%04d", i),
			Payload:       payload,
			Status:        domain.StatusPending,
			Priority:      true,
			ExpiresAt:     ptrTime(now.Add(time.Hour)),
			NextAttemptAt: ptrTime(now),
			CreatedAt:     now,
			UpdatedAt:     now,
		})
		if err != nil {
			t.Fatalf("insert priority delivery: %v", err)
		}
	}
	if err := tx.Commit(env.ctx); err != nil {
		t.Fatalf("commit storm: %v", err)
	}
	if _, err := env.service.DispatchDue(env.ctx, now, 50, 2); err != nil {
		t.Fatalf("dispatch: %v", err)
	}
	if got := len(env.sms.SentMessages()); got != 5 {
		t.Fatalf("priority OTPs blocked: sent %d/5", got)
	}
	if got := len(env.email.SentMessages()); got != 2 {
		t.Fatalf("bulk throttle did not limit to 2, sent %d", got)
	}
	sentBulk := 0
	pendingBulk := 0
	for _, d := range env.deliveries() {
		if d.Priority {
			if d.Status != domain.StatusSent {
				t.Fatalf("priority delivery not sent: %+v", d)
			}
			continue
		}
		if d.Status == domain.StatusSent {
			sentBulk++
		} else if d.Status == domain.StatusPending {
			pendingBulk++
		}
	}
	if sentBulk != 2 || pendingBulk != 998 {
		t.Fatalf("unexpected bulk counts sent=%d pending=%d", sentBulk, pendingBulk)
	}
}

func TestEventAndRefundFanoutUsesRecordedRecipients(t *testing.T) {
	env := newTestEnv(t)
	orderID := "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
	eventID := "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
	env.sendEnvelope("", "tickets.issued", map[string]any{
		"order_id":  orderID,
		"event_id":  eventID,
		"recipient": map[string]any{"email": "buyer@example.com"},
		"tickets": []map[string]any{{
			"ticket_id":      "dddddddd-dddd-4ddd-8ddd-dddddddddddd",
			"code":           "ABCDEFGHIJKL",
			"ticket_type_id": "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee",
		}},
	})
	env.sendEnvelope("", "event.cancelled", map[string]any{"event_id": eventID, "reason": "venue closed"})
	env.sendEnvelope("", "refund.completed", map[string]any{
		"refund_id": "ffffffff-ffff-4fff-8fff-ffffffffffff", "order_id": orderID,
		"amount_cents": 10000, "currency_code": "KES", "reason": "event_cancelled",
	})
	if got := len(env.deliveries()); got != 3 {
		t.Fatalf("expected 3 deliveries, got %d", got)
	}
	if _, err := env.service.DispatchDue(env.ctx, env.now(), 50, 10); err != nil {
		t.Fatalf("dispatch: %v", err)
	}
	sent := env.email.SentMessages()
	if len(sent) != 3 {
		t.Fatalf("expected 3 emails, got %d", len(sent))
	}
	var sawCancelled, sawRefund bool
	for _, message := range sent {
		if strings.Contains(message.HTML, "venue closed") {
			sawCancelled = true
		}
		if strings.Contains(message.HTML, "10000") {
			sawRefund = true
		}
	}
	if !sawCancelled || !sawRefund {
		t.Fatalf("unexpected fanout email bodies: %+v", sent)
	}
}
