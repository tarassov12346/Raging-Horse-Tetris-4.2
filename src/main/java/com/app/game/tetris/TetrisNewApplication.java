package com.app.game.tetris;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;

// Точка входа микросервиса игрового движка:
// - exclude = DataSourceAutoConfiguration: отключаем JDBC/HikariCP, так как движок не работает с SQL напрямую
//   (вся персистентность вынесена в PG-, Users- и Mongo-микросервисы за gRPC и OpenFeign);
// - @EnableDiscoveryClient: регистрация в реестре Eureka и резолвинг адресов соседних сервисов по имени;
// - @EnableFeignClients: сканирование декларативных HTTP-клиентов (GameClient, MongoFeignClient).
@Slf4j
@SpringBootApplication(exclude = {DataSourceAutoConfiguration.class})
@EnableDiscoveryClient
@EnableFeignClients
public class TetrisNewApplication {

	public static void main(String[] args) {
		SpringApplication.run(TetrisNewApplication.class, args);
		log.info("🚀🚀🚀 [TETRIS-SERVER v6.0] КОНТЕЙНЕР УСПЕШНО ОБНОВЛЕН! Игровой движок реального времени запущен.");
	}
}
