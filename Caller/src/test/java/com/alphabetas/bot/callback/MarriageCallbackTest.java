package com.alphabetas.bot.callback;

import com.alphabetas.bot.marriage.model.MarriageModel;
import com.alphabetas.bot.marriage.service.MarriageService;
import com.alphabetas.bot.model.CallerChat;
import com.alphabetas.bot.model.CallerUser;
import com.alphabetas.bot.service.ChatService;
import com.alphabetas.bot.service.MessageService;
import com.alphabetas.bot.service.UserService;
import com.alphabetas.bot.utils.ServiceUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MarriageCallbackTest {

    private final MarriageService marriageService = mock(MarriageService.class);
    private final CallerChat chat = new CallerChat(-5L, "Група");
    private final MarriageCallback callback = new MarriageCallback();
    private final Update update = new Update();
    private MarriageService previous;

    @BeforeEach
    void setUp() {
        previous = ServiceUtils.marriageService;
        ServiceUtils.marriageService = marriageService;
        UserService userService = mock(UserService.class);
        ChatService chatService = mock(ChatService.class);
        when(chatService.getById(any(), any())).thenReturn(chat);
        when(userService.getByUserIdAndCallerChat(1L, chat)).thenReturn(new CallerUser(1L, "Аня", null, chat));
        when(userService.getByUserIdAndCallerChat(2L, chat)).thenReturn(new CallerUser(2L, "Петро", null, chat));
        callback.setUserService(userService);
        callback.setChatService(chatService);
        callback.setMessageService(mock(MessageService.class));

        Message message = new Message();
        message.setMessageId(7);
        message.setChat(new Chat(-5L, "group"));
        CallbackQuery query = new CallbackQuery();
        query.setFrom(new User(2L, "Петро", false));
        query.setMessage(message);
        query.setData("MARRIAGE.2.true.1.6"); // 1 proposed to 2, and 2 accepts
        update.setCallbackQuery(query);
        callback.updateCommand(update);
    }

    @AfterEach
    void tearDown() {
        ServiceUtils.marriageService = previous;
    }

    @Test
    void acceptedProposalCreatesMarriage() {
        callback.execute(update);

        verify(marriageService).save(any());
    }

    @Test
    void marriedUserCantAcceptAnotherProposal() {
        when(marriageService.findByUserIdAndChat(2L, chat)).thenReturn(new MarriageModel(3L, 2L, chat));

        callback.execute(update);

        verify(marriageService, never()).save(any());
    }
}
