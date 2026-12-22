package com.alphabetas.bot.commands;

import com.alphabetas.bot.model.Name;
import com.alphabetas.bot.model.RoleplayCommand;
import com.alphabetas.bot.service.StatsCountService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class NoCommandTest extends CommandTest {

    private static final String LINK = "<a href='tg://user?id=2'>%s</a>";

    private final NoCommand command = new NoCommand();

    @BeforeEach
    void prepareCommand() {
        decorateCommand(command);
        ReflectionTestUtils.setField(command, "roleplayRepo", roleplayRepo);
        ReflectionTestUtils.setField(command, "statsCountServiceImpl", mock(StatsCountService.class));
        callerChat.setGroupNames(new HashSet<>());
    }

    @Test
    void callsUserByName() {
        assertEquals("привіт " + link("Петро") + ", як справи", call("привіт петро, як справи", "Петро"));
    }

    @Test
    void escapesHtmlInTheMessage() {
        assertEquals(link("Петро") + ", 2 &lt; 3 &amp;&amp; <b>".replace("&amp;", "&").replace("<b>", "&lt;b&gt;"),
                call("Петро, 2 < 3 && <b>", "Петро"));
    }

    @Test
    void nameThatIsAPartOfALinkDoesNotBreakOtherCalls() {
        assertEquals(link("Петрович") + " і " + link("user"), call("Петрович і user", "Петрович", "user", "href"));
    }

    @Test
    void roleplayTextMayContainPercentAndHtml() {
        when(roleplayRepo.getByPhrase("обійняти")).thenReturn(new RoleplayCommand("обійняти", "%s обійняв %s"));
        message.setReplyToMessage(replyMessage);
        when(userService.getByUserIdAndCallerChat(any(), any())).thenReturn(callerSender);
        callerChat.setNames(new HashSet<>());
        message.setText("обійняти\n100% <3");
        command.updateCommand(update);

        command.execute(update);

        verify(messageService).sendMessage(contains("100% &lt;3"));
    }

    private String call(String text, String... names) {
        Set<Name> all = new HashSet<>();
        for (String n : names) {
            Name name = new Name(2L, callerChat, n);
            name.setCallerUser(callerReplySender);
            all.add(name);
        }
        callerChat.setNames(all);
        message.setText(text);
        command.updateCommand(update);

        command.execute(update);

        ArgumentCaptor<SendMessage> captor = ArgumentCaptor.forClass(SendMessage.class);
        verify(messageService).sendMessage(captor.capture());
        return captor.getValue().getText().trim();
    }

    private static String link(String name) {
        return String.format(LINK, name);
    }
}
