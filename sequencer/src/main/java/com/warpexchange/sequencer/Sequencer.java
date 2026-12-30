package com.warpexchange.sequencer;

// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// 定序事件格式：发号就是构造它
import com.warpexchange.common.event.SequencedEvent;

// 金额类型
import java.math.BigDecimal;

/**
 * 定序器：给所有请求排队发号，保证全系统看到同一个顺序。
 *
 * <p>为什么需要它：多个用户同时下单，谁先谁后必须有个唯一裁判，
 * 否则两台引擎看到的顺序不同，撮合结果就不同，账就对不上。
 * 定序器按接收顺序发全局递增的 sequenceId，下游严格按号处理。
 *
 * <p>previousId 把事件串成链：每个事件记住上一个的序号。
 * 引擎处理时发现 previousId 和自己上次处理的不一致，
 * 就知道中间丢了事件，去数据库补回来再继续。
 *
 * <p>发号方法 synchronized 串行：发号本身必须一个一个来，
 * 并发发号会乱序。发号只是自增加构造对象，极快，不成瓶颈。
 *
 * <p>当前是纯内存版。接中间件后，发号同时落库 MySQL 并发 Kafka，
 * 重启时从数据库查最大序号继续发，不会重号。
 */
public class Sequencer {

    /** 上一个已发出的序号，0 表示还没发过。 */
    private long lastSequenceId;

    /** 全新启动：从 1 开始发号。 */
    public Sequencer() {
        this(0);
    }

    /**
     * 恢复启动：传入数据库里已有的最大序号，从它之后继续发。
     *
     * @param lastSequenceId 已发出的最大序号
     */
    public Sequencer(long lastSequenceId) {
        this.lastSequenceId = lastSequenceId;
    }

    /**
     * 给充值请求发号。
     *
     * @param userId    充值用户 ID
     * @param assetType 资产类型
     * @param amount    充值金额
     * @return 带定序号和链信息的充值事件
     */
    public synchronized SequencedEvent sequenceDeposit(long userId, AssetType assetType,
                                                       BigDecimal amount) {
        long sequenceId = ++lastSequenceId;
        // 序号自增并组装充值事件，previousId 指向上一个序号
        return SequencedEvent.deposit(sequenceId, sequenceId - 1,
                System.currentTimeMillis(), userId, assetType, amount);
    }

    /**
     * 给下单请求发号。订单号就用定序号，天然唯一。
     *
     * @param userId    下单用户 ID
     * @param direction 买卖方向
     * @param price     限价价格
     * @param quantity  下单数量
     * @return 带定序号和链信息的下单事件
     */
    public synchronized SequencedEvent sequenceCreateOrder(long userId, Direction direction,
                                                           BigDecimal price, BigDecimal quantity) {
        long sequenceId = ++lastSequenceId;
        // 序号自增并组装下单事件，订单号即定序号
        return SequencedEvent.createOrder(sequenceId, sequenceId - 1,
                System.currentTimeMillis(), userId, direction, price, quantity);
    }

    /**
     * 给撤单请求发号。
     *
     * @param userId  撤单用户 ID
     * @param orderId 要撤的订单 ID
     * @return 带定序号和链信息的撤单事件
     */
    public synchronized SequencedEvent sequenceCancelOrder(long userId, long orderId) {
        long sequenceId = ++lastSequenceId;
        // 序号自增并组装撤单事件
        return SequencedEvent.cancelOrder(sequenceId, sequenceId - 1,
                System.currentTimeMillis(), userId, orderId);
    }

    /** 当前已发出的最大序号，供监控和恢复核对。 */
    public synchronized long getLastSequenceId() {
        return lastSequenceId;
    }
}
