package org.imprime.ai.api.model.enums;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.imprime.ai.api.model.converter.base.CodeAttributeConverter;

@Getter
@RequiredArgsConstructor
public enum ExternalCatalogSource implements CodeAttribute {
    THINGIVERSE("THINGIVERSE", "Thingiverse"),
    SKETCHFAB("SKETCHFAB", "Sketchfab"),
    SMITHSONIAN("SMITHSONIAN", "Smithsonian"),
    NASA("NASA", "NASA"),
    MYMINIFACTORY("MYMINIFACTORY", "MyMiniFactory");

    private final String code;
    private final String label;

    @jakarta.persistence.Converter
    public static class Converter extends CodeAttributeConverter<ExternalCatalogSource> {
        public Converter() {
            super(ExternalCatalogSource.class);
        }
    }
}
