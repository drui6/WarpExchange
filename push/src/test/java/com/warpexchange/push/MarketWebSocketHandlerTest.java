package com.warpexchange.push;

// JSON 解析工具：把推送的快照 JSON 读成树
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
// JUnit 测试注解与断言
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
// Mockito 参数捕获器：取出推送的文本消息
import org.mockito.ArgumentCaptor;
// Redis 字符串模板：测试替身类型
import org.springframework.data.redis.core.StringRedisTemplate;
// WebSocket 关闭状态、文本消息、会话
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

// IO 异常：模拟发送失败
import java.io.IOException;
// 内存 Map：替身背后的 Redis 存储
import java.util.Map;
// 并发 Map 实现：测试内模拟 Redis 键值
import java.util.concurrent.ConcurrentHashMap;

// 断言：相等 / 抛异常 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
// Mockito：模拟 WebSocket 会话，捕获发送内容
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 行情推送处理器测试：验证连接时从 Redis 推快照、广播内容、失效连接摘除。
 */
class MarketWebSocketHandlerTest {

    /** 共享的 JSON 解析器。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 模拟 Redis 的内存存储，键为快照键、值为快照 JSON。 */
    private Map<String, String> redisStore;
    /** Redis 字符串模板替身，测试不依赖本机 Redis。 */
    private StringRedisTemplate redisTemplate;
    /** 被测的行情推送处理器，每个测试重新创建。 */
    private MarketWebSocketHandler handler;

    /** 每个测试前重建依赖。 */
    @BeforeEach
    void setUp() {
        redisStore = new ConcurrentHashMap<>();
        redisTemplate = TestRedis.newTemplate(redisStore);
        handler = new MarketWebSocketHandler(redisTemplate);
    }

    /**
     * 建一个处于打开状态的模拟会话。
     *
     * @return 模拟的 WebSocket 会话
     */
    private static WebSocketSession openSession() {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.isOpen()).thenReturn(true);
        return session;
    }

    /** 新连接建立后立即收到 Redis 里的完整快照：最新价空串、盘口空、四周期 K 线为空。 */
    @Test
    void afterConnectionEstablishedShouldSendSnapshotFromRedis() throws Exception {
        redisStore.put(MarketWebSocketHandler.SNAPSHOT_KEY,
                "{\"type\":\"market\",\"lastPrice\":\"\",\"buyOrders\":[],\"sellOrders\":[],"
                        + "\"klines\":{\"SECOND\":[],\"MINUTE\":[],\"HOUR\":[],\"DAY\":[]}}");
        WebSocketSession session = openSession();

        handler.afterConnectionEstablished(session);

        JsonNode snapshot = captureMessage(session, 1);
        assertEquals("market", snapshot.get("type").asText());
        assertEquals("", snapshot.get("lastPrice").asText());
        assertEquals(0, snapshot.get("buyOrders").size());
        assertEquals(0, snapshot.get("sellOrders").size());
        JsonNode klines = snapshot.get("klines");
        for (String interval : new String[]{"SECOND", "MINUTE", "HOUR", "DAY"}) {
            assertTrue(klines.has(interval));
            assertEquals(0, klines.get(interval).size());
        }
    }

    /** Redis 里还没有快照时，新连接建立不发消息，等下一次频道通知再推。 */
    @Test
    void afterConnectionEstablishedShouldSendNothingWhenSnapshotMissing() throws Exception {
        WebSocketSession session = openSession();

        handler.afterConnectionEstablished(session);

        verify(session, never()).sendMessage(any(TextMessage.class));
    }

    /** 广播把快照 JSON 推给所有连接；无参广播会读 Redis 最新快照，后续变化能带上新值。 */
    @Test
    void broadcastShouldPushSnapshotFromRedisToAllSessions() throws Exception {
        WebSocketSession first = openSession();
        WebSocketSession second = openSession();
        handler.afterConnectionEstablished(first);
        handler.afterConnectionEstablished(second);

        String snapshotV1 = "{\"type\":\"market\",\"lastPrice\":\"60000\",\"buyOrders\":[],"
                + "\"sellOrders\":[],\"klines\":{}}";
        handler.broadcast(snapshotV1);
        assertEquals("60000", captureMessage(first, 1).get("lastPrice").asText());
        assertEquals("60000", captureMessage(second, 1).get("lastPrice").asText());

        // quotation 写入新快照后，无参广播读 Redis 最新值
        String snapshotV2 = "{\"type\":\"market\",\"lastPrice\":\"61000\",\"buyOrders\":[],"
                + "\"sellOrders\":[],\"klines\":{}}";
        redisStore.put(MarketWebSocketHandler.SNAPSHOT_KEY, snapshotV2);
        clearInvocations(first, second);
        handler.broadcast();
        assertEquals("61000", captureMessage(first, 1).get("lastPrice").asText());
        assertEquals("61000", captureMessage(second, 1).get("lastPrice").asText());
    }

    /** 快照为 null（Redis 里还没有快照）时广播直接返回，不向连接发消息。 */
    @Test
    void broadcastShouldDoNothingWhenSnapshotIsNull() throws Exception {
        WebSocketSession session = openSession();
        handler.afterConnectionEstablished(session);
        clearInvocations(session);

        handler.broadcast(null);
        handler.broadcast();

        verify(session, never()).sendMessage(any(TextMessage.class));
    }

    /** 某个连接发送失败会被摘除，其他连接继续收到后续广播。 */
    @Test
    void failedSendShouldRemoveSessionButKeepOthers() throws Exception {
        WebSocketSession failing = openSession();
        WebSocketSession healthy = openSession();
        handler.afterConnectionEstablished(failing);
        handler.afterConnectionEstablished(healthy);
        clearInvocations(failing, healthy);
        doThrow(new IOException("broken pipe"))
                .when(failing).sendMessage(any(TextMessage.class));
        String snapshot = "{\"type\":\"market\",\"lastPrice\":\"60000\"}";

        handler.broadcast(snapshot);

        verify(failing, times(1)).sendMessage(any(TextMessage.class));
        verify(healthy, times(1)).sendMessage(any(TextMessage.class));

        // 失效连接已被摘除，第二轮广播不再尝试发给它
        handler.broadcast(snapshot);
        verify(failing, times(1)).sendMessage(any(TextMessage.class));
        verify(healthy, times(2)).sendMessage(any(TextMessage.class));
    }

    /** 连接建立时首帧就发不出去，会话会被摘除且异常向上抛出。 */
    @Test
    void connectionSendFailureShouldRemoveSession() throws Exception {
        redisStore.put(MarketWebSocketHandler.SNAPSHOT_KEY,
                "{\"type\":\"market\",\"lastPrice\":\"60000\"}");
        WebSocketSession failing = openSession();
        doThrow(new IOException("broken pipe"))
                .when(failing).sendMessage(any(TextMessage.class));

        assertThrows(IOException.class, () -> handler.afterConnectionEstablished(failing));

        handler.broadcast("{\"type\":\"market\",\"lastPrice\":\"61000\"}");
        verify(failing, times(1)).sendMessage(any(TextMessage.class));
    }

    /** 连接正常关闭后从在线集合摘除，不再收到广播。 */
    @Test
    void closedConnectionShouldNotReceiveBroadcast() throws Exception {
        WebSocketSession session = openSession();
        handler.afterConnectionEstablished(session);
        clearInvocations(session);

        handler.afterConnectionClosed(session, CloseStatus.NORMAL);
        handler.broadcast("{\"type\":\"market\",\"lastPrice\":\"60000\"}");

        verify(session, never()).sendMessage(any(TextMessage.class));
    }

    /**
     * 取出会话收到的第 index 条文本消息并解析成 JSON。
     *
     * @param session 模拟会话
     * @param index   第几条发送（从 1 开始）
     * @return 解析后的 JSON 树
     * @throws Exception JSON 解析失败
     */
    private static JsonNode captureMessage(WebSocketSession session, int index) throws Exception {
        ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
        verify(session, times(index)).sendMessage(captor.capture());
        return MAPPER.readTree(captor.getAllValues().get(index - 1).getPayload());
    }
}
