import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { listEvents } from '../../api/client';
import { EventCard } from '../../components/EventCard';
import { TextField } from '../../components/TextField';
import { Empty, ErrorState, Loading, PageTitle } from '../../components/States';

export function EventListPage() {
  const [search, setSearch] = useState('');
  const [applied, setApplied] = useState('');
  const events = useQuery({
    queryKey: ['events', applied],
    queryFn: () => listEvents(applied || undefined),
  });

  return (
    <div className="space-y-5">
      <PageTitle>Events</PageTitle>
      <form
        role="search"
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
      </form>

      {events.isLoading ? <Loading label="Loading events…" /> : null}
      {events.isError ? (
        <ErrorState
          title="Could not load events"
          message={events.error instanceof Error ? events.error.message : 'Try again.'}
          onRetry={() => void events.refetch()}
        />
      ) : null}
      {events.isSuccess && events.data.length === 0 ? (
        <Empty
          title={applied ? 'No matching events' : 'No events on sale'}
          body={
            applied
              ? 'Try a different search.'
              : 'Published events will appear here when organisers open sales.'
          }
        />
      ) : null}
      {events.isSuccess && events.data.length > 0 ? (
        <ul className="space-y-3">
          {events.data.map((event) => (
            <li key={event.id}>
              <EventCard event={event} />
            </li>
          ))}
        </ul>
      ) : null}
    </div>
  );
}
