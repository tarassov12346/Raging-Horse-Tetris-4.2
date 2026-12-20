package com.app.game.tetris.displayserviceImpl;

import com.app.game.tetris.displayservice.DisplayService;
import com.app.game.tetris.dto.GameDataDTO;
import com.app.game.tetris.dto.GameStateDTO;
import com.app.game.tetris.dto.PlayerHelloDTO;
import com.app.game.tetris.gameservice.GameService;
import com.app.game.tetris.model.Game;
import com.app.game.tetris.model.State;
import com.app.game.tetris.tetriservice.PlayGameService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class DisplayServiceImpl implements DisplayService {

    // Отправляет текущий кадр игрового поля в персональную очередь /queue/stateObjects
    @Override
    public void sendStateToBeDisplayed(PlayGameService playGameService, GameService gameService,
                                       SimpMessagingTemplate template, String destinationId) {
        sendGameState(playGameService, template, destinationId, "/queue/stateObjects", false);
    }

    // Отправляет финальный кадр при Game Over в /queue/stateFinal, принудительно выставляя running = false
    @Override
    public void sendFinalStateToBeDisplayed(PlayGameService playGameService, SimpMessagingTemplate template, String destinationId) {
        sendGameState(playGameService, template, destinationId, "/queue/stateFinal", true);
    }

    // Отправляет снимок сохраненной партии в /queue/stateSaved
    @Override
    public void sendSavedStateToBeDisplayed(PlayGameService playGameService, SimpMessagingTemplate template, String destinationId) {
        sendGameState(playGameService, template, destinationId, "/queue/stateSaved", false);
    }

    // Общий read-only хелпер: читает снимок State без мутации и отправляет кадр в персональную очередь игрока
    private void sendGameState(PlayGameService playGameService, SimpMessagingTemplate template,
                               String destinationId, String queue, boolean forceStopped) {
        String userId = destinationId.split(":")[0];
        State state = playGameService.getState(userId);
        if (state == null) {
            log.warn("⚠️ [Display] Стейт для ID {} не найден при отправке в {}", userId, queue);
            return;
        }
        char[][] cells = playGameService.drawTetraminoOnCells(state);
        boolean running = !forceStopped && state.isRunning();
        GameStateDTO payload = new GameStateDTO(
                state.getGame().getPlayerName(),
                state.getGame().getPlayerScore(),
                running,
                cells
        );
        template.convertAndSendToUser(destinationId, queue, payload);
    }

    // Рассылает глобальный рекорд (GameDataDTO) подписчикам общей темы /topic/daoGameObjects
    @Override
    public void sendDaoGameToBeDisplayed(GameDataDTO gameData, SimpMessagingTemplate template, String destinationId) {
        log.debug("📡 Отправка GameDataDTO для {}. Данные: {}", destinationId, gameData);
        try {
            template.convertAndSend("/topic/daoGameObjects", gameData);
        } catch (Exception e) {
            log.error("💥 КРИТИКА: Сбой отправки WebSocket сообщения в общую тему для {}: {}", destinationId, e.getMessage());
        }
    }

    // Отправляет имя игрока в персональную очередь /queue/gameObjects по составному destinationId (userId:username)
    @Override
    public void sendGameToBeDisplayed(Game game, SimpMessagingTemplate template, String destinationId) {
        if (game == null) return;
        PlayerHelloDTO helloRecord = new PlayerHelloDTO(game.getPlayerName());
        template.convertAndSendToUser(destinationId, "/queue/gameObjects", helloRecord);
    }
}
