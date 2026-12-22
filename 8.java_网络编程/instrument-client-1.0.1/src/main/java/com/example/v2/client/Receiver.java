package com.example.v2.client;

import com.example.v2.core.model.Response;
import com.example.v2.protocol.ProtocolDecoder;
import com.example.v2.transport.Connection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 数据接收器，负责从连接读取数据并解码。
 *
 * <p>职责：</p>
 * <ul>
 *   <li>在独立线程中运行，持续从连接读取数据</li>
 *   <li>使用协议解码器将字节数据转换为 Response 对象</li>
 *   <li>将解码后的响应交给 ResponseDispatcher 分发</li>
 *   <li>处理连接断开、读取错误等情况</li>
 * </ul>
 *
 * <p>生命周期：</p>
 * <ol>
 *   <li>创建时指定连接、解码器、分发器等组件</li>
 *   <li>由客户端为每次连接创建一个独立的接收线程</li>
 *   <li>接收线程持续读取数据，直到 stop() 被调用或连接断开</li>
 *   <li>发生错误时调用 errorHandler 回调</li>
 * </ol>
 *
 * <p>性能优化：</p>
 * <ul>
 *   <li>循环中不重复调用 isConnected()，依赖 read() 的阻塞语义</li>
 *   <li>buffer 在构造函数中预分配，避免每次创建</li>
 * </ul>
 *
 * @see Connection
 * @see ProtocolDecoder
 * @see ResponseDispatcher
 */
final class Receiver implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(Receiver.class);

    private final Connection connection;
    private final ProtocolDecoder decoder;
    private final Consumer<Response> dispatcher;
    // 当前接收线程独占，下一次 read 会覆盖数组。解码器必须复制需要跨读取保留的字节。
    private final byte[] buffer;
    private final Consumer<Throwable> errorHandler;
    // volatile 让接收线程看到 stop 写入的标记。解除阻塞的 read 仍要由生命周期管理器关闭连接。
    private volatile boolean running = true;

    /**
     * 构造函数。
     *
     * @param connection   数据连接
     * @param decoder      协议解码器
     * @param dispatcher   响应分发器
     * @param bufferSize   接收缓冲区大小
     * @param errorHandler 错误处理回调
     */
    Receiver(Connection connection, ProtocolDecoder decoder, Consumer<Response> dispatcher,
             int bufferSize, Consumer<Throwable> errorHandler) {
        this.connection = Objects.requireNonNull(connection);
        this.decoder = Objects.requireNonNull(decoder);
        this.dispatcher = Objects.requireNonNull(dispatcher);
        this.buffer = new byte[bufferSize];
        this.errorHandler = Objects.requireNonNull(errorHandler);
    }

    /**
     * 停止接收。
     * <p>
     * 设置 running = false，接收线程会在下次循环检查时退出。
     * 如果线程正阻塞在 read() 上，需要调用者额外关闭连接以唤醒线程。
     */
    void stop() {
        running = false;
    }

    /**
     * 接收循环。
     * <p>
     * 持续从连接读取数据，解码并分发，直到 stop() 被调用或连接断开。
     *
     * <p>退出条件：</p>
     * <ul>
     *   <li>running 被设为 false（stop() 被调用）</li>
     *   <li>read() 返回 -1（对端关闭连接）</li>
     *   <li>读取发生非超时 I/O 异常，或解码、分发过程中抛出异常</li>
     * </ul>
     */
    @Override
    public void run() {
        log.debug("receiver started, bufferSize={}", buffer.length);

        try {
            while (running) {
                final int bytesRead;
                try {
                    bytesRead = connection.read(buffer);
                } catch (SocketTimeoutException timeout) {
                    // 自定义传输可配置读超时。空闲时继续监听，由发送线程单独判断应答是否超时。
                    // 默认 TcpConnection 没有设置 SO_TIMEOUT，关闭连接会解除阻塞。
                    continue;
                }
                if (bytesRead < 0) {
                    throw new IOException("remote peer closed connection");
                }
                if (bytesRead == 0) {
                    continue;
                }

                if (log.isTraceEnabled()) {
                    log.trace("received {} bytes", bytesRead);
                }

                // 只有 [0, bytesRead) 是本次数据，数组尾部可能仍是上一次读取的内容。
                // 一次读取可能只有半帧，也可能包含多帧。解码器跨循环保留尚未凑齐的数据。
                List<Response> frames = decoder.decode(buffer, 0, bytesRead);
                for (var frame : frames) {
                    // 处理同一批帧期间也可能发生主动断开，逐帧检查可尽早停止分发。
                    if (!running) {
                        break;
                    }
                    dispatcher.accept(frame);
                }
            }
        } catch (Exception t) {
            // 主动停止后关闭传输也会使 read 抛出异常，此时无需启动故障恢复。
            if (running) {
                log.warn("receiver stopped due to error: {}", t.getMessage());
                errorHandler.accept(t);
            }
        } finally {
            running = false;
            log.debug("receiver stopped");
        }
    }
}