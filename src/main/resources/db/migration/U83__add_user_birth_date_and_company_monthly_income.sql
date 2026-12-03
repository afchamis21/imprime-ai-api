-- U83: Rollback V83
DELETE FROM message_lkup WHERE code IN ('USR_026', 'USR_027', 'COM_011', 'COM_012');

ALTER TABLE company
    DROP CONSTRAINT IF EXISTS ck_company_monthly_income_positive,
    DROP COLUMN IF EXISTS monthly_income;

ALTER TABLE users
    DROP COLUMN IF EXISTS birth_date;
