package online.yudream.base.infra.platform.milky.official;

import com.fasterxml.jackson.databind.ObjectMapper;
import online.yudream.base.domain.platform.milky.aggregate.MilkyConnection;
import online.yudream.base.domain.platform.milky.enumerate.MilkyConnectionProtocol;
import online.yudream.base.domain.platform.milky.model.MilkyModels;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 本机模拟网关：只验证鉴权 intents、关闭码与重连，不访问 QQ。 */
class OfficialQqBotEventGatewayTest {
    private static final int BASE = (1 << 25) | (1 << 26);
    private static final int MEMBER = 1 << 24;

    /** 每次 Identify / Resume 的 op 与 intents（Resume 记 -1）。 */
    private final List<Integer> identified = new CopyOnWriteArrayList<>();
    private final List<String> received = new CopyOnWriteArrayList<>();
    private DisposableServer server;
    private Disposable client;

    /** 收到第 n 次鉴权（从 1 开始）后的反应：返回关闭码；0 = 就绪并保持；-2 = 就绪后正常关闭。 */
    private interface Policy { int on(int attempt, int intents); }

    @AfterEach
    void stop() {
        if (client != null) client.dispose();
        if (server != null) server.disposeNow(Duration.ofSeconds(2));
    }

    @Test
    void deniedMemberIntentFallsBackAtOnceAndStaysOnline() {
        start(BASE | MEMBER, (attempt, intents) -> (intents & MEMBER) != 0 ? 4014 : 0);
        await(() -> received.contains("group_member_increase"));
        assertEquals(List.of(BASE | MEMBER, BASE), identified);
    }

    @Test
    void invalidIntentCodeFallsBackToo() {
        start(BASE | MEMBER, (attempt, intents) -> (intents & MEMBER) != 0 ? 4013 : 0);
        await(() -> !received.isEmpty());
        assertEquals(List.of(BASE | MEMBER, BASE), identified);
    }

    @Test
    void grantedMemberIntentIsKept() {
        start(BASE | MEMBER, (attempt, intents) -> 0);
        await(() -> !received.isEmpty());
        assertEquals(List.of(BASE | MEMBER), identified);
    }

    @Test
    void neverReadyWithMemberIntentFallsBackWithoutACloseCode() {
        start(BASE | MEMBER, (attempt, intents) -> (intents & MEMBER) != 0 ? 1000 : 0);
        await(() -> !received.isEmpty());
        assertEquals(List.of(BASE | MEMBER, BASE | MEMBER, BASE | MEMBER, BASE), identified);
    }

    @Test
    void defaultIntentsDoNotIncludeMemberEvents() {
        start(null, (attempt, intents) -> 0);
        await(() -> !received.isEmpty());
        assertEquals(List.of(MilkyConnectionProtocol.DEFAULT_OFFICIAL_INTENTS), identified);
        assertEquals(0, identified.getFirst() & MEMBER);
    }

    @Test
    void serverClosingAReadyConnectionIsReconnected() {
        start(BASE, (attempt, intents) -> attempt == 1 ? -2 : 0);
        await(() -> identified.size() >= 2);
        assertEquals(-1, identified.get(1), "会话仍有效时用 Resume 续接");
    }

    @Test
    void invalidSessionCodeIdentifiesAgain() {
        start(BASE | MEMBER, (attempt, intents) -> attempt == 1 ? -3 : 0);
        await(() -> identified.size() >= 2);
        assertEquals(BASE | MEMBER, identified.get(1), "已就绪过的连接断开不会误去掉 intent");
    }

    private void start(Integer intents, Policy policy) {
        ObjectMapper mapper = new ObjectMapper();
        server = HttpServer.create().host("127.0.0.1").port(0).route(routes -> routes.ws("/gw", (in, out) ->
                out.sendString(Mono.just("{\"op\":10,\"d\":{\"heartbeat_interval\":45000}}")).then().thenMany(
                        in.receive().asString().concatMap(raw -> {
                            int op, mask;
                            try {
                                var node = mapper.readTree(raw);
                                op = node.path("op").asInt();
                                mask = op == 2 ? node.path("d").path("intents").asInt() : -1;
                            } catch (Exception error) {
                                return Mono.<Void>error(error);
                            }
                            if (op != 2 && op != 6) return Mono.<Void>empty();
                            identified.add(mask);
                            int result = policy.on(identified.size(), mask);
                            if (result > 0) return out.sendClose(result, "");
                            var ready = out.sendString(Flux.just(
                                    "{\"op\":0,\"s\":1,\"t\":\"READY\",\"d\":{\"session_id\":\"s1\",\"user\":{\"id\":\"bot\"}}}",
                                    "{\"op\":0,\"s\":2,\"t\":\"GROUP_MEMBER_ADD\",\"d\":{\"group_openid\":\"g\",\"member_openid\":\"m\"}}")).then();
                            if (result == -2) return ready.then(out.sendClose(1000, ""));
                            if (result == -3) return ready.then(out.sendClose(4006, ""));
                            return ready;
                        }).then()).then())).bindNow();
        var tokens = mock(OfficialQqBotAccessTokenClient.class);
        when(tokens.authorization(any())).thenReturn("QQBot synthetic");
        var adapter = mock(OfficialQqBotApiAdapter.class);
        when(adapter.invoke(any(), any(), any())).thenReturn(Map.of("url", "ws://127.0.0.1:" + server.port() + "/gw"));
        var connection = MilkyConnection.builder().id(1L).name("test").protocol(MilkyConnectionProtocol.OFFICIAL)
                .appId("app").appSecret("synthetic").intents(intents).build();
        client = new OfficialQqBotEventGateway(tokens, new OfficialQqBotSessionStore(), adapter)
                .connect(connection, (MilkyModels.Event event, String raw) -> received.add(event.eventType()));
    }

    private static void await(BooleanSupplier done) {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!done.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "等待超时");
            try {
                Thread.sleep(20);
            } catch (InterruptedException error) {
                throw new IllegalStateException(error);
            }
        }
    }
}
