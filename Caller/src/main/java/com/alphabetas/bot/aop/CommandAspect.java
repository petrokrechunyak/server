package com.alphabetas.bot.aop;

import com.alphabetas.bot.commands.NoCommand;
import com.alphabetas.bot.model.CallerChat;
import com.alphabetas.bot.model.enums.CallerRoles;
import com.alphabetas.bot.model.CallerUser;
import com.alphabetas.bot.service.ChatService;
import com.alphabetas.bot.service.MessageService;
import com.alphabetas.bot.service.UserService;
import com.alphabetas.bot.service.impl.MessageServiceImpl;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.objects.Update;

import static com.alphabetas.bot.model.enums.ReturnCodesEnum.NOT_ENOUGH_RIGHTS;
import static com.alphabetas.bot.model.enums.ReturnCodesEnum.UNKNOWN_COMMAND;

@Slf4j
@Aspect
@Component
public class CommandAspect {

    @Autowired
    private UserService userService;

    @Autowired
    private ChatService chatService;

    // Command.execute returns int, so the pointcut must match int (a "void" pointcut never applied to commands
    // and matched the callbacks instead, where update.getMessage() is null).
    @Pointcut("execution(public int com.alphabetas.bot.commands.Command+.execute(org.telegram.telegrambots.meta.api.objects.Update))")
    public void commandsExecution(){}

    @Around("commandsExecution()")
    public Object beforeCommandsExecution(ProceedingJoinPoint joinPoint) {
        Update update = (Update)joinPoint.getArgs()[0];
        CallerChat chat = chatService.getByUpdate(update);
        CallerUser user = userService.getByUserIdAndCallerChat(update.getMessage().getFrom().getId(), chat);
        String msgText = update.getMessage().getText();
        MessageService messageService = new MessageServiceImpl(update);

        // plain messages that just start with "!" are not commands and must not be restricted
        boolean adminCommand = msgText != null && msgText.startsWith("!") && !(joinPoint.getTarget() instanceof NoCommand);
        if (adminCommand && !isAdmin(user)) {
            messageService.sendMessage("Команди, які починаються з \"!\", можуть використовувати лише адміністратори чату");
            return NOT_ENOUGH_RIGHTS.getReturnCode();
        }

        Object result;
        try {
            result = joinPoint.proceed();
        } catch (Throwable e) {
            log.error(ExceptionUtils.getStackTrace(e));
            messageService.sendErrorMessage(e, update);
            return UNKNOWN_COMMAND.getReturnCode();
        }

        log.info(joinPoint.getTarget().getClass().getSimpleName() + " finished with code " + result);
        log.info("==========================");
        return result;
    }

    private static boolean isAdmin(CallerUser user) {
        return user != null && user.getRole() != null
                && user.getRole().getRoleNumber() > CallerRoles.MEMBER.getRoleNumber();
    }

}
