package org.imprime.ai.api.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.imprime.ai.api.http.request.order.StartOrderRequest;
import org.imprime.ai.api.http.response.BaseResponse;
import org.imprime.ai.api.http.response.StartOrderResponse;
import org.imprime.ai.api.service.ChatService;
import org.imprime.ai.api.service.OrderService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

@RestController
@RequiredArgsConstructor
@RequestMapping("/order-pipeline")
@Tag(name = "Esteira de Pedidos (Order Pipeline)", description = "Endpoints do fluxo de criação de pedidos (upload de modelo 3D) e abertura de chats de cotação com Makers")
public class PipelineController {
    private final OrderService orderService;
    private final ChatService chatService;

    //  1. - Receber modelo (metadados + arquivo)
    //     - Criar um pré-pedido e salvar o arquivo no Object Storage
    //     - Lista de vendedores na mesma Cidade -> Estado -> País do cliente.
    //       - Eventualmente podemos integrar com uma API do google maps ou algo assim para calcular as distâncias
    //     - Calcular a estimativa com base nas configurações de cada vendedor
    //       - Depois
    //     - Retornar lista à UI
    @Operation(
            summary = "Iniciar pedido com upload de modelo 3D",
            description = "Recebe o arquivo do modelo 3D (`.stl` ou `.3mf`) e o `addressGuid` de entrega do cliente, aceita um PNG opcional por arquivo nos campos `thumbnail-0`, `thumbnail-1` etc., armazena o modelo no Object Storage, cria o pedido com status inicial `QUOTING` e retorna os Makers próximos."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Pedido iniciado com sucesso e lista de Makers retornada"),
            @ApiResponse(responseCode = "400", description = "Arquivo inválido/vazio, extensão não suportada (`.stl`, `.3mf`) ou endereço inválido/inativo", content = @Content(schema = @Schema(implementation = BaseResponse.class))),
            @ApiResponse(responseCode = "401", description = "Token JWT ausente, inválido ou expirado", content = @Content(schema = @Schema(implementation = BaseResponse.class))),
            @ApiResponse(responseCode = "403", description = "O endereço informado não pertence ao usuário autenticado", content = @Content(schema = @Schema(implementation = BaseResponse.class)))
    })
    @PostMapping(value = "/start", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<BaseResponse<StartOrderResponse>> start(
            @Parameter(description = "Arquivo(s) do modelo 3D nos formatos `.stl` ou `.3mf` (1 por mesa)", required = true)
            @RequestPart("file") List<MultipartFile> files,
            @Parameter(description = "JSON opcional com metadados por mesa (`OrderPlateMetadataRequest[]`)")
            @RequestParam(value = "platesMetadata", required = false) String platesMetadata,
            @Parameter(description = "GUID do endereço de entrega pertencente ao cliente", required = true)
            @RequestParam String addressGuid,
            @RequestParam(required = false) Boolean rightsDeclared,
            @RequestParam(required = false) String declarationVersion,
            @RequestParam(required = false) String prohibitedItemsVersion,
            @RequestHeader(name = "Idempotency-Key", required = false) UUID requestId,
            MultipartHttpServletRequest multipart) {
        List<MultipartFile> thumbnails = IntStream.range(0, files.size())
                .mapToObj(index -> multipart.getFile("thumbnail-" + index))
                .toList();
        return BaseResponse.ok(orderService.start(files, thumbnails, platesMetadata,
                new StartOrderRequest(addressGuid, rightsDeclared, declarationVersion, prohibitedItemsVersion), requestId));
    }

    @PostMapping("/quote-draft")
    public ResponseEntity<BaseResponse<StartOrderResponse>> quoteDraft(@RequestParam String addressGuid) {
        return BaseResponse.ok(orderService.startQuoteDraft(addressGuid));
    }

    // TODO
    //  3. - Preço aceito/negado
    //       - Aceito -> Fechar todos os outros chats do pedido em aberto, movemos o status do pedido de pré para aprovado. Pedidos em aprovado não devem poder abrir novos chats.
    //          Mantemos o chat com o vendedor em aberto para quaisquer comunicações
    //         - Pagamento via Stripe -> Retemos o dinheiro na nossa conta. Nota Fiscal? Stripe faz?
    //       - Negado -> Chat segue
    //  4. - Pedido pronto
    //     - Precisamos integrar com alguma API dos correios, DHL Express, UPS, eu sei lá. Mas precisamos emitir um código de envio, o vendedor leva aos correios, envia o produto com o código.
    //     - Antes de gerar o código de envio, o Maker precisa fazer upload de uma foto comprovando a qualidade do produto
    //       - [?] A API que integrarmos tem webhook para atualizar sobre o pedido? Tem um endpoint que podemos chamar?
    //              Se tiver podemos fazer uma cron a cada 5 minutos para atualizar os pedidos em aberto.
    //              Temos que disponibilizar um código de rastreio, mas também temos que saber quando o produto foi entregue para liberar o valor ao maker.
    //              Também podemos ter um botão de confirmar recebimento. Mas basicamente, quando o status mover para Completo, liberamos o valor ao maker.
    //              Maker precisa poder ver na página dele o valor a receber (com o desconto da nossa plataforma)
    //  5. - Ideia: No front (ou no back) ao invéz do viacep, devemos usar uma integração com o google maps.
    //      Desse forma podemos facilmente calcular quais makers estão mais próximos do cliente, e até mesmo a distância

}
