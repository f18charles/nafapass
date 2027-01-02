import { useState } from 'react';
import { useForm } from 'react-hook-form';
import { useNavigate } from 'react-router';
import {
  ApiError,
  addTicketType,
  createEvent,
  payDeposit,
  publishEvent,
} from '../../api/client';
import { getSessionOrgId } from '../../api/auth';
import { Button } from '../../components/Button';
import { TextField } from '../../components/TextField';
import { ErrorState, PageTitle } from '../../components/States';
import { formatDateTime } from '../../lib/dates';
import { formatMoney } from '../../lib/money';
import { newIdempotencyKey } from '../../lib/storage';
import { isPhone } from '../../lib/validation';
import { requiredDeposit } from './MoneyPage';

interface DetailsForm {
  name: string;
  description: string;
  venue_name: string;
  timezone: string;
  starts_at: string;
  ends_at: string;
  per_id_limit: number;
}

interface TicketDraft {
  name: string;
  price_kes: string;
  capacity: string;
}

function localInputToIso(value: string): string {
  return new Date(value).toISOString();
}

export function NewEventPage() {
  const navigate = useNavigate();
  const [step, setStep] = useState<1 | 2 | 3>(1);
  const [ticketTypes, setTicketTypes] = useState<TicketDraft[]>([
    { name: 'General', price_kes: '0', capacity: '50' },
  ]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [createdEventId, setCreatedEventId] = useState<string | null>(null);
  const [phone, setPhone] = useState('');
  const {
    register,
    handleSubmit,
    getValues,
    formState: { errors },
  } = useForm<DetailsForm>({
    defaultValues: {
      name: '',
      description: '',
      venue_name: '',
      timezone: 'Africa/Nairobi',
      starts_at: '',
      ends_at: '',
      per_id_limit: 4,
    },
  });

  function validateDetails() {
    void handleSubmit(
      () => setStep(2),
      () => undefined,
    )();
  }

  function validateTickets() {
    if (ticketTypes.length === 0) {
      setError('Add at least one ticket type.');
      return;
    }
    for (const type of ticketTypes) {
      const price = Number(type.price_kes);
      const capacity = Number(type.capacity);
      if (!type.name.trim()) {
        setError('Every ticket type needs a name.');
        return;
      }
      if (!Number.isFinite(price) || price < 0) {
        setError('Ticket price must be zero or more.');
        return;
      }
      if (price > 0 && price < 100) {
        setError('Paid ticket price must be at least KES 100.');
        return;
      }
      if (!Number.isInteger(capacity) || capacity < 0) {
        setError('Capacity must be a whole number of zero or more.');
        return;
      }
    }
    setError(null);
    setStep(3);
  }

  const details = getValues();
  const expectedGrossCents = ticketTypes.reduce(
    (sum, type) => sum + Math.round(Number(type.price_kes) * 100) * Number(type.capacity),
    0,
  );
  const depositRequired = expectedGrossCents > 0 ? requiredDeposit(expectedGrossCents) : 0;

  async function create() {
    const values = getValues();
    setError(null);
    if (depositRequired > 0 && !isPhone(phone)) {
      setError('Enter a valid M-Pesa phone number for the deposit.');
      return;
    }
    setBusy(true);
    try {
      let eventId = createdEventId;
      if (!eventId) {
        const event = await createEvent({
          name: values.name.trim(),
          description: values.description.trim(),
          venue_name: values.venue_name.trim(),
          timezone: values.timezone.trim() || 'Africa/Nairobi',
          starts_at: localInputToIso(values.starts_at),
          ends_at: localInputToIso(values.ends_at),
          per_id_limit: Number(values.per_id_limit) || 4,
        });
        if (!event.id) throw new Error('The service returned an event without an id.');
        eventId = event.id;
        for (const type of ticketTypes) {
          await addTicketType(eventId, {
            name: type.name.trim(),
            price_cents: Math.round(Number(type.price_kes) * 100),
            currency_code: 'KES',
            capacity: Number(type.capacity),
            on_sale_from: new Date().toISOString(),
            on_sale_to: localInputToIso(values.starts_at),
            on_sale: true,
          });
        }
        setCreatedEventId(eventId);
      }
      if (depositRequired > 0) {
        const orgId = getSessionOrgId();
        if (!orgId) throw new Error('Your session has no organisation. Sign in again.');
        await payDeposit(
          {
            event_id: eventId,
            org_id: orgId,
            expected_gross_cents: expectedGrossCents,
            amount_cents: depositRequired,
            currency_code: 'KES',
            provider: 'mpesa',
            phone: phone.trim(),
          },
          newIdempotencyKey(),
        );
      }
      await publishEvent(eventId);
      navigate(`/organise/events/${eventId}`, { replace: true });
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Could not create the event.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="space-y-5">
      <PageTitle>New event</PageTitle>
      <p className="text-sm font-bold text-ink-muted">Step {step} of 3</p>
      {error ? <ErrorState title="Could not continue" message={error} /> : null}

      {step === 1 ? (
        <form
          className="space-y-4"
          onSubmit={(event) => {
            event.preventDefault();
            validateDetails();
          }}
        >
          <TextField
            label="Event name"
            error={errors.name?.message}
            {...register('name', { required: 'Enter an event name' })}
          />
          <TextField label="Description" {...register('description')} />
          <TextField
            label="Venue"
            error={errors.venue_name?.message}
            {...register('venue_name', { required: 'Enter a venue' })}
          />
          <TextField
            label="Starts at"
            type="datetime-local"
            error={errors.starts_at?.message}
            {...register('starts_at', { required: 'Enter a start time' })}
          />
          <TextField
            label="Ends at"
            type="datetime-local"
            error={errors.ends_at?.message}
            {...register('ends_at', {
              required: 'Enter an end time',
              validate: (value) =>
                new Date(value).getTime() > new Date(getValues('starts_at')).getTime() ||
                'End time must be after the start time',
            })}
          />
          <TextField
            label="Tickets per ID"
            type="number"
            inputMode="numeric"
            error={errors.per_id_limit?.message}
            {...register('per_id_limit', {
              valueAsNumber: true,
              min: { value: 1, message: 'Use at least 1' },
              required: 'Enter a per-ID limit',
            })}
          />
          <Button type="submit" fullWidth>
            Next: ticket types
          </Button>
        </form>
      ) : null}

      {step === 2 ? (
        <div className="space-y-4">
          <div className="space-y-3">
            {ticketTypes.map((type, index) => (
              <div key={index} className="space-y-3 rounded-xl border border-line bg-white p-4">
                <TextField
                  label={`Ticket type ${index + 1} name`}
                  value={type.name}
                  onChange={(event) => {
                    const next = [...ticketTypes];
                    next[index] = { ...next[index], name: event.target.value };
                    setTicketTypes(next);
                  }}
                />
                <TextField
                  label="Price (KES)"
                  type="number"
                  inputMode="decimal"
                  value={type.price_kes}
                  onChange={(event) => {
                    const next = [...ticketTypes];
                    next[index] = { ...next[index], price_kes: event.target.value };
                    setTicketTypes(next);
                  }}
                />
                <TextField
                  label="Capacity"
                  type="number"
                  inputMode="numeric"
                  value={type.capacity}
                  onChange={(event) => {
                    const next = [...ticketTypes];
                    next[index] = { ...next[index], capacity: event.target.value };
                    setTicketTypes(next);
                  }}
                />
                {ticketTypes.length > 1 ? (
                  <Button
                    variant="secondary"
                    onClick={() => setTicketTypes(ticketTypes.filter((_, i) => i !== index))}
                  >
                    Remove ticket type
                  </Button>
                ) : null}
              </div>
            ))}
          </div>
          <Button
            variant="secondary"
            fullWidth
            onClick={() =>
              setTicketTypes([
                ...ticketTypes,
                { name: 'VIP', price_kes: '1000', capacity: '10' },
              ])
            }
          >
            Add another ticket type
          </Button>
          <Button fullWidth onClick={validateTickets}>
            Next: review
          </Button>
          <Button variant="secondary" fullWidth onClick={() => setStep(1)}>
            Back
          </Button>
        </div>
      ) : null}

      {step === 3 ? (
        <div className="space-y-4">
          <div className="rounded-xl border border-line bg-white p-4">
            <h2 className="font-display text-xl font-bold">{details.name}</h2>
            <p className="text-base">{formatDateTime(localInputToIso(details.starts_at))}</p>
            <p className="text-sm text-ink-muted">{details.venue_name}</p>
            <p className="mt-2 text-base">Limit: {details.per_id_limit} per ID</p>
          </div>
          <ul className="space-y-2">
            {ticketTypes.map((type, index) => (
              <li key={index} className="rounded-xl border border-line bg-white p-3">
                <p className="font-bold">{type.name}</p>
                <p className="text-base">
                  {formatMoney(Math.round(Number(type.price_kes) * 100))} · {type.capacity} seats
                </p>
              </li>
            ))}
          </ul>
          <div className="space-y-3 rounded-card border border-line bg-surface p-4">
            <h2 className="font-display text-xl font-bold">Deposit</h2>
            <p className="text-base">
              Expected gross at capacity: {formatMoney(expectedGrossCents)}
            </p>
            <p className="text-base font-bold">
              Required deposit: {depositRequired > 0 ? formatMoney(depositRequired) : 'None (free event)'}
            </p>
            {depositRequired > 0 ? (
              <>
                <p className="text-sm text-ink-muted">
                  Refundable deposit: 5% of expected gross, minimum KES 2,000.
                </p>
                <TextField
                  label="M-Pesa phone number for deposit"
                  type="tel"
                  inputMode="tel"
                  value={phone}
                  onChange={(event) => setPhone(event.target.value)}
                />
              </>
            ) : null}
          </div>
          <Button fullWidth loading={busy} onClick={() => void create()}>
            {depositRequired > 0 ? 'Pay deposit and publish' : 'Create and publish event'}
          </Button>
          <Button variant="secondary" fullWidth disabled={busy} onClick={() => setStep(2)}>
            Back
          </Button>
        </div>
      ) : null}
    </div>
  );
}
