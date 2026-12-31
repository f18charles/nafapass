package app

import (
	"context"
	"fmt"

	"github.com/f18charles/nafapass/services/events/internal/adapters/postgres"
	"github.com/f18charles/nafapass/services/events/internal/domain"
)

func (s *Service) AssignStaff(ctx context.Context, orgID, eventID, userID, assignedBy, requestID string) error {
	event, err := s.Repo.GetEvent(ctx, eventID)
	if err != nil {
		return mapRepoError(err)
	}
	if event.OrgID != orgID {
		return ErrForbidden
	}
	if event.Status == domain.StatusCancelled || event.Status == domain.StatusCompleted {
		return fmt.Errorf("%w: event is %s", ErrConflict, event.Status)
	}
	if s.Identity == nil {
		return fmt.Errorf("%w: identity client is not configured", ErrUnavailable)
	}
	verified, err := s.Identity.VerifyStaff(ctx, orgID, userID, requestID)
	if err != nil {
		return fmt.Errorf("%w: identity verification failed", ErrUnavailable)
	}
	if !verified {
		return &domain.ValidationError{Message: "user is not verified"}
	}
	staff, err := s.Repo.ListStaff(ctx, eventID)
	if err != nil {
		return mapRepoError(err)
	}
	for _, existing := range staff {
		if existing == userID {
			return nil
		}
	}
	nextStaff := append(staff, userID)
	var outbox *postgres.OutboxMessage
	if event.Status == domain.StatusPublished {
		ticketTypes, err := s.Repo.ListTicketTypes(ctx, eventID)
		if err != nil {
			return mapRepoError(err)
		}
		next := event
		next.Version = event.Version + 1
		message, err := BuildUpdated(next, ticketTypes, nextStaff, requestID)
		if err != nil {
			return err
		}
		outbox = &message
	}
	if _, err := s.Repo.AssignStaff(ctx, eventID, orgID, userID, assignedBy, event.Version, outbox); err != nil {
		return mapRepoError(err)
	}
	return nil
}
