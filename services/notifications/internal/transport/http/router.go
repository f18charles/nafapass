package httpapi

import (
	"context"
	"log/slog"
	"net/http"
	"time"

	"github.com/f18charles/nafapass/services/notifications/internal/adapters/postgres"
	"github.com/f18charles/nafapass/services/notifications/internal/domain"
	"github.com/prometheus/client_golang/prometheus/promhttp"
)

type Deps struct {
	Repo   *postgres.Repository
	Ready  func(context.Context) error
	Logger *slog.Logger
}

func NewRouter(deps Deps) http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /health/live", live)
	mux.HandleFunc("GET /api/v1/notifications/health/live", live)
	mux.HandleFunc("GET /health/ready", func(w http.ResponseWriter, r *http.Request) { ready(w, r, deps) })
	mux.HandleFunc("GET /api/v1/notifications/health/ready", func(w http.ResponseWriter, r *http.Request) { ready(w, r, deps) })
	metricsHandler := promhttp.Handler()
	mux.Handle("GET /metrics", metricsHandler)
	mux.Handle("GET /api/v1/notifications/metrics", metricsHandler)
	mux.HandleFunc("GET /api/v1/notifications/deliveries/{delivery_id}", func(w http.ResponseWriter, r *http.Request) {
		deliveryStatus(w, r, deps)
	})
	return WithRequestID(mux, deps.Logger)
}

func live(w http.ResponseWriter, _ *http.Request) {
	WriteJSON(w, http.StatusOK, map[string]string{"status": "ok"})
}

func ready(w http.ResponseWriter, r *http.Request, deps Deps) {
	if deps.Ready != nil {
		if err := deps.Ready(r.Context()); err != nil {
			WriteError(w, r, http.StatusServiceUnavailable, "notifications.unavailable", "service is not ready")
			return
		}
	}
	WriteJSON(w, http.StatusOK, map[string]string{"status": "ok"})
}

type deliveryStatusResponse struct {
	ID                string  `json:"id"`
	Channel           string  `json:"channel"`
	Status            string  `json:"status"`
	Attempts          int     `json:"attempts"`
	Bounced           bool    `json:"bounced"`
	BounceReason      *string `json:"bounce_reason"`
	RecipientRedacted string  `json:"recipient_redacted"`
	CreatedAt         string  `json:"created_at"`
	UpdatedAt         string  `json:"updated_at"`
	NextAttemptAt     *string `json:"next_attempt_at"`
	SentAt            *string `json:"sent_at"`
	ExpiresAt         *string `json:"expires_at"`
}

func deliveryStatus(w http.ResponseWriter, r *http.Request, deps Deps) {
	deliveryID := r.PathValue("delivery_id")
	if !domain.ValidUUID(deliveryID) {
		WriteError(w, r, http.StatusBadRequest, "notifications.invalid_request", "invalid delivery id")
		return
	}
	if deps.Repo == nil {
		WriteError(w, r, http.StatusServiceUnavailable, "notifications.unavailable", "service is not ready")
		return
	}
	delivery, err := deps.Repo.GetDelivery(r.Context(), deliveryID)
	if err != nil {
		slog.Error("delivery status lookup failed", "request_id", RequestIDFrom(r), "error", "database")
		WriteError(w, r, http.StatusInternalServerError, "notifications.internal_error", "internal error")
		return
	}
	if delivery == nil {
		WriteError(w, r, http.StatusNotFound, "notifications.delivery_not_found", "delivery not found")
		return
	}
	WriteJSON(w, http.StatusOK, deliveryStatusResponse{
		ID:                delivery.ID,
		Channel:           delivery.Channel,
		Status:            delivery.Status,
		Attempts:          delivery.Attempts,
		Bounced:           delivery.Status == domain.StatusBounced,
		BounceReason:      delivery.BounceReason,
		RecipientRedacted: domain.RedactRecipient(delivery.Channel, delivery.Recipient),
		CreatedAt:         formatTime(delivery.CreatedAt),
		UpdatedAt:         formatTime(delivery.UpdatedAt),
		NextAttemptAt:     formatTimePtr(delivery.NextAttemptAt),
		SentAt:            formatTimePtr(delivery.SentAt),
		ExpiresAt:         formatTimePtr(delivery.ExpiresAt),
	})
}

func formatTime(value time.Time) string {
	return value.UTC().Format(time.RFC3339)
}

func formatTimePtr(value *time.Time) *string {
	if value == nil {
		return nil
	}
	formatted := formatTime(*value)
	return &formatted
}
