-- U84: Rollback V84
DELETE FROM message_lkup WHERE code IN ('SHP_001', 'SHP_002', 'SHP_003', 'SHP_004', 'SHP_005');

ALTER TABLE order_shipment
    DROP COLUMN IF EXISTS agency_snapshot,
    DROP COLUMN IF EXISTS agency_id;

DROP TABLE IF EXISTS maker_shipping_carrier_config;
