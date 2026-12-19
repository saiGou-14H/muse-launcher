package com.seekstars.muselauncher;

/** 账号配置 → 主界面的内部一次性协议登录请求（进程内传递，不放 Intent）。 */
public final class ProtocolLoginRequest {
    private static volatile long pendingAccountId = -1L;

    private ProtocolLoginRequest() {
    }

    public static void request(long accountId) {
        pendingAccountId = accountId;
    }

    public static long consume() {
        long id = pendingAccountId;
        pendingAccountId = -1L;
        return id;
    }
}
