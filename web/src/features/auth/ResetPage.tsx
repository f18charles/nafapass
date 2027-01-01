import { useForm } from 'react-hook-form';
import { useState } from 'react';
import { Link, useSearchParams } from 'react-router';
import { ApiError, confirmPasswordReset, requestPasswordReset } from '../../api/client';
import { Button } from '../../components/Button';
import { TextField } from '../../components/TextField';
import { ErrorState, PageTitle } from '../../components/States';
import { isEmail } from '../../lib/validation';

export function ResetPage() {
  const [searchParams] = useSearchParams();
  const token = searchParams.get('token');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState(false);
  const { register, handleSubmit, formState: { errors } } = useForm<{
    email: string;
    password: string;
  }>({ defaultValues: { email: '', password: '' } });

  async function request(values: { email: string }) {
    setError(null);
    setBusy(true);
    try {
      await requestPasswordReset(values.email.trim());
      setDone(true);
    } catch (err) {
      if (err instanceof ApiError && err.status === 429) {
        setError('Too many attempts. Wait a few minutes and try again.');
      } else {
        setError(err instanceof Error ? err.message : 'Could not send the reset link.');
      }
    } finally {
      setBusy(false);
    }
  }

  async function confirm(values: { password: string }) {
    if (!token) return;
    setError(null);
    setBusy(true);
    try {
      await confirmPasswordReset(token, values.password);
      setDone(true);
    } catch (err) {
      if (err instanceof ApiError && err.status === 400) {
        setError('This reset link is invalid or expired. Request a new one.');
      } else {
        setError(err instanceof Error ? err.message : 'Could not reset the password.');
      }
    } finally {
      setBusy(false);
    }
  }

  if (done) {
    return (
      <div className="space-y-4">
        <PageTitle>Reset password</PageTitle>
        <div role="status" className="rounded-xl border-2 border-success bg-white p-5">
          <p className="font-bold text-success">
            {token ? 'Password changed. Sign in with your new password.' : 'Check your email'}
          </p>
          {!token ? (
            <p className="mt-2 text-base">
              If an account exists for that email, a reset link is on the way.
            </p>
          ) : null}
        </div>
        <Link to="/sign-in" className="font-bold">
          Sign in
        </Link>
      </div>
    );
  }

  return (
    <div className="space-y-5">
      <PageTitle>Reset password</PageTitle>
      {error ? <ErrorState title="Could not reset password" message={error} /> : null}
      {token ? (
        <form
          className="space-y-4"
          onSubmit={(event) => {
            event.preventDefault();
            void handleSubmit(confirm)(event);
          }}
        >
          <TextField
            label="New password"
            type="password"
            autoComplete="new-password"
            error={errors.password?.message}
            {...register('password', {
              required: 'Enter a new password',
              minLength: { value: 8, message: 'Use at least 8 characters' },
            })}
          />
          <Button type="submit" fullWidth loading={busy}>
            Save new password
          </Button>
        </form>
      ) : (
        <form
          className="space-y-4"
          onSubmit={(event) => {
            event.preventDefault();
            void handleSubmit(request)(event);
          }}
        >
          <TextField
            label="Email"
            type="email"
            inputMode="email"
            autoComplete="email"
            error={errors.email?.message}
            {...register('email', {
              required: 'Enter your email',
              validate: (value) => isEmail(value) || 'Enter a valid email address',
            })}
          />
          <Button type="submit" fullWidth loading={busy}>
            Send reset link
          </Button>
        </form>
      )}
      <Link to="/sign-in" className="font-bold">
        Back to sign in
      </Link>
    </div>
  );
}
