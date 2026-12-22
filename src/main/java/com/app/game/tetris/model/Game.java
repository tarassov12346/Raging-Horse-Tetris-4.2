package com.app.game.tetris.model;

import lombok.*;
import java.io.Serializable;
// Доменная модель текущей партии (входит в состав State и сохраняется в распределенную карту Hazelcast IMap):
// - implements Serializable и явный serialVersionUID = 1L обязательны, так как Hazelcast по умолчанию сериализует
//   значения в байты для бинарного хранения, репликации между нодами кластера и защиты от InvalidClassException при рестарте;
// - поля playerName и playerScore неизменяемы после создания — при наборе очков создается новый экземпляр Game,
//   что исключает гонки при чтении кадра из параллельных потоков и гарантирует перезапись обновленного стейта в IMap.
@Getter
@ToString
@RequiredArgsConstructor
@EqualsAndHashCode(onlyExplicitlyIncluded = true)
public class Game implements Serializable {
    private static final long serialVersionUID = 1L;

    @Setter
    private Long id;

    @EqualsAndHashCode.Include
    @NonNull
    private final String playerName;

    private final int playerScore;
}