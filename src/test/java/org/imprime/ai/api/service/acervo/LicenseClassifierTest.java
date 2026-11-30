package org.imprime.ai.api.service.acervo;

import org.imprime.ai.api.model.enums.SafeLicense;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class LicenseClassifierTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "CC0 Public Domain",
            "Creative Commons - Public Domain Dedication",
            "Public Domain",
            "CC0 — Smithsonian Open Access",
            "Public Domain — NASA Media Usage Guidelines (sem copyright nos EUA)",
            "https://creativecommons.org/publicdomain/zero/1.0/"
    })
    void acceptsPublicDomainAsCc0(String raw) {
        assertEquals(SafeLicense.CC0, LicenseClassifier.classify(raw));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "CC Attribution",
            "Creative Commons - Attribution",
            "CC-BY 4.0",
            "CC BY"
    })
    void acceptsPlainAttributionAsCcBy(String raw) {
        assertEquals(SafeLicense.CC_BY, LicenseClassifier.classify(raw));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "CC Attribution-NonCommercial",
            "Creative Commons - Attribution - Non-Commercial",
            "CC BY-NC 4.0",
            "CC BY-NC-SA",
            "CC Attribution-NonCommercial-NoDerivs",
            "CC Attribution-ShareAlike",
            "Creative Commons - Attribution - Share Alike",
            "CC Attribution-NoDerivs",
            "CC BY-ND",
            "GNU - GPL",
            "BSD License",
            "Standard",
            "Editorial",
            "All Rights Reserved",
            ""
    })
    void blocksNonCommercialDerivativeRestrictedAndUnknown(String raw) {
        assertNull(LicenseClassifier.classify(raw));
    }

    @org.junit.jupiter.api.Test
    void blocksNull() {
        assertNull(LicenseClassifier.classify(null));
    }
}
