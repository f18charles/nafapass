package app

import "context"

type IdentityClient interface {
	CheckOrganiserApproval(ctx context.Context, orgID, requestID string) (bool, error)
	VerifyStaff(ctx context.Context, orgID, userID, requestID string) (bool, error)
}

type BillingClient interface {
	CheckDepositCleared(ctx context.Context, eventID, requestID string) (bool, error)
}

type CapacityRequest struct {
	EventID          string `json:"event_id"`
	TicketTypeID     string `json:"ticket_type_id"`
	ProposedCapacity int    `json:"proposed_capacity"`
	RequestID        string `json:"request_id,omitempty"`
}

type CapacityResponse struct {
	Allowed     bool   `json:"allowed"`
	CurrentSold int    `json:"current_sold"`
	CurrentHeld int    `json:"current_held"`
	Message     string `json:"message"`
}

type CapacityClient interface {
	CheckCapacity(ctx context.Context, request CapacityRequest) (CapacityResponse, error)
	EventSales(ctx context.Context, eventID, requestID string) (EventSalesResponse, error)
}

type EventSalesResponse struct {
	TicketsSold  int64 `json:"tickets_sold"`
	GrossCents   int64 `json:"gross_cents"`
	RefundsCents int64 `json:"refunds_cents"`
	FeesCents    int64 `json:"fees_cents"`
}

type TicketingClient interface {
	EventCheckins(ctx context.Context, eventID, requestID string) (EventCheckinsResponse, error)
}

type EventCheckinsResponse struct {
	AdmittedCount int64 `json:"admitted_count"`
	DeniedCount   int64 `json:"denied_count"`
}
