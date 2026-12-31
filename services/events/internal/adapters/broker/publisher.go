package broker

import (
	"context"
	"fmt"

	"github.com/jackc/pgx/v5/pgxpool"
	amqp "github.com/rabbitmq/amqp091-go"
)

type outboxRow struct {
	ID         int64
	RoutingKey string
	Payload    string
	Attempts   int
}

// PublishPendingOnce publishes a batch of unpublished outbox messages.
func PublishPendingOnce(ctx context.Context, pool *pgxpool.Pool, conn *amqp.Connection, exchange string) (int, error) {
	if !Healthy(conn) {
		return 0, fmt.Errorf("rabbitmq connection is closed")
	}
	rows, err := pool.Query(ctx, `
		SELECT id, routing_key, payload::text, attempts
		FROM outbox WHERE published_at IS NULL
		ORDER BY created_at ASC LIMIT 50`)
	if err != nil {
		return 0, fmt.Errorf("read outbox: %w", err)
	}
	var pending []outboxRow
	for rows.Next() {
		var row outboxRow
		if err := rows.Scan(&row.ID, &row.RoutingKey, &row.Payload, &row.Attempts); err != nil {
			rows.Close()
			return 0, err
		}
		pending = append(pending, row)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return 0, err
	}
	if len(pending) == 0 {
		return 0, nil
	}

	channel, err := conn.Channel()
	if err != nil {
		return 0, fmt.Errorf("open publish channel: %w", err)
	}
	defer channel.Close()
	if err := channel.Confirm(false); err != nil {
		return 0, fmt.Errorf("enable publisher confirms: %w", err)
	}

	published := 0
	for _, row := range pending {
		confirmation, err := channel.PublishWithDeferredConfirmWithContext(ctx, exchange, row.RoutingKey,
			false, false, amqp.Publishing{
				ContentType:  "application/json",
				DeliveryMode: amqp.Persistent,
				Body:         []byte(row.Payload),
			})
		if err == nil {
			acked, waitErr := confirmation.WaitContext(ctx)
			if waitErr != nil {
				err = waitErr
			} else if !acked {
				err = fmt.Errorf("broker did not confirm message")
			}
		}
		if err == nil {
			if _, execErr := pool.Exec(ctx,
				"UPDATE outbox SET published_at = now() WHERE id = $1", row.ID); execErr != nil {
				return published, execErr
			}
			published++
			continue
		}
		if _, execErr := pool.Exec(ctx,
			"UPDATE outbox SET attempts = attempts + 1 WHERE id = $1", row.ID); execErr != nil {
			return published, execErr
		}
	}
	return published, nil
}
