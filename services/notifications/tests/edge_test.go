package tests

import (
	"context"
	"encoding/json"
	"fmt"
	"log/slog"
	"strings"
	"testing"
	"time"

	"github.com/f18charles/nafapass/services/notifications/internal/adapters/broker"
	"github.com/f18charles/nafapass/services/notifications/internal/adapters/email"
	"github.com/f18charles/nafapass/services/notifications/internal/domain"
	amqp "github.com/rabbitmq/amqp091-go"
)

func TestCrashAfterSendRepeatsSameHarmlessContent(t *testing.T) {
	env := newTestEnv(t)
	env.email.Enqueue(email.Behavior{CrashAfterSend: true})
	env.sendEnvelope("", "message.requested", emailVerification("alice@example.com", env.now().Add(time.Hour)))
	if _, err := env.service.DispatchDue(env.ctx, env.now(), 50, 10); err != nil {
		t.Fatalf("dispatch 1: %v", err)
	}
	d := env.deliveries()[0]
	if d.Status != domain.StatusFailed || d.Attempts != 1 {
		t.Fatalf("expected failed after simulated crash: %+v", d)
	}
	env.advance(time.Second)
	if _, err := env.service.DispatchDue(env.ctx, env.now(), 50, 10); err != nil {
		t.Fatalf("dispatch 2: %v", err)
	}
	d = env.deliveries()[0]
	if d.Status != domain.StatusSent || d.Attempts != 2 {
		t.Fatalf("expected sent on retry: %+v", d)
	}
	sent := env.email.SentMessages()
	if len(sent) != 2 {
		t.Fatalf("expected duplicate send after crash, got %d", len(sent))
	}
	if sent[0].HTML != sent[1].HTML || sent[0].Subject != sent[1].Subject {
		t.Fatalf("repeat content changed: %+v", sent)
	}
	if strings.Contains(sent[0].HTML, "http://") && !strings.Contains(sent[0].HTML, "/api/v1/identity/email/verify?token=tok-secret-value") {
		t.Fatalf("unexpected verification link content: %s", sent[0].HTML)
	}
}

func testTopology(prefix string) broker.Topology {
	suffix := fmt.Sprintf("%d", time.Now().UnixNano())
	return broker.Topology{
		Exchange:      ".events",
		PriorityQueue: prefix + ".priority." + suffix,
		BulkQueue:     prefix + ".bulk." + suffix,
		DLQExchange:   "." + prefix + ".dlq." + suffix,
		DLQQueue:      prefix + ".dlq." + suffix,
		DLQRoutingKey: prefix + ".dlq",
	}
}

func TestRabbitQueueConsumesMessageRequested(t *testing.T) {
	env := newTestEnv(t)
	topo := testTopology("test.notifications.consume")
	rabbit, err := broker.Connect(rabbitURL, topo)
	if err != nil {
		t.Fatalf("connect rabbit: %v", err)
	}
	defer rabbit.Close()
	logger := slog.New(slog.NewJSONHandler(env.logs, nil))
	workerCtx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		defer close(done)
		_ = broker.Consume(workerCtx, rabbit, topo.PriorityQueue, logger, env.service.HandleEnvelope)
	}()
	defer func() {
		cancel()
		select {
		case <-done:
		case <-time.After(3 * time.Second):
			t.Fatalf("consumer did not stop")
		}
	}()

	messageID := domain.NewUUID()
	envelope := map[string]any{
		"message_id":        messageID,
		"event_type":        "message.requested",
		"version":           1,
		"occurred_at":       env.now().Format(time.RFC3339),
		"aggregate_id":      domain.NewUUID(),
		"aggregate_version": 1,
		"data":              emailVerification("rabbit@example.com", env.now().Add(time.Hour)),
	}
	body, _ := json.Marshal(envelope)
	channel, err := rabbit.Channel()
	if err != nil {
		t.Fatalf("channel: %v", err)
	}
	defer channel.Close()
	if err := channel.PublishWithContext(context.Background(), topo.Exchange, "message.requested", false, false,
		amqp.Publishing{ContentType: "application/json", DeliveryMode: amqp.Persistent, Body: body}); err != nil {
		t.Fatalf("publish: %v", err)
	}
	deadline := time.Now().Add(5 * time.Second)
	for len(env.deliveries()) == 0 && time.Now().Before(deadline) {
		time.Sleep(25 * time.Millisecond)
	}
	if got := env.deliveries(); len(got) != 1 || got[0].MessageID != messageID {
		t.Fatalf("expected consumed delivery, got %+v", got)
	}
}

func TestRabbitDLQReceivesRedactedMetadata(t *testing.T) {
	env := newTestEnv(t)
	topo := testTopology("test.notifications.dlq")
	rabbit, err := broker.Connect(rabbitURL, topo)
	if err != nil {
		t.Fatalf("connect rabbit: %v", err)
	}
	defer rabbit.Close()
	env.service.DLQ = broker.DLQPublisher{Conn: rabbit, Topo: topo}
	env.email.Enqueue(email.Behavior{PermanentFailure: true})
	env.sendEnvelope("", "message.requested", emailVerification("alice@example.com", env.now().Add(time.Hour)))
	if _, err := env.service.DispatchDue(env.ctx, env.now(), 50, 10); err != nil {
		t.Fatalf("dispatch: %v", err)
	}
	channel, err := rabbit.Channel()
	if err != nil {
		t.Fatalf("channel: %v", err)
	}
	defer channel.Close()
	var message amqp.Delivery
	found := false
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		got, ok, err := channel.Get(topo.DLQQueue, true)
		if err != nil {
			t.Fatalf("get DLQ: %v", err)
		}
		if ok {
			message = got
			found = true
			break
		}
		time.Sleep(25 * time.Millisecond)
	}
	if !found {
		t.Fatalf("expected DLQ message")
	}
	var record broker.DLQRecord
	if err := json.Unmarshal(message.Body, &record); err != nil {
		t.Fatalf("decode DLQ record: %v", err)
	}
	if record.Reason != "fake.permanent_failure" || record.Template != domain.TemplateEmailVerify {
		t.Fatalf("unexpected DLQ record: %+v", record)
	}
	if strings.Contains(string(message.Body), "alice@example.com") || strings.Contains(string(message.Body), "tok-secret") {
		t.Fatalf("DLQ record leaked PII or payload: %s", message.Body)
	}
}
