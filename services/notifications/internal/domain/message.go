package domain

import (
	"encoding/json"
	"strings"
	"time"
)

const (
	ChannelEmail = "email"
	ChannelSMS   = "sms"

	StatusPending = "pending"
	StatusSent    = "sent"
	StatusFailed  = "failed"
	StatusDLQ     = "dlq"
	StatusBounced = "bounced"
	StatusExpired = "expired"

	TemplateGuestOTP        = "guest_otp"
	TemplateEmailVerify     = "email_verification"
	TemplatePasswordReset   = "password_reset"
	TemplateTicketsIssued   = "tickets_issued"
	TemplateEventUpdated    = "event_updated"
	TemplateEventCancelled  = "event_cancelled"
	TemplateRefundCompleted = "refund_completed"

	ConsumerName = "notifications.envelope_consumer"
)

type Envelope struct {
	MessageID        string          `json:"message_id"`
	EventType        string          `json:"event_type"`
	Version          int             `json:"version"`
	OccurredAt       string          `json:"occurred_at"`
	RequestID        string          `json:"request_id,omitempty"`
	AggregateID      string          `json:"aggregate_id"`
	AggregateVersion int64           `json:"aggregate_version"`
	Data             json.RawMessage `json:"data"`
}

type Recipient struct {
	Email string `json:"email"`
	Phone string `json:"phone"`
}

type MessageRequestedData struct {
	Recipient string          `json:"recipient"`
	Channel   string          `json:"channel"`
	Template  string          `json:"template"`
	Payload   json.RawMessage `json:"payload"`
	ExpiresAt string          `json:"expires_at"`
}

type Ticket struct {
	TicketID     string `json:"ticket_id"`
	Code         string `json:"code"`
	TicketTypeID string `json:"ticket_type_id"`
	SeatNo       int    `json:"seat_no,omitempty"`
}

type TicketsIssuedData struct {
	OrderID   string    `json:"order_id"`
	EventID   string    `json:"event_id"`
	Recipient Recipient `json:"recipient"`
	Tickets   []Ticket  `json:"tickets"`
}

type Delivery struct {
	ID            string
	MessageID     string
	Channel       string
	Template      string
	Recipient     string
	Payload       []byte
	Status        string
	Priority      bool
	Attempts      int
	BounceReason  *string
	BounceAt      *time.Time
	ExpiresAt     *time.Time
	NextAttemptAt *time.Time
	SentAt        *time.Time
	LastError     *string
	CreatedAt     time.Time
	UpdatedAt     time.Time
}

type RecipientLink struct {
	OrderID string
	EventID string
	Email   string
	Phone   string
}

func PriorityTemplate(template string) bool {
	switch template {
	case TemplateGuestOTP, TemplateEmailVerify, TemplatePasswordReset:
		return true
	default:
		return false
	}
}

func ValidTemplate(channel, template string) bool {
	switch template {
	case TemplateGuestOTP:
		return channel == ChannelSMS
	case TemplateEmailVerify, TemplatePasswordReset:
		return channel == ChannelEmail
	case TemplateTicketsIssued, TemplateEventUpdated, TemplateEventCancelled, TemplateRefundCompleted:
		return channel == ChannelEmail || channel == ChannelSMS
	default:
		return false
	}
}

func RedactRecipient(channel, recipient string) string {
	if recipient == "" {
		return ""
	}
	if channel == ChannelEmail {
		at := strings.LastIndex(recipient, "@")
		if at <= 0 {
			return "***"
		}
		local := recipient[:at]
		domain := recipient[at+1:]
		first := local[:1]
		return first + "***@" + domain
	}
	if len(recipient) <= 3 {
		return "***"
	}
	return "***" + recipient[len(recipient)-3:]
}
