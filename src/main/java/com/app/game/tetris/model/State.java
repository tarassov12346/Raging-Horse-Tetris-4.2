package com.app.game.tetris.model;

import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;

import java.io.Serializable;

// Архитектурное примечание (Java 21):
// Этот класс полностью иммутабелен и технически может быть оформлен как Java record
// (record так же поддерживает implements Serializable и serialVersionUID для Hazelcast).
// Он оставлен обычным классом с @Getter и final-полями, чтобы сохранить привычные геттеры (get...)
// и единый стиль с мутабельными моделями пакета (Game, Users, Roles).

// Главный объект состояния сессии игрока, хранящийся в распределенной карте Hazelcast IMap ("user-states"):
// - implements Serializable и явный serialVersionUID = 1L обязательны для репликации по сети между узлами
//   кластера Hazelcast и защиты от InvalidClassException при десериализации;
// - сделан неизменяемым (final-поля без сеттеров): при каждом ходе или тике создается новый снимок,
//   поэтому параллельные читатели (DisplayServiceImpl, Playwright) никогда не видят наполовину обновленный стейт.
@Getter
@ToString
@EqualsAndHashCode
@AllArgsConstructor
public class State implements Serializable {
    private static final long serialVersionUID = 1L;
    private final Stage stage;
    private final boolean isRunning;
    private final Game game;
}

