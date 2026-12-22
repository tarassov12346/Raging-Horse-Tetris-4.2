package com.app.game.tetris.model;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.ToString;
// Архитектурное примечание (Java 21):
// Этот класс полностью иммутабелен и технически может быть оформлен как Java record
// (record так же поддерживает implements Serializable и serialVersionUID для Hazelcast).
// Он оставлен обычным классом с @Getter и final-полями, чтобы сохранить привычные геттеры (get...)
// и единый стиль с мутабельными моделями пакета (Game, Users, Roles).

// Иммутабельный снимок партии для сохранения и восстановления прогресса через gRPC в MongoDB:
// - не хранится в Hazelcast IMap (не требует Serializable, конвертируется в Protobuf SaveGameRequest);
// - вместо @Data используем @Getter и final-поля без сеттеров, чтобы снимок не мог измениться
//   при передаче в фоновый виртуальный поток Loom.
@Getter
@ToString
@AllArgsConstructor
public class SavedGame {
    private final String playerName;
    private final int playerScore;
    private final char[][] cells;
}