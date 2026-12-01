-- Manual fallback for the automatic PostgresEnumConstraintMigrationRunner.
-- PADO compatibility migration for an existing Supabase schema.
-- Updates only enum-like CHECK constraints that Hibernate ddl-auto=update
-- does not replace when Java enum values evolve. Safe to run more than once.

begin;

alter table public.audit_events
    drop constraint if exists audit_events_category_check;
alter table public.audit_events
    add constraint audit_events_category_check check (category in (
        'AUTHENTICATION', 'PRODUCT', 'FAVORITE', 'REVIEW', 'ORDER', 'CHAT',
        'MEMBERSHIP', 'BOOST', 'ADMIN', 'LOCATION', 'MODERATION', 'SYSTEM'
    )) not valid;

alter table public.audit_events
    drop constraint if exists audit_events_event_type_check;
alter table public.audit_events
    add constraint audit_events_event_type_check check (event_type in (
        'REGISTRATION_STARTED',
        'REGISTRATION_VERIFIED',
        'OTP_RESENT',
        'OTP_VERIFICATION_FAILED',
        'LOGIN_SUCCEEDED',
        'LOGIN_FAILED',
        'LOGOUT',
        'PRODUCT_CREATED',
        'PRODUCT_DRAFT_CREATED',
        'PRODUCT_UPDATED',
        'PRODUCT_DELETED',
        'PRODUCT_PUBLISHED',
        'PRODUCT_PAUSED',
        'PRODUCT_REPUBLISHED',
        'PRODUCT_ARCHIVED',
        'PRODUCT_RESERVED',
        'PRODUCT_SOLD',
        'PRODUCT_RESERVATION_RELEASED',
        'FAVORITE_ADDED',
        'FAVORITE_REMOVED',
        'REVIEW_CREATED',
        'REVIEW_UPDATED',
        'REVIEW_RESPONSE_CREATED',
        'REVIEW_RESPONSE_UPDATED',
        'REVIEW_MODERATION_HIDDEN',
        'ORDER_CREATED',
        'ORDER_CONFIRMED',
        'ORDER_COMPLETED',
        'ORDER_CANCELLED',
        'CONVERSATION_CREATED',
        'CHAT_MESSAGE_SENT',
        'CHAT_MESSAGES_READ',
        'MEMBERSHIP_PAYMENT_CREATED',
        'MEMBERSHIP_PAYMENT_CANCELLED',
        'MEMBERSHIP_PAYMENT_CONFIRMED',
        'MEMBERSHIP_ACTIVATED',
        'BOOST_CREDITED',
        'BOOST_OPENING_BALANCE_MIGRATED',
        'PRODUCT_BOOSTED',
        'BOOST_ADMIN_ADJUSTED',
        'BOOST_EXPIRED',
        'ADMIN_USER_CREATED',
        'ADMIN_USER_UPDATED',
        'ADMIN_USER_DELETED',
        'PRODUCT_ADMIN_UPDATED',
        'MEMBERSHIP_PLAN_CREATED',
        'MEMBERSHIP_PLAN_UPDATED',
        'MEMBERSHIP_PLAN_HIDDEN',
        'USER_LOCATION_UPDATED',
        'USER_LOCATION_CLEARED',
        'REPORT_CREATED',
        'REPORT_CLAIMED',
        'REPORT_RESOLVED',
        'REPORT_DISMISSED',
        'PRODUCT_MODERATION_HIDDEN',
        'USER_WARNED',
        'USER_SUSPENDED',
        'AUDIT_EXPORTED',
        'AUDIT_RETENTION_PURGED',
        'PRODUCT_STATUS_MIGRATED',
        'PRODUCT_STATE_RECONCILED'
    )) not valid;

alter table public.audit_events
    drop constraint if exists audit_events_target_type_check;
alter table public.audit_events
    add constraint audit_events_target_type_check check (target_type in (
        'USER', 'PRODUCT', 'FAVORITE', 'REVIEW', 'ORDER', 'CONVERSATION',
        'MESSAGE', 'MEMBERSHIP_PLAN', 'MEMBERSHIP_PAYMENT', 'BOOST_LEDGER',
        'LOCATION', 'REPORT', 'SYSTEM'
    )) not valid;

alter table public.reports
    drop constraint if exists reports_target_type_check;
alter table public.reports
    add constraint reports_target_type_check check (target_type in (
        'PRODUCT', 'USER', 'CONVERSATION', 'ORDER', 'REVIEW'
    )) not valid;

alter table public.reports
    drop constraint if exists reports_resolution_action_check;
alter table public.reports
    add constraint reports_resolution_action_check check (resolution_action in (
        'NONE', 'HIDE_PRODUCT', 'HIDE_REVIEW', 'WARN_USER', 'SUSPEND_USER'
    )) not valid;

alter table public.audit_events validate constraint audit_events_category_check;
alter table public.audit_events validate constraint audit_events_event_type_check;
alter table public.audit_events validate constraint audit_events_target_type_check;
alter table public.reports validate constraint reports_target_type_check;
alter table public.reports validate constraint reports_resolution_action_check;

insert into public.app_schema_migrations (version, summary, applied_at)
values (
    'P0_03_TO_P0_06_ENUM_CHECKS_V1',
    'Refresh audit/report enum CHECK constraints for listing, favorites, reviews, moderation and Boost',
    current_timestamp
)
on conflict (version) do nothing;

commit;
