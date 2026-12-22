package com.app.game.tetris.controller;

import com.app.game.tetris.displayservice.DisplayService;
import com.app.game.tetris.dto.*;
import com.app.game.tetris.gameArtefactservice.GameArtefactService;
import com.app.game.tetris.gameservice.GameService;
import com.app.game.tetris.model.Roles;
import com.app.game.tetris.model.SavedGame;
import com.app.game.tetris.model.Users;
import com.app.game.tetris.mongoservice.MongoService;
import com.app.game.tetris.tetriservice.PlayGameService;
import com.app.game.tetris.users_service.UsersService;
import jakarta.servlet.http.HttpServletResponse;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;

import java.io.OutputStream;
import java.security.Principal;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledFuture;
import java.util.stream.Collectors;

// Единый гибридный контроллер игрового движка:
// 1. Обрабатывает команды реального времени по протоколу STOMP поверх WebSocket (@MessageMapping).
// 2. Отдает бинарные медиафайлы (аватар и скриншоты из MongoDB GridFS) по HTTP (@GetMapping).
// 3. Разделяет нагрузку: быстрые операции в памяти (Hazelcast) выполняются сразу в потоке входящего
//    STOMP-канала (clientInboundChannel), а все сетевые I/O-вызовы (gRPC / Feign) выносятся
//    в виртуальные потоки Project Loom (applicationTaskExecutor), чтобы не задерживать прием команд игроков.
@Controller
public class TetrisController {
    private static final Logger log = LoggerFactory.getLogger(TetrisController.class);

    private final TaskScheduler taskScheduler; // Помечаем final для надежности
    private final PlayGameService playGameService;
    private final SimpMessagingTemplate template;
    private final UsersService usersService;
    private final GameArtefactService gameArtefactService;
    private final GameService gameService;
    private final MongoService mongoService;
    private final DisplayService displayService;

    // Внедряем стандартный исполнитель задач Spring.
    // Так как в properties включен виртуальный режим, под капотом будут Virtual Threads.
    private final Executor applicationTaskExecutor;

    // В Spring 4.3+ аннотация @Autowired над конструктором не обязательна, если он один
    public TetrisController(
            TaskScheduler taskScheduler,
            PlayGameService playGameService,
            SimpMessagingTemplate template,
            UsersService usersService,
            GameArtefactService gameArtefactService,
            GameService gameService,
            MongoService mongoService,
            DisplayService displayService,
            @Qualifier("applicationTaskExecutor") Executor applicationTaskExecutor
    ) {
        this.taskScheduler = taskScheduler;
        this.playGameService = playGameService;
        this.template = template;
        this.usersService = usersService;
        this.gameArtefactService = gameArtefactService;
        this.gameService = gameService;
        this.mongoService = mongoService;
        this.displayService = displayService;
        this.applicationTaskExecutor = applicationTaskExecutor;
    }

    // Инициализирует игровую сессию при открытии экрана игры:
    // - синхронно создает начальный стейт в Hazelcast и сразу отдает стартовый кадр игроку;
    // - в виртуальном потоке Loom выполняет фоновую подготовку (проверка ролей и MongoDB,
    //   запрос глобального рекорда через gRPC и загрузка аватара лучшего игрока).
    @MessageMapping("/hello")
    public void hello(Principal principal) {
        if (principal == null) return;
        // Безопасный парсинг без риска получить ArrayIndexOutOfBoundsException
        String destinationId = principal.getName();
        String[] parts = destinationId.split(":");
        String userId = parts[0];
        String username = parts.length > 1 ? parts[1] : "Player_" + userId;
        try {
            // 1. СИНХРОННАЯ ИНИЦИАЛИЗАЦИЯ (Быстрая логика в памяти)
            // 👇  БЫСТРАЯ ОПЕРАЦИЯ В ПАМЯТИ (поток входящего STOMP-канала: clientInboundChannel)
            // Здесь нет сети и диска: создаем объект State в RAM, кладем в Hazelcast IMap (setState)
            // и сразу отправляем стартовый стакан игроку. Все занимает микросекунды.
            var gameState = playGameService.initiateState(username, userId);
            playGameService.setState(gameState, userId);
            displayService.sendGameToBeDisplayed(gameState.getGame(), template, destinationId);
            // 2. АСИНХРОННЫЙ БЛОК (Все тяжелые I/O операции уходят в Виртуальный Поток)
            // 👇 МЕДЛЕННЫЙ СЕТЕВОЙ I/O (уходит в виртуальный поток Loom: applicationTaskExecutor)
            // Здесь начинаются походы по сети в другие микросервисы (gRPC и Feign),
            // поэтому мы выносим их из потока STOMP, чтобы не тормозить других игроков.
            CompletableFuture.runAsync(() -> {
                try {
                    // =================================================================
                    // 🔥 НОВЫЙ БЛОК: gRPC-проверка и подготовка реляционной БД в микросервисе
                    log.info("🔍 Проверка состояния БД ролей микросервиса для игрока {}...", username);
                    if (usersService.isRolesEmpty()) {
                        log.warn("⚠️ БД Ролей пуста! Запускается gRPC инициализация таблиц...");
                        usersService.prepareRolesDB();
                    } else {
                        log.info("✅ База данных микросервиса уже содержит роли.");
                    }
                    // =================================================================
                    // Шаг А: Подготовка БД (теперь выполняется явно здесь, линейно)
                    mongoService.prepareMongoDBForNewPLayer(username);
                    // Шаг Б: Запрос gRPC данных игры
                    String rawData = gameService.getGameData(username);
                    String bestPlayer = "None";
                    int bestScore = 0;
                    if (rawData != null && !rawData.isEmpty() && !rawData.equals("{}")) {
                        JSONObject jsonGameData = new JSONObject(rawData);
                        bestPlayer = jsonGameData.optString("bestplayer", "None");
                        bestScore = jsonGameData.optInt("bestscore", 0);
                    }
                    // Шаг В: Загрузка тяжелого магшота из MongoDB
                    String avatarBase64 = "";
                    if (!"None".equals(bestPlayer)) {
                        byte[] imageBytes = mongoService.loadByteArrayFromMongodb(bestPlayer, "mugShot");
                        if (imageBytes != null && imageBytes.length > 0) {
                            avatarBase64 = java.util.Base64.getEncoder().encodeToString(imageBytes);
                        }
                    }
                    // Шаг Г: Отправка приветствия клиенту через WebSocket
                    PlayerWelcomeDTO welcomeData = new PlayerWelcomeDTO(bestPlayer, bestScore, avatarBase64);
                    template.convertAndSendToUser(destinationId, "/queue/welcomeData", welcomeData);
                    log.info("🎯 Фоновая обработка для игрока {} успешно завершена", username);
                } catch (Exception e) {
                    log.error("💥 Ошибка в фоновом виртуальном потоке для {}: {}", username, e.getMessage(), e);
                }
            }, applicationTaskExecutor); // Передаем управляемый Spring-ом движок виртуальных потоков
            log.info("🚀 Основной поток контроллера освобожден для: {}", username);
        } catch (Exception e) {
            log.error("💥 Критическая ошибка инициализации в методе hello: {}", e.getMessage());
        }
    }

    // Запрашивает в виртуальном потоке Loom личный рекорд и количество попыток игрока из PG-microservice
    // по gRPC и отправляет их адресно в персональные очереди /user/queue/playerStat и
    // /user/queue/playerAttemptsNumber.
    @MessageMapping("/profile")
    public void profile(Principal principal) {
        if (principal == null) return;
        String destinationId = principal.getName();
        String userId = destinationId.split(":")[0];
        var state = playGameService.getState(userId);
        if (state == null) {
            log.warn("⚠️ Попытка доступа к профилю без активного стейта для ID: {}", userId);
            return;
        }
        String playerName = state.getGame().getPlayerName();
        // Каноничный запуск цепочки в виртуальном потоке
        CompletableFuture.runAsync(() -> {
            try {
                String rawData = gameService.getGameData(playerName);
                if (rawData != null && !rawData.isEmpty() && !rawData.equals("{}")) {
                    JSONObject jsonGameData = new JSONObject(rawData);
                    this.template.convertAndSendToUser(destinationId, "/queue/playerStat",
                            new PlayerProfileDTO(playerName, jsonGameData.optInt("playerbestscore", 0)));
                    this.template.convertAndSendToUser(destinationId, "/queue/playerAttemptsNumber",
                            new PlayerAttemptsDTO(jsonGameData.optInt("playerAttemptsNumber", 0)));
                    log.info("👤 Профиль игрока {} отправлен из виртуального потока loomExecutor", playerName);
                }
            } catch (Exception e) {
                log.error("💥 Ошибка обработки профиля для {}: {}", playerName, e.getMessage());
            }
        }, applicationTaskExecutor); // Передаем ваш единый Loom-движок
    }

    // Принимает Base64-строку нового аватара по WebSocket:
    // - декодирует Base64 в byte[] сразу в потоке входящего STOMP-канала (быстрая CPU-операция в RAM);
    // - в виртуальном потоке Loom удаляет старое фото (Feign) и отправляет новое в MongoDB GridFS (gRPC).
    @MessageMapping("/upload")
    public void upload(String imageBase64Stringsep, Principal principal) {
        if (principal == null) return;
        // 1. Безопасный парсинг ID
        String destinationId = principal.getName();
        String userId = destinationId.split(":")[0];
        try {
            // 2. Декодируем Base64 сразу в потоке входящего STOMP-канала (clientInboundChannel).
            // Это быстрая CPU-операция в памяти (микросекунды), поэтому она не задерживает прием новых сообщений,
            // а тяжелые сетевые запросы (Feign и gRPC) сразу после этого уходят в виртуальный поток Loom.
            byte[] imageBytes = Base64.getDecoder().decode(imageBase64Stringsep);
            // 3. Уходим в виртуальный поток Spring только для сетевых I/O операций
            applicationTaskExecutor.execute(() -> {
                try {
                    var state = playGameService.getState(userId);
                    if (state == null || state.getGame() == null) {
                        log.warn("⚠️ Не удалось загрузить аватар: активная игра для ID {} не найдена", userId);
                        return;
                    }
                    String playerName = state.getGame().getPlayerName();
                    // Очищаем старое фото (Feign HTTP call — идеальный блокирующий I/O для Loom)
                    mongoService.cleanImageMongodb(playerName, "");
                    // Грузим новое фото (gRPC call — идеальный блокирующий I/O для Loom)
                    mongoService.loadMugShotIntoMongodb(playerName, imageBytes);
                    log.info("📸 Аватар для игрока {} успешно обновлен в MongoDB", playerName);
                } catch (Exception e) {
                    log.error("💥 Ошибка при обработке аватара в виртуальном потоке: {}", e.getMessage(), e);
                }
            });
        } catch (IllegalArgumentException e) {
            log.error("❌ Ошибка: присланная строка не является валидным Base64: {}", e.getMessage());
        } catch (Exception e) {
            log.error("💥 Критическая ошибка в методе upload: {}", e.getMessage());
        }
    }

    // REST-эндпоинты для прямой отдачи JPEG-изображений в теги <img> на фронтенде.
    // Заголовок X-User-Id пробрасывается API Gateway после проверки JWT.
    // Запросы обслуживаются в виртуальных потоках Tomcat; если стейт или картинка отсутствуют, возвращается 404.
    // @GetMapping("/getPhoto"), /getSnapShot, /getSnapShotBest и вспомогательный метод
    @GetMapping("/getPhoto")
    public void getPhoto(@RequestHeader("X-User-Id") String userId, HttpServletResponse response) {
        String playerName = getPlayerNameOrRespond404(userId, response);
        if (playerName == null) return; // Сервер уже ответил 404, останавливаем выполнение
        byte[] image = mongoService.loadByteArrayFromMongodb(playerName, "mugShot");
        writeImageToResponse(response, image);
    }

    @GetMapping("/getSnapShot")
    public void getSnapShot(@RequestHeader("X-User-Id") String userId, HttpServletResponse response) {
        String playerName = getPlayerNameOrRespond404(userId, response);
        if (playerName == null) return;
        byte[] image = mongoService.loadByteArrayFromMongodb(playerName, "deskTopSnapShot");
        writeImageToResponse(response, image);
    }

    @GetMapping("/getSnapShotBest")
    public void getSnapShotBest(@RequestHeader("X-User-Id") String userId, HttpServletResponse response) {
        String playerName = getPlayerNameOrRespond404(userId, response);
        if (playerName == null) return;
        byte[] image = mongoService.loadByteArrayFromMongodb(playerName, "deskTopSnapShotBest");
        writeImageToResponse(response, image);
    }

    // Вспомогательный метод для чистоты кода
    // Формирует бинарный HTTP-ответ с JPEG-изображением напрямую в выходной поток сервлета:
    // - При отсутствии данных или пустом массиве байтов возвращает статус 404 Not Found вместо пустого 200 OK.
    // - Явно задает MIME-тип (image/jpeg), точный размер тела (Content-Length) и запрет кэширования устаревших кадров,
    //   чтобы браузер при каждом запросе отображал актуальный аватар или скриншот партии.
    // - Использует неблокирующий SLF4J вместо printStackTrace() при обрыве соединения со стороны клиента.
    private void writeImageToResponse(HttpServletResponse response, byte[] image) {
        if (image == null || image.length == 0) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        response.setHeader("Accept-ranges", "bytes");
        response.setContentType("image/jpeg");
        response.setContentLength(image.length);
        response.setHeader("Cache-Control", "must-revalidate, post-check=0, pre-check=0");
        try (OutputStream out = response.getOutputStream()) {
            out.write(image);
            out.flush();
        } catch (Exception e) {
            log.warn("⚠️ Не удалось записать изображение в HTTP-ответ (клиент закрыл соединение): {}", e.getMessage());
        }
    }

    // Единственный приватный метод проверки для всего REST-контроллера
    private String getPlayerNameOrRespond404(String userId, HttpServletResponse response) {
        var state = playGameService.getState(userId);
        // Если стейт неожиданно пропал (перезапуск сервера / таймаут сессии)
        if (state == null) {
            log.warn("⚠️ Сессионный In-Memory стейт для ID {} не найден. Возвращаем HTTP 404.", userId);
            response.setStatus(HttpServletResponse.SC_NOT_FOUND); // Красивый статус 404 для фронтенда
            return null;
        }
        return state.getGame().getPlayerName();
    }

    // Обновляет данные админ-панели: в виртуальном потоке Loom забирает списки пользователей (Feign)
    // и игровых результатов (gRPC) и рассылает их едиными пакетами в /topic/users и /topic/results
    // (отправляет даже пустой список [], чтобы фронтенд корректно очищал таблицу при удалении последней записи)
    @MessageMapping("/admin")
    public void admin(Principal principal) {
        if (principal == null) return;
        // 🚀 Мгновенно уходим в виртуальный поток Spring, освобождая брокер WebSocket
        applicationTaskExecutor.execute(() -> {
            try {
                // ==========================================
                // 1. ПОДГОТОВКА И ПАКЕТНАЯ ОТПРАВКА ПОЛЬЗОВАТЕЛЕЙ
                // ==========================================
                List<Users> allUsersList = usersService.getAllUsers();
                // Маппим весь список в памяти
                List<UserResponseDTO> userDtos = allUsersList.stream()
                        .map(user -> {
                            String rolesString = user.getRoles().stream()
                                    .map(Roles::getName)
                                    .collect(Collectors.joining(";"));
                            // Проверяем оба варианта имени роли ("ADMIN" и "ROLE_ADMIN"), как в deleteUser
                            boolean isAdmin = user.getRoles().stream()
                                    .anyMatch(role -> "ADMIN".equals(role.getName()) || "ROLE_ADMIN".equals(role.getName()));
                            return new UserResponseDTO(user.getId(), user.getUsername(), rolesString, isAdmin);
                        })
                        .collect(Collectors.toList());
                // Отправляем список всегда (даже пустой []), чтобы таблица на фронтенде очистилась при удалении последней записи
                this.template.convertAndSend("/topic/users", userDtos);
                // ==========================================
                // 2. ПОДГОТОВКА И ПАКЕТНАЯ ОТПРАВКА РЕЗУЛЬТАТОВ (gRPC)
                // ==========================================
                var grpcGames = gameService.getAllGames();
                List<GameRecordDTO> recordDtos = grpcGames.stream()
                        .map(game -> new GameRecordDTO(game.getId(), game.getPlayerName(), game.getPlayerScore()))
                        .collect(Collectors.toList());
                // Отправляем список всегда (даже пустой []), чтобы таблица результатов на фронте не хранила удаленную запись
                this.template.convertAndSend("/topic/results", recordDtos);
                // Один чистый лог на весь тяжелый процесс вместо сотен логов в цикле
                log.info("🎯 Админ-панель успешно обновлена. Отправлено {} пользователей и {} игровых записей для {}",
                        userDtos.size(), recordDtos.size(), principal.getName());
            } catch (Exception e) {
                log.error("💥 Ошибка при обработке данных админки в виртуальном потоке: {}", e.getMessage(), e);
            }
        });
    }

    // Каскадное удаление пользователя администратором в виртуальном потоке Loom:
    // 1. Повторно проверяет права ADMIN и запрещает удаление самого себя.
    // 2. Последовательно очищает сохранения и скриншоты в MongoDB, статистику в PostgreSQL и учетную запись в Users.
    // 3. Вызывает admin(principal) для мгновенного обновления таблиц на фронтенде.
    @MessageMapping("/admin/{targetUserId}")
    public void deleteUser(@DestinationVariable Long targetUserId, Principal principal) {
        if (principal == null) return;
        // 🚀 Мгновенно уходим в фоновый виртуальный поток, полностью разгружая брокер WebSocket
        applicationTaskExecutor.execute(() -> {
            try {
                String destinationId = principal.getName();
                String[] parts = destinationId.split(":");
                String userId = parts[0];
                String username = (parts.length > 1) ? parts[1] : "Player_" + userId;
                // 1. Безопасная проверка роли через единый стандарт (без префиксов-паразитов)
                boolean isAdmin = usersService.findUserByUserName(username).getRoles().stream()
                        .anyMatch(role -> "ADMIN".equals(role.getName()) || "ROLE_ADMIN".equals(role.getName()));
                if (!isAdmin) {
                    this.template.convertAndSendToUser(destinationId, "/queue/alert", "You are not admin!");
                    return;
                }
                // 2. Проверка "не удаляй себя"
                if (userId.equals(String.valueOf(targetUserId))) {
                    this.template.convertAndSendToUser(destinationId, "/queue/alert", "You cannot delete yourself!");
                    return;
                }
                log.info("🎯 Администратор {} инициировал удаление пользователя ID: {}", username, targetUserId);
                // 3. Получаем имя удаляемого пользователя через Feign (Блокирующий I/O в Loom)
                Users targetUser = usersService.findUserById(targetUserId);
                if (targetUser == null) {
                    this.template.convertAndSendToUser(destinationId, "/queue/alert", "Target user not found!");
                    return;
                }
                String targetUsername = targetUser.getUsername();
                // 4. Каскадная очистка игровых данных (gRPC / Feign вызовы эффективно паркуют поток Loom)
                mongoService.cleanSavedGameMongodb(targetUsername);
                mongoService.cleanImageMongodb(targetUsername, "");
                mongoService.cleanImageMongodb(targetUsername, "deskTopSnapShot");
                mongoService.cleanImageMongodb(targetUsername, "deskTopSnapShotBest");
                gameService.deleteGameData(targetUsername);
                // 5. Удаление самого пользователя в микросервисе USERS
                usersService.deleteUser(targetUserId);
                log.info("✅ Пользователь {} [ID: {}] успешно удален из всех подсистем", targetUsername, targetUserId);
                // 6. Вызываем наш пакетный метод для мгновенного обновления панели у всех админов
                admin(principal);
            } catch (Exception e) {
                log.error("💥 Крах операции удаления пользователя в виртуальном потоке: {}", e.getMessage(), e);
                try {
                    this.template.convertAndSendToUser(principal.getName(), "/queue/alert", "Error during deletion!");
                } catch (Exception ignored) {
                }
            }
        });
    }

    // Центральный диспетчер игрового процесса:
    // - по команде "start" запрашивает глобальный рекорд по gRPC и запускает периодический таймер
    //   автопадения фигур (ScheduledFuture на базе TaskScheduler) с привязкой к userId;
    // - по кодам "1".."4" выполняет поворот, сдвиг влево/вправо или мгновенный сброс (Hard Drop)
    //   и сразу отправляет обновленный кадр стакана игроку; неизвестные команды отсекаются в default.
    @MessageMapping("/{moveId}")
    public void gamePlayDown(@DestinationVariable String moveId, Principal principal) {
        if (principal == null) return;
        String destinationId = principal.getName();
        String userId = destinationId.split(":")[0];
        // Проверяем наличие активного таска (таймера) — это маркер запущенной игры
        boolean hasActiveGame = playGameService.hasUserTask(userId);
        // Защита: если игры нет и это не старт — игнорируем пакет
        if (!hasActiveGame && !moveId.equals("start")) {
            return;
        }
        switch (moveId) {
            case "start" -> {
                // 🔥 Защита от повторного старта и утечки таймеров
                if (hasActiveGame) {
                    log.warn("⚠️ Игрок {} попытался запустить игру повторно. Запрос отклонен.", userId);
                    return;
                }
                // Быстрая проверка первичной инициализации стейта
                var state = playGameService.getState(userId);
                if (state == null) {
                    log.warn("⚠️ Попытка старта игры без инициализированного стейта для ID: {}", userId);
                    return;
                }
                String playerName = state.getGame().getPlayerName();
                // 1. Асинхронный gRPC запрос исторических рекордов через бин из VirtualThreadsConfig (потоки loom-*)
                applicationTaskExecutor.execute(() -> {
                    try {
                        String rawData = gameService.getGameData(playerName);
                        if (rawData != null && !rawData.isEmpty() && !rawData.equals("{}")) {
                            JSONObject jsonGameData = new JSONObject(rawData);
                            displayService.sendDaoGameToBeDisplayed(
                                    new GameDataDTO(
                                            jsonGameData.optString("bestplayer", "None"),
                                            jsonGameData.optInt("bestscore", 0)
                                    ),
                                    template,
                                    destinationId
                            );
                        }
                    } catch (Exception e) {
                        log.error("❌ Error fetching game data for {}: {}", playerName, e.getMessage());
                    }
                });
                // 2. Безопасный запуск таймера автопадения фигур (Project Loom / TaskScheduler)
                ScheduledFuture<?> task = taskScheduler.scheduleAtFixedRate(
                        () -> {
                            try {
                                playGameService.createStateAfterMoveDown(playGameService.getState(userId), gameService, userId);
                                displayService.sendStateToBeDisplayed(playGameService, gameService, template, destinationId);
                            } catch (Exception e) {
                                log.error("💥 Ошибка внутри фонового тика игрового таймера для пользователя {}: {}", userId, e.getMessage());
                            }
                        },
                        Duration.ofMillis(1000)
                );
                playGameService.setUserTask(userId, task);
                log.info("🎮 Игровой цикл и автоматический планировщик падения успешно запущены для пользователя {}", playerName);
            }
            case "1" -> {
                playGameService.rotateState(userId); // Повернули
                playGameService.createStateAfterMoveDown(playGameService.getState(userId), gameService, userId); // Сразу толкнули вниз
            }
            case "2" -> {
                playGameService.moveLeftState(userId); // Сдвинули влево
                playGameService.createStateAfterMoveDown(playGameService.getState(userId), gameService, userId); // Сразу толкнули вниз
            }
            case "3" -> {
                playGameService.moveRightState(userId); // Сдвинули вправо
                playGameService.createStateAfterMoveDown(playGameService.getState(userId), gameService, userId); // Сразу толкнули вниз
            }
            case "4" -> playGameService.dropDownState(userId); // Мгновенный сброс (Hard Drop) сам по себе хардкорен
            default -> {
                return;
            }
        }
        // Отправляем визуальное обновление на фронтенд (кроме старта)
        if (!moveId.equals("start")) {
            displayService.sendStateToBeDisplayed(playGameService, gameService, template, destinationId);
        }
    }

    // Замораживает игру (останавливает таймер падения до чтения матрицы, исключая гонку данных)
    // и в виртуальном потоке Loom сохраняет слепок текущего стакана в MongoDB по gRPC.
    @MessageMapping("/save")
    public void gameSave(Principal principal) {
        if (principal == null) return;
        String destinationId = principal.getName();
        String userId = destinationId.split(":")[0];
        // 🚀 Мгновенно уходим в виртуальный поток Loom, освобождая брокер сообщений
        applicationTaskExecutor.execute(() -> {
            try {
                // ШАГ 1: Первым делом жестко останавливаем таймер падения фигур (замораживаем игру)
                playGameService.stopUserTask(userId);
                // ШАГ 2: Только после заморозки берем стабильное, статичное состояние
                var currentState = playGameService.getState(userId);
                if (currentState != null) {
                    SavedGame savedGame = playGameService.saveGame(currentState.getGame(), currentState);
                    // ШАГ 3: Отправляем дамп в MongoDB (блокирующий gRPC-вызов безопасно паркует поток Loom)
                    mongoService.saveGame(savedGame);
                    // Уведомляем фронтенд об успешном сохранении
                    displayService.sendSavedStateToBeDisplayed(playGameService, template, destinationId);
                    log.info("💾 Игра успешно сохранена в MongoDB для пользователя ID: {}", userId);
                }
            } catch (Exception e) {
                log.error("💥 Ошибка при сохранении игры в виртуальном потоке: {}", e.getMessage(), e);
            }
        });
    }

    // Восстанавливает ранее сохраненную партию из MongoDB в виртуальном потоке Loom:
    // останавливает старый таймер, записывает восстановленный стейт в Hazelcast,
    // отрисовывает стакан и сразу запускает новый таймер автопадения фигур.
    @MessageMapping("/restart")
    public void gameRestart(Principal principal) {
        if (principal == null) return;
        String destinationId = principal.getName();
        String[] parts = destinationId.split(":");
        String userId = parts[0];
        String playerName = (parts.length > 1) ? parts[1] : "Player_" + userId;
        applicationTaskExecutor.execute(() -> {
            try {
                log.info("🔄 Инициирован рестарт сессии для игрока: {}", playerName);
                mongoService.gameRestart(playerName).ifPresentOrElse(savedGame -> {
                    // 1. Останавливаем предыдущий таймер, если игра уже шла
                    playGameService.stopUserTask(userId);
                    // 2. Восстанавливаем состояние в кэше Hazelcast
                    var recreatedState = playGameService.recreateStateFromSavedGame(savedGame, userId);
                    playGameService.setState(recreatedState, userId);

                    // 3. Отрисовываем восстановленный стакан
                    displayService.sendStateToBeDisplayed(playGameService, gameService, template, destinationId);

                    // 4. Сразу запускаем таймер автопадения фигур, чтобы игра была активной без нажатия NewGame
                    ScheduledFuture<?> task = taskScheduler.scheduleAtFixedRate(
                            () -> {
                                try {
                                    playGameService.createStateAfterMoveDown(playGameService.getState(userId), gameService, userId);
                                    displayService.sendStateToBeDisplayed(playGameService, gameService, template, destinationId);
                                } catch (Exception e) {
                                    log.error("💥 Ошибка внутри фонового тика после рестарта для {}: {}", userId, e.getMessage());
                                }
                            },
                            Duration.ofMillis(1000)
                    );
                    playGameService.setUserTask(userId, task);
                    log.info("✅ Игровой процесс успешно восстановлен и запущен из MongoDB для {}", playerName);
                }, () -> {
                    log.warn("⚠️ Сохранений в MongoDB для игрока {} не найдено", playerName);
                    this.template.convertAndSendToUser(destinationId, "/queue/alert", "No saved game found!");
                });
            } catch (Exception e) {
                log.error("💥 Ошибка при восстановлении игры из MongoDB: {}", e.getMessage(), e);
            }
        });
    }

    @MessageMapping("/snapShot")
    public void makeSnapShot(Principal principal) {
        if (principal == null) return;
        String destinationId = principal.getName();
        String userId = destinationId.split(":")[0];
        var currentState = playGameService.getState(userId);
        if (currentState == null) return;
        String playerName = currentState.getGame().getPlayerName();
        int playerScore = currentState.getGame().getPlayerScore();
// Используем общий бин applicationTaskExecutor (Loom) вместо создания нового ExecutorService на каждый вызов
        CompletableFuture.supplyAsync(() -> gameService.getGameData(playerName), applicationTaskExecutor)
// thenComposeAsync разворачивает вложенный CompletableFuture, чтобы нижний .exceptionally() ловил ошибки всей цепочки
                .thenComposeAsync(rawData -> {
                    if (rawData == null || rawData.isEmpty() || rawData.equals("{}")) {
                        return CompletableFuture.completedFuture(null);
                    }
                    JSONObject jsonGameData = new JSONObject(rawData);
                    String bestPlayer = jsonGameData.optString("bestplayer", "None");
                    int bestScore = jsonGameData.optInt("bestscore", 0);
                    int playerBestScore = jsonGameData.optInt("playerbestscore", 0);
                    displayService.sendFinalStateToBeDisplayed(playGameService, template, destinationId);
                    // Рендерим кадр один раз в выделенном OS-потоке Playwright и получаем JPEG как byte[] в RAM (без записи на диск)
                    return gameArtefactService
                            .makeDesktopSnapshot("deskTopSnapShot", playGameService, currentState, bestPlayer, bestScore)
                            .thenAcceptAsync(bytes -> {
                                if (bytes.length == 0) return;
                                mongoService.cleanImageMongodb(playerName, "deskTopSnapShot");
                                mongoService.loadSnapShotIntoMongodb(playerName, "deskTopSnapShot", bytes);
                                log.info("📸 Обычный скриншот deskTopSnapShot для {} успешно сохранен в Mongo", playerName);
                                // Обновляем лучший снимок только при счете > 0 и >= личного рекорда, переиспользуя те же bytes
                                if (playerScore > 0 && playerScore >= playerBestScore) {
                                    mongoService.cleanImageMongodb(playerName, "deskTopSnapShotBest");
                                    mongoService.loadSnapShotIntoMongodb(playerName, "deskTopSnapShotBest", bytes);
                                    log.info("🏆 Рекордный скриншот deskTopSnapShotBest для {} успешно обновлен в Mongo (счет: {})", playerName, playerScore);
                                }
                            }, applicationTaskExecutor);
                }, applicationTaskExecutor)
                .exceptionally(e -> {
                    log.error("💥 Критический сбой в асинхронной цепочке скриншотов для {}: {}", playerName, e.getMessage(), e);
                    return null;
                });
    }

    // При завершении игры (Game Over) в виртуальном потоке Loom отправляет финальный счет
    // текущего игрока по gRPC в PG-microservice для сохранения в таблице результатов PostgreSQL.
    @MessageMapping("/record")
    public void makeRecord(Principal principal) {
        if (principal == null) return;
        String destinationId = principal.getName();
        String userId = destinationId.split(":")[0];
        // 🚀 Мгновенно уходим в виртуальный поток Loom, освобождая брокер сокетов
        applicationTaskExecutor.execute(() -> {
            try {
                // 1. Безопасно извлекаем текущее состояние из Hazelcast
                var currentState = playGameService.getState(userId);

                // Защита от NullPointerException, если игра уже завершена или стейт удален
                if (currentState == null || currentState.getGame() == null) {
                    log.warn("⚠️ Попытка фиксации рекорда для ID: {}, но активных игровых данных не найдено", userId);
                    return;
                }
                log.info("🏆 Инициирована отправка финального счета в БД для игрока ID: {}", userId);
                // 2. gRPC-вызов к PG-microservice (блокирующий сетевой I/O безопасно паркует поток Loom)
                gameService.doRecord(currentState.getGame());
                // Безопасное логирование через плейсхолдеры
                log.info("✅ Рекорд успешно зафиксирован в PostgreSQL для пользователя ID: {}", userId);
            } catch (Exception e) {
                log.error("💥 Критическая ошибка при сохранении рекорда в gRPC-потоке: {}", e.getMessage(), e);
            }
        });
    }
}
