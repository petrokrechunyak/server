package com.alphabetas.bot.service;

import com.alphabetas.bot.model.CallerChat;
import com.alphabetas.bot.model.CallerUser;
import com.alphabetas.bot.utils.ServiceUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.telegram.telegrambots.meta.api.objects.ApiResponse;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class ScheduleServiceTest {

    private final MessageService messageService = mock(MessageService.class);
    private final UserService userService = mock(UserService.class);
    private final ChatService chatService = mock(ChatService.class);
    private final CallerChat chat = new CallerChat(-5L, "Група");
    private final CallerUser user = new CallerUser(1L, "Аня", null, chat);
    private UserService previousUserService;
    private ChatService previousChatService;

    @BeforeEach
    void setUp() {
        previousUserService = ServiceUtils.userService;
        previousChatService = ServiceUtils.chatService;
        ServiceUtils.userService = userService;
        ServiceUtils.chatService = chatService;
        ReflectionTestUtils.setField(ScheduleService.class, "messageService", messageService);
        chat.getCallerUsers().add(user);
    }

    @AfterEach
    void tearDown() {
        ServiceUtils.userService = previousUserService;
        ServiceUtils.chatService = previousChatService;
    }

    @Test
    void keepsUsersWhenTelegramFails() throws Exception {
        for (String answer : new String[]{
                "{\"ok\":false,\"error_code\":429,\"description\":\"Too Many Requests: retry after 5\",\"parameters\":{\"retry_after\":5}}",
                "{\"ok\":false,\"error_code\":502,\"description\":\"Bad Gateway\"}"}) {
            telegramAnswers(answer);
            ScheduleService.checkForDelete(chat);
        }
        doThrow(new RuntimeException((String) null)).when(messageService).getChatMember(anyLong(), anyLong());
        ScheduleService.checkForDelete(chat);

        verifyNoInteractions(userService, chatService);
    }

    @Test
    void deletesUserUnknownToTelegram() throws Exception {
        telegramAnswers("{\"ok\":false,\"error_code\":400,\"description\":\"Bad Request: user not found\"}");

        ScheduleService.checkForDelete(chat);

        verify(userService).delete(user);
    }

    @Test
    void movesUpgradedGroupInsteadOfDeletingIt() throws Exception {
        telegramAnswers("{\"ok\":false,\"error_code\":400,\"description\":\"Bad Request: group chat was upgraded to a supergroup chat\","
                + "\"parameters\":{\"migrate_to_chat_id\":-1005}}");

        ScheduleService.checkForDelete(chat);

        verify(chatService).migrate(-5L, -1005L);
        verify(chatService, never()).delete(any());
    }

    private void telegramAnswers(String json) throws Exception {
        ApiResponse<?> response = new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, ApiResponse.class);
        // MessageServiceImpl wraps library's exceptions the same way
        doThrow(new RuntimeException(new TelegramApiRequestException("Error executing query", response)))
                .when(messageService).getChatMember(anyLong(), anyLong());
    }
}
