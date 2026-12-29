package com.example.v2.engine;

import com.example.v2.model.Response;
import com.example.v2.protocol.FrameDecoder;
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
 *   <li>将解码后的响应交给 ResponseRouter 分发</li>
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
 * @see FrameDecoder
 * @see ResponseRouter
 */
final class FrameReceiver implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(FrameReceiver.class);

    private final Connection connection;
    private final FrameDecoder decoder;
    private final PendingRequests pending;
    private final ResponseRouter dispatcher;
    // 当前接收线程独占，下一次 read 会覆盖数组。解码器必须复制需要跨读取保留的字节。
    private final byte[] buffer;
    private final Consumer<Throwable> errorHandler;
    // volatile 让接收线程看到 stop 写入的标记。解除阻塞的 read 仍要由生命周期管理器关闭连接。
    long frameLimit = Long.MAX_VALUE;
    private volatile long partialSince;
    private volatile boolean running = true;

    /**
     * 构造函数。
     *
     * @param connection   数据连接
     * @param decoder      协议解码器
     * @param pending      本连接的请求登记表，读取后立即固定本批归属
     * @param dispatcher   响应分发器
     * @param bufferSize   接收缓冲区大小
     * @param errorHandler 错误处理回调
     */
    FrameReceiver(Connection connection, FrameDecoder decoder, PendingRequests pending, ResponseRouter dispatcher,
             int bufferSize, Consumer<Throwable> errorHandler) {
        // ① 绑定本次会话的传输。循环始终从这个对象读取，重连时由新的接收线程接管新连接。
        this.connection = Objects.requireNonNull(connection);
        // ② 保存本会话独占的解码器，跨多次读取保留尚未拼齐的字节。
        this.decoder = Objects.requireNonNull(decoder);
        // ③ 校验完整帧的投递入口，接收循环无需了解具体请求或监听器。
        this.pending = Objects.requireNonNull(pending);
        this.dispatcher = Objects.requireNonNull(dispatcher);
        // ④ 分配可复用的读取数组。它限制单次读取量，协议允许的帧长由解码器判断。
        this.buffer = new byte[bufferSize];
        // ⑤ 保存故障回调，使读写层能把异常交还给创建此接收线程的会话。
        this.errorHandler = Objects.requireNonNull(errorHandler);
    }

    /**
     * 停止接收。
     * <p>
     * 设置 running = false，接收线程会在下次循环检查时退出。
     * 如果线程正阻塞在 read() 上，需要调用者额外关闭连接以唤醒线程。
     */
    void stop() {
        // ① 更新 volatile 标志，让接收循环在下次检查时退出。若正在阻塞读取，还需由会话管理器关闭传输。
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
        // ① 记录本轮接收使用的缓冲区大小，方便区分单次读取上限与协议帧长。
        log.debug("receiver started, bufferSize={}", buffer.length);

        boolean partial = false;
        PendingRequest partialOwner = null;
        try {
            // ② 每次读取前检查停止标志，空闲时也持续监听服务端主动推送。
            while (running) {
                final int bytesRead;
                try {
                    // ③ 在接收线程阻塞读取，调用方无需持有发送锁或给出读许可。
                    bytesRead = connection.read(buffer);
                } catch (SocketTimeoutException timeout) {
                    // ④ 自定义传输的单次读超时只说明暂时没有数据，保留解码缓存并继续监听。
                    // 默认 TCP 实现未配置 SO_TIMEOUT，业务应答到期由发送线程单独处理。
                    continue;
                }
                // ⑤ 负值表示对端已经结束输出。转入故障处理，避免在 EOF 上反复读取。
                if (bytesRead < 0) {
                    throw new IOException("remote peer closed connection");
                }
                // ⑥ 阻塞传输应返回实际字节数或 EOF，拒绝持续返回零导致的空转。
                if (bytesRead == 0) {
                    throw new IOException("blocking transport returned zero bytes");
                }

                // ⑦ 在解码前固定批次归属。若 A 的首帧唤醒发送者并登记了 B，同批后续帧仍属于 A。
                if (frameExpired(frameLimit)) {
                    dispatcher.metrics.timeouts.increment();
                    throw new com.example.v2.exception.ConnectionException(
                            com.example.v2.exception.ErrorCode.FRAME_TIMEOUT, "组帧超时", null, true);
                }
                dispatcher.metrics.lastRead = System.nanoTime();
                dispatcher.metrics.receivedBytes.add(bytesRead);
                PendingRequest batch = pending.snapshot();
                if (log.isTraceEnabled()) {
                    log.trace("received {} bytes", bytesRead);
                }

                // ⑧ 只解码本次写入的区间，数组尾部可能保留上一次读取的字节。
                // 拆包时解码器暂存半帧，粘包时一次可以返回多帧。
                List<Response> frames;
                try {
                    frames = decoder.decode(buffer, 0, bytesRead);
                } catch (RuntimeException failure) {
                    dispatcher.metrics.decodeFailures.increment();
                    throw failure;
                }
                dispatcher.metrics.received.add(frames.size());
                // 同一半帧后续分片不能延长截止时间。完整帧之后的尾部单独开始计时。
                if (!decoder.hasPartialFrame()) partialSince = 0;
                else if (!partial || !frames.isEmpty() || decoder.discardedPartialFrame())
                    partialSince = dispatcher.metrics.lastRead;
                // ⑨ 按解码顺序处理完整帧。列表为空时直接进入下一次读取。
                PendingRequest owner = partial && !decoder.discardedPartialFrame() ? partialOwner : batch;
                for (var frame : frames) {
                    // ⑩ 分发上一帧期间可能已发生主动断开，逐帧复查后尽早放弃剩余旧帧。
                    if (!running) {
                        break;
                    }
                    // ⑪ 同步交给分发器先匹配请求。业务监听回调由分发器另行排队执行。
                    dispatcher.dispatch(pending, owner, frame);
                    // 只有首帧能接续上次留下的半帧，其他帧都从本次读取开始。
                    owner = batch;
                }
                partial = decoder.hasPartialFrame();
                // 请求已经结束时不要通过半帧继续持有其 Future 和匹配器。
                partialOwner = partial && owner == pending.snapshot() ? owner : null;
            }
        } catch (Exception t) {
            // ⑫ 主动停止后关闭传输也可能使 read() 抛错。只有运行标志仍为真时才按故障上报。
            if (running) {
                // ⑬ 先记录失败信息，再将完整异常传回会话管理器，由它核对会话身份并通知等待方。
                log.debug("client={} receiver stopped cause={}", dispatcher.metrics.clientId, t.getClass().getSimpleName());
                errorHandler.accept(t);
            }
        } catch (Error fatal) {
            // 用户解码器或匹配器抛出 Error 时同样要撤销会话。保留原错误交给线程的未捕获异常处理器。
            try {
                if (running) errorHandler.accept(fatal);
            } catch (RuntimeException cleanup) {
                fatal.addSuppressed(cleanup);
            }
            throw fatal;
        } finally {
            // ⑭ 无论主动退出还是异常退出，都清除运行标志并记录接收线程结束。
            running = false;
            log.debug("receiver stopped");
        }
    }

    boolean frameExpired(long limit) {
        long start = partialSince;
        return running && start != 0 && System.nanoTime() - start >= limit;
    }
}
