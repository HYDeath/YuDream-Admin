package online.yudream.base.interfaces.exception;

import cn.dev33.satoken.exception.NotLoginException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import online.yudream.base.interfaces.common.RequestFailureContext;
import online.yudream.base.interfaces.common.Result;
import online.yudream.base.interfaces.common.ResultCode;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/**
 * 未登录 401：code 与默认文案不变，data.reason 区分原因——
 * BE_REPLACED（同账号在其他设备登录 / 被踢下线）、TOKEN_TIMEOUT（过期）、NOT_LOGIN（其他）。
 * 被顶下线时 message 改为明确文案，只看 message 的旧前端也能提示。
 * 优先级高于 {@link GlobalExceptionHandler}，后者的 NotLoginException 处理不再被使用。
 */
@Slf4j
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class NotLoginExceptionAdvice {

    static final String REPLACED_MESSAGE = "账号已在其他设备登录，本机已退出";

    @ExceptionHandler(NotLoginException.class)
    public ResponseEntity<Result<Map<String, String>>> handleNotLoginException(HttpServletRequest request,
                                                                               NotLoginException e) {
        RequestFailureContext.mark(request, e);
        log.warn("HTTP request failed: method={}, path={}, status=401, type={}, reason={}",
                request.getMethod(), request.getRequestURI(), e.getClass().getSimpleName(), e.getType());
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        if (accept != null && accept.contains(MediaType.TEXT_EVENT_STREAM_VALUE)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(notLoginResult(e.getType()));
    }

    static Result<Map<String, String>> notLoginResult(String type) {
        boolean replaced = NotLoginException.BE_REPLACED.equals(type) || NotLoginException.KICK_OUT.equals(type);
        String reason = replaced ? "BE_REPLACED"
                : NotLoginException.TOKEN_TIMEOUT.equals(type) ? "TOKEN_TIMEOUT" : "NOT_LOGIN";
        Result<Map<String, String>> result = Result.fail(ResultCode.UNAUTHORIZED.getCode(),
                replaced ? REPLACED_MESSAGE : ResultCode.UNAUTHORIZED.getMessage());
        result.setData(Map.of("reason", reason));
        return result;
    }
}
