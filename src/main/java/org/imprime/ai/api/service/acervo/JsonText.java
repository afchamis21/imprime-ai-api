package org.imprime.ai.api.service.acervo;

import org.imprime.ai.api.model.enums.FileFormat3D;
import tools.jackson.databind.JsonNode;

import java.util.Locale;

final class JsonText {
    private JsonText() {
    }

    static String text(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        return text(node.path(field));
    }

    static String text(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        String value = node.asString();
        return value == null || value.isBlank() ? null : value.trim();
    }

    static Long number(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.path(field);
        return value.isNumber() ? value.asLong() : null;
    }

    static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max - 1) + "…";
    }

    /** Remove HTML básico das descrições originais (Thingiverse e Sketchfab devolvem markdown/HTML). */
    static String plain(String value) {
        if (value == null) {
            return null;
        }
        String stripped = value.replaceAll("(?s)<[^>]+>", " ")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replaceAll("[ \\t]+", " ")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
        return stripped.isEmpty() ? null : stripped;
    }

    static FileFormat3D formatFromFilename(String filename) {
        if (filename == null) {
            return null;
        }
        String lower = filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".stl")) return FileFormat3D.STL;
        if (lower.endsWith(".3mf")) return FileFormat3D.THREE_MF;
        if (lower.endsWith(".obj")) return FileFormat3D.OBJ;
        if (lower.endsWith(".glb") || lower.endsWith(".gltf")) return FileFormat3D.GLB;
        if (lower.endsWith(".scad")) return FileFormat3D.SCAD;
        return null;
    }
}
