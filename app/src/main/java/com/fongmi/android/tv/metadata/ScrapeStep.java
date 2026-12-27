package com.fongmi.android.tv.metadata;

/** 刮削面板单来源重试步骤。 */
public enum ScrapeStep {
    /** 清除该来源搜索/映射/未命中与对应详情缓存，重跑搜索、准入、详情并按当前角色合并。 */
    ALL,
    /** 只清搜索与未命中并重新搜索；映射或详情变化时再拉取详情。 */
    SEARCH,
    /** 保留映射，清对应详情缓存后强制重拉详情与异步增强。 */
    DETAIL,
    /** 仅声明 ASYNC_ENHANCEMENT 的来源可用，只接收短评、演员与剧照等异步增强。 */
    ENHANCEMENT
}
