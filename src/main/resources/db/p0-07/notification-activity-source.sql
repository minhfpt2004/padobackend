set local lock_timeout = '10s';

alter table public.transaction_notifications
    add column activity_key varchar(100),
    add column activity_target_id bigint,
    add column activity_label varchar(160),
    add constraint uk_notification_activity unique (recipient_id, kind, activity_key),
    drop constraint ck_transaction_notifications_kind,
    add constraint ck_transaction_notifications_kind check (
        ((transaction_id is not null and boost_ledger_entry_id is null and activity_key is null and kind in (
            'CREATED', 'CONFIRMED', 'SUCCEEDED', 'CANCELLED', 'FAILED', 'TIMED_OUT',
            'REMIND_SELLER', 'REMIND_BUYER', 'REMIND_PAYER'))
        or (transaction_id is null and boost_ledger_entry_id is not null and activity_key is null
            and kind in ('BOOST_APPLIED', 'BOOST_EXPIRED'))
        or (transaction_id is null and boost_ledger_entry_id is null and activity_key is not null
            and published_at is not null and kind in ('REPORT_RESOLVED', 'REPORT_DISMISSED', 'PRODUCT_APPROVED',
            'PRODUCT_REJECTED', 'REVIEW_RECEIVED', 'REVIEW_REPLIED', 'MEMBERSHIP_EXPIRING', 'CHAT_MESSAGE')))
        and (activity_key is not null) = (activity_target_id is not null)
        and (activity_key is not null or activity_label is null)
        and (deadline_at is not null) = (kind in ('REMIND_SELLER', 'REMIND_BUYER', 'REMIND_PAYER', 'MEMBERSHIP_EXPIRING'))
        and (deadline_at is null or (deadline_at > created_at and published_at is not null))
        and (read_at is null or published_at is not null)
    );

create index if not exists idx_notification_unread_conversation
    on public.transaction_notifications (recipient_id, activity_target_id)
    where kind = 'CHAT_MESSAGE' and read_at is null;

create index if not exists idx_users_membership_expiry
    on public.users (membership_expires_at, id) where membership_expires_at is not null;
