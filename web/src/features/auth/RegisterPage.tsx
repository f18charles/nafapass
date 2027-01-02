import { useForm } from 'react-hook-form';
import { useState } from 'react';
import { Link } from 'react-router';
import { ApiError, registerUser, verifyEmail } from '../../api/client';
import { Button } from '../../components/Button';
import { TextField } from '../../components/TextField';
import { ErrorState, PageTitle } from '../../components/States';
import { isEmail, isPhone } from '../../lib/validation';

interface Form {
  email: string;
  password: string;
  phone: string;
}

export function RegisterPage() {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState(false);
  const [verified, setVerified] = useState(false);
  const [verifyToken, setVerifyToken] = useState('');
  const [verifying, setVerifying] = useState(false);
  const [verifyError, setVerifyError] = useState<string | null>(null);
  const {
    register,
    handleSubmit,
    formState: { errors },
  } = useForm<Form>({ defaultValues: { email: '', password: '', phone: '' } });

  async function submit(values: Form) {
    setError(null);
    setBusy(true);
    try {
      await registerUser({
        email: values.email.trim(),
        password: values.password,
        phone: values.phone.trim() || undefined,
      });
      setDone(true);
    } catch (err) {
      if (err instanceof ApiError) {
        if (err.status === 409) setError('That email is already in use. Sign in instead.');
        else if (err.status === 429) setError('Too many attempts. Wait a few minutes and try again.');
        else setError(err.message);
      } else {
        setError('Could not create the account. Try again.');
      }
    } finally {
      setBusy(false);
    }
  }

  async function confirmEmail() {
    setVerifyError(null);
    if (!verifyToken.trim()) {
      setVerifyError('Enter the verification token from your email.');
      return;
    }
    setVerifying(true);
    try {
      await verifyEmail(verifyToken.trim());
      setVerified(true);
    } catch (err) {
      setVerifyError(
        err instanceof ApiError
          ? 'This verification link is invalid or expired. Request a new one.'
          : 'Could not verify the email. Try again.',
      );
    } finally {
      setVerifying(false);
    }
  }

  if (done) {
    return (
      <div className="space-y-4">
        <PageTitle>Create account</PageTitle>
        {verified ? (
          <div role="status" className="rounded-xl border-2 border-success bg-surface p-5">
            <p className="font-display text-xl font-bold text-success">Email verified</p>
            <p className="mt-2 text-base">You can sign in now.</p>
          </div>
        ) : (
          <>
            <div role="status" className="rounded-xl border-2 border-success bg-surface p-5">
              <p className="font-display text-xl font-bold text-success">Check your email</p>
              <p className="mt-2 text-base">
                Enter the verification token from your email to finish creating your account.
              </p>
            </div>
            {verifyError ? (
              <ErrorState title="Could not verify email" message={verifyError} />
            ) : null}
            <TextField
              label="Verification token"
              value={verifyToken}
              onChange={(event) => setVerifyToken(event.target.value)}
            />
            <Button fullWidth loading={verifying} onClick={() => void confirmEmail()}>
              Verify email
            </Button>
          </>
        )}
        <Link to="/sign-in" className="font-bold">
          Sign in
        </Link>
      </div>
    );
  }

  return (
    <div className="space-y-5">
      <PageTitle>Create account</PageTitle>
      {error ? <ErrorState title="Could not register" message={error} /> : null}
      <form
        className="space-y-4"
        onSubmit={(event) => {
          event.preventDefault();
          void handleSubmit(submit)(event);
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
        <TextField
          label="Password"
          type="password"
          autoComplete="new-password"
          error={errors.password?.message}
          {...register('password', {
            required: 'Enter a password',
            minLength: { value: 8, message: 'Use at least 8 characters' },
          })}
        />
        <TextField
          label="Phone number (optional)"
          type="tel"
          inputMode="tel"
          autoComplete="tel"
          error={errors.phone?.message}
          {...register('phone', {
            validate: (value) =>
              !value.trim() || isPhone(value) || 'Enter a valid Kenyan phone number',
          })}
        />
        <Button type="submit" fullWidth loading={busy}>
          Create account
        </Button>
      </form>
      <Link to="/sign-in" className="font-bold">
        Already have an account? Sign in
      </Link>
    </div>
  );
}
