package app

import (
	"encoding/json"
	"testing"
	"time"

	"github.com/f18charles/nafapass/services/events/internal/domain"
)

func eventFixture() domain.Event {
	t0 := time.Date(2026, 12, 31, 18, 0, 0, 0, time.UTC)
	return domain.Event{
		ID:        "11111111-1111-4111-8111-111111111111",
		OrgID:     "22222222-2222-4222-8222-222222222222",
		Name:      "Concert",
		VenueName: "Hall",
		StartsAt:  t0,
		EndsAt:    t0.Add(2 * time.Hour),
		Status:    domain.StatusPublished,
		Version:   3,
	}
}

func ticketTypeFixture() domain.TicketType {
	t0 := time.Date(2026, 12, 31, 18, 0, 0, 0, time.UTC)
	return domain.TicketType{
		ID:           "33333333-3333-4333-8333-333333333333",
		EventID:      "11111111-1111-4111-8111-111111111111",
		Name:         "Free entry",
		PriceCents:   0,
		CurrencyCode: "KES",
		Capacity:     50,
		OnSaleFrom:   t0.Add(-24 * time.Hour),
		OnSaleTo:     t0,
		OnSale:       true,
	}
}

func TestBuildPublishedPayloadMatchesSchemaFields(t *testing.T) {
	event := eventFixture()
	message, err := BuildPublished(event, []domain.TicketType{ticketTypeFixture()},
		[]string{"44444444-4444-4444-8444-444444444444"}, "55555555-5555-4555-8555-555555555555")
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if message.RoutingKey != "event.published" {
		t.Fatalf("unexpected routing key %s", message.RoutingKey)
	}
	var decoded map[string]any
	if err := json.Unmarshal(message.Payload, &decoded); err != nil {
		t.Fatalf("invalid payload: %v", err)
	}
	if decoded["event_type"] != "event.published" {
		t.Fatalf("unexpected event_type: %v", decoded["event_type"])
	}
	if decoded["aggregate_version"].(float64) != 3 {
		t.Fatalf("unexpected aggregate_version: %v", decoded["aggregate_version"])
	}
	data := decoded["data"].(map[string]any)
	if data["is_free"] != true {
		t.Fatalf("expected free event, got %v", data["is_free"])
	}
	ticketTypes := data["ticket_types"].([]any)
	if len(ticketTypes) != 1 {
		t.Fatalf("expected one ticket type, got %d", len(ticketTypes))
	}
	staff := data["staff_user_ids"].([]any)
	if len(staff) != 1 {
		t.Fatalf("expected one staff id, got %d", len(staff))
	}
}

func TestBuildPublishedMarksPaidEvent(t *testing.T) {
	ticketType := ticketTypeFixture()
	ticketType.PriceCents = 10000
	message, err := BuildPublished(eventFixture(), []domain.TicketType{ticketType}, nil, "")
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	var decoded struct {
		Data struct {
			IsFree      bool     `json:"is_free"`
			StaffUserID []string `json:"staff_user_ids"`
		} `json:"data"`
	}
	if err := json.Unmarshal(message.Payload, &decoded); err != nil {
		t.Fatalf("invalid payload: %v", err)
	}
	if decoded.Data.IsFree {
		t.Fatal("expected paid event")
	}
	if decoded.Data.StaffUserID == nil {
		t.Fatal("staff_user_ids must be an array, not null")
	}
}

func TestBuildCancelledPayload(t *testing.T) {
	message, err := BuildCancelled(eventFixture(), "venue closed", "")
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if message.RoutingKey != "event.cancelled" {
		t.Fatalf("unexpected routing key %s", message.RoutingKey)
	}
}
