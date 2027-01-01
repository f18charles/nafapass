package domain

import (
	"errors"
	"fmt"
	"time"
	_ "time/tzdata"
)

type EventStatus string

const (
	StatusDraft     EventStatus = "draft"
	StatusPublished EventStatus = "published"
	StatusCancelled EventStatus = "cancelled"
	StatusCompleted EventStatus = "completed"
)

// ErrConflict marks a lifecycle transition that the current state forbids.
var ErrConflict = errors.New("event lifecycle conflict")

// ValidationError marks invalid input.
type ValidationError struct {
	Message string
}

func (e *ValidationError) Error() string { return e.Message }

func invalid(format string, args ...any) error {
	return &ValidationError{Message: fmt.Sprintf(format, args...)}
}

type Event struct {
	ID          string
	OrgID       string
	Name        string
	Description string
	VenueName   string
	Timezone    string
	StartsAt    time.Time
	EndsAt      time.Time
	Status      EventStatus
	PerIDLimit  int
	Version     int64
	CreatedAt   time.Time
	UpdatedAt   time.Time
}

// ValidateTimezone checks an IANA time zone name. Empty means UTC.
func ValidateTimezone(name string) error {
	if name == "" {
		return nil
	}
	if _, err := time.LoadLocation(name); err != nil {
		return invalid("invalid timezone %q", name)
	}
	return nil
}

// ValidateEventDraft checks the core event fields.
func ValidateEventDraft(name, description, venueName, timezone string, startsAt, endsAt time.Time) error {
	if name == "" {
		return invalid("name is required")
	}
	if err := ValidateTimezone(timezone); err != nil {
		return err
	}
	if !endsAt.After(startsAt) {
		return invalid("ends_at must be after starts_at")
	}
	_ = description
	_ = venueName
	return nil
}

// CanPublish reports whether an event may move to published.
func CanPublish(status EventStatus) error {
	switch status {
	case StatusDraft:
		return nil
	case StatusPublished:
		return fmt.Errorf("%w: event is already published", ErrConflict)
	case StatusCancelled:
		return fmt.Errorf("%w: event is cancelled", ErrConflict)
	case StatusCompleted:
		return fmt.Errorf("%w: event is completed", ErrConflict)
	default:
		return fmt.Errorf("%w: unknown event status", ErrConflict)
	}
}

// ValidatePublish applies the event publishing rules that use local data.
// Identity approval and deposit clearance are checked by the application layer.
func ValidatePublish(event Event, ticketTypes []TicketType) error {
	if err := CanPublish(event.Status); err != nil {
		return err
	}
	if len(ticketTypes) == 0 {
		return fmt.Errorf("%w: at least one ticket type is required", ErrConflict)
	}
	for _, ticketType := range ticketTypes {
		if err := ticketType.Validate(); err != nil {
			return err
		}
		if !ticketType.OnSale {
			return fmt.Errorf("%w: ticket type %s is not on sale", ErrConflict, ticketType.ID)
		}
	}
	return nil
}

// CanCancel reports whether an event may move to cancelled.
func CanCancel(status EventStatus) error {
	switch status {
	case StatusDraft, StatusPublished:
		return nil
	case StatusCancelled:
		return fmt.Errorf("%w: event is already cancelled", ErrConflict)
	case StatusCompleted:
		return fmt.Errorf("%w: completed event cannot be cancelled", ErrConflict)
	default:
		return fmt.Errorf("%w: unknown event status", ErrConflict)
	}
}

// CanComplete reports whether a published event may move to completed.
func CanComplete(status EventStatus) error {
	if status != StatusPublished {
		return fmt.Errorf("%w: only published events can complete", ErrConflict)
	}
	return nil
}

// IsFree reports whether every ticket type costs zero.
func IsFree(ticketTypes []TicketType) bool {
	for _, ticketType := range ticketTypes {
		if ticketType.PriceCents != 0 {
			return false
		}
	}
	return true
}
