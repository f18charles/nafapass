import { BrowserQRCodeReader, type IScannerControls } from '@zxing/browser';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useForm } from 'react-hook-form';
import { Link, useParams } from 'react-router';
import { ApiError, checkInTicket, getGateDashboard, listGateEvents } from '../../api/client';
import { Button } from '../../components/Button';
import { ScanResult, type ScanVariant } from '../../components/ScanResult';
import { TextField } from '../../components/TextField';
import { Empty, ErrorState, Loading, PageTitle } from '../../components/States';
import { formatDateTime } from '../../lib/dates';
import { newIdempotencyKey } from '../../lib/storage';
import { normalizeCode } from '../../lib/validation';

export function GateScanPage() {
  const { eventId = '' } = useParams();
  const queryClient = useQueryClient();
  const videoRef = useRef<HTMLVideoElement>(null);
  const [result, setResult] = useState<{ variant: ScanVariant; detail?: string } | null>(null);
  const [cameraError, setCameraError] = useState<string | null>(null);
  const [checking, setChecking] = useState(false);
  const [scanSession, setScanSession] = useState(0);
  const lock = useRef(false);
  const retry = useRef<{ code: string; key: string } | null>(null);
  const { register, handleSubmit, reset, formState: { errors } } = useForm<{ code: string }>({
    defaultValues: { code: '' },
  });

  const dashboard = useQuery({
    queryKey: ['gate-dashboard', eventId],
    queryFn: () => getGateDashboard(eventId),
    enabled: Boolean(eventId),
    refetchInterval: 3000,
  });
  const events = useQuery({ queryKey: ['gate-events'], queryFn: listGateEvents });
  const event = events.data?.find((item) => item.event_id === eventId);

  const handleCheck = useCallback(
    async (rawCode: string) => {
      const code = normalizeCode(rawCode);
      if (!code || lock.current) return;
      lock.current = true;
      setChecking(true);
      const idempotencyKey =
        retry.current?.code === code ? retry.current.key : newIdempotencyKey();
      try {
        const response = await checkInTicket(
          { code, event_id: eventId },
          idempotencyKey,
        );
        retry.current = null;
        if (response.status === 'admitted') {
          setResult({ variant: 'admitted' });
          void queryClient.invalidateQueries({ queryKey: ['gate-dashboard', eventId] });
        } else if (response.status === 'already_used') {
          setResult({
            variant: 'already_used',
            detail: response.scanned_at
              ? `Already used at ${formatDateTime(response.scanned_at)}`
              : undefined,
          });
        } else if (response.status === 'void') {
          setResult({ variant: 'not_valid', detail: 'This ticket is void.' });
        } else {
          setResult({ variant: 'not_valid' });
        }
      } catch (error) {
        if (error instanceof ApiError) {
          if (error.status === 429) {
            retry.current = null;
            setResult({
              variant: 'not_valid',
              detail: 'Too many wrong attempts. Wait before trying again.',
            });
          } else if (error.status === 403) {
            retry.current = null;
            setResult({
              variant: 'not_valid',
              detail: 'Your account is not assigned to this event.',
            });
          } else {
            retry.current = { code, key: idempotencyKey };
            setResult({ variant: 'could_not_check' });
          }
        } else {
          retry.current = { code, key: idempotencyKey };
          setResult({ variant: 'could_not_check' });
        }
      } finally {
        setChecking(false);
        lock.current = false;
      }
    },
    [eventId, queryClient],
  );

  useEffect(() => {
    if (result || !videoRef.current) return;
    let cancelled = false;
    let controls: IScannerControls | undefined;
    setCameraError(null);
    const reader = new BrowserQRCodeReader();
    reader
      .decodeFromVideoDevice(undefined, videoRef.current, (decoded) => {
        if (decoded && !lock.current) {
          void handleCheck(decoded.getText());
        }
      })
      .then((scannerControls) => {
        controls = scannerControls;
        if (cancelled) scannerControls.stop();
      })
      .catch(() => {
        if (!cancelled) {
          setCameraError('Camera unavailable. Allow camera access or type the code below.');
        }
      });
    return () => {
      cancelled = true;
      controls?.stop();
    };
  }, [handleCheck, result, scanSession]);

  if (result) {
    return (
      <ScanResult
        variant={result.variant}
        detail={result.detail}
        onDismiss={() => {
          setResult(null);
          setScanSession((value) => value + 1);
        }}
      />
    );
  }

  if (events.isLoading) return <Loading label="Loading event…" />;
  if (events.isError) {
    return (
      <ErrorState
        title="Could not load event"
        message={events.error instanceof Error ? events.error.message : 'Try again.'}
        onRetry={() => void events.refetch()}
      />
    );
  }
  if (!event) {
    return (
      <div className="space-y-4">
        <PageTitle>Scan tickets</PageTitle>
        <Empty title="Event not assigned" action={{ label: 'Back to events', to: '/gate' }} />
      </div>
    );
  }

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <PageTitle>{event.name || 'Scan tickets'}</PageTitle>
          <p className="text-sm text-ink-muted">{event.venue_name}</p>
        </div>
        <div className="rounded-lg border-2 border-ink bg-white px-4 py-2 text-center">
          <p className="text-sm text-ink-muted">Admitted</p>
          <p className="font-display text-3xl font-extrabold">{dashboard.data?.admitted_count ?? 0}</p>
        </div>
      </div>

      {dashboard.isError ? (
        <ErrorState
          title="Could not load admitted count"
          message={dashboard.error instanceof Error ? dashboard.error.message : 'Try again.'}
          onRetry={() => void dashboard.refetch()}
        />
      ) : null}

      <div className="overflow-hidden rounded-xl border-2 border-ink bg-ink">
        <video
          ref={videoRef}
          muted
          playsInline
          aria-label="Camera preview"
          className="aspect-square w-full object-cover"
        />
      </div>
      {cameraError ? (
        <p role="alert" className="rounded-lg border-2 border-marigold bg-white p-3 font-bold">
          {cameraError}
        </p>
      ) : (
        <p className="text-sm text-ink-muted">Point the camera at the ticket QR code.</p>
      )}

      <form
        className="space-y-3"
        onSubmit={(submitEvent) => {
          submitEvent.preventDefault();
          void handleSubmit(async (values) => {
            await handleCheck(values.code);
            reset();
          })(submitEvent);
        }}
      >
        <TextField
          label="Ticket code"
          autoCapitalize="characters"
          autoComplete="off"
          placeholder="Type the 12-character code"
          error={errors.code?.message}
          {...register('code', { required: 'Enter a ticket code' })}
        />
        <Button type="submit" fullWidth loading={checking}>
          Check ticket
        </Button>
      </form>
      <Link to="/gate" className="font-bold">
        Back to assigned events
      </Link>
    </div>
  );
}
