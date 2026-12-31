package app

import (
	"errors"

	"github.com/f18charles/nafapass/services/events/internal/adapters/postgres"
)

var (
	ErrNotFound    = errors.New("events: not found")
	ErrForbidden   = errors.New("events: forbidden")
	ErrConflict    = errors.New("events: conflict")
	ErrUnavailable = errors.New("events: dependency unavailable")
)

func mapRepoError(err error) error {
	if err == nil {
		return nil
	}
	if errors.Is(err, postgres.ErrNotFound) {
		return ErrNotFound
	}
	if errors.Is(err, postgres.ErrVersionConflict) {
		return errors.Join(ErrConflict, err)
	}
	if errors.Is(err, postgres.ErrStateConflict) {
		return errors.Join(ErrConflict, err)
	}
	return err
}
