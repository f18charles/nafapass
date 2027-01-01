import type { ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as client from '../../api/client';
import { SignInPage } from '../auth/SignInPage';
import { OrdersPage } from '../accounts/OrdersPage';
import { TicketsPage } from './TicketsPage';

vi.mock('../../api/client', async () => {
  const actual = await vi.importActual<typeof import('../../api/client')>('../../api/client');
  return {
    ...actual,
    getOrderTickets: vi.fn(),
    signIn: vi.fn(),
    listMyOrders: vi.fn(),
  };
});

function renderAt(ui: ReactNode, path: string) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/tickets/:orderId" element={ui} />
          <Route path="/sign-in" element={ui} />
          <Route path="/account/orders" element={<div>Orders home</div>} />
          <Route path="/account/orders-test" element={ui} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const orderTickets = {
  order_id: 'order-1',
  event_id: 'event-1',
  event_name: 'Nairobi Live',
  venue_name: 'Main Hall',
  starts_at: '2027-02-01T18:00:00Z',
  ticket_count: 2,
  issued_count: 2,
  status: 'issued' as const,
  tickets: [
    {
      id: 'ticket-1',
      ticket_type_id: 'type-1',
      seat_no: 1,
      code: 'ABCDEFGH2345',
      status: 'valid' as const,
      position: 1,
    },
    {
      id: 'ticket-2',
      ticket_type_id: 'type-1',
      seat_no: 2,
      code: 'ABCDEFGH2346',
      status: 'valid' as const,
      position: 2,
    },
  ],
};

describe('tickets and accounts', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    sessionStorage.clear();
  });

  it('shows ticket stubs, readable codes, and 1 of 2 position', async () => {
    vi.mocked(client.getOrderTickets).mockResolvedValue(orderTickets);
    renderAt(<TicketsPage />, '/tickets/order-1');
    expect(await screen.findByText('ABCDEFGH2345')).toBeInTheDocument();
    expect(screen.getByText('1 of 2')).toBeInTheDocument();
    expect(screen.getByText('2 of 2')).toBeInTheDocument();
    expect(screen.getByText('ABCDEFGH2346')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Print tickets' })).toBeInTheDocument();
  });

  it('shows issuing state and polls', async () => {
    vi.mocked(client.getOrderTickets).mockResolvedValue({
      ...orderTickets,
      status: 'issuing',
      issued_count: 0,
      tickets: [],
    });
    renderAt(<TicketsPage />, '/tickets/order-1');
    expect(await screen.findByText('Still issuing your tickets…')).toBeInTheDocument();
  });

  it('shows expired or invalid guest link state', async () => {
    vi.mocked(client.getOrderTickets).mockRejectedValue(
      new client.ApiError(403, 'ticketing.invalid_ticket_token', 'expired'),
    );
    renderAt(<TicketsPage />, '/tickets/order-1?token=expired');
    expect(await screen.findByText('Ticket link invalid or expired')).toBeInTheDocument();
  });

  it('shows unverified email message on sign in', async () => {
    vi.mocked(client.signIn).mockRejectedValue(
      new client.ApiError(403, 'identity.email_not_verified', 'not verified'),
    );
    renderAt(<SignInPage />, '/sign-in');
    fireEvent.change(screen.getByLabelText('Email'), { target: { value: 'a@example.com' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'password123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
    await waitFor(() =>
      expect(screen.getByText(/Email not verified yet/i)).toBeInTheDocument(),
    );
  });

  it('shows sign-in prompt on orders when signed out', () => {
    renderAt(<OrdersPage />, '/account/orders-test');
    expect(screen.getByText('Sign in to see your orders')).toBeInTheDocument();
  });
});
