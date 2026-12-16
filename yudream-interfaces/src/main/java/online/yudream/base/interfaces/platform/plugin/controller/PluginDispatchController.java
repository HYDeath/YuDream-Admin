package online.yudream.base.interfaces.platform.plugin.controller;

import cn.dev33.satoken.stp.StpUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.RequiredArgsConstructor;
import online.yudream.base.application.platform.plugin.dto.PluginHttpDispatchDTO;
import online.yudream.base.application.platform.plugin.service.PluginAppService;
import online.yudream.base.application.system.user.service.PermissionAppService;
import online.yudream.base.interfaces.common.Result;
import online.yudream.base.interfaces.platform.plugin.assembler.PluginStreamingHttpWebSupport;
import online.yudream.base.interfaces.platform.plugin.assembler.PluginWebAssembler;
import online.yudream.base.interfaces.system.security.support.SecurityPrincipalSupport;
import online.yudream.base.plugin.spi.http.PluginHttpResponseBody;
import online.yudream.base.plugin.spi.http.PluginSseStream;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequiredArgsConstructor
@Hidden
public class PluginDispatchController {

    private final PluginAppService pluginAppService;
    private final PermissionAppService permissionAppService;
    private final ObjectMapper objectMapper;

    @RequestMapping({"/api/plugins/{code}", "/api/plugins/{code}/**"})
    public Object dispatch(
            @PathVariable String code,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        SecurityPrincipalSupport.SecurityPrincipal principal = principal();
        String path = pluginPath(code, request);
        if (pluginAppService.hasStreamingHttpHandler(code, request.getMethod(), path)) {
            return respondStreaming(code, path, request, response, principal, false);
        }
        // 缓冲路径：读取语义与原 @RequestBody String 完全一致（含空 body 为 null 与字符集规则）
        String body = PluginStreamingHttpWebSupport.readBufferedBodyAsString(request);
        PluginHttpDispatchDTO result = pluginAppService.dispatch(
                PluginWebAssembler.toDispatchCmd(code, path, body, request, principal)
        );
        return isSse(result) ? sse(result, response) : respond(result);
    }

    /** multipart/form-data 请求：parts 从 servlet 解析后透传给插件；流式端点惰性透传。 */
    @RequestMapping(value = {"/api/plugins/{code}", "/api/plugins/{code}/**"},
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Object dispatchMultipart(
            @PathVariable String code,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        SecurityPrincipalSupport.SecurityPrincipal principal = principal();
        String path = pluginPath(code, request);
        if (pluginAppService.hasStreamingHttpHandler(code, request.getMethod(), path)) {
            return respondStreaming(code, path, request, response, principal, true);
        }
        PluginHttpDispatchDTO result = pluginAppService.dispatch(
                PluginWebAssembler.toDispatchCmd(code, path, null, request, principal,
                        PluginWebAssembler.httpParts(request))
        );
        return isSse(result) ? sse(result, response) : respond(result);
    }

    /**
     * 流式分发：query/body/parts 以惰性 Supplier 传入，运行时网关在鉴权与 Content-Length
     * 前置限长通过后才物化，确保鉴权先于任何请求体消费。
     */
    private Object respondStreaming(String code,
                                                    String path,
                                                    HttpServletRequest request,
                                                    HttpServletResponse response,
                                                    SecurityPrincipalSupport.SecurityPrincipal principal,
                                                    boolean multipart) {
        PluginHttpDispatchDTO result = pluginAppService.dispatchStreaming(
                PluginWebAssembler.toStreamingDispatchCmd(code, path, request, principal, multipart));
        return respond(result, response);
    }

    private Object respond(PluginHttpDispatchDTO result, HttpServletResponse response) {
        if (isSse(result)) {
            return sse(result, response);
        }
        if (result.getBody() instanceof PluginHttpResponseBody streamBody) {
            // 真流式：直写原生 Servlet 输出（绕开响应缓存包装），写完返回 null（响应已处理）
            PluginStreamingHttpWebSupport.writeStreamingBody(response, result, streamBody, objectMapper);
            return null;
        }
        return respond(result);
    }

    private ResponseEntity<Object> respond(PluginHttpDispatchDTO result) {
        HttpHeaders headers = new HttpHeaders();
        result.getHeaders().forEach(headers::add);
        headers.setContentType(MediaType.parseMediaType(result.getContentType()));
        return ResponseEntity.status(result.getStatus()).headers(headers).body(responseBody(result));
    }

    /**
     * 插件 SSE：必须把 SseEmitter 本身作为处理器返回值交给 Spring。
     * Spring 只按声明泛型识别 ResponseEntity 里的 emitter，包在 ResponseEntity&lt;Object&gt; 中会被当普通
     * body 写成 Content-Length: 0 的空 200 并立即关闭，客户端随即重连、形成每几秒一次的轮询。
     * 状态码与插件头直接写到 servlet 响应；Connection 等逐跳头交给容器处理。
     */
    private SseEmitter sse(PluginHttpDispatchDTO result, HttpServletResponse response) {
        response.setStatus(result.getStatus());
        result.getHeaders().forEach((name, value) -> {
            if (!"connection".equalsIgnoreCase(name) && !"content-length".equalsIgnoreCase(name)) {
                response.setHeader(name, value);
            }
        });
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache");
        response.setHeader("X-Accel-Buffering", "no");
        response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
        return toEmitter((PluginSseStream) result.getBody());
    }

    private boolean isSse(PluginHttpDispatchDTO result) {
        return result.getContentType() != null
                && result.getContentType().toLowerCase().contains(MediaType.TEXT_EVENT_STREAM_VALUE)
                && result.getBody() instanceof PluginSseStream;
    }

    private SseEmitter toEmitter(PluginSseStream stream) {
        // 长连接场景（插件 SSE 事件流）需要足够长的超时；到期时正常 complete，
        // 避免 Spring 再抛 AsyncRequestTimeoutException 被全局异常处理器记成 ERROR。
        SseEmitter emitter = new SseEmitter(30 * 60 * 1000L);
        PluginSseStream.Subscriber subscriber = new PluginSseStream.Subscriber() {
            @Override
            public void send(String event, Object data) {
                try {
                    SseEmitter.SseEventBuilder builder = SseEmitter.event();
                    if (event != null && !event.isBlank()) {
                        builder.name(event);
                    }
                    String eventId = extractEventId(data);
                    if (eventId != null) {
                        builder.id(eventId);
                    }
                    builder.data(data);
                    emitter.send(builder);
                } catch (Exception e) {
                    stream.unsubscribe(this);
                    try {
                        emitter.complete();
                    } catch (Exception ignored) {
                        // emitter 可能已完成
                    }
                }
            }

            @Override
            public void complete() {
                stream.unsubscribe(this);
                try {
                    emitter.complete();
                } catch (Exception ignored) {
                    // already completed
                }
            }

            @Override
            public void error(Throwable throwable) {
                stream.unsubscribe(this);
                try {
                    emitter.complete();
                } catch (Exception ignored) {
                    // already completed
                }
            }
        };
        emitter.onCompletion(() -> stream.unsubscribe(subscriber));
        emitter.onTimeout(() -> {
            stream.unsubscribe(subscriber);
            try {
                emitter.complete();
            } catch (Exception ignored) {
                // already completed
            }
        });
        emitter.onError(ignored -> stream.unsubscribe(subscriber));
        stream.subscribe(subscriber);
        return emitter;
    }

    /** 从事件信封提取 SSE id 字段，供客户端 Last-Event-ID 续传。 */
    @SuppressWarnings("unchecked")
    private static String extractEventId(Object data) {
        if (data instanceof Map<?, ?> map) {
            Object id = map.get("id");
            if (id != null) {
                return String.valueOf(id);
            }
        }
        return null;
    }

    private String pluginPath(String code, HttpServletRequest request) {
        String prefix = "/api/plugins/" + code;
        String uri = request.getRequestURI();
        if (!uri.startsWith(prefix)) {
            return "/";
        }
        String path = uri.substring(prefix.length());
        return path.isBlank() ? "/" : path;
    }

    private Object responseBody(PluginHttpDispatchDTO result) {
        if (!result.isWrapped()) {
            return result.getBody();
        }
        if (result.getContentType() != null && result.getContentType().toLowerCase().contains("application/json")) {
            return Result.ok(result.getBody());
        }
        return result.getBody();
    }

    private SecurityPrincipalSupport.SecurityPrincipal principal() {
        if (SecurityPrincipalSupport.hasApiKeyAuthentication() || SecurityPrincipalSupport.hasOAuthAuthentication()) {
            return SecurityPrincipalSupport.current();
        }
        Object loginId = StpUtil.getLoginIdDefaultNull();
        if (loginId == null) {
            return new SecurityPrincipalSupport.SecurityPrincipal(null, List.of());
        }
        Long userId = Long.valueOf(String.valueOf(loginId));
        return new SecurityPrincipalSupport.SecurityPrincipal(userId, permissionAppService.getUserPermissions(userId));
    }
}
