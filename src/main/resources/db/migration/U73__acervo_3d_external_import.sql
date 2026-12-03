-- U73: Rollback V73 Importador de Acervo 3D

DROP INDEX IF EXISTS idx_model_3d_source_verified;
DROP INDEX IF EXISTS uq_model_3d_source_item;

ALTER TABLE model_3d
    DROP CONSTRAINT IF EXISTS chk_model_3d_source_license,
    DROP CONSTRAINT IF EXISTS chk_model_3d_source_provider;

ALTER TABLE model_3d
    DROP COLUMN IF EXISTS license_verified_at,
    DROP COLUMN IF EXISTS source_imported_at,
    DROP COLUMN IF EXISTS attribution_text,
    DROP COLUMN IF EXISTS source_license_raw,
    DROP COLUMN IF EXISTS source_license,
    DROP COLUMN IF EXISTS source_author_url,
    DROP COLUMN IF EXISTS source_author,
    DROP COLUMN IF EXISTS source_url,
    DROP COLUMN IF EXISTS source_external_id,
    DROP COLUMN IF EXISTS source_provider;
