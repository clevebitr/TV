package com.fongmi.android.tv.metadata;

/**
 * Provider 能力声明：编排器与聚合据此挑选候补来源，不再按类型零散判断。
 * 只声明来源真实具备的能力，避免编排器把请求浪费在不支持的接口上。
 */
public enum MetadataCapability {

    /** 能返回用户短评。 */
    REVIEWS,

    /** 能返回分集列表（集标题、播出日期等）。 */
    EPISODES,

    /** 能返回分集剧照，可在分集剧照缺口时作为回退来源。 */
    EPISODE_STILLS,

    /** 能解析或回传 IMDb 编号。 */
    IMDB_ID,

    /** 基础详情先返回，短评、演职员或剧照等增强资料随后异步到达。 */
    ASYNC_ENHANCEMENT
}
