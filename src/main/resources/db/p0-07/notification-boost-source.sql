set local lock_timeout = '10s';

alter table public.transaction_notifications
    add column boost_ledger_entry_id bigint,
    alter column transaction_id drop not null,
    add constraint fk_transaction_notifications_boost foreign key (boost_ledger_entry_id)
        references public.boost_ledger_entries (id),
    add constraint uk_transaction_notification_boost unique (boost_ledger_entry_id, recipient_id, kind),
    drop constraint ck_transaction_notifications_kind,
    add constraint ck_transaction_notifications_kind check (
        ((transaction_id is not null and boost_ledger_entry_id is null and kind in (
            'CREATED', 'CONFIRMED', 'SUCCEEDED', 'CANCELLED', 'FAILED', 'TIMED_OUT',
            'REMIND_SELLER', 'REMIND_BUYER', 'REMIND_PAYER'))
        or (transaction_id is null and boost_ledger_entry_id is not null and kind = 'BOOST_APPLIED'))
        and (deadline_at is not null) = (kind in ('REMIND_SELLER', 'REMIND_BUYER', 'REMIND_PAYER'))
        and (deadline_at is null or (deadline_at > created_at and published_at is not null))
        and (read_at is null or published_at is not null)
    );
