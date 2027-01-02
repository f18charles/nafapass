import { Link } from 'react-router';
import type { Event } from '../api/types';
import { formatDate } from '../lib/dates';
import { formatMoney } from '../lib/money';

export function EventCard({ event }: { event: Event }) {
  const cancelled = event.status === 'cancelled';
  return (
    <Link
      to={`/events/${event.id}`}
      className="block rounded-card border border-line bg-surface p-4 text-ink no-underline transition-colors hover:border-lead"
    >
      <div className="flex items-start justify-between gap-3">
        <h2 className="font-display text-xl font-bold">{event.name || 'Untitled event'}</h2>
        {cancelled ? (
          <span className="shrink-0 rounded-badge bg-danger px-2 py-1 text-sm font-bold text-on-danger">
            Cancelled
          </span>
        ) : event.sold_out ? (
          <span className="shrink-0 rounded-badge bg-marigold px-2 py-1 text-sm font-bold text-ink">
            Sold out
          </span>
        ) : null}
      </div>
      <p className="mt-2 text-base">{formatDate(event.starts_at)}</p>
      <p className="text-sm text-ink-muted">{event.venue_name || 'Venue to be announced'}</p>
      <p className="mt-3 font-bold">
        {typeof event.starting_price_cents === 'number'
          ? event.starting_price_cents === 0
            ? 'Free'
            : `From ${formatMoney(event.starting_price_cents, event.currency_code || 'KES')}`
          : 'Price to be announced'}
      </p>
    </Link>
  );
}