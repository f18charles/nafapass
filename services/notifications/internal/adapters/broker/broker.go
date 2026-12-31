package broker

import (
	"context"
	"encoding/json"
	"fmt"
	"log/slog"

	amqp "github.com/rabbitmq/amqp091-go"
)

type Topology struct {
	Exchange      string
	PriorityQueue string
	BulkQueue     string
	DLQExchange   string
	DLQQueue      string
	DLQRoutingKey string
}

type DLQRecord struct {
	DeliveryID string `json:"delivery_id"`
	MessageID  string `json:"message_id"`
	Channel    string `json:"channel"`
	Template   string `json:"template"`
	Reason     string `json:"reason"`
	Attempts   int    `json:"attempts"`
	OccurredAt string `json:"occurred_at"`
}

func Connect(url string, topo Topology) (*amqp.Connection, error) {
	conn, err := amqp.Dial(url)
	if err != nil {
		return nil, fmt.Errorf("connect to RabbitMQ: %w", err)
	}
	if err := declareTopology(conn, topo); err != nil {
		_ = conn.Close()
		return nil, err
	}
	return conn, nil
}

func declareTopology(conn *amqp.Connection, topo Topology) error {
	channel, err := conn.Channel()
	if err != nil {
		return fmt.Errorf("open RabbitMQ channel: %w", err)
	}
	defer channel.Close()

	if err := channel.ExchangeDeclare(topo.Exchange, "topic", true, false, false, false, nil); err != nil {
		return fmt.Errorf("declare exchange %s: %w", topo.Exchange, err)
	}
	if _, err := channel.QueueDeclare(topo.PriorityQueue, true, false, false, false,
		amqp.Table{"x-max-priority": int32(10)}); err != nil {
		return fmt.Errorf("declare priority queue %s: %w", topo.PriorityQueue, err)
	}
	if err := channel.QueueBind(topo.PriorityQueue, "message.requested", topo.Exchange, false, nil); err != nil {
		return fmt.Errorf("bind priority queue: %w", err)
	}
	if _, err := channel.QueueDeclare(topo.BulkQueue, true, false, false, false, nil); err != nil {
		return fmt.Errorf("declare bulk queue %s: %w", topo.BulkQueue, err)
	}
	for _, key := range []string{"event.*", "tickets.issued", "refund.completed"} {
		if err := channel.QueueBind(topo.BulkQueue, key, topo.Exchange, false, nil); err != nil {
			return fmt.Errorf("bind bulk queue to %s: %w", key, err)
		}
	}
	if err := channel.ExchangeDeclare(topo.DLQExchange, "topic", true, false, false, false, nil); err != nil {
		return fmt.Errorf("declare DLQ exchange %s: %w", topo.DLQExchange, err)
	}
	if _, err := channel.QueueDeclare(topo.DLQQueue, true, false, false, false, nil); err != nil {
		return fmt.Errorf("declare DLQ queue %s: %w", topo.DLQQueue, err)
	}
	if err := channel.QueueBind(topo.DLQQueue, topo.DLQRoutingKey, topo.DLQExchange, false, nil); err != nil {
		return fmt.Errorf("bind DLQ queue: %w", err)
	}
	return nil
}

func Healthy(conn *amqp.Connection) bool {
	return conn != nil && !conn.IsClosed()
}

type DLQPublisher struct {
	Conn *amqp.Connection
	Topo Topology
}

func (p DLQPublisher) PublishDLQ(ctx context.Context, record DLQRecord) error {
	return PublishDLQ(ctx, p.Conn, p.Topo, record)
}

func PublishDLQ(ctx context.Context, conn *amqp.Connection, topo Topology, record DLQRecord) error {
	if !Healthy(conn) {
		return fmt.Errorf("rabbitmq connection is closed")
	}
	body, err := json.Marshal(record)
	if err != nil {
		return fmt.Errorf("serialize DLQ record: %w", err)
	}
	channel, err := conn.Channel()
	if err != nil {
		return fmt.Errorf("open DLQ channel: %w", err)
	}
	defer channel.Close()
	if err := channel.Confirm(false); err != nil {
		return fmt.Errorf("enable DLQ confirms: %w", err)
	}
	confirmation, err := channel.PublishWithDeferredConfirmWithContext(
		ctx, topo.DLQExchange, topo.DLQRoutingKey, false, false,
		amqp.Publishing{
			ContentType:  "application/json",
			DeliveryMode: amqp.Persistent,
			Body:         body,
		})
	if err != nil {
		return fmt.Errorf("publish DLQ record: %w", err)
	}
	acked, err := confirmation.WaitContext(ctx)
	if err != nil {
		return fmt.Errorf("wait DLQ confirm: %w", err)
	}
	if !acked {
		return fmt.Errorf("broker did not confirm DLQ record")
	}
	return nil
}

func Consume(ctx context.Context, conn *amqp.Connection, queue string, logger *slog.Logger, handler func(context.Context, []byte) error) error {
	channel, err := conn.Channel()
	if err != nil {
		return fmt.Errorf("open consume channel: %w", err)
	}
	defer channel.Close()
	if err := channel.Qos(1, 0, false); err != nil {
		return fmt.Errorf("set qos: %w", err)
	}
	deliveries, err := channel.Consume(queue, "", false, false, false, false, nil)
	if err != nil {
		return fmt.Errorf("consume %s: %w", queue, err)
	}
	for {
		select {
		case <-ctx.Done():
			return nil
		case delivery, ok := <-deliveries:
			if !ok {
				return fmt.Errorf("consumer channel closed for %s", queue)
			}
			if err := handler(ctx, delivery.Body); err != nil {
				logger.Warn("message handling failed; requeueing", "queue", queue, "error", err)
				_ = delivery.Nack(false, true)
				continue
			}
			_ = delivery.Ack(false)
		}
	}
}
