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
 * <h3>线程安全</h3>
 * <p>创建中的客户端先进入 opening，握手在锁外执行。注册与关闭共用 lifecycle 锁，
 * 因此 close 能取消尚未完成的连接，关闭后不会再有新 UUID 进入连接表。
 *
 * <h3>典型用法</h3>
 * <pre>
 *   try (var mgr = new SocketConnectionManager()) {
 *     // 同时连三台仪器
 *     UUID scope   = mgr.createConnection("192.168.1.10", 5025, new LineProtocol());
 *     UUID gen     = mgr.createConnection("192.168.1.20", 5025, new LineProtocol());
 *     UUID binary  = mgr.createConnection("192.168.1.30", 9000, new LengthFieldProtocol());
 *
 *     // 按 UUID 直接发命令（底层自动 init + connect + send）
 *     Response v = mgr.sendAndRegex(scope, "MEAS:VOLT?", "VOLT:[0-9.]+\\r\\n", Duration.ofSeconds(3));
 *     mgr.sendAndRegex(gen, "PING", "PONG\\r\\n");
 *
 *     // 批量断开：try-with-resources 退出时自动 disconnectAll()
 *   }
 * </pre>
 */
public class SocketConnectionManager implements AutoCloseable {

    /**
     * 所有活跃连接，key = 业务层 UUID，value = 底层 ClientITF。
     */
    private final ConcurrentMap<UUID, ClientITF> connections = new ConcurrentHashMap<>();

    // 只在登记、移除和关闭时持有锁，TCP 握手在锁外完成。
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
        return createConnection(SocketClientConfig.defaults(host, port), protocol);
    }

    /** 每个客户端应独占一个有状态的协议实例，避免不同仪器的半帧混在一起。 */
    public UUID createConnection(SocketClientConfig config, Protocol protocol) {
        ClientITF client = new SocketClientITFImpl(config, protocol);
        synchronized (lifecycle) {
            if (shutdown) throw new IllegalStateException("SocketConnectionManager is shutdown");
            client.init();
            opening.add(client);
        }

        try {
            // 此处已释放 lifecycle，其他客户端仍可登记或关闭。若关闭发生在握手期间，
            // disconnectAll 会从 opening 取走当前客户端，下面的二次检查会阻止它重新入表。
            client.connect();
            UUID id = UUID.randomUUID();
            synchronized (lifecycle) {
                // 关闭操作会同时清空 opening，握手期间被取消的客户端不能再登记。
                if (!opening.remove(client)) {
                    throw new IllegalStateException("manager closed during connection");
                }
                connections.put(id, client);
                return id;
            }
        } catch (RuntimeException | Error failure) {
            synchronized (lifecycle) {
                opening.remove(client);
            }
            client.disconnect();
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
        return requireConnection(id).sendAndRegex(command, regex, timeout);
    }

    /**
     * 等同于 {@code sendAndRegex(id, command, regex, null)}，使用连接 config 默认超时。
     */
    public Response sendAndRegex(UUID id, String command, String regex) {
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
        return requireConnection(id).sendAndMatch(command, matcher, timeout);
    }

    /**
     * 等同于 {@code sendAndMatch(id, command, matcher, null)}，使用 config 默认超时。
     */
    public Response sendAndMatch(UUID id, Command command, Predicate<Response> matcher) {
        return sendAndMatch(id, command, matcher, null);
    }

    // ==================================================================
    //  监听器管理（双模式）
    // ==================================================================

    /**
     * 给指定连接注册一个异步回调监听器。
     */
    public void addListener(UUID id, DataListener listener) {
        requireConnection(id).addListener(listener);
    }

    /**
     * 移除指定连接上的某个监听器。
     */
    public void removeListener(UUID id, DataListener listener) {
        ClientITF client = connections.get(id);
        if (client != null) client.removeListener(listener);
    }

    /**
     * 获取指定连接的阻塞式监听器（可以 take() 等待下一条数据）。
     */
    public BlockingDataListener blockingListener(UUID id) {
        return requireConnection(id).blockingListener();
    }

    // ==================================================================
    //  连接状态 / 查询
    // ==================================================================

    /**
     * 返回本地最后一次观测到的连接状态，远端关闭由接收线程异步发现。
     */
    public boolean isConnected(UUID id) {
        ClientITF client = connections.get(id);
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
     * @return 底层 ClientITF；如果该 UUID 不存在返回 null（不抛异常，方便判空）
     */
    public ClientITF getConnection(UUID id) {
        return connections.get(id);
    }

    /**
     * 返回当前所有活跃连接的 UUID 集合（不可变快照）。
     */
    public Set<UUID> activeConnections() {
        return Set.copyOf(connections.keySet());
    }

    /**
     * 返回当前管理的连接数量。
     */
    public int size() {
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
     * 获取一个**新的 UUID**。
     *
     * @param id 目标连接 UUID
     */
    public void disconnect(UUID id) {
        ClientITF removed = connections.remove(id);
        if (removed != null) {
            try {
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
        Set<ClientITF> closing;
        synchronized (lifecycle) {
            shutdown = true;
            closing = new HashSet<>(opening);
            closing.addAll(connections.values());
            opening.clear();
            connections.clear();
        }
        // 锁内摘下引用，锁外关闭网络资源。一个客户端释放较慢时，其他调用者仍可读到关闭状态。
        closing.forEach(ClientITF::disconnect);
    }

    /**
     * AutoCloseable 实现 —— 等价于 {@link #disconnectAll()}。
     */
    @Override
    public void close() {
        disconnectAll();
    }

    // ==================================================================
    //  内部工具
    // ==================================================================

    /**
     * 按 UUID 获取连接，不存在则抛 IllegalArgumentException。
     * 是 sendAndRegex / addListener / blockingListener 等所有需要"连接必须存在"的方法的前置校验。
     */
    private ClientITF requireConnection(UUID id) {
        if (id == null) throw new IllegalArgumentException("connection uuid is null");
        ClientITF client = connections.get(id);
        if (client == null) {
            throw new IllegalArgumentException(
                    "no connection registered for uuid=" + id
                            + "; call createConnection() first, or maybe disconnect() was already called");
        }
        return client;
    }
}
