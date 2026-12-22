package com.app.game.tetris.model;

//admin password:sam; user password:mas; Dunny dun; Oswaldo osw; Tommy tom; Bonny bon; Ira ira; Wolfy wol;

import lombok.*;

import java.util.Set;
// Доменная модель профиля пользователя в игровом движке (маппится из gRPC-ответа users-service для админ-панели):
// - не является JPA-сущностью и не хранится в Hazelcast IMap (не требует Serializable);
// - вместо @Data используем явные аннотации: поля паролей исключены из toString() от утечки в логи,
//   а в equals/hashCode включены только id и username — это исключает лишний обход коллекции Set<Roles>
//   и изменение hashCode при обновлении ролей.
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@ToString(exclude = {"password", "passwordConfirm"})
@EqualsAndHashCode(onlyExplicitlyIncluded = true)
public class Users {

    @EqualsAndHashCode.Include
    private Long id;

    @EqualsAndHashCode.Include
    private String username;

    private String password;
    private String passwordConfirm;
    private Set<Roles> roles;
}
