package online.yudream.base.interfaces.system.user.controller;

import cn.dev33.satoken.stp.StpUtil;
import online.yudream.base.interfaces.common.Result;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 站点会话：注销当前令牌（只结束本次登录，不影响同账号的启动器等其他会话）。 */
@RestController
@RequestMapping("/api/user")
public class UserSessionController {

    /** 幂等：令牌缺失、已过期或已被顶下线时同样返回成功，前端随后清理本地会话即可。 */
    @PostMapping("/logout")
    public Result<Void> logout() {
        String token = StpUtil.getTokenValue();
        if (token != null && !token.isBlank()) {
            StpUtil.logoutByTokenValue(token);
        }
        return Result.ok();
    }
}
