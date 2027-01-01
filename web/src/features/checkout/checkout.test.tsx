import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as client from '../../api/client';
import { writeSession } from '../../lib/storage';
import { DetailsPage } from './DetailsPage';
import { PayPage } from './PayPage';

vi.mock('../../api/client', async () => {
  const actual = await vi.importActual<typeof import('../../api/client')>('../../api/client');
  return {
    ...actual,
    requestGuestOtp: vi.fn(),
    verifyGuestPhone: vi.fn(),
    placeHold: vi.fn(),
    checkoutOrder: vi.fn(),
    startPayment: vi.fn(),
    getOrder: vi.fn(),
  };
});

function renderCheckout(ui: React.ReactNode) {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={['/checkout/pay']}>
        <Routes>
          <Route path="/checkout/details" element={ui} />
          <Route path="/checkout/pay" element={ui} />
          <Route path="/events/:id" element={<div>Ticket choice</div>} />
          <Route path="/tickets/:orderId" element={<div>Tickets page</div>} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const pendingOrder = {
  id: 'order-1',
  status: 'pending' as const,
  total_cents: 100000,
  currency_code: 'KES',
  items: [{ ticket_type_id: 'type-1', quantity: 1, unit_price_cents: 100000 }],
};

describe('checkout', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    sessionStorage.clear();
  });

  it('double tapping pay sends one payment request', async () => {
    writeSession('checkout-order', {
      order: pendingOrder,
      holdExpiresAt: new Date(Date.now() + 600_000).toISOString(),
      eventId: 'event-1',
      eventName: 'Nairobi Live',
      phone: '0712345678',
    });
    vi.mocked(client.startPayment).mockImplementation(
      () => new Promise(() => {}) as ReturnType<typeof client.startPayment>,
    );
    renderCheckout(<PayPage />);
    const pay = screen.getByRole('button', { name: /Pay KES 1,000/ });
    fireEvent.click(pay);
    fireEvent.click(pay);
    await waitFor(() => expect(client.startPayment).toHaveBeenCalledTimes(1));
    const [, firstKey] = vi.mocked(client.startPayment).mock.calls[0];
    expect(firstKey).toBeTruthy();
  });

  it('returns to ticket choice when the hold expires before payment', async () => {
    writeSession('checkout-order', {
      order: pendingOrder,
      holdExpiresAt: new Date(Date.now() - 1000).toISOString(),
      eventId: 'event-1',
      eventName: 'Nairobi Live',
      phone: '0712345678',
    });
    renderCheckout(<PayPage />);
    expect(await screen.findByText('Ticket choice')).toBeInTheDocument();
  });

  it('does not return to ticket choice when payment is pending', async () => {
    writeSession('checkout-order', {
      order: pendingOrder,
      holdExpiresAt: new Date(Date.now() - 1000).toISOString(),
      eventId: 'event-1',
      eventName: 'Nairobi Live',
      phone: '0712345678',
    });
    writeSession('checkout-pay-state-order-1', { paymentStarted: true, unknown: false });
    vi.mocked(client.getOrder).mockResolvedValue(pendingOrder);
    renderCheckout(<PayPage />);
    expect(await screen.findByText('Waiting for payment confirmation…')).toBeInTheDocument();
    expect(screen.queryByText('Ticket choice')).not.toBeInTheDocument();
  });

  it('shows wrong code error and keeps the buyer on details', async () => {
    writeSession('checkout-selection', {
      eventId: 'event-1',
      eventName: 'Nairobi Live',
      items: [{ ticket_type_id: 'type-1', quantity: 1 }],
      perIdLimit: 4,
    });
    vi.mocked(client.requestGuestOtp).mockResolvedValue(undefined);
    vi.mocked(client.verifyGuestPhone).mockRejectedValue(
      new client.ApiError(400, 'identity.invalid_code', 'wrong code'),
    );
    renderCheckout(<DetailsPage />);
    fireEvent.change(screen.getByLabelText('Full name'), { target: { value: 'Amina' } });
    fireEvent.change(screen.getByLabelText('Phone number'), { target: { value: '0712345678' } });
    fireEvent.change(screen.getByLabelText('ID or passport number'), { target: { value: 'ID-1' } });
    fireEvent.click(screen.getByRole('button', { name: 'Send phone code' }));
    expect(await screen.findByLabelText('Phone code')).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('Phone code'), { target: { value: '000000' } });
    fireEvent.click(screen.getByRole('button', { name: 'Verify and continue' }));
    await waitFor(() =>
      expect(screen.getByText('Could not continue')).toBeInTheDocument(),
    );
    expect(screen.getByText(/code is wrong or expired/i)).toBeInTheDocument();
  });
});
