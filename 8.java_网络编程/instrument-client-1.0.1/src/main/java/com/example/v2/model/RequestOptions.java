package com.example.v2.model;

import java.time.Duration;

/**
 * @param timeout 单次写入成功后的应答等待时限
 * @param idempotent 业务方确认可以安全重复执行
 * @param maxRetries 首次尝试之外允许的命令重发次数
 */
public record RequestOptions(Duration timeout, boolean idempotent, int maxRetries) {
    public RequestOptions {
        if (timeout.isZero() || timeout.isNegative() || timeout.compareTo(Duration.ofNanos(Long.MAX_VALUE)) > 0
                || maxRetries < 0 || (!idempotent && maxRetries != 0))
            throw new IllegalArgumentException("invalid timeout or unsafe retries");
    }
}
