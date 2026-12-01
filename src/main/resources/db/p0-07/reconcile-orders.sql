with previous as (
    select t.id, t.status as from_status, o.status as source_status, o.updated_at,
        o.completed_at, o.cancelled_at
    from public.financial_transactions t
    join public.purchase_orders o on o.id = t.reference_id
    where t.reference_type = 'ORDER'
        and t.idempotency_key = 'BACKFILL:ORDER:' || o.id
        and ((t.status = 'PENDING' and o.status in ('CONFIRMED', 'COMPLETED', 'CANCELLED'))
            or (t.status = 'PROCESSING' and o.status in ('COMPLETED', 'CANCELLED')))
), reconciled as (
    update public.financial_transactions t set
        status = case p.source_status when 'CONFIRMED' then 'PROCESSING'
            when 'COMPLETED' then 'SUCCEEDED' else 'CANCELLED' end,
        pending_stage = case when p.source_status = 'CONFIRMED' then 'AWAITING_COMPLETION' end,
        expires_at = case when p.source_status = 'CONFIRMED' then :completionDeadline end,
        reason_code = case when p.source_status = 'CANCELLED' then 'LEGACY_CANCELLED' end,
        completed_at = case when p.source_status = 'COMPLETED' then coalesce(p.completed_at, p.updated_at) end,
        cancelled_at = case when p.source_status = 'CANCELLED' then coalesce(p.cancelled_at, p.updated_at) end,
        updated_at = :cutover, version = t.version + 1
    from previous p where t.id = p.id
    returning t.id, t.status, t.reason_code, p.from_status, p.source_status
)
insert into public.transaction_events (
    transaction_id, event_type, from_status, to_status, actor_role, reason_code, metadata, created_at
)
select id, case status when 'PROCESSING' then 'ORDER_ACCEPTED'
        when 'SUCCEEDED' then 'ORDER_COMPLETED' else 'TRANSACTION_CANCELLED' end,
    from_status, status, 'SYSTEM', reason_code,
    jsonb_build_object('legacyCutover', true, 'legacyStatus', source_status), :cutover
from reconciled;
