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
