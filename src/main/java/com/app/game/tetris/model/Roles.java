package com.app.game.tetris.model;


import lombok.*;

// Модель роли пользователя в игровом движке (маппится из gRPC-ответа users-service для Set<Roles> в Users):
// - не является JPA-сущностью и не хранится в Hazelcast IMap (не требует Serializable);
// - equals и hashCode явно зафиксированы по id и name для корректной работы внутри Set<Roles>.
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@ToString
@EqualsAndHashCode(onlyExplicitlyIncluded = true)
public class Roles {

    @EqualsAndHashCode.Include
    private long id;

    @EqualsAndHashCode.Include
    private String name;
}

