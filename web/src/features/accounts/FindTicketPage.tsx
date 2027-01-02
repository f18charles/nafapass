import { useForm } from 'react-hook-form';
import { useState } from 'react';
import { Link } from 'react-router';
import { ApiError, findMyTickets, requestGuestOtp, verifyGuestPhone } from '../../api/client';
import { setGuestToken } from '../../api/auth';
import type { OrderTickets } from '../../api/types';
import { Button } from '../../components/Button';
import { TextField } from '../../components/TextField';
import { Empty, ErrorState, Loading, PageTitle } from '../../components/States';
import { isPhone } from '../../lib/validation';

interface FindForm {
  phone: string;
  code: string;
}

export function FindTicketPage() {
  const [stage, setStage] = useState<'phone' | 'code' | 'done'>('phone');
  const [busy, setBusy] = useState(false);
  const [loadingTickets, setLoadingTickets] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [tickets, setTickets] = useState<OrderTickets[]>([]);
  const {
    register,
    handleSubmit,
    getValues,
    formState: { errors },
  } = useForm<FindForm>({ defaultValues: { phone: '', code: '' } });

  async function sendCode() {
    setError(null);
    setBusy(true);
    try {
      await requestGuestOtp(getValues('phone').trim());
      setStage('code');
    } catch (err) {
      if (err instanceof ApiError && err.status === 429) {
        setError('Too many attempts. Wait a few minutes and try again.');
      } else {
        setError(err instanceof Error ? err.message : 'Could not send the code.');
      }
    } finally {
      setBusy(false);
    }
  }

  async function verify(values: FindForm) {
    setError(null);
    setBusy(true);
    try {
      const verified = await verifyGuestPhone({
        phone: values.phone.trim(),
        code: values.code.trim(),
      });
      setGuestToken(verified.guest_token);
      setLoadingTickets(true);
      const found = await findMyTickets();
      setTickets(found);
      setStage('done');
    } catch (err) {
      if (err instanceof ApiError && (err.code === 'identity.invalid_code' || err.status === 400)) {
        setError('The code is wrong or expired. Check the code and try again.');
      } else if (err instanceof ApiError && err.status === 429) {
        setError('Too many attempts. Wait a few minutes and try again.');
      } else {
        setError(err instanceof Error ? err.message : 'Could not find your tickets.');
      }
    } finally {
      setBusy(false);
      setLoadingTickets(false);
    }
  }

  const phone = getValues('phone');

  return (
    <div className="space-y-5">
      <PageTitle>Find my ticket</PageTitle>
      {error ? <ErrorState title="Could not find tickets" message={error} /> : null}

      {stage === 'phone' ? (
        <form
          className="space-y-4"
          onSubmit={(event) => {
            event.preventDefault();
            void handleSubmit(sendCode)(event);
          }}
        >
          <TextField
            label="Phone number"
            type="tel"
            inputMode="tel"
            autoComplete="tel"
            placeholder="0712345678"
            help="Use the phone number from your booking."
            error={errors.phone?.message}
            {...register('phone', {
              required: 'Enter your phone number',
              validate: (value) => isPhone(value) || 'Enter a valid Kenyan phone number',
            })}
          />
          <Button type="submit" fullWidth loading={busy}>
            Send phone code
          </Button>
        </form>
      ) : null}

      {stage === 'code' ? (
        <form
          className="space-y-4"
          onSubmit={(event) => {
            event.preventDefault();
            void handleSubmit(verify)(event);
          }}
        >
          <p className="rounded-card border border-line bg-surface p-4 text-base">
            Code sent to <strong>{phone}</strong>.
          </p>
          <TextField
            label="Phone code"
            inputMode="numeric"
            autoComplete="one-time-code"
            error={errors.code?.message}
            {...register('code', { required: 'Enter the code sent to your phone' })}
          />
          <Button type="submit" fullWidth loading={busy || loadingTickets}>
            Verify and find tickets
          </Button>
          <Button
            variant="secondary"
            fullWidth
            disabled={busy}
            onClick={() => {
              setStage('phone');
              setError(null);
            }}
          >
            Change phone number
          </Button>
        </form>
      ) : null}

      {stage === 'done' ? (
        <div className="space-y-4">
          {loadingTickets ? <Loading label="Looking up tickets…" /> : null}
          {!loadingTickets && tickets.length === 0 ? (
            <Empty
              title="No tickets found"
              body="No paid tickets match that phone number yet."
            />
          ) : null}
          {tickets.length > 0 ? (
            <ul className="space-y-3">
              {tickets.map((order) => (
                <li key={order.order_id} className="rounded-card border border-line bg-surface p-4">
                  <p className="font-display text-xl font-bold">{order.event_name || 'Event'}</p>
                  <p className="text-base">{order.venue_name}</p>
                  <p className="text-sm text-ink-muted">
                    {order.ticket_count} ticket{order.ticket_count === 1 ? '' : 's'} · Order{' '}
                    {order.order_id}
                  </p>
                  <Link to={`/tickets/${order.order_id}`} className="mt-2 inline-block font-bold">
                    View tickets
                  </Link>
                </li>
              ))}
            </ul>
          ) : null}
          <Button
            variant="secondary"
            fullWidth
            onClick={() => {
              setStage('phone');
              setTickets([]);
            }}
          >
            Find another booking
          </Button>
        </div>
      ) : null}

      <p className="text-sm text-ink-muted">
        <Link to="/">Back to events</Link>
      </p>
    </div>
  );
}
