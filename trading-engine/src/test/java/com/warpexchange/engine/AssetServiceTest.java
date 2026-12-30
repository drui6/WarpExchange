package com.warpexchange.engine;

// 公共模型：资产实体与资产类型
import com.warpexchange.common.AssetEntity;
import com.warpexchange.common.AssetType;
// 被测服务定义的转账类型
import com.warpexchange.engine.AssetService.TransferType;
// JUnit 测试注解
import org.junit.jupiter.api.Test;

// 金额类型与集合接口
import java.math.BigDecimal;
import java.util.Map;

// 断言：相等 / 为假 / 非同一实例 / 同一实例 / 抛异常 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 资产系统单元测试：验证充值、冻结、解冻、付款和对账。
 *
 * <p>场景沿用之前的例子：用户 2（买家）充 61000 美元，
 * 用户 3（卖家）充 1 个 BTC。
 */
class AssetServiceTest {

    /**
     * 工具方法：断言金额相等。用 compareTo 比较，避免 1.0 和 1.00 被判不等。
     *
     * @param expected 期望金额字符串
     * @param actual   实际金额
     */
    private static void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                "expected " + expected + " but was " + actual);
    }

    /** 充值与冻结：余额从可用转冻结，总额不变，负债账户为负。 */
    @Test
    void depositAndFreeze() {
        AssetService service = new AssetService();

        // 充值：负债账户转给用户 2 共 61000 美元
        assertTrue(service.deposit(2, AssetType.USD, new BigDecimal("61000")));
        assertAmount("61000", service.getAsset(2, AssetType.USD).getAvailable());
        // 负债账户记负数，全系统总和为零
        assertAmount("-61000", service.getAsset(AssetService.LIABILITY_USER_ID, AssetType.USD).getAvailable());
        assertTrue(service.checkTotalZero());

        // 下单冻结 61000：可用变 0，冻结变 61000，总额不变
        assertTrue(service.freeze(2, AssetType.USD, new BigDecimal("61000")));
        assertAmount("0", service.getAsset(2, AssetType.USD).getAvailable());
        assertAmount("61000", service.getAsset(2, AssetType.USD).getFrozen());
        assertTrue(service.checkTotalZero());
    }

    /** 余额不足时冻结失败，返回 false 且资产不变。 */
    @Test
    void freezeMoreThanBalanceFails() {
        AssetService service = new AssetService();
        // 给用户 2 充值 100 美元
        service.deposit(2, AssetType.USD, new BigDecimal("100"));

        // 余额只有 100，想冻结 200：返回 false，且什么都不改
        assertFalse(service.freeze(2, AssetType.USD, new BigDecimal("200")));
        assertAmount("100", service.getAsset(2, AssetType.USD).getAvailable());
        assertAmount("0", service.getAsset(2, AssetType.USD).getFrozen());
        assertTrue(service.checkTotalZero());
    }

    /** 解冻把冻结金额转回可用。 */
    @Test
    void unfreezeReturnsMoney() {
        AssetService service = new AssetService();
        // 给用户 2 充值 61000 美元
        service.deposit(2, AssetType.USD, new BigDecimal("61000"));
        // 下单冻结全部 61000 美元
        service.freeze(2, AssetType.USD, new BigDecimal("61000"));

        // 撤单解冻：冻结的钱回到可用
        assertTrue(service.unfreeze(2, AssetType.USD, new BigDecimal("61000")));
        assertAmount("61000", service.getAsset(2, AssetType.USD).getAvailable());
        assertAmount("0", service.getAsset(2, AssetType.USD).getFrozen());
        assertTrue(service.checkTotalZero());
    }

    /** 成交付款：买家冻结 USD 转卖家可用，差额解冻退回，卖家冻结 BTC 转买家可用。 */
    @Test
    void payFrozenToSeller() {
        AssetService service = new AssetService();
        // 买家充钱并冻结，卖家充币并冻结
        service.deposit(2, AssetType.USD, new BigDecimal("61000"));
        // 买家冻结 61000 美元
        service.freeze(2, AssetType.USD, new BigDecimal("61000"));
        // 卖家充值 1 个 BTC
        service.deposit(3, AssetType.BTC, new BigDecimal("1"));
        // 卖家冻结 1 个 BTC
        service.freeze(3, AssetType.BTC, new BigDecimal("1"));

        // 成交价 60000：买家冻结的 60000 转给卖家可用，差额 1000 解冻退回买家
        assertTrue(service.payFrozenToAvailable(2, 3, AssetType.USD, new BigDecimal("60000")));
        assertTrue(service.unfreeze(2, AssetType.USD, new BigDecimal("1000")));
        // 卖家冻结的 1 个 BTC 转给买家可用
        assertTrue(service.payFrozenToAvailable(3, 2, AssetType.BTC, new BigDecimal("1")));

        // 验账：买家剩 1000 美元和 1 个 BTC，卖家得 60000 美元
        assertAmount("1000", service.getAsset(2, AssetType.USD).getAvailable());
        assertAmount("0", service.getAsset(2, AssetType.USD).getFrozen());
        assertAmount("1", service.getAsset(2, AssetType.BTC).getAvailable());
        assertAmount("60000", service.getAsset(3, AssetType.USD).getAvailable());
        assertAmount("0", service.getAsset(3, AssetType.BTC).getFrozen());
        assertTrue(service.checkTotalZero());
    }

    // ===== 以下为补充的边界与异常测试 =====

    /** 资产账户按用户和类型自动开户并缓存同一实例，getAssets 返回两份资产。 */
    @Test
    void getAssetShouldAutoCreateAndCacheInstancePerUserAndType() {
        AssetService service = new AssetService();

        // 首次查询自动开户，返回零余额账户
        AssetEntity usd = service.getAsset(2, AssetType.USD);
        // 账户归属用户与资产类型与查询条件一致
        assertEquals(2L, usd.getUserId());
        assertEquals(AssetType.USD, usd.getType());
        assertAmount("0", usd.getAvailable());
        assertAmount("0", usd.getFrozen());
        assertSame(usd, service.getAsset(2, AssetType.USD));
        assertNotSame(usd, service.getAsset(2, AssetType.BTC));

        // 按用户取全部资产，自动开户 USD 与 BTC 两份
        Map<AssetType, AssetEntity> all = service.getAssets(3);
        // 资产种类数量为 2
        assertEquals(2, all.size());
        assertSame(service.getAsset(3, AssetType.USD), all.get(AssetType.USD));
        assertSame(service.getAsset(3, AssetType.BTC), all.get(AssetType.BTC));
        assertTrue(service.checkTotalZero());
    }

    /** 解冻金额超过冻结余额时失败且状态不变。 */
    @Test
    void unfreezeMoreThanFrozenShouldFailWithoutChangingState() {
        AssetService service = new AssetService();
        // 给用户 2 充值 1000 美元
        service.deposit(2, AssetType.USD, new BigDecimal("1000"));
        // 冻结 400 美元
        assertTrue(service.freeze(2, AssetType.USD, new BigDecimal("400")));

        assertFalse(service.unfreeze(2, AssetType.USD, new BigDecimal("400.01")));
        assertAmount("600", service.getAsset(2, AssetType.USD).getAvailable());
        assertAmount("400", service.getAsset(2, AssetType.USD).getFrozen());
        assertTrue(service.checkTotalZero());
    }

    /** 用户间直接转账受可用余额限制，余额不足则失败。 */
    @Test
    void directTransferBetweenUsersShouldRespectAvailableBalance() {
        AssetService service = new AssetService();
        // 给用户 2 充值 500 美元
        service.deposit(2, AssetType.USD, new BigDecimal("500"));

        // 从用户 2 转 200 美元给用户 3 应成功
        assertTrue(service.tryTransfer(TransferType.AVAILABLE_TO_AVAILABLE,
                AssetType.USD, 2L, 3L, new BigDecimal("200")));
        assertAmount("300", service.getAsset(2, AssetType.USD).getAvailable());
        assertAmount("200", service.getAsset(3, AssetType.USD).getAvailable());

        assertFalse(service.tryTransfer(TransferType.AVAILABLE_TO_AVAILABLE,
                AssetType.USD, 3L, 2L, new BigDecimal("201")));
        assertAmount("300", service.getAsset(2, AssetType.USD).getAvailable());
        assertAmount("200", service.getAsset(3, AssetType.USD).getAvailable());
        assertTrue(service.checkTotalZero());
    }

    /** 负债账户的负数特权只限可用栏，冻结栏为 0 时不能转出。 */
    @Test
    void liabilityAccountShouldNotPayNegativeFromFrozenColumn() {
        AssetService service = new AssetService();
        // 负债账户冻结栏为 0，负数特权仅限可用栏，从冻结栏转出应失败
        assertFalse(service.tryTransfer(TransferType.FROZEN_TO_AVAILABLE,
                AssetType.USD, AssetService.LIABILITY_USER_ID, 2L, BigDecimal.ONE));
        assertAmount("0", service.getAsset(2, AssetType.USD).getAvailable());
        assertTrue(service.checkTotalZero());
    }

    /** 转账金额为零、负数或 null 时抛异常且资产不变。 */
    @Test
    void tryTransferShouldRejectNonPositiveAndNullAmount() {
        AssetService service = new AssetService();
        // 给用户 2 充值 100 美元
        service.deposit(2, AssetType.USD, new BigDecimal("100"));

        // 零金额充值抛 IllegalArgumentException
        assertThrows(IllegalArgumentException.class,
                () -> service.deposit(2, AssetType.USD, BigDecimal.ZERO));
        // 负数金额冻结抛 IllegalArgumentException
        assertThrows(IllegalArgumentException.class,
                () -> service.freeze(2, AssetType.USD, new BigDecimal("-10")));
        // null 金额解冻抛 NullPointerException
        assertThrows(NullPointerException.class,
                () -> service.unfreeze(2, AssetType.USD, null));

        assertAmount("100", service.getAsset(2, AssetType.USD).getAvailable());
        assertAmount("0", service.getAsset(2, AssetType.USD).getFrozen());
        assertTrue(service.checkTotalZero());
    }
}
