package com.app.game.tetris.gameserviceImpl;

import com.app.game.tetris.client.GameClient;
import com.app.game.tetris.gameservice.GameService;
import com.app.game.tetris.model.Game;
import com.app.service.grpc.Empty;
import com.app.service.grpc.GameIntegrationServiceGrpc;
import com.app.service.grpc.GameRecordRequest;
import com.app.service.grpc.PlayerRequest;
import lombok.extern.slf4j.Slf4j;
import net.devh.boot.grpc.client.inject.GrpcClient;
import org.json.JSONObject;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@Slf4j
public class GameServiceImpl implements GameService {

    // Синхронный gRPC-клиент (сгенерирован из .proto), внедряемый starter-библиотекой net.devh
    // по имени канала "game-service" (адрес и дедлайн 5s заданы в application.properties).
    // Используется в getGameData, getAllGames и doRecord; блокирующее ожидание ответа
    // безопасно паркует виртуальный поток Loom, не занимая OS-поток.
    @GrpcClient("game-service")
    private GameIntegrationServiceGrpc.GameIntegrationServiceBlockingStub gameStub;

    // Декларативный Feign-клиент для каскадного удаления записей игрока по HTTP
    private final GameClient gameClient;

    public GameServiceImpl(GameClient gameClient) {
        this.gameClient = gameClient;
    }

    // Запрашивает глобальный и личный рекорды игрока по gRPC
    // и собирает JSON-строку через JSONObject (при сбое возвращает "{}")
    @Override
    public String getGameData(String playerName) {
        try {
            log.info("🛰️ Запрос gRPC статистики для игрока: {}", playerName);

            var request = PlayerRequest.newBuilder().setPlayerName(playerName).build();
            var res = gameStub.getGameScore(request);

            JSONObject json = new JSONObject();
            json.put("bestplayer", res.getBestPlayer());
            json.put("bestscore", res.getBestScore());
            json.put("playerbestscore", res.getPlayerBestScore());
            json.put("playerAttemptsNumber", res.getPlayerAttemptsNumber());

            return json.toString();
        } catch (Exception e) {
            log.error("❌ Ошибка gRPC при получении данных игрока {}: {}", playerName, e.getMessage());
            return "{}";
        }
    }

    // Загружает полный список результатов по gRPC для админ-панели;
    // логирование вынесено за пределы цикла маппинга, чтобы не перегружать ввод-вывод логгера
    @Override
    public List<Game> getAllGames() {
        log.info("📦 Запрос полного списка игр через gRPC");
        try {
            var response = gameStub.getAllGames(Empty.newBuilder().build());

            List<Game> games = response.getGamesList().stream()
                    .map(g -> {
                        var game = new Game(g.getPlayerName(), g.getPlayerScore());
                        game.setId(g.getId());
                        return game;
                    })
                    .toList();

            log.info("🎯 Успешно смапплено {} игр из gRPC-канала", games.size());
            return games;

        } catch (Exception e) {
            log.error("❌ Ошибка при получении списка игр по gRPC: {}", e.getMessage());
            return List.of();
        }
    }

    // Синхронный Feign-вызов каскадного удаления: выполняется в виртуальном потоке Loom,
    // который уже запущен на уровне TetrisController (отдельный @Async не нужен)
    @Override
    public void deleteGameData(String playerName) {
        try {
            log.info("🗑️ Вызов каскадного удаления Feign для игрока: {}", playerName);
            gameClient.deleteGameData(playerName);
        } catch (Exception e) {
            log.error("❌ Ошибка Feign при каскадном удалении данных: {}", e.getMessage());
        }
    }

    // Отправляет финальный счет партии по gRPC в PG-microservice
    @Override
    public void doRecord(Game game) {
        try {
            log.info("🏆 gRPC: Сохранение рекорда для игрока: {}", game.getPlayerName());

            var request = GameRecordRequest.newBuilder()
                    .setPlayerName(game.getPlayerName())
                    .setPlayerScore(game.getPlayerScore())
                    .build();

            gameStub.doRecord(request);
            log.info("✅ Рекорд успешно отправлен через gRPC");
        } catch (Exception e) {
            log.error("❌ Ошибка gRPC при сохранении рекорда: {}", e.getMessage());
        }
    }
}