package com.warpexchange.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.warpexchange.common.AssetEntity;
import com.warpexchange.common.AssetType;
import com.warpexchange.engine.AssetService.TransferType;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class AssetServiceTest {

    private static final long ALICE = 2L;
    private static final long BOB = 3L;

    private void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                () -> "expected " + expected + " but got " + actual);
    }

    @Test
    void getAssetShouldAutoCreateAndCacheInstancePerUserAndType() {
        AssetService service = new AssetService();

        AssetEntity usd = service.getAsset(ALICE, AssetType.USD);
        assertEquals(ALICE, usd.getUserId());
        assertEquals(AssetType.USD, usd.getType());
        assertMoney("0", usd.getAvailable());
        assertMoney("0", usd.getFrozen());
        assertSame(usd, service.getAsset(ALICE, AssetType.USD));
        assertNotSame(usd, service.getAsset(ALICE, AssetType.BTC));

        List<AssetEntity> all = service.getAssets(BOB);
        assertEquals(2, all.size());
        assertEquals(AssetType.USD, all.get(0).getType());
        assertEquals(AssetType.BTC, all.get(1).getType());
        assertTrue(service.checkTotalZero());
    }

    @Test
    void depositShouldCreditUserAndRecordNegativeOnLiabilityAccount() {
        AssetService service = new AssetService();

        assertTrue(service.deposit(ALICE, AssetType.USD, new BigDecimal("1000.00")));
        assertTrue(service.deposit(ALICE, AssetType.USD, new BigDecimal("500.00")));
        assertTrue(service.deposit(ALICE, AssetType.BTC, new BigDecimal("2")));

        assertMoney("1500.00", service.getAsset(ALICE, AssetType.USD).getAvailable());
        assertMoney("2", service.getAsset(ALICE, AssetType.BTC).getAvailable());
        assertMoney("-1500.00", service.getAsset(AssetService.LIABILITY_USER_ID, AssetType.USD).getAvailable());
        assertMoney("-2", service.getAsset(AssetService.LIABILITY_USER_ID, AssetType.BTC).getAvailable());
        assertTrue(service.checkTotalZero());
    }

    @Test
    void freezeAndUnfreezeShouldMoveBetweenAvailableAndFrozen() {
        AssetService service = new AssetService();
        service.deposit(ALICE, AssetType.USD, new BigDecimal("1000"));

        assertTrue(service.freeze(ALICE, AssetType.USD, new BigDecimal("400")));
        assertMoney("600", service.getAsset(ALICE, AssetType.USD).getAvailable());
        assertMoney("400", service.getAsset(ALICE, AssetType.USD).getFrozen());
        assertMoney("1000", service.getAsset(ALICE, AssetType.USD).total());
        assertTrue(service.checkTotalZero());

        assertTrue(service.unfreeze(ALICE, AssetType.USD, new BigDecimal("150")));
        assertMoney("750", service.getAsset(ALICE, AssetType.USD).getAvailable());
        assertMoney("250", service.getAsset(ALICE, AssetType.USD).getFrozen());
        assertTrue(service.checkTotalZero());
    }

    @Test
    void freezeAndUnfreezeShouldReturnFalseWhenBalanceInsufficientWithoutChangingState() {
        AssetService service = new AssetService();
        service.deposit(ALICE, AssetType.USD, new BigDecimal("100"));
        service.freeze(ALICE, AssetType.USD, new BigDecimal("80"));

        // 可用只有 20，冻 20.01 应失败
        assertFalse(service.freeze(ALICE, AssetType.USD, new BigDecimal("20.01")));
        assertMoney("20", service.getAsset(ALICE, AssetType.USD).getAvailable());
        assertMoney("80", service.getAsset(ALICE, AssetType.USD).getFrozen());

        // 冻结只有 80，解冻 80.01 应失败
        assertFalse(service.unfreeze(ALICE, AssetType.USD, new BigDecimal("80.01")));
        assertMoney("20", service.getAsset(ALICE, AssetType.USD).getAvailable());
        assertMoney("80", service.getAsset(ALICE, AssetType.USD).getFrozen());
        assertTrue(service.checkTotalZero());
    }

    @Test
    void simulatedTradeShouldTransferFrozenFundsBetweenBuyerAndSeller() {
        AssetService service = new AssetService();

        // Alice 充 10000 USD 买 BTC，Bob 充 1 BTC 卖 BTC
        service.deposit(ALICE, AssetType.USD, new BigDecimal("10000"));
        service.deposit(BOB, AssetType.BTC, new BigDecimal("1"));

        // 挂单冻结：Alice 冻 5000 USD，Bob 冻 0.1 BTC
        assertTrue(service.freeze(ALICE, AssetType.USD, new BigDecimal("5000")));
        assertTrue(service.freeze(BOB, AssetType.BTC, new BigDecimal("0.1")));

        // 成交 0.1 BTC，价格 50000 USD/BTC，成交额 5000 USD
        assertTrue(service.payFrozenToAvailable(ALICE, BOB, AssetType.USD, new BigDecimal("5000")));
        assertTrue(service.payFrozenToAvailable(BOB, ALICE, AssetType.BTC, new BigDecimal("0.1")));

        // Alice：花 5000 USD 买到 0.1 BTC
        assertMoney("5000", service.getAsset(ALICE, AssetType.USD).getAvailable());
        assertMoney("0", service.getAsset(ALICE, AssetType.USD).getFrozen());
        assertMoney("0.1", service.getAsset(ALICE, AssetType.BTC).getAvailable());
        assertMoney("0", service.getAsset(ALICE, AssetType.BTC).getFrozen());

        // Bob：卖掉 0.1 BTC 收到 5000 USD
        assertMoney("0.9", service.getAsset(BOB, AssetType.BTC).getAvailable());
        assertMoney("0", service.getAsset(BOB, AssetType.BTC).getFrozen());
        assertMoney("5000", service.getAsset(BOB, AssetType.USD).getAvailable());

        // 全系统 USD 与 BTC 均守恒为零
        assertTrue(service.checkTotalZero());
    }

    @Test
    void tryTransferBetweenUsersShouldRespectAvailableBalance() {
        AssetService service = new AssetService();
        service.deposit(ALICE, AssetType.USD, new BigDecimal("500"));

        assertTrue(service.tryTransfer(TransferType.AVAILABLE_TO_AVAILABLE,
                AssetType.USD, ALICE, BOB, new BigDecimal("200")));
        assertMoney("300", service.getAsset(ALICE, AssetType.USD).getAvailable());
        assertMoney("200", service.getAsset(BOB, AssetType.USD).getAvailable());

        assertFalse(service.tryTransfer(TransferType.AVAILABLE_TO_AVAILABLE,
                AssetType.USD, BOB, ALICE, new BigDecimal("201")));
        assertMoney("300", service.getAsset(ALICE, AssetType.USD).getAvailable());
        assertMoney("200", service.getAsset(BOB, AssetType.USD).getAvailable());
        assertTrue(service.checkTotalZero());
    }

    @Test
    void liabilityAccountShouldNotPayNegativeFromFrozenColumn() {
        AssetService service = new AssetService();
        // 负债账户冻结栏是 0，从冻结栏往外转应被拒绝（负余额特许仅限可用栏）
        assertFalse(service.tryTransfer(TransferType.FROZEN_TO_AVAILABLE,
                AssetType.USD, AssetService.LIABILITY_USER_ID, ALICE, BigDecimal.ONE));
        assertMoney("0", service.getAsset(ALICE, AssetType.USD).getAvailable());
        assertTrue(service.checkTotalZero());
    }

    @Test
    void tryTransferShouldRejectNonPositiveAndNullAmount() {
        AssetService service = new AssetService();
        service.deposit(ALICE, AssetType.USD, new BigDecimal("100"));

        assertThrows(IllegalArgumentException.class,
                () -> service.deposit(ALICE, AssetType.USD, BigDecimal.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> service.freeze(ALICE, AssetType.USD, new BigDecimal("-10")));
        assertThrows(NullPointerException.class,
                () -> service.unfreeze(ALICE, AssetType.USD, null));

        assertMoney("100", service.getAsset(ALICE, AssetType.USD).getAvailable());
        assertMoney("0", service.getAsset(ALICE, AssetType.USD).getFrozen());
        assertTrue(service.checkTotalZero());
    }
}
