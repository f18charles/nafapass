import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useParams } from 'react-router';
import {
  ApiError,
  getEventMoney,
  getOrganiserStats,
  listEventRefunds,
  listPaymentProviders,
  payDeposit,
} from '../../api/client';
import type { PaymentProvider } from '../../api/types';
import { getSessionOrgId } from '../../api/auth';
import { Button } from '../../components/Button';
import { TextField } from '../../components/TextField';
import { ErrorState, Loading, PageTitle, Section } from '../../components/States';
import { formatMoney } from '../../lib/money';
import { isPhone } from '../../lib/validation';
import { newIdempotencyKey } from '../../lib/storage';

export function requiredDeposit(expectedGrossCents: number): number {
  return Math.max(200000, Math.ceil((expectedGrossCents * 5) / 100));
}

export function MoneyPage() {
  const { id = '' } = useParams();
  const queryClient = useQueryClient();
  const stats = useQuery({
    queryKey: ['organiser-stats', id],
    queryFn: () => getOrganiserStats(id),
    enabled: Boolean(id),
  });
  const money = useQuery({
    queryKey: ['event-money', id],
    queryFn: () => getEventMoney(id),
    enabled: Boolean(id),
    retry: false,
  });
  const missingMoney =
    money.error instanceof ApiError && money.error.status === 404;
  const providersQuery = useQuery({
    queryKey: ['payment-providers'],
    queryFn: listPaymentProviders,
    staleTime: 60_000,
  });
  const refunds = useQuery({
    queryKey: ['event-refunds', id],
    queryFn: () => listEventRefunds(id),
    enabled: Boolean(id),
    retry: false,
  });
  const fakeEnabled = import.meta.env.VITE_ENABLE_FAKE_PAYMENT === 'true';
  const visibleProviders =
    providersQuery.data === undefined
      ? null
      : providersQuery.data.filter((name) => name !== 'fake' || fakeEnabled);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [provider, setProvider] = useState<PaymentProvider>(fakeEnabled ? 'fake' : 'mpesa');
  const [phone, setPhone] = useState('');
  const activeProvider =
    visibleProviders && visibleProviders.length > 0 && !visibleProviders.includes(provider)
      ? visibleProviders[0]
      : provider;

  if (stats.isLoading || (money.isLoading && !missingMoney)) {
    return <Loading label="Loading money details…" />;
  }
  if (stats.isError || (money.isError && !missingMoney)) {
    return (
      <ErrorState
        title="Could not load money details"
        message={
          (stats.error || money.error) instanceof Error
            ? (stats.error || money.error)!.message
            : 'Try again.'
        }
        onRetry={() => {
          void stats.refetch();
          void money.refetch();
        }}
      />
    );
  }
  if (!stats.data) return <ErrorState title="Event not found" message="Check the link and try again." />;

  const moneyData = missingMoney ? null : money.data;
  const deposit = moneyData?.deposit ?? null;
  const payout = moneyData?.payout ?? null;
  const required = requiredDeposit(stats.data.expected_gross_cents ?? 0);

  async function payNow() {
    const orgId = getSessionOrgId();
    if (!orgId) {
      setError('Your session does not include an organisation. Sign in again.');
      return;
    }
    if (activeProvider === 'mpesa' && !isPhone(phone)) {
      setError('Enter a valid M-Pesa phone number.');
      return;
    }
    setBusy(true);
    setError(null);
    setMessage(null);
    try {
      await payDeposit(
        {
          event_id: id,
          org_id: orgId,
          expected_gross_cents: stats.data!.expected_gross_cents ?? 0,
          amount_cents: required,
          currency_code: 'KES',
          provider: activeProvider,
          phone: activeProvider === 'mpesa' ? phone.trim() : undefined,
        },
        newIdempotencyKey(),
      );
      setMessage('Deposit payment started.');
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: ['event-money', id] }),
        queryClient.invalidateQueries({ queryKey: ['organiser-stats', id] }),
      ]);
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Could not start the deposit payment.');
    } finally {
      setBusy(false);
    }
  }

  const providerLabels: Record<PaymentProvider, string> = {
    mpesa: 'M-Pesa',
    card: 'Card',
    fake: 'Test payment (fake provider)',
  };
  const paymentUnavailable = visibleProviders !== null && visibleProviders.length === 0;

  return (
    <div className="space-y-6">
      <PageTitle>Deposit and payout</PageTitle>
      {error ? <ErrorState title="Action failed" message={error} /> : null}
      {message ? (
        <p role="status" className="rounded-xl border-2 border-success bg-white p-4 font-bold text-success">
          {message}
        </p>
      ) : null}

      <Section title="Deposit">
        <div className="rounded-xl border border-line bg-white p-4">
          <p className="text-base">
            Expected gross at capacity: {formatMoney(stats.data.expected_gross_cents ?? 0)}
          </p>
          <p className="mt-1 text-base font-bold">Required deposit: {formatMoney(required)}</p>
          <p className="mt-1 text-sm text-ink-muted">
            Refundable deposit: 5% of expected gross, minimum KES 2,000. Free events need no deposit.
          </p>
          <p className="mt-3 text-base">
            State: <strong>{deposit ? deposit.state : 'due'}</strong>
            {deposit ? ` · Paid ${formatMoney(deposit.amount_cents ?? 0)}` : ''}
          </p>
        </div>

        {(!deposit || deposit.state === 'due') && (stats.data.expected_gross_cents ?? 0) > 0 ? (
          <form
            className="space-y-3"
            onSubmit={(event) => {
              event.preventDefault();
              void payNow();
            }}
          >
            <fieldset className="space-y-2">
              <legend className="text-sm font-bold">Payment method</legend>
              {paymentUnavailable ? (
                <p role="alert" className="text-base">
                  No payment methods are available.
                </p>
              ) : (
                visibleProviders?.map((name) => (
                  <label
                    key={name}
                    className="flex min-h-12 items-center gap-3 rounded-lg border-2 border-line-strong bg-white px-3"
                  >
                    <input
                      type="radio"
                      name="deposit-provider"
                      value={name}
                      checked={activeProvider === name}
                      onChange={() => setProvider(name)}
                    />
                    <span className="font-bold">{providerLabels[name]}</span>
                  </label>
                ))
              )}
            </fieldset>
            {activeProvider === 'mpesa' ? (
              <TextField
                label="M-Pesa phone number"
                type="tel"
                inputMode="tel"
                value={phone}
                onChange={(event) => setPhone(event.target.value)}
              />
            ) : null}
            <Button type="submit" fullWidth loading={busy} disabled={paymentUnavailable}>
              Pay deposit {formatMoney(required)}
            </Button>
          </form>
        ) : null}
      </Section>

      <Section title="Fees and payout">
        <div className="grid grid-cols-2 gap-3">
          <Figure label="Gross sales" value={formatMoney(moneyData?.gross_cents ?? 0)} />
          <Figure label="Refunds" value={formatMoney(moneyData?.refunds_cents ?? 0)} />
          <Figure label="Platform fees" value={formatMoney(moneyData?.fees_cents ?? 0)} />
          <Figure
            label={payout ? 'Actual payout' : 'Estimated payout'}
            value={formatMoney(moneyData?.estimated_payout_cents ?? 0)}
          />
        </div>
        {payout ? (
          <p className="text-base">
            Payout status: <strong>{payout.status}</strong>
            {payout.approved_at ? ` · approved ${payout.approved_at}` : ''}
          </p>
        ) : (
          <p className="text-base text-ink-muted">
            Final payout is calculated after the event completes and refunds close.
          </p>
        )}
      </Section>

      <Section title="Refunds">
        {refunds.isLoading ? <Loading label="Loading refunds…" /> : null}
        {refunds.isError ? (
          <ErrorState
            title="Could not load refunds"
            message={refunds.error instanceof Error ? refunds.error.message : 'Try again.'}
            onRetry={() => void refunds.refetch()}
          />
        ) : null}
        {refunds.isSuccess && refunds.data.length === 0 ? (
          <p className="text-base text-ink-muted">No refunds for this event.</p>
        ) : null}
        {refunds.isSuccess && refunds.data.length > 0 ? (
          <ul className="space-y-2">
            {refunds.data.map((refund) => (
              <li key={refund.id} className="rounded-card border border-line bg-surface p-3">
                <p className="text-base">
                  Order <span className="font-mono text-sm">{refund.order_id}</span>
                </p>
                <p className="text-sm text-ink-muted">
                  {refund.status} · {formatMoney(refund.amount_cents ?? 0)}
                </p>
              </li>
            ))}
          </ul>
        ) : null}
      </Section>
      <p className="text-sm text-ink-muted">
        <Link to={`/organise/events/${id}`}>Back to event dashboard</Link>
      </p>
    </div>
  );
}

function Figure({ label, value }: { label: string; value: string }) {
  return (
    <div className="rounded-xl border border-line bg-white p-3">
      <p className="text-sm text-ink-muted">{label}</p>
      <p className="font-display text-xl font-bold">{value}</p>
    </div>
  );
}
