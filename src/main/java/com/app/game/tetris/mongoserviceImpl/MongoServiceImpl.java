package com.app.game.tetris.mongoserviceImpl;

import com.app.game.tetris.client.MongoFeignClient;
import com.app.game.tetris.model.SavedGame;
import com.app.game.tetris.mongoservice.MongoService;
import com.app.service.grpc.*;
import com.google.protobuf.ByteString;
import lombok.extern.slf4j.Slf4j;
import net.devh.boot.grpc.client.inject.GrpcClient;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

@Service
@Slf4j
public class MongoServiceImpl implements MongoService {

    // Декларативный Feign-клиент для легких служебных HTTP-команд (инициализация и очистка записей)
    private final MongoFeignClient mongoFeignClient;

    // Синхронный gRPC-клиент (сгенерирован из .proto), внедряемый net.devh по имени "mongo-service":
    // базовый дедлайн 10s задан в application.properties и применяется к бинарным операциям автоматически.
    // Блокирующее ожидание ответа безопасно паркует виртуальный поток Loom, не занимая OS-поток.
    @GrpcClient("mongo-service")
    private SnapshotServiceGrpc.SnapshotServiceBlockingStub snapshotStub;

    public MongoServiceImpl(MongoFeignClient mongoFeignClient) {
        this.mongoFeignClient = mongoFeignClient;
    }

    // Загружает JPEG-скриншот игрового поля из RAM (byte[]) в MongoDB GridFS через gRPC
    @Override
    public void loadSnapShotIntoMongodb(String playerName, String fileName, byte[] data) {
        if (data == null || data.length == 0) {
            log.warn("⚠️ Пустой массив байтов для скриншота {} игрока {}, отправка отменена", fileName, playerName);
            return;
        }

        try {
            SnapshotRequest request = SnapshotRequest.newBuilder()
                    .setPlayerName(playerName)
                    .setFileName(fileName)
                    .setData(ByteString.copyFrom(data))
                    .build();

            log.info("🛰 Отправка скриншота {} ({} байт) через gRPC для игрока {}", fileName, data.length, playerName);

            SnapshotResponse response = snapshotStub.uploadSnapShot(request);

            if (response.getSuccess()) {
                log.info("✅ gRPC ответ: {}", response.getMessage());
            } else {
                log.warn("⚠️ gRPC отклонил сохранение скриншота {}: {}", fileName, response.getMessage());
            }
        } catch (Exception e) {
            log.error("❌ Ошибка gRPC при отправке скриншота {}: {}", fileName, e.getMessage());
        }
    }

    // Подготавливает документ/структуру игрока в Mongo-microservice через Feign
    @Override
    public void prepareMongoDBForNewPLayer(String playerName) {
        try {
            log.info("🪄 Подготовка БД для игрока: {}", playerName);
            mongoFeignClient.prepareMongoDBForNewPLayer(playerName);
        } catch (Exception e) {
            log.error("❌ Ошибка Feign при подготовке БД для {}: {}", playerName, e.getMessage());
        }
    }

    // Удаляет сохраненную партию игрока в Mongo-microservice через Feign
    @Override
    public void cleanSavedGameMongodb(String playerName) {
        try {
            mongoFeignClient.cleanSavedGameMongodb(playerName);
        } catch (Exception e) {
            log.error("❌ Ошибка Feign при очистке сохраненной игры для {}: {}", playerName, e.getMessage());
        }
    }

    // Сохраняет текстовую матрицу стакана и счет через gRPC с более жестким дедлайном 5s (поверх базовых 10s)
    @Override
    public void saveGame(SavedGame savedGame) {
        if (savedGame == null || savedGame.getCells() == null) {
            log.warn("⚠️ Попытка сохранить пустой объект SavedGame");
            return;
        }

        try {
            List<String> rows = Arrays.stream(savedGame.getCells())
                    .map(String::new)
                    .toList();

            SaveGameRequest request = SaveGameRequest.newBuilder()
                    .setPlayerName(savedGame.getPlayerName())
                    .setPlayerScore(savedGame.getPlayerScore())
                    .addAllRows(rows)
                    .build();

            snapshotStub.withDeadlineAfter(5, TimeUnit.SECONDS).saveGame(request);
            log.info("💾 Игра игрока {} успешно сохранена через gRPC дамп", savedGame.getPlayerName());
        } catch (Exception e) {
            log.error("❌ Ошибка gRPC при сохранении игры для {}: {}", savedGame.getPlayerName(), e.getMessage());
        }
    }

    // Загружает сохраненную матрицу стакана по gRPC с дедлайном 5s; при отсутствии или сбое возвращает Optional.empty()
    @Override
    public Optional<SavedGame> gameRestart(String playerName) {
        log.info("🔄 Запрос загрузки игры через gRPC для: {}", playerName);

        GetSavedGameRequest request = GetSavedGameRequest.newBuilder()
                .setPlayerName(playerName)
                .build();

        try {
            GetSavedGameResponse response = snapshotStub
                    .withDeadlineAfter(5, TimeUnit.SECONDS)
                    .getSavedGame(request);

            if (response.getFound()) {
                char[][] cells = response.getRowsList().stream()
                        .map(String::toCharArray)
                        .toArray(char[][]::new);

                return Optional.of(new SavedGame(response.getPlayerName(), response.getPlayerScore(), cells));
            }
        } catch (Exception e) {
            log.error("❌ Ошибка gRPC при загрузке сохраненной игры для {}: {}", playerName, e.getMessage());
        }
        return Optional.empty();
    }

    // Удаляет аватар или скриншот игрока в Mongo-microservice через Feign
    @Override
    public void cleanImageMongodb(String playerName, String fileName) {
        try {
            mongoFeignClient.cleanImageMongodb(playerName, fileName);
        } catch (Exception e) {
            log.error("❌ Ошибка Feign при удалении медиа контента для {}: {}", playerName, e.getMessage());
        }
    }

    // Загружает аватар игрока (MugShot) в виде byte[] в MongoDB GridFS через gRPC
    @Override
    public void loadMugShotIntoMongodb(String playerName, byte[] data) {
        if (data == null || data.length == 0) {
            log.warn("⚠️ Пустой массив байтов для аватара MugShot игрока {}, отправка отменена", playerName);
            return;
        }

        try {
            MugShotRequest request = MugShotRequest.newBuilder()
                    .setPlayerName(playerName)
                    .setData(ByteString.copyFrom(data))
                    .build();

            snapshotStub.uploadMugShot(request);
            log.info("👤 MugShot успешно отправлен через gRPC для {}", playerName);
        } catch (Exception e) {
            log.error("❌ Ошибка gRPC при загрузке аватара MugShot для {}: {}", playerName, e.getMessage());
        }
    }

    //   Почему чтение естественно объединено в один метод, а на запись два метода (uploadSnapShot и uploadMugShot)
    // - Запись разделена (uploadSnapShot с fileName и uploadMugShot без него), чтобы независимо
    //   развивать правила валидации/обработки пользовательских аватаров (приходит от пользователя по WebSocket)
    //   и серверных скриншотов Playwright.
    // - Чтение объединено в один метод, так как в GridFS оба типа файлов адресуются парой
    //   (playerName, fileName) и возвращаются одинаковым массивом byte[].

    // Скачивает бинарный файл (аватар или скриншот) из MongoDB GridFS по gRPC; при отсутствии или сбое возвращает byte[0]
    @Override
    public byte[] loadByteArrayFromMongodb(String playerName, String fileName) {
        DownloadRequest request = DownloadRequest.newBuilder()
                .setPlayerName(playerName)
                .setFileName(fileName)
                .build();
        try {
            var response = snapshotStub.downloadBytes(request);

            if (response.getData() == null || response.getData().isEmpty()) {
                return new byte[0];
            }

            return response.getData().toByteArray();
        } catch (Exception e) {
            log.error("❌ Ошибка gRPC при скачивании бинарных данных ({}) для {}: {}", fileName, playerName, e.getMessage());
            return new byte[0];
        }
    }
}