package domain

import "time"

type TicketType struct {
	ID           string
	EventID      string
	Name         string
	PriceCents   int64
	CurrencyCode string
	Capacity     int
	OnSaleFrom   time.Time
	OnSaleTo     time.Time
	OnSale       bool
	CreatedAt    time.Time
	UpdatedAt    time.Time
}

const minimumPaidPriceCents int64 = 10000

// Validate checks ticket type pricing, capacity and sales window.
func (t TicketType) Validate() error {
	if t.Name == "" {
		return invalid("ticket type name is required")
	}
	if t.PriceCents < 0 {
		return invalid("price_cents must not be negative")
	}
	if t.PriceCents > 0 && t.PriceCents < minimumPaidPriceCents {
		return invalid("paid ticket price must be at least 10000 cents")
	}
	if len(t.CurrencyCode) != 3 {
		return invalid("currency_code must be a three-letter code")
	}
	if t.Capacity < 0 {
		return invalid("capacity must not be negative")
	}
	if !t.OnSaleTo.After(t.OnSaleFrom) {
		return invalid("on_sale_to must be after on_sale_from")
	}
	return nil
}

// ValidateCapacityChange checks a proposed capacity against zero.
func ValidateCapacityChange(proposed int) error {
	if proposed < 0 {
		return invalid("proposed capacity must not be negative")
	}
	return nil
}
