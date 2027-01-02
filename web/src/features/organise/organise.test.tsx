import type { ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as client from '../../api/client';
import { EventManagePage } from './EventManagePage';
import { MoneyPage } from './MoneyPage';
import { OrganisePage } from './OrganisePage';
import { StaffPage } from './StaffPage';

vi.mock('../../api/client', async () => {
  const actual = await vi.importActual<typeof import('../../api/client')>('../../api/client');
  return {
    ...actual,
    listOrganiserEvents: vi.fn(),
    getEvent: vi.fn(),
    getOrganiserStats: vi.fn(),
    getOrganiserOverview: vi.fn(),
    publishEvent: vi.fn(),
    cancelEvent: vi.fn(),
    postponeEvent: vi.fn(),
    updateEvent: vi.fn(),
    listEventStaff: vi.fn(),
    assignStaff: vi.fn(),
    removeStaff: vi.fn(),
    getEventMoney: vi.fn(),
    listEventRefunds: vi.fn(),
    listPaymentProviders: vi.fn(),
    payDeposit: vi.fn(),
  };
});

function renderOrganise(ui: ReactNode, path: string) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/organise" element={ui} />
          <Route path="/organise/events/:id" element={ui} />
          <Route path="/organise/events/:id/staff" element={ui} />
          <Route path="/organise/events/:id/money" element={ui} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const event = {
  id: 'event-1',
  name: 'Nairobi Live',
  venue_name: 'Main Hall',
  status: 'draft' as const,
  version: 1,
  starts_at: '2027-02-01T18:00:00Z',
  ends_at: '2027-02-01T21:00:00Z',
  per_id_limit: 4,
};

const stats = {
  event_id: 'event-1',
  capacity: 50,
  expected_gross_cents: 500000,
  tickets_sold: 10,
  gross_cents: 100000,
  refunds_cents: 0,
  fees_cents: 10000,
  admitted_count: 4,
  denied_count: 0,
};

describe('organiser screens', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    vi.mocked(client.getEvent).mockResolvedValue(event);
    vi.mocked(client.getOrganiserStats).mockResolvedValue(stats);
    vi.mocked(client.listEventRefunds).mockResolvedValue([]);
    vi.mocked(client.listEventStaff).mockResolvedValue([
      { user_id: '33333333-3333-4333-8333-333333333333' },
    ]);
  });

  it('lists my events with status, totals and actions needed', async () => {
    vi.mocked(client.getOrganiserOverview).mockResolvedValue({
      events: [{ event, stats }],
      totals: { tickets_sold: 10, gross_cents: 100000, currency_code: 'KES' },
      actions: [
        {
          id: 'draft',
          title: 'Publish draft event',
          detail: 'Nairobi Live needs publication.',
          to: '/organise/events/event-1',
          cta: 'Open dashboard',
        },
      ],
    });
    renderOrganise(<OrganisePage />, '/organise');
    expect(await screen.findByText('Nairobi Live')).toBeInTheDocument();
    expect(screen.getByText('Publish draft event')).toBeInTheDocument();
    expect(screen.getByText('Add tickets, pay any deposit, and publish.')).toBeInTheDocument();
  });

  it('postpones only after confirmation', async () => {
    vi.mocked(client.postponeEvent).mockResolvedValue({ ...event, version: 2 });
    renderOrganise(<EventManagePage />, '/organise/events/event-1');
    fireEvent.click(await screen.findByRole('button', { name: 'Postpone event' }));
    const dialog = await screen.findByRole('dialog');
    expect(dialog).toBeInTheDocument();
    const confirm = Array.from(dialog.querySelectorAll('button')).find(
      (button) => button.textContent === 'Postpone event',
    )!;
    fireEvent.click(confirm);
    await waitFor(() => expect(client.postponeEvent).toHaveBeenCalled());
  });

  it('publishes from the management screen', async () => {
    vi.mocked(client.publishEvent).mockResolvedValue({ ...event, status: 'published', version: 2 });
    renderOrganise(<EventManagePage />, '/organise/events/event-1');
    fireEvent.click(await screen.findByRole('button', { name: 'Publish event' }));
    await waitFor(() => expect(client.publishEvent).toHaveBeenCalledWith('event-1'));
  });

  it('cancels only after confirmation names the effect', async () => {
    vi.mocked(client.cancelEvent).mockResolvedValue({ ...event, status: 'cancelled', version: 2 });
    renderOrganise(<EventManagePage />, '/organise/events/event-1');
    fireEvent.click(await screen.findByRole('button', { name: 'Cancel event' }));
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    expect(screen.getByText(/refunds are queued for every buyer/i)).toBeInTheDocument();
    const buttons = screen.getAllByRole('button', { name: 'Cancel event' });
    fireEvent.click(buttons[buttons.length - 1]);
    await waitFor(() => expect(client.cancelEvent).toHaveBeenCalledWith('event-1'));
  });

  it('hides unconfigured payment providers on the deposit form', async () => {
    vi.stubEnv('VITE_ENABLE_FAKE_PAYMENT', 'true');
    vi.mocked(client.listPaymentProviders).mockResolvedValue(['fake']);
    vi.mocked(client.getEventMoney).mockResolvedValue({
      event_id: 'event-1',
      org_id: '55555555-5555-4555-8555-555555555555',
      currency_code: 'KES',
      gross_cents: 0,
      refunds_cents: 0,
      fees_cents: 0,
      estimated_payout_cents: 0,
      deposit: null,
      payout: null,
    });
    renderOrganise(<MoneyPage />, '/organise/events/event-1/money');
    expect(await screen.findByText('Test payment (fake provider)')).toBeInTheDocument();
    expect(screen.queryByText('M-Pesa')).not.toBeInTheDocument();
    expect(screen.queryByText('Card')).not.toBeInTheDocument();
    vi.unstubAllEnvs();
  });

  it('removes an assigned staff member', async () => {
    vi.mocked(client.removeStaff).mockResolvedValue(undefined);
    renderOrganise(<StaffPage />, '/organise/events/event-1/staff');
    fireEvent.click(await screen.findByRole('button', { name: 'Remove' }));
    const dialog = await screen.findByRole('dialog');
    const remove = Array.from(dialog.querySelectorAll('button')).find(
      (button) => button.textContent === 'Remove',
    )!;
    fireEvent.click(remove);
    await waitFor(() =>
      expect(client.removeStaff).toHaveBeenCalledWith(
        'event-1',
        '33333333-3333-4333-8333-333333333333',
      ),
    );
  });
});
