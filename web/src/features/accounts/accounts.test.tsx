import type { ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as client from '../../api/client';
import { FindTicketPage } from './FindTicketPage';
import { ProfilePage } from './ProfilePage';

vi.mock('../../api/client', async () => {
  const actual = await vi.importActual<typeof import('../../api/client')>('../../api/client');
  return {
    ...actual,
    requestGuestOtp: vi.fn(),
    verifyGuestPhone: vi.fn(),
    findMyTickets: vi.fn(),
    getProfile: vi.fn(),
  };
});

function renderAt(ui: ReactNode, path: string) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/find-ticket" element={ui} />
          <Route path="/account" element={ui} />
          <Route path="/tickets/:orderId" element={<div>Ticket page</div>} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('find ticket and profile', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    sessionStorage.clear();
  });

  it('verifies a phone and lists matching ticket orders', async () => {
    vi.mocked(client.requestGuestOtp).mockResolvedValue(undefined);
    vi.mocked(client.verifyGuestPhone).mockResolvedValue({
      guest_token: 'guest-token',
      phone: '0712345678',
      expires_at: '2027-02-01T18:00:00Z',
    });
    vi.mocked(client.findMyTickets).mockResolvedValue([
      {
        order_id: 'order-1',
        event_id: 'event-1',
        event_name: 'Nairobi Live',
        venue_name: 'Main Hall',
        ticket_count: 2,
        issued_count: 2,
        status: 'issued',
        tickets: [],
      },
    ]);
    renderAt(<FindTicketPage />, '/find-ticket');
    fireEvent.change(screen.getByLabelText('Phone number'), { target: { value: '0712345678' } });
    fireEvent.click(screen.getByRole('button', { name: 'Send phone code' }));
    fireEvent.change(await screen.findByLabelText('Phone code'), { target: { value: '123456' } });
    fireEvent.click(screen.getByRole('button', { name: 'Verify and find tickets' }));
    expect(await screen.findByText('Nairobi Live')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'View tickets' })).toHaveAttribute(
      'href',
      '/tickets/order-1',
    );
  });

  it('shows wrong code message', async () => {
    vi.mocked(client.requestGuestOtp).mockResolvedValue(undefined);
    vi.mocked(client.verifyGuestPhone).mockRejectedValue(
      new client.ApiError(400, 'identity.invalid_code', 'wrong code'),
    );
    renderAt(<FindTicketPage />, '/find-ticket');
    fireEvent.change(screen.getByLabelText('Phone number'), { target: { value: '0712345678' } });
    fireEvent.click(screen.getByRole('button', { name: 'Send phone code' }));
    fireEvent.change(await screen.findByLabelText('Phone code'), { target: { value: '000000' } });
    fireEvent.click(screen.getByRole('button', { name: 'Verify and find tickets' }));
    expect(await screen.findByText(/code is wrong or expired/i)).toBeInTheDocument();
  });

  it('shows profile details', async () => {
    vi.mocked(client.getProfile).mockResolvedValue({
      user_id: 'user-1',
      name: 'Wanjiku Kamau',
      email: 'buyer@nafapass.test',
      role: 'customer',
    });
    renderAt(<ProfilePage />, '/account');
    expect(await screen.findByText('Wanjiku Kamau')).toBeInTheDocument();
    expect(screen.getByText('buyer@nafapass.test')).toBeInTheDocument();
    await waitFor(() => expect(client.getProfile).toHaveBeenCalled());
  });
});
