import { useForm } from 'react-hook-form';
import { useState } from 'react';
import { Link, useLocation, useNavigate } from 'react-router';
import { ApiError, signIn } from '../../api/client';
import { getRoleHome, getSessionRole, setSessionToken } from '../../api/auth';
import { Button } from '../../components/Button';
import { TextField } from '../../components/TextField';
import { ErrorState, PageTitle } from '../../components/States';
import { isEmail } from '../../lib/validation';

interface Form {
  email: string;
  password: string;
}

export function SignInPage() {
  const navigate = useNavigate();
  const location = useLocation();
  const returnTo = (location.state as { returnTo?: string } | null)?.returnTo;
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const {
    register,
    handleSubmit,
    formState: { errors },
  } = useForm<Form>({ defaultValues: { email: '', password: '' } });

  async function submit(values: Form) {
    setError(null);
    setBusy(true);
    try {
      const response = await signIn({
        email: values.email.trim(),
        password: values.password,
      });
      if (!response.session_token) {
        setError('The service returned an invalid session. Try again.');
        return;
      }
      setSessionToken(response.session_token);
      navigate(returnTo || getRoleHome(getSessionRole()), { replace: true });
    } catch (err) {
      if (err instanceof ApiError) {
        if (err.status === 403) {
          setError('Email not verified yet. Check your email to verify your account.');
        } else if (err.status === 429) {
          setError('Too many attempts. Wait a few minutes and try again.');
        } else if (err.status === 401) {
          setError('Email or password is incorrect.');
        } else {
          setError(err.message);
        }
      } else {
        setError('Could not sign in. Try again.');
      }
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="space-y-5">
      <PageTitle>Sign in</PageTitle>
      {error ? <ErrorState title="Could not sign in" message={error} /> : null}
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
          autoComplete="current-password"
          error={errors.password?.message}
          {...register('password', { required: 'Enter your password' })}
        />
        <Button type="submit" fullWidth loading={busy}>
          Sign in
        </Button>
      </form>
      <div className="flex flex-col gap-2 text-base">
        <Link to="/register" className="font-bold">
          Create an account
        </Link>
        <Link to="/reset">Forgot password?</Link>
      </div>
    </div>
  );
}
