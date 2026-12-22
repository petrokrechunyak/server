package com.alphabetas.bot.sticker;

import com.alphabetas.bot.service.MessageService;
import com.alphabetas.bot.service.impl.MessageServiceImpl;
import com.alphabetas.bot.utils.CommandUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.stickers.Sticker;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Replies to a trigger sticker in a group by tagging a fixed list of users.
 * When the bot's owner sends a sticker in a private chat, answers with its
 * file_unique_id, which is what goes into STICKER_IDS.
 */
@Slf4j
@Component
public class StickerTagger {

    private final Set<String> stickerIds;
    private final List<Long> tagUserIds;
    private final MessageService messageService;

    @Autowired
    public StickerTagger(@Value("${STICKER_IDS:}") Set<String> stickerIds,
                         @Value("${TAG_USER_IDS:747004284,731921794,832582112,879631082,899588502,761848271}") List<Long> tagUserIds) {
        this(stickerIds, tagUserIds, new MessageServiceImpl());
    }

    StickerTagger(Set<String> stickerIds, List<Long> tagUserIds, MessageService messageService) {
        this.stickerIds = stickerIds;
        this.tagUserIds = tagUserIds;
        this.messageService = messageService;
        log.info("Trigger stickers: {}, users to tag: {}", stickerIds, tagUserIds);
    }

    public void handle(Message message) {
        boolean trigger = stickerIds.contains(message.getSticker().getFileUniqueId());

        if (message.isUserMessage()) {
            if (message.getFrom().getId() == MessageService.MY_ID) {
                reply(message, describe(message.getSticker(), trigger));
            }
        } else if (trigger) {
            tagUsers(message);
        }
    }

    private String describe(Sticker sticker, boolean trigger) {
        return "file_unique_id: <code>" + sticker.getFileUniqueId() + "</code>\n"
                + (trigger ? "✅ Цей стікер уже є в STICKER_IDS." : "Щоб я реагував на нього, додайте id в STICKER_IDS.");
    }

    private void tagUsers(Message message) {
        List<String> links = new ArrayList<>();
        for (Long userId : tagUserIds) {
            User user = findInChat(message.getChatId(), userId);
            if (user != null) {
                links.add(CommandUtils.makeLink(userId, user.getFirstName()));
            }
        }
        if (links.isEmpty()) {
            log.info("Trigger sticker in chat {}, but none of the users to tag is there", message.getChatId());
            return;
        }
        reply(message, String.join(", ", links));
    }

    /** The user if they're in the chat now, otherwise null. */
    private User findInChat(Long chatId, Long userId) {
        try {
            ChatMember member = messageService.getChatMember(chatId, userId);
            boolean gone = "left".equals(member.getStatus()) || "kicked".equals(member.getStatus());
            return gone ? null : member.getUser();
        } catch (RuntimeException e) {
            log.warn("Can't get member {} of chat {}: {}", userId, chatId, e.getMessage());
            return null;
        }
    }

    private void reply(Message message, String text) {
        SendMessage sendMessage = new SendMessage(message.getChatId().toString(), text);
        sendMessage.setReplyToMessageId(message.getMessageId());
        sendMessage.setAllowSendingWithoutReply(true);
        messageService.sendMessage(sendMessage);
    }
}
