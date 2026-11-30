-- Mensagens específicas para bloqueios do checkout do carrinho que antes retornavam SYS_400 genérico.
INSERT INTO message_lkup (
    code, language_code, text, type, guid, status,
    create_dt, create_user, update_dt, update_user
)
VALUES
    ('PAY_008', 'en-US', 'You cannot buy products from your own store.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_008', 'pt-BR', 'Você não pode comprar produtos da sua própria loja.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_008', 'es-ES', 'No puede comprar productos de su propia tienda.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),

    ('PAY_009', 'en-US', 'One of the items in your cart is no longer available. Remove it and try again.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_009', 'pt-BR', 'Um dos itens do carrinho não está mais disponível. Remova-o e tente novamente.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System'),
    ('PAY_009', 'es-ES', 'Uno de los artículos del carrito ya no está disponible. Elimínelo e inténtelo de nuevo.', 'E', gen_random_uuid(), 'A', CURRENT_TIMESTAMP, 'System', CURRENT_TIMESTAMP, 'System');
