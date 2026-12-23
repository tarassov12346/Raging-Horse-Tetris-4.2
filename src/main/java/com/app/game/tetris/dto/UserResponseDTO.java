package com.app.game.tetris.dto;

import java.io.Serializable;
// Архитектурное примечание:
// DTO уходит на фронтенд по STOMP как текстовый JSON (через Jackson) и не кладется в Hazelcast IMap,
// поэтому стандартная Java-сериализация (implements Serializable) здесь не используется и оставлена
// только на случай, если в будущем этот DTO решат класть в распределенный кэш (Hazelcast / Redis).
// Serializable нужен только там, где объект преобразуют в нечитаемый поток байтов средствами самой JVM
// (например, когда Hazelcast копирует объект по сети на другой сервер кластера или кладёт в распределённую карту IMap
public record UserResponseDTO(Long id,
                              String username,
                              String roles, // Строка ролей через ";"
                              boolean isAdmin // Можно добавить флаг для удобства фронта
)  implements Serializable{ }
