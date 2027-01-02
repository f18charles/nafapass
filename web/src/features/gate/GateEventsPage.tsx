import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { listGateEvents } from '../../api/client';
import { Empty, ErrorState, Loading, PageTitle } from '../../components/States';
import { formatDateTime } from '../../lib/dates';

export function GateEventsPage() {
  const events = useQuery({ queryKey: ['gate-events'], queryFn: listGateEvents });

  return (
    <div className="space-y-5">
      <PageTitle>Assigned events</PageTitle>
      {events.isLoading ? <Loading label="Loading assigned events…" /> : null}
      {events.isError ? (
        <ErrorState
          title="Could not load events"
          message={events.error instanceof Error ? events.error.message : 'Try again.'}
          onRetry={() => void events.refetch()}
        />
      ) : null}
      {events.isSuccess && events.data.length === 0 ? (
        <Empty
          title="No assigned events"
          body="Ask the organiser to assign your account to an event."
        />
      ) : null}
      {events.isSuccess && events.data.length > 0 ? (
        <ul className="space-y-3">
          {events.data.map((event) => (
            <li key={event.event_id}>
              <Link
                to={`/gate/${event.event_id}`}
                className="block rounded-xl border border-line bg-white p-4 text-ink no-underline hover:border-lead"
              >
                <p className="font-display text-xl font-bold">{event.name || 'Event'}</p>
                <p className="text-base">{formatDateTime(event.starts_at)}</p>
                <p className="text-sm text-ink-muted">{event.venue_name}</p>
              </Link>
            </li>
          ))}
        </ul>
      ) : null}
    </div>
  );
}
