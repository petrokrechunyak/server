package com.alphabetas.bot.service;

import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import org.telegram.telegrambots.meta.api.objects.ResponseParameters;
import com.alphabetas.bot.CallerBot;
import com.alphabetas.bot.model.CallerChat;
import com.alphabetas.bot.model.CallerUser;
import com.alphabetas.bot.model.MessageCount;
import com.alphabetas.bot.service.impl.MessageServiceImpl;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.methods.send.SendDocument;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.chatmember.*;

import java.io.File;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.alphabetas.bot.utils.ServiceUtils.chatService;
import static com.alphabetas.bot.utils.ServiceUtils.userService;

@Component
@Slf4j
public class ScheduleService {


    @Autowired
    private MessageCountService messageCountService;

    @Autowired
    private DatabaseBackupService databaseBackupService;

    private static MessageService messageService;

    private static final int SECOND = 1000;
    private static final int DAY = 86400 * SECOND;

    // Telegram allows about 30 requests per second per bot, the clean-up stays well below that
    private static final long MIN_REQUEST_INTERVAL_MS = 50;
    private static final int MAX_RATE_LIMIT_RETRIES = 3;
    private static final int MAX_RETRY_AFTER_SECONDS = 60;
    private static final int DEFAULT_RETRY_AFTER_SECONDS = 1;
    private static final Pattern RETRY_AFTER = Pattern.compile("retry after (\\d+)", Pattern.CASE_INSENSITIVE);
    private static long lastRequestTime;

    public ScheduleService(CallerBot bot) {
        messageService = new MessageServiceImpl();
    }

    // every 0.5 hour
    @Scheduled(fixedDelay = 1000 * 60 * 30)
    public void checkForDeletion() {
        new Thread(() -> {
            List<CallerChat> all = chatService.findAll();
            for(CallerChat chat: all) {
                // one broken chat mustn't stop the cleanup of the others
                try {
                    if(chat.getTitle() == null) {
                        chatService.delete(chat);
                        continue;
                    }
                    int counter = checkForDelete(chat);
                    if(counter != 0) {
                        messageService.sendMessage(chat.getId(), "Очищено імен: " + counter, false);
                    }
                } catch (Exception e) {
                    messageService.sendErrorMessage(ExceptionUtils.getStackTrace(e));
                }
            }
        }).start();
    }

    // every 100 seconds
    @Scheduled(fixedDelay = 1000 * 100)
    public void checkForOldMessages() {
        List<MessageCount> all = messageCountService.getAll();
        long current = System.currentTimeMillis();
        current = current - (current % 100000);
        for (MessageCount messageCount: all) {
            if(current - DAY > messageCount.getStartTime()) {
                messageCountService.delete(messageCount);
            }
        }
    }

    public static int checkForDelete(CallerChat chat) {

        int counter = 0;
        log.info("searching users for deleting:");
        log.info(chat.getCallerUsers().toString());
        for(CallerUser u: chat.getCallerUsers()) {
            ChatMember chatMember = null;
            int currentSize = u.getNames().size();
            try {
                log.info("trying to find user {}", u);
                chatMember = getChatMemberWithRetry(chat.getId(), u.getUserId());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                String msg = String.valueOf(e.getMessage());
                Long migratedTo = getMigratedTo(e);
                if(migratedTo != null) {
                    chatService.migrate(chat.getId(), migratedTo);
                    break;
                } else if(msg.contains("chat not found") || msg.contains("chat was deleted")
                        || msg.contains("bot was kicked") || msg.contains("bot is not a member")) {
                    // the chat itself is unavailable: stop checking it, but keep the chat and its users
                    log.warn("Chat {} is unavailable, skipping it: {}", chat.getId(), msg);
                    break;
                } else if(msg.contains("user not found") || msg.contains("member not found")
                        || msg.contains("USER_ID_INVALID")) {
                    userService.delete(u);
                    counter += currentSize;
                    log.info("user to delete found:(Exception)" + u);
                    continue;
                } else if(!msg.contains("PARTICIPANT_ID_INVALID")) {
                    // Network errors, 5xx and 429 that outlasted the retries say nothing about the user,
                    // so nobody may be deleted because of them. The chat will be checked again next time.
                    log.warn("Can't check users of chat {}: {}", chat.getId(), msg);
                    break;
                }
            }
            if(chatMember instanceof ChatMemberLeft ||
                    chatMember instanceof ChatMemberBanned) {
                userService.delete(u);
                counter += currentSize;
                log.info("user to delete found: " + u);
            } else if(chatMember instanceof ChatMemberRestricted) {
                ChatMemberRestricted restricted = (ChatMemberRestricted) chatMember;
                if(!restricted.getIsMember()) {
                    userService.delete(u);
                    counter += currentSize;
                }
            }
        }
        return counter;

    }

    private static ChatMember getChatMemberWithRetry(Long chatId, Long userId) throws InterruptedException {
        for (int attempt = 0; ; attempt++) {
            throttle();
            try {
                return messageService.getChatMember(chatId, userId);
            } catch (RuntimeException e) {
                Integer retryAfter = retryAfterSeconds(e);
                if (retryAfter == null || attempt >= MAX_RATE_LIMIT_RETRIES || retryAfter > MAX_RETRY_AFTER_SECONDS) {
                    throw e;
                }
                log.warn("Rate limited by Telegram, retry {} in {} s", attempt + 1, retryAfter);
                Thread.sleep(retryAfter * 1000L);
            }
        }
    }

    /**
     * Keeps the requests of all clean-ups (scheduled and /clear) under Telegram's limits.
     */
    private static synchronized void throttle() throws InterruptedException {
        long wait = lastRequestTime + MIN_REQUEST_INTERVAL_MS - System.currentTimeMillis();
        if (wait > 0) {
            Thread.sleep(wait);
        }
        lastRequestTime = System.currentTimeMillis();
    }

    /**
     * @return seconds to wait if the error is Telegram's "Too Many Requests", otherwise null
     */
    private static Integer retryAfterSeconds(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof TelegramApiRequestException) {
                TelegramApiRequestException requestException = (TelegramApiRequestException) t;
                if (requestException.getErrorCode() != null && requestException.getErrorCode() == 429) {
                    ResponseParameters parameters = requestException.getParameters();
                    if (parameters != null && parameters.getRetryAfter() != null) {
                        return parameters.getRetryAfter();
                    }
                    return parseRetryAfter(String.valueOf(t.getMessage()));
                }
            }
            String msg = t.getMessage();
            if (msg != null && msg.contains("Too Many Requests")) {
                return parseRetryAfter(msg);
            }
        }
        return null;
    }

    private static int parseRetryAfter(String msg) {
        Matcher matcher = RETRY_AFTER.matcher(msg);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : DEFAULT_RETRY_AFTER_SECONDS;
    }

    private static Long getMigratedTo(Exception e) {
        if(e.getCause() instanceof TelegramApiRequestException) {
            ResponseParameters parameters = ((TelegramApiRequestException) e.getCause()).getParameters();
            return parameters == null ? null : parameters.getMigrateToChatId();
        }
        return null;
    }

    @Scheduled(cron = "0 0 3 * * *")
    public void stats() {
        new Thread(() -> {
            try {
                List<CallerChat> all = chatService.findAll();
                int callerCalls = 0;
                int simpleCalls = 0;
                for (CallerChat chat: all) {
                    callerCalls += chat.getCallerCalls();
                    simpleCalls += chat.getSimpleCalls();
                    chatService.save(chat);
                }
                messageService.sendMessage(MessageService.MY_ID, "Загальна кількість чатів з Кликуном: <b>" + all.size() + "</b>\n" +
                        "Кількість закликів через Кликуна: <b>" + callerCalls + "</b>\n" +
                        "Кількість закликів через собачку: <b>" + simpleCalls + "</b>", false);

                // Create and send database backup
                log.info("Starting scheduled database backup...");
                try {
                    String backupFilePath = databaseBackupService.createBackup();
                    File backupFile = new File(backupFilePath);

                    if (backupFile.exists()) {
                        SendDocument document = new SendDocument(String.valueOf(MessageService.MY_ID), new InputFile(backupFile));
                        messageService.sendDocument(document);
                        log.info("Backup file sent successfully");

                        // Optional: keep only last 3 backups to save disk space
                        cleanOldBackups();
                    } else {
                        log.error("Backup file was not created");
                        messageService.sendMessage(MessageService.MY_ID, "❌ Помилка: файл резервної копії не було створено", false);
                    }
                } catch (Exception e) {
                    log.error("Error during scheduled backup: {}", ExceptionUtils.getStackTrace(e));
                    messageService.sendMessage(MessageService.MY_ID, "❌ Помилка при створенні резервної копії:\n" + e.getMessage(), false);
                }
            } catch (Exception e) {
                log.error("Error in stats method: {}", ExceptionUtils.getStackTrace(e));
            }
        }).start();
    }

    /**
     * Keeps only the last 3 backup files
     */
    private void cleanOldBackups() {
        try {
            File[] backups = databaseBackupService.getAvailableBackups();
            if (backups != null && backups.length > 3) {
                // Sort by last modified time
                java.util.Arrays.sort(backups, (f1, f2) -> Long.compare(f1.lastModified(), f2.lastModified()));

                // Delete old backups (keep last 3)
                for (int i = 0; i < backups.length - 3; i++) {
                    databaseBackupService.deleteBackup(backups[i].getAbsolutePath());
                }
            }
        } catch (Exception e) {
            log.warn("Error cleaning old backups: {}", e.getMessage());
        }
    }

}
