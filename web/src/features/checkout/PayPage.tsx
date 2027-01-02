import { useQuery } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';
import { useForm } from 'react-hook-form';
import { Link, useNavigate } from 'react-router';
import {
  ApiError,
  getOrder,
  getPayment,
  listPaymentProviders,
  startPayment,
} from '../../api/client';
import type { Order, PaymentProvider } from '../../api/types';
import { Button } from '../../components/Button';
import { HoldTimer } from '../../components/HoldTimer';
import { TextField } from '../../components/TextField';
import { Empty, ErrorState, PageTitle } from '../../components/States';
import { formatMoney } from '../../lib/money';
import { isPhone } from '../../lib/validation';
import { newIdempotencyKey, readSession, removeSession, writeSession } from '../../lib/storage';
import type { CheckoutOrderState } from './DetailsPage';

interface PayForm {
  provider: PaymentProvider;
  phone: string;
}

interface PayState {
  paymentStarted: boolean;
  unknown: boolean;
  paymentId?: string;
  attempt?: PayForm;
}

const PROVIDER_LABELS: Record<PaymentProvider, string> = {
  mpesa: 'M-Pesa',
  card: 'Card',
  fake: 'Test payment (fake provider)',
};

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
  const [paymentId, setPaymentId] = useState<string | null>(initialState.paymentId ?? null);
  const lastAttempt = useRef<PayForm | null>(initialState.attempt ?? null);
  const fakeEnabled = import.meta.env.VITE_ENABLE_FAKE_PAYMENT === 'true';

  const {
    register,
    handleSubmit,
    watch,
    getValues,
    setValue,
    formState: { errors },
  } = useForm<PayForm>({
    defaultValues: { provider: fakeEnabled ? 'fake' : 'mpesa', phone: stored?.phone ?? '' },
  });
  const provider = watch('provider');

  const providersQuery = useQuery({
    queryKey: ['payment-providers'],
    queryFn: listPaymentProviders,
    staleTime: 60_000,
  });
  const visibleProviders =
    providersQuery.data === undefined
      ? null
      : providersQuery.data.filter((name) => name !== 'fake' || fakeEnabled);

  useEffect(() => {
    if (!providersQuery.data) return;
    const visible = providersQuery.data.filter((name) => name !== 'fake' || fakeEnabled);
    if (visible.length > 0 && !visible.includes(provider)) {
      setValue('provider', visible[0]);
    }
  }, [providersQuery.data, fakeEnabled, provider, setValue]);

  const orderQuery = useQuery({
    queryKey: ['checkout-order', orderId],
    queryFn: () => getOrder(orderId),
    enabled: Boolean(orderId) && paymentStarted,
    refetchInterval: (query) =>
      query.state.data?.status === 'pending' && paymentStarted ? 1500 : false,
  });

  const paymentQuery = useQuery({
    queryKey: ['checkout-payment', paymentId],
    queryFn: () => getPayment(paymentId!),
    enabled: Boolean(paymentId) && paymentStarted && !unknown,
    refetchInterval: (query) => (query.state.data?.status === 'pending' ? 1500 : false),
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
    if (paymentQuery.data?.status !== 'failed') return;
    removeSession(keyKey);
    setPaymentStarted(false);
    setUnknown(false);
    setPaymentId(null);
    lastAttempt.current = null;
    setError('The payment failed. Your order is still valid, so you can try again.');
    writeSession(stateKey, { paymentStarted: false, unknown: false } satisfies PayState);
  }, [paymentQuery.data, keyKey, stateKey]);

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
    if (lock.current || submitting || !order) return;
    if (paymentStarted && !unknown) return;
    lock.current = true;
    lastAttempt.current = values;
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
      const payment = await startPayment(
        {
          order_id: order.id!,
          amount_cents: order.total_cents!,
          currency_code: order.currency_code || 'KES',
          provider: values.provider,
          phone: values.provider === 'mpesa' ? values.phone.trim() : undefined,
        },
        idempotencyKey,
      );
      if (payment.status === 'failed') {
        removeSession(keyKey);
        setPaymentStarted(false);
        setUnknown(false);
        setPaymentId(null);
        lastAttempt.current = null;
        setError('The payment failed. Your order is still valid, so you can try again.');
        persist({ paymentStarted: false, unknown: false });
        return;
      }
      setPaymentStarted(true);
      setUnknown(false);
      setPaymentId(payment.id ?? null);
      persist({ paymentStarted: true, unknown: false, paymentId: payment.id });
    } catch (err) {
      if (err instanceof ApiError && (err.status === 0 || err.status >= 500)) {
        setPaymentStarted(true);
        setUnknown(true);
        setPaymentId(null);
        persist({ paymentStarted: true, unknown: true, attempt: values });
      } else {
        removeSession(keyKey);
        setPaymentStarted(false);
        setUnknown(false);
        setPaymentId(null);
        lastAttempt.current = null;
        persist({ paymentStarted: false, unknown: false });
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
  const paymentUnavailable = visibleProviders !== null && visibleProviders.length === 0;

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
            We are still checking with the provider. Resend this request safely; do not start a new
            payment.
          </p>
          <Button
            type="button"
            variant="secondary"
            loading={submitting}
            onClick={() => {
              const values = lastAttempt.current ?? getValues();
              void pay(values);
            }}
          >
            Resend payment request
          </Button>
        </div>
      ) : null}

      {waiting ? (
        <div role="status" className="rounded-xl border border-line bg-white p-4">
          <p className="font-bold">Waiting for payment confirmation…</p>
          {!unknown ? <p className="text-base text-ink-muted">Keep this page open.</p> : null}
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
                  <input type="radio" value={name} {...register('provider')} />
                  <span className="font-bold">{PROVIDER_LABELS[name]}</span>
                </label>
              ))
            )}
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

          <Button
            type="submit"
            fullWidth
            loading={submitting || paymentStarted}
            disabled={paymentUnavailable}
          >
            Pay {formatMoney(order.total_cents || 0, order.currency_code || 'KES')}
          </Button>
        </form>
      )}
      <p className="text-sm text-ink-muted">
        <Link to={`/events/${eventId}`}>Back to event</Link>
      </p>
    </div>
  );
}
