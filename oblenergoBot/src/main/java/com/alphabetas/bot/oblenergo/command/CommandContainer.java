package com.alphabetas.bot.oblenergo.command;

import com.alphabetas.bot.oblenergo.repo.CurrentDateRepo;
import com.alphabetas.bot.oblenergo.repo.GroupRepo;
import com.alphabetas.bot.oblenergo.service.MessageService;
import com.alphabetas.bot.oblenergo.repo.UserRepo;
import com.alphabetas.bot.oblenergo.utils.ScheduleUtil;

import java.util.HashMap;
import java.util.Map;

public class CommandContainer {
    private final Map<String, Command> commands;
    private final MessageService messageService;

    // All Commands
    Command start, stop, unknown, stats, say, refresh, support, priority, groupSchedule;
    FeedbackCommand feedback;

    public CommandContainer(MessageService messageService, UserRepo userRepo, GroupRepo groupRepo, CurrentDateRepo currentDateRepo) {
        this.commands = new HashMap<>();
        this.messageService = messageService;

        start = new StartCommand(messageService, userRepo);
        stop = new StopCommand(messageService, userRepo);
        stats = new StatsCommand(messageService, userRepo);
        say = new SayCommand(messageService, userRepo);
        refresh = new RefreshCommand(messageService, userRepo, groupRepo);
        unknown = new UnknownCommand();
        support = new SupportCommand(messageService);
        priority = new PriorityCommand(messageService, userRepo);
        feedback = new FeedbackCommand(messageService, userRepo);
        groupSchedule = new GroupScheduleCommand(messageService, userRepo, groupRepo, feedback);

        new ScheduleUtil(messageService, userRepo, groupRepo,  currentDateRepo);

        commands.put("/start", start);
        commands.put("/stop", stop);
        commands.put("/stats", stats);
        commands.put("/say", say);
        commands.put("/refresh", refresh);
        commands.put("/support", support);
        commands.put("/priority", priority);
    }

    public Command retrieveCommand(String command){
        // just a number: that group's schedule
        if (GroupScheduleCommand.matches(command)) {
            return groupSchedule;
        }
        // anything else that isn't a command is an idea or a question for the admin
        if (!command.trim().startsWith("/")) {
            return feedback;
        }
        // \s so "/say\ntext" works; split returns an empty array for input like "@"
        String[] parts = command.trim().split("[\\s@]");
        return parts.length == 0 ? unknown : commands.getOrDefault(parts[0].toLowerCase(), unknown);
    }

}
