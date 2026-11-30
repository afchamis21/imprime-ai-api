package org.imprime.ai.api.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Credenciais e limites das APIs externas consultadas pelo Importador de Acervo 3D.
 * Fontes sem credencial obrigatória (Sketchfab, Smithsonian 3D, NASA) funcionam sem configuração.
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "imprime.ai.external-catalog")
public class ExternalCatalogProperties {
    /** App Token do Thingiverse (https://www.thingiverse.com/developers). Obrigatório para essa fonte. */
    private String thingiverseAppToken;
    /** Chave de API gratuita da MyMiniFactory (https://www.myminifactory.com/settings/developer). */
    private String myMiniFactoryApiKey;
    /** Token opcional do Sketchfab; a busca pública funciona sem ele. */
    private String sketchfabApiToken;
    /** Token opcional do GitHub para elevar o rate-limit ao ler o repositório NASA-3D-Resources. */
    private String githubToken;
    private int connectTimeoutSeconds = 8;
    private int readTimeoutSeconds = 20;
    /** Tempo de vida (minutos) do cache de buscas e candidatos já verificados. */
    private int cacheTtlMinutes = 30;
    /** Quantidade máxima de modelos importados revalidados a cada "Sincronizar Agora". */
    private int syncBatchSize = 60;
    /** Tamanho máximo (bytes) de um arquivo baixado da fonte durante a importação. */
    private long maxImportFileBytes = 150L * 1024 * 1024;
}
