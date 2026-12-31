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
}
