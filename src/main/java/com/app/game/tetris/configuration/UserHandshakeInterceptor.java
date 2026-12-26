package com.app.game.tetris.configuration;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.Map;

// Перехватчик стартового HTTP/1.1 рукопожатия (Upgrade: websocket) на стороне игрового сервиса.
// Срабатывает 1 раз при открытии соединения — это единственный момент, когда у WebSocket еще есть
// HTTP-заголовки: после ответа "101 Switching Protocols" HTTP отключается, и дальше по TCP летают только
// бинарные фреймы без HTTP-шапки. Задача класса — перенести личность игрока из заголовков в сессию.
@Slf4j
public class UserHandshakeInterceptor implements HandshakeInterceptor {

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {

        // 1. Извлекаем идентификаторы игрока из HTTP-шапки, которые вклеил API Gateway после проверки JWT.
        String userId = request.getHeaders().getFirst("X-User-Id");
        String username = request.getHeaders().getFirst("X-User-Name");

        // 2. Защита периметра: если кто-то постучался напрямую в обход Gateway или с пустыми заголовками,
        // ставим 401 Unauthorized и возвращаем false — рукопожатие обрывается до создания WebSocket-сессии.
        if (userId == null || userId.isBlank() || username == null || username.isBlank()) {
            log.warn("⛔ Отклонено неавторизованное WebSocket-рукопожатие с адреса {}: отсутствуют заголовки X-User-Id / X-User-Name",
                    request.getRemoteAddress());
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }

        // 3. Сохраняем данные игрока в мапу атрибутов рукопожатия:
        // сразу после апгрейда (101 Switching Protocols) Spring перенесёт эту Map в потокобезопасную
        // ConcurrentHashMap внутри WebSocketSession, откуда её будут читать ChannelInterceptor и @MessageMapping
        // на протяжении всей игры (пока открыт TCP-сокет).
        attributes.put("userId", userId);
        attributes.put("username", username);
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception ex) {
        // Обязательный метод контракта HandshakeInterceptor (вызывается сразу после ответа 101 или ошибки);
        // дополнительная очистка/логика здесь не требуется.
    }
}
