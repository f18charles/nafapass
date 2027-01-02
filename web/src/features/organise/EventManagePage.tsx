import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useParams } from 'react-router';
import {
  ApiError,
  cancelEvent,
  getEvent,
  getOrganiserStats,
  postponeEvent,
  publishEvent,
  updateEvent,
} from '../../api/client';
import { useSessionRole } from '../../api/auth';
import type { Event, OrganiserStats } from '../../api/types';
import { Button } from '../../components/Button';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { TextField } from '../../components/TextField';
import { ErrorState, Loading, PageTitle, Section } from '../../components/States';
import { formatDateTime } from '../../lib/dates';
import { formatMoney } from '../../lib/money';

export function EventManagePage() {
  const { id = '' } = useParams();
  const event = useQuery({
    queryKey: ['organiser-event', id],
    queryFn: () => getEvent(id),
    enabled: Boolean(id),
  });
  const stats = useQuery({
    queryKey: ['organiser-stats', id],
    queryFn: () => getOrganiserStats(id),
    enabled: Boolean(id),
  });

  if (event.isLoading || stats.isLoading) return <Loading label="Loading event…" />;
  if (event.isError || stats.isError) {
    return (
      <ErrorState
        title="Could not load event"
        message={
          (event.error || stats.error) instanceof Error
            ? (event.error || stats.error)!.message
            : 'Try again.'
        }
        onRetry={() => {
          void event.refetch();
          void stats.refetch();
        }}
      />
    );
  }
  if (!event.data) return <ErrorState title="Event not found" message="Check the link and try again." />;
  return <EventManageContent event={event.data} stats={stats.data!} />;
}

function statusWords(status?: string): string {
  return (
    { draft: 'Draft', published: 'Published', cancelled: 'Cancelled', completed: 'Completed' }[
      status || 'draft'
    ] || status || 'Draft'
  );
}

function EventManageContent({ event, stats }: { event: Event; stats: OrganiserStats }) {
  const queryClient = useQueryClient();
  const role = useSessionRole();
  const isOwner = role === 'organiser';
  const [name, setName] = useState(event.name || '');
  const [venue, setVenue] = useState(event.venue_name || '');
  const [startsAt, setStartsAt] = useState(event.starts_at || '');
  const [endsAt, setEndsAt] = useState(event.ends_at || '');
  const [perIdLimit, setPerIdLimit] = useState(String(event.per_id_limit ?? 4));
  const [postponeStartsAt, setPostponeStartsAt] = useState(event.starts_at || '');
  const [postponeEndsAt, setPostponeEndsAt] = useState(event.ends_at || '');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [confirmCancel, setConfirmCancel] = useState(false);
  const [confirmPostpone, setConfirmPostpone] = useState(false);

  async function refresh() {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: ['organiser-event', event.id] }),
      queryClient.invalidateQueries({ queryKey: ['organiser-stats', event.id] }),
      queryClient.invalidateQueries({ queryKey: ['organiser-events'] }),
    ]);
  }

  async function save() {
    if (!event.id) return;
    setBusy(true);
    setError(null);
    setMessage(null);
    try {
      await updateEvent(event.id, {
        version: event.version ?? 1,
        name: name.trim(),
        venue_name: venue.trim(),
        starts_at: startsAt,
        ends_at: endsAt,
        per_id_limit: Number(perIdLimit) || 4,
      });
      setMessage('Event saved.');
      await refresh();
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Could not save the event.');
    } finally {
      setBusy(false);
    }
  }

  async function publish() {
    if (!event.id) return;
    setBusy(true);
    setError(null);
    setMessage(null);
    try {
      await publishEvent(event.id);
      setMessage('Event published.');
      await refresh();
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Could not publish the event.');
    } finally {
      setBusy(false);
    }
  }

  async function confirmCancelEvent() {
    if (!event.id) return;
    setBusy(true);
    setError(null);
    try {
      await cancelEvent(event.id);
      setConfirmCancel(false);
      setMessage('Event cancelled. Refunds are queued.');
      await refresh();
    } catch (err) {
      setConfirmCancel(false);
      setError(err instanceof ApiError ? err.message : 'Could not cancel the event.');
    } finally {
      setBusy(false);
    }
  }

  async function confirmPostponeEvent() {
    if (!event.id) return;
    setBusy(true);
    setError(null);
    try {
      await postponeEvent(event.id, postponeStartsAt, postponeEndsAt);
      setConfirmPostpone(false);
      setMessage('Event postponed. Buyers keep their tickets.');
      await refresh();
    } catch (err) {
      setConfirmPostpone(false);
      setError(err instanceof ApiError ? err.message : 'Could not postpone the event.');
    } finally {
      setBusy(false);
    }
  }

  const editable = event.status !== 'cancelled' && event.status !== 'completed';

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <PageTitle>{event.name || 'Event'}</PageTitle>
          <p className="text-base">{formatDateTime(event.starts_at)}</p>
          <p className="text-sm text-ink-muted">{event.venue_name}</p>
        </div>
        <span className="rounded bg-ink px-3 py-1 font-bold text-white">
          {statusWords(event.status)}
        </span>
      </div>

      {error ? <ErrorState title="Action failed" message={error} /> : null}
      {message ? (
        <p role="status" className="rounded-xl border-2 border-success bg-white p-4 font-bold text-success">
          {message}
        </p>
      ) : null}

      <Section title="Sales and check-ins">
        <div className="grid grid-cols-2 gap-3">
          <Stat label="Capacity" value={String(stats.capacity)} />
          <Stat label="Tickets sold" value={String(stats.tickets_sold)} />
          <Stat label="Gross sales" value={formatMoney(stats.gross_cents)} />
          <Stat label="Admitted" value={String(stats.admitted_count)} />
        </div>
        <div className="flex flex-wrap gap-4">
          <Link to={`/organise/events/${event.id}/bookings`} className="font-bold">
            Bookings
          </Link>
          <Link to={`/organise/events/${event.id}/staff`} className="font-bold">
            Gate staff
          </Link>
          {isOwner ? (
            <Link to={`/organise/events/${event.id}/money`} className="font-bold">
              Deposit and payout
            </Link>
          ) : null}
        </div>
      </Section>

      {event.status === 'draft' ? (
        <Section title="Publish">
          <p className="text-base text-ink-muted">
            Publishing checks organiser approval, ticket types, and deposit clearance for paid events.
          </p>
          <Button fullWidth loading={busy} onClick={() => void publish()}>
            Publish event
          </Button>
        </Section>
      ) : null}

      {editable ? (
        <Section title="Edit event">
          <TextField label="Event name" value={name} onChange={(e) => setName(e.target.value)} />
          <TextField label="Venue" value={venue} onChange={(e) => setVenue(e.target.value)} />
          <TextField
            label="Starts at (UTC)"
            value={startsAt}
            onChange={(e) => setStartsAt(e.target.value)}
          />
          <TextField
            label="Ends at (UTC)"
            value={endsAt}
            onChange={(e) => setEndsAt(e.target.value)}
          />
          <TextField
            label="Tickets per ID"
            type="number"
            inputMode="numeric"
            value={perIdLimit}
            onChange={(e) => setPerIdLimit(e.target.value)}
          />
          <Button variant="secondary" loading={busy} onClick={() => void save()}>
            Save changes
          </Button>
        </Section>
      ) : null}

      {editable ? (
        <Section title="Postpone event">
          <p className="text-base text-ink-muted">
            Move the event to a new date. Existing tickets remain valid.
          </p>
          <TextField
            label="New starts at (UTC)"
            value={postponeStartsAt}
            onChange={(e) => setPostponeStartsAt(e.target.value)}
          />
          <TextField
            label="New ends at (UTC)"
            value={postponeEndsAt}
            onChange={(e) => setPostponeEndsAt(e.target.value)}
          />
          <Button variant="secondary" onClick={() => setConfirmPostpone(true)}>
            Postpone event
          </Button>
        </Section>
      ) : null}

      {editable ? (
        <Section title="Cancel event">
          <p className="text-base text-ink-muted">
            Cancelling stops sales, voids tickets, and queues refunds for buyers.
          </p>
          <Button variant="danger" onClick={() => setConfirmCancel(true)}>
            Cancel event
          </Button>
        </Section>
      ) : null}

      <ConfirmDialog
        open={confirmPostpone}
        title="Postpone this event?"
        effect={`The event moves to ${postponeStartsAt || 'a new date'}. Existing tickets remain valid.`}
        confirmLabel="Postpone event"
        loading={busy}
        onConfirm={() => void confirmPostponeEvent()}
        onCancel={() => setConfirmPostpone(false)}
      />

      <ConfirmDialog
        open={confirmCancel}
        title="Cancel this event?"
        effect="Sales stop immediately. Tickets are voided, refunds are queued for every buyer, and the payout is cancelled."
        confirmLabel="Cancel event"
        cancelLabel="Keep event"
        danger
        loading={busy}
        onConfirm={() => void confirmCancelEvent()}
        onCancel={() => setConfirmCancel(false)}
      />
    </div>
  );
}

function Stat({ label, value }: { label: string; value: string }) {
  return (
    <div className="rounded-xl border border-line bg-white p-3">
      <p className="text-sm text-ink-muted">{label}</p>
      <p className="font-display text-xl font-bold">{value}</p>
    </div>
  );
}
