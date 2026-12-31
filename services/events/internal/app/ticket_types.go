package app

import (
	"context"
	"fmt"
	"time"

	"github.com/f18charles/nafapass/services/events/internal/adapters/postgres"
	"github.com/f18charles/nafapass/services/events/internal/domain"
	"github.com/f18charles/nafapass/services/events/internal/ids"
)

type AddTicketTypeInput struct {
	Name         string
	PriceCents   int64
	CurrencyCode string
	Capacity     int
	OnSaleFrom   time.Time
	OnSaleTo     time.Time
	OnSale       bool
}

func (s *Service) AddTicketType(ctx context.Context, orgID, eventID string,
	input AddTicketTypeInput, requestID string) (domain.TicketType, error) {
	event, err := s.Repo.GetEvent(ctx, eventID)
	if err != nil {
		return domain.TicketType{}, mapRepoError(err)
	}
	if event.OrgID != orgID {
		return domain.TicketType{}, ErrForbidden
	}
	if event.Status != domain.StatusDraft && event.Status != domain.StatusPublished {
		return domain.TicketType{}, fmt.Errorf("%w: event is %s", ErrConflict, event.Status)
	}
	ticketType := domain.TicketType{
		ID:           ids.New(),
		EventID:      eventID,
		Name:         input.Name,
		PriceCents:   input.PriceCents,
		CurrencyCode: input.CurrencyCode,
		Capacity:     input.Capacity,
		OnSaleFrom:   input.OnSaleFrom.UTC(),
		OnSaleTo:     input.OnSaleTo.UTC(),
		OnSale:       input.OnSale,
	}
	if err := ticketType.Validate(); err != nil {
		return domain.TicketType{}, err
	}

	existing, err := s.Repo.ListTicketTypes(ctx, eventID)
	if err != nil {
		return domain.TicketType{}, mapRepoError(err)
	}
	var outbox *postgres.OutboxMessage
	if event.Status == domain.StatusPublished {
		staff, err := s.Repo.ListStaff(ctx, eventID)
		if err != nil {
			return domain.TicketType{}, mapRepoError(err)
		}
		next := event
		next.Version = event.Version + 1
		message, err := BuildUpdated(next, append(existing, ticketType), staff, requestID)
		if err != nil {
			return domain.TicketType{}, err
		}
		outbox = &message
	}
	if _, err := s.Repo.AddTicketType(ctx, ticketType, eventID, orgID, event.Version, outbox); err != nil {
		return domain.TicketType{}, mapRepoError(err)
	}
	ticketType.CreatedAt = time.Now().UTC()
	ticketType.UpdatedAt = ticketType.CreatedAt
	return ticketType, nil
}

type UpdateTicketTypeInput struct {
	Name         *string
	PriceCents   *int64
	CurrencyCode *string
	Capacity     *int
	OnSaleFrom   *time.Time
	OnSaleTo     *time.Time
	OnSale       *bool
}

func (s *Service) UpdateTicketType(ctx context.Context, orgID, eventID, ticketTypeID string,
	input UpdateTicketTypeInput, requestID string) (domain.TicketType, error) {
	event, err := s.Repo.GetEvent(ctx, eventID)
	if err != nil {
		return domain.TicketType{}, mapRepoError(err)
	}
	if event.OrgID != orgID {
		return domain.TicketType{}, ErrForbidden
	}
	if event.Status != domain.StatusDraft && event.Status != domain.StatusPublished {
		return domain.TicketType{}, fmt.Errorf("%w: event is %s", ErrConflict, event.Status)
	}
	current, err := s.Repo.GetTicketType(ctx, eventID, ticketTypeID)
	if err != nil {
		return domain.TicketType{}, mapRepoError(err)
	}
	updated := current
	if input.Name != nil {
		updated.Name = *input.Name
	}
	if input.PriceCents != nil {
		updated.PriceCents = *input.PriceCents
	}
	if input.CurrencyCode != nil {
		updated.CurrencyCode = *input.CurrencyCode
	}
	if input.Capacity != nil {
		updated.Capacity = *input.Capacity
	}
	if input.OnSaleFrom != nil {
		updated.OnSaleFrom = input.OnSaleFrom.UTC()
	}
	if input.OnSaleTo != nil {
		updated.OnSaleTo = input.OnSaleTo.UTC()
	}
	if input.OnSale != nil {
		updated.OnSale = *input.OnSale
	}
	if err := updated.Validate(); err != nil {
		return domain.TicketType{}, err
	}

	var outbox *postgres.OutboxMessage
	if event.Status == domain.StatusPublished {
		if input.Capacity != nil && *input.Capacity != current.Capacity {
			if s.Capacity == nil {
				return domain.TicketType{}, fmt.Errorf("%w: booking capacity client is not configured", ErrUnavailable)
			}
			response, err := s.Capacity.CheckCapacity(ctx, CapacityRequest{
				EventID:          eventID,
				TicketTypeID:     ticketTypeID,
				ProposedCapacity: *input.Capacity,
				RequestID:        requestID,
			})
			if err != nil {
				return domain.TicketType{}, fmt.Errorf("%w: booking capacity check failed", ErrUnavailable)
			}
			if !response.Allowed {
				return domain.TicketType{}, fmt.Errorf("%w: %s", ErrConflict, response.Message)
			}
		}
		ticketTypes, err := s.Repo.ListTicketTypes(ctx, eventID)
		if err != nil {
			return domain.TicketType{}, mapRepoError(err)
		}
		for i := range ticketTypes {
			if ticketTypes[i].ID == ticketTypeID {
				ticketTypes[i] = updated
			}
		}
		staff, err := s.Repo.ListStaff(ctx, eventID)
		if err != nil {
			return domain.TicketType{}, mapRepoError(err)
		}
		next := event
		next.Version = event.Version + 1
		message, err := BuildUpdated(next, ticketTypes, staff, requestID)
		if err != nil {
			return domain.TicketType{}, err
		}
		outbox = &message
	}
	repoPatch := postgres.TicketTypePatch{
		Name:         input.Name,
		PriceCents:   input.PriceCents,
		CurrencyCode: input.CurrencyCode,
		Capacity:     input.Capacity,
		OnSaleFrom:   input.OnSaleFrom,
		OnSaleTo:     input.OnSaleTo,
		OnSale:       input.OnSale,
	}
	if _, err := s.Repo.UpdateTicketType(ctx, eventID, ticketTypeID, repoPatch, orgID, event.Version, outbox); err != nil {
		return domain.TicketType{}, mapRepoError(err)
	}
	return s.Repo.GetTicketType(ctx, eventID, ticketTypeID)
}

func (s *Service) RemoveTicketType(ctx context.Context, orgID, eventID, ticketTypeID, requestID string) (bool, error) {
	event, err := s.Repo.GetEvent(ctx, eventID)
	if err != nil {
		return false, mapRepoError(err)
	}
	if event.OrgID != orgID {
		return false, ErrForbidden
	}
	if event.Status != domain.StatusDraft && event.Status != domain.StatusPublished {
		return false, fmt.Errorf("%w: event is %s", ErrConflict, event.Status)
	}
	ticketType, err := s.Repo.GetTicketType(ctx, eventID, ticketTypeID)
	if err != nil {
		return false, mapRepoError(err)
	}

	stopSale := false
	if event.Status == domain.StatusPublished {
		if s.Capacity == nil {
			return false, fmt.Errorf("%w: booking capacity client is not configured", ErrUnavailable)
		}
		response, err := s.Capacity.CheckCapacity(ctx, CapacityRequest{
			EventID:          eventID,
			TicketTypeID:     ticketTypeID,
			ProposedCapacity: ticketType.Capacity,
			RequestID:        requestID,
		})
		if err != nil {
			return false, fmt.Errorf("%w: booking capacity check failed", ErrUnavailable)
		}
		stopSale = response.CurrentSold > 0 || response.CurrentHeld > 0
	}

	var outbox *postgres.OutboxMessage
	if event.Status == domain.StatusPublished {
		ticketTypes, err := s.Repo.ListTicketTypes(ctx, eventID)
		if err != nil {
			return false, mapRepoError(err)
		}
		filtered := make([]domain.TicketType, 0, len(ticketTypes))
		for _, item := range ticketTypes {
			if item.ID != ticketTypeID {
				filtered = append(filtered, item)
				continue
			}
			if stopSale {
				item.OnSale = false
				filtered = append(filtered, item)
			}
		}
		staff, err := s.Repo.ListStaff(ctx, eventID)
		if err != nil {
			return false, mapRepoError(err)
		}
		next := event
		next.Version = event.Version + 1
		message, err := BuildUpdated(next, filtered, staff, requestID)
		if err != nil {
			return false, err
		}
		outbox = &message
	}

	if stopSale {
		_, err = s.Repo.StopTicketTypeSale(ctx, eventID, ticketTypeID, orgID, event.Version, outbox)
	} else {
		_, err = s.Repo.DeleteTicketType(ctx, eventID, ticketTypeID, orgID, event.Version, outbox)
	}
	if err != nil {
		return false, mapRepoError(err)
	}
	return stopSale, nil
}
