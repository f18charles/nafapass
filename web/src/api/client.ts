import { getGuestToken, getSessionToken } from './auth';
import { MockHttpError, mockRequest } from './mocks';
import type {
  AdminDirectory,
  AdminOverview,
  CheckInResponse,
  Deposit,
  Event,
  EventBooking,
  EventDraft,
  EventMoney,
  GateDashboard,
  GateEvent,
  HoldRequest,
  HoldResponse,
  Order,
  OrderTickets,
  Organisation,
  OrganisationMember,
  OrganisationSettings,
  OrganiserApplication,
  OrganiserOverview,
  OrganiserStats,
  Payment,
  PaymentProvider,
  Payout,
  PublicTicketType,
  Refund,
  SignInResponse,
  StaffMember,
  TicketType,
  TicketTypeUpdate,
  UserProfile,
} from './types';

export class ApiError extends Error {
  constructor(
    public status: number,
    public code: string,
    message: string,
    public requestId?: string,
  ) {
    super(message);
    this.name = 'ApiError';
  }
}

interface RequestOptions {
  token?: string | null;
  query?: Record<string, string | undefined>;
  body?: unknown;
  idempotencyKey?: string;
  method?: 'GET' | 'POST' | 'PATCH' | 'DELETE';
}

type TokenChoice = 'auto' | 'session' | 'guest' | 'none';

const isMockMode = () => import.meta.env.VITE_USE_MOCKS === 'true';

export function chooseToken(choice: TokenChoice = 'auto'): string | null {
  if (choice === 'none') return null;
  if (choice === 'session') return getSessionToken();
  if (choice === 'guest') return getGuestToken();
  return getSessionToken() || getGuestToken();
}

function buildQuery(query?: Record<string, string | undefined>): string {
  if (!query) return '';
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(query)) {
    if (value !== undefined && value !== '') params.set(key, value);
  }
  const text = params.toString();
  return text ? `?${text}` : '';
}

async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const method = options.method || 'GET';
  const queryText = buildQuery(options.query);
  const token = options.token ?? null;

  if (isMockMode()) {
    try {
      const response = await mockRequest({
        method,
        path,
        query: options.query as Record<string, string>,
        body: options.body,
        token,
      });
      return response.body as T;
    } catch (error) {
      if (error instanceof MockHttpError) {
        throw new ApiError(error.status, error.code, error.message);
      }
      throw error;
    }
  }

  const base = import.meta.env.VITE_API_BASE || '';
  const headers: Record<string, string> = {
    Accept: 'application/json',
    'X-Request-Id': crypto.randomUUID ? crypto.randomUUID() : new Date().toISOString(),
  };
  if (options.body !== undefined) headers['Content-Type'] = 'application/json';
  if (token) headers.Authorization = `Bearer ${token}`;
  if (options.idempotencyKey) headers['Idempotency-Key'] = options.idempotencyKey;

  let response: Response;
  try {
    response = await fetch(`${base}${path}${queryText}`, {
      method,
      headers,
      body: options.body !== undefined ? JSON.stringify(options.body) : undefined,
    });
  } catch {
    throw new ApiError(0, 'network_error', 'Could not reach the service. Check your connection.');
  }

  if (response.status === 204) return undefined as T;

  let payload: any = null;
  const text = await response.text();
  if (text) {
    try {
      payload = JSON.parse(text);
    } catch {
      payload = null;
    }
  }

  if (!response.ok) {
    const code = payload?.code || `http_${response.status}`;
    const message = payload?.message || 'The request could not be completed.';
    throw new ApiError(response.status, code, message, payload?.request_id);
  }
  return payload as T;
}

function tokenOption(choice: TokenChoice) {
  return chooseToken(choice);
}

// Events
export const listEvents = (q?: string) =>
  request<{ items: Event[] }>('/api/v1/events/events', {
    query: { q },
    token: tokenOption('none'),
  }).then((r) => r.items ?? []);

export const getEvent = (eventId: string) =>
  request<Event>(`/api/v1/events/events/${eventId}`, { token: tokenOption('auto') });

export const listPublicTicketTypes = (eventId: string) =>
  request<{ items: PublicTicketType[] }>(`/api/v1/events/events/${eventId}/ticket-types`, {
    token: tokenOption('none'),
  }).then((r) => r.items ?? []);

export const listOrganiserEvents = () =>
  request<{ items: Event[] }>('/api/v1/events/organiser/events', {
    token: tokenOption('session'),
  }).then((r) => r.items ?? []);

export const createEvent = (draft: EventDraft) =>
  request<Event>('/api/v1/events/events', {
    method: 'POST',
    body: draft,
    token: tokenOption('session'),
  });

export const updateEvent = (eventId: string, patch: Partial<EventDraft> & { version: number }) =>
  request<Event>(`/api/v1/events/events/${eventId}`, {
    method: 'PATCH',
    body: patch,
    token: tokenOption('session'),
  });

export const addTicketType = (eventId: string, body: Omit<TicketType, 'id'>) =>
  request<TicketType>(`/api/v1/events/events/${eventId}/ticket-types`, {
    method: 'POST',
    body,
    token: tokenOption('session'),
  });

export const updateTicketType = (
  eventId: string,
  ticketTypeId: string,
  body: TicketTypeUpdate,
) =>
  request<TicketType>(
    `/api/v1/events/events/${eventId}/ticket-types/${ticketTypeId}`,
    { method: 'PATCH', body, token: tokenOption('session') },
  );

export const removeTicketType = (eventId: string, ticketTypeId: string) =>
  request<void>(`/api/v1/events/events/${eventId}/ticket-types/${ticketTypeId}`, {
    method: 'DELETE',
    token: tokenOption('session'),
  });

export const publishEvent = (eventId: string) =>
  request<Event>(`/api/v1/events/events/${eventId}/publish`, {
    method: 'POST',
    token: tokenOption('session'),
  });

export const cancelEvent = (eventId: string, reason?: string) =>
  request<Event>(`/api/v1/events/events/${eventId}/cancel`, {
    method: 'POST',
    body: reason ? { reason } : {},
    token: tokenOption('session'),
  });

export const getOrganiserStats = (eventId: string) =>
  request<OrganiserStats>(`/api/v1/events/organiser/events/${eventId}/stats`, {
    token: tokenOption('session'),
  });

export const getOrganiserOverview = () =>
  request<OrganiserOverview>('/api/v1/events/organiser/overview', {
    token: tokenOption('session'),
  });

export const listEventBookings = (eventId: string, q?: string) =>
  request<{ items: EventBooking[] }>(
    `/api/v1/events/organiser/events/${eventId}/bookings`,
    { query: { q }, token: tokenOption('session') },
  ).then((r) => r.items ?? []);

export const postponeEvent = (eventId: string, starts_at: string, ends_at: string) =>
  request<Event>(`/api/v1/events/events/${eventId}/postpone`, {
    method: 'POST',
    body: { starts_at, ends_at },
    token: tokenOption('session'),
  });

export const listEventStaff = (eventId: string) =>
  request<{ items: StaffMember[] }>(`/api/v1/events/events/${eventId}/staff`, {
    token: tokenOption('session'),
  }).then((r) => r.items ?? []);

export const assignStaff = (eventId: string, userId: string) =>
  request<{ status: string }>(`/api/v1/events/events/${eventId}/staff`, {
    method: 'POST',
    body: { user_id: userId },
    token: tokenOption('session'),
  });

export const removeStaff = (eventId: string, userId: string) =>
  request<void>(`/api/v1/events/events/${eventId}/staff/${userId}`, {
    method: 'DELETE',
    token: tokenOption('session'),
  });

// Identity
export const registerUser = (body: { email: string; password: string; phone?: string }) =>
  request<{ user_id: string; verification_sent: boolean }>('/api/v1/identity/register', {
    method: 'POST',
    body,
    token: tokenOption('none'),
  });

export const verifyEmail = (token: string) =>
  request<void>('/api/v1/identity/email/verify', {
    method: 'POST',
    body: { token },
    token: tokenOption('none'),
  });

export const signIn = (body: { email: string; password: string; org_id?: string }) =>
  request<SignInResponse>('/api/v1/identity/sign-in', {
    method: 'POST',
    body,
    token: tokenOption('none'),
  });

export const requestPasswordReset = (email: string) =>
  request<void>('/api/v1/identity/password-reset', {
    method: 'POST',
    body: { email },
    token: tokenOption('none'),
  });

export const confirmPasswordReset = (token: string, newPassword: string) =>
  request<void>('/api/v1/identity/password-reset/confirm', {
    method: 'POST',
    body: { token, new_password: newPassword },
    token: tokenOption('none'),
  });

export const requestGuestOtp = (phone: string) =>
  request<void>('/api/v1/identity/guest/otp', {
    method: 'POST',
    body: { phone },
    token: tokenOption('none'),
  });

export const verifyGuestPhone = (body: {
  phone: string;
  code: string;
  national_id?: string;
  passport_number?: string;
}) =>
  request<{ guest_token: string; phone: string; expires_at: string }>(
    '/api/v1/identity/guest/verify',
    { method: 'POST', body, token: tokenOption('none') },
  );

export const adminListOrganisers = (status = 'pending') =>
  request<{ items: Organisation[] }>('/api/v1/identity/admin/organisers', {
    query: { status },
    token: tokenOption('session'),
  }).then((r) => r.items ?? []);

export const adminDecideOrganiser = (
  orgId: string,
  decision: 'approve' | 'reject',
  reason?: string,
) =>
  request<void>('/api/v1/identity/admin/organisers/approve', {
    method: 'POST',
    body: { org_id: orgId, decision, ...(reason ? { reason } : {}) },
    token: tokenOption('session'),
  });

export const listOrganisations = () =>
  request<{ items: Organisation[] }>('/api/v1/identity/organisations', {
    token: tokenOption('session'),
  }).then((r) => r.items ?? []);

export const getProfile = () =>
  request<UserProfile>('/api/v1/identity/me', { token: tokenOption('session') });

export const createOrganisation = (name: string) =>
  request<Organisation>('/api/v1/identity/organisations', {
    method: 'POST',
    body: { name },
    token: tokenOption('session'),
  });

export const getOrganiserApplication = () =>
  request<OrganiserApplication>('/api/v1/identity/organiser/application', {
    token: tokenOption('session'),
  });

export const listOrgMembers = (orgId: string) =>
  request<{ items: OrganisationMember[] }>(
    `/api/v1/identity/organisations/${orgId}/members`,
    { token: tokenOption('session') },
  ).then((r) => r.items ?? []);

export const addOrgMember = (orgId: string, userId: string, role: string) =>
  request<void>(`/api/v1/identity/organisations/${orgId}/members`, {
    method: 'POST',
    body: { user_id: userId, role },
    token: tokenOption('session'),
  });

export const removeOrgMember = (orgId: string, userId: string) =>
  request<void>(`/api/v1/identity/organisations/${orgId}/members`, {
    method: 'DELETE',
    body: { user_id: userId },
    token: tokenOption('session'),
  });

export const getOrganisationSettings = (orgId: string) =>
  request<OrganisationSettings>(`/api/v1/identity/organisations/${orgId}/settings`, {
    token: tokenOption('session'),
  });

export const updateOrganisationSettings = (orgId: string, body: { name: string }) =>
  request<OrganisationSettings>(`/api/v1/identity/organisations/${orgId}/settings`, {
    method: 'PATCH',
    body,
    token: tokenOption('session'),
  });

// Booking
export const placeHold = (body: HoldRequest) =>
  request<HoldResponse>('/api/v1/booking/holds', {
    method: 'POST',
    body,
    token: tokenOption('guest') || tokenOption('session'),
  });

export const releaseHold = (holdToken: string) =>
  request<void>(`/api/v1/booking/holds/${holdToken}`, {
    method: 'DELETE',
    token: tokenOption('guest') || tokenOption('session'),
  });

export const checkoutOrder = (body: { hold_token: string; guest?: any }, idempotencyKey: string) =>
  request<Order>('/api/v1/booking/checkout', {
    method: 'POST',
    body,
    idempotencyKey,
    token: tokenOption('session') || tokenOption('guest'),
  });

export const listMyOrders = () =>
  request<{ items: Order[] }>('/api/v1/booking/orders', {
    token: tokenOption('session'),
  }).then((r) => r.items ?? []);

export const getOrder = (orderId: string) =>
  request<Order>(`/api/v1/booking/orders/${orderId}`, {
    token: tokenOption('auto'),
  });

// Ticketing
export const getOrderTickets = (orderId: string, signedToken?: string) =>
  request<OrderTickets>(`/api/v1/ticketing/orders/${orderId}/tickets`, {
    query: { token: signedToken },
    token: tokenOption('auto'),
  });

export const findMyTickets = () =>
  request<{ items: OrderTickets[] }>('/api/v1/ticketing/tickets/find', {
    token: tokenOption('guest'),
  }).then((r) => r.items ?? []);

export const checkInTicket = (body: { code: string; event_id: string }, idempotencyKey: string) =>
  request<CheckInResponse>('/api/v1/ticketing/check-in', {
    method: 'POST',
    body,
    idempotencyKey,
    token: tokenOption('session'),
  });

export const getGateDashboard = (eventId: string) =>
  request<GateDashboard>('/api/v1/ticketing/gates/dashboard', {
    query: { event_id: eventId },
    token: tokenOption('session'),
  });

export const listGateEvents = () =>
  request<{ items: GateEvent[] }>('/api/v1/ticketing/gates/events', {
    token: tokenOption('session'),
  }).then((r) => r.items ?? []);

// Billing
export const listPaymentProviders = () =>
  request<{ items: PaymentProvider[] }>('/api/v1/billing/payment-providers').then(
    (r) => r.items ?? [],
  );

export const getPayment = (paymentId: string) =>
  request<Payment>(`/api/v1/billing/payments/${paymentId}`, {
    token: tokenOption('auto'),
  });

export const startPayment = (
  body: {
    order_id: string;
    amount_cents: number;
    currency_code: string;
    provider: PaymentProvider;
    phone?: string;
  },
  idempotencyKey: string,
) =>
  request<Payment>('/api/v1/billing/payments', {
    method: 'POST',
    body,
    idempotencyKey,
    token: tokenOption('auto'),
  });

export const adminListRefunds = (status?: string) =>
  request<Refund[]>('/api/v1/billing/refunds/admin', {
    query: { status },
    token: tokenOption('session'),
  });

export const adminCreateRefund = (
  body: { order_id: string; reason?: string },
  idempotencyKey: string,
) =>
  request<Refund>('/api/v1/billing/refunds', {
    method: 'POST',
    body,
    idempotencyKey,
    token: tokenOption('session'),
  });

export const adminRetryRefund = (refundId: string, idempotencyKey: string) =>
  request<Refund>(`/api/v1/billing/refunds/${refundId}/retry`, {
    method: 'POST',
    idempotencyKey,
    token: tokenOption('session'),
  });

export const listPayouts = (eventId?: string) =>
  request<Payout[]>('/api/v1/billing/payouts', {
    query: { event_id: eventId },
    token: tokenOption('session'),
  });

export const approvePayout = (payoutId: string, idempotencyKey: string) =>
  request<Payout>(`/api/v1/billing/payouts/${payoutId}/approve`, {
    method: 'POST',
    idempotencyKey,
    token: tokenOption('session'),
  });

export const getDeposit = (eventId: string) =>
  request<Deposit>('/api/v1/billing/deposits', {
    query: { event_id: eventId },
    token: tokenOption('session'),
  });

export const payDeposit = (
  body: {
    event_id: string;
    org_id: string;
    expected_gross_cents: number;
    amount_cents: number;
    currency_code: string;
    provider: PaymentProvider;
    phone?: string;
  },
  idempotencyKey: string,
) =>
  request<Deposit>('/api/v1/billing/deposits', {
    method: 'POST',
    body,
    idempotencyKey,
    token: tokenOption('session'),
  });

export const getEventMoney = (eventId: string) =>
  request<EventMoney>(`/api/v1/billing/events/${eventId}/money`, {
    token: tokenOption('session'),
  });

export const listEventRefunds = (eventId: string) =>
  request<Refund[]>(`/api/v1/billing/events/${eventId}/refunds`, {
    token: tokenOption('session'),
  }).then((items) => items ?? []);

export const getAdminOverview = () =>
  request<AdminOverview>('/api/v1/admin/overview', {
    token: tokenOption('session'),
  });

export const searchAdminDirectory = (q?: string) =>
  request<AdminDirectory>('/api/v1/admin/users-events', {
    query: { q },
    token: tokenOption('session'),
  });
