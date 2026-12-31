package broker

import (
	"fmt"

	amqp "github.com/rabbitmq/amqp091-go"
)

// Connect opens a RabbitMQ connection and declares the durable topic exchange.
func Connect(url, exchange string) (*amqp.Connection, error) {
	conn, err := amqp.Dial(url)
	if err != nil {
		return nil, fmt.Errorf("connect to RabbitMQ: %w", err)
	}
	channel, err := conn.Channel()
	if err != nil {
		_ = conn.Close()
		return nil, fmt.Errorf("open RabbitMQ channel: %w", err)
	}
	defer channel.Close()
	if err := channel.ExchangeDeclare(exchange, "topic", true, false, false, false, nil); err != nil {
		_ = conn.Close()
		return nil, fmt.Errorf("declare exchange %s: %w", exchange, err)
	}
	return conn, nil
}

// Healthy reports whether the connection is still open.
func Healthy(conn *amqp.Connection) bool {
	return conn != nil && !conn.IsClosed()
}
