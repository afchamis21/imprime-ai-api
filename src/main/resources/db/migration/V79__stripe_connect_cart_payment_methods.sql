-- Stripe Connect (Direct Charges) + seleção de método de pagamento (Pix / Cartão) no carrinho.

-- 1. Conta conectada do maker e pausa de vendas
ALTER TABLE company
    ADD COLUMN IF NOT EXISTS stripe_account_id         VARCHAR(64),
    ADD COLUMN IF NOT EXISTS stripe_charges_enabled    BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS stripe_payouts_enabled    BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS stripe_account_synced_at  TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS sales_paused_at           TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS sales_paused_reason       VARCHAR(300);

CREATE UNIQUE INDEX IF NOT EXISTS uq_company_stripe_account_id
    ON company (stripe_account_id)
    WHERE stripe_account_id IS NOT NULL;

-- 2. Snapshot financeiro do checkout no pedido (centavos inteiros)
ALTER TABLE orders
    ADD COLUMN IF NOT EXISTS payment_method        VARCHAR(10),
    ADD COLUMN IF NOT EXISTS products_cents        BIGINT,
    ADD COLUMN IF NOT EXISTS shipping_cents        BIGINT,
    ADD COLUMN IF NOT EXISTS processing_fee_cents  BIGINT,
    ADD COLUMN IF NOT EXISTS platform_fee_cents    BIGINT,
    ADD COLUMN IF NOT EXISTS application_fee_cents BIGINT,
    ADD COLUMN IF NOT EXISTS seller_tier           VARCHAR(20),
    ADD COLUMN IF NOT EXISTS stripe_account_id     VARCHAR(64),
    ADD COLUMN IF NOT EXISTS checkout_fingerprint  VARCHAR(64),
    ADD COLUMN IF NOT EXISTS checkout_expires_at   TIMESTAMP WITH TIME ZONE;

ALTER TABLE orders
    ADD CONSTRAINT ck_orders_payment_method
        CHECK (payment_method IS NULL OR payment_method IN ('pix', 'card'));

CREATE INDEX IF NOT EXISTS idx_orders_cart_checkout_pending
    ON orders (vendor_id, buyer_id, checkout_expires_at)
    WHERE payment_method IS NOT NULL AND payment_confirmed_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_order_shipment_order_delivered
    ON order_shipment (order_id)
    WHERE shipment_status = 'DELIVERED';

-- 3. Mensagens i18n das travas do checkout
INSERT INTO message_lkup (
    code, language_code, text, type, guid, status,
    create_dt, create_user, update_dt, update_user
)
VALUES
    ('PAY_001', 'en-US', 'Each checkout must contain items from a single maker.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_001', 'pt-BR', 'Cada checkout deve conter itens de um único maker.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_001', 'es-ES', 'Cada checkout debe contener artículos de un solo maker.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),

    ('PAY_002', 'en-US', 'This maker is not able to receive payments at the moment.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_002', 'pt-BR', 'Este maker não está habilitado para receber pagamentos no momento.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_002', 'es-ES', 'Este maker no está habilitado para recibir pagos en este momento.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),

    ('PAY_003', 'en-US', 'This maker''s store is temporarily paused for new orders.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_003', 'pt-BR', 'A loja deste maker está temporariamente pausada para novos pedidos.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_003', 'es-ES', 'La tienda de este maker está temporalmente pausada para nuevos pedidos.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),

    ('PAY_004', 'en-US', 'This maker has reached the limit of simultaneous open orders. Please try again later.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_004', 'pt-BR', 'Este maker atingiu o limite de pedidos simultâneos em aberto. Tente novamente mais tarde.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_004', 'es-ES', 'Este maker alcanzó el límite de pedidos simultáneos abiertos. Inténtelo más tarde.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),

    ('PAY_005', 'en-US', 'Pix is not available for this order. Please pay by credit card.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_005', 'pt-BR', 'O Pix não está disponível para este pedido. Pague com cartão de crédito.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_005', 'es-ES', 'Pix no está disponible para este pedido. Pague con tarjeta de crédito.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),

    ('PAY_006', 'en-US', 'Invalid payment method. Use "pix" or "card".', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_006', 'pt-BR', 'Método de pagamento inválido. Use "pix" ou "card".', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_006', 'es-ES', 'Método de pago inválido. Use "pix" o "card".', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),

    ('PAY_007', 'en-US', 'The shipping quote is missing, expired or does not match this order. Please quote shipping again.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_007', 'pt-BR', 'A cotação de frete está ausente, expirou ou não corresponde a este pedido. Cote o frete novamente.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_007', 'es-ES', 'La cotización de envío falta, expiró o no corresponde a este pedido. Cotice el envío nuevamente.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System');
