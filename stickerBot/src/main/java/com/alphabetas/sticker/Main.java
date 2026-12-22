package com.alphabetas.sticker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.TelegramBotsApi;
import org.telegram.telegrambots.updatesreceivers.DefaultBotSession;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public class Main {
    private static final Logger log = LoggerFactory.getLogger(Main.class);

    public static void main(String[] args) throws Exception {
        String token = required("BOT_TOKEN");
        String username = required("BOT_USERNAME");
        Set<String> stickerIds = new LinkedHashSet<>(split(System.getenv("STICKER_IDS")));
        List<Long> tagUserIds = split(required("TAG_USER_IDS")).stream()
                .map(Long::parseLong)
                .distinct()
                .collect(Collectors.toList());

        if (stickerIds.isEmpty()) {
            log.warn("STICKER_IDS is empty: the bot only reports sticker ids in private chats");
        }
        log.info("Trigger stickers: {}, users to tag: {}", stickerIds, tagUserIds);

        TelegramBotsApi api = new TelegramBotsApi(DefaultBotSession.class);
        api.registerBot(new StickerBot(token, username, stickerIds, tagUserIds));
        log.info("Bot @{} started", username);
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Environment variable " + name + " is not set");
        }
        return value.trim();
    }

    private static List<String> split(String value) {
        if (value == null) {
            return List.of();
        }
        return Arrays.stream(value.split("[,\\s]+"))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toList());
    }
}
