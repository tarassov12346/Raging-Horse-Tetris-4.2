package com.app.game.tetris.model;

import lombok.*;

import java.io.Serializable;
// Архитектурное примечание (Java 21):
// Этот класс полностью иммутабелен и технически может быть оформлен как Java record
// (record так же поддерживает implements Serializable и serialVersionUID для Hazelcast).
// Он оставлен обычным классом с @Getter и final-полями, чтобы сохранить привычные геттеры (get...)
// и единый стиль с мутабельными моделями пакета (Game, Users, Roles).

// Модель матрицы фигуры тетрамино, вложенная в Stage (хранится в Hazelcast IMap и переиспользуется в TETRAMINO_POOL):
// - implements Serializable и явный serialVersionUID = 1L обязательны для репликации по сети между узлами
//   кластера Hazelcast и защиты от InvalidClassException при десериализации;
// - поле shape объявлено private final без сеттеров: эталонные матрицы из статического пула TETRAMINO_POOL
//   безопасно делятся между всеми игроками и потоками, а при повороте создается новый экземпляр Tetramino.
@Getter
@ToString
@EqualsAndHashCode
@AllArgsConstructor
public class Tetramino implements Serializable {
    private static final long serialVersionUID = 1L;
    private final char[][] shape;
}
