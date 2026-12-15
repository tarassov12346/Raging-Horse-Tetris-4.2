package com.app.game.tetris.configuration;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.Map;

@Slf4j
public class UserHandshakeInterceptor implements HandshakeInterceptor {

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {

        // Извлекаем идентификаторы игрока, проброшенные API Gateway после валидации JWT
        String userId = request.getHeaders().getFirst("X-User-Id");
        String username = request.getHeaders().getFirst("X-User-Name");

        // Защита от прямого подключения в обход Gateway или с пустыми заголовками:
        // отклоняем рукопожатие на уровне HTTP до создания WebSocket-сессии
        if (userId == null || userId.isBlank() || username == null || username.isBlank()) {
            log.warn("⛔ Отклонено неавторизованное WebSocket-рукопожатие с адреса {}: отсутствуют заголовки X-User-Id / X-User-Name",
                    request.getRemoteAddress());
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }

        // attributes локальна для текущего рукопожатия (после апгрейда (момент превращения обычного HTTP-запроса в постоянный WebSocket-канал) Spring перенесёт её в ConcurrentHashMap сессии)
        attributes.put("userId", userId);
        attributes.put("username", username);
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception ex) {
        // Логика после хэндшейка не требуется, но это обязательный метод интерфейса HandshakeInterceptor
    }
}
