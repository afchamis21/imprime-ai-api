DROP INDEX IF EXISTS idx_orders_payout_release;
DROP INDEX IF EXISTS uq_orders_external_payment;
DROP INDEX IF EXISTS uq_orders_payment_reference;
ALTER TABLE orders
    DROP CONSTRAINT IF EXISTS ck_orders_payout_status,
    DROP COLUMN IF EXISTS payment_provider,
    DROP COLUMN IF EXISTS payment_reference,
    DROP COLUMN IF EXISTS external_payment_id,
    DROP COLUMN IF EXISTS seller_net_amount_cents,
    DROP COLUMN IF EXISTS payout_status,
    DROP COLUMN IF EXISTS payout_release_at,
    DROP COLUMN IF EXISTS external_payout_id,
    DROP COLUMN IF EXISTS payment_create_started,
    DROP COLUMN IF EXISTS payment_settled,
    DROP COLUMN IF EXISTS payment_blocked;
DROP INDEX IF EXISTS uq_company_asaas_account;
ALTER TABLE company
    DROP COLUMN IF EXISTS asaas_account_id,
    DROP COLUMN IF EXISTS asaas_wallet_id,
    DROP COLUMN IF EXISTS asaas_api_key_encrypted,
    DROP COLUMN IF EXISTS asaas_pix_key_encrypted,
    DROP COLUMN IF EXISTS asaas_onboarding_started,
    DROP COLUMN IF EXISTS asaas_registered_at;
