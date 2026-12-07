# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

A Telegram bot (Spring Boot 2.7, long polling, `telegrambots-spring-boot-starter` 6.3) that scrapes power-outage schedules for Chernivtsi from `https://oblenergo.cv.ua/shutdowns/` (today) and `/shutdowns/?next` (the next day) and pushes them to subscribed users per outage group (1–12). All user-facing text is Ukrainian and sent with HTML parse mode.

The git root is `D:\server`, a multi-project repo: this bot lives in `oblenergoBot/`, next to a separate `Caller/` bot. The root `docker-compose.yml` only runs `Caller`. This bot has its own `docker-compose.yml` with its own Postgres.

## Build and run

There is no Maven wrapper in this project. Use a system `mvn`.

```bash
mvn clean package -DskipTests
```

- Build with JDK 11–17. The Dockerfile uses Temurin 17. JDK 21 fails at compile time because Spring Boot 2.7.5 pins Lombok 1.18.24 (`NoSuchFieldError ... JCImport qualid`). On this machine, set `JAVA_HOME` to `C:\Program Files\Eclipse Adoptium\jdk-17`.
- There are no tests: `src/test` doesn't exist, although `spring-boot-starter-test` is declared.
- The app won't start without `BOT_TOKEN`, `BOT_USERNAME`, `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` and `SPRING_DATASOURCE_PASSWORD`. None of them has a default in `application.properties`.
- Deploy: run `docker compose up -d --build` from this directory (needs Compose v2, because of `depends_on: condition: service_healthy`). The `.env` file must define `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, `OBLENERGO_TOKEN` and `OBLENERGO_USERNAME`. Compose passes the last two to the app as `BOT_TOKEN` and `BOT_USERNAME`. Don't reuse `CALLER_TOKEN`: that belongs to the sibling `Caller` bot.
- Telegram allows only one long-polling consumer per token. A local run with the production token conflicts with the deployed bot and sends real messages to real subscribers.
- The schema comes from Hibernate `ddl-auto=update`. There are no migrations.

## Architecture

**Wiring is mostly manual, not Spring DI.** `CallerBot` (the `@Component` bot) builds the object graph in its constructor:
- `CallerBot` creates `MessageServiceImpl(this)`, then `CommandContainer`.
- `CommandContainer` instantiates every command with `new`. It also runs `new ScheduleUtil(...)` only for its side effect: that call fills `ScheduleUtil`'s **static** repo and service fields. `ScheduleUtil` is a static utility, and its static methods only work after `CallerBot` has been constructed.
- The constructor seeds the database when tables are empty: a stub user with id `-1`, and 12 `Group` rows whose `shutdowns` is `"з"` repeated 48 times. The `@Bean void fillData()` method is a startup hack that backfills `compact = null` to `false`.

**The scheduler lives in `StartCommand`.** `StartCommand` is a Spring `@Component` (it has an `@Autowired` constructor taking `CallerBot`) and holds the `@Scheduled(fixedDelay = 5 s)` job that calls `ScheduleUtil.checkIfDue()`. That means two `StartCommand` instances exist:
- one created by `CommandContainer`, which handles `/start`;
- the Spring bean, which runs the scheduler.

The scheduler only ticks every 5 s and calls `ScheduleUtil.checkIfDue`, which decides whether a check is due:
- **Interval:** about once a minute, at a random moment within ±15 s, so the site sees one visitor at a low, irregular rate.
- **Backoff:** while the site fails, the interval doubles after every failed check, up to 15 min. A failure is an IOException, a non-200 answer, or a page with neither a schedule nor the emergency banner. A `Retry-After` header is respected.
- **Admin alerts:** the log chat hears about it after 5 failed checks in a row, and again when the site recovers.
- **Session:** all requests go through one jsoup session, so the site's cookies (Cloudflare's included) are kept between checks.
- **Two pages:** every check fetches `/shutdowns/`. Only if that page links to `?next` (`a[href*=?next]`, present once the next day's schedule is out) does it fetch `?next` too, 1–3 s later, the way a visitor would follow the link. If `?next` fails or is malformed, today's changes are still processed, but the check counts as failed for the backoff.
- **No cheaper check:** the site (Cloudflare in front of PHP) sends no `ETag`, `Last-Modified` or `Cache-Control`, so conditional requests can't replace a full fetch.

`/refresh` (admin-only) triggers a scrape on demand through `checkForSchedule`, ignoring the interval. `checkForSchedule` is `synchronized`, so the two can't broadcast the same change twice. The scraper parses and validates all 12 groups (`[взм]{48}`) before saving anything. If one group's string is malformed, the whole check is skipped. That prevents a partial save, where some groups are updated in the DB but never announced.

**Update routing (`CallerBot.onUpdateReceived`):**
- Only text messages in **private** chats are dispatched. A text of just 1–3 digits goes to `GroupScheduleCommand`. Any other text that doesn't start with `/` goes to `FeedbackCommand`. Both are described below. For commands, `CommandContainer.retrieveCommand` matches on the first token before a space or `@`. Unknown commands go to the no-op `UnknownCommand`.
- Callback queries are answered right away, which stops the spinner on the pressed button. Each one is either `"TOGGLE_MODE"` (switches the user between compact and detailed messages) or a group number (toggles the subscription). Both edit the original message, re-rendering the keyboard from `MainUtil.prepareKeyboard`. `/start` and both callbacks share the message text `MainUtil.GROUP_SELECTION_TEXT`.

**Feedback (`FeedbackCommand`).** The `/start` menu (`GROUP_SELECTION_TEXT`) has one line inviting ideas and questions. That line is the only place the invitation appears: it's deliberately never added to schedules or broadcasts.
- **User → admin:** any non-command text is sent to the admin's private chat (not the log chat). It starts with `💬 #id<userId>`, then the sender's link and their subscribed groups. The hashtag lets the admin tap it to see the whole conversation.
- **Confirmation:** the user gets "передано" once per burst, i.e. for the first message after a 2-minute pause. If the forward fails, they're told so.
- **Limit:** at most 10 forwarded messages per user per 10 minutes. The 11th gets one "забагато" notice; the rest are dropped quietly. The counters are in memory.
- **Admin → user:** the admin replies (Telegram "Reply") to a forwarded message. The target id is read only from the leading `💬 #id`, and only on messages sent by the bot, so a name containing `#id…` can't redirect a reply. The admin then gets ✅ or ❌, with blocked users reported separately. Admin text that isn't such a reply gets a hint.
- **Text only:** photos, stickers and voice messages aren't dispatched at all. Texts are cut to 3900 characters to leave room for the header.

**Group lookup (`GroupScheduleCommand`).** A message that is just a group number gets that group's current schedule, without subscribing.
- **Format:** `ScheduleUtil.currentScheduleMessages`, the same as the subscription message. It shows today's schedule, plus the next day's once the site has it, in the user's chosen format (compact or detailed). Both days fit in one message. There's no comparison.
- **Edge cases:** numbers outside 1–12 get a hint. During emergency outages the reply is `EMERGENCY_TEXT`.
- **Warning:** a user who doesn't get updates for that group (it isn't one of their groups, or they ran `/stop`) is told so once, in a line under the schedule. `User.notSubscribedWarningShown` records that. A null value, which is what rows from before the column have, counts as not shown yet.
- **Missing users** are created unsubscribed, the same way `/stop` does it.
- **Admin replies:** when the admin answers a forwarded feedback message with just a number, it's handed to `FeedbackCommand` as a reply instead of being treated as a lookup.

**Schedule data model.** A group's schedule is a 48-character string, one character per 30-minute slot:
- `з` means powered;
- `в` means off;
- `м` means maybe powered.

The scraper builds it like this:
1. It reads the date from `#gsv > ul > p`.
2. It reads each group's string from `div#inf{N}`, strips spaces, and replaces `"мз"` with `"м"`.

**Two days are tracked separately.** Before this, the bot read only `?next`, and once the next day was out it stopped seeing changes to today's schedule. Now the DB keeps two slots:
- **Today:** `Group.shutdowns`, with its date in `CurrentDate.date`.
- **The next day:** `Group.nextShutdowns`, with its date in `CurrentDate.nextDate`. Both are null while the site has no next day.
- `CurrentDate` is the single row of table `current_data`. `ScheduleUtil.applyPages` handles each check:
  - **Midnight:** when today's page shows the stored next date, the next slot moves into today's, silently. Users already have it.
  - **Migration:** when the stored date is after today's page and there's no next slot, the data came from the old `?next`-only version. That data becomes the next slot, and today's page goes into today's slot, silently.
  - **Changes:** a group counts as changed for a day when that day's date is new (resend all groups, "Графік на") or when its string differs from the stored slot.
  - **Stale next day:** if today's date is new and a stored next day is older (the bot was down), the stored next day is dropped.
  - **Fallback:** a `?next` page whose date isn't after today's (the site showing today again) is ignored. Dates are parsed as `dd.MM.yyyy` (`isAfter`); an unparseable date counts as later.
  - **Saving:** everything is saved together, and only when something changed.

`Group.oldShutdowns` is `@Transient` and holds the previous string only so `prepareScheduleMessage` can underline the hours that changed. It compares both half-hour slots of each hour. `prepareCompactScheduleMessage` instead collapses runs of the same status.

Both formatters pick their header by checking `oldShutdowns == null`: "Графік на" when it's null, "Зміни в графіку на" when it isn't. So neither formatter may write to `oldShutdowns`. The broadcast passes them a throwaway `Group` per day and group (`new Group(id)` plus `oldShutdowns`), not the entity, because the formatters only read the id and `oldShutdowns`.

**Broadcasting changes goes per user, not per group.**
1. `broadcast` builds each updated day-and-group's detailed and compact text once.
2. It loads all subscribed users together with their groups in a single query (`UserRepo.findSubscribedWithGroups`).
3. Each user gets the texts for their updated groups: today's first, then the next day's, each in group-number order. A user subscribed to fewer than 4 groups (`ScheduleUtil.JOIN_FROM_GROUPS`) gets one message per group. Everyone else gets them packed into as few messages as fit Telegram's 4096-character limit. The limit counts visible text, not HTML tags. `MainUtil.joinWithinLimit` never splits a group between messages.

Both formatters end with a summary of the powered hours (`lightSummary`), counting "maybe powered" slots too. In broadcasts the summary line also shows the change in brackets (`lightChange`), e.g. "💡 Світло буде: 14 год (+1 год), з них можливо заживлено 2 год", "(−30 хв)" or "(без змін)". The change uses the same count as the summary.
- **What it compares with:** within a day, the group's previous version of that day. A newly published next day is compared with today's schedule. A new today, after the bot was down, is compared with the latest day it knew.
- **When it's left out:** after emergency outages, because that schedule may be days old. Also left out when the schedule is shown on request (subscription, lookup by number), which uses the 4-argument formatter overloads. Without a change, the maybe-powered part keeps its own brackets.

At worst a group takes ~1300 characters in detailed format and ~1520 in compact, so at least 3 detailed or 2 compact groups always fit. Real schedules usually fit 5 detailed groups, or all 12 compact ones, in one message. The admin report is one message per broadcast, not one per group, e.g. "з графіками груп 1, 2 на 07.12.2026; 2 на 08.12.2026". It gives the time in seconds and splits undelivered messages into blocked users (403) and other errors.

**Priorities.** `User.priority` decides who gets broadcasts first: lower goes first. The default is 100, and the admin gets 0.
- Every broadcast query orders its recipients by priority: schedules (`findSubscribedWithGroups`), the emergency notice, and `/say`. The sender dispatches bulk messages in the order they were queued, so priority order is delivery order.
- The new column arrives empty on existing rows (`ddl-auto`). `CallerBot.fillData` then gives the admin 0 and everyone else 100. It only fills rows where the priority is null, so values set with `/priority` survive restarts.
- `/priority <id> <priority>` (admin only) sets a user's priority, and `/priority <id>` shows it. Negative values work too.

**Emergency outages (екстрені відключення).** During emergency outages the site drops the schedule block (`#gsv`, `div#inf*`). In its place it shows an `article.wrap_article_v2_emergency` banner, which is only an image. `ScheduleUtil.processPages` checks today's page for that banner before anything else, and then doesn't fetch `?next`. The state is stored in `CurrentDate.emergency`, the same single row as the date, so restarts don't announce it again.
- **Start:** the emergency flag goes from false to true, and `EMERGENCY_TEXT` goes to every subscribed user who has at least one group. Later checks with the banner still on the page send nothing.
- **End:** only once a schedule passes validation. All groups are resent for both days, as on a new day. Each user's first message starts with an "Екстрені відключення скасовано" line. It's a prefix rather than a separate message, so it can't arrive after the schedule.
- **Fresh DB during an emergency:** the state row is created with `date = null`. The date is filled in when the schedule comes back.
- **Subscribing during an emergency:** `CallerBot` sends `EMERGENCY_TEXT` instead of the stored, no-longer-valid schedule.

**Persistence quirks:**
- The `User`↔`Group` many-to-many is owned by `Group.users` (join table `group_users`). Save the `Group` to persist a subscription change; saving only the `User` won't do it.
- `hibernate.enable_lazy_load_no_trans=true` is relied on: lazy collections such as `user.getGroups()` are read outside transactions all over the code.
- `User.firstname` is stripped of `<` and `>` because it is interpolated into HTML messages.

**Sending (`TelegramSender`).** Every `MessageService` call queues work on the bot's single `TelegramSender` (`CallerBot.getSender()`) and returns immediately. `getFile` and `sendPhoto` are the exceptions: they still use the library's `bot.execute`. The library's own async path is too slow for broadcasts: one thread and 2 HTTP connections. So the sender POSTs Bot API methods itself through `java.net.http.HttpClient`, reusing the library's Jackson serialization and `deserializeResponse`.
- **Rate limit:** one dispatcher thread starts requests evenly spaced, with a hard cap of 30 starts in any 1-second window. Up to 30 requests can be waiting on Telegram at once.
  - **Slow start:** the first second after 2 s of idle runs at 15/s. Fresh connections delay the first requests, which then reach Telegram bunched with the next ones, so a full-rate start goes over the limit.
- **Group chats** (negative ids) get at most one message every 3 s, because Telegram allows a bot about 20 a minute in a group.
- **Priority:** non-bulk calls always go before queued bulk calls. Broadcasts must use `sendBulkMessage`, which `ScheduleUtil.sendMessageToUser` already does; otherwise replies and button edits wait behind the whole broadcast.
- **429:** up to 20 tries, counted separately from other failures, because 429 means "later", not "failed".
  - A 429 from one chat holds back only that chat, for `retry_after`.
  - 429s from 3 different chats within 2 s mean the whole bot is over Telegram's limit. Every send then pauses for `retry_after`, and the rate ceiling drops to 80% of the rate that triggered the flood. The lower ceiling holds until 10 min pass without another flood.
  - Pausing the whole bot on any single 429 used to stall entire broadcasts behind the admin log group.
- **Other failures:** at most 5 attempts in total.
  - 5xx, unreadable responses and network errors: exponential backoff (1 s, 2 s, 4 s, 8 s). The library reports an unreadable response with error code `0`.
  - Any other 4xx (403, 400 "chat not found", bad HTML, …): fails immediately.
- `CallerBot.answerCallback` still uses the library's `executeAsync`, because callback answers aren't messages.

**Blocked users.** Errors arrive as a failed future; nothing is thrown, so a `try/catch` around a send never sees them. `MessageServiceImpl` logs every final failure.
- Send to users through `ScheduleUtil.sendMessageToUser`. When the error is a 403 (`MainUtil.isBlockedByUser`), it reloads the user, sets `subscribed = false`, saves, and notifies the log chat.
- Escape user-supplied text with `MainUtil.escapeHtml` before putting it in a message; `makeLink` already escapes names.

**Hardcoded IDs.** These values are repeated across several classes; grep for them before changing one.
- Admin user `731921794` is the only user allowed to run `/stats`, `/say`, `/refresh` and `/priority`. `/say` broadcasts to everyone subscribed. Newer code uses `MainUtil.ADMIN_ID`; older commands still have the number as a literal or as their own `MY_ID` constant.
- The log chat is `-4592105386` (`LogChat.CHAT_ID`), a group. It receives subscribe/unsubscribe events, blocked users and delivery reports.
  - Always post through `ScheduleUtil.sendToMe`. `LogChat` collects the lines and posts them together every 5 s.
  - Never send to the log chat directly. One message per event is what flooded the group's ~20/min limit during broadcasts.
- The group count is `CallerBot.GROUPS_NUMBER`, which is 12.
