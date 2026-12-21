package com.chuansuo.root;

/** 应用与系统进程内模块的内存控制协议；不落盘保存授权状态。 */
public final class MockLocationProtocol {
    public static final int VERSION = 1;
    public static final String PACKAGE_NAME = "com.chuansuo.app";
    public static final String PROVIDER = "gps";
    public static final String COMMAND = "com.chuansuo.app.root.MOCK_CONTROL";
    public static final String REQUEST_VERSION = "request_version";
    public static final String RESPONSE_VERSION = "response_version";
    public static final String ENABLED = "enabled";
    public static final String TOKEN = "token";
    public static final String PROBE = "probe";
    public static final String PROBE_PROVIDER = "chuansuo_root_probe";

    private MockLocationProtocol() {}
}
