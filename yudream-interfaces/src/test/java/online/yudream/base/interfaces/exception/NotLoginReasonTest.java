package online.yudream.base.interfaces.exception;

import cn.dev33.satoken.exception.NotLoginException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NotLoginReasonTest {

    @Test
    void replacedAndKickedSayLoggedInElsewhere() {
        for (String type : new String[]{NotLoginException.BE_REPLACED, NotLoginException.KICK_OUT}) {
            var r = NotLoginExceptionAdvice.notLoginResult(type);
            assertEquals(401, r.getCode());
            assertEquals("BE_REPLACED", r.getData().get("reason"));
            assertTrue(r.getMessage().contains("其他设备"));
        }
    }

    @Test
    void expiredAndMissingKeepTheStandardMessage() {
        var expired = NotLoginExceptionAdvice.notLoginResult(NotLoginException.TOKEN_TIMEOUT);
        assertEquals("TOKEN_TIMEOUT", expired.getData().get("reason"));
        assertEquals("未登录或登录已过期", expired.getMessage());
        assertEquals(401, expired.getCode());
        for (String type : new String[]{NotLoginException.NOT_TOKEN, NotLoginException.INVALID_TOKEN, null}) {
            var r = NotLoginExceptionAdvice.notLoginResult(type);
            assertEquals("NOT_LOGIN", r.getData().get("reason"));
            assertEquals("未登录或登录已过期", r.getMessage());
        }
    }
}
