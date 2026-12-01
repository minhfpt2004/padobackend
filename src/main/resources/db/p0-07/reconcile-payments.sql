with previous as (
    select t.id, p.status as source_status, p.created_at, p.paid_at
    from public.financial_transactions t
    join public.membership_payments p on p.id = t.reference_id
    where t.reference_type = 'MEMBERSHIP_PAYMENT'
        and t.idempotency_key = 'BACKFILL:MEMBERSHIP_PAYMENT:' || p.id
        and t.status = 'PENDING' and p.status in ('PAID', 'CANCELLED')
), reconciled as (
    update public.financial_transactions t set
        status = case p.source_status when 'PAID' then 'SUCCEEDED' else 'CANCELLED' end,
        pending_stage = null,
        expires_at = null,
        reason_code = case when p.source_status = 'CANCELLED' then 'LEGACY_CANCELLED' end,
        completed_at = case when p.source_status = 'PAID' then coalesce(p.paid_at, p.created_at) end,
        cancelled_at = case when p.source_status = 'CANCELLED' then p.created_at end,
        updated_at = :cutover, version = t.version + 1
    from previous p where t.id = p.id
    returning t.id, t.status, t.reason_code, p.source_status
)
insert into public.transaction_events (
    transaction_id, event_type, from_status, to_status, actor_role, reason_code, metadata, created_at
)
select id, case status when 'SUCCEEDED' then 'PAYMENT_CONFIRMED' else 'TRANSACTION_CANCELLED' end,
    'PENDING', status, 'SYSTEM', reason_code,
    jsonb_build_object('legacyCutover', true, 'legacyStatus', source_status), :cutover
from reconciled;
