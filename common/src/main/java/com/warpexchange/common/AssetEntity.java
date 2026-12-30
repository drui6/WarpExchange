package com.warpexchange.common;

// 金额类型：钱不能用 double，必须用 BigDecimal
import java.math.BigDecimal;
// 空值检查工具：构造和 setter 快速失败
import java.util.Objects;

/**
 * 资产实体：表示某个用户持有的一种资产。
 *
 * <p>每个用户有两份资产记录：一份 USD，一份 BTC。
 * 每份资产分两栏：
 * <ul>
 *   <li>可用（available）：可以自由下单、提现的钱；</li>
 *   <li>冻结（frozen）：下单时先扣住的钱，成交或撤单后才释放。</li>
 * </ul>
 *
 * <p>为什么要冻结：下买单时先把钱冻住，防止同一笔钱下十个单，
 * 成交了却没钱付。冻结的钱还在你名下，只是暂时不能动。
 *
 * <p>注意：系统有一个特殊的"负债账户"（userId = 1），它的可用余额
 * 是负数，记录所有用户权益的负数，使全系统每种资产总和恒为零，
 * 方便对账。所以本类不禁止负数，余额够不够由资产系统判断。
 */
public class AssetEntity {
    /** 资产所属用户 ID。1 是系统负债账户。 */
    private final long userId;
    /** 资产类型：USD 或 BTC。 */
    private final AssetType type;
    /** 可用余额。普通用户不能为负，负债账户为负。 */
    private BigDecimal available;
    /** 冻结余额：下单冻结、尚未成交或撤销的金额。 */
    private BigDecimal frozen;

    /**
     * 创建一份余额为零的资产记录。
     *
     * @param userId 用户 ID
     * @param type   资产类型，不能为 null
     */
    public AssetEntity(long userId, AssetType type) {
        this.userId = userId;
        // 资产类型不能为 null，传空立即失败
        this.type = Objects.requireNonNull(type);
        // 初始可用余额为零
        this.available = BigDecimal.ZERO;
        // 初始冻结余额为零
        this.frozen = BigDecimal.ZERO;
    }

    /** 总资产 = 可用 + 冻结。 */
    public BigDecimal total() {
        return available.add(frozen);
    }

    /** 资产所属用户 ID。 */
    public long getUserId() { return userId; }

    /** 资产类型（USD / BTC）。 */
    public AssetType getType() { return type; }

    /** 可用余额。 */
    public BigDecimal getAvailable() { return available; }

    /**
     * 设置可用余额。只应由资产系统的转账方法调用，
     * 业务代码不要直接改余额，要走转账，保证账目平衡。
     */
    public void setAvailable(BigDecimal available) {
        this.available = Objects.requireNonNull(available);
    }

    /** 冻结余额。 */
    public BigDecimal getFrozen() { return frozen; }

    /** 设置冻结余额。同样只应由资产系统调用。 */
    public void setFrozen(BigDecimal frozen) {
        this.frozen = Objects.requireNonNull(frozen);
    }
}
