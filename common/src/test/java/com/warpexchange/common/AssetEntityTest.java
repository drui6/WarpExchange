package com.warpexchange.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class AssetEntityTest {

    private void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                () -> "expected " + expected + " but got " + actual);
    }

    @Test
    void constructorShouldInitializeZeroBalances() {
        AssetEntity usd = new AssetEntity(100L, AssetType.USD);

        assertEquals(100L, usd.getUserId());
        assertEquals(AssetType.USD, usd.getType());
        assertMoney("0", usd.getAvailable());
        assertMoney("0", usd.getFrozen());
        assertMoney("0", usd.total());
    }

    @Test
    void constructorShouldRejectNullAssetType() {
        assertThrows(NullPointerException.class, () -> new AssetEntity(100L, null));
    }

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
