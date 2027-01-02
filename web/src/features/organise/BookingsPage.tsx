import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useParams } from 'react-router';
import { getEvent, listEventBookings } from '../../api/client';
import { DataTable } from '../../components/DataTable';
import { TextField } from '../../components/TextField';
import { Empty, ErrorState, Loading, PageTitle } from '../../components/States';
import { formatDateTime } from '../../lib/dates';
import { formatMoney } from '../../lib/money';

const statusWords: Record<string, string> = {
  pending: 'Pending payment',
  paid: 'Paid',
  rejected: 'Rejected',
  expired: 'Expired',
  refunded: 'Refunded',
};

export function BookingsPage() {
  const { id = '' } = useParams();
  const [search, setSearch] = useState('');
  const [applied, setApplied] = useState('');
  const event = useQuery({
    queryKey: ['organiser-event', id],
    queryFn: () => getEvent(id),
    enabled: Boolean(id),
  });
  const bookings = useQuery({
    queryKey: ['event-bookings', id, applied],
    queryFn: () => listEventBookings(id, applied || undefined),
    enabled: Boolean(id),
  });

  return (
    <div className="space-y-5">
      <div className="space-y-1">
        <PageTitle>Bookings</PageTitle>
        {event.data ? (
          <p className="text-base text-ink-muted">{event.data.name || 'Event'}</p>
        ) : null}
      </div>
      <form
        role="search"
        className="space-y-3"
        onSubmit={(submitEvent) => {
          submitEvent.preventDefault();
          setApplied(search.trim());
        }}
      >
        <TextField
          label="Search bookings"
          type="search"
          value={search}
          onChange={(changeEvent) => setSearch(changeEvent.target.value)}
          placeholder="Name, phone or order ID"
        />
      </form>
      {bookings.isLoading ? <Loading label="Loading bookings…" /> : null}
      {bookings.isError ? (
        <ErrorState
          title="Could not load bookings"
          message={bookings.error instanceof Error ? bookings.error.message : 'Try again.'}
          onRetry={() => void bookings.refetch()}
        />
      ) : null}
      {bookings.isSuccess ? (
        <DataTable
          rows={bookings.data}
          rowKey={(booking) => booking.order_id}
          empty={<Empty title="No bookings found" body="Try a different search." />}
          columns={[
            {
              header: 'Buyer',
              cell: (booking) => (
                <div>
                  <p className="font-bold">{booking.buyer_name || 'Guest'}</p>
                  <p className="text-sm text-ink-muted">{booking.buyer_phone || 'No phone'}</p>
                </div>
              ),
            },
            {
              header: 'Status',
              cell: (booking) => (
                <span className="font-bold">
                  {statusWords[booking.status] || booking.status}
                </span>
              ),
            },
            {
              header: 'Total',
              cell: (booking) =>
                formatMoney(booking.total_cents, booking.currency_code || 'KES'),
            },
            {
              header: 'Tickets',
              cell: (booking) => booking.ticket_count ?? 0,
            },
            {
              header: 'Created',
              cell: (booking) =>
                booking.created_at ? formatDateTime(booking.created_at) : '—',
            },
            {
              header: 'View',
              cell: (booking) => (
                <Link to={`/tickets/${booking.order_id}`} className="font-bold">
                  View tickets
                </Link>
              ),
            },
          ]}
        />
      ) : null}
      <p className="text-sm text-ink-muted">
        <Link to={`/organise/events/${id}`}>Back to event dashboard</Link>
      </p>
    </div>
  );
}
