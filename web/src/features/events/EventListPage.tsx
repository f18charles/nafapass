import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { listEvents } from '../../api/client';
import { EventCard } from '../../components/EventCard';
import { TextField } from '../../components/TextField';
import { Empty, ErrorState, Loading, PageTitle } from '../../components/States';

type PriceFilter = 'all' | 'free' | 'paid';

export function EventListPage() {
  const [search, setSearch] = useState('');
  const [applied, setApplied] = useState('');
  const [priceFilter, setPriceFilter] = useState<PriceFilter>('all');
  const [venue, setVenue] = useState('all');
  const events = useQuery({
    queryKey: ['events', applied],
    queryFn: () => listEvents(applied || undefined),
  });

  const venues = Array.from(
    new Set((events.data ?? []).map((event) => event.venue_name).filter(Boolean)),
  ).sort() as string[];

  const filtered = (events.data ?? []).filter((event) => {
    const price = event.starting_price_cents ?? 0;
    const matchesPrice =
      priceFilter === 'all' ||
      (priceFilter === 'free' ? price === 0 : price > 0);
    const matchesVenue = venue === 'all' || event.venue_name === venue;
    return matchesPrice && matchesVenue;
  });

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <PageTitle>Events</PageTitle>
        <Link to="/find-ticket" className="font-bold">
          Find my ticket
        </Link>
      </div>
      <form
        role="search"
        className="space-y-3"
        onSubmit={(event) => {
          event.preventDefault();
          setApplied(search.trim());
        }}
      >
        <TextField
          label="Search events"
          type="search"
          value={search}
          onChange={(event) => setSearch(event.target.value)}
          placeholder="Event or venue"
          enterKeyHint="search"
        />
        <div className="grid gap-3 sm:grid-cols-2">
          <label className="space-y-1">
            <span className="block text-sm font-bold text-ink">Price</span>
            <select
              value={priceFilter}
              onChange={(event) => setPriceFilter(event.target.value as PriceFilter)}
              className="min-h-12 w-full rounded-input border-2 border-line-strong bg-surface px-3 py-2 text-base text-ink"
            >
              <option value="all">All prices</option>
              <option value="free">Free</option>
              <option value="paid">Paid</option>
            </select>
          </label>
          <label className="space-y-1">
            <span className="block text-sm font-bold text-ink">Venue</span>
            <select
              value={venue}
              onChange={(event) => setVenue(event.target.value)}
              className="min-h-12 w-full rounded-input border-2 border-line-strong bg-surface px-3 py-2 text-base text-ink"
            >
              <option value="all">All venues</option>
              {venues.map((item) => (
                <option key={item} value={item}>
                  {item}
                </option>
              ))}
            </select>
          </label>
        </div>
      </form>

      {events.isLoading ? <Loading label="Loading events…" /> : null}
      {events.isError ? (
        <ErrorState
          title="Could not load events"
          message={events.error instanceof Error ? events.error.message : 'Try again.'}
          onRetry={() => void events.refetch()}
        />
      ) : null}
      {events.isSuccess && filtered.length === 0 ? (
        <Empty
          title={applied ? 'No matching events' : 'No events on sale'}
          body={
            applied
              ? 'Try a different search.'
              : 'Published events will appear here when organisers open sales.'
          }
        />
      ) : null}
      {events.isSuccess && filtered.length > 0 ? (
        <ul className="space-y-3">
          {filtered.map((event) => (
            <li key={event.id}>
              <EventCard event={event} />
            </li>
          ))}
        </ul>
      ) : null}
    </div>
  );
}
