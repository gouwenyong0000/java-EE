package com.example.v2.client;

import com.example.v2.core.model.CommandIdempotency;

/**
 * 命令重发策略，判断当前命令能否在连接恢复后再次发送。
 *
 * <p>例如，网络层重连尝试了三次才成功，随后重新发送一次查询命令，
 * 该命令只消耗一次重发机会。非幂等或幂等性未知的命令均不自动重发。</p>
 *
 * @param maxRetries 单条命令的最大重发次数，首次发送不计入
 * @see RequestExecutor
 */
record RequestRetryPolicy(int maxRetries) {
    /** 仅在连接失败后调用。{@code retries} 表示此前已执行的重发次数。 */
    boolean canRetry(CommandIdempotency idempotency, int retries) {
        return idempotency == CommandIdempotency.IDEMPOTENT && retries < maxRetries;
    }
}
