import { lazy, Suspense, type ReactNode } from 'react';
import { BrowserRouter, Route, Routes } from 'react-router';
import { Loading } from '../components/States';
import { ComingSoon } from '../features/common/ComingSoon';
import { EventListPage } from '../features/events/EventListPage';
import { EventPage } from '../features/events/EventPage';
import { DetailsPage } from '../features/checkout/DetailsPage';
import { PayPage } from '../features/checkout/PayPage';
import { TicketsPage } from '../features/tickets/TicketsPage';
import { SignInPage } from '../features/auth/SignInPage';
import { RegisterPage } from '../features/auth/RegisterPage';
import { ResetPage } from '../features/auth/ResetPage';
import { OrdersPage } from '../features/accounts/OrdersPage';
import { PublicLayout, RoleLayout } from './layouts';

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

function Public({ children }: { children: ReactNode }) {
  return <PublicLayout>{children}</PublicLayout>;
}

function Role({ title, children }: { title: string; children: ReactNode }) {
  return <RoleLayout title={title}>{children}</RoleLayout>;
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
          path="/account/orders"
          element={
            <Public>
              <OrdersPage />
            </Public>
          }
        />
        <Route
          path="/organise"
          element={
            <Role title="Organise">
              <OrganisePage />
            </Role>
          }
        />
        <Route
          path="/organise/events/new"
          element={
            <Role title="Organise">
              <NewEventPage />
            </Role>
          }
        />
        <Route
          path="/organise/events/:id"
          element={
            <Role title="Organise">
              <EventManagePage />
            </Role>
          }
        />
        <Route
          path="/organise/events/:id/staff"
          element={
            <Role title="Organise">
              <StaffPage />
            </Role>
          }
        />
        <Route
          path="/organise/events/:id/money"
          element={
            <Role title="Organise">
              <MoneyPage />
            </Role>
          }
        />
        <Route
          path="/gate"
          element={
            <Role title="Gate">
              <GateEventsPage />
            </Role>
          }
        />
        <Route
          path="/gate/:eventId"
          element={
            <Role title="Gate">
              <GateScanPage />
            </Role>
          }
        />
        <Route
          path="/admin/organisers"
          element={
            <Role title="Admin">
              <ComingSoon title="Organiser approvals" />
            </Role>
          }
        />
        <Route
          path="/admin/refunds"
          element={
            <Role title="Admin">
              <ComingSoon title="Refunds" />
            </Role>
          }
        />
        <Route
          path="/admin/payouts"
          element={
            <Role title="Admin">
              <ComingSoon title="Payouts" />
            </Role>
          }
        />
        <Route
          path="*"
          element={
            <Public>
              <ComingSoon title="Page not found" />
            </Public>
          }
        />
        </Routes>
      </Suspense>
    </BrowserRouter>
  );
}
