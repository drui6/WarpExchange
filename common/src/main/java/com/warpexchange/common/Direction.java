package com.warpexchange.common;

/**
 * 买卖方向：订单是买还是卖。
 */
public enum Direction {
    /** 买入：出价买 BTC，冻结 USD。 */
    BUY,
    /** 卖出：交出 BTC，冻结 BTC。 */
    SELL
}
