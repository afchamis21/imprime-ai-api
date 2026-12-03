-- Mensagem específica ao tentar ativar perfil de Maker quando o usuário já é Maker.
INSERT INTO message_lkup (
    code, language_code, text, type, guid, status,
    create_dt, create_user, update_dt, update_user
)
VALUES
    ('USR_025', 'en-US', 'Your account already has an active Maker profile.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('USR_025', 'pt-BR', 'Sua conta já possui um perfil de Maker ativo.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('USR_025', 'es-ES', 'Su cuenta ya tiene un perfil de Maker activo.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System');
