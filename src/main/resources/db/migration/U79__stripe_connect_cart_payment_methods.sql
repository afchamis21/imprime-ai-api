-- U79: Rollback V79 Stripe Connect cart payment methods

DELETE FROM message_lkup
WHERE code IN ('PAY_001', 'PAY_002', 'PAY_003', 'PAY_004', 'PAY_005', 'PAY_006', 'PAY_007');

DROP INDEX IF EXISTS idx_order_shipment_order_delivered;
DROP INDEX IF EXISTS idx_orders_cart_checkout_pending;

ALTER TABLE orders
    DROP CONSTRAINT IF EXISTS ck_orders_payment_method,
    DROP COLUMN IF EXISTS checkout_expires_at,
    DROP COLUMN IF EXISTS checkout_fingerprint,
    DROP COLUMN IF EXISTS stripe_account_id,
    DROP COLUMN IF EXISTS seller_tier,
    DROP COLUMN IF EXISTS application_fee_cents,
    DROP COLUMN IF EXISTS platform_fee_cents,
    DROP COLUMN IF EXISTS processing_fee_cents,
    DROP COLUMN IF EXISTS shipping_cents,
    DROP COLUMN IF EXISTS products_cents,
    DROP COLUMN IF EXISTS payment_method;

DROP INDEX IF EXISTS uq_company_stripe_account_id;

ALTER TABLE company
    DROP COLUMN IF EXISTS sales_paused_reason,
    DROP COLUMN IF EXISTS sales_paused_at,
    DROP COLUMN IF EXISTS stripe_account_synced_at,
    DROP COLUMN IF EXISTS stripe_payouts_enabled,
    DROP COLUMN IF EXISTS stripe_charges_enabled,
    DROP COLUMN IF EXISTS stripe_account_id;
