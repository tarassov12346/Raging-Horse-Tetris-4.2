package com.app.game.tetris.users_serviceImpl;

import com.app.game.tetris.model.Roles;
import com.app.game.tetris.model.Users;
import com.app.game.tetris.users_service.UsersService;
import com.app.grpc.*;
import io.grpc.StatusRuntimeException;
import lombok.extern.slf4j.Slf4j;
import net.devh.boot.grpc.client.inject.GrpcClient;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@Slf4j
public class UsersServiceImpl implements UsersService {
    // Синхронный gRPC-клиент (сгенерирован из .proto), внедряемый starter-библиотекой net.devh
    // по имени канала "users-service" (адрес и дедлайн 5s заданы в application.properties).
    // Блокирующее ожидание ответа безопасно паркует виртуальный поток Loom, не занимая OS-поток.
    @GrpcClient("users-service")
    private UserServiceGrpc.UserServiceBlockingStub userStub;

    // Удаляет учетную запись пользователя по ID в users-service через gRPC
    @Override
    public void deleteUser(Long userId) {
        try {
            userStub.deleteUser(IdRequest.newBuilder().setId(userId).build());
            log.info("🗑 Пользователь с ID {} успешно удален через gRPC", userId);
        } catch (StatusRuntimeException e) {
            log.error("❌ Ошибка gRPC при удалении пользователя {}: {}", userId, e.getStatus());
        }
    }

    // Ищет профиль пользователя по ID через gRPC; при отсутствии записи или сбое возвращает null
    @Override
    public Users findUserById(Long userId) {
        try {
            UserResponse response = userStub.findById(IdRequest.newBuilder().setId(userId).build());
            return response.getExists() ? mapToAppModel(response.getUser()) : null;
        } catch (StatusRuntimeException e) {
            log.error("❌ Ошибка gRPC при поиске по ID {}: {}", userId, e.getStatus());
            return null;
        }
    }

    // Ищет профиль пользователя по логину через gRPC; при отсутствии записи или сбое возвращает null
    @Override
    public Users findUserByUserName(String userName) {
        try {
            UserResponse response = userStub.findByUsername(SearchRequest.newBuilder().setValue(userName).build());
            return response.getExists() ? mapToAppModel(response.getUser()) : null;
        } catch (StatusRuntimeException e) {
            log.error("❌ Ошибка gRPC при поиске по имени {}: {}", userName, e.getStatus());
            return null;
        }
    }

    // Загружает список всех профилей по gRPC для таблицы пользователей в админ-панели
    @Override
    public List<Users> getAllUsers() {
        try {
            UserListResponse response = userStub.getAllUsers(UserEmpty.newBuilder().build());

            List<Users> users = response.getUsersList().stream()
                    .map(this::mapToAppModel)
                    .toList();

            log.info("🎯 Из gRPC-канала users-service успешно извлечено {} профилей", users.size());
            return users;
        } catch (StatusRuntimeException e) {
            log.error("❌ Ошибка gRPC при получении списка пользователей: {}", e.getStatus());
            return List.of();
        }
    }

    // Преобразует Protobuf-сообщение UserMsg в доменную модель Users
    private Users mapToAppModel(UserMsg msg) {
        Users user = new Users();
        user.setId(msg.getId());
        user.setUsername(msg.getUsername());

        // Минимизация данных (OWASP): обнуляем поля паролей, так как игровому движку они не нужны
        user.setPassword(null);
        user.setPasswordConfirm(null);

        // Маппинг ролей для проверки прав и отображения в админ-панели
        Set<Roles> roles = msg.getRolesList().stream()
                .map(r -> new Roles(r.getId(), r.getName()))
                .collect(Collectors.toSet());
        user.setRoles(roles);

        return user;
    }

    // Проверяет через gRPC, заполнена ли таблица ролей в БД users-service
    @Override
    public boolean isRolesEmpty() {
        try {
            ActionResponse response = userStub.isRolesEmpty(UserEmpty.newBuilder().build());
            return response.getSuccess();
        } catch (StatusRuntimeException e) {
            log.error("❌ Ошибка gRPC при проверке пустоты ролей: {}", e.getStatus());
            return false;
        }
    }

    // Инициирует первичное заполнение таблицы ролей (ROLE_ADMIN, ROLE_USER) в users-service через gRPC
    @Override
    public void prepareRolesDB() {
        try {
            userStub.prepareRolesDB(UserEmpty.newBuilder().build());
            log.info("📡 gRPC: Сигнал на подготовку БД Ролей успешно отправлен");
        } catch (StatusRuntimeException e) {
            log.error("❌ Ошибка gRPC при подготовке БД Ролей: {}", e.getStatus());
        }
    }
}
