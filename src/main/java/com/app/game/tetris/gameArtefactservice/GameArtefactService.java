package com.app.game.tetris.gameArtefactservice;

import com.app.game.tetris.model.State;
import com.app.game.tetris.tetriservice.PlayGameService;

import java.util.concurrent.CompletableFuture;

public interface GameArtefactService {
    CompletableFuture<byte[]> makeDesktopSnapshot(String fileNameDetail,
                                                  PlayGameService playGameService,
                                                  State state,
                                                  String bestPlayerName,
                                                  int bestPlayerScore);
}

