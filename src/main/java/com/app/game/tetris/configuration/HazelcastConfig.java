package com.app.game.tetris.configuration;

import com.hazelcast.config.Config;
import com.hazelcast.config.YamlConfigBuilder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.InputStream;

@Slf4j
@Configuration
public class HazelcastConfig {

    @Bean
    public Config tetrisHazelcastConfig() {
        // 🔥 РЕШЕНИЕ: Достаем файл hazelcast.yaml ПРЯМО из папки ресурсов (Classpath)
        try (InputStream inputStream = getClass().getClassLoader().getResourceAsStream("hazelcast.yaml")) {
            if (inputStream == null) {
                throw new IllegalArgumentException("Файл конфигурации hazelcast.yaml не найден в папке resources!");
            }
            Config config = new YamlConfigBuilder(inputStream).build();
            config.setInstanceName("hazelcast-instance");
            log.info("✅ Конфигурация Hazelcast успешно загружена из hazelcast.yaml (кластер: {})", config.getClusterName());
            return config;
        } catch (Exception e) {
            log.error("⚠️ Не удалось загрузить hazelcast.yaml! Переключение на резервную конфигурацию без Near Cache.", e);
            Config defaultConfig = new Config();
            defaultConfig.setInstanceName("hazelcast-instance");
            defaultConfig.setClusterName("raging-horse-tetris-cluster-fallback");
            return defaultConfig;
        }
    }
}


