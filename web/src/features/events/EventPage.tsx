import { useQuery } from '@tanstack/react-query';
import { useMemo, useState } from 'react';
import { useLocation, useNavigate, useParams } from 'react-router';
import { getEvent, listPublicTicketTypes } from '../../api/client';
import type { PublicTicketType } from '../../api/types';
import { Button } from '../../components/Button';
import { QuantityStepper } from '../../components/QuantityStepper';
import { Empty, ErrorState, Loading, PageTitle, Section } from '../../components/States';
import { AnkaraBand, AnkaraFrame } from '../../components/AnkaraPatterns';
import { formatDateTime } from '../../lib/dates';
import { formatMoney } from '../../lib/money';
import { writeSession } from '../../lib/storage';

export function salesClosed(type: PublicTicketType, now = Date.now()): boolean {
  if (!type.on_sale) return true;
  const from = new Date(type.on_sale_from).getTime();
  const to = new Date(type.on_sale_to).getTime();
  return now < from || now > to;
}

const EMPTY_TYPES: PublicTicketType[] = [];

export function EventPage() {
  const { id = '' } = useParams();
  const navigate = useNavigate();
  const location = useLocation();
  const flashMessage = (location.state as { message?: string } | null)?.message;
  const eventQuery = useQuery({
    queryKey: ['event', id],
    queryFn: () => getEvent(id),
    enabled: Boolean(id),
  });
  const typesQuery = useQuery({
    queryKey: ['event-ticket-types', id],
    queryFn: () => listPublicTicketTypes(id),
    enabled: Boolean(id),
  });
  const [quantities, setQuantities] = useState<Record<string, number>>({});

  const event = eventQuery.data;
  const types = typesQuery.data ?? EMPTY_TYPES;
  const perIdLimit = event?.per_id_limit ?? 4;
  const totalSelected = Object.values(quantities).reduce((sum, value) => sum + value, 0);
  const totalCents = useMemo(
    () =>
      types.reduce(
        (sum, type) => sum + (quantities[type.id] || 0) * type.price_cents,
        0,
      ),
    [types, quantities],
  );
  const currency = types[0]?.currency_code || event?.currency_code || 'KES';

  if (eventQuery.isLoading || typesQuery.isLoading) {
    return <Loading label="Loading event…" />;
  }
  if (eventQuery.isError || typesQuery.isError) {
    const error = eventQuery.error || typesQuery.error;
    return (
      <ErrorState
        title="Could not load event"
        message={error instanceof Error ? error.message : 'Try again.'}
        onRetry={() => {
          void eventQuery.refetch();
          void typesQuery.refetch();
        }}
      />
    );
  }
  if (!event) {
    return <Empty title="Event not found" body="Check the link and try again." />;
  }

  const cancelled = event.status === 'cancelled';
  const salesWindowOpen = types.some((type) => !salesClosed(type) && type.remaining > 0);
  const allSoldOut = types.length > 0 && types.every((type) => type.remaining === 0);
  const unavailableReason = cancelled
    ? 'This event was cancelled.'
    : types.length === 0
      ? 'No tickets are available.'
      : allSoldOut
        ? 'Sold out.'
        : !salesWindowOpen
          ? 'Sales are closed.'
          : null;

  function updateQuantity(typeId: string, next: number) {
    setQuantities((current) => ({ ...current, [typeId]: next }));
  }

  function continueToCheckout() {
    const items = types
      .filter((type) => (quantities[type.id] || 0) > 0)
      .map((type) => ({ ticket_type_id: type.id, quantity: quantities[type.id] }));
    if (items.length === 0) return;
    writeSession('checkout-selection', {
      eventId: event!.id,
      eventName: event!.name,
      items,
      perIdLimit,
    });
    navigate('/checkout/details');
  }

  return (
    <div className="space-y-6">
      {/* Full-bleed header artwork */}
      <AnkaraBand height={128} variant="bold" ariaLabel="Kitenge lotus & beaded vine header artwork" />

      {/* Main card wrapped in wax-print frame */}
      <AnkaraFrame className="space-y-6">
        <div className="space-y-2">
          <PageTitle>{event.name || 'Event'}</PageTitle>
          <p className="text-base font-bold">{formatDateTime(event.starts_at)}</p>
          <p className="text-base text-ink-muted">{event.venue_name || 'Venue to be announced'}</p>
          {event.description ? <p className="text-base">{event.description}</p> : null}
        </div>

        {flashMessage ? (
          <p role="status" className="rounded-card border-2 border-ink bg-marigold p-4 font-bold text-ink">
            {flashMessage}
          </p>
        ) : null}

        {unavailableReason ? (
          <p role="status" className="rounded-card border-2 border-ink bg-marigold p-4 font-bold text-ink">
            {unavailableReason}
          </p>
        ) : null}

        <Section title="Choose tickets">
          <p className="text-sm text-ink-muted">
            Limit: {perIdLimit} ticket{perIdLimit === 1 ? '' : 's'} per ID.
          </p>
          <div className="space-y-3">
            {types.map((type) => {
              const value = quantities[type.id] || 0;
              const closed = salesClosed(type);
              const unavailable = cancelled || closed || type.remaining === 0;
              const maxForType = Math.max(
                0,
                Math.min(type.remaining, perIdLimit - (totalSelected - value)),
              );
              let reason = '';
              if (cancelled) reason = 'Event cancelled';
              else if (type.remaining === 0) reason = 'Sold out';
              else if (closed) reason = 'Sales closed';
              else if (value >= type.remaining)
                reason = `Only ${type.remaining} remaining`;
              else if (totalSelected >= perIdLimit || totalSelected + 1 > perIdLimit)
                reason = `Limit is ${perIdLimit} per ID`;

              return (
                <div key={type.id} className="rounded-card border border-line bg-surface p-4">
                  <div className="flex items-start justify-between gap-3">
                    <div>
                      <h3 className="font-display text-lg font-bold text-ink">{type.name}</h3>
                      <p className="text-base font-bold text-ink">
                        {type.price_cents === 0
                          ? 'Free'
                          : formatMoney(type.price_cents, type.currency_code)}
                      </p>
                      <p className="text-sm text-ink-muted">
                        {type.remaining === 0
                          ? 'Sold out'
                          : `${type.remaining} remaining`}
                      </p>
                    </div>
                    <QuantityStepper
                      label={`${type.name} quantity`}
                      value={value}
                      max={unavailable ? 0 : maxForType}
                      onChange={(next) => updateQuantity(type.id, next)}
                      reason={reason}
                    />
                  </div>
                </div>
              );
            })}
          </div>
        </Section>

        <div className="space-y-2">
          {totalSelected > 0 ? (
            <p className="text-lg font-bold text-ink">
              Total: {formatMoney(totalCents, currency)}
            </p>
          ) : null}
          <Button
            fullWidth
            disabled={Boolean(unavailableReason) || totalSelected === 0}
            onClick={continueToCheckout}
          >
            Continue
          </Button>
        </div>
      </AnkaraFrame>
    </div>
  );
}