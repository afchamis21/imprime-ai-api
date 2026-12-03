package org.imprime.ai.api.model.enums;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.imprime.ai.api.model.converter.base.CodeAttributeConverter;

/**
 * Únicas licenças aceitas pelo Importador de Acervo 3D: permitem uso comercial e derivação.
 * Qualquer variação NC (Non-Commercial), ND (No Derivatives) ou SA (Share-Alike) é bloqueada.
 */
@Getter
@RequiredArgsConstructor
public enum SafeLicense implements CodeAttribute {
    CC0("CC0", "CC0 — Domínio Público", "https://creativecommons.org/publicdomain/zero/1.0/"),
    CC_BY("CC-BY", "CC-BY — Atribuição", "https://creativecommons.org/licenses/by/4.0/");

    private final String code;
    private final String label;
    private final String deedUrl;

    public boolean requiresAttribution() {
        return this == CC_BY;
    }

    @jakarta.persistence.Converter
    public static class Converter extends CodeAttributeConverter<SafeLicense> {
        public Converter() {
            super(SafeLicense.class);
        }
    }
}
