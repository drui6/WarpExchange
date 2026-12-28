package com.warpexchange.common.event;

/**
 * 事件类型：能改变引擎状态的只有这三种操作。
 * 引擎重放历史事件恢复状态时，按类型分发处理。
 */
public enum EventType {
    /** 充值到账。 */
    DEPOSIT,
    /** 下单。 */
    CREATE_ORDER,
    /** 撤单。 */
    CANCEL_ORDER
}
