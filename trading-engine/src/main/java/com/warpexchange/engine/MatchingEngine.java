package com.warpexchange.engine;

// 公共模型：买卖方向、订单实体
import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderEntity;

// 金额类型
import java.math.BigDecimal;
// 动态数组列表：收集撮合结果
import java.util.ArrayList;
// 比较器：定义订单簿排序规则
import java.util.Comparator;
// 列表接口
import java.util.List;
// Map 接口：取对手盘队头
import java.util.Map;
// 红黑树：订单簿按价格和定序号有序
import java.util.TreeMap;

/**
 * 撮合引擎：维护订单簿，把买卖单配对成交。
 *
 * <p>订单簿两排队伍：
 * <ul>
 *   <li>买盘：出价高的排前面，同价先来先成交；</li>
 *   <li>卖盘：要价低的排前面，同价先来先成交。</li>
 * </ul>
 * 这叫价格优先、时间优先，是交易所公平性的核心规则。
 *
 * <p>新订单叫 Taker（主动吃单），挂在簿上的叫 Maker（被动挂单）。
 * Taker 先去对手盘从队头开始吃：价格够就以 Maker 的价格成交，
 * 吃完一个再吃下一个；价格不够或对手盘空了，
 * 剩余部分转 Maker 挂进自己的盘排队。
 *
 * <p>数据结构用 TreeMap（红黑树）：插入、删除、取队头都是 O(logN)，
 * 排序规则写在 Comparator 里，业务代码因此很简单。
 *
 * <p>本类只算撮合结果并更新订单的未成交量，不动资产。
 * 划账由清算系统拿着撮合结果去做。
 */
public class MatchingEngine {

    /**
     * 订单簿排序键：价格 + 定序号。定序号保证同价时先来先成交。
     *
     * @param price      限价价格
     * @param sequenceId 定序号
     */
    private record OrderKey(BigDecimal price, long sequenceId) {
    }

    /** 买盘：价格从高到低，同价定序号从小到大。 */
    private final TreeMap<OrderKey, OrderEntity> buyBook = new TreeMap<>(
            Comparator.comparing(OrderKey::price, Comparator.reverseOrder())
                    .thenComparingLong(OrderKey::sequenceId));

    /** 卖盘：价格从低到高，同价定序号从小到大。 */
    private final TreeMap<OrderKey, OrderEntity> sellBook = new TreeMap<>(
            Comparator.comparing(OrderKey::price)
                    .thenComparingLong(OrderKey::sequenceId));

    /**
     * 处理一笔新订单：先撮合，吃不完的挂进订单簿。
     *
     * @param taker 新订单（资产已冻结、已登记活动名单）
     * @return 撮合结果列表，可能为空（没配上）、一笔或多笔（大单吃多个小单）
     */
    public List<MatchResult> processOrder(OrderEntity taker) {
        List<MatchResult> results = new ArrayList<>();
        // 对手盘：买单去卖盘找，卖单去买盘找
        TreeMap<OrderKey, OrderEntity> opponentBook =
                taker.getDirection() == Direction.BUY ? sellBook : buyBook;

        // 只要 taker 还有量且对手盘不空，就继续吃
        while (taker.getUnfilledQuantity().signum() > 0 && !opponentBook.isEmpty()) {
            // 对手盘队头：卖盘最低价，或买盘最高价
            Map.Entry<OrderKey, OrderEntity> first = opponentBook.firstEntry();
            OrderEntity maker = first.getValue();

            // 价格交叉检查：买单出价必须 >= 卖单要价才成交，反之亦然。
            // BigDecimal 比较必须用 compareTo，不能用 equals，
            // 因为 1.2 和 1.20 数值相等但 equals 判不等。
            boolean priceCrossed = taker.getDirection() == Direction.BUY
                    ? taker.getPrice().compareTo(maker.getPrice()) >= 0
                    : taker.getPrice().compareTo(maker.getPrice()) <= 0;
            // 价格不交叉说明后面更不可能成交，停止吃单
            if (!priceCrossed) {
                break;
            }

            // 成交量取两者未成交量的较小值，成交价用 maker 的价格
            BigDecimal quantity = taker.getUnfilledQuantity().min(maker.getUnfilledQuantity());
            // 成交价用 maker 的挂单价，taker 不吃亏
            BigDecimal price = maker.getPrice();
            // 扣减 taker 未成交量
            taker.fill(quantity);
            // 扣减 maker 未成交量
            maker.fill(quantity);
            // 记录这笔成交结果，交给清算划账
            results.add(new MatchResult(taker, maker, price, quantity));

            // maker 吃完了就移出订单簿，继续吃下一个
            if (maker.getUnfilledQuantity().signum() == 0) {
                opponentBook.pollFirstEntry();
            }
        }

        // taker 还剩未成交量：挂进自己的盘排队，等对手来吃
        if (taker.getUnfilledQuantity().signum() > 0) {
            TreeMap<OrderKey, OrderEntity> ownBook =
                    taker.getDirection() == Direction.BUY ? buyBook : sellBook;
            // 剩余部分挂进自己的盘，等待对手来吃
            ownBook.put(new OrderKey(taker.getPrice(), taker.getSequenceId()), taker);
        }
        // 返回本次全部成交结果
        return results;
    }

    /**
     * 撤单时把订单从订单簿摘下来。
     *
     * @return true 摘到了；false 簿上没有（可能已完全成交）
     */
    public boolean removeFromBook(OrderEntity order) {
        TreeMap<OrderKey, OrderEntity> book =
                order.getDirection() == Direction.BUY ? buyBook : sellBook;
        // 按价格与定序号从对应订单簿摘除
        return book.remove(new OrderKey(order.getPrice(), order.getSequenceId())) != null;
    }

    /** 买盘快照：按排队顺序的订单列表，供 API 显示盘口。 */
    public List<OrderEntity> getBuyBook() {
        return List.copyOf(buyBook.values());
    }

    /** 卖盘快照：按排队顺序的订单列表，供 API 显示盘口。 */
    public List<OrderEntity> getSellBook() {
        return List.copyOf(sellBook.values());
    }
}
