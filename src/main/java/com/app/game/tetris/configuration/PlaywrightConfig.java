package com.app.game.tetris.configuration;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Playwright;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class PlaywrightConfig {
    // Playwright используется на бэкенде для рендеринга финального игрового поля (snapShot.html)
    // в headless-браузере и снятия JPEG-скриншотов прямо в оперативную память (byte[]) перед отправкой в MongoDB.
    // Поднимаем один общий синглтон-процесс браузера при старте, чтобы не тратить ресурсы на запуск Firefox
    // при каждом Game Over и экономить RAM в контейнере (потокобезопасность обеспечивается очередью в GameArtefactServiceImpl).
    @Bean(destroyMethod = "close") // Spring вызовет close() при завершении работы
    public Playwright playwright() {
        return Playwright.create();
    }

    @Bean(destroyMethod = "close")
    public Browser browser(Playwright playwright) {
        // Запускаем браузер один раз в headless-режиме
        return playwright.firefox().launch(new BrowserType.LaunchOptions().setHeadless(true));
    }
}
