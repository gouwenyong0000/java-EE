package com.example.v2.client;

import com.example.v2.api.ResponseMatcher;
import com.example.v2.core.model.Command;
import com.example.v2.core.model.CommandIdempotency;

import java.time.Duration;
import java.util.Objects;

/**
 * 请求记录类，将命令、匹配器、超时时间和幂等性封装在一起。
 * <p>
 * 这是一个不可变记录类（record），用于在请求处理过程中传递上下文信息。
 * RequestExecutor 在执行请求及重试时使用同一份上下文。每次重发都会重新计算单次响应等待期限。
 *
 * <p>请求验证：</p>
 * <ul>
 *   <li>command 不能为空</li>
 *   <li>matcher 不能为空</li>
 *   <li>timeout 必须为正数</li>
 *   <li>idempotency 不能为空</li>
 * </ul>
 *
 * @param command 需要发送的命令
 * @param matcher 判断解码后的响应是否属于本次请求
 * @param timeout 每次成功写入命令后的响应等待时限
 * @param idempotency 设备重复执行该命令时的幂等性声明
 * @see Command
 * @see ResponseMatcher
 * @see CommandIdempotency
 * @see InstrumentClientImpl
 */
public record RequestContext(Command command, ResponseMatcher matcher, Duration timeout,
                             CommandIdempotency idempotency) {

    /**
     * 构造函数，验证参数有效性。
     *
     * @param command     命令，不能为空
     * @param matcher     响应匹配器，不能为空
     * @param timeout     超时时间，必须为正数，不能为空
     * @param idempotency 幂等性，不能为空
     * @throws NullPointerException     如果任何参数为空
     * @throws IllegalArgumentException 如果 timeout 不是正数
     */
    public RequestContext {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(matcher, "matcher");
        Objects.requireNonNull(timeout, "timeout");
        Objects.requireNonNull(idempotency, "idempotency");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be > 0");
        }
    }
}