package com.app.game.tetris.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RequestParam;

// Декларативный HTTP-клиент OpenFeign для каскадного удаления игровой статистики:
// - name = "game-service" — имя целевого микросервиса (PostgreSQL) в реестре Eureka.
// - contextId = "gameClient" — уникальное имя бина/контекста Feign во избежание конфликтов.
@FeignClient(name = "game-service", contextId = "gameClient")
public interface GameClient {

    // Отправляет синхронный HTTP DELETE /delete?playerName=... (вызывается из GameServiceImpl в потоке Loom)
    @DeleteMapping("/delete")
    void deleteGameData(@RequestParam("playerName") String playerName);

}

