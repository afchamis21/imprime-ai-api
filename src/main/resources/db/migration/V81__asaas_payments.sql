ALTER TABLE company
    ADD COLUMN asaas_account_id VARCHAR(64),
    ADD COLUMN asaas_wallet_id VARCHAR(64),
    ADD COLUMN asaas_api_key_encrypted TEXT,
    ADD COLUMN asaas_pix_key_encrypted TEXT,
    ADD COLUMN asaas_onboarding_started BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN asaas_registered_at TIMESTAMP WITH TIME ZONE;

CREATE UNIQUE INDEX uq_company_asaas_account ON company (asaas_account_id)
    WHERE asaas_account_id IS NOT NULL;

ALTER TABLE orders
    ADD COLUMN payment_provider VARCHAR(16),
    ADD COLUMN payment_reference VARCHAR(64),
    ADD COLUMN external_payment_id VARCHAR(120),
    ADD COLUMN seller_net_amount_cents BIGINT,
    ADD COLUMN payout_status VARCHAR(20),
    ADD COLUMN payout_release_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN external_payout_id VARCHAR(120),
    ADD COLUMN payment_create_started BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN payment_settled BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN payment_blocked BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT ck_orders_payout_status CHECK (
        payout_status IN ('HELD', 'PROCESSING', 'PAID', 'FAILED', 'CANCELLED', 'REFUND_PENDING')
    );

CREATE UNIQUE INDEX uq_orders_payment_reference ON orders (payment_reference)
    WHERE payment_reference IS NOT NULL;
CREATE UNIQUE INDEX uq_orders_external_payment ON orders (payment_provider, external_payment_id)
    WHERE external_payment_id IS NOT NULL;
CREATE INDEX idx_orders_payout_release ON orders (payout_release_at)
    WHERE payout_status = 'HELD' AND payment_settled;
