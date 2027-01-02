import { useForm } from 'react-hook-form';
import { useState } from 'react';
import { Link, useNavigate } from 'react-router';
import {
  checkoutOrder,
  placeHold,
  requestGuestOtp,
  verifyGuestPhone,
  ApiError,
} from '../../api/client';
import { setGuestToken } from '../../api/auth';
import type { Order } from '../../api/types';
import { Button } from '../../components/Button';
import { TextField } from '../../components/TextField';
import { Empty, ErrorState, PageTitle } from '../../components/States';
import { isPhone } from '../../lib/validation';
import { newIdempotencyKey, readSession, writeSession } from '../../lib/storage';

interface Selection {
  eventId: string;
  eventName?: string;
  items: { ticket_type_id: string; quantity: number }[];
  perIdLimit: number;
}

interface DetailsForm {
  name: string;
  phone: string;
  id_number: string;
  code: string;
}

export interface CheckoutOrderState {
  order: Order;
  holdExpiresAt: string;
  eventId: string;
  eventName?: string;
  phone: string;
}

export function DetailsPage() {
  const navigate = useNavigate();
  const selection = readSession<Selection>('checkout-selection');
  const [stage, setStage] = useState<'details' | 'code'>('details');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const {
    register,
    handleSubmit,
    getValues,
    watch,
    formState: { errors },
  } = useForm<DetailsForm>({
    defaultValues: { name: '', phone: '', id_number: '', code: '' },
  });

  if (!selection) {
    return (
      <div className="space-y-4">
        <PageTitle>Checkout</PageTitle>
        <Empty
          title="No tickets selected"
          body="Choose an event and pick tickets first."
          action={{ label: 'Browse events', to: '/' }}
        />
      </div>
    );
  }

  const phone = watch('phone');
  const idNumber = watch('id_number');

  async function sendCode() {
    const ok = await handleSubmit(
      () => true,
      () => false,
    )();
    if (!ok) return;
    setError(null);
    setBusy(true);
    try {
      await requestGuestOtp(getValues('phone').trim());
      setStage('code');
    } catch (err) {
      setError(
        err instanceof ApiError && err.status === 429
          ? 'Too many attempts. Wait a few minutes and try again.'
          : err instanceof Error
            ? err.message
            : 'Could not send the code.',
      );
    } finally {
      setBusy(false);
    }
  }

  async function verifyAndHold(values: DetailsForm) {
    setError(null);
    setBusy(true);
    try {
      const verified = await verifyGuestPhone({
        phone: values.phone.trim(),
        code: values.code.trim(),
        national_id: values.id_number.trim(),
      });
      setGuestToken(verified.guest_token);
      const hold = await placeHold({
        event_id: selection!.eventId,
        items: selection!.items,
      });
      if (!hold.hold_token || !hold.expires_at) {
        throw new ApiError(500, 'invalid_response', 'The service returned an invalid hold.');
      }
      const idempotencyKey = newIdempotencyKey();
      const order = await checkoutOrder(
        {
          hold_token: hold.hold_token,
          guest: {
            name: values.name.trim(),
            phone: values.phone.trim(),
            national_id: values.id_number.trim(),
          },
        },
        idempotencyKey,
      );
      if (order.status === 'paid') {
        navigate(`/tickets/${order.id}`, { replace: true });
        return;
      }
      writeSession('checkout-order', {
        order,
        holdExpiresAt: hold.expires_at,
        eventId: selection!.eventId,
        eventName: selection!.eventName,
        phone: values.phone.trim(),
      } satisfies CheckoutOrderState);
      navigate('/checkout/pay', { replace: true });
    } catch (err) {
      if (err instanceof ApiError) {
        if (err.code === 'identity.invalid_code' || err.status === 400) {
          setError('The code is wrong or expired. Check the code and try again.');
          return;
        }
        if (err.code === 'booking.id_limit_reached') {
          setError('The ticket limit for this ID has been reached. Choose fewer tickets.');
          return;
        }
        if (err.status === 429) {
          setError('Too many attempts. Wait a few minutes and try again.');
          return;
        }
        if (err.code === 'booking.hold_expired') {
          setError('Your hold expired. Go back and choose tickets again.');
          return;
        }
        setError(err.message);
      } else {
        setError('Could not complete the booking. Try again.');
      }
    } finally {
      setBusy(false);
    }
  }

  const totalQuantity = selection.items.reduce((sum, item) => sum + item.quantity, 0);

  return (
    <div className="space-y-5">
      <PageTitle>Checkout details</PageTitle>
      <p className="text-base">
        {selection.eventName || 'Selected event'} — {totalQuantity} ticket
        {totalQuantity === 1 ? '' : 's'}
      </p>

      {error ? (
        <ErrorState title="Could not continue" message={error} />
      ) : null}

      {stage === 'details' ? (
        <form
          className="space-y-4"
          onSubmit={(event) => {
            event.preventDefault();
            void sendCode();
          }}
        >
          <TextField
            label="Full name"
            autoComplete="name"
            error={errors.name?.message}
            {...register('name', { required: 'Enter your name' })}
          />
          <TextField
            label="Phone number"
            type="tel"
            inputMode="tel"
            autoComplete="tel"
            placeholder="0712345678"
            error={errors.phone?.message}
            help="We send a one-time code to this phone."
            {...register('phone', {
              required: 'Enter your phone number',
              validate: (value) => isPhone(value) || 'Enter a valid Kenyan phone number',
            })}
          />
          <TextField
            label="ID or passport number"
            error={errors.id_number?.message}
            help="Used only to enforce the per-ID ticket limit."
            {...register('id_number', { required: 'Enter your ID or passport number' })}
          />
          <Button type="submit" fullWidth loading={busy}>
            Send phone code
          </Button>
        </form>
      ) : (
        <form
          className="space-y-4"
          onSubmit={(event) => {
            event.preventDefault();
            void handleSubmit(verifyAndHold)(event);
          }}
        >
          <p className="rounded-xl border border-line bg-white p-4 text-base">
            Code sent to <strong>{phone}</strong>. ID ending {idNumber.slice(-4)}.
          </p>
          <TextField
            label="Phone code"
            inputMode="numeric"
            autoComplete="one-time-code"
            error={errors.code?.message}
            {...register('code', { required: 'Enter the code sent to your phone' })}
          />
          <Button type="submit" fullWidth loading={busy}>
            Verify and continue
          </Button>
          <Button
            variant="secondary"
            fullWidth
            disabled={busy}
            onClick={() => {
              setStage('details');
              setError(null);
            }}
          >
            Change details
          </Button>
        </form>
      )}
      <p className="text-sm text-ink-muted">
        <Link to={`/events/${selection.eventId}`}>Back to event</Link>
      </p>
    </div>
  );
}
