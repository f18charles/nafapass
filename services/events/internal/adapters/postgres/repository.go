package postgres

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/f18charles/nafapass/services/events/internal/domain"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

var (
	ErrNotFound        = errors.New("postgres: not found")
	ErrVersionConflict = errors.New("postgres: version conflict")
	ErrStateConflict   = errors.New("postgres: state conflict")
)

type OutboxMessage struct {
	RoutingKey string
	Payload    []byte
	Headers    []byte
}

type Repository struct {
	pool *pgxpool.Pool
}

func NewRepository(pool *pgxpool.Pool) *Repository {
	return &Repository{pool: pool}
}

func (r *Repository) Pool() *pgxpool.Pool { return r.pool }

const eventColumns = `id::text, org_id::text, name, description, venue_name, timezone,
	starts_at, ends_at, status, per_id_limit, version, created_at, updated_at`

type rowScanner interface {
	Scan(dest ...any) error
}

func scanEvent(row rowScanner) (domain.Event, error) {
	var e domain.Event
	var status string
	err := row.Scan(&e.ID, &e.OrgID, &e.Name, &e.Description, &e.VenueName, &e.Timezone,
		&e.StartsAt, &e.EndsAt, &status, &e.PerIDLimit, &e.Version, &e.CreatedAt, &e.UpdatedAt)
	if err != nil {
		if errors.Is(err, pgx.ErrNoRows) {
			return domain.Event{}, ErrNotFound
		}
		return domain.Event{}, err
	}
	e.Status = domain.EventStatus(status)
	if e.PerIDLimit <= 0 {
		e.PerIDLimit = 4
	}
	return e, nil
}

func (r *Repository) CreateEvent(ctx context.Context, e domain.Event) error {
	if e.PerIDLimit <= 0 {
		e.PerIDLimit = 4
	}
	_, err := r.pool.Exec(ctx, `
		INSERT INTO events (id, org_id, name, description, venue_name, timezone,
			starts_at, ends_at, status, per_id_limit, version, created_at, updated_at)
		VALUES ($1::uuid, $2::uuid, $3, $4, $5, $6, $7, $8, $9, $10, $11, now(), now())`,
		e.ID, e.OrgID, e.Name, e.Description, e.VenueName, e.Timezone,
		e.StartsAt, e.EndsAt, string(e.Status), e.PerIDLimit, e.Version)
	if err != nil {
		return fmt.Errorf("insert event: %w", err)
	}
	return nil
}

func (r *Repository) GetEvent(ctx context.Context, id string) (domain.Event, error) {
	row := r.pool.QueryRow(ctx, "SELECT "+eventColumns+" FROM events WHERE id = $1::uuid", id)
	return scanEvent(row)
}

func (r *Repository) ListEventsForOrg(ctx context.Context, orgID string) ([]domain.Event, error) {
	rows, err := r.pool.Query(ctx,
		"SELECT "+eventColumns+" FROM events WHERE org_id = $1::uuid ORDER BY starts_at DESC, id ASC", orgID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var events []domain.Event
	for rows.Next() {
		event, err := scanEvent(rows)
		if err != nil {
			return nil, err
		}
		events = append(events, event)
	}
	return events, rows.Err()
}

func (r *Repository) ListPublishedEvents(ctx context.Context) ([]domain.Event, error) {
	rows, err := r.pool.Query(ctx,
		"SELECT "+eventColumns+" FROM events WHERE status = 'published' ORDER BY starts_at ASC, id ASC")
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var events []domain.Event
	for rows.Next() {
		event, err := scanEvent(rows)
		if err != nil {
			return nil, err
		}
		events = append(events, event)
	}
	return events, rows.Err()
}

type EventPatch struct {
	Name        *string
	Description *string
	VenueName   *string
	Timezone    *string
	StartsAt    *time.Time
	EndsAt      *time.Time
	PerIDLimit  *int
}

func (r *Repository) UpdateEvent(ctx context.Context, id, orgID string, expectedVersion int64,
	patch EventPatch, outbox *OutboxMessage) (domain.Event, error) {
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return domain.Event{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	row := tx.QueryRow(ctx, `
		UPDATE events SET
			name = COALESCE($4, name),
			description = COALESCE($5, description),
			venue_name = COALESCE($6, venue_name),
			timezone = COALESCE($7, timezone),
			starts_at = COALESCE($8, starts_at),
			ends_at = COALESCE($9, ends_at),
			per_id_limit = COALESCE($10, per_id_limit),
			version = version + 1,
			updated_at = now()
		WHERE id = $1::uuid AND org_id = $2::uuid AND version = $3
		RETURNING `+eventColumns,
		id, orgID, expectedVersion, patch.Name, patch.Description, patch.VenueName,
		patch.Timezone, patch.StartsAt, patch.EndsAt, patch.PerIDLimit)
	event, err := scanEvent(row)
	if err != nil {
		if errors.Is(err, ErrNotFound) {
			return domain.Event{}, ErrVersionConflict
		}
		return domain.Event{}, err
	}
	if err := insertOutbox(ctx, tx, outbox); err != nil {
		return domain.Event{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return domain.Event{}, err
	}
	return event, nil
}

func (r *Repository) ListTicketTypes(ctx context.Context, eventID string) ([]domain.TicketType, error) {
	rows, err := r.pool.Query(ctx, `
		SELECT id::text, event_id::text, name, price_cents, currency_code, capacity,
			on_sale_from, on_sale_to, on_sale, created_at, updated_at
		FROM ticket_types WHERE event_id = $1::uuid ORDER BY created_at ASC, id ASC`, eventID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var ticketTypes []domain.TicketType
	for rows.Next() {
		var t domain.TicketType
		if err := rows.Scan(&t.ID, &t.EventID, &t.Name, &t.PriceCents, &t.CurrencyCode,
			&t.Capacity, &t.OnSaleFrom, &t.OnSaleTo, &t.OnSale, &t.CreatedAt, &t.UpdatedAt); err != nil {
			return nil, err
		}
		ticketTypes = append(ticketTypes, t)
	}
	return ticketTypes, rows.Err()
}

func (r *Repository) GetTicketType(ctx context.Context, eventID, ticketTypeID string) (domain.TicketType, error) {
	var t domain.TicketType
	err := r.pool.QueryRow(ctx, `
		SELECT id::text, event_id::text, name, price_cents, currency_code, capacity,
			on_sale_from, on_sale_to, on_sale, created_at, updated_at
		FROM ticket_types WHERE event_id = $1::uuid AND id = $2::uuid`, eventID, ticketTypeID).
		Scan(&t.ID, &t.EventID, &t.Name, &t.PriceCents, &t.CurrencyCode, &t.Capacity,
			&t.OnSaleFrom, &t.OnSaleTo, &t.OnSale, &t.CreatedAt, &t.UpdatedAt)
	if err != nil {
		if errors.Is(err, pgx.ErrNoRows) {
			return domain.TicketType{}, ErrNotFound
		}
		return domain.TicketType{}, err
	}
	return t, nil
}

func (r *Repository) AddTicketType(ctx context.Context, ticketType domain.TicketType,
	eventID, orgID string, expectedVersion int64, outbox *OutboxMessage) (domain.Event, error) {
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return domain.Event{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	if _, err := tx.Exec(ctx, `
		INSERT INTO ticket_types (id, event_id, name, price_cents, currency_code, capacity,
			on_sale_from, on_sale_to, on_sale, created_at, updated_at)
		VALUES ($1::uuid, $2::uuid, $3, $4, $5, $6, $7, $8, $9, now(), now())`,
		ticketType.ID, ticketType.EventID, ticketType.Name, ticketType.PriceCents,
		ticketType.CurrencyCode, ticketType.Capacity, ticketType.OnSaleFrom,
		ticketType.OnSaleTo, ticketType.OnSale); err != nil {
		return domain.Event{}, fmt.Errorf("insert ticket type: %w", err)
	}
	event, err := bumpEvent(ctx, tx, eventID, orgID, expectedVersion, outbox)
	if err != nil {
		return domain.Event{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return domain.Event{}, err
	}
	return event, nil
}

type TicketTypePatch struct {
	Name         *string
	PriceCents   *int64
	CurrencyCode *string
	Capacity     *int
	OnSaleFrom   *time.Time
	OnSaleTo     *time.Time
	OnSale       *bool
}

func (r *Repository) UpdateTicketType(ctx context.Context, eventID, ticketTypeID string,
	patch TicketTypePatch, orgID string, expectedVersion int64, outbox *OutboxMessage) (domain.Event, error) {
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return domain.Event{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	tag, err := tx.Exec(ctx, `
		UPDATE ticket_types SET
			name = COALESCE($3, name),
			price_cents = COALESCE($4, price_cents),
			currency_code = COALESCE($5, currency_code),
			capacity = COALESCE($6, capacity),
			on_sale_from = COALESCE($7, on_sale_from),
			on_sale_to = COALESCE($8, on_sale_to),
			on_sale = COALESCE($9, on_sale),
			updated_at = now()
		WHERE id = $1::uuid AND event_id = $2::uuid`,
		ticketTypeID, eventID, patch.Name, patch.PriceCents, patch.CurrencyCode,
		patch.Capacity, patch.OnSaleFrom, patch.OnSaleTo, patch.OnSale)
	if err != nil {
		return domain.Event{}, err
	}
	if tag.RowsAffected() == 0 {
		return domain.Event{}, ErrNotFound
	}
	event, err := bumpEvent(ctx, tx, eventID, orgID, expectedVersion, outbox)
	if err != nil {
		return domain.Event{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return domain.Event{}, err
	}
	return event, nil
}

func (r *Repository) StopTicketTypeSale(ctx context.Context, eventID, ticketTypeID, orgID string,
	expectedVersion int64, outbox *OutboxMessage) (domain.Event, error) {
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return domain.Event{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	tag, err := tx.Exec(ctx,
		"UPDATE ticket_types SET on_sale = FALSE, updated_at = now() WHERE id = $1::uuid AND event_id = $2::uuid",
		ticketTypeID, eventID)
	if err != nil {
		return domain.Event{}, err
	}
	if tag.RowsAffected() == 0 {
		return domain.Event{}, ErrNotFound
	}
	event, err := bumpEvent(ctx, tx, eventID, orgID, expectedVersion, outbox)
	if err != nil {
		return domain.Event{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return domain.Event{}, err
	}
	return event, nil
}

func (r *Repository) DeleteTicketType(ctx context.Context, eventID, ticketTypeID, orgID string,
	expectedVersion int64, outbox *OutboxMessage) (domain.Event, error) {
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return domain.Event{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	tag, err := tx.Exec(ctx,
		"DELETE FROM ticket_types WHERE id = $1::uuid AND event_id = $2::uuid", ticketTypeID, eventID)
	if err != nil {
		return domain.Event{}, err
	}
	if tag.RowsAffected() == 0 {
		return domain.Event{}, ErrNotFound
	}
	event, err := bumpEvent(ctx, tx, eventID, orgID, expectedVersion, outbox)
	if err != nil {
		return domain.Event{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return domain.Event{}, err
	}
	return event, nil
}

func (r *Repository) ListStaff(ctx context.Context, eventID string) ([]string, error) {
	rows, err := r.pool.Query(ctx,
		"SELECT user_id::text FROM event_staff WHERE event_id = $1::uuid ORDER BY user_id ASC", eventID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var staff []string
	for rows.Next() {
		var userID string
		if err := rows.Scan(&userID); err != nil {
			return nil, err
		}
		staff = append(staff, userID)
	}
	return staff, rows.Err()
}

func (r *Repository) AssignStaff(ctx context.Context, eventID, orgID, userID, assignedBy string,
	expectedVersion int64, outbox *OutboxMessage) (domain.Event, error) {
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return domain.Event{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	tag, err := tx.Exec(ctx, `
		INSERT INTO event_staff (event_id, user_id, assigned_by)
		VALUES ($1::uuid, $2::uuid, $3::uuid)
		ON CONFLICT (event_id, user_id) DO NOTHING`, eventID, userID, assignedBy)
	if err != nil {
		return domain.Event{}, err
	}
	if tag.RowsAffected() == 0 {
		if err := tx.Commit(ctx); err != nil {
			return domain.Event{}, err
		}
		return r.GetEvent(ctx, eventID)
	}
	event, err := bumpEvent(ctx, tx, eventID, orgID, expectedVersion, outbox)
	if err != nil {
		return domain.Event{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return domain.Event{}, err
	}
	return event, nil
}

func (r *Repository) RemoveStaff(ctx context.Context, eventID, orgID, userID string,
	expectedVersion int64, outbox *OutboxMessage) (domain.Event, error) {
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return domain.Event{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	tag, err := tx.Exec(ctx,
		"DELETE FROM event_staff WHERE event_id = $1::uuid AND user_id = $2::uuid", eventID, userID)
	if err != nil {
		return domain.Event{}, err
	}
	if tag.RowsAffected() == 0 {
		if err := tx.Commit(ctx); err != nil {
			return domain.Event{}, err
		}
		return r.GetEvent(ctx, eventID)
	}
	event, err := bumpEvent(ctx, tx, eventID, orgID, expectedVersion, outbox)
	if err != nil {
		return domain.Event{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return domain.Event{}, err
	}
	return event, nil
}

func (r *Repository) PublishEvent(ctx context.Context, eventID, orgID string, expectedVersion int64,
	outbox *OutboxMessage) (domain.Event, error) {
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return domain.Event{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	row := tx.QueryRow(ctx, `
		UPDATE events SET status = 'published', version = version + 1, updated_at = now()
		WHERE id = $1::uuid AND org_id = $2::uuid AND version = $3 AND status = 'draft'
		RETURNING `+eventColumns, eventID, orgID, expectedVersion)
	event, err := scanEvent(row)
	if err != nil {
		if errors.Is(err, ErrNotFound) {
			return domain.Event{}, ErrStateConflict
		}
		return domain.Event{}, err
	}
	if err := insertOutbox(ctx, tx, outbox); err != nil {
		return domain.Event{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return domain.Event{}, err
	}
	return event, nil
}

func (r *Repository) CancelEvent(ctx context.Context, eventID, orgID string, expectedVersion int64,
	outbox *OutboxMessage) (domain.Event, error) {
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return domain.Event{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	row := tx.QueryRow(ctx, `
		UPDATE events SET status = 'cancelled', version = version + 1, updated_at = now()
		WHERE id = $1::uuid AND org_id = $2::uuid AND version = $3 AND status IN ('draft', 'published')
		RETURNING `+eventColumns, eventID, orgID, expectedVersion)
	event, err := scanEvent(row)
	if err != nil {
		if errors.Is(err, ErrNotFound) {
			return domain.Event{}, ErrStateConflict
		}
		return domain.Event{}, err
	}
	if err := insertOutbox(ctx, tx, outbox); err != nil {
		return domain.Event{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return domain.Event{}, err
	}
	return event, nil
}

func (r *Repository) CompleteDueEvents(ctx context.Context, now time.Time,
	buildOutbox func(domain.Event) (*OutboxMessage, error)) (int, error) {
	rows, err := r.pool.Query(ctx,
		"SELECT "+eventColumns+" FROM events WHERE status = 'published' AND ends_at <= $1 ORDER BY ends_at ASC, id ASC", now)
	if err != nil {
		return 0, err
	}
	var due []domain.Event
	for rows.Next() {
		event, err := scanEvent(rows)
		if err != nil {
			rows.Close()
			return 0, err
		}
		due = append(due, event)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return 0, err
	}
	completed := 0
	for _, candidate := range due {
		tx, err := r.pool.Begin(ctx)
		if err != nil {
			return completed, err
		}
		row := tx.QueryRow(ctx, `
			UPDATE events SET status = 'completed', version = version + 1, updated_at = now()
			WHERE id = $1::uuid AND version = $2 AND status = 'published'
			RETURNING `+eventColumns, candidate.ID, candidate.Version)
		event, err := scanEvent(row)
		if err != nil {
			_ = tx.Rollback(ctx)
			if errors.Is(err, ErrNotFound) {
				continue
			}
			return completed, err
		}
		outbox, err := buildOutbox(event)
		if err != nil {
			_ = tx.Rollback(ctx)
			return completed, err
		}
		if err := insertOutbox(ctx, tx, outbox); err != nil {
			_ = tx.Rollback(ctx)
			return completed, err
		}
		if err := tx.Commit(ctx); err != nil {
			return completed, err
		}
		completed++
	}
	return completed, nil
}

func bumpEvent(ctx context.Context, tx pgx.Tx, eventID, orgID string, expectedVersion int64,
	outbox *OutboxMessage) (domain.Event, error) {
	row := tx.QueryRow(ctx, `
		UPDATE events SET version = version + 1, updated_at = now()
		WHERE id = $1::uuid AND org_id = $2::uuid AND version = $3
		RETURNING `+eventColumns, eventID, orgID, expectedVersion)
	event, err := scanEvent(row)
	if err != nil {
		if errors.Is(err, ErrNotFound) {
			return domain.Event{}, ErrVersionConflict
		}
		return domain.Event{}, err
	}
	if err := insertOutbox(ctx, tx, outbox); err != nil {
		return domain.Event{}, err
	}
	return event, nil
}

func insertOutbox(ctx context.Context, tx pgx.Tx, message *OutboxMessage) error {
	if message == nil {
		return nil
	}
	headers := message.Headers
	if len(headers) == 0 {
		headers = []byte("{}")
	}
	_, err := tx.Exec(ctx, `
		INSERT INTO outbox (routing_key, payload, headers)
		VALUES ($1, $2::jsonb, $3::jsonb)`,
		message.RoutingKey, string(message.Payload), string(headers))
	if err != nil {
		return fmt.Errorf("insert outbox: %w", err)
	}
	return nil
}
