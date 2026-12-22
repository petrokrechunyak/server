package com.alphabetas.bot.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * When a group becomes a supergroup, Telegram gives it a new id. The chat id is a part of
 * the users' primary key, so Hibernate can't change it: the rows are moved with plain SQL.
 * If the new chat already has some data, it wins over the old one.
 */
@Slf4j
@Component
public class ChatMigrator {

    private static final String[] MOVE = {
            "INSERT INTO caller_chats (id, title, member_count, all_messages, caller_calls, simple_calls) "
                    + "SELECT :new, title, member_count, all_messages, caller_calls, simple_calls "
                    + "FROM caller_chats WHERE id = :old ON CONFLICT DO NOTHING",
            "INSERT INTO caller_users (caller_chat_id, caller_user_id, firstname, username, role, present_from) "
                    + "SELECT :new, caller_user_id, firstname, username, role, present_from "
                    + "FROM caller_users WHERE caller_chat_id = :old ON CONFLICT DO NOTHING",

            "DELETE FROM caller_names o WHERE caller_chat_id = :old AND EXISTS (SELECT 1 FROM caller_names n "
                    + "WHERE n.caller_chat_id = :new AND lower(n.name) = lower(o.name))",
            "UPDATE caller_names SET caller_chat_id = :new WHERE caller_chat_id = :old",

            "DELETE FROM users_group_names WHERE group_name_id IN (SELECT o.id FROM group_names o "
                    + "JOIN group_names n ON lower(n.name) = lower(o.name) WHERE o.chat_id = :old AND n.chat_id = :new)",
            "DELETE FROM group_names o WHERE chat_id = :old AND EXISTS (SELECT 1 FROM group_names n "
                    + "WHERE n.chat_id = :new AND lower(n.name) = lower(o.name))",
            // Hibernate matched the composite key the other way round here: user_id holds the chat id
            // and chat_id holds the user id. A group's id is negative, so it can't be mixed up with a user's.
            "UPDATE users_group_names SET user_id = :new WHERE user_id = :old",
            "UPDATE users_group_names SET chat_id = :new WHERE chat_id = :old",
            "UPDATE group_names SET chat_id = :new WHERE chat_id = :old",

            "DELETE FROM message_count o WHERE caller_chat_id = :old AND EXISTS (SELECT 1 FROM message_count n "
                    + "WHERE n.caller_chat_id = :new AND n.caller_user_id = o.caller_user_id AND n.start_time = o.start_time)",
            "UPDATE message_count SET caller_chat_id = :new WHERE caller_chat_id = :old",
            "DELETE FROM stats_count o WHERE caller_chat_id = :old AND EXISTS (SELECT 1 FROM stats_count n "
                    + "WHERE n.caller_chat_id = :new AND n.caller_user_id = o.caller_user_id "
                    + "AND n.day = o.day AND n.year = o.year AND n.count_type = o.count_type)",
            "UPDATE stats_count SET caller_chat_id = :new WHERE caller_chat_id = :old",

            "DELETE FROM marriages o WHERE chat_id = :old AND EXISTS (SELECT 1 FROM marriages n WHERE n.chat_id = :new "
                    + "AND (n.user1_id IN (o.user1_id, o.user2_id) OR n.user2_id IN (o.user1_id, o.user2_id)))",
            "UPDATE marriages SET chat_id = :new WHERE chat_id = :old",

            "INSERT INTO caller_chat_configs (chat_id, name_limit, rp_enabled, aggression_enabled, allow_space, allow_adult) "
                    + "SELECT :new, name_limit, rp_enabled, aggression_enabled, allow_space, allow_adult "
                    + "FROM caller_chat_configs WHERE chat_id = :old ON CONFLICT DO NOTHING",
            "INSERT INTO blocked_names (chat, blocked_names) SELECT :new, blocked_names "
                    + "FROM blocked_names WHERE chat = :old ON CONFLICT DO NOTHING",
            "DELETE FROM blocked_names WHERE chat = :old",
            "DELETE FROM caller_chat_configs WHERE chat_id = :old",
            "INSERT INTO premium_chats (chat_id, active_to, is_premium_active) "
                    + "SELECT :new, active_to, is_premium_active FROM premium_chats WHERE chat_id = :old ON CONFLICT DO NOTHING",
            "DELETE FROM premium_chats WHERE chat_id = :old",

            "DELETE FROM caller_users WHERE caller_chat_id = :old",
    };

    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    @Autowired
    public ChatMigrator(NamedParameterJdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public void migrate(Long oldId, Long newId) {
        MapSqlParameterSource ids = new MapSqlParameterSource("old", oldId).addValue("new", newId);
        transaction.executeWithoutResult(status -> {
            for (String sql : MOVE) {
                jdbc.update(sql, ids);
            }
        });
        log.info("Chat {} moved to {}", oldId, newId);

        // Separately, because tables of the removed games may still refer to the old chat
        try {
            jdbc.update("DELETE FROM caller_chats WHERE id = :old", ids);
        } catch (DataAccessException e) {
            log.warn("Can't delete old chat {}: {}", oldId, e.getMessage());
        }
    }
}
