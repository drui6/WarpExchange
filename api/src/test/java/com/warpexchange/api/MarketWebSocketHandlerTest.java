package com.warpexchange.api;

// JSON 解析工具：把推送的快照 JSON 读成树
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
// 公共模型：资产类型、买卖方向、定序事件
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.event.SequencedEvent;
// 引擎门面与行情服务：准备盘口和 K 线数据
import com.warpexchange.engine.TradingEngine;
import com.warpexchange.quotation.QuotationService;
// 定序器：生成事件序号
import com.warpexchange.sequencer.Sequencer;
// JUnit 测试注解与断言
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
// Mockito 参数捕获器：取出推送的文本消息
import org.mockito.ArgumentCaptor;
// WebSocket 关闭状态、文本消息、会话
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

// IO 异常：模拟发送失败
import java.io.IOException;
// 金额类型
import java.math.BigDecimal;

// 断言：相等 / 为真 / 抛异常
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
// Mockito：模拟 WebSocket 会话、捕获发送内容
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 行情推送处理器测试：验证连接时推快照、广播内容、失效连接摘除。
 */
class MarketWebSocketHandlerTest {

    /** 共享的 JSON 解析器。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 定序器，每个测试重新创建。 */
    private Sequencer sequencer;
    /** 交易引擎，每个测试重新创建。 */
    private TradingEngine engine;
    /** 行情服务，每个测试重新创建。 */
    private QuotationService quotationService;
    /** 被测的行情推送处理器，每个测试重新创建。 */
    private MarketWebSocketHandler handler;

    /** 每个测试前重建依赖。 */
    @BeforeEach
    void setUp() {
        sequencer = new Sequencer();
        engine = new TradingEngine();
        quotationService = new QuotationService();
        handler = new MarketWebSocketHandler(engine, quotationService);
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

    /**
     * 往引擎里充一笔资产。
     *
     * @param userId    用户 ID
     * @param assetType 资产类型
     * @param amount    金额
     */
    private void deposit(long userId, AssetType assetType, String amount) {
        SequencedEvent event = sequencer.sequenceDeposit(
                userId, assetType, new BigDecimal(amount));
        engine.processEvent(event);
    }

    /**
     * 往引擎里挂一笔卖单，让卖盘有订单。
     *
     * @param userId 用户 ID
     * @param price  挂单价
     * @param qty    数量
     */
    private void placeSellOrder(long userId, String price, String qty) {
        SequencedEvent event = sequencer.sequenceCreateOrder(
                userId, Direction.SELL, new BigDecimal(price), new BigDecimal(qty));
        engine.processEvent(event);
    }

    /**
     * 往行情服务喂一笔成交。
     *
     * @param price    成交价
     * @param quantity 成交数量
     * @param time     成交时间（毫秒时间戳）
     */
    private void tick(String price, String quantity, long time) {
        quotationService.onTick(new QuotationService.Tick(
                new BigDecimal(price), new BigDecimal(quantity), time));
    }

    /** 新连接建立后立即收到一份完整快照：最新价空串、盘口空、四周期 K 线为空。 */
    @Test
    void afterConnectionEstablishedShouldSendEmptySnapshot() throws Exception {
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

    /** 广播推送最新价、盘口和四周期 K 线，后续行情变化后再次广播能带上新值。 */
    @Test
    void broadcastShouldPushLatestPriceBookAndKLines() throws Exception {
        deposit(1, AssetType.BTC, "1");
        placeSellOrder(1, "60000", "1");
        long time = 1_700_000_000_000L;
        tick("60000", "1", time);
        WebSocketSession session = openSession();
        handler.afterConnectionEstablished(session);

        JsonNode first = captureMessage(session, 1);
        assertEquals("60000", first.get("lastPrice").asText());
        assertEquals(0, first.get("buyOrders").size());
        assertEquals(1, first.get("sellOrders").size());
        assertEquals(0, new BigDecimal("60000").compareTo(
                first.get("sellOrders").get(0).get("price").decimalValue()));
        JsonNode klines = first.get("klines");
        for (String interval : new String[]{"SECOND", "MINUTE", "HOUR", "DAY"}) {
            assertEquals(1, klines.get(interval).size());
        }
        JsonNode minute = klines.get("MINUTE").get(0);
        assertEquals(0, new BigDecimal("60000").compareTo(
                minute.get("close").decimalValue()));
        assertEquals(1, minute.get("tradeCount").asLong());

        // 又来一笔更高价成交，广播的快照应更新最新价和同一分钟 K 线
        tick("61000", "1", time + 1000);
        clearInvocations(session);
        handler.broadcast();

        JsonNode second = captureMessage(session, 1);
        assertEquals("61000", second.get("lastPrice").asText());
        JsonNode updatedMinute = second.get("klines").get("MINUTE").get(0);
        assertEquals(0, new BigDecimal("60000").compareTo(
                updatedMinute.get("open").decimalValue()));
        assertEquals(0, new BigDecimal("61000").compareTo(
                updatedMinute.get("close").decimalValue()));
        assertEquals(0, new BigDecimal("2").compareTo(
                updatedMinute.get("volume").decimalValue()));
        assertEquals(2, updatedMinute.get("tradeCount").asLong());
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

        handler.broadcast();

        verify(failing, times(1)).sendMessage(any(TextMessage.class));
        verify(healthy, times(1)).sendMessage(any(TextMessage.class));

        // 失效连接已被摘除，第二轮广播不再尝试发给它
        handler.broadcast();
        verify(failing, times(1)).sendMessage(any(TextMessage.class));
        verify(healthy, times(2)).sendMessage(any(TextMessage.class));
    }

    /** 连接建立时首帧就发不出去，会话会被摘除且异常向上抛出。 */
    @Test
    void connectionSendFailureShouldRemoveSession() throws Exception {
        WebSocketSession failing = openSession();
        doThrow(new IOException("broken pipe"))
                .when(failing).sendMessage(any(TextMessage.class));

        assertThrows(IOException.class, () -> handler.afterConnectionEstablished(failing));

        handler.broadcast();
        verify(failing, times(1)).sendMessage(any(TextMessage.class));
    }

    /** 连接正常关闭后从在线集合摘除，不再收到广播。 */
    @Test
    void closedConnectionShouldNotReceiveBroadcast() throws Exception {
        WebSocketSession session = openSession();
        handler.afterConnectionEstablished(session);
        clearInvocations(session);

        handler.afterConnectionClosed(session, CloseStatus.NORMAL);
        handler.broadcast();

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
