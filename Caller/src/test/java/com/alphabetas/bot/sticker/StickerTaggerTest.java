package com.alphabetas.bot.sticker;

import com.alphabetas.bot.service.MessageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberLeft;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMemberMember;
import org.telegram.telegrambots.meta.api.objects.stickers.Sticker;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class StickerTaggerTest {

    private static final Long GROUP = -100L;

    private MessageService messageService;
    private StickerTagger tagger;

    @BeforeEach
    void setUp() {
        messageService = mock(MessageService.class);
        tagger = new StickerTagger(Set.of("trigger"), List.of(1L, 2L, 3L, 4L), messageService);
    }

    @Test
    void tagsOnlyUsersWhoAreInTheGroup() {
        when(messageService.getChatMember(GROUP, 1L)).thenReturn(new ChatMemberMember(new User(1L, "Аня", false)));
        when(messageService.getChatMember(GROUP, 2L)).thenReturn(new ChatMemberLeft(new User(2L, "Left", false)));
        when(messageService.getChatMember(GROUP, 3L)).thenThrow(new RuntimeException("user not found"));
        when(messageService.getChatMember(GROUP, 4L)).thenReturn(new ChatMemberMember(new User(4L, "<Б>", false)));

        tagger.handle(message(GROUP, "supergroup", 9L, "trigger"));

        SendMessage sent = sent();
        assertEquals("<a href='tg://user?id=1'>Аня</a>, <a href='tg://user?id=4'>Б</a>", sent.getText());
        assertEquals("-100", sent.getChatId());
        assertEquals(7, sent.getReplyToMessageId());
    }

    @Test
    void ignoresOtherStickers() {
        tagger.handle(message(GROUP, "supergroup", 9L, "other"));

        verifyNoInteractions(messageService);
    }

    @Test
    void reportsStickerIdOnlyToTheOwner() {
        tagger.handle(message(9L, "private", 9L, "other"));
        verifyNoInteractions(messageService);

        tagger.handle(message(MessageService.MY_ID, "private", MessageService.MY_ID, "other"));
        assertTrue(sent().getText().contains("<code>other</code>"));
    }

    @Test
    void readsSettingsFromEnvironment() {
        assertEquals(Set.of(), ReflectionTestUtils.getField(bean(Map.of()), "stickerIds"));
        assertEquals(6, ((List<?>) ReflectionTestUtils.getField(bean(Map.of()), "tagUserIds")).size());

        StickerTagger configured = bean(Map.of("STICKER_IDS", "a, b", "TAG_USER_IDS", "5,6"));
        assertEquals(Set.of("a", "b"), ReflectionTestUtils.getField(configured, "stickerIds"));
        assertEquals(List.of(5L, 6L), ReflectionTestUtils.getField(configured, "tagUserIds"));
    }

    private static StickerTagger bean(Map<String, Object> env) {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", env));
            // SpringApplication sets the same conversion service when the bot starts
            context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance());
            context.register(StickerTagger.class);
            context.refresh();
            return context.getBean(StickerTagger.class);
        }
    }

    private SendMessage sent() {
        ArgumentCaptor<SendMessage> captor = ArgumentCaptor.forClass(SendMessage.class);
        verify(messageService).sendMessage(captor.capture());
        return captor.getValue();
    }

    private static Message message(Long chatId, String chatType, Long fromId, String stickerId) {
        Sticker sticker = new Sticker();
        sticker.setFileUniqueId(stickerId);
        Message message = new Message();
        message.setMessageId(7);
        message.setChat(new Chat(chatId, chatType));
        message.setFrom(new User(fromId, "Sender", false));
        message.setSticker(sticker);
        return message;
    }
}
