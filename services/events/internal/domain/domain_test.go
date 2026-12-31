package domain

import (
	"errors"
	"testing"
	"time"
)

func baseTime() time.Time {
	return time.Date(2026, 12, 31, 12, 0, 0, 0, time.UTC)
}

func validTicketType() TicketType {
	t := baseTime()
	return TicketType{
		ID:           "11111111-1111-4111-8111-111111111111",
		EventID:      "22222222-2222-4222-8222-222222222222",
		Name:         "General",
		PriceCents:   0,
		CurrencyCode: "KES",
		Capacity:     100,
		OnSaleFrom:   t.Add(-time.Hour),
		OnSaleTo:     t.Add(time.Hour),
		OnSale:       true,
	}
}

func TestValidateEventDraftRejectsEndBeforeStart(t *testing.T) {
	t0 := baseTime()
	err := ValidateEventDraft("Show", "", "Venue", "UTC", t0, t0.Add(-time.Minute))
	var validation *ValidationError
	if !errors.As(err, &validation) {
		t.Fatalf("expected validation error, got %v", err)
	}
}

func TestValidateEventDraftRejectsBadTimezone(t *testing.T) {
	t0 := baseTime()
	if err := ValidateEventDraft("Show", "", "Venue", "Mars/Olympus", t0, t0.Add(time.Hour)); err == nil {
		t.Fatal("expected invalid timezone error")
	}
}

func TestValidateEventDraftAcceptsMultiDayEvent(t *testing.T) {
	t0 := baseTime()
	if err := ValidateEventDraft("Festival", "", "Venue", "Africa/Nairobi", t0, t0.Add(72*time.Hour)); err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
}

func TestValidatePublishRequiresTicketTypes(t *testing.T) {
	event := Event{Status: StatusDraft}
	err := ValidatePublish(event, nil)
	if !errors.Is(err, ErrConflict) {
		t.Fatalf("expected conflict, got %v", err)
	}
}

func TestValidatePublishAllowsDraftWithTicketType(t *testing.T) {
	event := Event{Status: StatusDraft}
	if err := ValidatePublish(event, []TicketType{validTicketType()}); err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
}

func TestValidatePublishRejectsPublishedEvent(t *testing.T) {
	event := Event{Status: StatusPublished}
	err := ValidatePublish(event, []TicketType{validTicketType()})
	if !errors.Is(err, ErrConflict) {
		t.Fatalf("expected conflict, got %v", err)
	}
}

func TestTicketTypeRejectsNegativePriceAndCapacity(t *testing.T) {
	ticketType := validTicketType()
	ticketType.PriceCents = -1
	if err := ticketType.Validate(); err == nil {
		t.Fatal("expected negative price error")
	}
	ticketType = validTicketType()
	ticketType.Capacity = -1
	if err := ticketType.Validate(); err == nil {
		t.Fatal("expected negative capacity error")
	}
}

func TestTicketTypeRejectsPaidPriceBelowMinimum(t *testing.T) {
	ticketType := validTicketType()
	ticketType.PriceCents = 5000
	if err := ticketType.Validate(); err == nil {
		t.Fatal("expected minimum price error")
	}
}

func TestTicketTypeValidatesSalesWindow(t *testing.T) {
	ticketType := validTicketType()
	ticketType.OnSaleTo = ticketType.OnSaleFrom
	if err := ticketType.Validate(); err == nil {
		t.Fatal("expected sales window error")
	}
}

func TestCanCancelRefusesCompleted(t *testing.T) {
	if err := CanCancel(StatusCompleted); !errors.Is(err, ErrConflict) {
		t.Fatalf("expected conflict, got %v", err)
	}
}

func TestCanCancelRefusesSecondCancel(t *testing.T) {
	if err := CanCancel(StatusCancelled); !errors.Is(err, ErrConflict) {
		t.Fatalf("expected conflict, got %v", err)
	}
}

func TestCanCompleteOnlyPublished(t *testing.T) {
	if err := CanComplete(StatusPublished); err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if err := CanComplete(StatusDraft); !errors.Is(err, ErrConflict) {
		t.Fatalf("expected conflict, got %v", err)
	}
}

func TestIsFree(t *testing.T) {
	if !IsFree([]TicketType{validTicketType()}) {
		t.Fatal("zero-price ticket type should be free")
	}
	paid := validTicketType()
	paid.PriceCents = 10000
	if IsFree([]TicketType{paid}) {
		t.Fatal("paid ticket type should not be free")
	}
}

func TestValidateCapacityChange(t *testing.T) {
	if err := ValidateCapacityChange(-1); err == nil {
		t.Fatal("expected negative capacity error")
	}
	if err := ValidateCapacityChange(0); err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
}
