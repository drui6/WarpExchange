package com.warpexchange.engine;

// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// 定序事件格式
import com.warpexchange.common.event.SequencedEvent;
// JUnit 测试注解
import org.junit.jupiter.api.Test;

// 金额类型
import java.math.BigDecimal;

// 断言：相等 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 引擎事件流测试：去重、查漏、多 Maker 成交回归。
 */
class TradingEngineEventTest {

    /**
     * 把字符串转成 BigDecimal，省得每处都写 new BigDecimal。
     *
     * @param value 数值字符串
     * @return 对应的 BigDecimal
     */
    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    /**
     * 断言用户某资产的可用余额。
     *
     * @param engine   交易引擎
     * @param userId   用户 ID
     * @param type     资产类型
     * @param expected 期望余额字符串
     */
    private static void assertAvailable(TradingEngine engine, long userId,
                                        AssetType type, String expected) {
        BigDecimal actual = engine.getAssets(userId).get(type).getAvailable();
        // 用 compareTo 比较，避免精度差异
        assertEquals(0, bd(expected).compareTo(actual),
                "user " + userId + " " + type + " expected " + expected + " but was " + actual);
    }

    /** 同一事件重复投递返回 DUPLICATE，余额只入账一次，序号不推进。 */
    @Test
    void duplicateEventIgnored() {
        TradingEngine engine = new TradingEngine();
        // 准备 1 号充值事件：给用户 2 充 10000 美元
        SequencedEvent deposit = SequencedEvent.deposit(
                1, 0, 1000, 2, AssetType.USD, bd("10000"));

        // 首次处理返回 PROCESSED
        assertEquals(TradingEngine.ProcessStatus.PROCESSED,
                engine.processEvent(deposit).status());
        // 同一事件重复投递：丢弃，不重复给钱
        assertEquals(TradingEngine.ProcessStatus.DUPLICATE,
                engine.processEvent(deposit).status());
        assertAvailable(engine, 2, AssetType.USD, "10000");
        assertEquals(1, engine.getLastProcessedSequenceId());
        assertTrue(engine.checkTotalZero());
    }

    /** 事件序号出现缺口时返回 GAP 暂停处理，补齐缺失事件后链条恢复。 */
    @Test
    void gapPausesUntilFilled() {
        TradingEngine engine = new TradingEngine();
        // 准备三个连续充值事件：1 号 10000、2 号 5000、3 号 1000
        SequencedEvent first = SequencedEvent.deposit(
                1, 0, 1000, 2, AssetType.USD, bd("10000"));
        // 2 号充值 5000 美元
        SequencedEvent second = SequencedEvent.deposit(
                2, 1, 2000, 2, AssetType.USD, bd("5000"));
        // 3 号充值 1000 美元
        SequencedEvent third = SequencedEvent.deposit(
                3, 2, 3000, 2, AssetType.USD, bd("1000"));

        // 先处理 1 号事件
        engine.processEvent(first);
        // 第二个事件丢了，第三个先到：GAP，不处理，序号不推进
        assertEquals(TradingEngine.ProcessStatus.GAP,
                engine.processEvent(third).status());
        assertEquals(1, engine.getLastProcessedSequenceId());
        assertAvailable(engine, 2, AssetType.USD, "10000");

        // 补齐第二个，再处理第三个，链条恢复
        assertEquals(TradingEngine.ProcessStatus.PROCESSED,
                engine.processEvent(second).status());
        assertEquals(TradingEngine.ProcessStatus.PROCESSED,
                engine.processEvent(third).status());
        assertAvailable(engine, 2, AssetType.USD, "16000");
        assertEquals(3, engine.getLastProcessedSequenceId());
        assertTrue(engine.checkTotalZero());
    }

    /** 一单吃多个 Maker 的回归测试：逐笔清算不重复移除 Taker，按价格优先成交。 */
    @Test
    void takerEatsMultipleMakers() {
        TradingEngine engine = new TradingEngine();
        // 事件 1、2：两个卖家各充 1 个 BTC；事件 3：买家充 130000 美元
        engine.processEvent(SequencedEvent.deposit(1, 0, 1000, 3, AssetType.BTC, bd("1")));
        // 事件 2：卖家 4 充 1 个 BTC
        engine.processEvent(SequencedEvent.deposit(2, 1, 2000, 4, AssetType.BTC, bd("1")));
        // 事件 3：买家充 130000 美元
        engine.processEvent(SequencedEvent.deposit(3, 2, 3000, 2, AssetType.USD, bd("130000")));
        // 事件 4：卖家 3 挂 60000；事件 5：卖家 4 挂 61000
        engine.processEvent(SequencedEvent.createOrder(
                4, 3, 4000, 3, Direction.SELL, bd("60000"), bd("1")));
        // 事件 5：卖家 4 挂 1 BTC @ 61000
        engine.processEvent(SequencedEvent.createOrder(
                5, 4, 5000, 4, Direction.SELL, bd("61000"), bd("1")));

        // 事件 6：买家出价 62000 买 2 个，一笔吃掉两个 Maker
        // 回归点：修复前第二笔 settle 会抛 order not found
        var result = engine.processEvent(SequencedEvent.createOrder(
                6, 5, 6000, 2, Direction.BUY, bd("62000"), bd("2")));
        // 6 号事件处理成功并产生两笔成交
        assertEquals(TradingEngine.ProcessStatus.PROCESSED, result.status());
        assertEquals(2, result.matches().size());
        // 价格优先：先吃 60000 的，再吃 61000 的
        assertEquals(0, bd("60000").compareTo(result.matches().get(0).price()));
        assertEquals(0, bd("61000").compareTo(result.matches().get(1).price()));

        // 验账：买家冻结 124000，实付 121000，退差额 3000，得 2 个 BTC
        assertAvailable(engine, 2, AssetType.USD, "9000");
        assertAvailable(engine, 2, AssetType.BTC, "2");
        assertAvailable(engine, 3, AssetType.USD, "60000");
        assertAvailable(engine, 4, AssetType.USD, "61000");
        assertTrue(engine.getSellBook().isEmpty());
        assertTrue(engine.getOrders(2).isEmpty());
        assertTrue(engine.checkTotalZero());
    }
}
