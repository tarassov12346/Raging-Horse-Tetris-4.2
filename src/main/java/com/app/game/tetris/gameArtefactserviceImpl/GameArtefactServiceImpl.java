package com.app.game.tetris.gameArtefactserviceImpl;

import com.app.game.tetris.gameArtefactservice.GameArtefactService;
import com.app.game.tetris.model.State;
import com.app.game.tetris.tetriservice.PlayGameService;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.ScreenshotType;
import com.microsoft.playwright.options.WaitForSelectorState;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

@Slf4j
@Service
public class GameArtefactServiceImpl implements GameArtefactService {

    private final Browser browser;
    private final String baseUrl;

    // Инженерный компромисс (1 OS-поток с 1 браузером против пула потоков со своими браузерами):
    // - В Playwright один объект Browser нельзя делить между несколькими потоками одновременно,
    //   поэтому параллельный пул потребовал бы запускать отдельный процесс Firefox на каждый поток
    //   (например, 4 потока = 4 браузера = ~600 МБ RAM).
    // - Мы сознательно выбираем 1 выделенный OS-поток и 1 процесс Firefox (~150 МБ RAM):
    //   это исключает гонки потоков внутри канала взаимодействия Java-клиента Playwright с сервером Node.js,
    //   через который в JVM передаются и регистрируются браузерные объекты (BrowserContext, Page, Request )
    //   и экономит память для всего стека в GitHub Codespaces.
    // - Для самой игры это не узкое горлышко: скриншот снимается 1 раз в конце партии в фоне уже после
    //   мгновенной отправки результата игроку, а виртуальные потоки Loom не блокируются и не простаивают
    //   (очередь переваривает ~3-5 кадров/сек; при наличии свободной RAM легко масштабируется
    //   до пула из 2-4 OS-потоков с отдельным Browser в ThreadLocal на каждый поток).
    private final ExecutorService playwrightExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "playwright-render-single");
        t.setDaemon(true);
        return t;
    });

    public GameArtefactServiceImpl(Browser browser, @Value("${app.base-url}") String baseUrl) {
        this.browser = browser;
        this.baseUrl = baseUrl;
    }
    // Асинхронная точка входа: ставит задачу рендера в очередь выделенного OS-потока Playwright
    // и возвращает CompletableFuture<byte[]>, который виртуальный поток Loom ожидает без блокировки OS-потока.
    @Override
    public CompletableFuture<byte[]> makeDesktopSnapshot(String fileNameDetail,
                                                         PlayGameService playGameService,
                                                         State state,
                                                         String bestPlayerName,
                                                         int bestPlayerScore) {
        return CompletableFuture.supplyAsync(
                () -> executeSnapshotGeneration(fileNameDetail, playGameService, state, bestPlayerName, bestPlayerScore),
                playwrightExecutor
        );
    }

    private byte[] executeSnapshotGeneration(String fileNameDetail,
                                             PlayGameService playGameService,
                                             State state,
                                             String bestPlayerName,
                                             int bestPlayerScore) {
        // Изолированный BrowserContext на каждый снимок + try-with-resources гарантируют,
        // что вкладка и ее память в Firefox будут освобождены сразу после генерации кадра.
        try (BrowserContext context = browser.newContext();
             Page page = context.newPage()) {

            context.addInitScript("localStorage.setItem('jwt_token', 'fake-token')");

            char[][] cellsCharMatrix = playGameService.drawTetraminoOnCells(state);
            List<String> cellsList = Stream.of(cellsCharMatrix)
                    .map(String::new)
                    .toList();

            page.navigate(baseUrl + "/html/snapShot.html");
            page.waitForSelector("#c19v11");
             // Оптимизация IPC с браузером: вместо 200+ отдельных вызовов Playwright из Java
            // передаем всю матрицу и статистику одним JSON-объектом в единый JS-скрипт page.evaluate(...).
            String massiveJsInject = """
                (data) => {
                    let cells = data.cells;
                    let baseUrl = data.baseUrl;

                    for (let i = 0; i < 20; i++) {
                        for (let j = 0; j < 12; j++) {
                            let cellId = 'c' + i + 'v' + j;
                            let cellImg = document.getElementById(cellId);
                            if (cellImg && cells[i]) {
                                cellImg.src = baseUrl + '/img/' + cells[i][j] + '.png';
                            }
                        }
                    }
                    document.getElementById('gameStatusBox').innerHTML = data.status;
                    document.getElementById('playerBox').innerHTML = data.player;
                    document.getElementById('playerScoreBox').innerHTML = data.score;
                    document.getElementById('bestPlayerBox').innerHTML = data.bestPlayer;
                    document.getElementById('bestPlayerScoreBox').innerHTML = data.bestScore;
                    document.getElementById('tetrisSpeedBox').innerHTML = data.speed;
                }
            """;

            Map<String, Object> data = Map.of(
                    "cells", cellsList,
                    "baseUrl", baseUrl,
                    "status", "Game OVER!!!",
                    "player", state.getGame().getPlayerName(),
                    "score", String.valueOf(state.getGame().getPlayerScore()),
                    "bestPlayer", bestPlayerName,
                    "bestScore", String.valueOf(bestPlayerScore),
                    "speed", "Tetris at speed " + (state.getGame().getPlayerScore() / 10)
            );

            page.evaluate(massiveJsInject, data);

            page.waitForSelector("#gameStatusBox", new Page.WaitForSelectorOptions().setState(WaitForSelectorState.VISIBLE));

            // Снимаем скриншот напрямую в массив байтов в RAM без записи временного файла на диск
            byte[] screenshotBytes = page.screenshot(new Page.ScreenshotOptions()
                    .setType(ScreenshotType.JPEG)
                    .setQuality(85));

            log.info("📸 [Playwright] Скриншот сгенерирован в память ({} байт): {}", screenshotBytes.length, fileNameDetail);
            return screenshotBytes;

        } catch (Exception e) {
            log.error("💥 Сбой генерации скриншота для файла {}: ", fileNameDetail, e);
            return new byte[0];
        }
    }
    // Graceful Shutdown: корректно останавливает пул рендеринга при остановке Spring-контекста,
    // давая текущему скриншоту до 5 секунд на завершение.
    // эта анотация помечает метод внутри Spring-бина для автоматического вызова перед тем, как контейнер уничтожит этот бин при остановке приложения.
    @PreDestroy
    public void shutdown() {
        log.info("🛑 Завершение работы пула рендеринга Playwright...");
        playwrightExecutor.shutdown();
        try {
            if (!playwrightExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                playwrightExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            playwrightExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
