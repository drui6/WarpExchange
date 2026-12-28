package com.warpexchange.engine;

// 订单实体：成交双方都是订单
import com.warpexchange.common.OrderEntity;
// 金额类型
import java.math.BigDecimal;

/**
 * 撮合结果：一笔成交的记录。
 *
 * @param takerOrder 主动吃单的新订单（刚进来的）
 * @param makerOrder 被吃掉的挂单（先在订单簿排队的）
 * @param price      成交价，按 maker 的价格，先挂单的人价格说了算
 * @param quantity   本次成交数量
 */
public record MatchResult(OrderEntity takerOrder, OrderEntity makerOrder,
                          BigDecimal price, BigDecimal quantity) {
}
