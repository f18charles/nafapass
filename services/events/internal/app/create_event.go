package app

import (
	"context"
	"fmt"
	"time"

	"github.com/f18charles/nafapass/services/events/internal/adapters/postgres"
	"github.com/f18charles/nafapass/services/events/internal/domain"
	"github.com/f18charles/nafapass/services/events/internal/ids"
)

type CreateEventInput struct {
	Name        string
	Description string
	VenueName   string
	Timezone    string
	StartsAt    time.Time
	EndsAt      time.Time
	PerIDLimit  int
}

func (s *Service) CreateEvent(ctx context.Context, orgID string, input CreateEventInput) (domain.Event, error) {
	timezone := input.Timezone
	if timezone == "" {
		timezone = "UTC"
	}
	if err := domain.ValidateEventDraft(input.Name, input.Description, input.VenueName,
		timezone, input.StartsAt, input.EndsAt); err != nil {
		return domain.Event{}, err
	}
	if input.PerIDLimit == 0 {
		input.PerIDLimit = 4
	}
	if input.PerIDLimit < 1 {
		return domain.Event{}, &domain.ValidationError{Message: "per_id_limit must be at least 1"}
	}
	event := domain.Event{
		ID:          ids.New(),
		OrgID:       orgID,
		Name:        input.Name,
		Description: input.Description,
		VenueName:   input.VenueName,
		Timezone:    timezone,
		StartsAt:    input.StartsAt.UTC(),
		EndsAt:      input.EndsAt.UTC(),
		Status:      domain.StatusDraft,
		PerIDLimit:  input.PerIDLimit,
		Version:     1,
	}
	if err := s.Repo.CreateEvent(ctx, event); err != nil {
		return domain.Event{}, err
	}
	return s.Repo.GetEvent(ctx, event.ID)
}

func (s *Service) GetEvent(ctx context.Context, eventID string) (domain.Event, error) {
	event, err := s.Repo.GetEvent(ctx, eventID)
	if err != nil {
		return domain.Event{}, mapRepoError(err)
	}
	return event, nil
}

func (s *Service) ListPublishedEvents(ctx context.Context) ([]domain.Event, error) {
	events, err := s.Repo.ListPublishedEvents(ctx)
	if err != nil {
		return nil, mapRepoError(err)
	}
	return events, nil
}

type EventPatchInput struct {
	Name        *string
	Description *string
	VenueName   *string
	Timezone    *string
	StartsAt    *time.Time
	EndsAt      *time.Time
	PerIDLimit  *int
}

func (s *Service) UpdateEvent(ctx context.Context, orgID, eventID string, expectedVersion int64,
	patch EventPatchInput, requestID string) (domain.Event, error) {
	event, err := s.Repo.GetEvent(ctx, eventID)
	if err != nil {
		return domain.Event{}, mapRepoError(err)
	}
	if event.OrgID != orgID {
		return domain.Event{}, ErrForbidden
	}
	if event.Status == domain.StatusCancelled || event.Status == domain.StatusCompleted {
		return domain.Event{}, fmt.Errorf("%w: event is %s", ErrConflict, event.Status)
	}
	if event.Version != expectedVersion {
		return domain.Event{}, fmt.Errorf("%w: stale event version", ErrConflict)
	}

	next := event
	if patch.Name != nil {
		next.Name = *patch.Name
	}
	if patch.Description != nil {
		next.Description = *patch.Description
	}
	if patch.VenueName != nil {
		next.VenueName = *patch.VenueName
	}
	if patch.Timezone != nil {
		if *patch.Timezone == "" {
			next.Timezone = "UTC"
		} else {
			next.Timezone = *patch.Timezone
		}
	}
	if patch.StartsAt != nil {
		next.StartsAt = patch.StartsAt.UTC()
	}
	if patch.EndsAt != nil {
		next.EndsAt = patch.EndsAt.UTC()
	}
	if patch.PerIDLimit != nil {
		if *patch.PerIDLimit < 1 {
			return domain.Event{}, &domain.ValidationError{Message: "per_id_limit must be at least 1"}
		}
		next.PerIDLimit = *patch.PerIDLimit
	}
	if err := domain.ValidateEventDraft(next.Name, next.Description, next.VenueName,
		next.Timezone, next.StartsAt, next.EndsAt); err != nil {
		return domain.Event{}, err
	}
	next.Version = event.Version + 1

	var outbox *postgres.OutboxMessage
	if event.Status == domain.StatusPublished {
		ticketTypes, err := s.Repo.ListTicketTypes(ctx, eventID)
		if err != nil {
			return domain.Event{}, mapRepoError(err)
		}
		staff, err := s.Repo.ListStaff(ctx, eventID)
		if err != nil {
			return domain.Event{}, mapRepoError(err)
		}
		message, err := BuildUpdated(next, ticketTypes, staff, requestID)
		if err != nil {
			return domain.Event{}, err
		}
		outbox = &message
	}

	repoPatch := postgres.EventPatch{
		Name:        patch.Name,
		Description: patch.Description,
		VenueName:   patch.VenueName,
		Timezone:    patch.Timezone,
		StartsAt:    patch.StartsAt,
		EndsAt:      patch.EndsAt,
		PerIDLimit:  patch.PerIDLimit,
	}
	updated, err := s.Repo.UpdateEvent(ctx, eventID, orgID, event.Version, repoPatch, outbox)
	if err != nil {
		return domain.Event{}, mapRepoError(err)
	}
	return updated, nil
}
