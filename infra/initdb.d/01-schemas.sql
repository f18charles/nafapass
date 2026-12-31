-- Create one schema and one dedicated user per service.
-- Run: docker exec -i -e PGPASSWORD=postgres nafapass-postgres psql -U postgres -d nafapass -f infra/initdb.d/01-schemas.sql
--
-- Services: identity, events, booking, billing, ticketing, notifications

-- Identity schema and user
CREATE SCHEMA IF NOT EXISTS identity;
CREATE USER identity_user WITH PASSWORD 'identity_user_pw';
GRANT USAGE, CREATE ON SCHEMA identity TO identity_user;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA identity TO identity_user;
ALTER DEFAULT PRIVILEGES IN SCHEMA identity GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO identity_user;

-- Events schema and user
CREATE SCHEMA IF NOT EXISTS events;
CREATE USER events_user WITH PASSWORD 'events_user_pw';
GRANT USAGE, CREATE ON SCHEMA events TO events_user;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA events TO events_user;
ALTER DEFAULT PRIVILEGES IN SCHEMA events GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO events_user;

-- Booking schema and user
CREATE SCHEMA IF NOT EXISTS booking;
CREATE USER booking_user WITH PASSWORD 'booking_user_pw';
GRANT USAGE, CREATE ON SCHEMA booking TO booking_user;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA booking TO booking_user;
ALTER DEFAULT PRIVILEGES IN SCHEMA booking GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO booking_user;

-- Billing schema and user
CREATE SCHEMA IF NOT EXISTS billing;
CREATE USER billing_user WITH PASSWORD 'billing_user_pw';
GRANT USAGE, CREATE ON SCHEMA billing TO billing_user;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA billing TO billing_user;
ALTER DEFAULT PRIVILEGES IN SCHEMA billing GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO billing_user;

-- Ticketing schema and user
CREATE SCHEMA IF NOT EXISTS ticketing;
CREATE USER ticketing_user WITH PASSWORD 'ticketing_user_pw';
GRANT USAGE, CREATE ON SCHEMA ticketing TO ticketing_user;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA ticketing TO ticketing_user;
ALTER DEFAULT PRIVILEGES IN SCHEMA ticketing GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO ticketing_user;

-- Notifications schema and user
CREATE SCHEMA IF NOT EXISTS notifications;
CREATE USER notifications_user WITH PASSWORD 'notifications_user_pw';
GRANT USAGE, CREATE ON SCHEMA notifications TO notifications_user;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA notifications TO notifications_user;
ALTER DEFAULT PRIVILEGES IN SCHEMA notifications GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO notifications_user;

-- Verify cross-schema read is denied (run as postgres superuser to check)
-- Example: SELECT count(*) FROM identity.users; -- should fail for events_user
