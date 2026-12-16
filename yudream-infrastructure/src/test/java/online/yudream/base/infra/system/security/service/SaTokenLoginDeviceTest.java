package online.yudream.base.infra.system.security.service;

import cn.dev33.satoken.stp.parameter.SaLoginParameter;
import cn.dev33.satoken.stp.parameter.enums.SaReplacedRange;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SaTokenLoginDeviceTest {

    @Test
    void browserLoginsAreWebSessions() {
        assertEquals("web", SaTokenLoginTokenGateway.deviceFor(null, null, "/api/user/login"));
        assertEquals("web", SaTokenLoginTokenGateway.deviceFor("", " ", "/api/external-login/callback"));
        assertEquals("web", SaTokenLoginTokenGateway.deviceFor("website", null, "/api/user/qq-register"));
    }

    @Test
    void launcherHintByParameterOrHeader() {
        assertEquals("launcher", SaTokenLoginTokenGateway.deviceFor("launcher", null, "/api/external-login/callback"));
        assertEquals("launcher", SaTokenLoginTokenGateway.deviceFor(null, "Launcher", "/api/user/login"));
        assertEquals("launcher", SaTokenLoginTokenGateway.deviceFor(" LAUNCHER ", null, "/api/user/login"));
    }

    @Test
    void impersonationAndOAuthGetTheirOwnDevices() {
        assertEquals("impersonate", SaTokenLoginTokenGateway.deviceFor(null, null, "/api/system/users/42/impersonate"));
        assertEquals("oauth", SaTokenLoginTokenGateway.deviceFor(null, null, "/api/oauth/satoken/exchange"));
    }

    @Test
    void onlyWebLoginsReplaceEarlierSessions() {
        SaLoginParameter web = SaTokenLoginTokenGateway.loginParameter("web", null);
        assertEquals("web", web.getDeviceType());
        assertEquals(Boolean.FALSE, web.getIsConcurrent());
        assertEquals(SaReplacedRange.CURR_DEVICE_TYPE, web.getReplacedRange());

        SaLoginParameter launcher = SaTokenLoginTokenGateway.loginParameter("launcher", 7200L);
        assertEquals("launcher", launcher.getDeviceType());
        assertNotEquals(Boolean.FALSE, launcher.getIsConcurrent(), "launcher keeps the global concurrent setting");
        assertEquals(7200L, launcher.getTimeout());
    }
}
