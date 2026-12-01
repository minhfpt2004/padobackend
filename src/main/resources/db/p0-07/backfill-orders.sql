with inserted as (
    insert into public.financial_transactions (
        transaction_code, type, reference_type, reference_id, attempt_number,
        buyer_id, seller_id, payer_id, payee_id, amount, currency, payment_method,
        status, pending_stage, reason_code, expires_at, completed_at, cancelled_at,
        idempotency_key, created_at, updated_at
    )
    select 'TX-ORD-' || o.id, 'ORDER_PAYMENT', 'ORDER', o.id, 1,
        o.buyer_id, o.seller_id, o.buyer_id, o.seller_id, o.total_amount, 'VND', 'OFF_PLATFORM',
        case o.status
            when 'PENDING' then 'PENDING'
            when 'CONFIRMED' then 'PROCESSING'
            when 'COMPLETED' then 'SUCCEEDED'
            when 'CANCELLED' then 'CANCELLED'
        end,
        case o.status
            when 'PENDING' then 'AWAITING_SELLER'
            when 'CONFIRMED' then 'AWAITING_COMPLETION'
        end,
        case when o.status = 'CANCELLED' then 'LEGACY_CANCELLED' end,
        case o.status
            when 'PENDING' then :sellerDeadline
            when 'CONFIRMED' then :completionDeadline
        end,
        case when o.status = 'COMPLETED' then coalesce(o.completed_at, o.updated_at) end,
        case when o.status = 'CANCELLED' then coalesce(o.cancelled_at, o.updated_at) end,
        'BACKFILL:ORDER:' || o.id, o.created_at, o.updated_at
    from public.purchase_orders o
    order by o.id
    on conflict (reference_type, reference_id) do nothing
    returning id, reference_id, status, reason_code, expires_at
)
insert into public.transaction_events (
    transaction_id, event_type, to_status, actor_role, reason_code, metadata, created_at
)
select t.id, 'LEGACY_BACKFILLED', t.status, 'SYSTEM', t.reason_code,
    jsonb_build_object(
        'legacyStatus', o.status,
        'deadlineInferred', t.expires_at is not null,
        'terminalTimestampInferred', (o.status = 'COMPLETED' and o.completed_at is null)
            or (o.status = 'CANCELLED' and o.cancelled_at is null),
        'reasonInferred', o.status = 'CANCELLED',
        'reservationMismatch', o.status = 'CONFIRMED'
            and p.listing_status is distinct from 'RESERVED'
    ), :cutover
from inserted t
join public.purchase_orders o on o.id = t.reference_id
left join public.products p on p.id = o.product_id;
