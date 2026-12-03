CREATE TABLE maker_shipping_carrier_config (
    maker_shipping_carrier_config_id BIGSERIAL PRIMARY KEY,
    company_id BIGINT NOT NULL REFERENCES company(company_id) ON DELETE CASCADE,
    carrier_company_id INTEGER NOT NULL,
    carrier_name VARCHAR(120) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    enabled_service_ids JSONB NOT NULL DEFAULT '[]'::jsonb,
    agency_id INTEGER,
    agency_snapshot JSONB,
    guid VARCHAR(36) NOT NULL UNIQUE,
    status VARCHAR(5) NOT NULL DEFAULT 'A',
    create_dt TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    create_user VARCHAR(100),
    update_dt TIMESTAMPTZ,
    update_user VARCHAR(100),
    CONSTRAINT uq_maker_shipping_carrier_company UNIQUE (company_id, carrier_company_id)
);

CREATE INDEX idx_maker_shipping_carrier_company_id
    ON maker_shipping_carrier_config (company_id);

ALTER TABLE order_shipment
    ADD COLUMN agency_id INTEGER,
    ADD COLUMN agency_snapshot JSONB;

INSERT INTO message_lkup (
    code, language_code, text, type, guid, status,
    create_dt, create_user, update_dt, update_user
)
VALUES
    ('SHP_001', 'en-US', 'Select a drop-off agency to enable this carrier.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('SHP_001', 'pt-BR', 'Selecione um ponto de postagem para ativar esta transportadora.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('SHP_001', 'es-ES', 'Seleccione un punto de envío para habilitar esta transportadora.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('SHP_002', 'en-US', 'The selected drop-off agency does not support all selected services.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('SHP_002', 'pt-BR', 'O ponto de postagem selecionado não atende todos os serviços escolhidos.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('SHP_002', 'es-ES', 'El punto de envío seleccionado no admite todos los servicios elegidos.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('SHP_003', 'en-US', 'No valid drop-off agency was found for this carrier in the store region.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('SHP_003', 'pt-BR', 'Nenhum ponto de postagem válido foi encontrado para esta transportadora na região da loja.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('SHP_003', 'es-ES', 'No se encontró un punto de envío válido para esta transportadora en la región de la tienda.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('SHP_004', 'en-US', 'Invalid shipping carrier or service.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('SHP_004', 'pt-BR', 'Transportadora ou serviço de envio inválido.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('SHP_004', 'es-ES', 'Transportadora o servicio de envío inválido.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('SHP_005', 'en-US', 'Select at least one service when enabling a carrier.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('SHP_005', 'pt-BR', 'Selecione ao menos um serviço ao habilitar uma transportadora.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('SHP_005', 'es-ES', 'Seleccione al menos un servicio al habilitar una transportadora.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System');
