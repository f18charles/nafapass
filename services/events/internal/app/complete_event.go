package app

import (
	"context"
	"time"

	"github.com/f18charles/nafapass/services/events/internal/adapters/postgres"
	"github.com/f18charles/nafapass/services/events/internal/domain"
)

// CompleteDueEvents marks published events past their end time as completed.
func (s *Service) CompleteDueEvents(ctx context.Context, now time.Time) (int, error) {
	return s.Repo.CompleteDueEvents(ctx, now, func(event domain.Event) (*postgres.OutboxMessage, error) {
		next := event
		next.Version = event.Version + 1
		message, err := BuildCompleted(next, "")
		if err != nil {
			return nil, err
		}
		return &message, nil
	})
}
