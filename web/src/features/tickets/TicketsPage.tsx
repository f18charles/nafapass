import { useQuery } from '@tanstack/react-query';
import { Link, useParams, useSearchParams } from 'react-router';
import { ApiError, getOrder, getOrderTickets } from '../../api/client';
import { Button } from '../../components/Button';
import { TicketStub } from '../../components/TicketStub';
import { ErrorState, Loading, PageTitle } from '../../components/States';
import { formatDateTime } from '../../lib/dates';
import { formatMoney } from '../../lib/money';

const paymentWords: Record<string, string> = {
  pending: 'Pending payment',
  paid: 'Paid',
  rejected: 'Rejected',
  expired: 'Expired',
  refunded: 'Refunded',
};

export function TicketsPage() {
  const { orderId = '' } = useParams();
  const [searchParams] = useSearchParams();
  const token = searchParams.get('token') || undefined;

  const query = useQuery({
    queryKey: ['order-tickets', orderId, token],
    queryFn: () => getOrderTickets(orderId, token),
    enabled: Boolean(orderId),
    retry: (count, error) =>
      error instanceof ApiError && error.status === 404 ? count < 3 : false,
    refetchInterval: (state) => {
      if (state.state.data?.status === 'issuing') return 2000;
      if (state.state.error instanceof ApiError && state.state.error.status === 404)
        return 2000;
      return false;
    },
  });
  const orderDetails = useQuery({
    queryKey: ['ticket-order', orderId],
    queryFn: () => getOrder(orderId),
    enabled: Boolean(orderId),
    retry: false,
  });

  if (query.isLoading) return <Loading label="Loading tickets…" />;

  const notFound = query.error instanceof ApiError && query.error.status === 404;
  const authError =
    query.error instanceof ApiError &&
    (query.error.status === 401 || query.error.status === 403);

  if (authError) {
    return (
      <div className="space-y-4">
        <PageTitle>My tickets</PageTitle>
        <ErrorState
          title="Ticket link invalid or expired"
          message="Sign in to view your tickets, or open the latest link sent to you."
        />
        <Link to="/sign-in" className="font-bold">
          Sign in
        </Link>
      </div>
    );
  }

  if (query.isError && !notFound) {
    return (
      <div className="space-y-4">
        <PageTitle>My tickets</PageTitle>
        <ErrorState
          title="Could not load tickets"
          message={query.error instanceof Error ? query.error.message : 'Try again.'}
          onRetry={() => void query.refetch()}
        />
      </div>
    );
  }

  const order = query.data;
  if (notFound || !order || order.status === 'issuing' || order.tickets.length === 0) {
    return (
      <div className="space-y-4">
        <PageTitle>My tickets</PageTitle>
        <div role="status" className="rounded-xl border border-line bg-white p-5">
          <p className="font-display text-xl font-bold">Still issuing your tickets…</p>
          <p className="mt-2 text-base text-ink-muted">
            This page updates by itself when your tickets are ready.
          </p>
        </div>
      </div>
    );
  }

  if (order.status === 'void') {
    return (
      <div className="space-y-4">
        <PageTitle>My tickets</PageTitle>
        <p role="status" className="rounded-xl border-2 border-danger bg-white p-4 font-bold text-danger">
          These tickets are void and cannot be admitted.
        </p>
        <div className="space-y-4">
          {order.tickets.map((ticket) => (
            <TicketStub
              key={ticket.id}
              ticket={ticket}
              order={order}
              total={order.ticket_count || order.tickets.length}
            />
          ))}
        </div>
      </div>
    );
  }

  return (
    <div className="space-y-5">
      <div className="no-print flex flex-wrap items-center justify-between gap-3">
        <PageTitle>My tickets</PageTitle>
        <Button variant="secondary" onClick={() => window.print()}>
          Print tickets
        </Button>
      </div>
      <div>
        <p className="font-display text-2xl font-bold">{order.event_name || 'Event'}</p>
        <p className="text-base">{formatDateTime(order.starts_at)}</p>
        <p className="text-sm text-ink-muted">{order.venue_name}</p>
      </div>
      <div className="space-y-4">
        {order.tickets.map((ticket) => (
          <TicketStub
            key={ticket.id}
            ticket={ticket}
            order={order}
            total={order.ticket_count || order.tickets.length}
          />
        ))}
      </div>
      {orderDetails.data ? (
        <section className="no-print space-y-2 rounded-card border border-line bg-surface p-4">
          <h2 className="font-display text-xl font-bold">Invoice and refund status</h2>
          <p className="text-sm text-ink-muted">
            Order reference: <span className="font-mono text-ink">{orderDetails.data.id}</span>
          </p>
          <p className="text-base">
            Payment status: <strong>{paymentWords[orderDetails.data.status || ''] || orderDetails.data.status}</strong>
          </p>
          <p className="text-base">
            Total: <strong>{formatMoney(orderDetails.data.total_cents || 0, orderDetails.data.currency_code || 'KES')}</strong>
          </p>
          <p className="text-base">
            Refund status:{' '}
            <strong>
              {orderDetails.data.status === 'refunded' ? 'Refunded' : 'No refund requested'}
            </strong>
          </p>
        </section>
      ) : null}
    </div>
  );
}
