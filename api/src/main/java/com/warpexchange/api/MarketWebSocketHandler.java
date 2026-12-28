package com.warpexchange.api;

// JSON 序列化工具：把行情快照对象转成 JSON 字符串
import com.fasterxml.jackson.databind.ObjectMapper;
// 引擎门面：读取买盘、卖盘
import com.warpexchange.engine.TradingEngine;
// 行情周期枚举：四种 K 线周期
import com.warpexchange.quotation.KLineInterval;
// 行情服务：最新成交价与 K 线查询
import com.warpexchange.quotation.QuotationService;
// Spring 组件注解：注册为容器 Bean
import org.springframework.stereotype.Component;
// WebSocket 关闭状态码
import org.springframework.web.socket.CloseStatus;
// WebSocket 文本消息
import org.springframework.web.socket.TextMessage;
// WebSocket 会话：一条浏览器长连接
import org.springframework.web.socket.WebSocketSession;
// WebSocket 文本处理器基类：只需重写连接建立、关闭等回调
import org.springframework.web.socket.handler.TextWebSocketHandler;

// 金额类型
import java.math.BigDecimal;
// 列表接口
import java.util.List;
// Map 接口：组装快照 JSON 结构
import java.util.Map;
// 并发集合接口
import java.util.Set;
// 并发 Set 实现：多线程安全增删在线连接
import java.util.concurrent.ConcurrentHashMap;

/**
 * 行情推送：维护浏览器 WebSocket 长连接，行情变化时广播快照。
 *
 * <p>推送内容是完整快照而不是增量：最新价、盘口、四种周期 K 线
 * 一次推全。快照的好处是丢一帧没关系，下一帧自动补齐，
 * 客户端不用处理序号和补漏。数据量小的时候这是最稳的做法。
 *
 * <p>连接集合用并发 Set，广播时逐个发送，
 * 发送失败的连接直接摘除，不影响其他连接。
 */
@Component
public class MarketWebSocketHandler extends TextWebSocketHandler {

    /** 交易引擎：组装快照时读取买盘和卖盘。 */
    private final TradingEngine tradingEngine;
    /** 行情服务：组装快照时读取最新价和四种周期 K 线。 */
    private final QuotationService quotationService;
    /** JSON 序列化器：把快照 Map 转成字符串。 */
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 所有在线连接。 */
    private final Set<WebSocketSession> sessions = ConcurrentHashMap.newKeySet();

    /**
     * 创建行情推送处理器。
     *
     * @param tradingEngine    交易引擎
     * @param quotationService 行情服务
     */
    public MarketWebSocketHandler(TradingEngine tradingEngine,
                                  QuotationService quotationService) {
        this.tradingEngine = tradingEngine;
        this.quotationService = quotationService;
    }

    /**
     * 新连接进来先推一份当前快照，页面不用等下一次变化。
     *
     * @param session 新建的 WebSocket 会话
     * @throws Exception 发送快照失败时向上抛出（会话已被摘除）
     */
    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        sessions.add(session);
        try {
            // WebSocketSession 不允许并发发送，同一会话的发送必须串行
            synchronized (session) {
                session.sendMessage(new TextMessage(snapshotJson()));
            }
        } catch (Exception e) {
            // 首帧都发不出去说明连接已不可用，及时摘除避免占位
            sessions.remove(session);
            throw e;
        }
    }

    /**
     * 连接关闭后从在线集合中摘除。
     *
     * @param session 已关闭的 WebSocket 会话
     * @param status  关闭状态码
     */
    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.remove(session);
    }

    /** 行情变化后调用：向所有连接广播最新快照。 */
    public void broadcast() {
        if (sessions.isEmpty()) {
            return;
        }
        String json;
        try {
            json = snapshotJson();
        } catch (Exception e) {
            return;
        }
        for (WebSocketSession session : sessions) {
            try {
                if (session.isOpen()) {
                    // 多个请求线程可能同时广播，按会话加锁避免并发写同一连接
                    synchronized (session) {
                        session.sendMessage(new TextMessage(json));
                    }
                }
            } catch (Exception e) {
                // 发送失败的连接直接摘除，不影响其他连接
                sessions.remove(session);
            }
        }
    }

    /**
     * 组装行情快照 JSON：最新价、盘口、四周期 K 线。
     *
     * @return 快照 JSON 字符串
     * @throws Exception JSON 序列化失败时抛出
     */
    private String snapshotJson() throws Exception {
        BigDecimal lastPrice = quotationService.getLastPrice();
        Map<String, Object> snapshot = Map.of(
                "type", "market",
                "lastPrice", lastPrice == null ? "" : ApiController.fmt(lastPrice),
                "buyOrders", tradingEngine.getBuyBook().stream()
                        .map(ApiController.OrderView::of).toList(),
                "sellOrders", tradingEngine.getSellBook().stream()
                        .map(ApiController.OrderView::of).toList(),
                "klines", Map.of(
                        "SECOND", klineViews(KLineInterval.SECOND),
                        "MINUTE", klineViews(KLineInterval.MINUTE),
                        "HOUR", klineViews(KLineInterval.HOUR),
                        "DAY", klineViews(KLineInterval.DAY)));
        return objectMapper.writeValueAsString(snapshot);
    }

    /**
     * 取指定周期最近 60 根 K 线并转成视图。
     *
     * @param interval K 线周期
     * @return K 线视图列表
     */
    private List<ApiController.KLineView> klineViews(KLineInterval interval) {
        return quotationService.getKLines(interval, 60).stream()
                .map(ApiController.KLineView::of).toList();
    }
}
