package com.alphabetas.bot.oblenergo.command;

import com.alphabetas.bot.oblenergo.CallerBot;
import com.alphabetas.bot.oblenergo.model.Group;
import com.alphabetas.bot.oblenergo.model.User;
import com.alphabetas.bot.oblenergo.repo.GroupRepo;
import com.alphabetas.bot.oblenergo.repo.UserRepo;
import com.alphabetas.bot.oblenergo.service.MessageService;
import com.alphabetas.bot.oblenergo.utils.ScheduleUtil;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;

import java.util.ArrayList;
import java.util.List;

/**
 * A message that is just a number shows that group's current schedule, without subscribing to it.
 */
public class GroupScheduleCommand implements Command {

    static final String NO_SUCH_GROUP_TEXT = "Такої групи немає: напишіть номер від 1 до " + CallerBot.GROUPS_NUMBER + ".";
    static final String NOT_SUBSCRIBED_WARNING = "\n<i>ℹ️ Ви не підписані на оновлення цієї групи, тож змін у її графіку не отримаєте. "
            + "Підписатися можна через /start.</i>";

    private final MessageService service;
    private final UserRepo userRepo;
    private final GroupRepo groupRepo;
    private final FeedbackCommand feedback;

    public GroupScheduleCommand(MessageService service, UserRepo userRepo, GroupRepo groupRepo, FeedbackCommand feedback) {
        this.service = service;
        this.userRepo = userRepo;
        this.groupRepo = groupRepo;
        this.feedback = feedback;
    }

    /**
     * @return true if the text should be handled here: one to three digits, nothing else
     */
    public static boolean matches(String text) {
        return text.trim().matches("\\d{1,3}");
    }

    @Override
    public void execute(Update update) {
        Message message = update.getMessage();
        // the admin answering a forwarded question with just a number ("3") is a reply, not a lookup
        if (FeedbackCommand.senderOf(message.getReplyToMessage()) != null) {
            feedback.execute(update);
            return;
        }

        Long chatId = message.getChatId();
        int groupId = Integer.parseInt(message.getText().trim());
        if (groupId < 1 || groupId > CallerBot.GROUPS_NUMBER) {
            service.sendMessage(chatId, NO_SUCH_GROUP_TEXT);
            return;
        }

        if (ScheduleUtil.isEmergency()) {
            // schedules don't apply during emergency outages, so the stored one would mislead
            service.sendMessage(chatId, ScheduleUtil.EMERGENCY_TEXT);
            return;
        }

        org.telegram.telegrambots.meta.api.objects.User from = message.getFrom();
        // users normally exist since /start; a missing row (e.g. after a DB reset) is created unsubscribed, as /stop does
        User user = userRepo.findById(from.getId())
                .orElseGet(() -> userRepo.save(new User(from.getId(), from.getUserName(), from.getFirstName(), false)));
        Group group = groupRepo.findById(groupId).get();

        // today's schedule, plus the next day's once the site has it; same as the subscription message
        List<String> messages = new ArrayList<>(ScheduleUtil.currentScheduleMessages(group, Boolean.TRUE.equals(user.getCompact())));

        boolean getsUpdates = Boolean.TRUE.equals(user.getSubscribed()) && user.getGroups().contains(group);
        if (!getsUpdates && !Boolean.TRUE.equals(user.getNotSubscribedWarningShown())) {
            // only the first time: after that the user knows, and the line would just be noise.
            // at most two days of one group, so the line always fits under the last one
            int last = messages.size() - 1;
            messages.set(last, messages.get(last) + "\n" + NOT_SUBSCRIBED_WARNING);
            user.setNotSubscribedWarningShown(true);
            userRepo.save(user);
        }

        for (String text : messages) {
            service.sendMessage(chatId, text);
        }
    }
}
