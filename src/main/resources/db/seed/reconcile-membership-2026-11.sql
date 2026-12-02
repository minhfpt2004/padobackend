-- Read-only reconciliation for membership-2026-11-v1. Every result must have ok=true.
with expected_plans(plan_code, quantity, unit_price, quota, transaction_type) as (
    values ('FREE', 0, 0, 0, null::text),
           ('BOOST', 50, 9000, 1, 'BOOST_PURCHASE'),
           ('PLUS', 20, 39000, 5, 'MEMBERSHIP_PAYMENT'),
           ('PRO', 10, 99000, 15, 'MEMBERSHIP_PAYMENT')
),
seed_users as (
    select * from public.users
    where email ilike '%@membership-2026-11-v1.seed.pado.test' or email ilike '%@hopthu.example'
       or id in (select user_id from public.membership_payments where payment_code like 'PADOSEED202611V1%')
),
seed_payments as (
    select p.* from public.membership_payments p
    where p.payment_code like 'PADOSEED202611V1%'
       or p.user_email ilike '%@membership-2026-11-v1.seed.pado.test'
       or p.user_email ilike '%@hopthu.example'
       or p.user_id in (select id from seed_users)
),
seed_transactions as (
    select t.* from public.financial_transactions t
    where t.idempotency_key like 'SEED:MEMBERSHIP:2026-11:v1:%'
       or (t.reference_type = 'MEMBERSHIP_PAYMENT' and t.reference_id in (select id from seed_payments))
),
successful_pairs as (
    select p.plan_code, p.amount, t.type
    from seed_payments p
    join seed_transactions t on t.reference_type = 'MEMBERSHIP_PAYMENT' and t.reference_id = p.id
    where p.status = 'PAID' and t.status = 'SUCCEEDED'
),
expected_types as (
    select transaction_type, sum(quantity) as quantity, sum(quantity * unit_price) as revenue
    from expected_plans where transaction_type is not null group by transaction_type
),
plan_totals as (
    select plan_code, count(*) as quantity, sum(amount) as revenue
    from successful_pairs group by plan_code
),
type_totals as (
    select type, count(*) as quantity, sum(amount) as revenue
    from seed_transactions where status = 'SUCCEEDED' group by type
),
invalid_links as (
    select p.id
    from seed_payments p
    left join seed_users u on u.id = p.user_id
    left join seed_transactions t on t.reference_type = 'MEMBERSHIP_PAYMENT' and t.reference_id = p.id
    left join expected_plans e on e.plan_code = p.plan_code
    where u.id is null or t.id is null or e.transaction_type is null
       or p.user_email is distinct from u.email
       or p.payment_code not like 'PADOSEED202611V1%'
       or t.idempotency_key not like 'SEED:MEMBERSHIP:2026-11:v1:%'
       or t.transaction_code is distinct from 'TX-PAY-' || p.id
       or p.status is distinct from 'PAID' or t.status is distinct from 'SUCCEEDED'
       or p.mock_payment is distinct from true or p.payment_method is distinct from 'QR'
       or t.payment_method is distinct from p.payment_method or t.currency is distinct from 'VND'
       or t.payer_id is distinct from p.user_id or t.type is distinct from e.transaction_type
       or p.amount is distinct from e.unit_price or t.amount is distinct from p.amount
       or p.boost_quota_snapshot is distinct from e.quota
       or t.created_at is distinct from p.created_at or t.completed_at is distinct from p.paid_at
       or t.pending_stage is not null or t.expires_at is not null
       or p.paid_at is null or p.paid_at < timestamptz '2026-11-01 00:00:00+07'
       or p.paid_at >= timestamptz '2026-12-01 00:00:00+07'
       or p.paid_at - p.created_at not between interval '2 minutes' and interval '25 minutes'
),
invalid_memberships as (
    select u.id
    from seed_users u
    left join seed_payments p on p.user_id = u.id
    left join expected_plans e on e.plan_code = p.plan_code
    where p.id is null or e.transaction_type is null
       or nullif(btrim(u.display_name), '') is null
       or u.customer_code !~ '^KH[0-9]{3}$'
       or nullif(btrim(u.username), '') is null
       or u.membership_plan_code is distinct from case when p.plan_code = 'BOOST' then 'FREE' else p.plan_code end
       or u.boost_balance is distinct from (select coalesce(sum(b.delta), 0)
                                            from public.boost_ledger_entries b where b.user_id = u.id)
       or u.membership_started_at is distinct from case when p.plan_code <> 'BOOST' then p.paid_at end
       or u.membership_expires_at is distinct from case when p.plan_code <> 'BOOST' then p.paid_at + interval '720 hours' end
       or p.created_at - u.created_at not between interval '24 hours' and interval '504 hours'
),
invalid_events as (
    select t.id
    from seed_transactions t
    left join public.transaction_events ev on ev.transaction_id = t.id
    group by t.id, t.created_at, t.completed_at, t.payer_id
    having count(ev.id) <> 2
        or count(*) filter (where ev.event_type = 'TRANSACTION_CREATED' and ev.from_status is null
            and ev.to_status = 'PENDING' and ev.created_at = t.created_at
            and ev.actor_role = 'PAYER' and ev.actor_user_id = t.payer_id) <> 1
        or count(*) filter (where ev.event_type = 'PAYMENT_CONFIRMED' and ev.from_status = 'PENDING'
            and ev.to_status = 'SUCCEEDED' and ev.created_at = t.completed_at
            and ev.actor_role = 'PAYER' and ev.actor_user_id = t.payer_id) <> 1
),
invalid_credits as (
    select p.id
    from seed_payments p
    left join public.boost_ledger_entries b
        on b.source_type = 'MEMBERSHIP_PAYMENT' and b.source_reference = p.id::text
    group by p.id, p.user_id, p.boost_quota_snapshot, p.paid_at
    having count(b.id) <> 1
        or count(*) filter (where b.entry_type = 'CREDIT' and b.user_id = p.user_id
            and b.operation_key = 'MEMBERSHIP_PAYMENT:' || p.id
            and b.delta = p.boost_quota_snapshot and b.balance_before = 0
            and b.balance_after = b.delta and b.created_at = p.paid_at) <> 1
),
invalid_notifications as (
    select t.id
    from seed_transactions t
    left join public.transaction_notifications n on n.transaction_id = t.id
    group by t.id, t.payer_id, t.created_at, t.completed_at
    having count(n.id) <> 2
        or count(*) filter (where n.kind = 'CREATED' and n.recipient_id = t.payer_id
            and n.created_at = t.created_at and n.published_at = n.created_at and n.read_at = t.completed_at) <> 1
        or count(*) filter (where n.kind = 'SUCCEEDED' and n.recipient_id = t.payer_id
            and n.created_at = t.completed_at and n.published_at = n.created_at and n.read_at = t.completed_at) <> 1
),
duplicate_groups as (
    select lower(email) as duplicate_key from seed_users group by lower(email) having count(*) > 1
    union all
    select customer_code from seed_users group by customer_code having count(*) > 1
    union all
    select lower(username) from seed_users group by lower(username) having count(*) > 1
    union all
    select user_id::text from seed_payments group by user_id having count(*) > 1
    union all
    select payment_code from seed_payments group by payment_code having count(*) > 1
    union all
    select transaction_code from seed_transactions group by transaction_code having count(*) > 1
    union all
    select idempotency_key from seed_transactions group by idempotency_key having count(*) > 1
    union all
    select source_reference from public.boost_ledger_entries
    where source_type = 'MEMBERSHIP_PAYMENT' and source_reference in (select id::text from seed_payments)
    group by source_reference having count(*) > 1
),
checks(section, check_name, expected, actual) as (
    select 1, 'plan.' || e.plan_code || '.count', e.quantity, coalesce(s.quantity, 0)
    from expected_plans e left join plan_totals s using (plan_code)
    union all
    select 1, 'plan.' || e.plan_code || '.revenue_vnd', e.quantity * e.unit_price, coalesce(s.revenue, 0)
    from expected_plans e left join plan_totals s using (plan_code)
    union all
    select 2, 'type.' || e.transaction_type || '.count', e.quantity, coalesce(s.quantity, 0)
    from expected_types e left join type_totals s on s.type = e.transaction_type
    union all
    select 2, 'type.' || e.transaction_type || '.revenue_vnd', e.revenue, coalesce(s.revenue, 0)
    from expected_types e left join type_totals s on s.type = e.transaction_type
    union all select 3, 'batch.accounts', 80, count(*) from seed_users
    union all select 3, 'batch.payments', 80, count(*) from seed_payments
    union all select 3, 'batch.transactions', 80, count(*) from seed_transactions
    union all select 3, 'batch.succeeded_revenue_vnd', 2220000, coalesce(sum(amount), 0)
              from seed_transactions where status = 'SUCCEEDED'
    union all select 4, 'mismatch.payment_or_ledger', 0, count(*) from invalid_links
    union all select 4, 'mismatch.ledger_without_payment', 0, count(*) from seed_transactions t
              where not exists (select 1 from seed_payments p
                                where t.reference_type = 'MEMBERSHIP_PAYMENT' and t.reference_id = p.id)
    union all select 4, 'mismatch.membership_or_balance', 0, count(*) from invalid_memberships
    union all select 4, 'mismatch.timeline', 0, count(*) from invalid_events
    union all select 4, 'mismatch.boost_credit', 0, count(*) from invalid_credits
    union all select 4, 'mismatch.notification', 0, count(*) from invalid_notifications
    union all select 4, 'mismatch.duplicate_keys', 0, count(*) from duplicate_groups
)
select check_name, expected, actual, expected = actual as ok
from checks
order by section, check_name;
