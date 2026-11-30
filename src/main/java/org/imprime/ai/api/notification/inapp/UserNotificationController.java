package org.imprime.ai.api.notification.inapp;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.imprime.ai.api.http.auth.JwtAuthenticated;
import org.imprime.ai.api.http.response.BaseResponse;
import org.imprime.ai.api.http.response.PageResponse;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/users/me/notifications")
@JwtAuthenticated
@Tag(name = "Central do Usuário", description = "Notificações in-app (sino da navbar)")
public class UserNotificationController {
    private static final int MAX_PAGE_SIZE = 50;

    private final InAppNotificationService notificationService;

    @Operation(summary = "Listar notificações do usuário (mais recentes primeiro)")
    @GetMapping
    public ResponseEntity<BaseResponse<PageResponse<UserNotificationResponse>>> list(
            @Parameter(description = "Retornar apenas não lidas")
            @RequestParam(name = "unreadOnly", defaultValue = "false") boolean unreadOnly,
            @Parameter(description = "Filtrar por categoria")
            @RequestParam(name = "category", required = false) NotificationCategory category,
            @ParameterObject Pageable pageable) {
        Pageable safePageable = PageRequest.of(
                Math.max(pageable.getPageNumber(), 0),
                Math.clamp(pageable.getPageSize(), 1, MAX_PAGE_SIZE)
        );
        return BaseResponse.ok(notificationService.listMine(unreadOnly, category, safePageable));
    }

    @Operation(summary = "Quantidade de notificações não lidas (badge)")
    @GetMapping("/unread-count")
    public ResponseEntity<BaseResponse<UnreadNotificationCountResponse>> unreadCount() {
        return BaseResponse.ok(notificationService.countMine());
    }

    @Operation(summary = "Marcar uma notificação como lida")
    @PatchMapping("/{guid}/read")
    public ResponseEntity<BaseResponse<UserNotificationResponse>> markRead(@PathVariable String guid) {
        return BaseResponse.ok(notificationService.markRead(guid));
    }

    @Operation(summary = "Marcar todas as notificações como lidas")
    @PatchMapping("/read-all")
    public ResponseEntity<BaseResponse<UnreadNotificationCountResponse>> markAllRead(
            @Parameter(description = "Restringe a uma categoria")
            @RequestParam(name = "category", required = false) NotificationCategory category) {
        return BaseResponse.ok(notificationService.markAllRead(category));
    }

    @Operation(summary = "Dispensar (remover) uma notificação")
    @DeleteMapping("/{guid}")
    public ResponseEntity<BaseResponse<Void>> dismiss(@PathVariable String guid) {
        notificationService.dismiss(guid);
        return BaseResponse.ok(null);
    }
}
