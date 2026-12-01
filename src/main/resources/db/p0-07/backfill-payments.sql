with classified as (
    select p.*,
        case when p.plan_code = 'BOOST' or plan.billing_cycle = 'PER_USE'
            then 'BOOST_PURCHASE' else 'MEMBERSHIP_PAYMENT' end as ledger_type,
        case
            when p.plan_code = 'BOOST' then 'KNOWN_BOOST_CODE'
            when plan.billing_cycle is null then 'MISSING_PLAN'
            when plan.billing_cycle = 'PER_USE' then 'CURRENT_PER_USE_PLAN'
            else 'CURRENT_MEMBERSHIP_PLAN'
        end as classification,
        plan.boost_quota
    from public.membership_payments p
    left join public.membership_plans plan on plan.code = p.plan_code
), inserted as (
    insert into public.financial_transactions (
        transaction_code, type, reference_type, reference_id, attempt_number,
        payer_id, amount, currency, payment_method,
        status, pending_stage, reason_code, expires_at, completed_at, cancelled_at,
        idempotency_key, created_at, updated_at
    )
    select 'TX-PAY-' || p.id, p.ledger_type, 'MEMBERSHIP_PAYMENT', p.id, 1,
        p.user_id, p.amount, 'VND', p.payment_method,
        case p.status
            when 'PENDING' then 'PENDING'
            when 'PAID' then 'SUCCEEDED'
            when 'CANCELLED' then 'CANCELLED'
        end,
        case when p.status = 'PENDING' then 'AWAITING_PAYMENT_CONFIRMATION' end,
        case when p.status = 'CANCELLED' then 'LEGACY_CANCELLED' end,
        case when p.status = 'PENDING' then
            case when p.ledger_type = 'BOOST_PURCHASE' then :boostDeadline else :membershipDeadline end
        end,
        case when p.status = 'PAID' then coalesce(p.paid_at, p.created_at) end,
        case when p.status = 'CANCELLED' then p.created_at end,
        'BACKFILL:MEMBERSHIP_PAYMENT:' || p.id, p.created_at, coalesce(p.paid_at, p.created_at)
    from classified p
    order by p.id
    on conflict (reference_type, reference_id) do nothing
    returning id, reference_id, status, reason_code, expires_at
)
insert into public.transaction_events (
    transaction_id, event_type, to_status, actor_role, reason_code, metadata, created_at
)
select t.id, 'LEGACY_BACKFILLED', t.status, 'SYSTEM', t.reason_code,
    jsonb_build_object(
        'legacyStatus', p.status,
        'deadlineInferred', t.expires_at is not null,
        'terminalTimestampInferred', p.status = 'CANCELLED' or (p.status = 'PAID' and p.paid_at is null),
        'reasonInferred', p.status = 'CANCELLED',
        'legacyPlanCode', p.plan_code,
        'classification', p.classification,
        'mockPayment', p.mock_payment,
        'boostCreditCheck', case
            when p.status <> 'PAID' then 'NOT_APPLICABLE'
            when credit.entry_count > 1 then 'DUPLICATE'
            when credit.entry_count = 1 and credit.identity_mismatch then 'INCONSISTENT'
            when credit.entry_count = 0 and p.boost_quota > 0 then 'MISSING'
            when p.boost_quota is null then 'UNKNOWN_QUOTA'
            when credit.entry_count = 1 and credit.delta <> p.boost_quota then 'CURRENT_QUOTA_DIFFERS'
            else 'OK'
        end
    ), :cutover
from inserted t
join classified p on p.id = t.reference_id
left join lateral (
    select count(*) as entry_count, max(b.delta) as delta,
        bool_or(b.user_id <> p.user_id or b.entry_type <> 'CREDIT' or b.delta <= 0
            or b.operation_key is distinct from ('MEMBERSHIP_PAYMENT:' || p.id)) as identity_mismatch
    from public.boost_ledger_entries b
    where b.source_type = 'MEMBERSHIP_PAYMENT' and b.source_reference = cast(p.id as text)
) credit on p.status = 'PAID';
