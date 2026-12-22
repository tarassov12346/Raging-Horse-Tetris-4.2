package com.app.game.tetris.model;

import lombok.*;

import java.io.Serializable;

// Архитектурное примечание (Java 21):
// Этот класс полностью иммутабелен и технически может быть оформлен как Java record
// (record так же поддерживает implements Serializable и serialVersionUID для Hazelcast).
// Он оставлен обычным классом с @Getter и final-полями, чтобы сохранить привычные геттеры (get...)
// и единый стиль с мутабельными моделями пакета (Game, Users, Roles).

// Снимок игрового поля (стакана) на конкретном шаге, вложенный в State для хранения в Hazelcast IMap:
// - implements Serializable и явный serialVersionUID = 1L обязательны для репликации по сети между узлами
//   кластера Hazelcast и защиты от InvalidClassException при десериализации;
// - поля объявлены final без сеттеров (иммутабельный снимок): при каждом движении фигуры или схлопывании
//   линий создается новый экземпляр Stage с новой копией матрицы cells, исключая гонки при чтении кадра.
@Getter
@ToString
@EqualsAndHashCode
@AllArgsConstructor
public class Stage implements Serializable {
    private static final long serialVersionUID = 1L;
    private final char[][] cells;
    private final Tetramino tetramino;
    private final int tetraminoX;
    private final int tetraminoY;
    private final int collapsedLayersCount;
}