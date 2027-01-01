package app

import (
	"context"
	"fmt"

	"github.com/f18charles/nafapass/services/events/internal/adapters/postgres"
	"github.com/f18charles/nafapass/services/events/internal/domain"
)

type OrganiserStats struct {
	EventID            string `json:"event_id"`
	Capacity           int    `json:"capacity"`
	ExpectedGrossCents int64  `json:"expected_gross_cents"`
	TicketsSold        int64  `json:"tickets_sold"`
	GrossCents         int64  `json:"gross_cents"`
	RefundsCents       int64  `json:"refunds_cents"`
	FeesCents          int64  `json:"fees_cents"`
	AdmittedCount      int64  `json:"admitted_count"`
	DeniedCount        int64  `json:"denied_count"`
}

func (s *Service) ListOrganiserEvents(ctx context.Context, orgID string) ([]domain.Event, error) {
	events, err := s.Repo.ListEventsForOrg(ctx, orgID)
	if err != nil {
		return nil, mapRepoError(err)
	}
	return events, nil
}

func (s *Service) RemoveStaff(ctx context.Context, orgID, eventID, userID, requestID string) error {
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
	staff, err := s.Repo.ListStaff(ctx, eventID)
	if err != nil {
		return mapRepoError(err)
	}
	found := false
	nextStaff := make([]string, 0, len(staff))
	for _, existing := range staff {
		if existing == userID {
			found = true
			continue
		}
		nextStaff = append(nextStaff, existing)
	}
	if !found {
		return nil
	}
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
	if _, err := s.Repo.RemoveStaff(ctx, eventID, orgID, userID, event.Version, outbox); err != nil {
		return mapRepoError(err)
	}
	return nil
}

func (s *Service) OrganiserStats(ctx context.Context, orgID, eventID, requestID string) (OrganiserStats, error) {
	event, err := s.Repo.GetEvent(ctx, eventID)
	if err != nil {
		return OrganiserStats{}, mapRepoError(err)
	}
	if event.OrgID != orgID {
		return OrganiserStats{}, ErrForbidden
	}
	ticketTypes, err := s.Repo.ListTicketTypes(ctx, eventID)
	if err != nil {
		return OrganiserStats{}, mapRepoError(err)
	}
	capacity := 0
	var expectedGross int64
	for _, ticketType := range ticketTypes {
		capacity += ticketType.Capacity
		expectedGross += int64(ticketType.Capacity) * ticketType.PriceCents
	}
	if s.Capacity == nil || s.Ticketing == nil {
		return OrganiserStats{}, fmt.Errorf("%w: organiser stats clients are not configured", ErrUnavailable)
	}
	sales, err := s.Capacity.EventSales(ctx, eventID, requestID)
	if err != nil {
		return OrganiserStats{}, fmt.Errorf("%w: booking sales query failed", ErrUnavailable)
	}
	checkins, err := s.Ticketing.EventCheckins(ctx, eventID, requestID)
	if err != nil {
		return OrganiserStats{}, fmt.Errorf("%w: ticketing check-in query failed", ErrUnavailable)
	}
	return OrganiserStats{
		EventID:            event.ID,
		Capacity:           capacity,
		ExpectedGrossCents: expectedGross,
		TicketsSold:        sales.TicketsSold,
		GrossCents:         sales.GrossCents,
		RefundsCents:       sales.RefundsCents,
		FeesCents:          sales.FeesCents,
		AdmittedCount:      checkins.AdmittedCount,
		DeniedCount:        checkins.DeniedCount,
	}, nil
}
