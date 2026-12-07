package com.alphabetas.bot.oblenergo.command;

import com.alphabetas.bot.oblenergo.model.Group;
import com.alphabetas.bot.oblenergo.model.User;
import com.alphabetas.bot.oblenergo.repo.UserRepo;
import com.alphabetas.bot.oblenergo.service.MessageService;
import com.alphabetas.bot.oblenergo.utils.MainUtil;
import lombok.extern.slf4j.Slf4j;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Text that isn't a command: from a user it's forwarded to the admin (ideas, questions);
 * from the admin, a reply to such a forwarded message is sent back to that user.
 */
@Slf4j
public class FeedbackCommand implements Command {

    // the forwarded message starts with the sender's id as a hashtag, so tapping it lists the whole conversation
    private static final String HEADER_START = "💬 #id";
    // anchored at the start: the sender's name comes after the id and could itself contain "#id..."
    private static final Pattern SENDER_ID = Pattern.compile("^💬 #id(\\d+)");

    // leaves room for the header within Telegram's 4096-character limit
    static final int MAX_TEXT_LENGTH = 3900;

    // per user: at most this many messages are forwarded per window, so one user can't flood the admin
    static final int MAX_MESSAGES_PER_WINDOW = 10;
    static final long WINDOW_MS = TimeUnit.MINUTES.toMillis(10);
    // a message after this long a pause starts a new burst, which gets its own "передано" confirmation
    static final long CONFIRM_AFTER_PAUSE_MS = TimeUnit.MINUTES.toMillis(2);

    static final String FORWARDED_TEXT = "✅ Дякую! Повідомлення передано автору бота.";
    static final String NOT_FORWARDED_TEXT = "Не вдалося передати повідомлення, спробуйте пізніше.";
    static final String TOO_MANY_TEXT = "⏳ Забагато повідомлень за короткий час. Спробуйте за кілька хвилин.";
    static final String REPLY_PREFIX = "💬 <b>Відповідь від автора бота:</b>\n\n";
    static final String ADMIN_HINT = "Щоб відповісти користувачу, натисніть «Відповісти» на його повідомленні.";

    private final MessageService service;
    private final UserRepo userRepo;

    private final Map<Long, Window> windows = new HashMap<>();

    public FeedbackCommand(MessageService service, UserRepo userRepo) {
        this.service = service;
        this.userRepo = userRepo;
    }

    @Override
    public void execute(Update update) {
        Message message = update.getMessage();
        if (MainUtil.ADMIN_ID.equals(message.getFrom().getId())) {
            replyToUser(message);
        } else {
            forwardToAdmin(message);
        }
    }

    private void forwardToAdmin(Message message) {
        org.telegram.telegrambots.meta.api.objects.User from = message.getFrom();
        Verdict verdict = countMessage(from.getId(), System.currentTimeMillis());
        if (verdict == Verdict.TOO_MANY) {
            service.sendMessage(from.getId(), TOO_MANY_TEXT);
            return;
        }
        if (verdict == Verdict.DROP) {
            return;
        }

        String header = HEADER_START + from.getId() + " · " + MainUtil.makeLink(from.getId(), from.getFirstName())
                + (from.getUserName() == null ? "" : " - @" + from.getUserName())
                + "\n" + describeGroups(from.getId());
        String text = header + "\n\n" + MainUtil.escapeHtml(truncate(message.getText()));

        boolean confirm = verdict == Verdict.FORWARD_AND_CONFIRM;
        service.sendMessage(MainUtil.ADMIN_ID, text).whenComplete((sent, e) -> {
            if (e != null) {
                service.sendMessage(from.getId(), NOT_FORWARDED_TEXT);
            } else if (confirm) {
                service.sendMessage(from.getId(), FORWARDED_TEXT);
            }
        });
    }

    private void replyToUser(Message message) {
        Long userId = senderOf(message.getReplyToMessage());
        if (userId == null) {
            service.sendMessage(MainUtil.ADMIN_ID, ADMIN_HINT);
            return;
        }

        service.sendMessage(userId, REPLY_PREFIX + MainUtil.escapeHtml(truncate(message.getText())))
                .whenComplete((sent, e) -> {
                    if (e == null) {
                        service.sendMessage(MainUtil.ADMIN_ID, "✅ Відповідь надіслано #id" + userId);
                    } else if (MainUtil.isBlockedByUser(e)) {
                        service.sendMessage(MainUtil.ADMIN_ID, "❌ Відповідь не доставлено #id" + userId
                                + ": користувач заблокував бота");
                    } else {
                        Throwable cause = e.getCause() != null ? e.getCause() : e;
                        service.sendMessage(MainUtil.ADMIN_ID, "❌ Відповідь не доставлено #id" + userId
                                + ": " + MainUtil.escapeHtml(cause.getMessage()));
                    }
                });
    }

    /**
     * @return the id of the user whose forwarded message this is, or null if it isn't one
     */
    static Long senderOf(Message replied) {
        if (replied == null || replied.getText() == null
                || replied.getFrom() == null || !Boolean.TRUE.equals(replied.getFrom().getIsBot())) {
            return null;
        }
        Matcher matcher = SENDER_ID.matcher(replied.getText());
        return matcher.find() ? Long.valueOf(matcher.group(1)) : null;
    }

    // which groups the sender gets, so questions like "why didn't I get the schedule" can be answered
    private String describeGroups(Long userId) {
        Optional<User> user = userRepo.findById(userId);
        if (user.isEmpty() || !Boolean.TRUE.equals(user.get().getSubscribed()) || user.get().getGroups().isEmpty()) {
            return "<i>не підписаний на графіки</i>";
        }
        return "<i>групи: " + user.get().getGroups().stream()
                .map(Group::getGroupId)
                .sorted()
                .map(String::valueOf)
                .collect(Collectors.joining(", ")) + "</i>";
    }

    static String truncate(String text) {
        if (text.length() <= MAX_TEXT_LENGTH) {
            return text;
        }
        int end = MAX_TEXT_LENGTH;
        // don't cut an emoji (surrogate pair) in half
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end) + "…";
    }

    enum Verdict {
        /** forward, and tell the user it was passed on: the first message of a burst */
        FORWARD_AND_CONFIRM,
        /** forward quietly: the user was already told during this burst */
        FORWARD,
        /** the limit was just reached: tell the user once */
        TOO_MANY,
        /** over the limit and already told */
        DROP
    }

    synchronized Verdict countMessage(Long userId, long now) {
        if (windows.size() > 1000) {
            windows.values().removeIf(w -> now - w.start > WINDOW_MS);
        }
        Window window = windows.get(userId);
        if (window == null || now - window.start > WINDOW_MS) {
            window = new Window(now);
            windows.put(userId, window);
        }
        window.count++;
        if (window.count > MAX_MESSAGES_PER_WINDOW) {
            return window.count == MAX_MESSAGES_PER_WINDOW + 1 ? Verdict.TOO_MANY : Verdict.DROP;
        }
        boolean newBurst = window.count == 1 || now - window.last > CONFIRM_AFTER_PAUSE_MS;
        window.last = now;
        return newBurst ? Verdict.FORWARD_AND_CONFIRM : Verdict.FORWARD;
    }

    private static class Window {
        final long start;
        int count;
        long last;

        Window(long start) {
            this.start = start;
        }
    }
}
