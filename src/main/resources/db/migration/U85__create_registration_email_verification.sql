-- U85: Rollback V85
DELETE FROM message_lkup WHERE code IN (
    'AUTH_001', 'AUTH_002', 'AUTH_003', 'AUTH_004',
    'AUTH_005', 'AUTH_006', 'AUTH_007', 'AUTH_008'
);

DROP TABLE IF EXISTS registration_email_verification;
