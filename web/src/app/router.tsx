import { lazy, Suspense, type ReactNode } from 'react';
import { BrowserRouter, Route, Routes } from 'react-router';
import { Loading } from '../components/States';
import { NotFoundPage } from '../features/common/NotFoundPage';
import { EventListPage } from '../features/events/EventListPage';
import { EventPage } from '../features/events/EventPage';
import { DetailsPage } from '../features/checkout/DetailsPage';
import { PayPage } from '../features/checkout/PayPage';
import { TicketsPage } from '../features/tickets/TicketsPage';
import { SignInPage } from '../features/auth/SignInPage';
import { RegisterPage } from '../features/auth/RegisterPage';
import { ResetPage } from '../features/auth/ResetPage';
import { OrdersPage } from '../features/accounts/OrdersPage';
import { FindTicketPage } from '../features/accounts/FindTicketPage';
import { ProfilePage } from '../features/accounts/ProfilePage';
import { PublicLayout, RoleLayout } from './layouts';
import { RequireRole } from './RequireRole';

const GateEventsPage = lazy(() =>
  import('../features/gate/GateEventsPage').then((module) => ({
    default: module.GateEventsPage,
  })),
);
const GateScanPage = lazy(() =>
  import('../features/gate/GateScanPage').then((module) => ({
    default: module.GateScanPage,
  })),
);
const OrganisePage = lazy(() =>
  import('../features/organise/OrganisePage').then((module) => ({
    default: module.OrganisePage,
  })),
);
const NewEventPage = lazy(() =>
  import('../features/organise/NewEventPage').then((module) => ({
    default: module.NewEventPage,
  })),
);
const EventManagePage = lazy(() =>
  import('../features/organise/EventManagePage').then((module) => ({
    default: module.EventManagePage,
  })),
);
const StaffPage = lazy(() =>
  import('../features/organise/StaffPage').then((module) => ({
    default: module.StaffPage,
  })),
);
const MoneyPage = lazy(() =>
  import('../features/organise/MoneyPage').then((module) => ({
    default: module.MoneyPage,
  })),
);
const ApplyPage = lazy(() =>
  import('../features/organise/ApplyPage').then((module) => ({
    default: module.ApplyPage,
  })),
);
const BookingsPage = lazy(() =>
  import('../features/organise/BookingsPage').then((module) => ({
    default: module.BookingsPage,
  })),
);
const TeamPage = lazy(() =>
  import('../features/organise/TeamPage').then((module) => ({
    default: module.TeamPage,
  })),
);
const SettingsPage = lazy(() =>
  import('../features/organise/SettingsPage').then((module) => ({
    default: module.SettingsPage,
  })),
);
const AdminOverviewPage = lazy(() =>
  import('../features/admin/AdminOverviewPage').then((module) => ({
    default: module.AdminOverviewPage,
  })),
);
const AdminUsersPage = lazy(() =>
  import('../features/admin/AdminUsersPage').then((module) => ({
    default: module.AdminUsersPage,
  })),
);
const AdminOrganisersPage = lazy(() =>
  import('../features/admin/AdminOrganisersPage').then((module) => ({
    default: module.AdminOrganisersPage,
  })),
);
const AdminRefundsPage = lazy(() =>
  import('../features/admin/AdminRefundsPage').then((module) => ({
    default: module.AdminRefundsPage,
  })),
);
const AdminPayoutsPage = lazy(() =>
  import('../features/admin/AdminPayoutsPage').then((module) => ({
    default: module.AdminPayoutsPage,
  })),
);

function Public({ children }: { children: ReactNode }) {
  return <PublicLayout>{children}</PublicLayout>;
}

function Role({
  title,
  roles,
  children,
}: {
  title: string;
  roles: Parameters<typeof RequireRole>[0]['roles'];
  children: ReactNode;
}) {
  return (
    <RequireRole roles={roles}>
      <RoleLayout title={title}>{children}</RoleLayout>
    </RequireRole>
  );
}

export function AppRouter() {
  return (
    <BrowserRouter>
      <Suspense fallback={<Loading label="Loading…" />}>
        <Routes>
          <Route
            path="/"
            element={
              <Public>
                <EventListPage />
              </Public>
            }
          />
          <Route
            path="/events/:id"
            element={
              <Public>
                <EventPage />
              </Public>
            }
          />
          <Route
            path="/checkout/details"
            element={
              <Public>
                <DetailsPage />
              </Public>
            }
          />
          <Route
            path="/checkout/pay"
            element={
              <Public>
                <PayPage />
              </Public>
            }
          />
          <Route
            path="/tickets/:orderId"
            element={
              <Public>
                <TicketsPage />
              </Public>
            }
          />
          <Route
            path="/sign-in"
            element={
              <Public>
                <SignInPage />
              </Public>
            }
          />
          <Route
            path="/register"
            element={
              <Public>
                <RegisterPage />
              </Public>
            }
          />
          <Route
            path="/reset"
            element={
              <Public>
                <ResetPage />
              </Public>
            }
          />
          <Route
            path="/find-ticket"
            element={
              <Public>
                <FindTicketPage />
              </Public>
            }
          />
          <Route
            path="/account/orders"
            element={
              <RequireRole roles={['customer']}>
                <Public>
                  <OrdersPage />
                </Public>
              </RequireRole>
            }
          />
          <Route
            path="/account"
            element={
              <RequireRole roles={['customer', 'organiser', 'event_manager', 'gate', 'admin']}>
                <Public>
                  <ProfilePage />
                </Public>
              </RequireRole>
            }
          />
          <Route
            path="/organise"
            element={
              <Role title="Organise" roles={['organiser', 'event_manager']}>
                <OrganisePage />
              </Role>
            }
          />
          <Route
            path="/organise/events/new"
            element={
              <Role title="Organise" roles={['organiser']}>
                <NewEventPage />
              </Role>
            }
          />
          <Route
            path="/organise/events/:id"
            element={
              <Role title="Organise" roles={['organiser', 'event_manager']}>
                <EventManagePage />
              </Role>
            }
          />
          <Route
            path="/organise/events/:id/staff"
            element={
              <Role title="Organise" roles={['organiser', 'event_manager']}>
                <StaffPage />
              </Role>
            }
          />
          <Route
            path="/organise/apply"
            element={
              <Role title="Organise" roles={['customer', 'organiser', 'event_manager']}>
                <ApplyPage />
              </Role>
            }
          />
          <Route
            path="/organise/events/:id/bookings"
            element={
              <Role title="Organise" roles={['organiser', 'event_manager']}>
                <BookingsPage />
              </Role>
            }
          />
          <Route
            path="/organise/events/:id/money"
            element={
              <Role title="Organise" roles={['organiser']}>
                <MoneyPage />
              </Role>
            }
          />
          <Route
            path="/organise/team"
            element={
              <Role title="Organise" roles={['organiser']}>
                <TeamPage />
              </Role>
            }
          />
          <Route
            path="/organise/settings"
            element={
              <Role title="Organise" roles={['organiser']}>
                <SettingsPage />
              </Role>
            }
          />
          <Route
            path="/gate"
            element={
              <Role title="Gate" roles={['gate']}>
                <GateEventsPage />
              </Role>
            }
          />
          <Route
            path="/gate/:eventId"
            element={
              <Role title="Gate" roles={['gate']}>
                <GateScanPage />
              </Role>
            }
          />
          <Route
            path="/admin"
            element={
              <Role title="Admin" roles={['admin']}>
                <AdminOverviewPage />
              </Role>
            }
          />
          <Route
            path="/admin/users"
            element={
              <Role title="Admin" roles={['admin']}>
                <AdminUsersPage />
              </Role>
            }
          />
          <Route
            path="/admin/organisers"
            element={
              <Role title="Admin" roles={['admin']}>
                <AdminOrganisersPage />
              </Role>
            }
          />
          <Route
            path="/admin/refunds"
            element={
              <Role title="Admin" roles={['admin']}>
                <AdminRefundsPage />
              </Role>
            }
          />
          <Route
            path="/admin/payouts"
            element={
              <Role title="Admin" roles={['admin']}>
                <AdminPayoutsPage />
              </Role>
            }
          />
          <Route
            path="*"
            element={
              <Public>
                <NotFoundPage />
              </Public>
            }
          />
        </Routes>
      </Suspense>
    </BrowserRouter>
  );
}
