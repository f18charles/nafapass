import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { listOrganiserEvents } from '../../api/client';
import { Empty, ErrorState, Loading, PageTitle } from '../../components/States';
import { formatDate } from '../../lib/dates';

const statusWords: Record<string, string> = {
  draft: 'Draft',
  published: 'Published',
  cancelled: 'Cancelled',
  completed: 'Completed',
};

function nextAction(status?: string): string {
  if (status === 'draft') return 'Add tickets, pay any deposit, and publish.';
  if (status === 'published') return 'Monitor sales and check-ins.';
  if (status === 'cancelled') return 'Cancelled. Buyers are being refunded.';
  return 'Event finished. Review the payout.';
}

export function OrganisePage() {
  const events = useQuery({ queryKey: ['organiser-events'], queryFn: listOrganiserEvents });

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <PageTitle>My events</PageTitle>
        <Link
          to="/organise/events/new"
          className="inline-flex min-h-12 items-center justify-center rounded-lg border-2 border-lead bg-lead px-4 py-2 font-bold text-white no-underline"
        >
          New event
        </Link>
      </div>
      {events.isLoading ? <Loading label="Loading events…" /> : null}
      {events.isError ? (
        <ErrorState
          title="Could not load your events"
          message={events.error instanceof Error ? events.error.message : 'Try again.'}
          onRetry={() => void events.refetch()}
        />
      ) : null}
      {events.isSuccess && events.data.length === 0 ? (
        <Empty
          title="No events yet"
          body="Create your first event to start selling tickets."
          action={{ label: 'Create an event', to: '/organise/events/new' }}
        />
      ) : null}
      {events.isSuccess && events.data.length > 0 ? (
        <ul className="space-y-3">
          {events.data.map((event) => (
            <li key={event.id}>
              <div className="rounded-xl border border-line bg-white p-4">
                <div className="flex flex-wrap items-start justify-between gap-2">
                  <div>
                    <h2 className="font-display text-xl font-bold">{event.name || 'Untitled event'}</h2>
                    <p className="text-base">{formatDate(event.starts_at)}</p>
                    <p className="text-sm text-ink-muted">{event.venue_name}</p>
                  </div>
                  <span className="rounded bg-ink px-2 py-1 text-sm font-bold text-white">
                    {statusWords[event.status || 'draft'] || event.status}
                  </span>
                </div>
                <p className="mt-3 text-base">{nextAction(event.status)}</p>
                <Link to={`/organise/events/${event.id}`} className="mt-3 inline-block font-bold">
                  Manage event
                </Link>
              </div>
            </li>
          ))}
        </ul>
      ) : null}
    </div>
  );
}
