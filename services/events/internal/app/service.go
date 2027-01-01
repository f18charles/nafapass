package app

import (
	"errors"

	"github.com/f18charles/nafapass/services/events/internal/adapters/postgres"
	"github.com/f18charles/nafapass/services/events/internal/domain"
)

type Service struct {
	Repo      *postgres.Repository
	Identity  IdentityClient
	Billing   BillingClient
	Capacity  CapacityClient
	Ticketing TicketingClient
}

func mapDomainError(err error) error {
	if err == nil {
		return nil
	}
	var validation *domain.ValidationError
	if errors.As(err, &validation) {
		return err
	}
	if errors.Is(err, domain.ErrConflict) {
		return errors.Join(ErrConflict, err)
	}
	return err
}
