package org.imprime.ai.api.service.acervo;

/** Ordenações do Importador de Acervo 3D. */
public enum AcervoSort {
    /** Pontuação combinada (impressões, curtidas, downloads, destaques). */
    RECOMMENDED,
    /** Relevância do texto buscado, na ordem devolvida pela fonte. */
    RELEVANCE,
    DOWNLOADS,
    LIKES,
    /** Mais impressos pela comunidade ("makes"). */
    MAKES,
    NEWEST
}
