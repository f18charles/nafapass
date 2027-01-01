package app

import (
	"encoding/json"
	"fmt"
	"time"

	"github.com/f18charles/nafapass/services/events/internal/adapters/postgres"
	"github.com/f18charles/nafapass/services/events/internal/domain"
	"github.com/f18charles/nafapass/services/events/internal/ids"
)

type Envelope struct {
	MessageID        string `json:"message_id"`
	EventType        string `json:"event_type"`
	Version          int    `json:"version"`
	OccurredAt       string `json:"occurred_at"`
	RequestID        string `json:"request_id,omitempty"`
	AggregateID      string `json:"aggregate_id"`
	AggregateVersion int64  `json:"aggregate_version"`
	Data             any    `json:"data"`
}

type TicketTypePayload struct {
	ID           string `json:"id"`
	Name         string `json:"name"`
	PriceCents   int64  `json:"price_cents"`
	CurrencyCode string `json:"currency_code"`
	Capacity     int    `json:"capacity"`
	OnSaleFrom   string `json:"on_sale_from"`
	OnSaleTo     string `json:"on_sale_to"`
	OnSale       bool   `json:"on_sale"`
}

func ticketTypePayloads(ticketTypes []domain.TicketType) []TicketTypePayload {
	out := make([]TicketTypePayload, 0, len(ticketTypes))
	for _, t := range ticketTypes {
		out = append(out, TicketTypePayload{
			ID:           t.ID,
			Name:         t.Name,
			PriceCents:   t.PriceCents,
			CurrencyCode: t.CurrencyCode,
			Capacity:     t.Capacity,
			OnSaleFrom:   t.OnSaleFrom.UTC().Format(time.RFC3339),
			OnSaleTo:     t.OnSaleTo.UTC().Format(time.RFC3339),
			OnSale:       t.OnSale,
		})
	}
	return out
}

func staffPayload(staff []string) []string {
	if staff == nil {
		return []string{}
	}
	return staff
}

func newEnvelope(eventType string, event domain.Event, requestID string, data any) Envelope {
	return Envelope{
		MessageID:        ids.New(),
		EventType:        eventType,
		Version:          1,
		OccurredAt:       time.Now().UTC().Format(time.RFC3339),
		RequestID:        requestID,
		AggregateID:      event.ID,
		AggregateVersion: event.Version,
		Data:             data,
	}
}

func outboxMessage(eventType string, envelope Envelope, requestID string) (postgres.OutboxMessage, error) {
	payload, err := json.Marshal(envelope)
	if err != nil {
		return postgres.OutboxMessage{}, fmt.Errorf("serialize %s: %w", eventType, err)
	}
	headers := map[string]string{}
	if requestID != "" {
		headers["request_id"] = requestID
	}
	headerBytes, err := json.Marshal(headers)
	if err != nil {
		return postgres.OutboxMessage{}, err
	}
	return postgres.OutboxMessage{
		RoutingKey: eventType,
		Payload:    payload,
		Headers:    headerBytes,
	}, nil
}

func BuildPublished(event domain.Event, ticketTypes []domain.TicketType, staff []string, requestID string) (postgres.OutboxMessage, error) {
	data := map[string]any{
		"event_id":       event.ID,
		"org_id":         event.OrgID,
		"name":           event.Name,
		"venue_name":     event.VenueName,
		"starts_at":      event.StartsAt.UTC().Format(time.RFC3339),
		"ends_at":        event.EndsAt.UTC().Format(time.RFC3339),
		"is_free":        domain.IsFree(ticketTypes),
		"per_id_limit":   event.PerIDLimit,
		"ticket_types":   ticketTypePayloads(ticketTypes),
		"staff_user_ids": staffPayload(staff),
	}
	return outboxMessage("event.published", newEnvelope("event.published", event, requestID, data), requestID)
}

func BuildUpdated(event domain.Event, ticketTypes []domain.TicketType, staff []string, requestID string) (postgres.OutboxMessage, error) {
	data := map[string]any{
		"event_id":       event.ID,
		"name":           event.Name,
		"venue_name":     event.VenueName,
		"starts_at":      event.StartsAt.UTC().Format(time.RFC3339),
		"ends_at":        event.EndsAt.UTC().Format(time.RFC3339),
		"per_id_limit":   event.PerIDLimit,
		"ticket_types":   ticketTypePayloads(ticketTypes),
		"staff_user_ids": staffPayload(staff),
	}
	return outboxMessage("event.updated", newEnvelope("event.updated", event, requestID, data), requestID)
}

func BuildCancelled(event domain.Event, reason, requestID string) (postgres.OutboxMessage, error) {
	data := map[string]any{
		"event_id": event.ID,
		"reason":   reason,
	}
	return outboxMessage("event.cancelled", newEnvelope("event.cancelled", event, requestID, data), requestID)
}

func BuildCompleted(event domain.Event, requestID string) (postgres.OutboxMessage, error) {
	data := map[string]any{
		"event_id": event.ID,
	}
	return outboxMessage("event.completed", newEnvelope("event.completed", event, requestID, data), requestID)
}
