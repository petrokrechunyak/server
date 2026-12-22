package com.alphabetas.bot.commands;

import com.alphabetas.bot.model.enums.CallerRoles;
import org.junit.jupiter.api.Test;

import static com.alphabetas.bot.model.enums.ReturnCodesEnum.NOT_ENOUGH_RIGHTS;
import static com.alphabetas.bot.model.enums.ReturnCodesEnum.SUCCESS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** "!" lets admins change other people's names, and nobody else. */
class ForeignNamesRightsTest extends CommandTest {

    @Test
    void memberCantDeleteForeignName() {
        assertEquals(NOT_ENOUGH_RIGHTS.getReturnCode(), run(new DeleteCommand(), "!видали Ім'я_2"));
        verify(nameService, never()).delete(any());
    }

    @Test
    void adminDeletesForeignNameEvenWithoutReply() {
        callerSender.setRole(CallerRoles.LOWER_ADMIN);
        when(nameService.getByCallerChatAndName(any(), any())).thenReturn(someOneName);

        assertEquals(SUCCESS.getReturnCode(), run(new DeleteCommand(), "!видали Ім'я_2"));
        verify(nameService).delete(someOneName);
        verify(messageService).sendMessage(contains("успішно видалено"));
    }

    @Test
    void memberCantAddNameToAnotherUser() {
        message.setReplyToMessage(replyMessage);

        assertEquals(NOT_ENOUGH_RIGHTS.getReturnCode(), run(new AddNameCommand(), "!додай Нове"));
        verify(nameService, never()).save(any());
    }

    private int run(Command command, String text) {
        message.setText(text);
        decorateCommand(command);
        command.updateCommand(update);
        return command.execute(update);
    }
}
