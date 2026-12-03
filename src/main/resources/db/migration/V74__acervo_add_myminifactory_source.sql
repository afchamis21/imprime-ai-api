-- V74: Importador de Acervo 3D — nova fonte MyMiniFactory

ALTER TABLE model_3d
    DROP CONSTRAINT IF EXISTS chk_model_3d_source_provider;

ALTER TABLE model_3d
    ADD CONSTRAINT chk_model_3d_source_provider
        CHECK (source_provider IS NULL
            OR source_provider IN ('THINGIVERSE', 'SKETCHFAB', 'SMITHSONIAN', 'NASA', 'MYMINIFACTORY'));
