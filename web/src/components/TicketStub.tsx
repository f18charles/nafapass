import { QRCodeSVG } from 'qrcode.react';
import type { OrderTickets, Ticket } from '../api/types';
import { formatDateTime } from '../lib/dates';
import { Icon } from './icons';

interface TicketStubProps {
  ticket: Ticket;
  order?: Pick<OrderTickets, 'event_name' | 'venue_name' | 'starts_at' | 'ends_at'>;
  total?: number;
}

export function TicketStub({ ticket, order, total = 1 }: TicketStubProps) {
  const used = ticket.status === 'used';
  const voided = ticket.status === 'void';
  return (
    <article className="ticket-stub overflow-hidden rounded-xl border-2 border-ink bg-white">
      <div className="flex items-center justify-between gap-2 bg-lead p-4 text-white">
        <div>
          <p className="font-display text-xl font-extrabold">
            {order?.event_name || 'Event ticket'}
          </p>
          <p className="text-sm">{order?.venue_name || 'Venue to be announced'}</p>
        </div>
        <span className="shrink-0 text-sm font-bold">
          {ticket.position} of {total}
        </span>
      </div>
      <div className="border-b-2 border-dashed border-ink" />
      <div className="space-y-4 p-4">
        <p className="text-base font-bold">{formatDateTime(order?.starts_at)}</p>
        {used ? (
          <p className="inline-flex items-center gap-2 rounded bg-marigold px-3 py-2 font-bold text-ink">
            <Icon name="warning" className="h-5 w-5" /> Already used
          </p>
        ) : voided ? (
          <p className="inline-flex items-center gap-2 rounded bg-danger px-3 py-2 font-bold text-white">
            <Icon name="x" className="h-5 w-5" /> Void
          </p>
        ) : null}
        <div className="mx-auto w-fit rounded-lg bg-white p-3">
          <QRCodeSVG
            value={ticket.status === 'valid' ? ticket.code : 'void'}
            size={180}
            bgColor="var(--color-surface)"
            fgColor="var(--color-ink)"
            title={`Ticket code ${ticket.code}`}
          />
        </div>
        <div className="text-center">
          <p className="text-sm text-ink-muted">Ticket code</p>
          <p className="font-mono text-2xl font-bold tracking-widest text-ink">{ticket.code}</p>
          <p className="mt-1 text-sm text-ink-muted">Seat {ticket.seat_no}</p>
        </div>
      </div>
    </article>
  );
}
