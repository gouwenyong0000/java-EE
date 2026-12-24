package com.example.v1.api;

import com.example.v1.model.Response;

import java.time.Duration;
import java.util.concurrent.TimeoutException;

/**
 * 阻塞式数据监听接口。
 *
 * <p>适用于需要以同步方式等待下一条响应或事件的场景，典型使用方式是循环调用 take() 或 poll()。
 * 同一会话的读取者共享队列，每帧只会被其中一个读取者取走。取帧不会消耗发送者的应答信号，
 * 也不会移除回调队列中的通知。主动断开会唤醒阻塞读取者并报告 SocketClientException。
 * 自动重连沿用当前队列，主动断开后重新初始化则需重新获取监听句柄。
 */
public interface BlockingDataListener {
    /**
     * 阻塞直到有新的响应数据可取。 常用于后台接收线程将响应放入队列后，调用方按顺序消费数据。
     */
    Response take() throws InterruptedException;

    /**
     * 在指定超时时间内等待数据；如果超时则抛出 TimeoutException。 适合用来避免长期阻塞导致调用线程卡住。
     *
     * @param timeout 单次取帧的最长等待时间。传 {@code Duration.ZERO} 立即检查，队列为空时抛出 {@code TimeoutException}
     */
    Response poll(Duration timeout) throws InterruptedException, TimeoutException;
}
