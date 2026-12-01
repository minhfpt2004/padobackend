-- Date correction for the seeded marketplace batch. Preview by default; pass -v apply=true to commit.
\if :{?apply}
\else
\set apply false
\endif

begin isolation level repeatable read;
set local lock_timeout = '5s';
set local statement_timeout = '30s';

select version from public.app_schema_migrations
where version = 'SEED:marketplace-2026-12-v1' for update;
select exists (select 1 from public.app_schema_migrations
    where version = 'SEED:marketplace-2026-12-v1:GMV-NOVEMBER') as already_moved \gset
\if :already_moved
rollback;
\echo November marketplace seed dates are already applied.
\else

create temporary table shifted_orders on commit drop as
with members as (
    select id, created_at from public.users
    where email like '%@membership-2026-11-v1.seed.pado.test' or email like '%@hopthu.example'
       or id in (select user_id from public.membership_payments where payment_code like 'PADOSEED202611V1%')
), candidates as (
    select o.id as order_id, t.id as transaction_id, p.id as product_id, t.amount, o.delivery_type,
        t.completed_at as original_completion,
        case when b.product_id = p.id then b.id end as boost_id,
        case when b.product_id = p.id then b.effective_until - b.effective_from end as boost_duration,
        greatest(seller.created_at, buyer.created_at,
            case when b.product_id = p.id then credit.created_at end,
            timestamptz '2026-11-04 09:00:00+07' + ((number.n * 7) % 19) * interval '1 day')
            + interval '2 hours' + ((number.n * 17) % 155) * interval '1 minute' as listed_at,
        number.n
    from public.purchase_orders o
    join public.financial_transactions t on t.reference_type = 'ORDER' and t.reference_id = o.id
        and t.buyer_id = o.buyer_id and t.seller_id = o.seller_id and t.amount = o.total_amount
    join public.products p on p.id = o.product_id and p.owner_id = o.seller_id and p.listing_status = 'SOLD'
    join members seller on seller.id = o.seller_id
    join members buyer on buyer.id = o.buyer_id
    join public.boost_ledger_entries b on b.user_id = seller.id and b.source_type = 'PRODUCT_BOOST'
        and b.operation_key ~ '^SEED:marketplace-2026-12-v1:BOOST:[0-9]+$'
    join public.membership_payments payment on payment.user_id = seller.id and payment.payment_code like 'PADOSEED202611V1%'
    join public.boost_ledger_entries credit on credit.source_type = 'MEMBERSHIP_PAYMENT'
        and credit.source_reference = payment.id::text and credit.user_id = seller.id
    cross join lateral (select split_part(b.operation_key, ':', 4)::integer as n) number
    cross join lateral (select 'SEED:marketplace-2026-12-v1:ORDER:' || number.n as key) raw_key
    where t.type = 'ORDER_PAYMENT' and t.currency = 'VND' and t.status = 'SUCCEEDED' and o.status = 'COMPLETED'
        and t.completed_at >= timestamptz '2026-12-01 00:00:00+07'
        and t.completed_at <= (select applied_at from public.app_schema_migrations
                              where version = 'SEED:marketplace-2026-12-v1')
        -- Match the exact CreationKey digest used by OrderService, scoped to the seed buyer and order key.
        and t.idempotency_key = 'CREATE:' || encode(sha256(
            int4send(5) || convert_to('ORDER', 'UTF8')
            || int4send(length(o.buyer_id::text)) || convert_to(o.buyer_id::text, 'UTF8')
            || int4send(length(raw_key.key)) || convert_to(raw_key.key, 'UTF8')), 'hex')
), placement as (
    select *, listed_at + (24 + n % 17) * interval '1 minute' as boosted_at,
              listed_at + (70 + n % 35) * interval '1 minute' as placed_at
    from candidates
), acceptance as (
    select *, placed_at + (16 + (n * 11) % 51) * interval '1 minute' as confirmed_at
    from placement
)
select *, confirmed_at + case when delivery_type = 'SHIP' then (21 + n % 14) * interval '1 hour'
                              else (3 + n % 5) * interval '1 hour' end
              + (n * 19 % 53) * interval '1 minute' as finished_at,
          boosted_at + boost_duration as boost_end
from acceptance;

do $$
begin
    if (select count(*) from shifted_orders) <> 18
            or (select count(distinct order_id) from shifted_orders) <> 18
            or (select count(boost_id) from shifted_orders) <> 8
            or (select sum(amount) from shifted_orders) <> 5130000
            or exists (select 1 from shifted_orders where finished_at < timestamptz '2026-11-01 00:00:00+07'
                       or finished_at >= timestamptz '2026-12-01 00:00:00+07') then
        raise exception 'Unexpected source orders or November schedule. Seed dates left intact.';
    end if;
    if exists (
        select 1 from shifted_orders s left join public.transaction_events e on e.transaction_id = s.transaction_id
        group by s.transaction_id
        having count(e.id) <> 3 or count(distinct e.event_type) filter (where e.event_type in
            ('TRANSACTION_CREATED', 'ORDER_ACCEPTED', 'ORDER_COMPLETED')) <> 3
    ) then
        raise exception 'Unexpected transaction history. Seed dates left intact.';
    end if;
end $$;

update public.purchase_orders o set created_at = s.placed_at, completed_at = s.finished_at, updated_at = s.finished_at
from shifted_orders s where o.id = s.order_id;

update public.financial_transactions t set created_at = s.placed_at, completed_at = s.finished_at,
    updated_at = s.finished_at, version = t.version + 1
from shifted_orders s where t.id = s.transaction_id;

update public.products p set created_at = s.listed_at, updated_at = s.finished_at,
    status_changed_at = s.finished_at, boosted_until = case when p.boosted_until is not null then s.boost_end end,
    version = p.version + 1
from shifted_orders s where p.id = s.product_id;

update public.boost_ledger_entries b set created_at = s.boosted_at, effective_from = s.boosted_at,
    effective_until = s.boost_end
from shifted_orders s where b.id = s.boost_id;

-- The exclusive lock on this table keeps the append-only override private to this transaction.
alter table public.transaction_events disable trigger transaction_events_append_only;
update public.transaction_events e set created_at = case e.event_type
    when 'TRANSACTION_CREATED' then s.placed_at when 'ORDER_ACCEPTED' then s.confirmed_at else s.finished_at end
from shifted_orders s where e.transaction_id = s.transaction_id;
alter table public.transaction_events enable trigger transaction_events_append_only;

with notification_times as (
    select n.id, e.created_at, s.finished_at
    from shifted_orders s join public.transaction_notifications n on n.transaction_id = s.transaction_id
    join public.transaction_events e on e.transaction_id = s.transaction_id and e.event_type = case n.kind
        when 'CREATED' then 'TRANSACTION_CREATED' when 'CONFIRMED' then 'ORDER_ACCEPTED' when 'SUCCEEDED' then 'ORDER_COMPLETED' end
)
update public.transaction_notifications n set created_at = d.created_at,
    published_at = case when n.published_at is not null then d.created_at end,
    read_at = case when n.read_at is not null then d.finished_at end
from notification_times d where n.id = d.id;

with audit_times as (
    select details.*, s.boost_end, s.boost_id, s.original_completion
    from shifted_orders s cross join lateral (values
        ('ORDER', s.order_id::text, 'ORDER_CREATED', s.placed_at),
        ('ORDER', s.order_id::text, 'ORDER_CONFIRMED', s.confirmed_at),
        ('ORDER', s.order_id::text, 'ORDER_COMPLETED', s.finished_at),
        ('FINANCIAL_TRANSACTION', s.transaction_id::text, 'FINANCIAL_TRANSACTION_CREATED', s.placed_at),
        ('FINANCIAL_TRANSACTION', s.transaction_id::text, 'FINANCIAL_TRANSACTION_PROCESSING', s.confirmed_at),
        ('FINANCIAL_TRANSACTION', s.transaction_id::text, 'FINANCIAL_TRANSACTION_SUCCEEDED', s.finished_at),
        ('PRODUCT', s.product_id::text, 'PRODUCT_CREATED', s.listed_at),
        ('PRODUCT', s.product_id::text, 'PRODUCT_RESERVED', s.confirmed_at),
        ('PRODUCT', s.product_id::text, 'PRODUCT_SOLD', s.finished_at),
        ('PRODUCT', s.product_id::text, 'PRODUCT_BOOSTED', s.boosted_at)
    ) as details(target_type, target_id, event_type, shifted_at)
)
update public.audit_events a set created_at = d.shifted_at, metadata = case when a.event_type = 'PRODUCT_BOOSTED'
    then jsonb_set(a.metadata, '{boostedUntil}', to_jsonb(to_char(d.boost_end at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')))
    else a.metadata end
from audit_times d where a.target_type = d.target_type and a.target_id = d.target_id and a.event_type = d.event_type
    and a.created_at between d.original_completion - interval '5 minutes' and d.original_completion + interval '5 minutes'
    and (a.event_type <> 'PRODUCT_BOOSTED' or a.metadata ->> 'ledgerEntryId' = d.boost_id::text);

do $$
begin
    if exists (
        select 1 from shifted_orders s
        join public.purchase_orders o on o.id = s.order_id
        join public.financial_transactions t on t.id = s.transaction_id
        join public.products p on p.id = s.product_id
        where o.completed_at is distinct from s.finished_at or t.completed_at is distinct from s.finished_at
            or t.created_at is distinct from o.created_at or p.created_at >= o.created_at
            or t.amount is distinct from s.amount
    ) or (select count(*) from shifted_orders s join public.transaction_notifications n
        on n.transaction_id = s.transaction_id and n.published_at = n.created_at and n.read_at = s.finished_at) <> 108 then
        raise exception 'November dates failed reconciliation. Seed dates left intact.';
    end if;
end $$;

insert into public.app_schema_migrations(version, applied_at, summary)
values ('SEED:marketplace-2026-12-v1:GMV-NOVEMBER', now(), 'Dated 18 simulated completed orders in November 2026');

select count(*) as shifted_orders, sum(t.amount) as gmv_vnd,
    min(t.completed_at at time zone 'Asia/Ho_Chi_Minh') as first_completion_vn,
    max(t.completed_at at time zone 'Asia/Ho_Chi_Minh') as last_completion_vn
from shifted_orders s join public.financial_transactions t on t.id = s.transaction_id;

\if :apply
commit;
\else
rollback;
\endif
\endif
