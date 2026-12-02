ALTER TABLE users
    ADD COLUMN birth_date DATE;

ALTER TABLE company
    ADD COLUMN monthly_income NUMERIC(14, 2),
    ADD CONSTRAINT ck_company_monthly_income_positive CHECK (
        monthly_income IS NULL OR monthly_income > 0
    );

INSERT INTO message_lkup (
    code, language_code, text, type, guid, status,
    create_dt, create_user, update_dt, update_user
)
VALUES
    ('USR_026', 'en-US', 'Birth date is required.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('USR_026', 'pt-BR', 'A data de nascimento é obrigatória.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('USR_026', 'es-ES', 'La fecha de nacimiento es obligatoria.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('USR_027', 'en-US', 'Invalid birth date. Please provide a valid date in the past.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('USR_027', 'pt-BR', 'Data de nascimento inválida. Informe uma data válida no passado.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('USR_027', 'es-ES', 'Fecha de nacimiento inválida. Indique una fecha válida en el pasado.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('COM_011', 'en-US', 'Monthly income or revenue is required.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('COM_011', 'pt-BR', 'A renda ou faturamento mensal é obrigatório.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('COM_011', 'es-ES', 'Los ingresos o facturación mensual son obligatorios.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('COM_012', 'en-US', 'Invalid monthly income or revenue. Please provide a value greater than zero.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('COM_012', 'pt-BR', 'Renda ou faturamento mensal inválido. Informe um valor maior que zero.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('COM_012', 'es-ES', 'Ingresos o facturación mensual inválidos. Indique un valor mayor que cero.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System');
