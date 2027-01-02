import type { ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as client from '../../api/client';
import { EventPage } from './EventPage';
import { EventListPage } from './EventListPage';

vi.mock('../../api/client', () => ({
  listEvents: vi.fn(),
  getEvent: vi.fn(),
  listPublicTicketTypes: vi.fn(),
}));

const event = {
  id: 'event-1',
  name: 'Nairobi Live',
  description: 'Live music',
  venue_name: 'Main Hall',
  status: 'published' as const,
  starts_at: '2027-02-01T18:00:00Z',
  ends_at: '2027-02-01T21:00:00Z',
  per_id_limit: 3,
  currency_code: 'KES',
};

const types = [
  {
    id: 'type-1',
    name: 'General',
    price_cents: 100000,
    currency_code: 'KES',
    capacity: 10,
    remaining: 2,
    on_sale: true,
    on_sale_from: '2027-01-01T00:00:00Z',
    on_sale_to: '2027-12-31T00:00:00Z',
  },
  {
    id: 'type-2',
    name: 'VIP',
    price_cents: 250000,
    currency_code: 'KES',
    capacity: 5,
    remaining: 5,
    on_sale: true,
    on_sale_from: '2027-01-01T00:00:00Z',
    on_sale_to: '2027-12-31T00:00:00Z',
  },
];

function renderPage(ui: ReactNode, path = '/events/event-1') {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/" element={<EventListPage />} />
          <Route path="/events/:id" element={ui} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('browse screens', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    vi.mocked(client.getEvent).mockResolvedValue(event);
    vi.mocked(client.listPublicTicketTypes).mockResolvedValue(types);
  });

  it('stops quantity at remaining stock and per-ID limit with a reason', async () => {
    renderPage(<EventPage />);
    expect(await screen.findByText('Nairobi Live')).toBeInTheDocument();
    const generalIncrease = screen.getByRole('button', { name: 'Increase General quantity' });
    fireEvent.click(generalIncrease);
    fireEvent.click(generalIncrease);
    expect(await screen.findByText('Only 2 remaining')).toBeInTheDocument();
    expect(generalIncrease).toBeDisabled();
    const vipIncrease = screen.getByRole('button', { name: 'Increase VIP quantity' });
    fireEvent.click(vipIncrease);
    expect(screen.getByText('Limit is 3 per ID')).toBeInTheDocument();
    expect(vipIncrease).toBeDisabled();
  });

  it('shows sold out and disabled continue', async () => {
    vi.mocked(client.listPublicTicketTypes).mockResolvedValue(
      types.map((type) => ({ ...type, remaining: 0 })),
    );
    renderPage(<EventPage />);
    expect(await screen.findByText('Sold out.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Continue' })).toBeDisabled();
  });

  it('shows cancelled state', async () => {
    vi.mocked(client.getEvent).mockResolvedValue({ ...event, status: 'cancelled' });
    renderPage(<EventPage />);
    expect(await screen.findByText('This event was cancelled.')).toBeInTheDocument();
  });

  it('lists published events and shows the empty state', async () => {
    vi.mocked(client.listEvents).mockResolvedValueOnce([]);
    renderPage(<EventListPage />, '/');
    expect(await screen.findByText('No events on sale')).toBeInTheDocument();
  });

  it('shows a load failure with retry', async () => {
    vi.mocked(client.listEvents).mockRejectedValueOnce(new Error('Network down'));
    renderPage(<EventListPage />, '/');
    await waitFor(() => expect(screen.getByText('Could not load events')).toBeInTheDocument());
    expect(screen.getByRole('button', { name: 'Try again' })).toBeInTheDocument();
  });

  it('filters events by price and venue client-side', async () => {
    vi.mocked(client.listEvents).mockResolvedValueOnce([
      {
        ...event,
        id: 'event-free',
        name: 'Free Show',
        venue_name: 'Main Hall',
        starting_price_cents: 0,
      } as never,
      {
        ...event,
        id: 'event-paid',
        name: 'Paid Show',
        venue_name: 'Studio',
        starting_price_cents: 100000,
      } as never,
    ]);
    renderPage(<EventListPage />, '/');
    expect(await screen.findByText('Free Show')).toBeInTheDocument();
    expect(screen.getByText('Paid Show')).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('Price'), { target: { value: 'free' } });
    expect(screen.getByText('Free Show')).toBeInTheDocument();
    expect(screen.queryByText('Paid Show')).not.toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('Price'), { target: { value: 'all' } });
    fireEvent.change(screen.getByLabelText('Venue'), { target: { value: 'Studio' } });
    expect(screen.queryByText('Free Show')).not.toBeInTheDocument();
    expect(screen.getByText('Paid Show')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Find my ticket' })).toBeInTheDocument();
  });
});
