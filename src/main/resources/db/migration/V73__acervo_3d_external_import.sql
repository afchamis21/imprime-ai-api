-- V73: Importador de Acervo 3D — proveniência e licença de modelos importados de APIs externas
-- (Thingiverse, Sketchfab, Smithsonian, NASA). Somente CC0 e CC-BY são aceitas.

ALTER TABLE model_3d
    ADD COLUMN IF NOT EXISTS source_provider     VARCHAR(30),
    ADD COLUMN IF NOT EXISTS source_external_id  VARCHAR(200),
    ADD COLUMN IF NOT EXISTS source_url          VARCHAR(1000),
    ADD COLUMN IF NOT EXISTS source_author       VARCHAR(200),
    ADD COLUMN IF NOT EXISTS source_author_url   VARCHAR(1000),
    ADD COLUMN IF NOT EXISTS source_license      VARCHAR(20),
    ADD COLUMN IF NOT EXISTS source_license_raw  VARCHAR(200),
    ADD COLUMN IF NOT EXISTS attribution_text    TEXT,
    ADD COLUMN IF NOT EXISTS source_imported_at  TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS license_verified_at TIMESTAMP WITH TIME ZONE;

ALTER TABLE model_3d
    DROP CONSTRAINT IF EXISTS chk_model_3d_source_provider,
    DROP CONSTRAINT IF EXISTS chk_model_3d_source_license;

ALTER TABLE model_3d
    ADD CONSTRAINT chk_model_3d_source_provider
        CHECK (source_provider IS NULL OR source_provider IN ('THINGIVERSE', 'SKETCHFAB', 'SMITHSONIAN', 'NASA')),
    ADD CONSTRAINT chk_model_3d_source_license
        CHECK (source_license IS NULL OR source_license IN ('CC0', 'CC-BY'));

-- Impede importar o mesmo item externo duas vezes
CREATE UNIQUE INDEX IF NOT EXISTS uq_model_3d_source_item
    ON model_3d (source_provider, source_external_id)
    WHERE source_provider IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_model_3d_source_verified
    ON model_3d (source_provider, license_verified_at)
    WHERE source_provider IS NOT NULL;
