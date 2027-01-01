package clients

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"

	"github.com/f18charles/nafapass/services/events/internal/app"
)

type httpClient struct {
	baseURL string
	client  *http.Client
}

func newHTTPClient(baseURL string) httpClient {
	return httpClient{
		baseURL: strings.TrimRight(baseURL, "/"),
		client:  &http.Client{Timeout: 5 * time.Second},
	}
}

func (c httpClient) postJSON(ctx context.Context, path string, body any, out any) error {
	payload, err := json.Marshal(body)
	if err != nil {
		return err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, c.baseURL+path, bytes.NewReader(payload))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/json")
	resp, err := c.client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		message, _ := io.ReadAll(io.LimitReader(resp.Body, 512))
		return fmt.Errorf("rpc POST %s returned %d: %s", path, resp.StatusCode, strings.TrimSpace(string(message)))
	}
	if out == nil {
		return nil
	}
	return json.NewDecoder(resp.Body).Decode(out)
}

type Identity struct {
	httpClient
}

func NewIdentity(baseURL string) *Identity {
	return &Identity{httpClient: newHTTPClient(baseURL)}
}

func (c *Identity) CheckOrganiserApproval(ctx context.Context, orgID, requestID string) (bool, error) {
	var response struct {
		Approved bool `json:"approved"`
	}
	err := c.postJSON(ctx, "/internal/rpc/check-organiser-approval", map[string]string{
		"org_id":     orgID,
		"request_id": requestID,
	}, &response)
	if err != nil {
		return false, err
	}
	return response.Approved, nil
}

func (c *Identity) VerifyStaff(ctx context.Context, orgID, userID, requestID string) (bool, error) {
	var response struct {
		Verified     bool `json:"verified"`
		ActiveMember bool `json:"active_member"`
	}
	err := c.postJSON(ctx, "/internal/rpc/verify-staff", map[string]string{
		"user_id":    userID,
		"org_id":     orgID,
		"request_id": requestID,
	}, &response)
	if err != nil {
		return false, err
	}
	return response.Verified && response.ActiveMember, nil
}

type Billing struct {
	httpClient
}

func NewBilling(baseURL string) *Billing {
	return &Billing{httpClient: newHTTPClient(baseURL)}
}

func (c *Billing) CheckDepositCleared(ctx context.Context, eventID, requestID string) (bool, error) {
	var response struct {
		Cleared bool   `json:"cleared"`
		State   string `json:"state"`
	}
	err := c.postJSON(ctx, "/internal/rpc/check-deposit-cleared", map[string]string{
		"event_id":   eventID,
		"request_id": requestID,
	}, &response)
	if err != nil {
		return false, err
	}
	return response.Cleared, nil
}

type Booking struct {
	httpClient
}

func NewBooking(baseURL string) *Booking {
	return &Booking{httpClient: newHTTPClient(baseURL)}
}

func (c *Booking) CheckCapacity(ctx context.Context, request app.CapacityRequest) (app.CapacityResponse, error) {
	var response app.CapacityResponse
	if err := c.postJSON(ctx, "/internal/rpc/capacity-check", request, &response); err != nil {
		return app.CapacityResponse{}, err
	}
	return response, nil
}

func (c *Booking) EventSales(ctx context.Context, eventID, requestID string) (app.EventSalesResponse, error) {
	var response app.EventSalesResponse
	if err := c.postJSON(ctx, "/internal/rpc/event-sales", map[string]string{
		"event_id":   eventID,
		"request_id": requestID,
	}, &response); err != nil {
		return app.EventSalesResponse{}, err
	}
	return response, nil
}

type Ticketing struct {
	httpClient
}

func NewTicketing(baseURL string) *Ticketing {
	return &Ticketing{httpClient: newHTTPClient(baseURL)}
}

func (c *Ticketing) EventCheckins(ctx context.Context, eventID, requestID string) (app.EventCheckinsResponse, error) {
	var response app.EventCheckinsResponse
	if err := c.postJSON(ctx, "/internal/rpc/event-checkins", map[string]string{
		"event_id":   eventID,
		"request_id": requestID,
	}, &response); err != nil {
		return app.EventCheckinsResponse{}, err
	}
	return response, nil
}
