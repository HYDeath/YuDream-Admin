package online.yudream.base.infra.system.security.service;

import cn.dev33.satoken.context.SaHolder;
import cn.dev33.satoken.context.model.SaRequest;
import cn.dev33.satoken.stp.StpUtil;
import cn.dev33.satoken.stp.parameter.SaLoginParameter;
import cn.dev33.satoken.stp.parameter.enums.SaReplacedRange;
import online.yudream.base.domain.system.security.service.LoginTokenGateway;
import org.springframework.stereotype.Service;

import java.util.Locale;

/**
 * 站点会话签发。按登录来源区分 Sa-Token 设备类型：
 * <ul>
 *   <li>{@code web}（默认：官网 / 管理后台）——同一账号只保留一个会话，新登录把旧网页会话顶下线（BE_REPLACED）；</li>
 *   <li>{@code launcher}（请求带 {@code client=launcher} 参数或 {@code X-YMCL-Client: launcher} 头）——启动器会话，
 *       不受网页登录影响，也不顶掉网页会话；</li>
 *   <li>{@code impersonate} / {@code oauth}——管理员模拟登录与 OAuth 换取的站点令牌，同样不影响用户本人的网页会话。</li>
 * </ul>
 * client 提示无需鉴权：它只决定新登录会顶掉调用者自己账号的哪一类会话。
 */
@Service
public class SaTokenLoginTokenGateway implements LoginTokenGateway {

    public static final String DEVICE_WEB = "web";
    public static final String DEVICE_LAUNCHER = "launcher";
    public static final String DEVICE_IMPERSONATE = "impersonate";
    public static final String DEVICE_OAUTH = "oauth";
    static final String CLIENT_HEADER = "X-YMCL-Client";

    @Override
    public String issueAccessToken(Long userId, Long timeoutSeconds) {
        StpUtil.login(userId, loginParameter(currentDevice(), timeoutSeconds));
        return StpUtil.getTokenValue();
    }

    @Override
    public String tokenName() {
        return StpUtil.getTokenName();
    }

    static SaLoginParameter loginParameter(String device, Long timeoutSeconds) {
        SaLoginParameter parameter = new SaLoginParameter().setDeviceType(device);
        if (timeoutSeconds != null && timeoutSeconds > 0) {
            parameter.setTimeout(timeoutSeconds);
        }
        if (DEVICE_WEB.equals(device)) {
            parameter.setIsConcurrent(false).setReplacedRange(SaReplacedRange.CURR_DEVICE_TYPE);
        }
        return parameter;
    }

    private static String currentDevice() {
        try {
            SaRequest request = SaHolder.getRequest();
            return deviceFor(request.getParam("client"), request.getHeader(CLIENT_HEADER), request.getRequestPath());
        } catch (RuntimeException noHttpContext) {
            return DEVICE_WEB;
        }
    }

    static String deviceFor(String clientParam, String clientHeader, String path) {
        String client = clientParam != null && !clientParam.isBlank() ? clientParam : clientHeader;
        if (client != null && DEVICE_LAUNCHER.equals(client.trim().toLowerCase(Locale.ROOT))) {
            return DEVICE_LAUNCHER;
        }
        if (path != null) {
            if (path.endsWith("/impersonate")) return DEVICE_IMPERSONATE;
            if (path.endsWith("/satoken/exchange")) return DEVICE_OAUTH;
        }
        return DEVICE_WEB;
    }
}
