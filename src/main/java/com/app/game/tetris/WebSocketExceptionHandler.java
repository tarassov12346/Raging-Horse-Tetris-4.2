package com.app.game.tetris;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.web.bind.annotation.ControllerAdvice;

import java.security.Principal;

// Глобальный перехватчик исключений для всех WebSocket/STOMP контроллеров (@MessageMapping):
// - @ControllerAdvice в связке с @MessageExceptionHandler работает по аналогии с @ExceptionHandler
//   в REST, но перехватывает исключения, возникшие именно в потоке обработки STOMP-сообщений.
// - Перехватываем базовый Exception (а не web.bind.MethodArgumentNotValidException из обычного HTTP REST),
//   чтобы ни один непредвиденный сбой в @MessageMapping не потерялся молча в логах.
@Slf4j
@ControllerAdvice
@RequiredArgsConstructor
public class WebSocketExceptionHandler {

    private final SimpMessagingTemplate messagingTemplate;

    // Spring автоматически подставляет в аргументы выброшенное исключение (ex) и Principal
    // того пользователя, от которого пришел STOMP-кадр (в нашем проекте это "userId:username").
    @MessageExceptionHandler(Exception.class)
    public void handleWebSocketException(Exception ex, Principal principal) {
        String destinationId = (principal != null) ? principal.getName() : "anonymous";
        log.error("💥 Необработанная ошибка в STOMP-контроллере для {}: {}", destinationId, ex.getMessage(), ex);

        // Адресная доставка инициатору ошибки вместо широковещательного convertAndSend("/topic/..."):
        // convertAndSendToUser(destinationId, "/queue/alert", ...) маршрутизирует сообщение
        // в персональную подписку /user/queue/alert конкретного игрока (ту же очередь,
        // которую используют TetrisController.deleteUser и TetrisController.gameRestart).
        if (principal != null) {
            messagingTemplate.convertAndSendToUser(
                    destinationId,
                    "/queue/alert",
                    "Server error: " + ex.getMessage()
            );
        }
    }
}


