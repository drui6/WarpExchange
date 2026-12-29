package com.warpexchange.common.event;

/**
 * 已处理通知：引擎处理完一个定序事件后发布。
 *
 * <p>下游收到通知时引擎状态已更新，
 * 此时查询盘口、资产拿到的一定是新状态。
 * 挂单、撤单不产生交事件，靠这条通知触发快照刷新。
 *
 * @param sequenceId 已处理事件序号
 * @param type       事件类型
 */
public record ProcessedEvent(long sequenceId, EventType type) {
}
