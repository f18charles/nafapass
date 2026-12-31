package httpapi

import (
	"context"
	"net/http"

	"github.com/prometheus/client_golang/prometheus/promhttp"
)

type Deps struct {
	Ready func(context.Context) error
}

func NewRouter(deps Deps) http.Handler {
	mux := http.NewServeMux()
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
