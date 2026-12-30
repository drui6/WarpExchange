package com.warpexchange.engine;

// JSON 解析工具：把响应体读成树
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// 定序事件格式
import com.warpexchange.common.event.SequencedEvent;
// JUnit 测试注解
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
// MockMvc 测试工具
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
// JdbcTemplate 与 H2 数据源：构造带历史事件的 EngineState
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

// 金额类型
import java.math.BigDecimal;
import java.util.UUID;

// 断言：相等 / 为假 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
// MockMvc 请求构造与结果断言
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 引擎查询接口测试：验证 /internal 下的进度、资产、订单与盘口只读接口。
 */
class EngineQueryControllerTest {

    /** JSON 解析器。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** MockMvc：走完整 HTTP 路由但不启动容器。 */
    private MockMvc mockMvc;
    /** 内存事件表：供各测试追加事件后重建引擎。 */
    private JdbcTemplate jdbcTemplate;

    /** 准备 H2 事件表、写入测试事件并构造引擎查询控制器。 */
    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        // 使用 H2 内存数据库驱动
        dataSource.setDriverClassName("org.h2.Driver");
        // 每个测试用独立随机库名，MySQL 兼容模式
        dataSource.setUrl("jdbc:h2:mem:query_test_" + UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        // H2 默认账号
        dataSource.setUsername("sa");
        // H2 空密码
        dataSource.setPassword("");
        // 构造 JdbcTemplate 操作内存库
        jdbcTemplate = new JdbcTemplate(dataSource);
        // 建与 MySQL 同结构的 sequenced_events 事件表
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS sequenced_events (
                    sequence_id BIGINT NOT NULL,
                    previous_id BIGINT NOT NULL,
                    created_at BIGINT NOT NULL,
                    type VARCHAR(32) NOT NULL,
                    user_id BIGINT NOT NULL,
                    order_id BIGINT NULL,
                    direction VARCHAR(8) NULL,
                    price DECIMAL(36, 18) NULL,
                    quantity DECIMAL(36, 18) NULL,
                    asset_type VARCHAR(8) NULL,
                    amount DECIMAL(36, 18) NULL,
                    PRIMARY KEY (sequence_id)
                )
                """);
        insert(jdbcTemplate, SequencedEvent.deposit(1, 0, 1000L, 2,
                AssetType.USD, new BigDecimal("100000")));
        insert(jdbcTemplate, SequencedEvent.createOrder(2, 1, 1001L, 2,
                Direction.BUY, new BigDecimal("50000"), new BigDecimal("0.5")));
        mockMvc = MockMvcBuilders
                .standaloneSetup(new EngineQueryController(new EngineState(jdbcTemplate)))
                .build();
    }

    /** 写入一条事件到内存库，供 EngineState 重放。 */
    private static void insert(JdbcTemplate jdbcTemplate, SequencedEvent event) {
        jdbcTemplate.update("""
                INSERT INTO sequenced_events
                (sequence_id, previous_id, created_at, type, user_id, order_id,
                direction, price, quantity, asset_type, amount)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                event.sequenceId(), event.previousId(), event.createdAt(),
                event.type().name(), event.userId(), event.orderId(),
                event.direction() == null ? null : event.direction().name(),
                event.price(), event.quantity(),
                event.assetType() == null ? null : event.assetType().name(),
                event.amount());
    }

    /** 请求 GET 并断言 200，返回解析后的 JSON 树。 */
    private JsonNode getJson(String url) throws Exception {
        MvcResult result = mockMvc.perform(get(url))
                .andExpect(status().isOk())
                .andReturn();
        return MAPPER.readTree(result.getResponse().getContentAsString());
    }

    /** 状态接口返回最后处理序号与对账结果。 */
    @Test
    void statusShouldReturnProgressAndBalanceCheck() throws Exception {
        JsonNode status = getJson("/internal/status");
        assertEquals(2, status.get("lastProcessedSequenceId").asLong());
        assertTrue(status.get("totalZero").asBoolean());
    }

    /** 资产接口返回字符串金额，且不带数据库 DECIMAL 的尾零。 */
    @Test
    void assetsShouldReturnPlainStringAmounts() throws Exception {
        MvcResult result = mockMvc.perform(get("/internal/assets/2"))
                .andExpect(status().isOk())
                .andReturn();
        String body = result.getResponse().getContentAsString();
        assertFalse(body.contains("000000000000000000"), body);
        JsonNode assets = MAPPER.readTree(body);
        assertEquals(2, assets.size());
        assertEquals("USD", assets.get(0).get("type").asText());
        assertEquals("75000", assets.get(0).get("available").asText());
        assertEquals("25000", assets.get(0).get("frozen").asText());
    }

    /** 活动订单与盘口接口返回去重尾零后的订单视图。 */
    @Test
    void ordersAndOrderBookShouldReturnViews() throws Exception {
        JsonNode orders = getJson("/internal/orders/2");
        assertEquals(1, orders.size());
        assertEquals(2, orders.get(0).get("orderId").asLong());
        assertEquals("BUY", orders.get(0).get("direction").asText());
        assertEquals("50000", orders.get(0).get("price").asText());
        assertEquals("0.5", orders.get(0).get("quantity").asText());
        assertEquals("OPEN", orders.get(0).get("status").asText());

        JsonNode book = getJson("/internal/orderbook");
        assertEquals(1, book.get("buyOrders").size());
        assertEquals(0, book.get("sellOrders").size());
        assertEquals("50000", book.get("buyOrders").get(0).get("price").asText());
    }

    /** 历史订单接口：包含已撤销订单，按创建时间倒序，且不影响活动订单接口。 */
    @Test
    void orderHistoryShouldIncludeCancelledOrdersInReverseCreatedOrder() throws Exception {
        // 撤掉订单 2，再给同一用户下订单 4
        insert(jdbcTemplate, SequencedEvent.cancelOrder(3, 2, 1002L, 2, 2));
        insert(jdbcTemplate, SequencedEvent.createOrder(4, 3, 1003L, 2,
                Direction.BUY, new BigDecimal("40000"), new BigDecimal("1")));
        mockMvc = MockMvcBuilders
                .standaloneSetup(new EngineQueryController(new EngineState(jdbcTemplate)))
                .build();

        JsonNode history = getJson("/internal/orders/2/history");
        assertEquals(2, history.size());
        assertEquals(4, history.get(0).get("orderId").asLong());
        assertEquals("OPEN", history.get(0).get("status").asText());
        assertEquals(2, history.get(1).get("orderId").asLong());
        assertEquals("CANCELLED", history.get(1).get("status").asText());
        assertEquals("50000", history.get(1).get("price").asText());
        assertEquals("0.5", history.get(1).get("quantity").asText());

        // 没有订单的用户返回空数组；活动订单接口只看到未撤的那笔
        assertEquals(0, getJson("/internal/orders/3/history").size());
        JsonNode active = getJson("/internal/orders/2");
        assertEquals(1, active.size());
        assertEquals(4, active.get(0).get("orderId").asLong());
    }
}
