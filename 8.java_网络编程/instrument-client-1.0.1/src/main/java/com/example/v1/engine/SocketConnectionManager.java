package com.example.v1.engine;

import com.example.v1.api.BlockingDataListener;
import com.example.v1.api.ClientITF;
import com.example.v1.api.DataListener;
import com.example.v1.model.Command;
import com.example.v1.model.Response;
import com.example.v1.protocol.Protocol;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Predicate;

/**
 * 通信层的多连接管理器。每个 UUID 关联一个 ClientITF，自动重连时仍沿用原 UUID。
 * 多台仪器可并行工作，同一台仪器的发送权和应答通知由各自的客户端管理。
 * 业务适配层可以通过 getConnection(id) 复用已有的单台仪器操作。
 *
 * <h2>线程安全</h2>
 * <p>创建中的客户端先进入 opening，握手在锁外执行。注册与关闭共用 lifecycle 锁，
 * 因此 close 能取消尚未完成的连接，关闭后不会再有新 UUID 进入连接表。
 *
 * <h2>典型用法</h2>
 * <pre>
 *   try (var mgr = new SocketConnectionManager()) {
 *     // 依次连接三台仪器
 *     UUID scope   = mgr.createConnection("192.168.1.10", 5025, new LineProtocol());
 *     UUID gen     = mgr.createConnection("192.168.1.20", 5025, new LineProtocol());
 *     UUID binary  = mgr.createConnection("192.168.1.30", 9000, new LengthFieldProtocol());
 *
 *     // 按 UUID 直接发命令（发送前由客户端检查连接）
 *     Response v = mgr.sendAndRegex(scope, "MEAS:VOLT?", "VOLT:[0-9.]+\\r\\n", Duration.ofSeconds(3));
 *     mgr.sendAndRegex(gen, "PING", "PONG\\r\\n");
 *
 *     // 批量断开：try-with-resources 退出时自动 disconnectAll()
 *   }
 * </pre>
 */
public class SocketConnectionManager implements AutoCloseable {

    /**
     * 所有已登记连接，key = 业务层 UUID，value = 底层 ClientITF。
     */
    private final ConcurrentMap<UUID, ClientITF> connections = new ConcurrentHashMap<>();

    // 创建登记与批量关闭共用此锁。单条移除直接使用并发映射的原子 remove，TCP 握手在锁外完成。
    private final Object lifecycle = new Object();
    // opening 保存已开始创建、尚未登记 UUID 的客户端。shutdown 和 opening 都由 lifecycle 保护。
    // 仅靠 ConcurrentHashMap 无法保证检查关闭状态与登记新连接这两步一起完成。
    private final Set<ClientITF> opening = new HashSet<>();
    private boolean shutdown;

    // ==================================================================
    //  创建连接
    // ==================================================================

    /**
     * 创建一个新的 TCP 连接，自动 init + connect，并返回唯一标识 UUID。
     *
     * <p>这是最常用的便捷入口 —— 一行代码连一台仪器。
     * 如果 connect 失败（网络不通、服务端没起等），会抛 {@link SocketClientException}，
     * 此时不会有"半成品"连接留在 map 里。
     *
     * @param host     目标主机
     * @param port     目标端口
     * @param protocol 协议实现（LineProtocol / LengthFieldProtocol / 自定义）
     * @return 该连接的唯一 UUID，后续所有操作都用它来定位
     * @throws IllegalStateException 如果管理器已经 shutdown
     * @throws SocketClientException 如果 TCP 连接建立失败
     */
    public UUID createConnection(String host, int port, Protocol protocol) {
        // ① 用主机和端口生成默认配置，连接超时、应答时限和重连策略都从这份配置读取。
        // ② 将配置和调用者提供的协议交给下面的重载，两个入口共用同一套登记和失败清理流程。
        return createConnection(SocketClientConfig.defaults(host, port), protocol);
    }

    /**
     * 每个客户端应独占一个有状态的协议实例，避免不同仪器的半帧混在一起。
     *
     * @param config   目标仪器的地址、超时和重连配置
     * @param protocol 本次连接独占的协议实例，不与其他客户端共用解码缓存
     */
    public UUID createConnection(SocketClientConfig config, Protocol protocol) {
        // ① 为这条连接创建独立客户端。此时还没有打开 Socket，也没有可供外部查询的 UUID。
        // 协议实例直接传给客户端，不会自动复制。有解码缓存的协议应为每条连接单独创建。
        ClientITF client = new SocketClientITFImpl(config, protocol);

        // ② 与 disconnectAll() 使用同一把锁，把关闭检查、初始化和加入 opening 放在一起。
        // 如果检查后就放锁，管理器可能在客户端登记前完成清理，遗漏这条正在创建的连接。
        synchronized (lifecycle) {
            // ③ 管理器一旦关闭就拒绝新连接。此时尚未初始化或握手，可以直接退出。
            if (shutdown) throw new IllegalStateException("SocketConnectionManager is shutdown");
            // ④ 允许客户端接受 connect() 调用。init() 只准备会话，耗时的 TCP 握手留到锁外。
            client.init();

            // ⑤ 把尚未分配 UUID 的客户端加入 opening。即使下一步阻塞在握手或重试等待中，
            // disconnectAll() 也能找到这个客户端并请求取消。
            opening.add(client);
        }

        try {
            // ⑥ 释放 lifecycle 后再建连。仪器 A 无响应时，仪器 B 仍能登记，关闭线程也能进入。
            // 客户端负责连接重试和启动常驻接收线程，管理器只等待本次建连结果。
            client.connect();

            // ⑦ 建连成功后生成业务标识。后续自动重连只替换客户端内部的 Socket，调用方沿用该 UUID。
            UUID id = UUID.randomUUID();

            // ⑧ 重新取得 lifecycle 锁，把从 opening 移除和写入 connections 放在同一临界区。
            // 这样批量关闭只能在交接前或交接后取得锁，两边都能找到需要清理的客户端。
            synchronized (lifecycle) {
                // ⑨ 例如握手刚返回，关闭线程先取得锁并清空 opening。此时 remove 返回 false，
                // 即使握手成功也必须停止登记，否则已关闭的管理器会重新出现连接。
                if (!opening.remove(client)) {
                    throw new IllegalStateException("manager closed during connection");
                }

                // ⑩ 校验通过后才发布映射。从此其他线程可以按 UUID 找到已完成建连的客户端。
                connections.put(id, client);
                // ⑪ 返回已登记的 UUID。退出同步块会释放锁，之后其他线程仍可立即断开这条连接。
                return id;
            }
        } catch (RuntimeException | Error failure) {
            // ⑫ 建连或登记失败时，在同一把锁下撤销临时登记。若批量关闭已经清空 opening，
            // 再次 remove 只会返回 false，无需恢复或重新登记。
            synchronized (lifecycle) {
                opening.remove(client);
            }

            // ⑬ 在锁外清理可能已打开的 Socket 和接收线程，避免资源释放拖住其他连接的登记。
            client.disconnect();
            // ⑭ 原样抛出本次失败，让调用方能区分网络错误和管理器关闭导致的取消。
            throw failure;
        }
    }

    // ==================================================================
    //  下发命令（核心入口）
    // ==================================================================

    /**
     * 发送字符串命令 + 正则匹配响应（最常用）。
     *
     * <p>内部会自动检查该 UUID 对应的连接是否还活着，断了会自动重连
     * （重连逻辑在 SocketClientITFImpl.ensureConnected 里）。
     *
     * @param id      连接 UUID
     * @param command 字符串命令（如 "MEAS:VOLT?"）
     * @param regex   期望响应的正则（如 "VOLT:[0-9.]+\\r\\n"）
     * @param timeout 写入和应答的共用时限，最长 5 分钟，传 null 使用该连接的默认值
     * @return 匹配的应答，或超时后带有 {@link Response#isPartial()} 标记的部分数据
     * @throws SocketClientException 应答超时且没有可用数据，或发生连接、收发错误
     */
    public Response sendAndRegex(UUID id, String command, String regex, Duration timeout) {
        // ① 按 UUID 查找已登记的客户端。找不到就直接报错，避免向错误的仪器发送命令。
        // ② 由 ClientITF 按协议字符集编码命令，编译一次正则并逐帧做整串匹配。
        // ③ 等待期间不持有 lifecycle 锁。直接返回客户端的结果，保留超时部分数据及其标记。
        return requireConnection(id).sendAndRegex(command, regex, timeout);
    }

    /**
     * 等同于 {@code sendAndRegex(id, command, regex, null)}，使用连接 config 默认超时。
     *
     * @param id      已登记的连接标识
     * @param command 按该连接的协议字符集编码的命令正文
     * @param regex   对完整响应文本执行整串匹配的正则，行协议需考虑终止符
     */
    public Response sendAndRegex(UUID id, String command, String regex) {
        // ① 传入 null，由目标客户端读取自己的 responseTimeout。不同仪器可以使用不同的默认时限。
        return sendAndRegex(id, command, regex, null);
    }

    /**
     * 发送命令 + 自定义 matcher 匹配响应（高级用法）。
     *
     * @param id      连接 UUID
     * @param command 命令对象（支持二进制 payload）
     * @param matcher 自定义匹配逻辑（可以查状态码、字段值、字节长度等）
     * @param timeout 写入和应答的共用时限，最长 5 分钟，传 null 使用该连接的默认值
     * @return 与 {@link ClientITF#sendAndMatch(Command, Predicate, Duration)} 一致，超时有数据时返回部分结果
     */
    public Response sendAndMatch(UUID id, Command command, Predicate<Response> matcher, Duration timeout) {
        // ① 先定位客户端，再将命令、匹配器和时限一起传入，保留二进制命令的原始字节。
        // ② 目标客户端用 sendPermit 串行处理同一会话的请求。接收线程投递候选帧，
        // 发送线程醒来后执行 matcher，其他 UUID 的请求无需等待这次匹配。
        return requireConnection(id).sendAndMatch(command, matcher, timeout);
    }

    /**
     * 等同于 {@code sendAndMatch(id, command, matcher, null)}，使用 config 默认超时。
     *
     * @param id      已登记的连接标识
     * @param command 待协议编码的命令正文，可包含二进制数据
     * @param matcher 在调用线程判断完整帧是否属于本次请求的条件
     */
    public Response sendAndMatch(UUID id, Command command, Predicate<Response> matcher) {
        // ① 复用带时限的重载。null 表示采用该连接的默认应答时限，匹配条件保持不变。
        return sendAndMatch(id, command, matcher, null);
    }

    // ==================================================================
    //  监听器管理（双模式）
    // ==================================================================

    /**
     * 给指定连接注册一个异步回调监听器。
     *
     * @param id       接收数据的连接标识，必须已登记
     * @param listener 该连接的完整帧回调，不能为 {@code null}
     */
    public void addListener(UUID id, DataListener listener) {
        // ① 先确认 UUID 已登记，再把监听器加入该客户端的订阅集合，其他连接的订阅不受影响。
        // ② 注册完成后由客户端的回调线程分发完整帧，本次调用无需等待仪器发来数据。
        requireConnection(id).addListener(listener);
    }

    /**
     * 移除指定连接上的某个监听器。
     *
     * @param id       目标连接标识，连接已移除时直接返回
     * @param listener 要从该连接移除的监听器
     */
    public void removeListener(UUID id, DataListener listener) {
        // ① 取消订阅可能与断开同时发生。直接查表，允许连接已经被移除，方便在清理阶段调用。
        ClientITF client = connections.get(id);
        // ② 找到客户端才移除监听器。回调线程若已取得本轮订阅快照，仍可能执行本轮回调。
        if (client != null) client.removeListener(listener);
    }

    /**
     * 获取指定连接的阻塞式监听器（可以 take() 等待下一条数据）。
     *
     * @param id 已登记的连接标识，同一会话的调用者共享阻塞读取队列
     */
    public BlockingDataListener blockingListener(UUID id) {
        // ① 按 UUID 取得当前会话的阻塞监听句柄。实际等待发生在调用方执行 take() 或 poll() 时。
        // ② 同一会话的多次查询返回同一个队列，多个读取者会竞争取帧。异步回调使用独立队列。
        return requireConnection(id).blockingListener();
    }

    // ==================================================================
    //  连接状态 / 查询
    // ==================================================================

    /**
     * 返回本地最后一次观测到的连接状态，远端关闭由接收线程异步发现。
     *
     * @param id 待查询的非空连接标识，未登记时返回 {@code false}
     */
    public boolean isConnected(UUID id) {
        // ① 只查一次连接表。若 UUID 已移除，下面的短路判断直接返回 false。
        ClientITF client = connections.get(id);
        // ② 由客户端检查本地 Socket 和输入输出状态。查询不会发探测包或触发重连，
        // 返回 true 也不能保证下一次写入成功，远端断线可能尚未被本地发现。
        return client != null && client.isConnected();
    }

    /**
     * 获取指定连接的底层 ClientITF（高级用法）。
     *
     * <p>什么时候需要直接拿到底层对象？比如：
     * <ul>
     *   <li>你想先 connect() 但不 send，等准备好再发</li>
     *   <li>你想手动调 connect() 触发一次重连</li>
     *   <li>你想直接操作 ClientITF 的其他 API</li>
     * </ul>
     *
     * @param id 待查询的非空连接标识，未登记时返回 {@code null}
     * @return 底层 ClientITF；如果该 UUID 不存在返回 null（不抛异常，方便判空）
     */
    public ClientITF getConnection(UUID id) {
        // ① 返回已登记的客户端引用，未登记时返回 null。查询不会延长连接寿命，
        // 其他线程仍可在查询返回后断开连接，调用者要处理后续操作失败。
        return connections.get(id);
    }

    /**
     * 返回已登记连接的 UUID 副本（不可修改，并发遍历时弱一致）。
     */
    public Set<UUID> activeConnections() {
        // ① 从连接表复制已登记的 UUID。正在握手的客户端还在 opening 中，暂时断线待重连的记录仍在表中。
        // ② 返回不可修改的独立集合，后续增删不会改变它。复制时没有锁住整张表，
        // 若恰好有连接加入或移除，结果可能包含部分并发变更。
        return Set.copyOf(connections.keySet());
    }

    /**
     * 返回当前管理的连接数量。
     */
    public int size() {
        // ① 统计已登记的 UUID 数量，跳过仍在 opening 中的客户端。并发增删时该值只适合观测，
        // 不能根据数量大于零就断定某个 UUID 仍可用。
        return connections.size();
    }

    // ==================================================================
    //  断开 / 清理
    // ==================================================================

    /**
     * 断开并移除指定连接。
     *
     * <p>断开后这个 UUID 就失效了，后续用同一个 UUID 再调用 sendAndRegex 等方法会抛
     * {@link IllegalArgumentException}。如果需要重新连，必须调 {@link #createConnection}
     * 获取一个新的 UUID。
     *
     * @param id 目标连接 UUID
     */
    public void disconnect(UUID id) {
        // ① 通过一次原子 remove 同时摘除映射并取得客户端。两个线程同时断开同一 UUID 时，
        // 只有一个能取到该映射。此前已拿到客户端引用的调用仍可能正在收发。
        ClientITF removed = connections.remove(id);
        // ② 未找到映射时直接结束。重复断开同一 UUID 不会再次操作已移除的客户端。
        if (removed != null) {
            try {
                // ③ 不持有 lifecycle 锁，交给客户端关闭 Socket 并唤醒等待者。这里忽略清理时的运行时异常，
                // 即使清理失败，映射也已经移除，调用者无法再通过原 UUID 重试。
                removed.disconnect();
            } catch (RuntimeException ignored) { /* NOP */ }
        }
    }

    /**
     * 断开所有连接 + 关闭管理器。
     *
     * <p>调用后 {@link #shutdown} 置 true，再也不能创建新连接。
     * 适合在应用关闭时统一调用，或者通过 try-with-resources 自动触发。
     */
    public void disconnectAll() {
        // ① 准备本次调用独立使用的关闭集合。先收集客户端引用，稍后再逐个释放网络资源。
        Set<ClientITF> closing;
        // ② 与创建连接的两次登记共用 lifecycle 锁，防止收集期间有客户端从 opening 转入连接表。
        synchronized (lifecycle) {
            // ③ 先永久关闭创建入口。之后进入 createConnection() 的线程将在初始化前被拒绝。
            shutdown = true;
            // ④ 复制尚未登记 UUID 的客户端。只遍历 connections 会漏掉仍在握手或退避的调用。
            closing = new HashSet<>(opening);

            // ⑤ 再加入已经登记的客户端。单个 disconnect(id) 可并发移除映射，若它已取走客户端，
            // 它会负责关闭。若这里也已收集到该引用，两条路径都可能调用客户端的 disconnect()。
            closing.addAll(connections.values());

            // ⑥ 清空临时登记。即便握手随后成功，创建线程也无法通过 opening.remove(client) 的二次检查。
            opening.clear();
            // ⑦ 清空已登记的 UUID，让后续查询无法再通过管理器拿到这些客户端。
            connections.clear();
        }
        // ⑧ 释放 lifecycle 后逐个断开连接。其他线程无需等待全部 Socket 关闭即可观察到管理器已关闭。
        // 这里没有逐项捕获异常，若某次 disconnect() 抛出运行时异常，后续遍历也会停止。
        closing.forEach(ClientITF::disconnect);
    }

    /**
     * AutoCloseable 实现 —— 等价于 {@link #disconnectAll()}。
     */
    @Override
    public void close() {
        // ① try-with-resources 退出时进入这里，和显式调用 disconnectAll() 一样永久关闭管理器。
        disconnectAll();
    }

    // ==================================================================
    //  内部工具
    // ==================================================================

    /**
     * 按 UUID 获取连接，不存在则抛 IllegalArgumentException。
     * 是 sendAndRegex / addListener / blockingListener 等所有需要"连接必须存在"的方法的前置校验。
     *
     * @param id 要查找的连接标识，为 {@code null} 或尚未登记时抛出 {@code IllegalArgumentException}
     */
    private ClientITF requireConnection(UUID id) {
        // ① 在访问 ConcurrentHashMap 前检查空参数，给调用方明确的 UUID 参数错误。
        if (id == null) throw new IllegalArgumentException("connection uuid is null");
        // ② 只查一次表并保存结果，避免先 containsKey() 再 get() 时映射恰好被其他线程删除。
        ClientITF client = connections.get(id);
        // ③ 未登记和已移除都会得到 null。异常中带上原 UUID，便于多台仪器同时工作时定位调用。
        if (client == null) {
            throw new IllegalArgumentException(
                    "no connection registered for uuid=" + id
                            + "; call createConnection() first, or maybe disconnect() was already called");
        }
        // ④ 返回刚才查到的客户端。这里只验证登记关系，发送前的连接检查和自动重连仍由客户端负责。
        return client;
    }
}
