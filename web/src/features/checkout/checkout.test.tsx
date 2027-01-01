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
    getPayment: vi.fn(),
    listPaymentProviders: vi.fn(),
  };
});

type PaymentApiMocks = {
  getPayment: ReturnType<typeof vi.fn>;
  listPaymentProviders: ReturnType<typeof vi.fn>;
};

const paymentApi = client as unknown as PaymentApiMocks;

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
    paymentApi.listPaymentProviders.mockResolvedValue(['mpesa']);
    paymentApi.getPayment.mockResolvedValue({
      id: 'pay-default',
      status: 'pending',
      amount_cents: 100000,
      currency_code: 'KES',
      created_at: new Date().toISOString(),
    });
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

  it('shows confirmed payment failure and retries with a new idempotency key while the order is valid', async () => {
    writeSession('checkout-order', {
      order: pendingOrder,
      holdExpiresAt: new Date(Date.now() + 600_000).toISOString(),
      eventId: 'event-1',
      eventName: 'Nairobi Live',
      phone: '0712345678',
    });
    const failedPayment = {
      id: 'pay-failed',
      status: 'failed' as const,
      amount_cents: 100000,
      currency_code: 'KES',
      created_at: new Date().toISOString(),
    };
    vi.mocked(client.startPayment)
      .mockResolvedValueOnce(failedPayment)
      .mockResolvedValueOnce({ ...failedPayment, id: 'pay-retry', status: 'pending' });
    renderCheckout(<PayPage />);
    fireEvent.click(screen.getByRole('button', { name: /Pay KES 1,000/ }));

    expect(await screen.findByText(/Your order is still valid/i)).toBeInTheDocument();
    const [, firstKey] = vi.mocked(client.startPayment).mock.calls[0];
    fireEvent.click(screen.getByRole('button', { name: /Pay KES 1,000/ }));
    await waitFor(() => expect(client.startPayment).toHaveBeenCalledTimes(2));
    const [, secondKey] = vi.mocked(client.startPayment).mock.calls[1];
    expect(secondKey).not.toBe(firstKey);
  });

  it('tells the buyer when a pending payment later fails and allows retry', async () => {
    writeSession('checkout-order', {
      order: pendingOrder,
      holdExpiresAt: new Date(Date.now() + 600_000).toISOString(),
      eventId: 'event-1',
      eventName: 'Nairobi Live',
      phone: '0712345678',
    });
    const pendingPayment = {
      id: 'pay-1',
      status: 'pending' as const,
      amount_cents: 100000,
      currency_code: 'KES',
      created_at: new Date().toISOString(),
    };
    vi.mocked(client.startPayment).mockResolvedValue(pendingPayment);
    vi.mocked(client.getOrder).mockResolvedValue(pendingOrder);
    paymentApi.getPayment.mockResolvedValue({ ...pendingPayment, status: 'failed' });
    renderCheckout(<PayPage />);
    fireEvent.click(screen.getByRole('button', { name: /Pay KES 1,000/ }));

    expect(await screen.findByText(/Your order is still valid/i)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Pay KES 1,000/ })).toBeEnabled();
  });

  it('resends an unknown payment result with the same idempotency key', async () => {
    writeSession('checkout-order', {
      order: pendingOrder,
      holdExpiresAt: new Date(Date.now() + 600_000).toISOString(),
      eventId: 'event-1',
      eventName: 'Nairobi Live',
      phone: '0712345678',
    });
    vi.mocked(client.startPayment)
      .mockRejectedValueOnce(new client.ApiError(500, 'network_error', 'timeout'))
      .mockResolvedValueOnce({
        id: 'pay-unknown',
        status: 'pending',
        amount_cents: 100000,
        currency_code: 'KES',
        created_at: new Date().toISOString(),
      });
    vi.mocked(client.getOrder).mockResolvedValue(pendingOrder);
    renderCheckout(<PayPage />);
    fireEvent.click(screen.getByRole('button', { name: /Pay KES 1,000/ }));

    expect(await screen.findByText('Payment result unknown')).toBeInTheDocument();
    const [, firstKey] = vi.mocked(client.startPayment).mock.calls[0];
    fireEvent.click(screen.getByRole('button', { name: 'Resend payment request' }));
    await waitFor(() => expect(client.startPayment).toHaveBeenCalledTimes(2));
    const [, secondKey] = vi.mocked(client.startPayment).mock.calls[1];
    expect(secondKey).toBe(firstKey);
  });

  it('hides payment providers that are not configured', async () => {
    vi.stubEnv('VITE_ENABLE_FAKE_PAYMENT', 'true');
    paymentApi.listPaymentProviders.mockResolvedValue(['fake']);
    writeSession('checkout-order', {
      order: pendingOrder,
      holdExpiresAt: new Date(Date.now() + 600_000).toISOString(),
      eventId: 'event-1',
      eventName: 'Nairobi Live',
      phone: '0712345678',
    });
    renderCheckout(<PayPage />);
    expect(await screen.findByText('Test payment (fake provider)')).toBeInTheDocument();
    expect(screen.queryByText('M-Pesa')).not.toBeInTheDocument();
    expect(screen.queryByText('Card')).not.toBeInTheDocument();
    vi.unstubAllEnvs();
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
