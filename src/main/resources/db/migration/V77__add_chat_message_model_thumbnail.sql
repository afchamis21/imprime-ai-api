ALTER TABLE chat_message
    ADD COLUMN thumbnail_order_file_id BIGINT
        REFERENCES order_file_asset (order_file_asset_id) ON DELETE SET NULL;
