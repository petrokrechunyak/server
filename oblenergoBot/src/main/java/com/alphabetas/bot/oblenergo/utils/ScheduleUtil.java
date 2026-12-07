package com.alphabetas.bot.oblenergo.utils;

import com.alphabetas.bot.oblenergo.CallerBot;
import com.alphabetas.bot.oblenergo.model.CurrentDate;
import com.alphabetas.bot.oblenergo.model.Group;
import com.alphabetas.bot.oblenergo.model.User;
import com.alphabetas.bot.oblenergo.repo.CurrentDateRepo;
import com.alphabetas.bot.oblenergo.repo.GroupRepo;
import com.alphabetas.bot.oblenergo.repo.UserRepo;
import com.alphabetas.bot.oblenergo.service.MessageService;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.telegram.telegrambots.meta.api.objects.Message;

import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
public class ScheduleUtil {

    private static GroupRepo groupRepo;
    private static UserRepo userRepo;
    private static MessageService messageService;
    private static CurrentDateRepo currentDateRepo;
    private static final String[] dates = {
            "00:00", "00:30", "01:00", "01:30", "02:00", "02:30",
            "03:00", "03:30", "04:00", "04:30", "05:00", "05:30",
            "06:00", "06:30", "07:00", "07:30", "08:00", "08:30",
            "09:00", "09:30", "10:00", "10:30", "11:00", "11:30",
            "12:00", "12:30", "13:00", "13:30", "14:00", "14:30",
            "15:00", "15:30", "16:00", "16:30", "17:00", "17:30",
            "18:00", "18:30", "19:00", "19:30", "20:00", "20:30",
            "21:00", "21:30", "22:00", "22:30", "23:00", "23:30",
            "00:00"
    };
    public static final String EMERGENCY_TEXT = "⚠️ <b>Запроваджено екстрені відключення по Чернівецькій області</b>\n\n" +
            "Графіки погодинних відключень тимчасово не діють. Відключення можуть бути без попередження.\n\n" +
            "Коли графіки знову почнуть діяти, вас буде повідомлено.";
    private static final String EMERGENCY_ENDED_TEXT = "✅ <b>Екстрені відключення скасовано, графіки знову діють.</b>\n\n";
    // one char per half-hour slot: з - powered, в - off, м - maybe powered
    private static final Pattern SCHEDULE_PATTERN = Pattern.compile("[взм]{" + (dates.length - 1) + "}");
    // users subscribed to at least this many groups get their updated groups packed into as few messages as fit
    private static final int JOIN_FROM_GROUPS = 4;

    // today's schedule; once the next day's is out, today's page links to it
    private static final String TODAY_URL = "https://oblenergo.cv.ua/shutdowns/";
    private static final String NEXT_URL = TODAY_URL + "?next";
    private static final String NEXT_DAY_LINK = "a[href*=?next]";
    private static final long NEXT_PAGE_PAUSE_MIN_MS = TimeUnit.SECONDS.toMillis(1);
    private static final long NEXT_PAGE_PAUSE_MAX_MS = TimeUnit.SECONDS.toMillis(3);
    private static final DateTimeFormatter SITE_DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final long CHECK_INTERVAL_MS = TimeUnit.SECONDS.toMillis(60);
    private static final long CHECK_JITTER_MS = TimeUnit.SECONDS.toMillis(15);
    private static final long MAX_BACKOFF_MS = TimeUnit.MINUTES.toMillis(15);
    private static final int REPORT_AFTER_FAILURES = 5;
    // one session, so the site sees one visitor: its cookies (Cloudflare's too) are kept between checks
    private static final Connection session = Jsoup.newSession()
            .userAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/115.0.0.0 Safari/537.36")
            .referrer("https://www.google.com")
            .timeout((int) TimeUnit.SECONDS.toMillis(20))
            .ignoreHttpErrors(true);
    // guarded by ScheduleUtil.class
    private static long nextCheckAt;
    private static int failedChecks;
    private static long siteRetryAfterMs;

    public ScheduleUtil(MessageService messageService, UserRepo userRepo, GroupRepo groupRepo, CurrentDateRepo currentDateRepo) {
        ScheduleUtil.messageService = messageService;
        ScheduleUtil.userRepo = userRepo;
        ScheduleUtil.groupRepo = groupRepo;
        ScheduleUtil.currentDateRepo = currentDateRepo;
        LogChat.init(messageService);
    }

    /**
     * Called every few seconds by the scheduler; checks the site only when a check is due. Checks come about
     * once per {@link #CHECK_INTERVAL_MS}, at a random moment within {@link #CHECK_JITTER_MS}, so the site
     * sees one visitor at a low, irregular rate. While the site fails or answers with something unexpected,
     * the interval doubles after every failed check, up to {@link #MAX_BACKOFF_MS}.
     */
    public static synchronized void checkIfDue() {
        if (System.currentTimeMillis() < nextCheckAt) {
            return;
        }
        boolean ok = checkForSchedule();
        if (ok) {
            if (failedChecks >= REPORT_AFTER_FAILURES) {
                sendToMe("✅ Сайт обленерго знову відповідає");
            }
            failedChecks = 0;
        } else if (++failedChecks == REPORT_AFTER_FAILURES) {
            sendToMe("⚠️ Сайт обленерго не відповідає або повертає не те (" + failedChecks
                    + " перевірок поспіль), перевіряю рідше");
        }
        nextCheckAt = System.currentTimeMillis() + nextCheckDelayMs();
    }

    private static long nextCheckDelayMs() {
        long delay = failedChecks == 0 ? CHECK_INTERVAL_MS
                : Math.min(MAX_BACKOFF_MS, CHECK_INTERVAL_MS << Math.min(failedChecks, 10));
        delay += ThreadLocalRandom.current().nextLong(-CHECK_JITTER_MS, CHECK_JITTER_MS + 1);
        delay = Math.max(delay, siteRetryAfterMs);
        siteRetryAfterMs = 0;
        return delay;
    }

    /**
     * Checks today's page, and the next day's page whenever today's links to it. Each day is tracked on its
     * own, so changes to today's schedule still arrive once tomorrow's is out.
     * Synchronized: /refresh and the scheduler could otherwise both detect the same change and broadcast it twice.
     *
     * @return false if a page couldn't be fetched or understood
     */
    public static synchronized boolean checkForSchedule() {
        log.info("checking for new schedule");
        Document today = fetch(TODAY_URL);
        if (today == null) {
            return false;
        }
        boolean understood = processPages(today, () -> {
            // like a visitor following the link: not at the same instant as the first page
            sleepQuietly(ThreadLocalRandom.current().nextLong(NEXT_PAGE_PAUSE_MIN_MS, NEXT_PAGE_PAUSE_MAX_MS + 1));
            return fetch(NEXT_URL);
        });
        log.info("Checking for new schedule ended");
        return understood;
    }

    // null if the request failed or the site didn't answer 200
    private static Document fetch(String url) {
        try {
            Connection.Response response = session.newRequest().url(url).execute();
            if (response.statusCode() != 200) {
                log.warn("{} answered {} {}", url, response.statusCode(), response.statusMessage());
                siteRetryAfterMs = Math.max(siteRetryAfterMs, retryAfterMs(response.header("Retry-After")));
                return null;
            }
            return response.parse();
        } catch (IOException e) {
            log.warn("{} request failed: {}", url, e.toString());
            return null;
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // Retry-After in seconds; the HTTP-date form is rare enough to be ignored
    private static long retryAfterMs(String header) {
        try {
            return header == null ? 0 : TimeUnit.SECONDS.toMillis(Long.parseLong(header.trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * @param fetchNext fetches the next day's page; only called when today's page links to it
     * @return false if a page has neither a schedule nor the emergency banner, its schedule is malformed,
     * or the next day's page couldn't be fetched. Today's changes are still processed in that last case.
     */
    static boolean processPages(Document today, Supplier<Document> fetchNext) {
        // during emergency outages the site replaces the schedule with this banner
        if (!today.select("article.wrap_article_v2_emergency").isEmpty()) {
            startEmergency();
            return true;
        }
        DayPage todayPage = parseDay(today);
        if (todayPage == null) {
            return false;
        }

        boolean understood = true;
        DayPage nextPage = null;
        if (!today.select(NEXT_DAY_LINK).isEmpty()) {
            Document next = fetchNext.get();
            nextPage = next == null ? null : parseDay(next);
            if (nextPage == null) {
                understood = false;
            } else if (!isAfter(nextPage.date, todayPage.date)) {
                // the site showing today's schedule again under ?next: there's no next day yet
                nextPage = null;
            }
        }
        applyPages(todayPage, nextPage);
        return understood;
    }

    // null if the page has no date or any group's schedule is malformed
    private static DayPage parseDay(Document doc) {
        List<String> dateTexts = doc.select("#gsv > ul > p").eachText();
        if (dateTexts.isEmpty() || dateTexts.get(0).isBlank()) {
            log.warn("Schedule date not found on the page, skipping it");
            return null;
        }
        // parse every group before saving anything: failing halfway would leave some groups
        // updated in the DB but never announced, and the next check would see no change
        String[] schedules = new String[CallerBot.GROUPS_NUMBER + 1];
        for (int i = 1; i <= CallerBot.GROUPS_NUMBER; i++) {
            List<String> texts = doc.select("div#inf" + i).eachText();
            String el = texts.isEmpty() ? "" : texts.get(0).replaceAll(" ", "").replace("мз", "м");
            if (!SCHEDULE_PATTERN.matcher(el).matches()) {
                log.warn("Unexpected schedule for group {}: '{}', skipping the page", i, el);
                return null;
            }
            schedules[i] = el;
        }
        return new DayPage(dateTexts.get(0).trim(), schedules);
    }

    /**
     * True if date a is after date b. Dates the site writes as dd.MM.yyyy; if either can't be parsed,
     * any different date counts as later, which is what the single-page version assumed.
     */
    static boolean isAfter(String a, String b) {
        if (a.equals(b)) {
            return false;
        }
        try {
            return LocalDate.parse(a, SITE_DATE).isAfter(LocalDate.parse(b, SITE_DATE));
        } catch (DateTimeParseException e) {
            return true;
        }
    }

    /**
     * Today's schedule, plus the next day's once the site has it, as messages for one group:
     * the subscription message and the lookup by group number.
     */
    public static List<String> currentScheduleMessages(Group group, boolean compact) {
        CurrentDate state = currentDateRepo.findAll().stream().findFirst().orElseGet(() -> new CurrentDate((String) null));
        List<String> parts = new ArrayList<>();
        parts.add(standaloneMessage(group.getGroupId(), group.getShutdowns(), state.getDate(), compact));
        if (state.getNextDate() != null && group.getNextShutdowns() != null) {
            parts.add(standaloneMessage(group.getGroupId(), group.getNextShutdowns(), state.getNextDate(), compact));
        }
        return MainUtil.joinWithinLimit("", parts, "\n\n");
    }

    // "Графік на", no highlighting and no comparison
    private static String standaloneMessage(int groupId, String schedule, String date, boolean compact) {
        Group view = new Group(groupId);
        return (compact
                ? prepareCompactScheduleMessage(view, schedule, date, false)
                : prepareScheduleMessage(view, schedule, date, false)).stripTrailing();
    }

    public static boolean isEmergency() {
        return currentDateRepo.findAll().stream().anyMatch(state -> Boolean.TRUE.equals(state.getEmergency()));
    }

    private static void startEmergency() {
        List<CurrentDate> rows = currentDateRepo.findAll();
        // no row yet if the bot is first started during emergency outages; the date is filled in once the schedule is back
        CurrentDate state = rows.isEmpty() ? new CurrentDate((String) null) : rows.get(0);
        if (Boolean.TRUE.equals(state.getEmergency())) {
            log.info("Emergency outages are still active");
            return;
        }
        state.setEmergency(true);
        currentDateRepo.save(state);

        log.info("Emergency outages started");
        long time = System.currentTimeMillis();
        CompletableFuture<?>[] sends = userRepo.getAllBySubscribedTrueAndGroupsNotEmptyOrderByPriorityAsc().stream()
                .map(user -> sendMessageToUser(user, EMERGENCY_TEXT))
                .toArray(CompletableFuture[]::new);
        reportWhenSent(sends, "з попередженням про екстрені відключення", time);
    }

    /**
     * Stores both days and broadcasts what changed. The DB keeps two slots per group: today's schedule
     * ({@link Group#getShutdowns()}, date {@link CurrentDate#getDate()}) and the next day's
     * ({@link Group#getNextShutdowns()}, {@link CurrentDate#getNextDate()}).
     *
     * @param next the next day's page, or null if the site has none (yet)
     */
    private static void applyPages(DayPage today, DayPage next) {
        CurrentDate state = currentDateRepo.findAll().stream().findFirst().orElseGet(() -> new CurrentDate((String) null));
        Map<Integer, Group> groups = new HashMap<>();
        for (int i = 1; i <= CallerBot.GROUPS_NUMBER; i++) {
            groups.put(i, groupRepo.findById(i).get());
        }
        boolean changed = false;

        if (!today.date.equals(state.getDate())) {
            if (today.date.equals(state.getNextDate())) {
                // midnight: the stored next day is today now. Users already have it, so nothing is resent;
                // its changes are compared below like any other
                for (Group group : groups.values()) {
                    group.setShutdowns(group.getNextShutdowns());
                    group.setNextShutdowns(null);
                }
                state.setDate(state.getNextDate());
                state.setNextDate(null);
                changed = true;
            } else if (state.getDate() != null && state.getNextDate() == null && isAfter(state.getDate(), today.date)) {
                // first check after the update from the version that read only ?next: what it stored is the
                // next day's. Today's goes in silently: users got it when ?next still showed it
                for (Group group : groups.values()) {
                    group.setNextShutdowns(group.getShutdowns());
                    group.setShutdowns(today.schedules[group.getGroupId()]);
                }
                state.setNextDate(state.getDate());
                state.setDate(today.date);
                changed = true;
            }
        }

        // the schedule is back after emergency outages: resend it to everyone, like on a new day
        boolean emergencyEnded = Boolean.TRUE.equals(state.getEmergency());
        List<DayChange> changes = new ArrayList<>();

        // today
        boolean todayNew = !today.date.equals(state.getDate());
        // powered time is compared with what each group had before: within a day the previous version, on a new
        // day the last schedule known before it. Not after emergency outages: that schedule is from before
        // they started and may be days old.
        boolean compareToday = !emergencyEnded && state.getDate() != null;
        boolean staleNext = todayNew && state.getNextDate() != null;
        DayChange todayChange = new DayChange(today.date, todayNew || emergencyEnded);
        for (Group group : groups.values()) {
            String schedule = today.schedules[group.getGroupId()];
            String stored = group.getShutdowns();
            if (todayChange.newDay || !schedule.equals(stored)) {
                // on a new day the latest known schedule is the next day's one if the bot had it (it was down for days)
                String baseline = todayNew && staleNext && group.getNextShutdowns() != null ? group.getNextShutdowns() : stored;
                todayChange.add(group.getGroupId(), schedule, stored, compareToday ? baseline : null);
                group.setShutdowns(schedule);
            }
        }
        if (todayNew) {
            state.setDate(today.date);
            if (staleNext) {
                // a next day the bot stored but that is in the past now
                state.setNextDate(null);
                groups.values().forEach(group -> group.setNextShutdowns(null));
            }
            changed = true;
        }
        changes.add(todayChange);

        // the next day
        if (next != null) {
            boolean nextNew = !next.date.equals(state.getNextDate());
            DayChange nextChange = new DayChange(next.date, nextNew || emergencyEnded);
            for (Group group : groups.values()) {
                String schedule = next.schedules[group.getGroupId()];
                String stored = group.getNextShutdowns();
                if (nextChange.newDay || !schedule.equals(stored)) {
                    // a new next day is compared with today's schedule, which is already up to date here
                    String baseline = nextNew ? group.getShutdowns() : stored;
                    nextChange.add(group.getGroupId(), schedule, stored, emergencyEnded ? null : baseline);
                    group.setNextShutdowns(schedule);
                }
            }
            if (nextNew) {
                state.setNextDate(next.date);
                changed = true;
            }
            changes.add(nextChange);
        }

        boolean anyUpdates = changes.stream().anyMatch(change -> !change.groups.isEmpty());
        if (emergencyEnded) {
            log.info("Emergency outages ended");
            state.setEmergency(false);
            changed = true;
        }
        if (changed || anyUpdates) {
            groupRepo.saveAll(groups.values());
            currentDateRepo.save(state);
        }
        for (DayChange change : changes) {
            log.info("Schedule for {} updated in number of groups: {}", change.date, change.groups.size());
        }
        if (anyUpdates) {
            // sent as part of the first message, so it can't arrive after the schedule
            broadcast(changes, emergencyEnded ? EMERGENCY_ENDED_TEXT : "");
        }
    }

    private static void broadcast(List<DayChange> changes, String prefix) {
        // built once per day and group; key: date + group
        Map<String, String> longMessages = new HashMap<>();
        Map<String, String> compactMessages = new HashMap<>();
        for (DayChange change : changes) {
            for (GroupChange group : change.groups.values()) {
                // a throwaway Group: the formatters read only its id and oldShutdowns (for highlighting)
                Group view = new Group(group.groupId);
                view.setOldShutdowns(group.old);
                String key = change.date + "/" + group.groupId;
                longMessages.put(key, prepareScheduleMessage(view, group.schedule, change.date, change.newDay,
                        group.previous).stripTrailing());
                compactMessages.put(key, prepareCompactScheduleMessage(view, group.schedule, change.date, change.newDay,
                        group.previous).stripTrailing());
            }
        }

        // per user, so someone subscribed to several updated groups gets them together instead of one message each
        long time = System.currentTimeMillis();
        List<CompletableFuture<Message>> sends = new ArrayList<>();
        for (User user : userRepo.findSubscribedWithGroups()) {
            Map<String, String> messages = Boolean.TRUE.equals(user.getCompact()) ? compactMessages : longMessages;
            List<Integer> userGroups = user.getGroups().stream().map(Group::getGroupId).sorted().collect(Collectors.toList());
            // today's groups first, then the next day's
            List<String> parts = new ArrayList<>();
            for (DayChange change : changes) {
                for (Integer groupId : userGroups) {
                    String message = messages.get(change.date + "/" + groupId);
                    if (message != null) {
                        parts.add(message);
                    }
                }
            }
            // with few groups one message per group reads better; with more they are packed together.
            // worst case one group takes ~1300 chars detailed and ~1500 compact, so at least 3 detailed
            // or 2 compact groups always fit in one message; queued back to back, in order
            List<String> messagesToSend;
            if (user.getGroups().size() < JOIN_FROM_GROUPS) {
                messagesToSend = new ArrayList<>(parts);
                if (!messagesToSend.isEmpty()) {
                    messagesToSend.set(0, prefix + messagesToSend.get(0));
                }
            } else {
                messagesToSend = MainUtil.joinWithinLimit(prefix, parts, "\n\n");
            }
            for (String message : messagesToSend) {
                sends.add(sendMessageToUser(user, message));
            }
        }
        String what = changes.stream()
                .filter(change -> !change.groups.isEmpty())
                .map(change -> change.groups.keySet().stream().map(String::valueOf).collect(Collectors.joining(", "))
                        + " на " + change.date)
                .collect(Collectors.joining("; "));
        reportWhenSent(sends.toArray(new CompletableFuture[0]), "з графіками груп " + what, time);
    }

    // one day's page: its date and the 12 groups' schedules (index = group number)
    private static class DayPage {
        final String date;
        final String[] schedules;

        DayPage(String date, String[] schedules) {
            this.date = date;
            this.schedules = schedules;
        }
    }

    // the groups whose schedule for one date changed, in group order
    private static class DayChange {
        final String date;
        // "Графік на" with every hour underlined, instead of "Зміни в графіку"
        final boolean newDay;
        final Map<Integer, GroupChange> groups = new TreeMap<>();

        DayChange(String date, boolean newDay) {
            this.date = date;
            this.newDay = newDay;
        }

        void add(int groupId, String schedule, String old, String previous) {
            groups.put(groupId, new GroupChange(groupId, schedule, old, previous));
        }
    }

    private static class GroupChange {
        final int groupId;
        final String schedule;
        // the version before this change, for underlining changed hours; null if there was none
        final String old;
        // what the powered time is compared with; null for no comparison
        final String previous;

        GroupChange(int groupId, String schedule, String old, String previous) {
            this.groupId = groupId;
            this.schedule = schedule;
            this.old = old;
            this.previous = previous;
        }
    }

    // sends are async, so report only once they have actually finished
    private static void reportWhenSent(CompletableFuture<?>[] sends, String what, long startTime) {
        CompletableFuture.allOf(sends).whenComplete((ignored, e) -> {
            long blocked = 0;
            long errors = 0;
            for (CompletableFuture<?> send : sends) {
                Throwable error = failureOf(send);
                if (error == null) {
                    continue;
                }
                if (MainUtil.isBlockedByUser(error)) {
                    blocked++;
                } else {
                    errors++;
                }
            }
            String seconds = String.format(Locale.ROOT, "%.1f", (System.currentTimeMillis() - startTime) / 1000.0);
            StringBuilder report = new StringBuilder("Усі повідомлення \"" + sends.length + "\" надіслані " + what
                    + " за " + seconds + " секунд");
            if (blocked > 0 || errors > 0) {
                report.append(" (не доставлено: заблокували бота - ").append(blocked)
                        .append(", помилки - ").append(errors).append(")");
            }
            sendToMe(report.toString());
        });
    }

    // only for futures that have already completed
    private static Throwable failureOf(CompletableFuture<?> future) {
        try {
            future.join();
            return null;
        } catch (CompletionException | CancellationException e) {
            return e;
        }
    }

    public static String prepareScheduleMessage(Group g, String newSchedule, String date, boolean newDay) {
        return prepareScheduleMessage(g, newSchedule, date, newDay, null);
    }

    /**
     * @param previous schedule to compare the powered time with, or null for no comparison
     */
    public static String prepareScheduleMessage(Group g, String newSchedule, String date, boolean newDay,
                                                String previous) {
        String[] args = newSchedule.split("");
        StringBuilder builder = new StringBuilder(newDay || g.getOldShutdowns() == null
                ? "Графік на <b>" + date + "</b>"
                : "Зміни в графіку на <b>" + date + "</b>").append(" в групі <u>")
                .append(g.getGroupId()).append("</u>\n\n");
        // don't write this back into g: prepareCompactScheduleMessage checks oldShutdowns == null for its header
        String old = g.getOldShutdowns() == null ? newSchedule : g.getOldShutdowns();
        for (int i = 0; i < args.length; i += 2) {
            builder.append(dates[i]).append(" - ").append(dates[i + 2])
                    .append(": ");
            // each line is one hour = two half-hour slots, so compare both
            if (newDay || !(args[i] + args[i + 1]).equals(old.substring(i, i + 2))) {
                if (args[i].equals(args[i + 1])) {
                    switch (args[i]) {
                        case "в":
                            builder.append("<u>❌❌Викл</u>\n");
                            break;
                        case "з":
                            builder.append("<b><u>\uD83D\uDCA1\uD83D\uDCA1Заживлено</u></b>\n");
                            break;
                        case "м":
                            builder.append("<u>❓❓Можливо заживлено</u>\n");
                            break;
                    }
                } else {
                    switch (args[i] + args[i + 1]) {
                        case "вз":
                            builder.append("<u>❌\uD83D\uDCA1Викл. | <b>заживлено</b></u>\n");
                            break;
                        case "вм":
                            builder.append("<u>❌❓Викл. | можливо заживлено</u>\n");
                            break;
                        case "зв":
                            builder.append("<u>\uD83D\uDCA1❌<b>Заживлено</b> | відключено</u>\n");
                            break;
                        case "зм":
                            builder.append("<u>\uD83D\uDCA1❓<b>Заживлено</b> | можливо заживлено</u>\n");
                            break;
                        case "мз":
                            builder.append("<u>❓\uD83D\uDCA1Можливо заживлено | <b>заживлено</b></u>\n");
                            break;
                        case "мв":
                            builder.append("<u>❓❌Можливо заживлено | відключено</u>\n");
                            break;
                    }
                }
            } else {
                if (args[i].equals(args[i + 1])) {
                    switch (args[i]) {
                        case "в":
                            builder.append("❌❌Викл\n");
                            break;
                        case "з":
                            builder.append("<b>\uD83D\uDCA1\uD83D\uDCA1Заживлено</b>\n");
                            break;
                        case "м":
                            builder.append("❓❓Можливо заживлено\n");
                            break;
                    }
                } else {
                    switch (args[i] + args[i + 1]) {
                        case "вз":
                            builder.append("❌\uD83D\uDCA1Викл. | <b>заживлено</b>\n");
                            break;
                        case "вм":
                            builder.append("❌❓Викл. | можливо заживлено\n");
                            break;
                        case "зв":
                            builder.append("\uD83D\uDCA1❌<b>Заживлено</b> | відключено\n");
                            break;
                        case "зм":
                            builder.append("\uD83D\uDCA1❓<b>Заживлено</b> | можливо заживлено\n");
                            break;
                        case "мз":
                            builder.append("❓\uD83D\uDCA1Можливо заживлено | <b>заживлено</b>\n");
                            break;
                        case "мв":
                            builder.append("❓❌Можливо заживлено | відключено\n");
                            break;
                    }
                }
            }
        }
        return builder.append(lightSummary(newSchedule, previous)).toString();
    }

    public static String prepareCompactScheduleMessage(Group g, String newSchedule, String date, boolean newDay) {
        return prepareCompactScheduleMessage(g, newSchedule, date, newDay, null);
    }

    /**
     * @param previous schedule to compare the powered time with, or null for no comparison
     */
    public static String prepareCompactScheduleMessage(Group g, String newSchedule, String date, boolean newDay,
                                                       String previous) {
        StringBuilder builder = new StringBuilder();

        // Якщо весь день світло — окреме повідомлення
        if (newSchedule.chars().allMatch(c -> c == 'з')) {
            return (newDay || g.getOldShutdowns() == null
                    ? "Графік на <b>" + date + "</b>"
                    : "Зміни в графіку на <b>" + date + "</b>")
                    + " в групі <u>" + g.getGroupId() + "</u>\n"
                    + "💡 Світло буде <b>весь день</b>" + lightChange(newSchedule, previous);
        }
        builder.append(newDay || g.getOldShutdowns() == null
                ? "Графік на <b>" + date + "</b>"
                : "Зміни в графіку на <b>" + date + "</b>")
                .append(" в групі <u>")
                .append(g.getGroupId()).append("</u>\n");

        char prev = newSchedule.charAt(0);
        int startIndex = 0;

        for (int i = 1; i < newSchedule.length(); i++) {
            char current = newSchedule.charAt(i);
            if (current != prev) {
                builder.append(dates[startIndex])
                        .append("–")
                        .append(dates[i])
                        .append(" ")
                        .append(statusToText(prev))
                        .append("\n");
                startIndex = i;
                prev = current;
            }
        }

        builder.append(dates[startIndex])
                .append("–")
                .append(dates[48])
                .append(" ")
                .append(statusToText(prev))
                .append("\n");

        return builder.append(lightSummary(newSchedule, previous)).toString();
    }

    // total hours with power, counting "maybe powered" slots too, plus the change against `previous` if given
    private static String lightSummary(String schedule, String previous) {
        long powered = schedule.chars().filter(c -> c == 'з').count();
        long maybe = schedule.chars().filter(c -> c == 'м').count();
        String change = lightChange(schedule, previous);
        if (powered + maybe == 0) {
            return "\n❌ Світла не буде <b>весь день</b>" + change + "\n";
        }
        StringBuilder builder = new StringBuilder("\n💡 Світло буде: <b>")
                .append(formatSlots(powered + maybe)).append("</b>").append(change);
        if (maybe > 0) {
            // no second pair of brackets right after the change
            builder.append(change.isEmpty() ? " (з них можливо заживлено " : ", з них можливо заживлено ")
                    .append(formatSlots(maybe)).append(change.isEmpty() ? ")" : "");
        }
        return builder.append("\n").toString();
    }

    // " (+1 год)", " (−30 хв)", " (без змін)"; empty when there's no previous schedule
    private static String lightChange(String schedule, String previous) {
        if (previous == null) {
            return "";
        }
        long delta = lightSlots(schedule) - lightSlots(previous);
        if (delta == 0) {
            return " (без змін)";
        }
        return " (" + (delta > 0 ? "+" : "−") + formatSlots(Math.abs(delta)) + ")";
    }

    private static long lightSlots(String schedule) {
        return schedule.chars().filter(c -> c == 'з' || c == 'м').count();
    }

    // one slot is half an hour
    private static String formatSlots(long slots) {
        long hours = slots / 2;
        if (slots % 2 == 0) {
            return hours + " год";
        }
        return hours == 0 ? "30 хв" : hours + " год 30 хв";
    }

    private static String statusToText(char c) {
        switch (c) {
            case 'в': return "❌ Відключено";
            case 'з': return "\uD83D\uDCA1 Заживлено";
            case 'м': return "❓ Можливо заживлено";
            default: return "Невідомо";
        }
    }

    public static CompletableFuture<Message> sendMessageToUser(User user, String message) {
        return messageService.sendBulkMessage(user.getUserId(), message).whenComplete((result, e) -> {
            if (e != null && MainUtil.isBlockedByUser(e)) {
                unsubscribeBlockedUser(user.getUserId());
            }
        });
    }

    private static void unsubscribeBlockedUser(Long userId) {
        // reload instead of saving the caller's copy, which may be stale (e.g. compact mode toggled since)
        userRepo.findById(userId).filter(User::getSubscribed).ifPresent(user -> {
            user.setSubscribed(false);
            userRepo.save(user);
            sendToMe(getUserLink(user) + " - кинув бота в чс((");
        });
    }

    public static String getUserLink(User user) {
        return MainUtil.makeLink(user.getUserId(), user.getFirstname())
                + ((user.getUsername() == null) ? "" : " - @" + user.getUsername());
    }

    // every notification for the admin log chat goes through here: it is batched, see LogChat
    public static void sendToMe(String s) {
        LogChat.send(s);
    }
}
