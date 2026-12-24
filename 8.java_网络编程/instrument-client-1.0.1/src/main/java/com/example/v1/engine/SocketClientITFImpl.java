package com.example.v1.engine;

import com.example.v1.api.BlockingDataListener;
import com.example.v1.api.ClientITF;
import com.example.v1.api.DataListener;
import com.example.v1.model.BinaryResponse;
import com.example.v1.model.Command;
import com.example.v1.model.Response;
import com.example.v1.protocol.Protocol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/**
 * 单台仪器的同步 TCP 客户端。发送线程串行写入并匹配应答，接收线程持续解帧。
 * 连接、发送、接收和关闭的流程都在这里，协议负责处理字节与帧之间的转换。
 *
 * <h2>并发读写时序</h2>
 * <pre>
 * 调用线程   W1 取得发送权 → W2 登记请求 → W3 写出 → W4 等信号、取帧匹配 → W5 清理并归还发送权
 * 接收线程   R1 阻塞读 → R2 按协议解帧 → R3 候选帧入队并通知 W4 → 返回 R1
 * 回调线程   从独立队列取完整帧 → 逐个调用监听器
 * </pre>
 * <p>W、R 只表示各自线程的执行顺序。接收线程从建连成功开始运行，
 * R3 可能早于 W4。没有命令时也能收到主动推送、识别远端关闭。
 *
 * <h2>锁的使用约定</h2>
 * <ul>
 *   <li>客户端监视器保护会话切换、请求登记和分发。握手、阻塞读写、等待许可、
 *       执行匹配器和回调都在该锁外进行，关闭路径无需取得发送许可。</li>
 *   <li>协议锁保护解码状态。释放协议锁后才进入客户端临界区分发帧。</li>
 *   <li>投递和关闭可以先取客户端锁再取队列锁。消费者取帧后先退出队列锁，
 *       再匹配或调用监听器，避免反向嵌套。</li>
 * </ul>
 */
public final class SocketClientITFImpl implements ClientITF {
    private static final Logger log = LoggerFactory.getLogger(SocketClientITFImpl.class);
    private static final Duration HARD_TIMEOUT = Duration.ofMinutes(5);
    // 所有 V1 客户端共用一个守护调度线程。任务只负责关闭到期的 Socket，
    // 不在这里运行用户匹配器、监听器或重连等待，否则会推迟其他连接的超时处理。
    private static final ScheduledThreadPoolExecutor REQUEST_TIMEOUT_SCHEDULER = new ScheduledThreadPoolExecutor(1, task -> {
        // ① 给超时线程固定命名，排查线程栈时可以区分定时任务和各连接的接收线程。
        Thread thread = new Thread(task, "instrument-v1-request-timeout");
        // ② 设为守护线程，避免应用退出时仅因调度器仍在等待任务而保留 JVM。
        thread.setDaemon(true);
        // ③ 将尚未启动的线程交给调度器，由线程池负责启动和复用。
        return thread;
    });

    static {
        // ① 请求结束并取消定时任务后立即移出延迟队列，避免任务引用一直保留到原定截止时间。
        REQUEST_TIMEOUT_SCHEDULER.setRemoveOnCancelPolicy(true);
    }

    private final SocketClientConfig config;
    private final Protocol protocol;
    // 写入和应答共用一次时限。半帧组装单独计时，两者都受此上限约束。
    private final Duration hardTimeout;
    // 观察者模式。回调遍历注册表的快照，注册和移除时复制集合，适合通知频繁、订阅变更少的场景。
    private final Set<DataListener> listeners = new CopyOnWriteArraySet<>();
    // 只统计 write 与 flush 都成功的次数。并发读取或归零无需取得发送许可。
    private final AtomicLong sendCount = new AtomicLong();
    // 每次主动断开都替换会话。volatile 让锁外排队和回调线程也能识别过期会话。
    // initialized、socket、output 和 callbackThread 的读写由客户端对象监视器保护。
    private volatile Session session = new Session();
    private boolean initialized;

    /** 自动重连只更换 Socket。主动断开才更换整个会话，使旧请求和监听句柄同时失效。 */
    private static final class Session {
        Socket socket;
        OutputStream output;
        // 发送权从 W1 持有到 W5。协议没有请求编号，若 flush 后立即归还，
        // 下一条命令就可能覆盖 pendingReplies，使第一条应答被错误匹配。
        final Semaphore sendPermit = new Semaphore(1, true);
        // 通知可累积，初值为 0。每个候选帧产生一个许可，连接结束也会发出通知。
        // 接收线程只发布通知，绝不在这里等待读许可。建连退避阶段还借此响应主动关闭。
        final Semaphore responseReady = new Semaphore(0);
        // 记录发送许可持有者，拒绝匹配器在同一线程中递归发送，避免自己等自己。
        volatile Thread sendingThread;
        Thread callbackThread;
        // 每条命令独占一个候选帧队列。接收线程在 read 返回后读取此引用，null 表示当前没有请求。
        volatile FrameQueue pendingReplies;
        // 阻塞读取者和回调线程各消费自己的队列，两者都能看到已匹配的完整帧。
        final FrameQueue blockingQueue = new FrameQueue();
        final FrameQueue callbackQueue = new FrameQueue();
    }

    /**
     * 创建客户端，实际建连由后续调用触发。
     *
     * @param config   目标地址、超时及重连策略
     * @param protocol 本客户端独占的协议实例，保存当前字节流的解码状态
     */
    public SocketClientITFImpl(SocketClientConfig config, Protocol protocol) {
        // ① 统一使用五分钟上限。构造时只准备配置和会话，首次建连由 connect() 或发送操作触发。
        this(config, protocol, HARD_TIMEOUT);
    }

    /**
     * 创建可指定硬超时上限的客户端。
     *
     * @param config      连接和请求的默认配置
     * @param protocol    收发共用的协议实例，不能与其他连接共享半帧缓存
     * @param hardTimeout 请求和半帧组装分别使用的正时长上限，超过五分钟按五分钟处理
     */
    SocketClientITFImpl(SocketClientConfig config, Protocol protocol, Duration hardTimeout) {
        // ① 先校验连接配置。配置引用为空时立即报错，避免直到建连时才发现问题。
        this.config = Objects.requireNonNull(config, "config");
        // ② 保存收发共用的协议实例。编码命令、解码应答和查询字符集都使用它。
        this.protocol = Objects.requireNonNull(protocol, "protocol");
        // ③ 包内测试可以传入较短的时限。零或负值会让请求一开始就到期，直接拒绝。
        if (hardTimeout.isNegative() || hardTimeout.isZero()) throw new IllegalArgumentException("invalid timeout");
        // ④ 取传入值和五分钟中的较小值，作为请求和半帧组装各自计时的上限。
        this.hardTimeout = hardTimeout.compareTo(HARD_TIMEOUT) < 0 ? hardTimeout : HARD_TIMEOUT;
    }

    // ==================== 生命周期 ====================

    @Override
    public synchronized void init() {
        // ① 重复初始化时先经 close() 调用 disconnect()。客户端锁可重入，
        // 同一线程可以在持锁期间完成旧会话的清理，其他线程无法在中途通过 acquire()。
        if (initialized) close(); // 先释放旧连接并唤醒旧会话的等待者，再允许新请求进入。
        // ② 在同一把锁内开放新请求。此时允许排队，实际连接状态仍由 isConnected() 判断。
        initialized = true;
    }

    @Override
    public void connect() {
        // ① 与发送命令共用 W1。若另一条命令正在等待应答，先等它归还发送权。
        Session current = acquire();
        try {
            // ② 持有发送权时检查连接。可用就复用，否则由 ensureConnected() 建连并启动接收线程。
            ensureConnected(current);
        } finally {
            // ③ 即使握手失败或退避被中断，也要执行 W5。只归还步骤①拿到的会话许可。
            release(current);
        }
    }

    @Override
    public synchronized boolean isConnected() {
        // ① 在客户端锁内读取当前 Socket，使下面的连接和输出流检查针对同一次建连。
        Socket socket = session.socket;

        // ② 握手前就会登记 Socket，等输出流发布后才具备发送条件。isConnected() 只说明
        // 曾经连通过，还要排除本地关闭和输入、输出半关闭。远端静默断线仍需靠后续 I/O 发现。
        return session.output != null && socket != null && socket.isConnected()
                && !socket.isClosed() && !socket.isInputShutdown() && !socket.isOutputShutdown();
    }

    /**
     * 主动关闭不排队等待 sendPermit，否则正在等应答的调用可能一直占着许可。
     * 先关闭旧 Socket 解除阻塞读写，再替换 Session。旧队列上的等待者通过 finish 退出，
     * 等发送权的线程醒来后会在 acquire 中发现会话已失效。
     */
    @Override
    public synchronized void disconnect() {
        // ① 保存旧会话引用。替换 session 后，仍需通过 old 通知原来的监听者和排队者。
        Session old = session;
        // ② 关闭 acquire() 的入口。即使旧等待者随后醒来，新调用也要等再次 init() 才能进入。
        initialized = false;
        // ③ 为本次主动断开准备统一的失败原因，交给请求队列和两个监听队列。
        var failure = new SocketClientException("client disconnected");

        // ④ 建连退避时没有登记请求，直接发通知，让 ensureConnected() 提前结束等待。
        // 已有请求时由 closeSocket() 先写入失败原因再唤醒 W4，避免等待者醒来却取不到结果。
        if (old.pendingReplies == null) old.responseReady.release();

        // ⑤ 仍以 old 为当前会话时关闭连接，否则 closeSocket() 的身份检查会跳过旧 Socket。
        // 主动取消传 true，丢弃尚未消费的候选帧。
        closeSocket(old.socket, failure, true);
        // ⑥ 发布独立的新会话。旧调用即使在下一次 init() 后才恢复，也能通过引用比较识别断开。
        session = new Session();
        // ⑦ 清空阻塞监听队列，唤醒正在 take() 或 poll() 的调用者，让旧句柄报告断开。
        old.blockingQueue.finish(failure, true);
        // ⑧ 再结束回调队列，防止积压的旧帧被继续取出并交给监听器。
        old.callbackQueue.finish(failure, true);

        // ⑨ 回调线程可能正在执行用户代码，队列通知无法唤醒它，此时尝试中断。
        // 如果监听器自己调用 disconnect()，让它正常返回，由回调循环检查会话后退出。
        if (old.callbackThread != null && old.callbackThread != Thread.currentThread()) {
            old.callbackThread.interrupt();
        }
        // ⑩ 只给旧会话补一个发送许可。排队者在 acquire() 中发现会话失效后依次传递许可，
        // 无需等待当前持有者结束，也不会增加新会话允许并发发送的数量。
        old.sendPermit.release();
    }

    /**
     * W1 获取当前会话的发送权。connect() 和 sendAndMatch() 共用这个入口，
     * 防止一个调用正在等待应答时，另一个调用更换连接或登记新请求。
     *
     * <p>许可的生命周期跨越整个调用。只有本方法正常返回后，调用方才负责在
     * finally 中执行 release(current)。本方法抛出异常时，许可由下面对应的分支处理。
     *
     * @return 本次取得发送权的会话。调用方后续检查和释放都应使用这个引用。
     * @throws IllegalStateException 尚未初始化，或当前线程试图重复取得自己的发送权
     * @throws SocketClientException 排队超时、等待被中断，或排队期间会话已失效
     */
    private Session acquire() {
        // ① 记住本次调用参加排队的会话。每个 Session 都有独立的 sendPermit，
        // 后面等待、校验和归还许可时必须指向同一个对象。
        Session current;

        // ② 与 init()、disconnect() 使用同一把客户端锁，让状态检查和读取会话一起完成。
        synchronized (this) {
            // 首次使用或主动断开后必须先 init()。此时还没有申请许可，失败可以直接退出。
            if (!initialized) throw new IllegalStateException("call init() first");
            current = session;

            // ③ 防止同一线程递归发送。例如 A 在 matcher.test() 中又调用本客户端的 connect()。
            // Semaphore 不可重入，内层调用会等 A 归还许可，外层却要等内层返回才能归还。
            // 其他线程持有许可时允许正常排队，所以这里比较的是线程身份。
            if (current.sendingThread == Thread.currentThread()) {
                throw new IllegalStateException("cannot send recursively on the same client");
            }
        }

        // ④ 退出 synchronized 后再等待。假设 A 持有发送权，B 正在排队。
        // 如果 B 持有客户端锁等待，接收线程就无法进入 dispatchFrames() 唤醒 A，
        // A 也无法进入 release() 归还许可。tryAcquire 不会自动释放客户端锁。
        try {
            // 公平信号量初始有 1 个许可。空闲时直接取得，繁忙时按队列顺序最多等 30 秒。
            // 这 30 秒只限制排队时间，命令写入和等待应答的时限在取得发送权后另行计算。
            if (!current.sendPermit.tryAcquire(30, TimeUnit.SECONDS)) {
                // 返回 false 表示没有拿到许可。此处若 release，会让两个发送者同时进入。
                throw new SocketClientException("another request is still pending");
            }
        } catch (InterruptedException e) {
            // ⑤ 等待被中断也没有取得许可。InterruptedException 会清除线程中断标志，
            // 转成客户端异常前先恢复标志，便于上层识别取消请求。
            Thread.currentThread().interrupt();
            throw new SocketClientException("interrupted before sending", e);
        }

        // ⑥ 已取得许可，但排队期间可能发生 disconnect() 甚至再次 init()。
        // 即使 initialized 又变成 true，volatile session 也已经指向新的会话。
        if (current != session) {
            // disconnect() 会给旧信号量发许可以唤醒排队者。把许可传给下一位旧等待者，
            // 让它也能检查身份并退出。不能释放新会话的许可，也不能把旧命令转发到新连接。
            current.sendPermit.release();
            throw new SocketClientException("client disconnected");
        }

        // ⑦ 记录持有者，供步骤③识别递归调用。互斥由 sendPermit 保证。
        // 此后仍可能发生主动断开，建连和登记请求前还会通过 checkSession 再次核对。
        current.sendingThread = Thread.currentThread();
        return current;
    }

    /**
     * 与 W1 配对。connect() 和 sendAndMatch() 都在最外层 finally 中归还发送权。
     *
     * @param current 本次取得发送权的会话。即使客户端已经重建会话，也应传入原引用
     */
    private synchronized void release(Session current) {
        // ① 先清除持有者标记再交出许可。顺序颠倒时，下一位发送者刚登记的线程可能被覆盖。
        current.sendingThread = null;

        // ② 在客户端锁内把会话检查和归还许可一起完成。若 disconnect() 已经更换会话，
        // 旧排队者由断开路径负责唤醒，当前调用无需再发许可。
        if (session == current) current.sendPermit.release();
    }

    /**
     * 检查调用所属的会话和线程是否仍可继续工作。
     *
     * @param current 排队前记录的会话，必须与客户端当前会话相同
     */
    private void checkSession(Session current) {
        // ① 比较会话身份。断开后即便立即重新初始化，旧调用也不能沿用新连接继续发送。
        if (current != session) throw new SocketClientException("client disconnected");
        // ② 用 isInterrupted() 检查当前线程的取消请求，保留中断标志供上层判断。
        if (Thread.currentThread().isInterrupted()) throw new SocketClientException("request interrupted");
    }

    // ==================== 命令发送与应答匹配 ====================

    @Override
    public Charset charset() {
        // ① 直接返回协议选定的字符集，调用方解释文本时可与命令编码和应答解码保持一致。
        return protocol.charset();
    }

    /**
     * 同步发送一条命令，等待第一条满足条件的完整应答。sendAndRegex 也走这条路径。
     *
     * <p>一次调用只取得一次发送权，写入失败后可能有第二次写入尝试。
     * 每次尝试独享应答队列、截止时间和定时任务，内层 finally 负责清理本次尝试，
     * 外层 finally 负责把发送权交还给同一会话的下一位调用者。
     *
     * @param command 待编码的命令载荷
     * @param matcher 在调用线程逐帧执行的匹配条件
     * @param timeout 单次写入及等待应答的共用时限，传 null 时使用配置值
     * @return 匹配的完整帧，或应答超时时带有 isPartial 标记的部分结果
     * @throws IllegalArgumentException 指定的时限为零或负数
     * @throws SocketClientException 建连或收发失败、调用被取消，或等待应答超时且无可用数据
     */
    @Override
    public Response sendAndMatch(Command command, Predicate<Response> matcher, Duration timeout) {
        // ① 排队前先检查命令和匹配器。无效调用直接失败，不占用发送许可，也不向仪器写入。
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(matcher, "matcher");

        // ② requested 保存调用方指定或配置的时限，limit 再取它与硬上限中的较小值。
        // 此处只确定时长，到步骤⑧才开始计时，排队、编码和建连耗时另计。
        Duration requested = timeout == null ? config.responseTimeout() : timeout;
        if (requested.isNegative() || requested.isZero()) throw new IllegalArgumentException("timeout must be positive");
        Duration limit = requested.compareTo(hardTimeout) < 0 ? requested : hardTimeout;

        // ③ W1 取得发送权。A 写完后仍要等待应答，B 只能排队，否则 B 会覆盖 A 的请求队列。
        // acquire 成功后才进入外层 try。若获取失败，调用方没有需要归还的许可。
        Session current = acquire();
        try {
            // ④ 只编码一次。协议负责补齐终止符、帧头或校验字段，重发时从头写出同一份完整帧。
            byte[] frame = protocol.encode(command);

            // ⑤ 两个开关都放在循环外，防止每轮重置导致无限重试。
            // canReconnectBeforeWrite 处理写入前发现的断线，此时还没发送本次命令。
            // canRetryWrite 处理 write 或 flush 报错，设备可能已经执行，不能重复的操作应关闭该选项。
            boolean canReconnectBeforeWrite = true;
            boolean canRetryWrite = config.retrySendOnWriteFailure();
            while (true) {
                // ⑥ 复用可用连接，必要时建连并启动接收线程。每轮都创建独立的 replies，
                // 即使重发的命令内容相同，也不能把上次尝试的候选帧当作这次的应答。
                Socket socket = ensureConnected(current);
                FrameQueue replies = new FrameQueue();
                OutputStream output;

                // ⑦ W2 与接收线程的 R3 分发共用客户端锁。先确认会话未被取消，再核对物理连接。
                // 仅检查会话还不够，自动重连可以在同一 Session 内更换 Socket。
                synchronized (this) {
                    checkSession(current);
                    // 建连和登记请求之间也可能断线。尚未写入任何字节，可以安全换一次连接。
                    if (current.socket != socket || !isConnected()) {
                        closeSocket(socket, new SocketClientException("disconnected before write"), true);
                        if (!canReconnectBeforeWrite) throw new SocketClientException("disconnected before write");
                        // 消耗这一次换连接的机会。continue 离开同步块后会释放客户端锁，
                        // 但保留步骤③取得的发送权，下一轮仍由当前调用尝试建连。
                        canReconnectBeforeWrite = false;
                        continue;
                    }

                    // 上次若一次收到两帧，第一帧就匹配成功，responseReady 可能还剩一个许可。
                    // 先清残余许可，再登记新队列并取出对应的输出流。不要清协议半帧或监听队列。
                    // 如果写出后才登记或清理，仪器立即返回的应答可能无人接收，或其通知被误清。
                    current.responseReady.drainPermits();
                    current.pendingReplies = replies;
                    output = current.output;
                }

                // ⑧ 为本轮写入确定唯一截止时间。假设时限 10 秒，写出用了 3 秒，
                // awaitResponse 最多再等约 7 秒。即使反复收到无关帧，也不会获得新的 10 秒。
                long deadlineNanos = System.nanoTime() + limit.toNanos();

                // ⑨ 写入前就安排定时任务。若对端不读，调用线程可能卡在 write，根本到不了应答等待。
                // 定时线程能独立关闭 Socket。调度时减去已用时间，与 awaitResponse 使用同一截止点。
                // A 的定时任务可能在取消前已启动，等它拿到锁时 B 已复用该连接。
                // 因此必须核对 replies 的对象身份，只有 A 仍在等待时才允许关闭它的连接。
                var timeoutTask = REQUEST_TIMEOUT_SCHEDULER.schedule(() -> {
                    synchronized (this) {
                        if (current.pendingReplies == replies) {
                            closeSocket(socket, new SocketClientException("request timed out"), false);
                        }
                    }
                }, deadlineNanos - System.nanoTime(), TimeUnit.NANOSECONDS);

                // ⑩ 默认按未匹配处理。只有拿到完整匹配结果，才允许在收尾时保留仍然可用的连接。
                boolean matched = false;
                try {
                    // ⑪ W3 持有发送许可，在客户端锁外写出并刷新。这样 R3 可以分发快速应答，
                    // 超时任务和 disconnect 也能在写入阻塞时取得客户端锁并关闭连接。
                    output.write(frame);
                    output.flush();
                    // 两步都成功才计一次发送。计数只反映本地写出结果，无法证明仪器已执行。
                    sendCount.incrementAndGet();

                    // ⑫ W4 等待接收线程的通知。即使应答早于 flush 返回，也已存入本轮队列。
                    // 超时快照同样是 Response，必须查看 isPartial 才能决定本轮是否匹配成功。
                    Response response = awaitResponse(current, replies, matcher, deadlineNanos, limit);
                    matched = !response.isPartial();
                    return response;
                } catch (IOException e) {
                    // ⑬ 写入异常先判断是否已经到期。定时关闭 Socket 也可能让 write 抛 IOException，
                    // 此时应报告写超时，不能再以写失败为由重新发送。
                    if (deadlineNanos - System.nanoTime() <= 0) throw new SocketClientException("write timed out", e);
                    // 再检查主动断开和线程中断。仍允许重发时把开关置为 false，
                    // 执行内层 finally 关闭旧连接，再从步骤⑥开始。第二次写失败会直接抛出异常。
                    checkSession(current);
                    if (!canRetryWrite) throw new SocketClientException("send failed", e);
                    canRetryWrite = false;
                } catch (InterruptedException e) {
                    // ⑭ 等待 responseReady 时被中断，先恢复中断标志，再向上层报告取消。
                    // 命令已经写出，不能自动重发。下面两层 finally 仍会执行。
                    Thread.currentThread().interrupt();
                    throw new SocketClientException("interrupted while waiting response", e);
                } finally {
                    // ⑮ W5 内层 finally 在返回、抛异常和进入重试前都会执行。
                    // cancel(false) 不打断已经运行的任务，所以步骤⑨仍需检查请求身份。
                    timeoutTask.cancel(false);
                    synchronized (this) {
                        // 成功时解除登记，保留连接继续接收推送。失败时关闭本轮 Socket，隔离迟到应答。
                        // 若定时线程已关闭该连接，closeSocket 的身份检查会阻止重复清理。
                        if (matched) current.pendingReplies = null;
                        else closeSocket(socket, new SocketClientException("request cancelled"), true);
                    }
                }
            }
        } finally {
            // ⑯ 外层 finally 与步骤③配对。所有尝试结束后只调用一次 release。
            // 即使编码或建连在创建定时任务前就失败，也不会让后面的发送者一直等不到许可。
            release(current);
        }
    }

    /**
     * W4 调用线程等待候选帧并逐个匹配。接收线程负责读 Socket、解码和投递，
     * 本方法只消费本次尝试的队列。返回或抛出异常后由 sendAndMatch 统一收尾。
     *
     * @param current 已取得发送权的会话，用于等待通知和识别主动断开
     * @param replies 本轮独占的候选帧队列，同时保存超时需要的字节
     * @param matcher 逐帧判断应答的条件，在调用线程执行
     * @param deadlineNanos 写入前确定的截止点，与 System.nanoTime() 相减得到剩余时间
     * @param limit 本轮实际时限，只用于报告超时，不会重新开始计时
     * @return 首个及时匹配的应答，或超时时保留下来的部分结果
     * @throws InterruptedException 等待应答信号期间被中断，由外层恢复中断标志
     * @throws SocketClientException 会话失效、收包失败，或应答超时且没有可用数据
     */
    private Response awaitResponse(Session current, FrameQueue replies, Predicate<Response> matcher,
                                   long deadlineNanos, Duration limit) throws InterruptedException {
        // ① 每轮先计算剩余纳秒数。写入、前几次等待和匹配花费的时间都算在同一时限内。
        long remaining;

        // ② 剩余时间为正才调用 tryAcquire。R3 若已入队并释放许可，这里可以立即取得；
        // 否则调用线程在不持有客户端锁和队列锁的情况下等待，接收线程仍能继续投递。
        // 到期未获得许可就退出循环，进入步骤⑧。被中断则直接抛给 sendAndMatch 处理。
        while ((remaining = deadlineNanos - System.nanoTime()) > 0
                && current.responseReady.tryAcquire(remaining, TimeUnit.NANOSECONDS)) {
            // ③ 获得许可时可能尚未到期，线程恢复运行时却已过期。取帧前再次检查，
            // 到期就把尚未处理的帧留在队列里，稍后统一合并，避免遗漏。
            if (deadlineNanos - System.nanoTime() <= 0) break;

            // ④ 主动断开也会唤醒等待者。即使另一个线程已重新 init，也不能继续使用旧会话。
            checkSession(current);

            // ⑤ 一次只取队首的一帧。若最后一帧入队后立即读到 EOF，先给它一次匹配机会。
            // 若队列已空且记录了断线或解码失败，removeFirst 会直接抛出对应异常。
            Response frame = replies.removeFirst();

            // ⑥ 取帧后已释放队列锁，matcher 再慢也不会持锁挡住 R3，但本线程仍占用发送权。
            // 只有匹配器在截止前返回 true 才能成功。匹配期间也可能被主动断开，返回前再核对会话。
            if (matcher.test(frame) && deadlineNanos - System.nanoTime() > 0) {
                checkSession(current);
                return frame;
            }

            // ⑦ 例如先收到 EVENT 再收到 PONG。EVENT 不匹配就按原始字节留存，继续等待 PONG。
            // 匹配器到期后才返回 true 的帧也要保留。快照截断后停止复制，仍可继续匹配新帧。
            if (!replies.truncated) replies.remember(frame.bytes());
        }

        // ⑧ 等待到期，先与 R3 和定时任务竞争同一把客户端锁。主动取消应直接报告给调用者。
        // 若定时任务已关闭连接，pendingReplies 已清空。否则由当前线程关闭并停止后续投递。
        synchronized (this) {
            checkSession(current);
            if (current.pendingReplies == replies) {
                // discard=false 保留已入队的数据，供下面的超时快照使用。
                closeSocket(current.socket, new SocketClientException("request timed out"), false);
            }
        }

        // ⑨ 退出临界区后，R3 已不能向 replies 追加数据，只有当前发送者访问这条请求队列。
        // 步骤⑦已保存取出过的帧，此处只按顺序追加仍在排队的完整帧，避免重复或乱序。
        for (Response frame : replies.frames) {
            if (replies.truncated) break;
            replies.remember(frame.bytes());
        }

        // ⑩ 最后追加本次请求的尾部半帧。接收线程每次更新的是完整尾部快照，只拼一次。
        // 例如已拒绝 A、队列里还有 B、尾部为 PA，结果按 A、B、PA 排列，保留原帧分隔符。
        if (replies.partialFrameBytes != null) replies.remember(replies.partialFrameBytes);

        // ⑪ 没有可用字节时抛出客户端异常，保留 TimeoutException 作为原因，
        // 便于调用者区分应答超时和网络断线。
        if (replies.timeoutBytes == null || replies.timeoutBytes.size() == 0) {
            String message = "response not matched within " + limit.toMillis() + " ms";
            throw new SocketClientException(message, new TimeoutException(message));
        }

        // ⑫ 有数据时使用原始字节构造部分结果，文本协议也走此分支，不补终止符或校验值。
        // 该构造器将 isPartial 置为 true。超过 2 MiB 时只保留前缀，并用 isTruncated 标明。
        return new BinaryResponse(replies.timeoutBytes.toByteArray(), protocol.charset(), replies.truncated);
    }

    // ==================== 建连、重连与关闭 ====================

    /**
     * 先登记正在连接的 Socket，握手成功后再发布输出流。断开时两种状态都能取消。
     *
     * @param current 已取得发送权的会话，用于复用连接或登记新建的 Socket
     */
    private Socket ensureConnected(Session current) {
        // ① 计算首次失败后的等待毫秒数，最多等 30 秒。这个间隔只用于两次建连尝试之间。
        long retryDelayMillis = Math.min(config.reconnectInterval().toMillis(), 30_000L);
        // ② attempt 从 0 开始，首轮先尝试连接。配置的重连次数只计算首轮失败后的额外尝试。
        for (int attempt = 0; ; attempt++) {
            Socket socket;
            // ③ 在客户端锁内检查会话、复用连接或登记新 Socket，避免 disconnect() 插入这些步骤之间。
            synchronized (this) {
                // ④ 每次退避结束都重新核对会话和中断状态，取消后不能再替旧请求建连。
                checkSession(current);
                // ⑤ 已有可用连接就直接返回。保留原接收线程和协议缓存，避免丢失正在拼接的半帧。
                if (isConnected()) return current.socket;
                // ⑥ 若只剩不可用的 Socket，先关闭它并清理关联请求，再创建新的物理连接。
                if (current.socket != null) {
                    closeSocket(current.socket, new SocketClientException("socket no longer usable"), true);
                }
                // ⑦ 先把待握手的 Socket 登记到会话中。此时尚未发布输出流，其他线程可以通过
                // disconnect() 关闭它来取消握手，isConnected() 仍会返回 false。
                socket = new Socket();
                current.socket = socket;
            }
            try {
                // ⑧ 离开客户端锁后再配置和连接。禁用 Nagle 算法，减少小命令等待前一批数据确认的延迟。
                socket.setTcpNoDelay(true);
                // ⑨ 开启系统 TCP 保活探测。探测周期由操作系统决定，请求仍有独立的应答时限。
                socket.setKeepAlive(true);
                // ⑩ 按目标地址发起握手，传入本次连接的超时毫秒数。等待期间不占用客户端锁。
                socket.connect(new InetSocketAddress(config.host(), config.port()), millis(config.connectTimeout()));
                // ⑪ 先把两个流保存在局部变量中。任一步失败都走关闭分支，避免发布只准备好一端的连接。
                InputStream input = socket.getInputStream();
                OutputStream output = socket.getOutputStream();

                // ⑫ 与旧接收线程的 decode() 互斥。等到协议锁后复查会话，防止已取消的建连操作
                // 清空新会话正在使用的缓存。只有切换连接时才清除上条字节流留下的半帧。
                synchronized (protocol) {
                    checkSession(current);
                    protocol.clearCache(); // 只在换连接时清除旧字节，同一连接上的推送半帧需要保留。
                }
                // ⑬ 释放协议锁后再获取客户端锁，避免嵌套持锁。两次加锁之间可能发生主动断开，
                // 所以发布输出流前还要再检查一次会话。
                synchronized (this) {
                    checkSession(current);
                    current.output = output;
                    // ⑭ 让接收线程固定读取本次握手得到的输入流。即使随后重连，旧线程也不会改读新 Socket。
                    Thread receiver = new Thread(() -> receiveLoop(current, socket, input),
                            "instrument-v1-receiver-" + config.host() + ":" + config.port());
                    // ⑮ 启动前设为守护线程。启动后即可接收主动推送，无需等发送线程交出 sendPermit。
                    receiver.setDaemon(true);
                    receiver.start();
                }
                // ⑯ 返回本次连接的引用。连接随时可能被关闭，调用方后续仍需处理写入失败。
                return socket;
            } catch (IOException e) {
                // ⑰ 保留目标地址和原始 I/O 异常，先关闭本次失败的 Socket，避免重试时遗留句柄。
                var failure = new SocketClientException("cannot connect to " + config.host() + ":" + config.port(), e);
                closeSocket(socket, failure, true);
                // ⑱ 用尽重连次数就立即抛出本次失败。例如配置为 0 时，首次连接失败后直接返回异常。
                if (attempt >= config.maxReconnectAttempts()) throw failure;

                // ⑲ 退避期间没有待匹配请求，先清掉上次连接残留的通知。检查会话和清理许可共用
                // disconnect() 的锁，否则主动断开刚发出的唤醒信号可能被 drainPermits() 清掉。
                synchronized (this) {
                    checkSession(current);
                    current.responseReady.drainPermits();
                }
                try {
                    // ⑳ 在客户端锁外限时等待。正常到期或收到断开通知都回到下一轮检查会话，
                    // 因此无需根据 tryAcquire() 的返回值判断连接是否可用。
                    current.responseReady.tryAcquire(retryDelayMillis, TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    // ㉑ 等待中断会清除中断标志。先恢复标志，再把原因交给调用者，停止后续重试。
                    Thread.currentThread().interrupt();
                    throw new SocketClientException("interrupted during reconnect", interrupted);
                }
                // ㉒ 下轮失败后的等待间隔翻倍，最长 30 秒，避免服务长期不可用时频繁发起连接。
                retryDelayMillis = Math.min(retryDelayMillis * 2, 30_000L);
            } catch (RuntimeException e) {
                // ㉓ 会话取消等运行时异常直接终止建连。尝试清理本轮 Socket，再原样抛出异常。
                closeSocket(socket, new SocketClientException("connection cancelled", e), true);
                throw e;
            }
        }
    }

    /**
     * 旧接收线程可能晚于重连才退出，因此只能关闭它自己持有的 Socket。
     *
     * @param socket  待关闭的物理连接。为 {@code null} 或已被新连接替换时跳过
     * @param failure 结束当前请求时通知等待者的失败原因
     * @param discard 为 {@code true} 时丢弃待匹配帧，为 {@code false} 时保留已入队的完整帧
     */
    private synchronized void closeSocket(Socket socket, SocketClientException failure, boolean discard) {
        // ① 在客户端锁内核对连接身份。旧接收线程和超时任务可能晚到，不能让它们关闭新连接。
        if (socket == null || session.socket != socket) return;
        // ② 同时撤销 Socket 和输出流引用。后续连接检查会失败，R3 也会拒绝这条连接的迟到帧。
        session.socket = null;
        session.output = null;
        // ③ 只有登记过请求才需要结束应答队列。空闲断线时保留会话的两个监听队列供重连后继续使用。
        if (session.pendingReplies != null) {
            // ④ 先记录失败原因。discard 为 false 时保留队列里的帧，例如最后一帧紧跟 EOF，
            // 发送者仍可先匹配该帧。主动取消或解码失败时传 true，清空待处理帧。
            session.pendingReplies.finish(failure, discard);
            // ⑤ 解除请求登记，防止后续数据继续写入该队列。W4 仍持有原队列引用，可以读取结果。
            session.pendingReplies = null;
            // ⑥ 最后发布结束通知。即使一帧也没收到，W4 也能醒来检查失败原因，发送权仍由 W5 归还。
            session.responseReady.release(); // 断线或解码失败时也要唤醒等待者。
        }
        try {
            // ⑦ 关闭底层 Socket 和关联流，让阻塞在这条连接上的读写操作退出。
            socket.close();
        } catch (IOException e) {
            // ⑧ 引用已撤销，等待者也已收到通知。记录关闭异常，保留最初触发断开的原因。
            log.debug("关闭仪器连接时发生异常", e);
        }
    }

    /**
     * 将配置时长转换为 Socket 接受的整数毫秒数。
     *
     * @param duration 非负时长，零保留为无限等待，正值至少按一毫秒处理
     */
    private static int millis(Duration duration) {
        // ① 保留调用方显式指定的零值。Socket 的连接和读取超时为 0 时，该操作没有自身的时限。
        if (duration.isZero()) return 0;
        // ② 正时长不足 1 毫秒时向上保底到 1，避免截断成无限等待。超过 int 范围时先限制上界再转换。
        return (int) Math.max(1, Math.min(Integer.MAX_VALUE, duration.toMillis()));
    }

    // ==================== 后台接收与监听 ====================

    /**
     * R1 读取字节，R2 按协议解帧并判断归属，随后交给 R3 分发。每条物理连接只有一个读取者。
     *
     * <p>接收线程从建连成功开始运行，无须等发送者发放读许可。即使还没有命令，
     * 也能接收仪器推送并发现 EOF。循环中的半帧状态只属于这条连接，重连后重新计时。
     *
     * @param current 启动接收线程时的会话，主动断开后失效
     * @param socket 本线程负责的物理连接，分发和关闭时用它核对身份
     * @param input 从该 Socket 取得的输入流，重连后由新线程读取新的输入流
     */
    private void receiveLoop(Session current, Socket socket, InputStream input) {
        // ① 每个接收线程复用一块 8 KiB 的临时数组。它只限制一次读取的字节数，
        // 更大的帧由协议分次拼齐。下一次 read 会覆盖数组，不能把它直接交给异步监听器。
        byte[] buffer = new byte[8192];

        // ② configuredReadMillis 是平时的读取时限，appliedReadMillis 是 Socket 当前采用的值。
        // 新 Socket 默认值为 0，允许无限阻塞。有半帧时会根据组装剩余时间临时缩短读取时限。
        int configuredReadMillis = millis(config.socketReadTimeout());
        int appliedReadMillis = 0;

        // ③ 以下三个局部变量跨多次 read 保存同一条半帧的状态。partial 表示存在未收完的帧，
        // frameDeadlineNanos 记录组装截止点，partialOwner 记住帧开始时的请求队列。
        // 例如空闲时收到推送的前半段，partial 为 true，partialOwner 却为 null。
        boolean partial = false;
        long frameDeadlineNanos = 0;
        FrameQueue partialOwner = null;
        try {
            while (!socket.isClosed()) {
                // ④ 每轮先取配置的读取时限。上一轮若已拼完半帧，短时限就不会沿用到空闲阶段。
                // isClosed 只能判断本地是否已经关闭，远端断线还要通过 read 的返回值或异常识别。
                int nextReadMillis = configuredReadMillis;
                if (partial) {
                    // ⑤ 同一半帧的截止点保持不变。即使对端不断零星发来字节，也不能一直续期。
                    long remainingNanos = frameDeadlineNanos - System.nanoTime();
                    if (remainingNanos <= 0) throw new IOException("incomplete frame timed out");

                    // ⑥ 例如平时允许等 500 毫秒，组帧只剩 80 毫秒，就把本轮读超时缩短到约 80 毫秒。
                    // 配置为 0 时直接采用组帧剩余时间，否则取最小值会使 read 无限等待。
                    int limit = millis(Duration.ofNanos(remainingNanos));
                    nextReadMillis = configuredReadMillis == 0 ? limit : Math.min(configuredReadMillis, limit);
                }

                // ⑦ 仅当时限变化时才设置 SO_TIMEOUT。设置成功后再更新本地记录。
                if (nextReadMillis != appliedReadMillis) {
                    socket.setSoTimeout(nextReadMillis);
                    appliedReadMillis = nextReadMillis;
                }

                // ⑧ R1 在客户端锁和协议锁之外阻塞读取。等待期间发送者可以登记请求、写命令，
                // 关闭线程也能取得客户端锁并关闭 Socket。available() 无法判断一帧是否已经收全。
                int bytesRead;
                try {
                    bytesRead = input.read(buffer);
                } catch (SocketTimeoutException idle) {
                    // ⑨ 本次没读到字节就回到循环顶部，重新检查半帧期限。单次读超时不代表请求失败，
                    // 也不产生应答许可。发送线程在 W4 独立计算本次命令还能等多久。
                    continue;
                }

                // ⑩ 负数表示对端已结束输出。即使读到了字节，也要复查已有半帧是否在等待期间到期，
                // 防止对端恰在截止点之后补齐数据，绕过步骤⑤的读前检查。
                if (bytesRead < 0) throw new EOFException("remote closed input stream");
                if (partial && frameDeadlineNanos - System.nanoTime() <= 0) {
                    throw new IOException("incomplete frame timed out");
                }

                // ⑪ R2 在 read 返回后读取一次 volatile pendingReplies，固定本批数据对应的请求。
                // 若在 read 前取值，可能漏掉阻塞期间才登记的请求 A。若逐帧重新取值，
                // 又可能在 A 结束后把同批剩余帧误交给请求 B。
                FrameQueue batchOwner = current.pendingReplies;
                FrameQueue firstFrameOwner;
                List<Response> frames;
                byte[] partialFrameBytes = null;

                // ⑫ 取得与重连时 clearCache 相同的协议锁，再确认本连接还有效。
                // 旧线程等锁时可能已经换了连接，必须在 decode 前退出，防止旧字节污染新缓存。
                synchronized (protocol) {
                    if (socket.isClosed()) return;

                    // ⑬ 只解码本次写入的 [0, bytesRead) 区间。数组尾部可能保留上次读取的旧字节。
                    // 一次解码可以得到零帧、一帧或多帧，未收全的尾部由协议保留。
                    frames = protocol.decode(buffer, 0, bytesRead);

                    // ⑭ 若本批补齐的是此前推送的半帧，首帧应沿用 partialOwner，只交给监听器。
                    // 若旧半帧校验失败被丢弃，首个有效帧从本批开始，应归 batchOwner。
                    // 此判断与 decode 使用同一把锁，避免换连接时清掉刚产生的丢弃标记。
                    boolean continued = partial && !protocol.discardedPartialFrame();
                    firstFrameOwner = continued ? partialOwner : batchOwner;

                    // ⑮ 判断尾部是否开始了一条新半帧。若旧半帧仍在继续且没有产出完整帧，
                    // 就保留原来的截止点和归属。若已产出完整帧，剩余字节必然属于下一帧。
                    // 旧坏帧被丢弃后，即使只剩新帧的开头、frames 仍为空，也要重新计时和登记归属。
                    boolean hasRemainder = protocol.hasPartialFrame();
                    if (hasRemainder && (!continued || !frames.isEmpty())) {
                        frameDeadlineNanos = System.nanoTime() + hardTimeout.toNanos();
                        partialOwner = batchOwner;
                    }

                    // ⑯ 更新下一轮要使用的状态。没有尾部时清除旧队列引用，下一帧单独判断归属。
                    partial = hasRemainder;
                    if (!partial) partialOwner = null;

                    // ⑰ 仅复制本批请求自己的半帧，供 W4 超时后返回。协议每次给出完整尾部快照，
                    // 例如先收到 PA 后收到 RT，第二次用 PART 替换 PA，避免把前缀重复拼成 PAPART。
                    if (batchOwner != null && partialOwner == batchOwner) partialFrameBytes = protocol.getBufferData();
                }

                // ⑱ 离开协议锁后才进入 R3 的客户端锁，避免同时持有两把锁。
                // 即使 frames 为空也要分发尾部快照，否则只收到半帧时 W4 无法返回已收字节。
                dispatchFrames(socket, frames, firstFrameOwner, batchOwner, partialFrameBytes);
            }
        } catch (IOException e) {
            // ⑲ EOF、读取故障或半帧组装超时都结束本次接收循环。传 false 保留已入队的帧，
            // 例如仪器回复 OK 后立即断开，发送线程仍有机会先取到 OK，再决定是否报告断线。
            closeSocket(socket, new SocketClientException("socket disconnected while waiting response", e), false);
        } catch (RuntimeException e) {
            // ⑳ 解码器抛错或候选帧队列溢出时，传 true 丢弃请求队列中的残留帧并通知 W4。
            // closeSocket 会核对 Socket 身份，旧线程晚到的异常不能关闭新连接。
            closeSocket(socket, new SocketClientException("receive failed: " + e.getMessage(), e), true);
        }
    }

    /**
     * R3 接收线程在客户端锁内分发一批解码结果。W2 登记请求、W5 解除登记和关闭连接
     * 都使用同一把锁，避免核对身份后、入队前请求被替换。匹配器和监听器由各自线程执行。
     *
     * @param socket 产生这批数据的物理连接
     * @param frames 按接收顺序排列的完整帧，只有半帧时列表为空
     * @param firstFrameOwner 第一帧对应的请求，可能沿用上次读取的归属
     * @param batchOwner 本次 read 返回后记录的请求，null 表示当时没有待匹配请求
     * @param partialFrameBytes 属于本次请求的尾部快照，null 表示当前没有可保留的尾部
     */
    private synchronized void dispatchFrames(Socket socket, List<Response> frames,
                                              FrameQueue firstFrameOwner, FrameQueue batchOwner,
                                              byte[] partialFrameBytes) {
        // ① 先核对物理连接。旧线程解码后等待客户端锁时可能发生重连，
        // 即使仍是同一个 Session，也不能把旧 Socket 的数据投递到新连接的监听或应答队列。
        if (session.socket != socket) return;
        Session current = session;

        // ② 确认请求仍在等待，才替换它的尾部快照。新值为 null 时也要写回，
        // 否则上一轮留下的 PA 已拼成完整帧 PART，超时合并时还会额外追加一次 PA。
        if (batchOwner != null && current.pendingReplies == batchOwner) batchOwner.partialFrameBytes = partialFrameBytes;

        // ③ 按解码顺序逐帧处理。列表为空时到此结束，只更新快照，不唤醒等待完整帧的发送者。
        for (int i = 0; i < frames.size(); i++) {
            Response frame = frames.get(i);

            // ④ 完整帧先进入阻塞监听队列。true 允许队满时淘汰旧帧，避免慢消费者挡住接收线程。
            // take 和 poll 在这条队列上等待，取帧不会消耗 W4 的 responseReady 许可。
            current.blockingQueue.add(frame, true);

            // ⑤ 有监听器时再向回调队列投递一份帧引用。两个监听通道独立消费，
            // 即使这帧随后匹配了同步请求，监听器也能观察到它。
            if (!listeners.isEmpty()) {
                current.callbackQueue.add(frame, true);

                // ⑥ 首次需要回调时才启动守护线程，后续复用它按顺序通知监听器。
                // 先入队再启动，首帧已经可取。回调和发送线程独立运行，不能依赖二者完成的先后。
                if (current.callbackThread == null) {
                    current.callbackThread = new Thread(() -> notifyListeners(current),
                            "instrument-v1-listener-" + config.host() + ":" + config.port());
                    current.callbackThread.setDaemon(true);
                    current.callbackThread.start();
                }
            }

            // ⑦ 只有第 0 帧可能接续上次读取的半帧。例如命令发出前已收到推送的开头，
            // 本批先补齐推送、再收到 PONG。推送的目标为 null，PONG 的目标才是本次请求。
            FrameQueue target = i == 0 ? firstFrameOwner : batchOwner;

            // ⑧ 再核对请求队列身份。若 R2 解码期间 A 已结束、B 已登记，
            // A 的候选帧仍可供监听，但不能投给 B，也不能给 B 增加一个空通知。
            if (target != null && current.pendingReplies == target) {
                // ⑨ 先写入请求专用队列。false 禁止静默淘汰候选帧，否则可能丢掉唯一匹配的应答。
                // 若队列溢出，add 直接抛错，由 receiveLoop 步骤⑳关闭连接并通知等待者。
                target.add(frame, false);

                // ⑩ 入队成功后再释放一个应答许可，W4 成功获取后就能看到已发布的数据。
                // 若 W4 尚未开始等待，许可会保留。同批多帧逐帧通知，提前匹配后剩余许可由 W2 清理。
                // 这里不能释放 sendPermit，发送权要等调用线程完成匹配和清理后才归还。
                current.responseReady.release();
            }
        }
    }

    /**
     * 单独的回调线程保持顺序。某个监听器变慢或抛异常时，接收线程仍可继续处理应答。
     *
     * @param current 创建回调线程时绑定的会话，主动断开后停止从该会话取帧
     */
    private void notifyListeners(Session current) {
        // ① 每次取帧前读取 volatile session。自动重连沿用原会话，主动断开后旧回调线程退出。
        while (session == current) {
            Response frame;
            try {
                // ② 按到达顺序从回调专用队列取帧。队列为空时只阻塞回调线程，接收线程仍能投递应答。
                frame = current.callbackQueue.take();
            } catch (InterruptedException | SocketClientException e) {
                // ③ 取帧被中断或队列结束时，先判断是否已更换会话。旧线程不能转去消费新会话的数据。
                if (session != current) return;
                // ④ 会话仍有效时重新取帧。本轮没有取得数据，不能继续执行下面的通知。
                continue;
            }
            // ⑤ 遍历本轮开始时的监听器快照。回调中增删监听器不会改变正在遍历的集合。
            for (DataListener listener : listeners) {
                // ⑥ 上一个监听器可能主动断开连接，每次调用前都复查会话，发现变化就停止分发。
                if (session != current) return;
                try {
                    // ⑦ take() 返回时已释放队列锁，在锁外执行用户代码。回调与 W4 独立推进，
                    // 同一帧的回调可能早于或晚于同步发送方法返回。
                    listener.onData(frame);
                } catch (RuntimeException e) {
                    // ⑧ 单独记录当前监听器的运行时异常，让后续监听器仍有机会处理这一帧。
                    log.warn("V1 数据监听器执行失败", e);
                }
            }
        }
    }

    /**
     * 注册完整帧回调。
     *
     * @param listener 独立回调线程要通知的监听器，重复注册相等对象只保留一次
     */
    @Override
    public void addListener(DataListener listener) {
        // ① 拒绝空引用，再由集合去重。注册表属于客户端，断开后重新初始化仍保留订阅。
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    /**
     * 取消后续的完整帧回调。
     *
     * @param listener 待移除的监听器，已取得的通知快照不受影响
     */
    @Override
    public void removeListener(DataListener listener) {
        // ① 从注册表移除监听器。已经取得旧快照的回调线程仍可能完成本轮通知。
        listeners.remove(listener);
    }

    @Override
    public BlockingDataListener blockingListener() {
        // ① 返回当前会话共享的阻塞队列。多个读取者竞争取帧，主动断开后需重新获取句柄。
        return session.blockingQueue;
    }

    @Override
    public long getSendCount() {
        // ① 原子读取已成功写出并 flush 的次数。此时应答可能仍在路上，计数与匹配结果无关。
        return sendCount.get();
    }

    @Override
    public void resetSendCount() {
        // ① 原子归零，不等待正在发送的命令。与归零并发的递增若发生在归零之后，会计入新值。
        sendCount.set(0);
    }

    @Override
    public String toString() {
        // ① 用配置的目标地址标识客户端，便于日志定位。即使还未建连也能安全生成描述。
        return "SocketClient[%s:%d]".formatted(config.host(), config.port());
    }

    /**
     * 三个通道各自使用一个实例，各有自己的监视器。这里的 synchronized 锁住当前队列。
     * 应答消费者在队列外等待 responseReady，两个监听通道的消费者在各自队列上 wait。
     * wait 会临时释放队列锁，notifyAll 后等待者还要重新取得锁并检查条件。
     */
    private static final class FrameQueue implements BlockingDataListener {
        private static final int MAX_FRAMES = 256;
        private static final int MAX_BYTES = 2 * 1024 * 1024;
        private final ArrayDeque<Response> frames = new ArrayDeque<>();
        // 队列锁保护 frames、queuedBytes 和 failure。长度按原始帧统计，出队立即扣减。
        private int queuedBytes;
        private SocketClientException failure;

        // 仅请求队列使用。发送者记录未匹配帧，接收者更新当前半帧，超时后按顺序合并。
        private ByteArrayOutputStream timeoutBytes;
        private byte[] partialFrameBytes;
        private boolean truncated;

        /**
         * 按接收顺序追加超时快照。
         * <p>仅发送线程追加。partialFrameBytes 由接收线程在客户端锁内替换，取消投递后才合并到末尾。
         *
         * @param data 本次请求未匹配的完整帧或末尾半帧的原始字节，超过剩余容量时只保留前缀
         */
        void remember(byte[] data) {
            // ① 首次留存数据时才创建缓冲区。首帧就匹配成功的请求无需分配这块空间。
            if (timeoutBytes == null) timeoutBytes = new ByteArrayOutputStream();
            // ② 按剩余容量决定能追加多少字节。完整帧和最后的半帧共用同一个 2 MiB 上限。
            int length = Math.min(data.length, MAX_BYTES - timeoutBytes.size());
            // ③ 只追加本段能容纳的前缀，保持原始接收顺序和分隔符，避免文本转换改变二进制内容。
            timeoutBytes.write(data, 0, length);
            // ④ 只要本段有字节未写入就标记截断。后续追加不能清除该标记，返回结果时据此提示调用方。
            if (length < data.length) truncated = true;
        }

        /**
         * 向当前队列追加一个完整帧。
         * <p>dropOldest 为 true 时允许监听者丢弃旧帧。请求丢帧会改变匹配结果，超限时必须显式失败。
         *
         * @param frame      待入队的响应，容量按原始帧字节数计算
         * @param dropOldest 监听队列传 {@code true}，满时优先淘汰旧帧。应答队列传 {@code false}，满时报告异常
         */
        synchronized void add(Response frame, boolean dropOldest) {
            // ① 在当前队列锁内按原始帧字节数计算占用，文本字符数无法准确反映多字节编码的长度。
            int size = frame.frameLength();
            // ② 单帧已超过字节上限时，监听队列直接放弃这帧。即使腾空队列也放不下，保留已有数据。
            if (dropOldest && size > MAX_BYTES) return;
            // ③ 同时检查帧数和字节数。用上限减去新帧大小再比较，避免把两个较大的长度直接相加。
            while (frames.size() >= MAX_FRAMES || queuedBytes > MAX_BYTES - size) {
                // ④ 应答队列不能静默丢帧。若丢掉的恰好是匹配目标，调用方会误以为仪器没有应答。
                if (!dropOldest) throw new SocketClientException("response queue overflow");
                // ⑤ 监听队列优先保留新数据。每次淘汰最早一帧并扣减字节数，再检查两项限制是否都满足。
                removeFirst();
            }
            // ⑥ 将新帧放在队尾并更新占用量。两步共用队列锁，消费者不会看到只更新了一半的状态。
            frames.addLast(frame);
            queuedBytes += size;
            // ⑦ 监听者在队列上等待，入队后唤醒它们重新竞争锁。应答通知由 R3 在入队成功后单独发出。
            if (dropOldest) notifyAll(); // 监听消费者等待队列，应答消费者等待 responseReady。
        }

        private synchronized Response removeFirst() {
            // ① 队列已空且收到结束通知时抛出原始异常。若断线前还有保留帧，则先让发送者处理它们。
            if (frames.isEmpty() && failure != null) throw failure;
            // ② 取出最早入队的帧。正常路径由调用方先检查非空条件或取得对应的应答许可。
            Response frame = frames.removeFirst();
            // ③ 在同一把队列锁内扣回这帧占用的字节数，保证下一次入队按实际剩余容量判断。
            queuedBytes -= frame.frameLength();
            // ④ 返回刚移除的帧。其他消费者取得队列锁后只能取到后续帧。
            return frame;
        }

        /**
         * 结束队列并通知等待中的消费者。
         *
         * @param cause   队列结束后向读取者报告的异常
         * @param discard 为 {@code true} 时清空积压帧，否则允许先消费保留帧
         */
        synchronized void finish(SocketClientException cause, boolean discard) {
            // ① 按关闭原因决定是否丢弃积压帧。保留时同时保留字节计数，后续仍按正常出队流程扣减。
            if (discard) {
                // ② 丢弃时同步清空帧和占用量，避免队列已空却仍记着旧帧的大小。
                frames.clear();
                queuedBytes = 0;
            }
            // ③ 在唤醒前写入结束原因。此后即使有新调用进入空队列，也能立即发现它已经结束。
            failure = cause;
            // ④ 唤醒所有在此队列上等待的线程。结束后可能再无新帧，若只唤醒一个，其余线程可能一直等待。
            notifyAll();
        }

        @Override
        public synchronized Response take() throws InterruptedException {
            // ① 持有队列锁检查是否有帧。被唤醒时其他读取者可能已取走数据，所以每次都要重新判断。
            while (frames.isEmpty()) {
                // ② 空队列已经结束就直接抛出关闭原因，避免错过此前发出的通知后永久等待。
                if (failure != null) throw failure;

                // ③ wait() 原子地进入等待并释放队列锁，允许生产者入队或关闭队列。
                // 醒来后重新取得锁再检查条件，被中断时将 InterruptedException 交给调用方。
                wait();
            }
            // ④ 此时仍持有队列锁，可以重入 removeFirst()，检查非空和取帧之间不会被其他消费者抢走。
            return removeFirst();
        }

        /**
         * 在给定时限内从共享监听队列取帧。
         *
         * @param timeout 本次等待的总时长，零表示立即检查。多次唤醒沿用同一截止时间
         */
        @Override
        public synchronized Response poll(Duration timeout) throws InterruptedException, TimeoutException {
            // ① 用单调时钟计算一次截止时间。后续每轮只等剩余时间，避免反复唤醒延长总等待时间。
            long deadlineNanos = System.nanoTime() + timeout.toNanos();
            // ② 先检查现有帧。即使调用方给出的等待时间为零，也可以立即取走已到达的数据。
            while (frames.isEmpty()) {
                // ③ 队列为空时先检查结束原因，避免把主动断开误报成监听超时。
                if (failure != null) throw failure;
                // ④ 每次重新取得锁后都扣除已用时间，包括上次等待和醒来后竞争队列锁的时间。
                long remaining = deadlineNanos - System.nanoTime();
                // ⑤ 仍无帧且已到期时抛出超时异常。只结束本次轮询，后续仍可使用该监听句柄。
                if (remaining <= 0) throw new TimeoutException("no data within " + timeout);
                // ⑥ 只等待剩余时长，期间释放当前队列锁。被通知或等待到期后都回到循环检查实际状态。
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
            // ⑦ 在队列锁内按到达顺序取走一帧并扣减占用量，与 take() 共用同一套出队逻辑。
            return removeFirst();
        }
    }
}
