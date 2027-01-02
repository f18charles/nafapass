import type {
  CheckInResponse,
  Deposit,
  Event,
  EventMoney,
  GateDashboard,
  GateEvent,
  Order,
  OrderTickets,
  Organisation,
  Payment,
  Payout,
  PublicTicketType,
  Refund,
  Ticket,
  TicketType,
} from './types';

type MockMethod = 'GET' | 'POST' | 'PATCH' | 'DELETE';

interface MockRequest {
  method: MockMethod;
  path: string;
  query?: Record<string, string>;
  body?: any;
  token?: string | null;
}

interface MockResponse {
  status: number;
  body: any;
}

export class MockHttpError extends Error {
  constructor(
    public status: number,
    public code: string,
    message: string,
  ) {
    super(message);
  }
}

const nowIso = () => new Date().toISOString();
const future = (minutes: number) => new Date(Date.now() + minutes * 60_000).toISOString();
const uuid = () =>
  typeof crypto !== 'undefined' && crypto.randomUUID
    ? crypto.randomUUID()
    : '00000000-0000-4000-8000-' + Math.random().toString(16).slice(2, 14).padStart(12, '0');

export type MockOrgRole = 'owner' | 'organiser' | 'staff';

export interface MockAccount {
  user_id: string;
  email: string;
  name: string;
  is_admin: boolean;
  org_id?: string;
  org_role?: MockOrgRole;
}

export const MOCK_ACCOUNTS: MockAccount[] = [
  {
    user_id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1',
    email: 'buyer@nafapass.test',
    name: 'Wanjiku Kamau',
    is_admin: false,
  },
  {
    user_id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa2',
    email: 'owner@nafapass.test',
    name: 'Njoroge Mwangi',
    is_admin: false,
    org_id: '55555555-5555-4555-8555-555555555556',
    org_role: 'owner',
  },
  {
    user_id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa3',
    email: 'manager@nafapass.test',
    name: 'Amina Hassan',
    is_admin: false,
    org_id: '55555555-5555-4555-8555-555555555556',
    org_role: 'organiser',
  },
  {
    user_id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa4',
    email: 'gate@nafapass.test',
    name: 'Brian Otieno',
    is_admin: false,
    org_id: '55555555-5555-4555-8555-555555555556',
    org_role: 'staff',
  },
  {
    user_id: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa5',
    email: 'admin@nafapass.test',
    name: 'Platform Admin',
    is_admin: true,
  },
];

function encodeBase64Url(value: string): string {
  const encoded =
    typeof btoa === 'function' ? btoa(value) : Buffer.from(value, 'utf8').toString('base64');
  return encoded.replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function decodeBase64Url(value: string): string {
  const normalized = value.replace(/-/g, '+').replace(/_/g, '/');
  const padded = normalized + '='.repeat((4 - (normalized.length % 4)) % 4);
  return typeof atob === 'function'
    ? atob(padded)
    : Buffer.from(padded, 'base64').toString('utf8');
}

function mockJwt(claims: Record<string, unknown>): string {
  return [
    encodeBase64Url(JSON.stringify({ alg: 'none', typ: 'JWT' })),
    encodeBase64Url(JSON.stringify(claims)),
    'mock',
  ].join('.');
}

interface MockTokenClaims {
  sub?: string;
  kind?: string;
  org_id?: string;
  role?: MockOrgRole;
  admin?: boolean;
  email?: string;
  phone?: string;
  exp?: number;
}

function tokenClaims(token?: string | null): MockTokenClaims | null {
  if (!token) return null;
  const parts = token.split('.');
  if (parts.length !== 3) return null;
  try {
    return JSON.parse(decodeBase64Url(parts[1])) as MockTokenClaims;
  } catch {
    return null;
  }
}

const state = createMockState();

function createMockState() {
  const eventId = '11111111-1111-4111-8111-111111111111';
  const draftEventId = '22222222-2222-4222-8222-222222222222';
  const ticketTypeId = '33333333-3333-4333-8333-333333333333';
  const soldOutTypeId = '44444444-4444-4444-8444-444444444444';
  const events: Event[] = [
    {
      id: eventId,
      name: 'Nairobi Live',
      description: 'An evening of live music at the Main Hall.',
      venue_name: 'Main Hall',
      timezone: 'Africa/Nairobi',
      status: 'published',
      version: 1,
      starts_at: future(60 * 24 * 14),
      ends_at: future(60 * 24 * 14 + 180),
      per_id_limit: 4,
      starting_price_cents: 0,
      currency_code: 'KES',
      sold_out: false,
    },
    {
      id: draftEventId,
      name: 'Draft showcase',
      description: 'Still being prepared.',
      venue_name: 'Studio',
      timezone: 'Africa/Nairobi',
      status: 'draft',
      version: 1,
      starts_at: future(60 * 24 * 30),
      ends_at: future(60 * 24 * 30 + 120),
      per_id_limit: 2,
      starting_price_cents: 150000,
      currency_code: 'KES',
      sold_out: false,
    },
  ];
  const ticketTypes: Record<string, PublicTicketType[]> = {
    [eventId]: [
      {
        id: ticketTypeId,
        name: 'General',
        price_cents: 0,
        currency_code: 'KES',
        capacity: 50,
        remaining: 40,
        on_sale: true,
        on_sale_from: future(-60),
        on_sale_to: future(60 * 24 * 14),
      },
      {
        id: soldOutTypeId,
        name: 'VIP',
        price_cents: 250000,
        currency_code: 'KES',
        capacity: 10,
        remaining: 0,
        on_sale: true,
        on_sale_from: future(-60),
        on_sale_to: future(60 * 24 * 14),
      },
    ],
  };
  type StoredOrder = Order & {
    _pollCount?: number;
    _paymentStarted?: boolean;
    _buyerName?: string;
    _buyerPhone?: string;
  };
  const orders = new Map<string, StoredOrder>();
  const paidOrderId = '77777777-7777-4777-8777-777777777777';
  orders.set(paidOrderId, {
    id: paidOrderId,
    event_id: eventId,
    event_name: events[0].name,
    starts_at: events[0].starts_at,
    created_at: future(-600),
    status: 'paid',
    total_cents: 0,
    currency_code: 'KES',
    items: [{ ticket_type_id: ticketTypeId, quantity: 2, unit_price_cents: 0 }],
    _buyerName: 'Wanjiku Kamau',
    _buyerPhone: '0712345678',
  });
  const payments = new Map<string, Payment>();
  const holds = new Map<string, { expires_at: string; event_id: string; items: any }>();
  const tickets = new Map<string, OrderTickets>();
  tickets.set(paidOrderId, {
    order_id: paidOrderId,
    event_id: eventId,
    event_name: events[0].name || '',
    venue_name: events[0].venue_name || '',
    starts_at: events[0].starts_at,
    ends_at: events[0].ends_at,
    ticket_count: 2,
    issued_count: 2,
    status: 'issued',
    tickets: [
      {
        id: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1',
        ticket_type_id: ticketTypeId,
        seat_no: 1,
        code: 'ABCDEFGH001',
        status: 'valid',
        position: 1,
      },
      {
        id: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb2',
        ticket_type_id: ticketTypeId,
        seat_no: 2,
        code: 'ABCDEFGH002',
        status: 'valid',
        position: 2,
      },
    ],
  });
  const staff: Record<string, string[]> = {
    [eventId]: ['aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa4'],
  };
  const managerEvents: Record<string, string[]> = {
    'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa3': [eventId],
  };
  const orgApplications: Record<string, Organisation> = {};
  const orgMembers = MOCK_ACCOUNTS.filter((account) => account.org_id && account.org_role).map(
    (account) => ({
      user_id: account.user_id,
      name: account.name,
      email: account.email,
      role: account.org_role!,
      org_id: account.org_id!,
    }),
  );
  const organisers: Organisation[] = [
    {
      org_id: '55555555-5555-4555-8555-555555555555',
      name: 'Nairobi Events Ltd',
      status: 'pending',
      created_at: future(-120),
    },
    {
      org_id: '55555555-5555-4555-8555-555555555556',
      name: 'Kwetu Sound Collective',
      status: 'approved',
      created_at: future(-240),
    },
  ];
  const refunds: Refund[] = [
    {
      id: '66666666-6666-4666-8666-666666666666',
      order_id: '77777777-7777-4777-8777-777777777777',
      status: 'failed',
      amount_cents: 100000,
      created_at: future(-600),
    },
  ];
  const payouts: Payout[] = [
    {
      id: '88888888-8888-4888-8888-888888888888',
      event_id: eventId,
      org_id: '55555555-5555-4555-8555-555555555556',
      gross_cents: 500000,
      refunds_cents: 0,
      fee_cents: 50000,
      deposit_cents: 200000,
      net_cents: 650000,
      currency_code: 'KES',
      status: 'pending_approval',
      created_at: future(-300),
    },
  ];
  const deposits: Record<string, Deposit> = {
    [eventId]: {
      id: '99999999-9999-4999-8999-999999999999',
      event_id: eventId,
      org_id: '55555555-5555-4555-8555-555555555556',
      state: 'held',
      expected_gross_cents: 500000,
      amount_cents: 200000,
      returned_cents: 0,
      shortfall_cents: 0,
    },
  };
  return {
    events,
    eventId,
    draftEventId,
    ticketTypeId,
    soldOutTypeId,
    ticketTypes,
    orders,
    payments,
    holds,
    tickets,
    staff,
    managerEvents,
    orgApplications,
    orgMembers,
    organisers,
    accounts: MOCK_ACCOUNTS,
    refunds,
    payouts,
    deposits,
  };
}

export function resetMocks() {
  const fresh = createMockState();
  Object.assign(state, fresh);
}

function fail(status: number, code: string, message: string): never {
  throw new MockHttpError(status, code, message);
}

function match(path: string, pattern: RegExp): RegExpMatchArray | null {
  return path.match(pattern);
}

function isManagerAssigned(userId: string | undefined, eventId: string): boolean {
  return Boolean(userId && (state.managerEvents[userId] || []).includes(eventId));
}

function canManageEvent(
  claims: MockTokenClaims | null,
  orgRole: MockOrgRole | undefined,
  isAdmin: boolean,
  eventId: string,
): boolean {
  if (isAdmin) return true;
  if (orgRole === 'owner') return true;
  if (orgRole === 'organiser') return isManagerAssigned(claims?.sub, eventId);
  return false;
}

function computeEventStats(eventId: string) {
  const types = state.ticketTypes[eventId] || [];
  const capacity = types.reduce((sum, t) => sum + t.capacity, 0);
  const remaining = types.reduce((sum, t) => sum + t.remaining, 0);
  const sold = capacity - remaining;
  return {
    event_id: eventId,
    capacity,
    expected_gross_cents: capacity * (types[0]?.price_cents || 0),
    tickets_sold: sold,
    gross_cents: sold * (types[0]?.price_cents || 0),
    refunds_cents: 0,
    fees_cents: 0,
    admitted_count: 0,
    denied_count: 0,
  };
}

export async function mockRequest(req: MockRequest): Promise<MockResponse> {
  const { method, path, query = {}, body, token } = req;
  const authed = Boolean(token);
  const claims = tokenClaims(token);
  const isGuest = claims?.kind === 'guest' || Boolean(token?.startsWith('guest'));
  const authenticated = authed && !isGuest;
  const isAdmin = claims?.admin === true;
  const orgRole = claims?.role;
  const isOwner = orgRole === 'owner';
  const isOrganiserRole = orgRole === 'owner' || orgRole === 'organiser';
  let m: RegExpMatchArray | null = null;

  if (method === 'GET' && path === '/api/v1/events/events') {
    const q = (query.q || '').toLowerCase();
    const items = state.events.filter(
      (event) =>
        event.status === 'published' &&
        (!q ||
          event.name?.toLowerCase().includes(q) ||
          event.venue_name?.toLowerCase().includes(q)),
    );
    return { status: 200, body: { items } };
  }

  if (method === 'POST' && path === '/api/v1/events/events') {
    if (!authenticated) fail(401, 'events.unauthenticated', 'missing or invalid bearer token');
    if (!isOwner) fail(403, 'events.forbidden', 'organiser owner role required');
    const draft: Event = {
      id: uuid(),
      name: body.name,
      description: body.description || '',
      venue_name: body.venue_name || '',
      timezone: body.timezone || 'Africa/Nairobi',
      status: 'draft',
      version: 1,
      starts_at: body.starts_at,
      ends_at: body.ends_at,
      per_id_limit: body.per_id_limit ?? 4,
      starting_price_cents: 0,
      currency_code: 'KES',
      sold_out: false,
    };
    state.events.push(draft);
    state.ticketTypes[draft.id!] = [];
    return { status: 201, body: draft };
  }

  if (method === 'GET' && path === '/api/v1/events/organiser/events') {
    if (!authenticated) fail(401, 'events.unauthenticated', 'missing or invalid bearer token');
    if (!isOrganiserRole && !isAdmin) {
      fail(403, 'events.forbidden', 'organiser role required');
    }
    const items =
      orgRole === 'organiser'
        ? state.events.filter((event) => isManagerAssigned(claims?.sub, event.id || ''))
        : state.events;
    return { status: 200, body: { items } };
  }

  if (method === 'GET' && path === '/api/v1/events/organiser/overview') {
    if (!authenticated) fail(401, 'events.unauthenticated', 'missing or invalid bearer token');
    if (!isOrganiserRole && !isAdmin) {
      fail(403, 'events.forbidden', 'organiser role required');
    }
    const visible =
      orgRole === 'organiser'
        ? state.events.filter((event) => isManagerAssigned(claims?.sub, event.id || ''))
        : state.events;
    const items = visible.map((event) => ({
      event,
      stats: computeEventStats(event.id || ''),
    }));
    const totals = items.reduce(
      (sum, item) => ({
        tickets_sold: sum.tickets_sold + item.stats.tickets_sold,
        gross_cents: sum.gross_cents + item.stats.gross_cents,
        currency_code: 'KES',
      }),
      { tickets_sold: 0, gross_cents: 0, currency_code: 'KES' },
    );
    const actions: {
      id: string;
      title: string;
      detail?: string;
      to: string;
      cta: string;
    }[] = [];
    if (isOwner) {
      const draft = state.events.find((event) => event.status === 'draft');
      if (draft) {
        actions.push({
          id: 'draft-event',
          title: 'Publish draft event',
          detail: `${draft.name || 'Draft event'} needs ticket types and publication.`,
          to: `/organise/events/${draft.id}`,
          cta: 'Open dashboard',
        });
      }
      const pendingPayout = state.payouts.find((payout) => payout.status === 'pending_approval');
      if (pendingPayout) {
        actions.push({
          id: 'pending-payout',
          title: 'Payout awaiting admin approval',
          detail: 'Check deposit and payout details for the active event.',
          to: `/organise/events/${pendingPayout.event_id}/money`,
          cta: 'View money',
        });
      }
      actions.push({
        id: 'team',
        title: 'Review event managers',
        detail: 'Assign or remove event managers for your organisation.',
        to: '/organise/team',
        cta: 'Open team',
      });
    }
    if (orgRole === 'organiser') {
      const first = visible[0];
      if (first) {
        actions.push({
          id: 'bookings',
          title: 'Check event bookings',
          detail: `Search bookings for ${first.name || 'your assigned event'}.`,
          to: `/organise/events/${first.id}/bookings`,
          cta: 'Open bookings',
        });
      }
    }
    return { status: 200, body: { events: items, totals, actions } };
  }

  m = match(path, /^\/api\/v1\/events\/organiser\/events\/([^/]+)\/bookings$/);
  if (m && method === 'GET') {
    if (!authenticated) fail(401, 'events.unauthenticated', 'missing bearer token');
    if (!isOrganiserRole && !isAdmin) fail(403, 'events.forbidden', 'organiser role required');
    if (orgRole === 'organiser' && !isManagerAssigned(claims?.sub, m![1])) {
      fail(403, 'events.forbidden', 'event not assigned to this manager');
    }
    if (!state.events.some((event) => event.id === m![1])) {
      fail(404, 'events.not_found', 'event not found');
    }
    const q = (query.q || '').trim().toLowerCase();
    const items = [...state.orders.values()]
      .filter((order) => order.event_id === m![1])
      .filter(
        (order) =>
          !q ||
          order.id?.toLowerCase().includes(q) ||
          order._buyerName?.toLowerCase().includes(q) ||
          order._buyerPhone?.toLowerCase().includes(q),
      )
      .map((order) => ({
        order_id: order.id || '',
        event_id: order.event_id || '',
        buyer_name: order._buyerName,
        buyer_phone: order._buyerPhone,
        status: order.status || 'pending',
        total_cents: order.total_cents || 0,
        currency_code: order.currency_code || 'KES',
        created_at: order.created_at,
        ticket_count: order.items?.reduce((sum, item) => sum + (item.quantity ?? 0), 0) || 0,
      }));
    return { status: 200, body: { items } };
  }

  m = match(path, /^\/api\/v1\/events\/organiser\/events\/([^/]+)\/stats$/);
  if (method === 'GET' && m) {
    if (!authenticated) fail(401, 'events.unauthenticated', 'missing or invalid bearer token');
    if (!isOrganiserRole && !isAdmin) {
      fail(403, 'events.forbidden', 'organiser role required');
    }
    if (orgRole === 'organiser' && !isManagerAssigned(claims?.sub, m![1])) {
      fail(403, 'events.forbidden', 'event not assigned to this manager');
    }
    const event = state.events.find((e) => e.id === m![1]);
    if (!event) fail(404, 'events.not_found', 'event not found');
    const types = state.ticketTypes[event.id!] || [];
    const capacity = types.reduce((sum, t) => sum + t.capacity, 0);
    const remaining = types.reduce((sum, t) => sum + t.remaining, 0);
    const sold = capacity - remaining;
    return {
      status: 200,
      body: {
        event_id: event.id,
        capacity,
        expected_gross_cents: capacity * (types[0]?.price_cents || 0),
        tickets_sold: sold,
        gross_cents: sold * (types[0]?.price_cents || 0),
        refunds_cents: 0,
        fees_cents: 0,
        admitted_count: 0,
        denied_count: 0,
      },
    };
  }

  m = match(path, /^\/api\/v1\/events\/events\/([^/]+)$/);
  if (m) {
    const event = state.events.find((e) => e.id === m![1]);
    if (!event) fail(404, 'events.not_found', 'event not found');
    if (method === 'GET') return { status: 200, body: event };
    if (method === 'PATCH') {
      if (!authenticated) fail(401, 'events.unauthenticated', 'missing or invalid bearer token');
      if (!canManageEvent(claims, orgRole, isAdmin, m![1])) {
        fail(403, 'events.forbidden', 'event management role required');
      }
      Object.assign(event, { ...body, version: (event.version || 1) + 1 });
      return { status: 200, body: event };
    }
  }

  m = match(path, /^\/api\/v1\/events\/events\/([^/]+)\/ticket-types$/);
  if (m) {
    const event = state.events.find((e) => e.id === m![1]);
    if (method === 'GET') {
      if (!event || event.status !== 'published') fail(404, 'events.not_found', 'event not found');
      const items = state.ticketTypes[event!.id!] || [];
      return { status: 200, body: { items } };
    }
    if (method === 'POST') {
      if (!authed) fail(401, 'events.unauthenticated', 'missing or invalid bearer token');
      const item: TicketType = {
        id: uuid() as string,
        name: body.name,
        price_cents: body.price_cents,
        currency_code: body.currency_code,
        capacity: body.capacity,
        on_sale_from: body.on_sale_from,
        on_sale_to: body.on_sale_to,
        on_sale: body.on_sale ?? true,
      };
      (state.ticketTypes[m![1]] ||= []).push({
        ...item,
        id: item.id as string,
        on_sale: item.on_sale ?? true,
        remaining: item.capacity,
      });
      return { status: 201, body: item };
    }
  }

  m = match(path, /^\/api\/v1\/events\/events\/([^/]+)\/ticket-types\/([^/]+)$/);
  if (m && (method === 'PATCH' || method === 'DELETE')) {
    if (!authed) fail(401, 'events.unauthenticated', 'missing or invalid bearer token');
    const list = state.ticketTypes[m[1]] || [];
    const index = list.findIndex((t) => t.id === m![2]);
    if (index < 0) fail(404, 'events.not_found', 'ticket type not found');
    if (method === 'DELETE') {
      list.splice(index, 1);
      return { status: 204, body: null };
    }
    Object.assign(list[index], body);
    return { status: 200, body: list[index] };
  }

  m = match(path, /^\/api\/v1\/events\/events\/([^/]+)\/publish$/);
  if (m && method === 'POST') {
    if (!authenticated) fail(401, 'events.unauthenticated', 'missing or invalid bearer token');
    if (!canManageEvent(claims, orgRole, isAdmin, m![1])) {
      fail(403, 'events.forbidden', 'event management role required');
    }
    const event = state.events.find((e) => e.id === m![1]);
    if (!event) fail(404, 'events.not_found', 'event not found');
    event!.status = 'published';
    event!.version = (event!.version || 1) + 1;
    return { status: 200, body: event };
  }

  m = match(path, /^\/api\/v1\/events\/events\/([^/]+)\/cancel$/);
  if (m && method === 'POST') {
    if (!authenticated) fail(401, 'events.unauthenticated', 'missing or invalid bearer token');
    if (!isOrganiserRole && !isAdmin) fail(403, 'events.forbidden', 'organiser role required');
    if (orgRole === 'organiser' && !isManagerAssigned(claims?.sub, m![1])) {
      fail(403, 'events.forbidden', 'event not assigned to this manager');
    }
    const event = state.events.find((e) => e.id === m![1]);
    if (!event) fail(404, 'events.not_found', 'event not found');
    event!.status = 'cancelled';
    event!.version = (event!.version || 1) + 1;
    return { status: 200, body: event };
  }

  m = match(path, /^\/api\/v1\/events\/events\/([^/]+)\/postpone$/);
  if (m && method === 'POST') {
    if (!authenticated) fail(401, 'events.unauthenticated', 'missing or invalid bearer token');
    if (!isOrganiserRole && !isAdmin) fail(403, 'events.forbidden', 'organiser role required');
    if (orgRole === 'organiser' && !isManagerAssigned(claims?.sub, m![1])) {
      fail(403, 'events.forbidden', 'event not assigned to this manager');
    }
    const event = state.events.find((e) => e.id === m![1]);
    if (!event) fail(404, 'events.not_found', 'event not found');
    event!.starts_at = body.starts_at;
    event!.ends_at = body.ends_at;
    event!.version = (event!.version || 1) + 1;
    return { status: 200, body: event };
  }

  m = match(path, /^\/api\/v1\/events\/events\/([^/]+)\/staff$/);
  if (m) {
    if (!authenticated) fail(401, 'events.unauthenticated', 'missing or invalid bearer token');
    if (!canManageEvent(claims, orgRole, isAdmin, m![1])) {
      fail(403, 'events.forbidden', 'event management role required');
    }
    const list = (state.staff[m![1]] ||= []);
    if (method === 'GET') {
      return { status: 200, body: { items: list.map((user_id) => ({ user_id })) } };
    }
    if (method === 'POST') {
      if (!list.includes(body.user_id)) list.push(body.user_id);
      return { status: 201, body: { status: 'assigned' } };
    }
  }

  m = match(path, /^\/api\/v1\/events\/events\/([^/]+)\/staff\/([^/]+)$/);
  if (m && method === 'DELETE') {
    if (!authenticated) fail(401, 'events.unauthenticated', 'missing or invalid bearer token');
    if (!canManageEvent(claims, orgRole, isAdmin, m![1])) {
      fail(403, 'events.forbidden', 'event management role required');
    }
    state.staff[m[1]] = (state.staff[m[1]] || []).filter((id) => id !== m![2]);
    return { status: 204, body: null };
  }

  // Identity
  if (method === 'POST' && path === '/api/v1/identity/register') {
    return { status: 201, body: { user_id: uuid(), verification_sent: true } };
  }
  if (method === 'POST' && path === '/api/v1/identity/sign-in') {
    if (body.password === 'wrong') fail(401, 'identity.invalid_credentials', 'bad credentials');
    const email = String(body.email || '').trim().toLowerCase();
    const account = state.accounts.find((candidate) => candidate.email === email);
    const expiresAt = future(15);
    const token = mockJwt({
      sub: account?.user_id || uuid(),
      kind: 'session',
      sid: uuid(),
      email: account?.email || email,
      ...(account?.org_id ? { org_id: account.org_id } : {}),
      ...(account?.org_role ? { role: account.org_role } : {}),
      ...(account?.is_admin ? { admin: true } : {}),
      exp: Math.floor(new Date(expiresAt).getTime() / 1000),
    });
    return {
      status: 200,
      body: { session_token: token, expires_at: expiresAt },
    };
  }
  if (method === 'POST' && path === '/api/v1/identity/password-reset') {
    return { status: 202, body: null };
  }
  if (method === 'POST' && path === '/api/v1/identity/password-reset/confirm') {
    return { status: 204, body: null };
  }
  if (method === 'POST' && path === '/api/v1/identity/guest/otp') {
    return { status: 202, body: null };
  }
  if (method === 'POST' && path === '/api/v1/identity/guest/verify') {
    if (body.code !== '123456') fail(400, 'identity.invalid_code', 'code wrong or expired');
    const expiresAt = future(15);
    const guestToken = mockJwt({
      sub: body.phone,
      kind: 'guest',
      phone: body.phone,
      exp: Math.floor(new Date(expiresAt).getTime() / 1000),
    });
    return {
      status: 200,
      body: { guest_token: guestToken, phone: body.phone, expires_at: expiresAt },
    };
  }
  if (method === 'POST' && path === '/api/v1/identity/email/verify') {
    if (!body.token) fail(400, 'identity.invalid_request', 'missing verification token');
    return { status: 204, body: null };
  }
  if (method === 'GET' && path === '/api/v1/identity/me') {
    if (!authenticated) fail(401, 'identity.unauthenticated', 'authentication required');
    const account = state.accounts.find((candidate) => candidate.user_id === claims?.sub);
    const org = state.organisers.find((item) => item.org_id === claims?.org_id);
    return {
      status: 200,
      body: {
        user_id: claims?.sub || account?.user_id || '',
        name: account?.name || claims?.email || 'Account holder',
        email: account?.email || claims?.email || '',
        role: account?.org_role || (isAdmin ? 'admin' : 'customer'),
        org_id: claims?.org_id,
        org_name: org?.name,
        is_admin: isAdmin,
      },
    };
  }
  if (method === 'POST' && path === '/api/v1/identity/organisations') {
    if (!authenticated) fail(401, 'identity.unauthenticated', 'authentication required');
    const org: Organisation = {
      org_id: uuid(),
      name: String(body.name || '').trim() || 'Untitled organisation',
      status: 'pending',
      created_at: nowIso(),
    };
    state.organisers.push(org);
    if (claims?.sub) state.orgApplications[claims.sub] = org;
    return { status: 201, body: org };
  }
  if (method === 'GET' && path === '/api/v1/identity/organiser/application') {
    if (!authenticated) fail(401, 'identity.unauthenticated', 'authentication required');
    const account = state.accounts.find((candidate) => candidate.user_id === claims?.sub);
    const org =
      state.organisers.find((item) => item.org_id === (claims?.org_id || account?.org_id)) ||
      (claims?.sub ? state.orgApplications[claims.sub] : undefined);
    return {
      status: 200,
      body: {
        status: org ? org.status : 'none',
        ...(org ? { org } : {}),
      },
    };
  }
  m = match(path, /^\/api\/v1\/identity\/organisations\/([^/]+)\/members$/);
  if (m) {
    if (!authenticated) fail(401, 'identity.unauthenticated', 'authentication required');
    const orgId = m[1];
    if (!isAdmin && !(orgRole === 'owner' && claims?.org_id === orgId)) {
      fail(403, 'identity.forbidden', 'organisation owner role required');
    }
    if (method === 'GET') {
      const items = state.orgMembers
        .filter((member) => member.org_id === orgId)
        .map((member) => ({
          user_id: member.user_id,
          name: member.name,
          email: member.email,
          role: member.role,
          events: (state.managerEvents[member.user_id] || [])
            .map((eventId) => state.events.find((event) => event.id === eventId))
            .filter((event): event is Event => Boolean(event))
            .map((event) => ({ id: event.id || '', name: event.name || 'Event' })),
        }));
      return { status: 200, body: { items } };
    }
    if (method === 'POST') {
      const role = body.role;
      if (!['owner', 'organiser', 'staff'].includes(role)) {
        fail(400, 'identity.invalid_request', 'invalid role');
      }
      const account = state.accounts.find((candidate) => candidate.user_id === body.user_id);
      if (!account) fail(404, 'identity.user_not_found', 'user not found');
      const existing = state.orgMembers.find(
        (member) => member.org_id === orgId && member.user_id === body.user_id,
      );
      if (existing) {
        existing.role = role;
      } else {
        state.orgMembers.push({
          user_id: account.user_id,
          name: account.name,
          email: account.email,
          role,
          org_id: orgId,
        });
      }
      return { status: 201, body: null };
    }
    if (method === 'DELETE') {
      const member = state.orgMembers.find(
        (item) => item.org_id === orgId && item.user_id === body.user_id,
      );
      if (!member) fail(404, 'identity.member_not_found', 'member not found');
      if (member.role === 'owner') fail(403, 'identity.forbidden', 'only an owner can remove an owner');
      state.orgMembers = state.orgMembers.filter(
        (item) => !(item.org_id === orgId && item.user_id === body.user_id),
      );
      return { status: 204, body: null };
    }
  }
  m = match(path, /^\/api\/v1\/identity\/organisations\/([^/]+)\/settings$/);
  if (m) {
    if (!authenticated) fail(401, 'identity.unauthenticated', 'authentication required');
    const org = state.organisers.find((item) => item.org_id === m![1]);
    if (!org) fail(404, 'identity.org_not_found', 'organisation not found');
    if (!isAdmin && !(orgRole === 'owner' && claims?.org_id === m![1])) {
      fail(403, 'identity.forbidden', 'organisation owner role required');
    }
    if (method === 'GET') {
      return {
        status: 200,
        body: {
          org_id: org!.org_id,
          name: org!.name,
          status: org!.status,
          created_at: org!.created_at,
        },
      };
    }
    if (method === 'PATCH') {
      org!.name = String(body.name || '').trim() || org!.name;
      return {
        status: 200,
        body: {
          org_id: org!.org_id,
          name: org!.name,
          status: org!.status,
          created_at: org!.created_at,
        },
      };
    }
  }
  if (method === 'GET' && path === '/api/v1/identity/admin/organisers') {
    if (!isAdmin) fail(403, 'identity.forbidden', 'admin role required');
    const status = query.status || 'pending';
    return {
      status: 200,
      body: { items: state.organisers.filter((org) => org.status === status) },
    };
  }
  if (method === 'POST' && path === '/api/v1/identity/admin/organisers/approve') {
    if (!isAdmin) fail(403, 'identity.forbidden', 'admin role required');
    if (body.decision === 'reject' && !String(body.reason || '').trim()) {
      fail(400, 'identity.invalid_request', 'rejection reason required');
    }
    const org = state.organisers.find((o) => o.org_id === body.org_id);
    if (!org) fail(404, 'identity.org_not_found', 'organisation not found');
    org!.status = body.decision === 'approve' ? 'approved' : 'rejected';
    return { status: 204, body: null };
  }
  if (method === 'GET' && path === '/api/v1/identity/organisations') {
    if (!authenticated) fail(401, 'identity.unauthenticated', 'authentication required');
    return { status: 200, body: { items: state.organisers } };
  }

  // Booking
  if (method === 'POST' && path === '/api/v1/booking/holds') {
    if (!authed) fail(401, 'booking.unauthenticated', 'missing bearer token');
    const event = state.events.find((item) => item.id === body.event_id);
    const requested = (body.items as { quantity: number }[]).reduce(
      (sum, item) => sum + item.quantity,
      0,
    );
    if (event?.per_id_limit && requested > event.per_id_limit) {
      fail(409, 'booking.id_limit_reached', 'per-ID ticket limit reached');
    }
    const items = body.items.map((item: any) => {
      const type = (state.ticketTypes[body.event_id] || []).find((t) => t.id === item.ticket_type_id);
      if (!type) fail(400, 'booking.ticket_type_invalid', 'ticket type not found');
      if (item.quantity > type!.remaining) fail(409, 'booking.seat_unavailable', 'not enough seats available');
      return { ...item, unit_price_cents: type!.price_cents };
    });
    const hold_token = uuid();
    const expires_at = future(10);
    state.holds.set(hold_token, { expires_at, event_id: body.event_id, items });
    return { status: 201, body: { hold_token, expires_at, items } };
  }
  if (method === 'DELETE' && match(path, /^\/api\/v1\/booking\/holds\//)) {
    return { status: 204, body: null };
  }
  if (method === 'POST' && path === '/api/v1/booking/checkout') {
    if (!authed) fail(401, 'booking.unauthenticated', 'missing bearer token');
    const hold = state.holds.get(body.hold_token);
    if (!hold) fail(409, 'booking.hold_expired', 'hold is expired or no longer exists');
    const total = hold!.items.reduce(
      (sum: number, item: any) => sum + item.unit_price_cents * item.quantity,
      0,
    );
    const order: Order & { _buyerName?: string; _buyerPhone?: string } = {
      id: uuid(),
      event_id: hold!.event_id,
      event_name: state.events.find((e) => e.id === hold!.event_id)?.name,
      starts_at: state.events.find((e) => e.id === hold!.event_id)?.starts_at,
      created_at: nowIso(),
      status: total === 0 ? 'paid' : 'pending',
      total_cents: total,
      currency_code: 'KES',
      items: hold!.items.map((item: any) => ({
        ticket_type_id: item.ticket_type_id,
        quantity: item.quantity,
        unit_price_cents: item.unit_price_cents,
      })),
      _buyerName: body.guest?.name,
      _buyerPhone: body.guest?.phone,
    };
    state.orders.set(order.id!, order);
    if (total === 0) {
      createMockTickets(order);
    }
    return { status: 201, body: order };
  }
  if (method === 'GET' && path === '/api/v1/booking/orders') {
    if (!authenticated) fail(401, 'booking.unauthenticated', 'missing bearer token');
    return { status: 200, body: { items: [...state.orders.values()].filter((o) => !o.id?.startsWith('guest')) } };
  }
  m = match(path, /^\/api\/v1\/booking\/orders\/([^/]+)$/);
  if (m && method === 'GET') {
    const order = state.orders.get(m[1]);
    if (!order) fail(404, 'booking.order_not_found', 'order not found');
    order!._pollCount = (order!._pollCount || 0) + 1;
    if (order!.status === 'pending' && order!._paymentStarted && order!._pollCount >= 2) {
      order!.status = 'paid';
      createMockTickets(order!);
    }
    return { status: 200, body: order };
  }

  // Ticketing
  m = match(path, /^\/api\/v1\/ticketing\/orders\/([^/]+)\/tickets$/);
  if (m && method === 'GET') {
    const existing = state.tickets.get(m[1]);
    if (existing) return { status: 200, body: existing };
    if (!authed && !query.token) fail(401, 'ticketing.unauthenticated', 'missing bearer token or buyer link token');
    const order = state.orders.get(m[1]);
    if (!order) {
      return {
        status: 200,
        body: {
          order_id: m[1],
          event_id: '',
          event_name: '',
          venue_name: '',
          ticket_count: 0,
          issued_count: 0,
          status: 'issuing',
          tickets: [],
        },
      };
    }
    return {
      status: 200,
      body: {
        order_id: order.id,
        event_id: order.event_id,
        event_name: order.event_name,
        venue_name: state.events.find((e) => e.id === order.event_id)?.venue_name || '',
        starts_at: order.starts_at,
        ticket_count: order.items?.reduce((sum, item) => sum + (item.quantity ?? 0), 0) || 0,
        issued_count: 0,
        status: 'issuing',
        tickets: [],
      },
    };
  }
  if (method === 'GET' && path === '/api/v1/ticketing/tickets/find') {
    if (claims?.kind !== 'guest' || !claims.phone) {
      fail(401, 'ticketing.unauthenticated', 'guest phone verification required');
    }
    const phone = claims!.phone;
    const items = [...state.orders.values()]
      .filter((order) => order._buyerPhone === phone && state.tickets.has(order.id || ''))
      .map((order) => state.tickets.get(order.id || ''))
      .filter((item): item is OrderTickets => Boolean(item));
    return { status: 200, body: { items } };
  }
  if (method === 'GET' && path === '/api/v1/ticketing/gates/events') {
    if (!authenticated) fail(401, 'ticketing.unauthenticated', 'missing bearer token');
    if (!isAdmin && orgRole !== 'staff' && !isOwner && orgRole !== 'organiser') {
      fail(403, 'ticketing.forbidden', 'gate staff role required');
    }
    const staffId = claims?.sub;
    const items: GateEvent[] = state.events
      .filter((e) => e.status === 'published')
      .filter((e) => isAdmin || (staffId && (state.staff[e.id || ''] || []).includes(staffId)))
      .map((e) => ({
        event_id: e.id!,
        name: e.name || '',
        venue_name: e.venue_name || '',
        starts_at: e.starts_at,
        ends_at: e.ends_at,
        status: 'published',
      }));
    return { status: 200, body: { items } };
  }
  if (method === 'POST' && path === '/api/v1/ticketing/check-in') {
    if (!authenticated) fail(403, 'ticketing.staff_not_assigned', 'staff member is not assigned to this event');
    const staffId = claims?.sub;
    if (!isAdmin && !(staffId && (state.staff[body.event_id] || []).includes(staffId))) {
      fail(403, 'ticketing.staff_not_assigned', 'staff member is not assigned to this event');
    }
    const allTickets = [...state.tickets.values()].flatMap((order) => order.tickets);
    const ticket = allTickets.find((t) => t.code === String(body.code).replace(/\s+/g, '').toUpperCase());
    if (!ticket) return { status: 200, body: { status: 'invalid' } satisfies CheckInResponse };
    if (ticket.status === 'used')
      return { status: 200, body: { status: 'already_used', scanned_at: ticket.used_at } };
    if (ticket.status === 'void') return { status: 200, body: { status: 'void' } };
    ticket.status = 'used';
    ticket.used_at = nowIso();
    return { status: 200, body: { status: 'admitted', scanned_at: ticket.used_at } };
  }
  if (method === 'GET' && path === '/api/v1/ticketing/gates/dashboard') {
    if (!authenticated) fail(401, 'ticketing.unauthenticated', 'missing bearer token');
    const allTickets = [...state.tickets.values()].flatMap((order) => order.tickets);
    const admitted = allTickets.filter((t) => t.status === 'used').length;
    return { status: 200, body: { admitted_count: admitted, denied_count: 0 } satisfies GateDashboard };
  }

  // Billing
  if (method === 'GET' && path === '/api/v1/billing/payment-providers') {
    return { status: 200, body: { items: ['mpesa', 'card', 'fake'] } };
  }
  if (method === 'POST' && path === '/api/v1/billing/payments') {
    if (!authed) fail(401, 'billing.unauthenticated', 'missing bearer token');
    const order = state.orders.get(body.order_id);
    if (!order) fail(404, 'billing.invoice_not_found', 'invoice not found');
    order!._paymentStarted = true;
    const payment: Payment = {
      id: uuid(),
      status: 'pending',
      amount_cents: body.amount_cents,
      currency_code: body.currency_code,
      created_at: nowIso(),
    };
    state.payments.set(payment.id!, payment);
    return { status: 202, body: payment };
  }
  m = match(path, /^\/api\/v1\/billing\/payments\/([^/]+)$/);
  if (m && method === 'GET') {
    if (!authed) fail(401, 'billing.unauthenticated', 'missing bearer token');
    const payment = state.payments.get(m[1]);
    if (!payment) fail(404, 'billing.payment_not_found', 'payment not found');
    return { status: 200, body: payment };
  }
  if (method === 'GET' && path === '/api/v1/billing/refunds/admin') {
    if (!isAdmin) fail(403, 'billing.forbidden', 'admin role required');
    return { status: 200, body: state.refunds };
  }
  if (method === 'POST' && path === '/api/v1/billing/refunds') {
    if (!isAdmin) fail(403, 'billing.forbidden', 'admin role required');
    const refund: Refund = {
      id: uuid(),
      order_id: body.order_id,
      status: 'pending',
      amount_cents: 0,
      created_at: nowIso(),
    };
    state.refunds.push(refund);
    return { status: 201, body: refund };
  }
  m = match(path, /^\/api\/v1\/billing\/refunds\/([^/]+)\/retry$/);
  if (m && method === 'POST') {
    if (!isAdmin) fail(403, 'billing.forbidden', 'admin role required');
    const refund = state.refunds.find((r) => r.id === m![1]);
    if (!refund) fail(404, 'billing.refund_not_found', 'refund not found');
    refund!.status = 'pending';
    return { status: 200, body: refund };
  }
  if (method === 'GET' && path === '/api/v1/billing/payouts') {
    if (!isAdmin) fail(403, 'billing.forbidden', 'admin role required');
    return { status: 200, body: state.payouts };
  }
  m = match(path, /^\/api\/v1\/billing\/payouts\/([^/]+)\/approve$/);
  if (m && method === 'POST') {
    if (!isAdmin) fail(403, 'billing.forbidden', 'admin role required');
    const payout = state.payouts.find((p) => p.id === m![1]);
    if (!payout) fail(404, 'billing.payout_not_found', 'payout not found');
    payout!.status = 'approved';
    payout!.approved_at = nowIso();
    return { status: 202, body: payout };
  }
  if (method === 'GET' && path === '/api/v1/billing/deposits') {
    if (!authenticated) fail(403, 'billing.forbidden', 'session required');
    const deposit = state.deposits[query.event_id];
    if (!deposit) fail(404, 'billing.deposit_not_found', 'deposit not found');
    return { status: 200, body: deposit };
  }
  if (method === 'POST' && path === '/api/v1/billing/deposits') {
    if (!authenticated) fail(403, 'billing.forbidden', 'session required');
    const deposit: Deposit = {
      id: uuid(),
      event_id: body.event_id,
      org_id: body.org_id,
      state: 'pending',
      expected_gross_cents: body.expected_gross_cents,
      amount_cents: body.amount_cents,
      returned_cents: 0,
      shortfall_cents: 0,
    };
    state.deposits[body.event_id] = deposit;
    return { status: 202, body: deposit };
  }
  m = match(path, /^\/api\/v1\/billing\/events\/([^/]+)\/refunds$/);
  if (m && method === 'GET') {
    if (!authenticated) fail(401, 'billing.forbidden', 'session required');
    if (!isOwner && !isAdmin) fail(403, 'billing.forbidden', 'organiser owner role required');
    const eventId = m[1];
    const items = state.refunds.filter((refund) => {
      const order = state.orders.get(refund.order_id || '');
      return order?.event_id === eventId;
    });
    return { status: 200, body: items };
  }
  m = match(path, /^\/api\/v1\/billing\/events\/([^/]+)\/money$/);
  if (m && method === 'GET') {
    if (!authenticated) fail(401, 'billing.forbidden', 'session required');
    if (!isOwner && !isAdmin) fail(403, 'billing.forbidden', 'organiser owner role required');
    const eventId = m[1];
    const deposit = state.deposits[eventId] || null;
    const payout = state.payouts.find((p) => p.event_id === eventId) || null;
    const money: EventMoney = {
      event_id: eventId,
      org_id: deposit?.org_id || payout?.org_id || state.organisers[0].org_id,
      currency_code: 'KES',
      gross_cents: payout?.gross_cents || 0,
      refunds_cents: payout?.refunds_cents || 0,
      fees_cents: payout?.fee_cents || 0,
      deposit_cents: deposit?.amount_cents || 0,
      estimated_payout_cents: payout?.net_cents || 0,
      deposit,
      payout,
    };
    return { status: 200, body: money };
  }

  if (method === 'GET' && path === '/api/v1/admin/overview') {
    if (!isAdmin) fail(403, 'admin.forbidden', 'admin role required');
    const organisersPending = state.organisers.filter((org) => org.status === 'pending').length;
    const refundsFailed = state.refunds.filter(
      (refund) => refund.status === 'failed' || refund.status === 'needs_admin',
    ).length;
    const payoutsPending = state.payouts.filter(
      (payout) => payout.status === 'pending_approval',
    ).length;
    const actions = [];
    if (organisersPending > 0) {
      actions.push({
        id: 'organisers',
        title: `${organisersPending} organiser${organisersPending === 1 ? '' : 's'} awaiting approval`,
        to: '/admin/organisers',
        cta: 'Review approvals',
      });
    }
    if (refundsFailed > 0) {
      actions.push({
        id: 'refunds',
        title: `${refundsFailed} refund${refundsFailed === 1 ? '' : 's'} need attention`,
        to: '/admin/refunds',
        cta: 'Review refunds',
      });
    }
    if (payoutsPending > 0) {
      actions.push({
        id: 'payouts',
        title: `${payoutsPending} payout${payoutsPending === 1 ? '' : 's'} awaiting approval`,
        to: '/admin/payouts',
        cta: 'Review payouts',
      });
    }
    return {
      status: 200,
      body: {
        organisers_pending: organisersPending,
        refunds_failed: refundsFailed,
        payouts_pending: payoutsPending,
        users: state.accounts.length,
        events: state.events.length,
        actions,
      },
    };
  }
  if (method === 'GET' && path === '/api/v1/admin/users-events') {
    if (!isAdmin) fail(403, 'admin.forbidden', 'admin role required');
    const q = (query.q || '').trim().toLowerCase();
    const users = state.accounts
      .map((account) => {
        const org = state.organisers.find((item) => item.org_id === account.org_id);
        const role = account.is_admin ? 'admin' : account.org_role || 'customer';
        return {
          user_id: account.user_id,
          name: account.name,
          email: account.email,
          role,
          org_id: account.org_id,
          org_name: org?.name,
          is_admin: account.is_admin,
        };
      })
      .filter(
        (user) =>
          !q ||
          user.name.toLowerCase().includes(q) ||
          user.email.toLowerCase().includes(q) ||
          user.role.toLowerCase().includes(q) ||
          user.org_name?.toLowerCase().includes(q),
      );
    const events = state.events.filter(
      (event) =>
        !q ||
        event.name?.toLowerCase().includes(q) ||
        event.venue_name?.toLowerCase().includes(q) ||
        event.status?.toLowerCase().includes(q),
    );
    return { status: 200, body: { users, events } };
  }

  fail(404, 'gateway.route_not_found', `No mock route for ${method} ${path}`);
}

function createMockTickets(order: Order) {
  const event = state.events.find((e) => e.id === order.event_id);
  const ticketsList: Ticket[] =
    order.items?.flatMap((item) =>
      Array.from({ length: item.quantity ?? 0 }, (_, index) => ({
        id: uuid(),
        ticket_type_id: item.ticket_type_id ?? '',
        seat_no: index + 1,
        code: `ABCDEFGH${String(index + 1).padStart(3, '0')}`,
        status: 'valid' as const,
        position: index + 1,
      })),
    ) || [];
  ticketsList.forEach((ticket, index) => {
    ticket.position = index + 1;
  });
  const issued: OrderTickets = {
    order_id: order.id!,
    event_id: order.event_id!,
    event_name: order.event_name || event?.name || '',
    venue_name: event?.venue_name || '',
    starts_at: order.starts_at || event?.starts_at,
    ends_at: event?.ends_at,
    ticket_count: ticketsList.length,
    issued_count: ticketsList.length,
    status: 'issued',
    tickets: ticketsList,
  };
  state.tickets.set(order.id!, issued);
}
