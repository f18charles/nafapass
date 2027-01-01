import { useQuery } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';
import { useForm } from 'react-hook-form';
import { Link, useNavigate } from 'react-router';
import { ApiError, getOrder, startPayment } from '../../api/client';
import type { Order } from '../../api/types';
import { Button } from '../../components/Button';
import { HoldTimer } from '../../components/HoldTimer';
import { TextField } from '../../components/TextField';
import { Empty, ErrorState, PageTitle } from '../../components/States';
import { formatMoney } from '../../lib/money';
import { isPhone } from '../../lib/validation';
import { newIdempotencyKey, readSession, removeSession, writeSession } from '../../lib/storage';
import type { CheckoutOrderState } from './DetailsPage';

interface PayState {
  paymentStarted: boolean;
  unknown: boolean;
}

interface PayForm {
  provider: 'mpesa' | 'card' | 'fake';
  phone: string;
}

export function PayPage() {
  const navigate = useNavigate();
  const stored = readSession<CheckoutOrderState>('checkout-order');
  const [order, setOrder] = useState<Order | null>(stored?.order ?? null);
  const [terminalError, setTerminalError] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const lock = useRef(false);

  const orderId = stored?.order.id ?? '';
  const stateKey = `checkout-pay-state-${orderId}`;
  const keyKey = `checkout-pay-key-${orderId}`;
  const initialState = readSession<PayState>(stateKey) ?? {
    paymentStarted: false,
    unknown: false,
  };
  const [paymentStarted, setPaymentStarted] = useState(initialState.paymentStarted);
  const [unknown, setUnknown] = useState(initialState.unknown);
  const fakeEnabled = import.meta.env.VITE_ENABLE_FAKE_PAYMENT === 'true';

  const { register, handleSubmit, watch, formState: { errors } } = useForm<PayForm>({
    defaultValues: { provider: fakeEnabled ? 'fake' : 'mpesa', phone: stored?.phone ?? '' },
  });
  const provider = watch('provider');

  const orderQuery = useQuery({
    queryKey: ['checkout-order', orderId],
    queryFn: () => getOrder(orderId),
    enabled: Boolean(orderId) && paymentStarted,
    refetchInterval: (query) =>
      query.state.data?.status === 'pending' && paymentStarted ? 1500 : false,
  });

  useEffect(() => {
    const next = orderQuery.data;
    if (!next) return;
    setOrder(next);
    if (next.status === 'paid') {
      removeSession(stateKey);
      navigate(`/tickets/${next.id}`, { replace: true });
    } else if (next.status === 'rejected' || next.status === 'expired') {
      setTerminalError('The payment was not accepted and the order closed. Choose tickets again.');
    } else if (next.status === 'refunded') {
      setTerminalError('This order was refunded.');
    }
  }, [orderQuery.data, navigate, stateKey]);

  useEffect(() => {
    if (!stored) return;
    if (stored.order.status === 'paid') {
      navigate(`/tickets/${stored.order.id}`, { replace: true });
    }
  }, [navigate, stored]);

  if (!stored || !order) {
    return (
      <div className="space-y-4">
        <PageTitle>Pay</PageTitle>
        <Empty
          title="No order to pay for"
          body="Choose an event and pick tickets first."
          action={{ label: 'Browse events', to: '/' }}
        />
      </div>
    );
  }

  const eventId = stored.eventId;

  function persist(next: PayState) {
    writeSession(stateKey, next);
  }

  async function pay(values: PayForm) {
    if (lock.current || submitting || paymentStarted || !order) return;
    lock.current = true;
    setError(null);
    setSubmitting(true);
    try {
      const idempotencyKey =
        readSession<string>(keyKey) ??
        (() => {
          const key = newIdempotencyKey();
          writeSession(keyKey, key);
          return key;
        })();
      await startPayment(
        {
          order_id: order.id!,
          amount_cents: order.total_cents!,
          currency_code: order.currency_code || 'KES',
          provider: values.provider,
          phone: values.provider === 'mpesa' ? values.phone.trim() : undefined,
        },
        idempotencyKey,
      );
      setPaymentStarted(true);
      setUnknown(false);
      persist({ paymentStarted: true, unknown: false });
    } catch (err) {
      if (err instanceof ApiError && (err.status === 0 || err.status >= 500)) {
        setPaymentStarted(true);
        setUnknown(true);
        persist({ paymentStarted: true, unknown: true });
      } else {
        setError(
          err instanceof Error
            ? err.message
            : 'Payment could not be started. Check your details and try again.',
        );
      }
    } finally {
      setSubmitting(false);
      lock.current = false;
    }
  }

  function handleExpire() {
    if (paymentStarted) return;
    removeSession(stateKey);
    removeSession('checkout-order');
    navigate(`/events/${eventId}`, {
      replace: true,
      state: { message: 'Hold expired. Choose tickets again.' },
    });
  }

  const waiting = paymentStarted && order.status === 'pending' && !terminalError;

  if (terminalError) {
    return (
      <div className="space-y-4">
        <PageTitle>Pay</PageTitle>
        <ErrorState title="Payment not completed" message={terminalError} />
        <Link to={`/events/${eventId}`} className="font-bold">
          Choose tickets again
        </Link>
      </div>
    );
  }

  return (
    <div className="space-y-5">
      <PageTitle>Pay</PageTitle>
      <p className="text-lg font-bold">
        {formatMoney(order.total_cents || 0, order.currency_code || 'KES')}
      </p>
      <HoldTimer expiresAt={stored.holdExpiresAt} onExpire={handleExpire} paused={paymentStarted} />

      {error ? <ErrorState title="Payment failed" message={error} /> : null}
      {unknown ? (
        <div role="alert" className="rounded-xl border-2 border-marigold bg-white p-4">
          <p className="font-bold text-ink">Payment result unknown</p>
          <p className="text-base">
            We are still checking with the provider. Do not pay again until this is resolved.
          </p>
        </div>
      ) : null}

      {waiting ? (
        <div role="status" className="rounded-xl border border-line bg-white p-4">
          <p className="font-bold">Waiting for payment confirmation…</p>
          {!unknown ? <p className="text-base text-muted">Keep this page open.</p> : null}
        </div>
      ) : (
        <form
          className="space-y-4"
          onSubmit={(event) => {
            event.preventDefault();
            void handleSubmit(pay)(event);
          }}
        >
          <fieldset className="space-y-2">
            <legend className="text-sm font-bold text-ink">Payment method</legend>
            <label className="flex min-h-12 items-center gap-3 rounded-lg border-2 border-field bg-white px-3">
              <input type="radio" value="mpesa" {...register('provider')} />
              <span className="font-bold">M-Pesa</span>
            </label>
            <label className="flex min-h-12 items-center gap-3 rounded-lg border-2 border-field bg-white px-3">
              <input type="radio" value="card" {...register('provider')} />
              <span className="font-bold">Card</span>
            </label>
            {fakeEnabled ? (
              <label className="flex min-h-12 items-center gap-3 rounded-lg border-2 border-field bg-white px-3">
                <input type="radio" value="fake" {...register('provider')} />
                <span className="font-bold">Test payment (fake provider)</span>
              </label>
            ) : null}
          </fieldset>

          {provider === 'mpesa' ? (
            <TextField
              label="M-Pesa phone number"
              type="tel"
              inputMode="tel"
              autoComplete="tel"
              error={errors.phone?.message}
              {...register('phone', {
                validate: (value) =>
                  provider !== 'mpesa' || !value ? true : isPhone(value) || 'Enter a valid phone number',
              })}
            />
          ) : null}

          <Button type="submit" fullWidth loading={submitting || paymentStarted}>
            Pay {formatMoney(order.total_cents || 0, order.currency_code || 'KES')}
          </Button>
        </form>
      )}
    </div>
  );
}
