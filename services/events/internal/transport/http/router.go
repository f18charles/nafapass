package httpapi

import (
	"context"
	"net/http"

	"github.com/f18charles/nafapass/services/events/internal/app"
	"github.com/prometheus/client_golang/prometheus/promhttp"
)

type Deps struct {
	Service *app.Service
	Auth    *AuthVerifier
	Ready   func(context.Context) error
}

func NewRouter(deps Deps) http.Handler {
	mux := http.NewServeMux()
	s := &server{svc: deps.Service, auth: deps.Auth}

	mux.HandleFunc("GET /health/live", live)
	mux.HandleFunc("GET /api/v1/events/health/live", live)
	mux.HandleFunc("GET /health/ready", func(w http.ResponseWriter, r *http.Request) {
		ready(w, r, deps)
	})
	mux.HandleFunc("GET /api/v1/events/health/ready", func(w http.ResponseWriter, r *http.Request) {
		ready(w, r, deps)
	})
	metricsHandler := promhttp.Handler()
	mux.Handle("GET /metrics", metricsHandler)
	mux.Handle("GET /api/v1/events/metrics", metricsHandler)

	mux.HandleFunc("POST /api/v1/events/events", s.createEventHandler)
	mux.HandleFunc("GET /api/v1/events/events", s.listEventsHandler)
	mux.HandleFunc("GET /api/v1/events/events/{event_id}", s.getEventHandler)
	mux.HandleFunc("PATCH /api/v1/events/events/{event_id}", s.updateEventHandler)
	mux.HandleFunc("POST /api/v1/events/events/{event_id}/publish", s.publishEventHandler)
	mux.HandleFunc("POST /api/v1/events/events/{event_id}/cancel", s.cancelEventHandler)
	mux.HandleFunc("GET /api/v1/events/events/{event_id}/ticket-types", s.listPublicTicketTypesHandler)
	mux.HandleFunc("POST /api/v1/events/events/{event_id}/ticket-types", s.addTicketTypeHandler)
	mux.HandleFunc("PATCH /api/v1/events/events/{event_id}/ticket-types/{ticket_type_id}", s.updateTicketTypeHandler)
	mux.HandleFunc("DELETE /api/v1/events/events/{event_id}/ticket-types/{ticket_type_id}", s.removeTicketTypeHandler)
	mux.HandleFunc("POST /api/v1/events/events/{event_id}/staff", s.assignStaffHandler)
	mux.HandleFunc("GET /api/v1/events/events/{event_id}/staff", s.listStaffHandler)
	mux.HandleFunc("DELETE /api/v1/events/events/{event_id}/staff/{user_id}", s.removeStaffHandler)
	mux.HandleFunc("GET /api/v1/events/organiser/events", s.listOrganiserEventsHandler)
	mux.HandleFunc("GET /api/v1/events/organiser/events/{event_id}/stats", s.organiserStatsHandler)

	return WithRequestID(mux)
}

func live(w http.ResponseWriter, _ *http.Request) {
	WriteJSON(w, http.StatusOK, map[string]string{"status": "ok"})
}

func ready(w http.ResponseWriter, r *http.Request, deps Deps) {
	if deps.Ready != nil {
		if err := deps.Ready(r.Context()); err != nil {
			WriteError(w, r, http.StatusServiceUnavailable, "events.unavailable", "service is not ready")
			return
		}
	}
	WriteJSON(w, http.StatusOK, map[string]string{"status": "ready"})
}
