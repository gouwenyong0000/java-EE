package com.example.v2.transport;

import java.io.IOException;

/**
 * 一次会话的双向字节流。每个实例只建连一次，断线后由工厂创建新实例。
 * 接收线程负责读，发送线程负责写，关闭连接必须能唤醒阻塞中的读操作。
 */
public interface Connection extends AutoCloseable {
    /** 建立连接，失败时抛出 {@link com.example.v2.core.exception.ConnectionException}。 */
    void connect();

    /** 读取一批字节，返回实际长度；返回 -1 表示对端已结束发送。 */
    int read(byte[] buffer) throws IOException;

    /** 写出一个完整协议帧。写入成功并不代表仪器已执行指令。 */
    void write(byte[] data) throws IOException;

    /** 仅反映本地传输状态，对端断线通常要等下一次读写才能发现。 */
    boolean isConnected();

    @Override
    void close();
}
