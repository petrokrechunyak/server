package com.alphabetas.bot;

import com.alphabetas.bot.callback.CallBack;
import com.alphabetas.bot.callback.DivorceCallback;
import com.alphabetas.bot.commands.Command;
import com.alphabetas.bot.commands.container.CommandContainer;
import com.alphabetas.bot.service.ChatService;
import com.alphabetas.bot.utils.ServiceUtils;
import com.alphabetas.bot.utils.SpaceUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class CallerBotTest {

    private final CallerBot bot = new CallerBot();
    private final CommandContainer container = mock(CommandContainer.class);
    private final ApplicationContext context = mock(ApplicationContext.class);
    private final ChatService chatService = mock(ChatService.class);
    private ChatService previousChatService;

    @BeforeEach
    void setUp() {
        previousChatService = ServiceUtils.chatService;
        ServiceUtils.chatService = chatService;
        ReflectionTestUtils.setField(bot, "container", container);
        ReflectionTestUtils.setField(bot, "context", context);
        ReflectionTestUtils.setField(bot, "spaceUtils", mock(SpaceUtils.class));
        ReflectionTestUtils.setField(bot, "messageService", mock(com.alphabetas.bot.service.MessageService.class));
    }

    @AfterEach
    void tearDown() {
        ServiceUtils.chatService = previousChatService;
    }

    @Test
    void pressedButtonReachesItsCallback() {
        new DivorceCallback(); // registers itself in callbackMap
        CallBack callback = mock(CallBack.class);
        doReturn(callback).when(context).getBean(DivorceCallback.class);

        CallbackQuery query = new CallbackQuery();
        query.setData("DIVORCE.false.1");
        query.setMessage(message(null));
        Update update = new Update();
        update.setCallbackQuery(query);

        bot.onUpdateReceived(update);

        verify(callback).execute(update);
    }

    @Test
    void failedUpdateDoesNotDropTheRestOfTheBatch() {
        Update first = textUpdate("перше");
        Update second = textUpdate("друге");
        Command command = mock(Command.class);
        when(container.retrieveCommand(first)).thenThrow(new RuntimeException("Telegram is down"));
        when(container.retrieveCommand(second)).thenReturn(command);

        bot.onUpdatesReceived(List.of(first, second));

        verify(command).execute(second);
    }

    @Test
    void groupTurnedIntoSupergroupIsMigrated() {
        Update update = textUpdate(null);
        update.getMessage().setMigrateToChatId(-1005L);

        bot.onUpdateReceived(update);

        verify(chatService).migrate(-5L, -1005L);
        verify(chatService, never()).save(any());
    }

    private static Update textUpdate(String text) {
        Update update = new Update();
        update.setMessage(message(text));
        return update;
    }

    private static Message message(String text) {
        Message message = new Message();
        message.setMessageId(1);
        message.setChat(new Chat(-5L, "group"));
        message.setFrom(new User(1L, "Sender", false));
        message.setText(text);
        return message;
    }
}
