package com.warpexchange.common.event;

// 金额类型：成交价与成交数量
import java.math.BigDecimal;

/**
 * 成交事件：引擎撮合成功后发布，供行情、推送等下游消费。
 *
 * @param sequenceId    触发成交的定序事件序号，下游可据此去重
 * @param takerOrderId  主动吃单的订单号
 * @param makerOrderId  被动挂单的订单号
 * @param price         成交价，取 Maker 价格
 * @param quantity      成交数量
 * @param createdAt     成交时间，取定序事件时间，保证重放一致
 */
public record TradeEvent(long sequenceId, long takerOrderId, long makerOrderId,
                         BigDecimal price, BigDecimal quantity, long createdAt) {
}
