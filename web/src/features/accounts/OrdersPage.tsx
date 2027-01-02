import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { listMyOrders } from '../../api/client';
import { useSessionToken } from '../../api/auth';
import { DataTable } from '../../components/DataTable';
import { Empty, ErrorState, Loading, PageTitle } from '../../components/States';
import { formatDate } from '../../lib/dates';
import { formatMoney } from '../../lib/money';

const statusWords: Record<string, string> = {
  pending: 'Pending payment',
  paid: 'Paid',
  rejected: 'Rejected',
  expired: 'Expired',
  refunded: 'Refunded',
};

export function OrdersPage() {
  const session = useSessionToken();
  const orders = useQuery({
    queryKey: ['my-orders'],
    queryFn: listMyOrders,
    enabled: Boolean(session),
  });

  if (!session) {
    return (
      <div className="space-y-4">
        <PageTitle>My orders</PageTitle>
        <Empty
          title="Sign in to see your orders"
          body="Your tickets and order history appear here after you sign in."
          action={{ label: 'Sign in', to: '/sign-in' }}
        />
      </div>
    );
  }

  return (
    <div className="space-y-5">
      <PageTitle>My orders</PageTitle>
      {orders.isLoading ? <Loading label="Loading orders…" /> : null}
      {orders.isError ? (
        <ErrorState
          title="Could not load orders"
          message={orders.error instanceof Error ? orders.error.message : 'Try again.'}
          onRetry={() => void orders.refetch()}
        />
      ) : null}
      {orders.isSuccess ? (
        <DataTable
          rows={orders.data}
          rowKey={(order) => order.id || ''}
          empty={
            <Empty
              title="No orders yet"
              body="Tickets you buy will appear here."
              action={{ label: 'Browse events', to: '/' }}
            />
          }
          columns={[
            {
              header: 'Event',
              cell: (order) => (
                <div>
                  <p className="font-bold">{order.event_name || 'Event'}</p>
                  <p className="text-sm text-ink-muted">{formatDate(order.starts_at)}</p>
                </div>
              ),
            },
            {
              header: 'Status',
              cell: (order) => (
                <span className="font-bold">
                  {statusWords[order.status || 'pending'] || order.status}
                </span>
              ),
            },
            {
              header: 'Total',
              cell: (order) => formatMoney(order.total_cents || 0, order.currency_code || 'KES'),
            },
            {
              header: 'Tickets',
              cell: (order) =>
                order.status === 'paid' || order.status === 'refunded' ? (
                  <Link to={`/tickets/${order.id}`} className="font-bold">
                    View tickets
                  </Link>
                ) : (
                  <span className="text-ink-muted">Not available</span>
                ),
            },
          ]}
        />
      ) : null}
    </div>
  );
}
