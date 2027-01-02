import { render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, describe, expect, it } from 'vitest';
import { setSessionToken, clearSessionToken } from '../api/auth';
import { mockRequest, resetMocks } from '../api/mocks';
import { RequireRole } from './RequireRole';

async function signInAs(email: string) {
  const res = await mockRequest({
    method: 'POST',
    path: '/api/v1/identity/sign-in',
    body: { email, password: 'secret' },
  });
  setSessionToken(res.body.session_token);
}

function renderGuarded() {
  return render(
    <MemoryRouter initialEntries={['/organise']}>
      <Routes>
        <Route path="/sign-in" element={<div>Sign in page</div>} />
        <Route
          path="/organise"
          element={
            <RequireRole roles={['organiser', 'event_manager']}>
              <div>Organise page</div>
            </RequireRole>
          }
        />
      </Routes>
    </MemoryRouter>,
  );
}

describe('RequireRole', () => {
  beforeEach(() => {
    resetMocks();
    clearSessionToken();
  });

  it('sends signed-out users to sign in', () => {
    renderGuarded();
    expect(screen.getByText('Sign in page')).toBeInTheDocument();
  });

  it('shows No access for the wrong role', async () => {
    await signInAs('buyer@nafapass.test');
    renderGuarded();
    expect(screen.getByText('No access')).toBeInTheDocument();
    expect(screen.getByText('Go to my home')).toHaveAttribute('href', '/account/orders');
  });

  it('allows the right role', async () => {
    await signInAs('owner@nafapass.test');
    renderGuarded();
    expect(screen.getByText('Organise page')).toBeInTheDocument();
  });
});
