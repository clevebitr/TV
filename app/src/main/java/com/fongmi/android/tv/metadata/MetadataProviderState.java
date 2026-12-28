package com.fongmi.android.tv.metadata;

/** 来源可用状态：由 Provider 的开关与 Key 配置推导，面板与诊断共用。 */
public enum MetadataProviderState {
    /** 已启用且配置完整，可直接请求。 */
    AVAILABLE,
    /** 用户关闭了该来源。 */
    DISABLED,
    /** 来源需要 API Key 但尚未填写。 */
    MISSING_KEY
}
