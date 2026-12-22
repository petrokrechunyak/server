package com.alphabetas.sticker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.bots.TelegramLongPollingBot;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.stickers.Sticker;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Replies to a trigger sticker in a group by tagging a fixed list of users.
 * In a private chat it answers any sticker with its file_unique_id, which is
 * what goes into STICKER_IDS.
 */
public class StickerBot extends TelegramLongPollingBot {
    private static final Logger log = LoggerFactory.getLogger(StickerBot.class);

    private final String username;
    private final Set<String> stickerIds;
    private final List<Long> tagUserIds;

    public StickerBot(String token, String username, Set<String> stickerIds, List<Long> tagUserIds) {
        super(token);
        this.username = username;
        this.stickerIds = stickerIds;
        this.tagUserIds = tagUserIds;
    }

    @Override
    public String getBotUsername() {
        return username;
    }

    @Override
    public void onUpdateReceived(Update update) {
        if (!update.hasMessage() || !update.getMessage().hasSticker()) {
            return;
        }
        Message message = update.getMessage();
        Sticker sticker = message.getSticker();
        boolean trigger = stickerIds.contains(sticker.getFileUniqueId());

        if (message.getChat().isUserChat()) {
            reportStickerId(message, sticker, trigger);
        } else if (trigger) {
            tagUsers(message);
        }
    }

    private void reportStickerId(Message message, Sticker sticker, boolean trigger) {
        String text = "file_unique_id: <code>" + escape(sticker.getFileUniqueId()) + "</code>"
                + (sticker.getSetName() != null ? "\nнабір: " + escape(sticker.getSetName()) : "")
                + (sticker.getEmoji() != null ? "\nемодзі: " + sticker.getEmoji() : "")
                + (trigger ? "\n\n✅ Цей стікер уже є в STICKER_IDS." : "\n\nЩоб бот реагував на нього, додайте id в STICKER_IDS.");
        send(message, text);
    }

    private void tagUsers(Message message) {
        String chatId = message.getChatId().toString();
        List<String> mentions = new ArrayList<>();
        for (Long userId : tagUserIds) {
            User user = memberOf(chatId, userId);
            if (user != null) {
                mentions.add("<a href=\"tg://user?id=" + userId + "\">" + escape(displayName(user)) + "</a>");
            }
        }
        if (mentions.isEmpty()) {
            log.warn("Trigger sticker in chat {}, but none of the users to tag is in it", chatId);
            return;
        }
        log.info("Trigger sticker in chat {} from {}: tagging {} users",
                chatId, message.getFrom() != null ? message.getFrom().getId() : null, mentions.size());
        send(message, String.join(" ", mentions));
    }

    /** The user if they're currently in the chat, otherwise null. */
    private User memberOf(String chatId, Long userId) {
        try {
            ChatMember member = execute(new GetChatMember(chatId, userId));
            String status = member.getStatus();
            if ("left".equals(status) || "kicked".equals(status)) {
                return null;
            }
            return member.getUser();
        } catch (TelegramApiException e) {
            log.warn("getChatMember {} in {} failed: {}", userId, chatId, e.getMessage());
            return null;
        }
    }

    private static String displayName(User user) {
        String name = user.getFirstName();
        if (user.getLastName() != null) {
            name += " " + user.getLastName();
        }
        return name;
    }

    private void send(Message replyTo, String html) {
        SendMessage msg = SendMessage.builder()
                .chatId(replyTo.getChatId())
                .text(html)
                .parseMode("HTML")
                .replyToMessageId(replyTo.getMessageId())
                .allowSendingWithoutReply(true)
                .build();
        try {
            execute(msg);
        } catch (TelegramApiException e) {
            log.error("Sending to {} failed: {}", replyTo.getChatId(), e.getMessage());
        }
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
