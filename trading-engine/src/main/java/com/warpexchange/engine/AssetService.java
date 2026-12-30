package com.warpexchange.engine;

// 公共模型：资产实体、资产类型
import com.warpexchange.common.AssetEntity;
import com.warpexchange.common.AssetType;

// 金额类型
import java.math.BigDecimal;
// 按枚举索引的 Map：资产类型只有两种，用 EnumMap 更紧凑
import java.util.EnumMap;
// Map 接口
import java.util.Map;
// 并发安全的 Map：读操作可多线程
import java.util.concurrent.ConcurrentHashMap;

/**
 * 资产系统：交易引擎的账本，全系统改钱的唯一入口。
 *
 * <p>核心思想：所有资产变动都统一成一种操作——转账。
 * 充值是负债账户转给用户，冻结是可用转冻结，成交付款是
 * 买方冻结转卖方可用，撤单是冻结转回可用。只有一个入口，
 * 账就不容易错。
 *
 * <p>负债账户（userId = 1）记录所有用户权益的负数，
 * 使每种资产全系统总和恒为零。任何时刻总和不为零，
 * 说明账错了，立刻能发现，这叫对账。
 *
 * <p>写操作由交易引擎单线程调用，读操作可以多线程，
 * 所以用 ConcurrentHashMap 存账本。
 */
public class AssetService {

    /** 系统负债账户 ID。真实用户 ID 从 2 开始分配。 */
    public static final long LIABILITY_USER_ID = 1L;

    /** 转账类型：决定从哪一栏扣、加到哪一栏。 */
    public enum TransferType {
        /** 可用转可用：充值、提现、直接转账。 */
        AVAILABLE_TO_AVAILABLE,
        /** 可用转冻结：下单冻结。 */
        AVAILABLE_TO_FROZEN,
        /** 冻结转可用：撤单解冻、成交付款。 */
        FROZEN_TO_AVAILABLE
    }

    /** 账本：用户 ID → 资产类型 → 资产记录。 */
    private final Map<Long, EnumMap<AssetType, AssetEntity>> assets = new ConcurrentHashMap<>();

    /**
     * 取某个用户的某份资产，没有就新建一份零余额的。
     * 这样任何用户第一次被查到时自动开户，不用预先创建。
     */
    public AssetEntity getAsset(long userId, AssetType type) {
        return assets.computeIfAbsent(userId, id -> new EnumMap<>(AssetType.class))
                .computeIfAbsent(type, t -> new AssetEntity(userId, t));
    }

    /**
     * 取某个用户的全部资产（USD 和 BTC 两份），按资产类型索引。
     * 返回的是拷贝，外部改这个 Map 不会影响内部账本。
     */
    public Map<AssetType, AssetEntity> getAssets(long userId) {
        Map<AssetType, AssetEntity> result = new EnumMap<>(AssetType.class);
        // 每种资产都取一份，缺的自动开户
        for (AssetType type : AssetType.values()) {
            result.put(type, getAsset(userId, type));
        }
        // 返回拷贝后的资产 Map，外部修改不影响账本
        return result;
    }

    /**
     * 尝试转账：全系统改钱的唯一方法。
     *
     * @param type      转账类型，决定扣哪栏、加哪栏
     * @param assetType 资产类型 USD / BTC
     * @param fromUserId 出钱的用户
     * @param toUserId   收钱的用户；冻结/解冻时与出钱的是同一人
     * @param amount     金额，必须大于 0
     * @return true 转账成功；false 余额不足，什么都不改
     */
    public synchronized boolean tryTransfer(TransferType type, AssetType assetType,
                                            long fromUserId, long toUserId, BigDecimal amount) {
        // 转账金额不能为负
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        // 获取源用户资产
        AssetEntity from = getAsset(fromUserId, assetType);
        // 获取目标用户资产
        AssetEntity to = getAsset(toUserId, assetType);

        // 先算出从哪一栏扣、扣完剩多少
        BigDecimal fromBalance = switch (type) {
            case AVAILABLE_TO_AVAILABLE, AVAILABLE_TO_FROZEN -> from.getAvailable();
            case FROZEN_TO_AVAILABLE -> from.getFrozen();
        };
        // 余额不足直接返回 false。例外：负债账户的可用栏允许为负，
        // 因为用户充值就是从负债账户转出，它本来就记负数。
        boolean liabilityPays = fromUserId == LIABILITY_USER_ID
                && type != TransferType.FROZEN_TO_AVAILABLE;
        // 余额不足直接失败，什么都不改
        if (!liabilityPays && fromBalance.compareTo(amount) < 0) {
            return false;
        }

        // 扣出钱方
        switch (type) {
            case AVAILABLE_TO_AVAILABLE, AVAILABLE_TO_FROZEN ->
                    // 扣减出钱方可用余额
                    from.setAvailable(from.getAvailable().subtract(amount));
            case FROZEN_TO_AVAILABLE ->
                    // 扣减出钱方冻结余额
                    from.setFrozen(from.getFrozen().subtract(amount));
        }
        // 加收钱方。注意冻结时 from 和 to 是同一份资产，
        // 上面扣完可用，这里再加冻结，顺序不能反。
        switch (type) {
            case AVAILABLE_TO_AVAILABLE, FROZEN_TO_AVAILABLE ->
                    // 增加收钱方可用余额
                    to.setAvailable(to.getAvailable().add(amount));
            case AVAILABLE_TO_FROZEN ->
                    // 增加收钱方冻结余额
                    to.setFrozen(to.getFrozen().add(amount));
        }
        // 转账成功
        return true;
    }

    /** 充值：负债账户转给用户。 */
    public boolean deposit(long userId, AssetType type, BigDecimal amount) {
        return tryTransfer(TransferType.AVAILABLE_TO_AVAILABLE, type,
                LIABILITY_USER_ID, userId, amount);
    }

    /** 下单冻结：可用转冻结。余额不足返回 false，下单失败。 */
    public boolean freeze(long userId, AssetType type, BigDecimal amount) {
        return tryTransfer(TransferType.AVAILABLE_TO_FROZEN, type, userId, userId, amount);
    }

    /** 撤单解冻：冻结转回可用。 */
    public boolean unfreeze(long userId, AssetType type, BigDecimal amount) {
        return tryTransfer(TransferType.FROZEN_TO_AVAILABLE, type, userId, userId, amount);
    }

    /** 成交付款：出钱方冻结栏转入收钱方可用栏。 */
    public boolean payFrozenToAvailable(long fromUserId, long toUserId,
                                        AssetType type, BigDecimal amount) {
        return tryTransfer(TransferType.FROZEN_TO_AVAILABLE, type, fromUserId, toUserId, amount);
    }

    /**
     * 对账检查：每种资产全系统总和应为零。
     * 测试和调试时调用，总和不为零说明账错了。
     */
    public boolean checkTotalZero() {
        for (AssetType type : AssetType.values()) {
            BigDecimal total = BigDecimal.ZERO;
            // 遍历所有用户账户汇总该资产
            for (EnumMap<AssetType, AssetEntity> userAssets : assets.values()) {
                AssetEntity asset = userAssets.get(type);
                // 没开过户的资产不计入
                if (asset != null) {
                    total = total.add(asset.total());
                }
            }
            // 总和不为零说明账错了
            if (total.signum() != 0) {
                return false;
            }
        }
        // 全部资产总和为零，对账通过
        return true;
    }
}
