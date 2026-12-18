package online.yudream.base.infra.platform.milky.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import online.yudream.base.domain.platform.milky.event.MilkyEventPublished;
import online.yudream.base.domain.platform.milky.model.MilkyModels;
import online.yudream.base.domain.platform.milky.model.OfficialQqBotEventCatalog;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MilkyEventSystemLoggerTest {

    @Test
    void logsSubscribedEventsWithCategoryModule() {
        Logger logger = (Logger) LoggerFactory.getLogger(MilkyEventSystemLogger.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("native_type", "GROUP_MESSAGE_CREATE");
            data.put("message_scene", "group");
            data.put("peer_id", "group-1");
            data.put("sender_id", "user-1");
            data.put("message_seq", "msg-1");
            data.put("mention_self", true);
            data.put("raw_message", "你好机器人");
            new MilkyEventSystemLogger().onEvent(new MilkyEventPublished(88L,
                    new MilkyModels.Event(1L, "bot", "message_receive", data)));
            ILoggingEvent event = appender.list.getFirst();
            assertEquals(Level.INFO, event.getLevel());
            assertEquals("QQ 群消息", event.getMDCPropertyMap().get(MilkyEventSystemLogger.LOG_MODULE_MDC));
            assertTrue(event.getFormattedMessage().contains("GROUP_MESSAGE_CREATE"));
            assertTrue(event.getFormattedMessage().contains("群普通消息"));
            assertTrue(event.getFormattedMessage().contains("你好机器人"));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void unknownEventsStillStayUnderQqModules() {
        Logger logger = (Logger) LoggerFactory.getLogger(MilkyEventSystemLogger.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            new MilkyEventSystemLogger().onEvent(new MilkyEventPublished(1L,
                    new MilkyModels.Event(1L, "bot", "forum_thread_create",
                            Map.of("native_type", "FORUM_THREAD_CREATE", "guild_id", "g1"))));
            ILoggingEvent event = appender.list.getFirst();
            assertEquals(OfficialQqBotEventCatalog.CATEGORY_FORUM,
                    event.getMDCPropertyMap().get(MilkyEventSystemLogger.LOG_MODULE_MDC));
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void previewTruncatesLongContent() {
        assertEquals("-", MilkyEventSystemLogger.preview("  "));
        assertEquals("hello", MilkyEventSystemLogger.preview("hello"));
        String longText = "x".repeat(90);
        assertEquals("x".repeat(80) + "...", MilkyEventSystemLogger.preview(longText));
    }

    @Test
    void contentReadsSegmentsWhenRawMessageMissing() {
        assertEquals("abc", MilkyEventSystemLogger.content(Map.of(
                "segments", List.of(Map.of("type", "text", "data", Map.of("text", "abc"))))));
    }

    /** 群里会出现官网一次性验证码：独立的 6 位数字不落日志，更长的号码不受影响。 */
    @Test
    void standaloneSixDigitCodesNeverReachTheLog() {
        assertEquals("绑定 ****** 谢谢", MilkyEventSystemLogger.preview("绑定 604827 谢谢"));
        assertEquals("绑定******", MilkyEventSystemLogger.preview("绑定604827"));
        assertEquals("******", MilkyEventSystemLogger.preview("６０４８２７"));
        assertEquals("13604827000 12345", MilkyEventSystemLogger.preview("13604827000 12345"));
    }

    @Test
    void hidesLinkCodesAndJoinRequestIds() {
        assertEquals("绑定 ******", MilkyEventSystemLogger.preview("绑定 4821"));
        assertEquals("绑定******吧", MilkyEventSystemLogger.preview("绑定４８２１吧"));
        assertEquals("第 12 天", MilkyEventSystemLogger.preview("第 12 天"));
        assertEquals("…cdef12", MilkyEventSystemLogger.sequence(Map.of("native_type", "GROUP_JOIN_REQUEST", "message_seq", "90ab34cdef12")));
        assertEquals("ROBOT1.0_abc", MilkyEventSystemLogger.sequence(Map.of("native_type", "GROUP_MESSAGE_CREATE", "msg_id", "ROBOT1.0_abc")));
    }
}
