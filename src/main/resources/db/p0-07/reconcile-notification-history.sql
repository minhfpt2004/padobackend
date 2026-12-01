-- PostgreSQL. Run with psql -X -v ON_ERROR_STOP=1. Add -v apply=true to commit.
\if :{?apply}
\else
\set apply false
\endif

begin;
set local lock_timeout = '10s';
set local statement_timeout = '30s';
select pg_advisory_xact_lock(hashtext('P0_07_TRANSACTION_LEDGER_V1'));

\if :apply
select not exists (select 1 from public.app_schema_migrations
    where version = 'P1_01_NOTIFICATION_BOOST_SOURCE_V1') as needs_boost_source \gset
\if :needs_boost_source
\ir notification-boost-source.sql
insert into public.app_schema_migrations (version, applied_at, summary)
values ('P1_01_NOTIFICATION_BOOST_SOURCE_V1', now(), 'Allow product Boost activity in the notification inbox');
\endif
select not exists (select 1 from public.app_schema_migrations
    where version = 'P1_01_NOTIFICATION_BOOST_EXPIRY_V1') as needs_boost_expiry \gset
\if :needs_boost_expiry
\ir notification-boost-expiry.sql
insert into public.app_schema_migrations (version, applied_at, summary)
values ('P1_01_NOTIFICATION_BOOST_EXPIRY_V1', now(), 'Allow product Boost expiry in the notification inbox');
\endif
lock table public.transaction_notifications in share row exclusive mode;
create temporary table inbox_before on commit drop as
select n.id, to_jsonb(n) as snapshot from public.transaction_notifications n;
\endif

create temporary table notice_candidates on commit drop as
with completed_orders as (
    select t.id, t.completed_at, o.buyer_id, o.seller_id
    from public.financial_transactions t join public.purchase_orders o on o.id = t.reference_id
    where t.type = 'ORDER_PAYMENT' and t.reference_type = 'ORDER' and t.status = 'SUCCEEDED'
      and o.status = 'COMPLETED' and o.total_amount = t.amount and t.completed_at = o.completed_at
      and t.payer_id = o.buyer_id and t.buyer_id = o.buyer_id and t.seller_id = o.seller_id
      and exists (select 1 from public.transaction_events e where e.transaction_id = t.id
                  and e.event_type = 'LEGACY_BACKFILLED')
), completed_payments as (
    select t.id, t.completed_at, t.payer_id
    from public.financial_transactions t join public.membership_payments p on p.id = t.reference_id
    where t.reference_type = 'MEMBERSHIP_PAYMENT' and t.status = 'SUCCEEDED'
      and p.status = 'PAID' and p.amount = t.amount and t.completed_at = p.paid_at and t.payer_id = p.user_id
      and exists (select 1 from public.transaction_events e where e.transaction_id = t.id
                  and e.event_type = 'LEGACY_BACKFILLED')
), boost_debits as (
    select b.* from public.boost_ledger_entries b
    where b.source_type = 'PRODUCT_BOOST' and b.entry_type = 'DEBIT' and b.delta = -1
      and b.product_id is not null and nullif(btrim(b.product_title), '') is not null
      and b.created_at <= now() and b.effective_until > b.effective_from
), eligible as (
    select o.id as transaction_id, null::bigint as boost_ledger_entry_id, party.user_id as recipient_id,
           'SUCCEEDED'::text as kind, o.completed_at as occurred_at
    from completed_orders o cross join lateral (values (o.buyer_id), (o.seller_id)) party(user_id)
    union
    select id, null, payer_id, 'SUCCEEDED', completed_at from completed_payments
    union all
    select null, id, user_id, 'BOOST_APPLIED', created_at from boost_debits
    union all
    select null, b.id, b.user_id, 'BOOST_EXPIRED', b.effective_until
    from boost_debits b
    join public.products p on p.id = b.product_id and p.owner_id = b.user_id
        and p.boosted_until = b.effective_until
    where b.effective_until <= now()
      and not exists (select 1 from boost_debits newer where newer.product_id = b.product_id and newer.id > b.id)
)
select e.* from eligible e join public.users u on u.id = e.recipient_id
where e.occurred_at <= now()
  and not exists (
      select 1 from public.transaction_notifications n
      where n.recipient_id = e.recipient_id and n.kind = e.kind and (
        n.transaction_id = e.transaction_id or (e.boost_ledger_entry_id is not null
        and to_jsonb(n)->>'boost_ledger_entry_id' = e.boost_ledger_entry_id::text))
  );

select kind, count(*) as missing_notices, count(distinct recipient_id) as recipients,
       min(occurred_at) as first_event, max(occurred_at) as last_event
from notice_candidates group by kind order by kind;

\if :apply
with inserted as (
    insert into public.transaction_notifications
        (transaction_id, boost_ledger_entry_id, recipient_id, kind, created_at, published_at, read_at)
    select transaction_id, boost_ledger_entry_id, recipient_id, kind, occurred_at, occurred_at, occurred_at
    from notice_candidates order by occurred_at, recipient_id
    returning kind
)
select kind, count(*) as inserted_notices from inserted group by kind order by kind;

do $$
begin
    if exists (select 1 from inbox_before b left join public.transaction_notifications n using (id)
               where to_jsonb(n) is distinct from b.snapshot)
       or (select count(*) from public.transaction_notifications) <>
            (select count(*) from inbox_before) + (select count(*) from notice_candidates)
       or exists (select 1 from public.transaction_notifications n where n.read_at is null
                   and not exists (select 1 from inbox_before b where b.id = n.id)) then
        raise exception 'Notification reconciliation failed. Changes will roll back.';
    end if;
end $$;
commit;
\else
rollback;
\endif
