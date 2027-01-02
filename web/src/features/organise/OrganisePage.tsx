import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { getOrganiserOverview } from '../../api/client';
import { useSessionRole } from '../../api/auth';
import { Empty, ErrorState, Loading, PageTitle, Section } from '../../components/States';
import { formatDate } from '../../lib/dates';
import { formatMoney } from '../../lib/money';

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
  const role = useSessionRole();
  const isOwner = role === 'organiser';
  const overview = useQuery({ queryKey: ['organiser-overview'], queryFn: getOrganiserOverview });

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <PageTitle>Overview</PageTitle>
        {isOwner ? (
          <Link
            to="/organise/events/new"
            className="inline-flex min-h-12 items-center justify-center rounded-btn border-2 border-lead bg-lead px-4 py-2 font-bold text-on-lead no-underline"
          >
            New event
          </Link>
        ) : null}
      </div>

      {isOwner ? (
        <div className="flex flex-wrap gap-3 text-sm font-bold">
          <Link to="/organise/team">Team</Link>
          <Link to="/organise/settings">Settings</Link>
        </div>
      ) : null}

      {overview.isLoading ? <Loading label="Loading overview…" /> : null}
      {overview.isError ? (
        <ErrorState
          title="Could not load your overview"
          message={overview.error instanceof Error ? overview.error.message : 'Try again.'}
          onRetry={() => void overview.refetch()}
        />
      ) : null}

      {overview.isSuccess ? (
        <>
          <section className="grid grid-cols-2 gap-3">
            <div className="rounded-card border border-line bg-surface p-3">
              <p className="text-sm text-ink-muted">Tickets sold</p>
              <p className="font-display text-xl font-bold">{overview.data.totals.tickets_sold}</p>
            </div>
            <div className="rounded-card border border-line bg-surface p-3">
              <p className="text-sm text-ink-muted">Gross sales</p>
              <p className="font-display text-xl font-bold">
                {formatMoney(overview.data.totals.gross_cents, overview.data.totals.currency_code)}
              </p>
            </div>
          </section>

          <Section title="Actions needed">
            {overview.data.actions.length === 0 ? (
              <Empty title="Nothing needs action" body="Your events are up to date." />
            ) : (
              <ul className="space-y-2">
                {overview.data.actions.map((action) => (
                  <li key={action.id} className="rounded-card border border-line bg-surface p-4">
                    <p className="font-bold">{action.title}</p>
                    {action.detail ? <p className="text-sm text-ink-muted">{action.detail}</p> : null}
                    <Link to={action.to} className="mt-2 inline-block font-bold">
                      {action.cta}
                    </Link>
                  </li>
                ))}
              </ul>
            )}
          </Section>

          <Section title="My events">
            {overview.data.events.length === 0 ? (
              <Empty
                title="No events yet"
                body={
                  isOwner
                    ? 'Create your first event to start selling tickets.'
                    : 'No events are assigned to you yet.'
                }
                action={isOwner ? { label: 'Create an event', to: '/organise/events/new' } : undefined}
              />
            ) : (
              <ul className="space-y-3">
                {overview.data.events.map(({ event, stats }) => (
                  <li key={event.id}>
                    <div className="rounded-card border border-line bg-surface p-4">
                      <div className="flex flex-wrap items-start justify-between gap-2">
                        <div>
                          <h2 className="font-display text-xl font-bold">
                            {event.name || 'Untitled event'}
                          </h2>
                          <p className="text-base">{formatDate(event.starts_at)}</p>
                          <p className="text-sm text-ink-muted">{event.venue_name}</p>
                        </div>
                        <span className="rounded-badge bg-ink px-2 py-1 text-sm font-bold text-white">
                          {statusWords[event.status || 'draft'] || event.status}
                        </span>
                      </div>
                      <p className="mt-2 text-sm text-ink-muted">
                        {stats.tickets_sold} sold · {stats.capacity} capacity ·{' '}
                        {formatMoney(stats.gross_cents)} gross
                      </p>
                      <p className="mt-2 text-base">{nextAction(event.status)}</p>
                      <div className="mt-3 flex flex-wrap gap-4">
                        <Link to={`/organise/events/${event.id}`} className="font-bold">
                          Manage event
                        </Link>
                        <Link
                          to={`/organise/events/${event.id}/bookings`}
                          className="font-bold"
                        >
                          Bookings
                        </Link>
                      </div>
                    </div>
                  </li>
                ))}
              </ul>
            )}
          </Section>
        </>
      ) : null}
    </div>
  );
}
