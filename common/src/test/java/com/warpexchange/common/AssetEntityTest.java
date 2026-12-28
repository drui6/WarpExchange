package com.warpexchange.common;

// 断言：相等 / 抛异常
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

// 金额类型
import java.math.BigDecimal;
// JUnit 测试注解
import org.junit.jupiter.api.Test;

/**
 * 资产实体单元测试：初始化、余额更新、总额计算和负债账户负数场景。
 */
class AssetEntityTest {

    /**
     * 断言金额相等，用 compareTo 避免 BigDecimal 精度差异。
     *
     * @param expected 期望金额字符串
     * @param actual   实际金额
     */
    private void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                () -> "expected " + expected + " but got " + actual);
    }

    /** 构造后可用、冻结、总额都应初始化为零。 */
    @Test
    void constructorShouldInitializeZeroBalances() {
        AssetEntity usd = new AssetEntity(100L, AssetType.USD);

        assertEquals(100L, usd.getUserId());
        assertEquals(AssetType.USD, usd.getType());
        assertMoney("0", usd.getAvailable());
        assertMoney("0", usd.getFrozen());
        assertMoney("0", usd.total());
    }

    /** 资产类型不能为 null。 */
    @Test
    void constructorShouldRejectNullAssetType() {
        assertThrows(NullPointerException.class, () -> new AssetEntity(100L, null));
    }

    /** 设置可用和冻结后，总额始终等于两者之和。 */
    @Test
    void settersShouldUpdateBalancesAndTotalShouldBeAvailablePlusFrozen() {
        AssetEntity btc = new AssetEntity(200L, AssetType.BTC);

        btc.setAvailable(new BigDecimal("1.5000"));
        assertMoney("1.5000", btc.getAvailable());
        assertMoney("1.5000", btc.total());

        btc.setFrozen(new BigDecimal("0.25"));
        assertMoney("0.25", btc.getFrozen());
        assertMoney("1.75", btc.total());

        btc.setAvailable(new BigDecimal("0.75"));
        assertMoney("1.00", btc.total());
    }

    /** 负债账户（userId = 1）允许负余额，用于全系统对账。 */
    @Test
    void negativeBalancesShouldBeAllowedForLiabilityAccount() {
        // 系统负债账户（userId = 1）记录用户权益的负数
        AssetEntity liabilityUsd = new AssetEntity(1L, AssetType.USD);
        liabilityUsd.setAvailable(new BigDecimal("-1250.50"));
        liabilityUsd.setFrozen(new BigDecimal("50.25"));

        assertEquals(1L, liabilityUsd.getUserId());
        assertMoney("-1250.50", liabilityUsd.getAvailable());
        assertMoney("50.25", liabilityUsd.getFrozen());
        assertMoney("-1200.25", liabilityUsd.total());
    }

    /** setter 拒绝 null 且不改变原有余额。 */
    @Test
    void settersShouldRejectNullWithoutChangingCurrentBalance() {
        AssetEntity usd = new AssetEntity(300L, AssetType.USD);
        usd.setAvailable(new BigDecimal("88.8"));
        usd.setFrozen(new BigDecimal("11.2"));

        assertThrows(NullPointerException.class, () -> usd.setAvailable(null));
        assertThrows(NullPointerException.class, () -> usd.setFrozen(null));

        assertMoney("88.8", usd.getAvailable());
        assertMoney("11.2", usd.getFrozen());
        assertMoney("100.0", usd.total());
    }
}
