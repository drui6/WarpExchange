package com.warpexchange.push;

// Redis 字符串模板：读取 quotation 进程写入的行情快照
import org.springframework.data.redis.core.StringRedisTemplate;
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

// 并发集合接口
import java.util.Set;
// 并发 Set 实现：多线程安全增删在线连接
import java.util.concurrent.ConcurrentHashMap;

/**
 * 行情推送：维护浏览器长连接，广播 Redis 里的行情快照。
 *
 * <p>快照由 quotation 进程计算并写 Redis，本类只负责转发：
 * 新连接读快照推一份，之后订阅 market-updated 频道实时广播。
 * 推送进程多实例时每个实例都订阅，各推各的连接。
 */
@Component
public class MarketWebSocketHandler extends TextWebSocketHandler {

    /** Redis 快照键：quotation 进程写入的最新全量行情快照。 */
    public static final String SNAPSHOT_KEY = "market:snapshot";
    /** Redis 发布订阅频道：quotation 发布新快照时通知推送系统。 */
    public static final String CHANNEL = "market-updated";

    /** Redis 模板：读取快照与频道通知。 */
    private final StringRedisTemplate redisTemplate;
    /** 所有在线连接。 */
    private final Set<WebSocketSession> sessions = ConcurrentHashMap.newKeySet();

    /**
     * 创建行情推送处理器。
     *
     * @param redisTemplate Redis 字符串模板
     */
    public MarketWebSocketHandler(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * 新连接进来先推当前快照，页面不用等下一次变化。
     *
     * @param session 新建的 WebSocket 会话
     * @throws Exception 读取或发送快照失败时向上抛出（会话已被摘除）
     */
    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        sessions.add(session);
        // 读取 Redis 最新快照，连上先推一帧
        try {
            String snapshot = redisTemplate.opsForValue().get(SNAPSHOT_KEY);
            // 有快照才发送，避免推空帧
            if (snapshot != null) {
                // WebSocketSession 不允许并发发送，同一会话的发送必须串行
                synchronized (session) {
                    session.sendMessage(new TextMessage(snapshot));
                }
            }
        } catch (Exception e) {
            // 首帧都发不出去说明连接已不可用，及时摘除避免占位
            sessions.remove(session);
            // 继续向上抛出，让容器清理这个异常会话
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

    /**
     * 广播一份快照 JSON 给所有连接，发送失败的连接摘除。
     *
     * @param snapshotJson 快照 JSON 字符串，null 时直接返回
     */
    public void broadcast(String snapshotJson) {
        if (snapshotJson == null || sessions.isEmpty()) {
            return;
        }
        // 逐个会话发送，单个失败不影响其他连接
        for (WebSocketSession session : sessions) {
            try {
                if (session.isOpen()) {
                    // 多个线程可能同时广播，按会话加锁避免并发写同一连接
                    synchronized (session) {
                        session.sendMessage(new TextMessage(snapshotJson));
                    }
                }
            } catch (Exception e) {
                // 发送失败的连接直接摘除，不影响其他连接
                sessions.remove(session);
            }
        }
    }

    /** 无参广播：读 Redis 最新快照再广播。 */
    public void broadcast() {
        broadcast(redisTemplate.opsForValue().get(SNAPSHOT_KEY));
    }
}
