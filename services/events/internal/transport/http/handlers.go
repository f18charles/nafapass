package httpapi

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"strings"
	"time"

	"github.com/f18charles/nafapass/services/events/internal/app"
	"github.com/f18charles/nafapass/services/events/internal/domain"
)

type server struct {
	svc  *app.Service
	auth *AuthVerifier
}

func (s *server) requireAuth(w http.ResponseWriter, r *http.Request) (AuthContext, bool) {
	auth, err := s.auth.authenticate(r)
	if err != nil {
		WriteError(w, r, http.StatusUnauthorized, "events.unauthenticated", "missing or invalid bearer token")
		return AuthContext{}, false
	}
	return auth, true
}

func writeServiceError(w http.ResponseWriter, r *http.Request, err error) {
	var validation *domain.ValidationError
	switch {
	case errors.As(err, &validation):
		WriteError(w, r, http.StatusBadRequest, "events.invalid_request", validation.Message)
	case errors.Is(err, app.ErrNotFound):
		WriteError(w, r, http.StatusNotFound, "events.not_found", "event not found")
	case errors.Is(err, app.ErrForbidden):
		WriteError(w, r, http.StatusForbidden, "events.forbidden", "not allowed to access this event")
	case errors.Is(err, app.ErrConflict):
		WriteError(w, r, http.StatusConflict, "events.conflict", err.Error())
	case errors.Is(err, app.ErrUnavailable):
		WriteError(w, r, http.StatusServiceUnavailable, "events.unavailable", "dependency unavailable; retry later")
	default:
		slog.Error("unhandled events error", "error", err, "request_id", RequestIDFrom(r))
		WriteError(w, r, http.StatusInternalServerError, "events.internal_error", "internal error")
	}
}

func decodeJSON(r *http.Request, out any) error {
	decoder := json.NewDecoder(io.LimitReader(r.Body, 1<<20))
	if err := decoder.Decode(out); err != nil {
		return err
	}
	return nil
}

func parseTime(value string) (time.Time, error) {
	parsed, err := time.Parse(time.RFC3339, value)
	if err != nil {
		return time.Time{}, errors.New("time must be ISO-8601 UTC with time zone")
	}
	return parsed.UTC(), nil
}

func formatTime(value time.Time) string {
	return value.UTC().Format(time.RFC3339)
}

type eventResponse struct {
	ID                 string `json:"id"`
	Name               string `json:"name"`
	Description        string `json:"description"`
	VenueName          string `json:"venue_name"`
	Timezone           string `json:"timezone"`
	Status             string `json:"status"`
	PerIDLimit         int    `json:"per_id_limit"`
	Version            int64  `json:"version"`
	StartsAt           string `json:"starts_at"`
	EndsAt             string `json:"ends_at"`
	StartingPriceCents *int64 `json:"starting_price_cents,omitempty"`
	CurrencyCode       string `json:"currency_code,omitempty"`
	SoldOut            *bool  `json:"sold_out,omitempty"`
}

func toEventResponse(event domain.Event) eventResponse {
	limit := event.PerIDLimit
	if limit <= 0 {
		limit = 4
	}
	return eventResponse{
		ID:          event.ID,
		Name:        event.Name,
		Description: event.Description,
		VenueName:   event.VenueName,
		Timezone:    event.Timezone,
		Status:      string(event.Status),
		PerIDLimit:  limit,
		Version:     event.Version,
		StartsAt:    formatTime(event.StartsAt),
		EndsAt:      formatTime(event.EndsAt),
	}
}

type ticketTypeResponse struct {
	ID           string `json:"id"`
	Name         string `json:"name"`
	PriceCents   int64  `json:"price_cents"`
	CurrencyCode string `json:"currency_code"`
	Capacity     int    `json:"capacity"`
	OnSaleFrom   string `json:"on_sale_from"`
	OnSaleTo     string `json:"on_sale_to"`
	OnSale       bool   `json:"on_sale"`
}

func toTicketTypeResponse(ticketType domain.TicketType) ticketTypeResponse {
	return ticketTypeResponse{
		ID:           ticketType.ID,
		Name:         ticketType.Name,
		PriceCents:   ticketType.PriceCents,
		CurrencyCode: ticketType.CurrencyCode,
		Capacity:     ticketType.Capacity,
		OnSaleFrom:   formatTime(ticketType.OnSaleFrom),
		OnSaleTo:     formatTime(ticketType.OnSaleTo),
		OnSale:       ticketType.OnSale,
	}
}

type createEventRequest struct {
	Name        string `json:"name"`
	Description string `json:"description"`
	VenueName   string `json:"venue_name"`
	Timezone    string `json:"timezone"`
	StartsAt    string `json:"starts_at"`
	EndsAt      string `json:"ends_at"`
	PerIDLimit  int    `json:"per_id_limit"`
}

func (s *server) createEventHandler(w http.ResponseWriter, r *http.Request) {
	auth, ok := s.requireAuth(w, r)
	if !ok {
		return
	}
	var request createEventRequest
	if err := decodeJSON(r, &request); err != nil {
		WriteError(w, r, http.StatusBadRequest, "events.invalid_request", err.Error())
		return
	}
	startsAt, err := parseTime(request.StartsAt)
	if err != nil {
		WriteError(w, r, http.StatusBadRequest, "events.invalid_request", "starts_at: "+err.Error())
		return
	}
	endsAt, err := parseTime(request.EndsAt)
	if err != nil {
		WriteError(w, r, http.StatusBadRequest, "events.invalid_request", "ends_at: "+err.Error())
		return
	}
	event, err := s.svc.CreateEvent(r.Context(), auth.OrgID, app.CreateEventInput{
		Name:        request.Name,
		Description: request.Description,
		VenueName:   request.VenueName,
		Timezone:    request.Timezone,
		StartsAt:    startsAt,
		EndsAt:      endsAt,
		PerIDLimit:  request.PerIDLimit,
	})
	if err != nil {
		writeServiceError(w, r, err)
		return
	}
	WriteJSON(w, http.StatusCreated, toEventResponse(event))
}

func (s *server) listEventsHandler(w http.ResponseWriter, r *http.Request) {
	events, err := s.svc.ListPublishedEvents(r.Context())
	if err != nil {
		writeServiceError(w, r, err)
		return
	}
	query := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("q")))
	items := make([]eventResponse, 0, len(events))
	for _, event := range events {
		if query != "" &&
			!strings.Contains(strings.ToLower(event.Name), query) &&
			!strings.Contains(strings.ToLower(event.VenueName), query) {
			continue
		}
		response := toEventResponse(event)
		ticketTypes, err := s.publicTicketTypes(r.Context(), event, RequestIDFrom(r))
		if err != nil {
			writeServiceError(w, r, err)
			return
		}
		if len(ticketTypes) > 0 {
			minPrice := ticketTypes[0].PriceCents
			for _, ticketType := range ticketTypes[1:] {
				if ticketType.PriceCents < minPrice {
					minPrice = ticketType.PriceCents
				}
			}
			response.StartingPriceCents = &minPrice
			response.CurrencyCode = ticketTypes[0].CurrencyCode
			soldOut := true
			hasOnSale := false
			for _, ticketType := range ticketTypes {
				if !ticketType.OnSale {
					continue
				}
				hasOnSale = true
				if ticketType.Remaining > 0 {
					soldOut = false
				}
			}
			if !hasOnSale {
				soldOut = false
			}
			response.SoldOut = &soldOut
		}
		items = append(items, response)
	}
	WriteJSON(w, http.StatusOK, map[string]any{"items": items})
}

func (s *server) getEventHandler(w http.ResponseWriter, r *http.Request) {
	eventID := r.PathValue("event_id")
	event, err := s.svc.GetEvent(r.Context(), eventID)
	if err != nil {
		writeServiceError(w, r, err)
		return
	}
	if event.Status == domain.StatusDraft {
		auth, ok := s.requireAuth(w, r)
		if !ok {
			return
		}
		if auth.OrgID != event.OrgID {
			WriteError(w, r, http.StatusForbidden, "events.forbidden", "not allowed to access this event")
			return
		}
	}
	WriteJSON(w, http.StatusOK, toEventResponse(event))
}

type updateEventRequest struct {
	Version     *int64  `json:"version"`
	Name        *string `json:"name"`
	Description *string `json:"description"`
	VenueName   *string `json:"venue_name"`
	Timezone    *string `json:"timezone"`
	StartsAt    *string `json:"starts_at"`
	EndsAt      *string `json:"ends_at"`
	PerIDLimit  *int    `json:"per_id_limit"`
}

func (s *server) updateEventHandler(w http.ResponseWriter, r *http.Request) {
	auth, ok := s.requireAuth(w, r)
	if !ok {
		return
	}
	var request updateEventRequest
	if err := decodeJSON(r, &request); err != nil {
		WriteError(w, r, http.StatusBadRequest, "events.invalid_request", err.Error())
		return
	}
	if request.Version == nil {
		WriteError(w, r, http.StatusBadRequest, "events.invalid_request", "version is required")
		return
	}
	patch := app.EventPatchInput{
		Name:        request.Name,
		Description: request.Description,
		VenueName:   request.VenueName,
		Timezone:    request.Timezone,
		PerIDLimit:  request.PerIDLimit,
	}
	if request.StartsAt != nil {
		parsed, err := parseTime(*request.StartsAt)
		if err != nil {
			WriteError(w, r, http.StatusBadRequest, "events.invalid_request", "starts_at: "+err.Error())
			return
		}
		patch.StartsAt = &parsed
	}
	if request.EndsAt != nil {
		parsed, err := parseTime(*request.EndsAt)
		if err != nil {
			WriteError(w, r, http.StatusBadRequest, "events.invalid_request", "ends_at: "+err.Error())
			return
		}
		patch.EndsAt = &parsed
	}
	event, err := s.svc.UpdateEvent(r.Context(), auth.OrgID, r.PathValue("event_id"),
		*request.Version, patch, RequestIDFrom(r))
	if err != nil {
		writeServiceError(w, r, err)
		return
	}
	WriteJSON(w, http.StatusOK, toEventResponse(event))
}

func (s *server) publishEventHandler(w http.ResponseWriter, r *http.Request) {
	auth, ok := s.requireAuth(w, r)
	if !ok {
		return
	}
	event, err := s.svc.PublishEvent(r.Context(), auth.OrgID, r.PathValue("event_id"), RequestIDFrom(r))
	if err != nil {
		writeServiceError(w, r, err)
		return
	}
	WriteJSON(w, http.StatusOK, toEventResponse(event))
}

type cancelEventRequest struct {
	Reason string `json:"reason"`
}

func (s *server) cancelEventHandler(w http.ResponseWriter, r *http.Request) {
	auth, ok := s.requireAuth(w, r)
	if !ok {
		return
	}
	var request cancelEventRequest
	if err := decodeJSON(r, &request); err != nil && !errors.Is(err, io.EOF) {
		WriteError(w, r, http.StatusBadRequest, "events.invalid_request", err.Error())
		return
	}
	event, err := s.svc.CancelEvent(r.Context(), auth.OrgID, r.PathValue("event_id"),
		request.Reason, RequestIDFrom(r))
	if err != nil {
		writeServiceError(w, r, err)
		return
	}
	WriteJSON(w, http.StatusOK, toEventResponse(event))
}

type publicTicketTypeResponse struct {
	ID           string `json:"id"`
	Name         string `json:"name"`
	PriceCents   int64  `json:"price_cents"`
	CurrencyCode string `json:"currency_code"`
	Capacity     int    `json:"capacity"`
	Remaining    int    `json:"remaining"`
	OnSale       bool   `json:"on_sale"`
	OnSaleFrom   string `json:"on_sale_from"`
	OnSaleTo     string `json:"on_sale_to"`
}

func (s *server) publicTicketTypes(ctx context.Context, event domain.Event, requestID string) ([]publicTicketTypeResponse, error) {
	ticketTypes, err := s.svc.Repo.ListTicketTypes(ctx, event.ID)
	if err != nil {
		return nil, err
	}
	items := make([]publicTicketTypeResponse, 0, len(ticketTypes))
	for _, ticketType := range ticketTypes {
		remaining := ticketType.Capacity
		if s.svc.Capacity != nil {
			capacity, err := s.svc.Capacity.CheckCapacity(ctx, app.CapacityRequest{
				EventID:          event.ID,
				TicketTypeID:     ticketType.ID,
				ProposedCapacity: ticketType.Capacity,
				RequestID:        requestID,
			})
			if err != nil {
				return nil, app.ErrUnavailable
			}
			remaining = ticketType.Capacity - capacity.CurrentSold - capacity.CurrentHeld
			if remaining < 0 {
				remaining = 0
			}
		}
		items = append(items, publicTicketTypeResponse{
			ID:           ticketType.ID,
			Name:         ticketType.Name,
			PriceCents:   ticketType.PriceCents,
			CurrencyCode: ticketType.CurrencyCode,
			Capacity:     ticketType.Capacity,
			Remaining:    remaining,
			OnSale:       ticketType.OnSale,
			OnSaleFrom:   formatTime(ticketType.OnSaleFrom),
			OnSaleTo:     formatTime(ticketType.OnSaleTo),
		})
	}
	return items, nil
}

func (s *server) listPublicTicketTypesHandler(w http.ResponseWriter, r *http.Request) {
	event, err := s.svc.GetEvent(r.Context(), r.PathValue("event_id"))
	if err != nil {
		writeServiceError(w, r, err)
		return
	}
	if event.Status != domain.StatusPublished {
		WriteError(w, r, http.StatusNotFound, "events.not_found", "event not found")
		return
	}
	items, err := s.publicTicketTypes(r.Context(), event, RequestIDFrom(r))
	if err != nil {
		writeServiceError(w, r, err)
		return
	}
	WriteJSON(w, http.StatusOK, map[string]any{"items": items})
}

type addTicketTypeRequest struct {
	Name         string `json:"name"`
	PriceCents   int64  `json:"price_cents"`
	CurrencyCode string `json:"currency_code"`
	Capacity     int    `json:"capacity"`
	OnSaleFrom   string `json:"on_sale_from"`
	OnSaleTo     string `json:"on_sale_to"`
	OnSale       *bool  `json:"on_sale"`
}

func (s *server) addTicketTypeHandler(w http.ResponseWriter, r *http.Request) {
	auth, ok := s.requireAuth(w, r)
	if !ok {
		return
	}
	var request addTicketTypeRequest
	if err := decodeJSON(r, &request); err != nil {
		WriteError(w, r, http.StatusBadRequest, "events.invalid_request", err.Error())
		return
	}
	onSaleFrom, err := parseTime(request.OnSaleFrom)
	if err != nil {
		WriteError(w, r, http.StatusBadRequest, "events.invalid_request", "on_sale_from: "+err.Error())
		return
	}
	onSaleTo, err := parseTime(request.OnSaleTo)
	if err != nil {
		WriteError(w, r, http.StatusBadRequest, "events.invalid_request", "on_sale_to: "+err.Error())
		return
	}
	onSale := true
	if request.OnSale != nil {
		onSale = *request.OnSale
	}
	ticketType, err := s.svc.AddTicketType(r.Context(), auth.OrgID, r.PathValue("event_id"),
		app.AddTicketTypeInput{
			Name:         request.Name,
			PriceCents:   request.PriceCents,
			CurrencyCode: request.CurrencyCode,
			Capacity:     request.Capacity,
			OnSaleFrom:   onSaleFrom,
			OnSaleTo:     onSaleTo,
			OnSale:       onSale,
		}, RequestIDFrom(r))
	if err != nil {
		writeServiceError(w, r, err)
		return
	}
	WriteJSON(w, http.StatusCreated, toTicketTypeResponse(ticketType))
}

type updateTicketTypeRequest struct {
	Name         *string `json:"name"`
	PriceCents   *int64  `json:"price_cents"`
	CurrencyCode *string `json:"currency_code"`
	Capacity     *int    `json:"capacity"`
	OnSaleFrom   *string `json:"on_sale_from"`
	OnSaleTo     *string `json:"on_sale_to"`
	OnSale       *bool   `json:"on_sale"`
}

func (s *server) updateTicketTypeHandler(w http.ResponseWriter, r *http.Request) {
	auth, ok := s.requireAuth(w, r)
	if !ok {
		return
	}
	var request updateTicketTypeRequest
	if err := decodeJSON(r, &request); err != nil {
		WriteError(w, r, http.StatusBadRequest, "events.invalid_request", err.Error())
		return
	}
	patch := app.UpdateTicketTypeInput{
		Name:         request.Name,
		PriceCents:   request.PriceCents,
		CurrencyCode: request.CurrencyCode,
		Capacity:     request.Capacity,
		OnSale:       request.OnSale,
	}
	if request.OnSaleFrom != nil {
		parsed, err := parseTime(*request.OnSaleFrom)
		if err != nil {
			WriteError(w, r, http.StatusBadRequest, "events.invalid_request", "on_sale_from: "+err.Error())
			return
		}
		patch.OnSaleFrom = &parsed
	}
	if request.OnSaleTo != nil {
		parsed, err := parseTime(*request.OnSaleTo)
		if err != nil {
			WriteError(w, r, http.StatusBadRequest, "events.invalid_request", "on_sale_to: "+err.Error())
			return
		}
		patch.OnSaleTo = &parsed
	}
	ticketType, err := s.svc.UpdateTicketType(r.Context(), auth.OrgID, r.PathValue("event_id"),
		r.PathValue("ticket_type_id"), patch, RequestIDFrom(r))
	if err != nil {
		writeServiceError(w, r, err)
		return
	}
	WriteJSON(w, http.StatusOK, toTicketTypeResponse(ticketType))
}

func (s *server) removeTicketTypeHandler(w http.ResponseWriter, r *http.Request) {
	auth, ok := s.requireAuth(w, r)
	if !ok {
		return
	}
	if _, err := s.svc.RemoveTicketType(r.Context(), auth.OrgID, r.PathValue("event_id"),
		r.PathValue("ticket_type_id"), RequestIDFrom(r)); err != nil {
		writeServiceError(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

type assignStaffRequest struct {
	UserID string `json:"user_id"`
}

func (s *server) listStaffHandler(w http.ResponseWriter, r *http.Request) {
	auth, ok := s.requireAuth(w, r)
	if !ok {
		return
	}
	eventID := r.PathValue("event_id")
	event, err := s.svc.GetEvent(r.Context(), eventID)
	if err != nil {
		writeServiceError(w, r, err)
		return
	}
	if event.OrgID != auth.OrgID {
		writeServiceError(w, r, app.ErrForbidden)
		return
	}
	staff, err := s.svc.Repo.ListStaff(r.Context(), eventID)
	if err != nil {
		writeServiceError(w, r, err)
		return
	}
	items := make([]map[string]string, 0, len(staff))
	for _, userID := range staff {
		items = append(items, map[string]string{"user_id": userID})
	}
	WriteJSON(w, http.StatusOK, map[string]any{"items": items})
}

func (s *server) removeStaffHandler(w http.ResponseWriter, r *http.Request) {
	auth, ok := s.requireAuth(w, r)
	if !ok {
		return
	}
	if err := s.svc.RemoveStaff(r.Context(), auth.OrgID, r.PathValue("event_id"),
		r.PathValue("user_id"), RequestIDFrom(r)); err != nil {
		writeServiceError(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *server) listOrganiserEventsHandler(w http.ResponseWriter, r *http.Request) {
	auth, ok := s.requireAuth(w, r)
	if !ok {
		return
	}
	events, err := s.svc.ListOrganiserEvents(r.Context(), auth.OrgID)
	if err != nil {
		writeServiceError(w, r, err)
		return
	}
	items := make([]eventResponse, 0, len(events))
	for _, event := range events {
		items = append(items, toEventResponse(event))
	}
	WriteJSON(w, http.StatusOK, map[string]any{"items": items})
}

func (s *server) organiserStatsHandler(w http.ResponseWriter, r *http.Request) {
	auth, ok := s.requireAuth(w, r)
	if !ok {
		return
	}
	stats, err := s.svc.OrganiserStats(r.Context(), auth.OrgID, r.PathValue("event_id"), RequestIDFrom(r))
	if err != nil {
		writeServiceError(w, r, err)
		return
	}
	WriteJSON(w, http.StatusOK, stats)
}

func (s *server) assignStaffHandler(w http.ResponseWriter, r *http.Request) {
	auth, ok := s.requireAuth(w, r)
	if !ok {
		return
	}
	var request assignStaffRequest
	if err := decodeJSON(r, &request); err != nil {
		WriteError(w, r, http.StatusBadRequest, "events.invalid_request", err.Error())
		return
	}
	if request.UserID == "" {
		WriteError(w, r, http.StatusBadRequest, "events.invalid_request", "user_id is required")
		return
	}
	if err := s.svc.AssignStaff(r.Context(), auth.OrgID, r.PathValue("event_id"),
		request.UserID, auth.Subject, RequestIDFrom(r)); err != nil {
		writeServiceError(w, r, err)
		return
	}
	WriteJSON(w, http.StatusCreated, map[string]string{"status": "assigned"})
}
