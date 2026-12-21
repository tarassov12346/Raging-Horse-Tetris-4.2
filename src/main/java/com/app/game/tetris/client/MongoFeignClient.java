package com.app.game.tetris.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

// HTTP-клиент OpenFeign для легких команд к mongo-service (адрес берется из Eureka по имени сервиса).
// Тяжелые файлы (аватарки, скриншоты) и сохранения партий идут отдельно через gRPC в MongoServiceImpl.
@FeignClient(name = "mongo-service", contextId = "mongoClient")
public interface MongoFeignClient {

    // Удаляет сохраненную партию игрока
    @DeleteMapping("/delete")
    void cleanSavedGameMongodb(@RequestParam("playerName") String playerName);

    // Готовит данные нового игрока (POST вместо GET, так как запрос меняет состояние в базе)
    @PostMapping("/prepare")
    void prepareMongoDBForNewPLayer(@RequestParam("playerName") String playerName);

    // Удаляет аватарку или скриншот игрока по имени файла
    @DeleteMapping("/delete_image")
    void cleanImageMongodb(@RequestParam("playerName") String playerName,
                           @RequestParam("fileName") String fileName);

}
