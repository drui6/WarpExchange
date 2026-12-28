package com.warpexchange.common;

/**
 * 订单状态：一笔订单从创建到结束的四种状态。
 */
public enum OrderStatus {
    /** 已挂单：一笔都没成交，在订单簿排队等待。 */
    OPEN,
    /** 部分成交：成交了一部分，剩余部分仍在订单簿排队。 */
    PARTIALLY_FILLED,
    /** 完全成交：未成交量归零，订单结束，移出活动名单。 */
    FULLY_FILLED,
    /** 已撤销：用户撤单成功，剩余未成交部分解冻退回，订单结束。 */
    CANCELLED
}
