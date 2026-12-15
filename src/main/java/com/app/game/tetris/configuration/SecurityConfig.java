package com.app.game.tetris.configuration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;


@Configuration
@EnableWebSecurity
public class SecurityConfig {
    // - Модель безопасности на периметре (Gateway Offloading):
    // - Проверка JWT и прав доступа полностью вынесена на уровень API Gateway (единая точка входа).
    // - Движок находится во внутренней сети за шлюзом и доверяет проброшенным от него заголовкам,
    //   поэтому разрешает все входящие HTTP/WebSocket-запросы (permitAll) и отключает CSRF для STOMP.
    // - Аннотация @EnableMethodSecurity убрана, так как авторизация на уровне методов здесь не используется
    //   и лишние AOP-прокси не нужны.
    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll()); // Гейтвей уже всё проверил
        return http.build();
    }
}