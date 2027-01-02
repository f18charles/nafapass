import type { components as EventsComponents } from './generated/events';
import type { components as BookingComponents } from './generated/booking';
import type { components as TicketingComponents, paths as TicketingPaths } from './generated/ticketing';
import type { components as IdentityComponents } from './generated/identity';
import type { components as BillingComponents } from './generated/billing';

export type Event = EventsComponents['schemas']['Event'];
export type EventDraft = EventsComponents['schemas']['EventDraft'];
export type PublicTicketType = EventsComponents['schemas']['PublicTicketType'];
export type TicketType = EventsComponents['schemas']['TicketType'];
export type TicketTypeUpdate = EventsComponents['schemas']['TicketTypeUpdate'];
export type OrganiserStats = EventsComponents['schemas']['OrganiserStats'];
export type StaffMember = EventsComponents['schemas']['StaffMember'];

export type HoldRequest = BookingComponents['schemas']['HoldRequest'];
export type HoldResponse = BookingComponents['schemas']['HoldResponse'];
export type Order = BookingComponents['schemas']['Order'];

export type OrderTickets = TicketingComponents['schemas']['OrderTickets'];
export type Ticket = TicketingComponents['schemas']['Ticket'];
export type GateEvent = TicketingComponents['schemas']['GateEvent'];
export type CheckInResponse = TicketingComponents['schemas']['CheckInResponse'];
export type GateDashboard = TicketingPaths['/gates/dashboard']['get']['responses']['200']['content']['application/json'];

export type Organisation = IdentityComponents['schemas']['Organisation'];
export type SignInResponse = IdentityComponents['schemas']['SignInResponse'];
export type GuestTokenResponse = IdentityComponents['schemas']['GuestTokenResponse'];

export type Payment = BillingComponents['schemas']['Payment'];
export type PaymentProvider = 'mpesa' | 'card' | 'fake';
export type Deposit = BillingComponents['schemas']['Deposit'];
export type Payout = BillingComponents['schemas']['Payout'];
export type Refund = BillingComponents['schemas']['Refund'];
export type EventMoney = BillingComponents['schemas']['EventMoney'];

// Mock-only API shapes for screens without a contract endpoint yet.
export type OrgRole = 'owner' | 'organiser' | 'staff';
export type OrgMemberRole = OrgRole;

export interface UserProfile {
  user_id: string;
  name: string;
  email: string;
  role: string;
  org_id?: string;
  org_name?: string;
  is_admin?: boolean;
}

export interface OrganiserOverviewEvent {
  event: Event;
  stats: OrganiserStats;
}

export interface OrganiserAction {
  id: string;
  title: string;
  detail?: string;
  to: string;
  cta: string;
}

export interface OrganiserOverview {
  events: OrganiserOverviewEvent[];
  totals: { tickets_sold: number; gross_cents: number; currency_code: string };
  actions: OrganiserAction[];
}

export interface OrganiserApplication {
  status: 'none' | 'pending' | 'approved' | 'rejected';
  org?: Organisation;
}

export interface EventBooking {
  order_id: string;
  event_id: string;
  buyer_name?: string;
  buyer_phone?: string;
  status: string;
  total_cents: number;
  currency_code: string;
  created_at?: string;
  ticket_count?: number;
}

export interface OrganisationMember {
  user_id: string;
  name: string;
  email: string;
  role: OrgRole;
  events: { id: string; name: string }[];
}

export interface OrganisationSettings {
  org_id: string;
  name: string;
  status: string;
  created_at?: string;
}

export interface AdminOverview {
  organisers_pending: number;
  refunds_failed: number;
  payouts_pending: number;
  users: number;
  events: number;
  actions: OrganiserAction[];
}

export interface AdminDirectoryUser {
  user_id: string;
  name: string;
  email: string;
  role: string;
  org_id?: string;
  org_name?: string;
  is_admin: boolean;
}

export interface AdminDirectory {
  users: AdminDirectoryUser[];
  events: Event[];
}
