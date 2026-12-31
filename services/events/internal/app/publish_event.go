package app

import (
	"context"
	"fmt"

	"github.com/f18charles/nafapass/services/events/internal/domain"
)

func (s *Service) PublishEvent(ctx context.Context, orgID, eventID, requestID string) (domain.Event, error) {
	event, err := s.Repo.GetEvent(ctx, eventID)
	if err != nil {
		return domain.Event{}, mapRepoError(err)
	}
	if event.OrgID != orgID {
		return domain.Event{}, ErrForbidden
	}
	ticketTypes, err := s.Repo.ListTicketTypes(ctx, eventID)
	if err != nil {
		return domain.Event{}, mapRepoError(err)
	}
	if err := mapDomainError(domain.ValidatePublish(event, ticketTypes)); err != nil {
		return domain.Event{}, err
	}
	if s.Identity == nil {
		return domain.Event{}, fmt.Errorf("%w: identity client is not configured", ErrUnavailable)
	}
	approved, err := s.Identity.CheckOrganiserApproval(ctx, orgID, requestID)
	if err != nil {
		return domain.Event{}, fmt.Errorf("%w: identity approval check failed", ErrUnavailable)
	}
	if !approved {
		return domain.Event{}, fmt.Errorf("%w: organiser is not approved", ErrConflict)
	}
	if !domain.IsFree(ticketTypes) {
		if s.Billing == nil {
			return domain.Event{}, fmt.Errorf("%w: billing client is not configured", ErrUnavailable)
		}
		cleared, err := s.Billing.CheckDepositCleared(ctx, eventID, requestID)
		if err != nil {
			return domain.Event{}, fmt.Errorf("%w: billing deposit check failed", ErrUnavailable)
		}
		if !cleared {
			return domain.Event{}, fmt.Errorf("%w: deposit is not cleared", ErrConflict)
		}
	}
	staff, err := s.Repo.ListStaff(ctx, eventID)
	if err != nil {
		return domain.Event{}, mapRepoError(err)
	}
	next := event
	next.Version = event.Version + 1
	message, err := BuildPublished(next, ticketTypes, staff, requestID)
	if err != nil {
		return domain.Event{}, err
	}
	published, err := s.Repo.PublishEvent(ctx, eventID, orgID, event.Version, &message)
	if err != nil {
		return domain.Event{}, mapRepoError(err)
	}
	return published, nil
}

func (s *Service) CancelEvent(ctx context.Context, orgID, eventID, reason, requestID string) (domain.Event, error) {
	event, err := s.Repo.GetEvent(ctx, eventID)
	if err != nil {
		return domain.Event{}, mapRepoError(err)
	}
	if event.OrgID != orgID {
		return domain.Event{}, ErrForbidden
	}
	if err := mapDomainError(domain.CanCancel(event.Status)); err != nil {
		return domain.Event{}, err
	}
	if reason == "" {
		reason = "event cancelled by organiser"
	}
	next := event
	next.Version = event.Version + 1
	message, err := BuildCancelled(next, reason, requestID)
	if err != nil {
		return domain.Event{}, err
	}
	cancelled, err := s.Repo.CancelEvent(ctx, eventID, orgID, event.Version, &message)
	if err != nil {
		return domain.Event{}, mapRepoError(err)
	}
	return cancelled, nil
}
