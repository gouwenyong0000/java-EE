package com.example.v2.transport;

import java.io.IOException;

/**
 * 一次会话的双向字节流。每个实例只建连一次，断线后由工厂创建新实例。
 * 接收线程负责读，发送线程负责写，close 必须能从另一线程及时解除阻塞中的连接、读取和写入操作。
 */
public interface Connection extends AutoCloseable {
    /** ① 为本次会话建立传输，失败时抛出 {@link com.example.v2.core.exception.ConnectionException}。 */
    void connect();

    /**
     * ① 将一批字节写入接收数组。② 非空数组应返回正长度，-1 表示对端结束发送，帧边界由解码器判定。
     *
     * @param buffer 接收线程提供的可写数组，从下标零开始填充，仅返回值指定的字节有效
     */
    int read(byte[] buffer) throws IOException;

    /**
     * ① 写出完整协议帧。② 写入失败时上报异常，对端可能已收到部分数据，传输层不能盲目重发。
     *
     * @param data 本次待写出的完整协议帧，已包含协议需要的分隔符或帧头等字段
     */
    void write(byte[] data) throws IOException;

    /** ① 查询本地传输状态，远端断线通常要等下一次读写才能发现。 */
    boolean isConnected();

    /** ① 释放传输并唤醒阻塞读写，不等待调用方线程退出。② 容许清理路径重复调用，后续握手由新实例负责。 */
    @Override
    void close();
}
