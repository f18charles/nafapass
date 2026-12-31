package app

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"strings"
	"time"

	"github.com/f18charles/nafapass/services/notifications/internal/adapters/broker"
	"github.com/f18charles/nafapass/services/notifications/internal/adapters/email"
	"github.com/f18charles/nafapass/services/notifications/internal/adapters/postgres"
	"github.com/f18charles/nafapass/services/notifications/internal/adapters/sms"
	"github.com/f18charles/nafapass/services/notifications/internal/domain"
	"github.com/f18charles/nafapass/services/notifications/internal/templates"
	"github.com/jackc/pgx/v5"
	"github.com/prometheus/client_golang/prometheus"
	"github.com/prometheus/client_golang/prometheus/promauto"
)

var inboxDuplicatesTotal = promauto.NewCounterVec(prometheus.CounterOpts{
	Name: "inbox_duplicates_total",
	Help: "Total duplicate inbox messages ignored.",
}, []string{"consumer"})

var domainDeliveryTotal = promauto.NewCounterVec(prometheus.CounterOpts{
	Name: "domain_delivery_total",
	Help: "Delivery lifecycle events.",
}, []string{"entity", "action"})

type DLQPublisher interface {
	PublishDLQ(ctx context.Context, record broker.DLQRecord) error
}

type Service struct {
	Repo              *postgres.Repository
	Email             email.Sender
	SMS               sms.Sender
	Renderer          *templates.Renderer
	DLQ               DLQPublisher
	Logger            *slog.Logger
	MaxAttempts       int
	RetryBaseMS       int
	RetryMaxMS        int
	TicketLinkBaseURL string
	Now               func() time.Time
}

func (s *Service) logger() *slog.Logger {
	if s.Logger != nil {
		return s.Logger
	}
	return slog.Default()
}

func (s *Service) now() time.Time {
	if s.Now != nil {
		return s.Now().UTC()
	}
	return time.Now().UTC()
}

func (s *Service) HandleEnvelope(ctx context.Context, body []byte) error {
	var env domain.Envelope
	if err := json.Unmarshal(body, &env); err != nil {
		s.logger().Warn("dropping malformed envelope", "error", "invalid_json")
		return nil
	}
	if !domain.ValidUUID(env.MessageID) || strings.TrimSpace(env.EventType) == "" {
		s.logger().Warn("dropping invalid envelope")
		return nil
	}
	now := s.now()
	tx, err := s.Repo.Begin(ctx)
	if err != nil {
		return fmt.Errorf("begin transaction: %w", err)
	}
	defer func() { _ = tx.Rollback(ctx) }()

	inserted, err := s.Repo.InsertInbox(ctx, tx, env.MessageID, domain.ConsumerName)
	if err != nil {
		return fmt.Errorf("insert inbox: %w", err)
	}
	if !inserted {
		inboxDuplicatesTotal.WithLabelValues(domain.ConsumerName).Inc()
		return nil
	}
	if err := s.ingestMessage(ctx, tx, env, now); err != nil {
		return err
	}
	if err := tx.Commit(ctx); err != nil {
		return fmt.Errorf("commit message: %w", err)
	}
	return nil
}

func (s *Service) ingestMessage(ctx context.Context, tx pgx.Tx, env domain.Envelope, now time.Time) error {
	switch env.EventType {
	case "message.requested":
		return s.ingestMessageRequested(ctx, tx, env, now)
	case "tickets.issued":
		return s.ingestTicketsIssued(ctx, tx, env, now)
	case "event.updated":
		return s.ingestEventFanout(ctx, tx, env, now, domain.TemplateEventUpdated, false)
	case "event.cancelled":
		return s.ingestEventFanout(ctx, tx, env, now, domain.TemplateEventCancelled, false)
	case "event.published", "event.completed":
		return nil
	case "refund.completed":
		return s.ingestRefundCompleted(ctx, tx, env, now)
	default:
		s.logger().Warn("ignoring unknown event type", "event_type", env.EventType)
		return nil
	}
}

func (s *Service) ingestMessageRequested(ctx context.Context, tx pgx.Tx, env domain.Envelope, now time.Time) error {
	var data domain.MessageRequestedData
	if err := json.Unmarshal(env.Data, &data); err != nil {
		s.logger().Warn("dropping invalid message.requested", "message_id", env.MessageID)
		return nil
	}
	if data.Recipient == "" || !domain.ValidTemplate(data.Channel, data.Template) {
		s.logger().Warn("dropping unsupported message.requested", "message_id", env.MessageID)
		return nil
	}
	expiresAt, err := time.Parse(time.RFC3339, data.ExpiresAt)
	if err != nil {
		s.logger().Warn("dropping message.requested without valid expiry", "message_id", env.MessageID)
		return nil
	}
	payload := data.Payload
	if len(payload) == 0 {
		payload = json.RawMessage(`{}`)
	}
	return s.addDelivery(ctx, tx, env.MessageID, data.Channel, data.Template, data.Recipient,
		payload, domain.PriorityTemplate(data.Template), &expiresAt, now)
}

func (s *Service) ingestTicketsIssued(ctx context.Context, tx pgx.Tx, env domain.Envelope, now time.Time) error {
	var data domain.TicketsIssuedData
	if err := json.Unmarshal(env.Data, &data); err != nil || !domain.ValidUUID(data.OrderID) {
		s.logger().Warn("dropping invalid tickets.issued", "message_id", env.MessageID)
		return nil
	}
	if (data.Recipient.Email != "" || data.Recipient.Phone != "") && domain.ValidUUID(data.OrderID) {
		link := domain.RecipientLink{
			OrderID: data.OrderID,
			EventID: data.EventID,
			Email:   data.Recipient.Email,
			Phone:   data.Recipient.Phone,
		}
		if data.EventID != "" && !domain.ValidUUID(data.EventID) {
			link.EventID = ""
		}
		if err := s.Repo.UpsertRecipientLink(ctx, tx, link); err != nil {
			return fmt.Errorf("upsert recipient link: %w", err)
		}
	}
	channel, recipient := chooseContact(data.Recipient)
	if channel == "" {
		return nil
	}
	var raw map[string]any
	if err := json.Unmarshal(env.Data, &raw); err != nil {
		return fmt.Errorf("decode tickets.issued: %w", err)
	}
	delete(raw, "recipient")
	if s.TicketLinkBaseURL != "" && len(data.Tickets) > 0 && data.Tickets[0].TicketID != "" {
		raw["link"] = strings.TrimRight(s.TicketLinkBaseURL, "/") + "/" + data.Tickets[0].TicketID
	}
	payload, err := json.Marshal(raw)
	if err != nil {
		return fmt.Errorf("encode tickets_issued payload: %w", err)
	}
	return s.addDelivery(ctx, tx, env.MessageID, channel, domain.TemplateTicketsIssued,
		recipient, payload, false, nil, now)
}

func (s *Service) ingestEventFanout(ctx context.Context, tx pgx.Tx, env domain.Envelope, now time.Time, template string, priority bool) error {
	var data struct {
		EventID string `json:"event_id"`
	}
	if err := json.Unmarshal(env.Data, &data); err != nil || !domain.ValidUUID(data.EventID) {
		s.logger().Warn("dropping invalid event notification", "message_id", env.MessageID)
		return nil
	}
	links, err := s.Repo.RecipientLinksByEvent(ctx, data.EventID)
	if err != nil {
		return fmt.Errorf("load event recipients: %w", err)
	}
	for _, link := range links {
		channel, recipient := chooseContact(domain.Recipient{Email: link.Email, Phone: link.Phone})
		if channel == "" {
			continue
		}
		if err := s.addDelivery(ctx, tx, env.MessageID, channel, template, recipient,
			env.Data, priority, nil, now); err != nil {
			return err
		}
	}
	return nil
}

func (s *Service) ingestRefundCompleted(ctx context.Context, tx pgx.Tx, env domain.Envelope, now time.Time) error {
	var data struct {
		OrderID string `json:"order_id"`
	}
	if err := json.Unmarshal(env.Data, &data); err != nil || !domain.ValidUUID(data.OrderID) {
		s.logger().Warn("dropping invalid refund.completed", "message_id", env.MessageID)
		return nil
	}
	links, err := s.Repo.RecipientLinksByOrder(ctx, data.OrderID)
	if err != nil {
		return fmt.Errorf("load refund recipients: %w", err)
	}
	for _, link := range links {
		channel, recipient := chooseContact(domain.Recipient{Email: link.Email, Phone: link.Phone})
		if channel == "" {
			continue
		}
		if err := s.addDelivery(ctx, tx, env.MessageID, channel, domain.TemplateRefundCompleted,
			recipient, env.Data, false, nil, now); err != nil {
			return err
		}
	}
	return nil
}

func chooseContact(recipient domain.Recipient) (string, string) {
	if recipient.Email != "" {
		return domain.ChannelEmail, recipient.Email
	}
	if recipient.Phone != "" {
		return domain.ChannelSMS, recipient.Phone
	}
	return "", ""
}

func (s *Service) addDelivery(
	ctx context.Context,
	tx pgx.Tx,
	messageID, channel, template, recipient string,
	payload []byte,
	priority bool,
	expiresAt *time.Time,
	now time.Time,
) error {
	status := domain.StatusPending
	var nextAttempt *time.Time
	if expiresAt != nil && !expiresAt.After(now) {
		status = domain.StatusExpired
	} else {
		next := now
		nextAttempt = &next
	}
	delivery := domain.Delivery{
		ID:            domain.NewUUID(),
		MessageID:     messageID,
		Channel:       channel,
		Template:      template,
		Recipient:     recipient,
		Payload:       payload,
		Status:        status,
		Priority:      priority,
		Attempts:      0,
		ExpiresAt:     expiresAt,
		NextAttemptAt: nextAttempt,
		CreatedAt:     now,
		UpdatedAt:     now,
	}
	if err := s.Repo.InsertDelivery(ctx, tx, delivery); err != nil {
		return fmt.Errorf("insert delivery: %w", err)
	}
	action := "queued"
	if status == domain.StatusExpired {
		action = "expired"
	}
	domainDeliveryTotal.WithLabelValues("delivery", action).Inc()
	return nil
}

func (s *Service) DispatchDue(ctx context.Context, now time.Time, priorityLimit, bulkLimit int) (int, error) {
	processed := 0
	for _, priority := range []bool{true, false} {
		limit := bulkLimit
		if priority {
			limit = priorityLimit
		}
		deliveries, err := s.Repo.DueDeliveries(ctx, now, priority, limit)
		if err != nil {
			return processed, fmt.Errorf("load due deliveries: %w", err)
		}
		for _, delivery := range deliveries {
			if err := s.processDelivery(ctx, delivery, now); err != nil {
				s.logger().Warn("delivery processing error", "delivery_id", delivery.ID, "error", "internal")
			}
			processed++
		}
	}
	return processed, nil
}

func (s *Service) processDelivery(ctx context.Context, delivery domain.Delivery, now time.Time) error {
	if delivery.ExpiresAt != nil && !delivery.ExpiresAt.After(now) {
		if err := s.Repo.MarkExpired(ctx, delivery.ID, now); err != nil {
			return err
		}
		domainDeliveryTotal.WithLabelValues("delivery", "expired").Inc()
		s.logger().Info("delivery expired", "delivery_id", delivery.ID, "channel", delivery.Channel, "template", delivery.Template)
		return nil
	}
	subject, body, err := s.Renderer.Render(delivery.Channel, delivery.Template, delivery.Payload)
	if err != nil {
		return s.markDLQ(ctx, delivery, delivery.Attempts, "invalid_template", now)
	}
	attempts := delivery.Attempts + 1
	var sendErr error
	var bounce bool
	var bounceReason string
	switch delivery.Channel {
	case domain.ChannelEmail:
		result, sendResultErr := s.Email.Send(ctx, email.Message{To: delivery.Recipient, Subject: subject, HTML: body})
		sendErr = sendResultErr
		if sendErr == nil {
			bounce = result.Bounced
			bounceReason = result.BounceReason
		}
	case domain.ChannelSMS:
		_, sendErr = s.SMS.Send(ctx, sms.Message{To: delivery.Recipient, Text: body})
	default:
		sendErr = &email.Error{Code: "unknown_channel", Permanent: true}
	}
	if sendErr != nil {
		permanent, code := classifySendError(sendErr)
		if permanent || attempts >= s.MaxAttempts {
			return s.markDLQ(ctx, delivery, attempts, code, now)
		}
		next := now.Add(Backoff(attempts, s.RetryBaseMS, s.RetryMaxMS))
		if err := s.Repo.MarkFailed(ctx, delivery.ID, attempts, code, next, now); err != nil {
			return err
		}
		domainDeliveryTotal.WithLabelValues("delivery", "failed").Inc()
		s.logger().Info("delivery failed; retry scheduled",
			"delivery_id", delivery.ID, "channel", delivery.Channel, "template", delivery.Template,
			"attempts", attempts, "error", code)
		return nil
	}
	if bounce {
		if err := s.Repo.MarkBounced(ctx, delivery.ID, attempts, bounceReason, now); err != nil {
			return err
		}
		domainDeliveryTotal.WithLabelValues("delivery", "bounced").Inc()
		s.logger().Info("delivery bounced",
			"delivery_id", delivery.ID, "channel", delivery.Channel, "template", delivery.Template,
			"attempts", attempts, "reason", bounceReason)
		return nil
	}
	if err := s.Repo.MarkSent(ctx, delivery.ID, attempts, now); err != nil {
		return err
	}
	domainDeliveryTotal.WithLabelValues("delivery", "sent").Inc()
	s.logger().Info("delivery sent",
		"delivery_id", delivery.ID, "channel", delivery.Channel, "template", delivery.Template,
		"attempts", attempts)
	return nil
}

func classifySendError(err error) (bool, string) {
	var emailErr *email.Error
	if errors.As(err, &emailErr) {
		return emailErr.Permanent, emailErr.Code
	}
	var smsErr *sms.Error
	if errors.As(err, &smsErr) {
		return smsErr.Permanent, smsErr.Code
	}
	return false, "provider_error"
}

func (s *Service) markDLQ(ctx context.Context, delivery domain.Delivery, attempts int, code string, now time.Time) error {
	if err := s.Repo.MarkDLQ(ctx, delivery.ID, attempts, code, now); err != nil {
		return err
	}
	domainDeliveryTotal.WithLabelValues("delivery", "dlq").Inc()
	s.logger().Warn("delivery moved to DLQ",
		"delivery_id", delivery.ID, "channel", delivery.Channel, "template", delivery.Template,
		"attempts", attempts, "reason", code)
	if s.DLQ != nil {
		record := broker.DLQRecord{
			DeliveryID: delivery.ID,
			MessageID:  delivery.MessageID,
			Channel:    delivery.Channel,
			Template:   delivery.Template,
			Reason:     code,
			Attempts:   attempts,
			OccurredAt: now.UTC().Format(time.RFC3339),
		}
		if err := s.DLQ.PublishDLQ(ctx, record); err != nil {
			s.logger().Warn("DLQ publish failed", "delivery_id", delivery.ID, "error", "publish_failed")
		}
	}
	return nil
}
