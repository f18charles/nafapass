package postgres

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"io/fs"
	"sort"
	"strings"
	"time"

	"github.com/f18charles/nafapass/services/notifications/internal/domain"
	"github.com/f18charles/nafapass/services/notifications/migrations"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
	"github.com/jackc/pgx/v5/pgxpool"
)

type Querier interface {
	Exec(ctx context.Context, sql string, arguments ...any) (pgconn.CommandTag, error)
	Query(ctx context.Context, sql string, args ...any) (pgx.Rows, error)
	QueryRow(ctx context.Context, sql string, args ...any) pgx.Row
}

type Repository struct {
	pool *pgxpool.Pool
}

func Connect(ctx context.Context, databaseURL string) (*pgxpool.Pool, error) {
	cfg, err := pgxpool.ParseConfig(databaseURL)
	if err != nil {
		return nil, fmt.Errorf("parse database url: %w", err)
	}
	cfg.MaxConns = 20
	cfg.AfterConnect = func(ctx context.Context, conn *pgx.Conn) error {
		_, err := conn.Exec(ctx, "SET search_path TO notifications")
		return err
	}
	pool, err := pgxpool.NewWithConfig(ctx, cfg)
	if err != nil {
		return nil, fmt.Errorf("connect to PostgreSQL: %w", err)
	}
	return pool, nil
}

func Migrate(ctx context.Context, pool *pgxpool.Pool) error {
	if _, err := pool.Exec(ctx, `
		CREATE TABLE IF NOT EXISTS schema_migrations (
			version TEXT PRIMARY KEY,
			applied_at TIMESTAMPTZ NOT NULL DEFAULT now()
		)`); err != nil {
		return fmt.Errorf("create schema_migrations: %w", err)
	}
	entries, err := fs.ReadDir(migrations.FS, ".")
	if err != nil {
		return fmt.Errorf("read migrations: %w", err)
	}
	var names []string
	for _, entry := range entries {
		if !entry.IsDir() && strings.HasSuffix(entry.Name(), ".sql") {
			names = append(names, entry.Name())
		}
	}
	sort.Strings(names)
	for _, name := range names {
		var applied bool
		if err := pool.QueryRow(ctx,
			"SELECT EXISTS (SELECT 1 FROM schema_migrations WHERE version = $1)", name,
		).Scan(&applied); err != nil {
			return fmt.Errorf("check migration %s: %w", name, err)
		}
		if applied {
			continue
		}
		body, err := migrations.FS.ReadFile(name)
		if err != nil {
			return fmt.Errorf("read migration %s: %w", name, err)
		}
		tx, err := pool.Begin(ctx)
		if err != nil {
			return fmt.Errorf("begin migration %s: %w", name, err)
		}
		if _, err := tx.Exec(ctx, string(body)); err != nil {
			_ = tx.Rollback(ctx)
			return fmt.Errorf("apply migration %s: %w", name, err)
		}
		if _, err := tx.Exec(ctx, "INSERT INTO schema_migrations (version) VALUES ($1)", name); err != nil {
			_ = tx.Rollback(ctx)
			return fmt.Errorf("record migration %s: %w", name, err)
		}
		if err := tx.Commit(ctx); err != nil {
			return fmt.Errorf("commit migration %s: %w", name, err)
		}
	}
	return nil
}

func Ping(ctx context.Context, pool *pgxpool.Pool) error {
	ctx, cancel := context.WithTimeout(ctx, 2*time.Second)
	defer cancel()
	var one int
	return pool.QueryRow(ctx, "SELECT 1").Scan(&one)
}

func NewRepository(pool *pgxpool.Pool) *Repository {
	return &Repository{pool: pool}
}

func (r *Repository) Begin(ctx context.Context) (pgx.Tx, error) {
	return r.pool.Begin(ctx)
}

func (r *Repository) InsertInbox(ctx context.Context, tx pgx.Tx, messageID, consumer string) (bool, error) {
	tag, err := tx.Exec(ctx, `
		INSERT INTO inbox (message_id, consumer) VALUES ($1::uuid, $2)
		ON CONFLICT (message_id) DO NOTHING`, messageID, consumer)
	if err != nil {
		return false, err
	}
	return tag.RowsAffected() > 0, nil
}

func (r *Repository) InsertDelivery(ctx context.Context, tx pgx.Tx, delivery domain.Delivery) error {
	_, err := tx.Exec(ctx, `
		INSERT INTO deliveries (
			id, message_id, channel, template, recipient, payload, status, priority,
			attempts, expires_at, next_attempt_at, created_at, updated_at
		) VALUES (
			$1::uuid, $2::uuid, $3, $4, $5, $6::jsonb, $7, $8,
			$9, $10, $11, $12, $13
		)`,
		delivery.ID, delivery.MessageID, delivery.Channel, delivery.Template,
		delivery.Recipient, string(delivery.Payload), delivery.Status, delivery.Priority,
		delivery.Attempts, delivery.ExpiresAt, delivery.NextAttemptAt,
		delivery.CreatedAt, delivery.UpdatedAt)
	return err
}

func (r *Repository) UpsertRecipientLink(ctx context.Context, tx pgx.Tx, link domain.RecipientLink) error {
	_, err := tx.Exec(ctx, `
		INSERT INTO recipient_links (order_id, event_id, email, phone, updated_at)
		VALUES ($1::uuid, NULLIF($2, '')::uuid, $3, $4, now())
		ON CONFLICT (order_id) DO UPDATE SET
			event_id = COALESCE(EXCLUDED.event_id, recipient_links.event_id),
			email = COALESCE(NULLIF(EXCLUDED.email, ''), recipient_links.email),
			phone = COALESCE(NULLIF(EXCLUDED.phone, ''), recipient_links.phone),
			updated_at = now()`,
		link.OrderID, link.EventID, link.Email, link.Phone)
	return err
}

func (r *Repository) RecipientLinksByEvent(ctx context.Context, eventID string) ([]domain.RecipientLink, error) {
	rows, err := r.pool.Query(ctx, `
		SELECT order_id::text, COALESCE(event_id::text, ''), email, phone
		FROM recipient_links WHERE event_id = $1::uuid ORDER BY order_id`, eventID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	return scanRecipientLinks(rows)
}

func (r *Repository) RecipientLinksByOrder(ctx context.Context, orderID string) ([]domain.RecipientLink, error) {
	rows, err := r.pool.Query(ctx, `
		SELECT order_id::text, COALESCE(event_id::text, ''), email, phone
		FROM recipient_links WHERE order_id = $1::uuid`, orderID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	return scanRecipientLinks(rows)
}

func scanRecipientLinks(rows pgx.Rows) ([]domain.RecipientLink, error) {
	var links []domain.RecipientLink
	for rows.Next() {
		var link domain.RecipientLink
		if err := rows.Scan(&link.OrderID, &link.EventID, &link.Email, &link.Phone); err != nil {
			return nil, err
		}
		links = append(links, link)
	}
	return links, rows.Err()
}

const deliveryColumns = `
	id::text, message_id::text, channel, template, recipient, payload::text, status,
	priority, attempts, bounce_reason, bounce_at, expires_at, next_attempt_at,
	sent_at, last_error, created_at, updated_at`

func (r *Repository) DueDeliveries(ctx context.Context, now time.Time, priority bool, limit int) ([]domain.Delivery, error) {
	rows, err := r.pool.Query(ctx, `
		SELECT `+deliveryColumns+`
		FROM deliveries
		WHERE status IN ('pending', 'failed')
		  AND priority = $1
		  AND COALESCE(next_attempt_at, created_at) <= $2
		ORDER BY created_at ASC
		LIMIT $3`, priority, now, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []domain.Delivery
	for rows.Next() {
		delivery, err := scanDelivery(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, delivery)
	}
	return out, rows.Err()
}

func (r *Repository) GetDelivery(ctx context.Context, id string) (*domain.Delivery, error) {
	row := r.pool.QueryRow(ctx, `SELECT `+deliveryColumns+` FROM deliveries WHERE id = $1::uuid`, id)
	delivery, err := scanDelivery(row)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	return &delivery, nil
}

type scanner interface {
	Scan(dest ...any) error
}

func scanDelivery(s scanner) (domain.Delivery, error) {
	var d domain.Delivery
	var payload string
	var bounceReason sql.NullString
	var bounceAt, expiresAt, nextAttemptAt, sentAt sql.NullTime
	var lastError sql.NullString
	err := s.Scan(
		&d.ID, &d.MessageID, &d.Channel, &d.Template, &d.Recipient, &payload, &d.Status,
		&d.Priority, &d.Attempts, &bounceReason, &bounceAt, &expiresAt, &nextAttemptAt,
		&sentAt, &lastError, &d.CreatedAt, &d.UpdatedAt)
	if err != nil {
		return d, err
	}
	d.Payload = []byte(payload)
	d.BounceReason = nullStringPtr(bounceReason)
	d.BounceAt = nullTimePtr(bounceAt)
	d.ExpiresAt = nullTimePtr(expiresAt)
	d.NextAttemptAt = nullTimePtr(nextAttemptAt)
	d.SentAt = nullTimePtr(sentAt)
	d.LastError = nullStringPtr(lastError)
	return d, nil
}

func nullStringPtr(v sql.NullString) *string {
	if !v.Valid {
		return nil
	}
	s := v.String
	return &s
}

func nullTimePtr(v sql.NullTime) *time.Time {
	if !v.Valid {
		return nil
	}
	t := v.Time.UTC()
	return &t
}

func (r *Repository) MarkSent(ctx context.Context, id string, attempts int, now time.Time) error {
	_, err := r.pool.Exec(ctx, `
		UPDATE deliveries
		SET status = 'sent', attempts = $2, sent_at = $3, next_attempt_at = NULL,
		    last_error = NULL, updated_at = $3
		WHERE id = $1::uuid`, id, attempts, now)
	return err
}

func (r *Repository) MarkBounced(ctx context.Context, id string, attempts int, reason string, now time.Time) error {
	_, err := r.pool.Exec(ctx, `
		UPDATE deliveries
		SET status = 'bounced', attempts = $2, bounce_reason = $3, bounce_at = $4,
		    next_attempt_at = NULL, last_error = $3, updated_at = $4
		WHERE id = $1::uuid`, id, attempts, reason, now)
	return err
}

func (r *Repository) MarkFailed(ctx context.Context, id string, attempts int, code string, next time.Time, now time.Time) error {
	_, err := r.pool.Exec(ctx, `
		UPDATE deliveries
		SET status = 'failed', attempts = $2, last_error = $3, next_attempt_at = $4, updated_at = $5
		WHERE id = $1::uuid`, id, attempts, code, next, now)
	return err
}

func (r *Repository) MarkDLQ(ctx context.Context, id string, attempts int, code string, now time.Time) error {
	_, err := r.pool.Exec(ctx, `
		UPDATE deliveries
		SET status = 'dlq', attempts = $2, last_error = $3, next_attempt_at = NULL, updated_at = $4
		WHERE id = $1::uuid`, id, attempts, code, now)
	return err
}

func (r *Repository) MarkExpired(ctx context.Context, id string, now time.Time) error {
	_, err := r.pool.Exec(ctx, `
		UPDATE deliveries
		SET status = 'expired', next_attempt_at = NULL, updated_at = $2
		WHERE id = $1::uuid`, id, now)
	return err
}
