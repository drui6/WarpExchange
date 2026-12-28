package com.warpexchange.common;

/**
 * 资产类型：系统目前只支持 USD 和 BTC 两种资产。
 */
public enum AssetType {
    /** 美元：计价和结算货币，买单冻结它。 */
    USD,
    /** 比特币：交易标的，卖单冻结它。 */
    BTC
}
