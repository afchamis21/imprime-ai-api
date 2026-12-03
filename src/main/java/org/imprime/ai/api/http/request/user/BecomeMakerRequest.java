package org.imprime.ai.api.http.request.user;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;
import org.imprime.ai.api.http.request.address.RegisterAddressRequest;
import org.imprime.ai.api.http.request.company.RegisterMakerPrinterRequest;
import org.imprime.ai.api.model.enums.DocumentType;
import org.imprime.ai.api.model.enums.MaterialType;

import java.math.BigDecimal;
import java.util.List;

@Schema(description = "Dados complementares para promover um usuário autenticado ao perfil de Maker")
public record BecomeMakerRequest(
        @Schema(description = "Nome da loja ou estúdio Maker (2 a 100 caracteres)", example = "Ateliê 3D do Lucas", requiredMode = Schema.RequiredMode.REQUIRED)
        String name,

        @Schema(description = "Tipo de documento da empresa (`CNPJ` ou `CPF`); opcional quando PF já possui CPF cadastrado", example = "CPF")
        @Nullable DocumentType documentType,

        @Schema(description = "Número do documento (`CNPJ` ou `CPF`); opcional quando PF já possui CPF cadastrado", example = "52998224725")
        @Nullable String document,

        @Schema(description = "Indica se deve reutilizar o endereço pessoal já cadastrado pelo usuário", example = "true")
        @Nullable Boolean useUserAddress,

        @Schema(description = "GUID de um endereço pessoal específico do usuário para reutilizar como sede do estúdio")
        @Nullable String sourceAddressGuid,

        @Schema(description = "Latitude geocodificada para complementar o endereço pessoal reutilizado caso esteja ausente")
        @Nullable Double sourceAddressLatitude,

        @Schema(description = "Longitude geocodificada para complementar o endereço pessoal reutilizado caso esteja ausente")
        @Nullable Double sourceAddressLongitude,

        @Schema(description = "Novo endereço sede do estúdio (obrigatório quando não reutilizar um endereço pessoal)")
        @Nullable RegisterAddressRequest address,

        @Schema(description = "Lista de impressoras selecionadas do catálogo fixo")
        @Nullable List<RegisterMakerPrinterRequest> printers,

        @Schema(description = "GUID da impressora principal do catálogo (fallback de entrada única)")
        @Nullable String primaryPrinterCatalogGuid,

        @Schema(description = "Indica se o Maker aceita pedidos de orçamento personalizado (padrão true)")
        @Nullable Boolean acceptingCustomQuotes,

        @Schema(description = "Indica se o estúdio imprime colorido / multicolor")
        @Nullable Boolean supportsMulticolor,

        @Schema(description = "Número máximo de cores/slots simultâneos no estúdio")
        @Nullable Integer maxMulticolorSlots,

        @Schema(description = "Materiais operados pelo Maker (quando omitido, herda das impressoras selecionadas)")
        @Nullable List<MaterialType> materials,

        @Schema(description = "Oferece pós-processamento / lixamento / acabamento")
        @Nullable Boolean offersPostProcessing,

        @Schema(description = "Oferece pintura artística ou automotiva")
        @Nullable Boolean offersPainting,

        @Schema(description = "Oferece modelagem CAD sob medida")
        @Nullable Boolean offersCadModeling,

        @Schema(description = "Aceita pedidos expressos com prioridade")
        @Nullable Boolean supportsExpressOrders,

        @Schema(description = "Menor altura de camada atendida em mm (ex: 0.08)")
        @Nullable BigDecimal minLayerHeightMm,

        @Schema(description = "Observações técnicas do estúdio")
        @Nullable String technicalNotes,

        @Schema(description = "Renda mensal (PF) ou faturamento mensal (PJ) em reais", example = "5000.00")
        @Nullable BigDecimal monthlyIncome
) {
}
