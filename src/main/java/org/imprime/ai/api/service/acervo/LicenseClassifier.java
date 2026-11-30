package org.imprime.ai.api.service.acervo;

import org.imprime.ai.api.model.enums.SafeLicense;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Classificação estrita de licenças. Na dúvida, bloqueia: só retorna CC0 ou CC-BY quando a licença
 * é reconhecida sem nenhuma cláusula Non-Commercial, No-Derivatives ou Share-Alike.
 */
public final class LicenseClassifier {
    private static final Pattern NON_COMMERCIAL = Pattern.compile(
            "non[\\s-]?commercial|\\bnc\\b|by-nc|-nc\\b|nao comercial|no comercial");
    private static final Pattern NO_DERIVATIVES = Pattern.compile(
            "no[\\s-]?deriv|\\bnd\\b|by-nd|-nd\\b|sem deriva");
    private static final Pattern SHARE_ALIKE = Pattern.compile(
            "share[\\s-]?alike|\\bsa\\b|by-sa|-sa\\b|compartilha");
    private static final Pattern PUBLIC_DOMAIN = Pattern.compile(
            "\\bcc0\\b|cc-0|public[\\s-]?domain|dominio publico|zero/1\\.0");
    private static final Pattern ATTRIBUTION = Pattern.compile(
            "\\bcc[\\s-]?by\\b|attribution|atribuicao|licenses/by/|^by$");

    private LicenseClassifier() {
    }

    public static SafeLicense classify(String rawLicense) {
        if (rawLicense == null || rawLicense.isBlank()) {
            return null;
        }
        String normalized = Normalizer.normalize(rawLicense, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT)
                .trim();

        if (NON_COMMERCIAL.matcher(normalized).find()
                || NO_DERIVATIVES.matcher(normalized).find()
                || SHARE_ALIKE.matcher(normalized).find()) {
            return null;
        }
        if (PUBLIC_DOMAIN.matcher(normalized).find()) {
            return SafeLicense.CC0;
        }
        if (ATTRIBUTION.matcher(normalized).find()) {
            return SafeLicense.CC_BY;
        }
        return null;
    }
}
