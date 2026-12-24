package com.example.v2.bootstrap;

import com.example.v2.api.InstrumentClient;
import com.example.v2.core.config.ClientConfig;
import com.example.v2.protocol.Protocol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 多连接管理器，统一管理多个 InstrumentClient 实例的生命周期。
 *
 * <p>使用 UUID 作为每个连接的唯一标识符，支持连接的创建、查询、删除和批量关闭。
 * 查询与移除使用并发映射。注册和关闭时使用同一把锁，确保关闭开始后不会再登记新客户端。
 * 关闭具体客户端时不持有管理器的锁，防止某个连接的清理阻塞其他连接的管理。
 *
 * <p>典型使用场景：
 * <pre>{@code
 * try (ConnectionManager manager = new ConnectionManager()) {
 *     UUID id1 = manager.add(addr1, protocol, config);
 *     UUID id2 = manager.add(addr2, protocol, config);
 *
 *     InstrumentClient client1 = manager.get(id1);
 *     client1.connect();
 *
 *     manager.remove(id2);  // 自动关闭连接
 * }  // try-with-resources 自动关闭所有连接
 * }</pre>
 */
public final class ConnectionManager implements AutoCloseable {

    // closed 与新增登记共用 this 监视器。并发映射只保证单次操作安全，无法将两步合成一个原子操作。
    private boolean closed;

    /**
     * 存储所有客户端的并发映射表，key 为 UUID，value 为 InstrumentClient 实例
     */
    private final Map<UUID, InstrumentClient> clients = new ConcurrentHashMap<>();
    private static final Logger log = LoggerFactory.getLogger(ConnectionManager.class);

    /**
     * 创建新的仪器客户端连接并注册到管理器中。
     *
     * @param address  目标仪器的网络地址（IP + 端口）
     * @param protocol 通信协议（如 FixedDelimiterProtocol、LengthFieldProtocol）
     * @param config   客户端配置（超时、缓冲区、重连策略等）
     * @return 新客户端的唯一标识符，调用方仍需按需建立连接
     * @throws IllegalStateException 管理器已经关闭，未登记的客户端会立即释放
     */
    public UUID add(InetSocketAddress address, Protocol protocol, ClientConfig config) {
        // ① 生成客户端标识，后续即使底层连接重建，业务方仍用同一 UUID 查询。
        UUID id = UUID.randomUUID();
        // ② 在管理器锁外装配客户端。工厂只准备配置和连接创建方式，实际握手由调用方触发。
        InstrumentClient client = InstrumentClients.tcp(address, protocol, config);
        // ③ 与 close() 共用管理器锁，把关闭检查和新增登记放在同一临界区。
        synchronized (this) {
            // ④ 仅在管理器仍开放时允许登记，避免新客户端漏出关闭操作已取得的快照。
            if (!closed) {
                // ⑤ 发布 UUID 与客户端的映射，其他线程随后可直接通过并发映射查询。
                clients.put(id, client);
                // ⑥ 记录标识和目标地址便于关联日志，返回标识时客户端尚不保证已经连接。
                log.info("added client id={} address={}", id, address);
                return id;
            }
        }
        // ⑦ 若关闭操作先取得锁，退出临界区后释放未登记客户端的资源。
        client.close();
        // ⑧ 明确报告管理器已关闭，调用方不会拿到一个无法查询的标识。
        throw new IllegalStateException("manager is closed");
    }

    /**
     * 根据 UUID 获取客户端连接，如果不存在则抛出异常。
     *
     * <p>适用于必须确保连接存在的场景，调用方应捕获 NoSuchElementException 处理异常情况。
     *
     * @param id 连接的唯一标识符
     * @return 对应的 InstrumentClient 实例
     * @throws NoSuchElementException 当指定的 UUID 不存在时抛出
     */
    public InstrumentClient get(UUID id) {
        // ① 从并发映射一次取得客户端引用，避免分两次判断存在性与取值。
        InstrumentClient c = clients.get(id);
        // ② 标识未登记或已经移除时立即报错，保留 UUID 便于定位调用。
        if (c == null) throw new NoSuchElementException("client not found: " + id);
        // ③ 返回现有对象。并发移除仍可能在返回后关闭它，调用者需要处理连接异常。
        return c;
    }

    /**
     * 根据 UUID 查找客户端连接，返回 Optional 包装结果。
     *
     * <p>与 {@link #get(UUID)} 不同，此方法不会抛出异常，适用于连接可能不存在的场景。
     *
     * @param id 连接的唯一标识符
     * @return 包含 InstrumentClient 的 Optional，如果不存在则返回 Optional.empty()
     */
    public Optional<InstrumentClient> find(UUID id) {
        // ① 将查询结果包装为 Optional，允许调用者在标识已移除时自行选择处理方式。
        return Optional.ofNullable(clients.get(id));
    }

    /**
     * 移除指定的客户端连接并自动关闭资源。
     *
     * <p>移除操作是原子性的，如果连接不存在则静默忽略。
     * 关闭操作会释放底层 Socket、停止接收线程、取消所有 pending 请求。
     *
     * @param id 要移除的连接的唯一标识符
     */
    public void remove(UUID id) {
        // ① 原子移除并取得原客户端。多个线程同时删除同一 UUID 时，只有一个线程能拿到它。
        InstrumentClient c = clients.remove(id);
        // ② 映射已不存在就结束，允许显式移除与批量关闭同时发生。
        if (c != null) {
            // ③ 记录正在清理的 UUID，便于结合关闭异常定位具体客户端。
            log.debug("removing client id={}", id);
            // ④ 在管理器锁外永久关闭客户端，避免长时间占锁影响其他登记操作。
            c.close();
        }
    }

    /**
     * 获取当前所有连接的唯一标识符集合。
     *
     * <p>返回的是快照副本，不会受到后续添加/删除操作的影响。
     * 适用于遍历、统计或展示当前活跃连接。
     *
     * @return 不可变的 UUID 集合，包含所有已注册连接的标识符
     */
    public Set<UUID> ids() {
        // ① 复制当前遍历可见的标识，返回后集合不随映射变化。并发增删时可能只观察到部分变化。
        return Set.copyOf(clients.keySet());
    }

    /**
     * 关闭管理器中的所有连接并清空映射表。
     *
     * <p>此方法会遍历所有客户端并调用其 close() 方法，释放所有底层资源。
     * 支持 try-with-resources 语法，确保资源正确释放。
     *
     * <p>注意：单个连接关闭失败不会影响其他连接的关闭操作。
     */
    @Override
    public void close() {
        // ① 先声明待清理标识集合，锁内确定范围，锁外逐个释放客户端资源。
        Set<UUID> remaining;
        // ② 与 add() 共用锁，保证关闭标志和剩余标识在同一次临界区内确定。
        synchronized (this) {
            // ③ 若已有线程开始关闭，当前调用直接返回，无需重复遍历，也不会等待对方完成清理。
            if (closed) return;
            // ④ 先禁止后续登记，防止取得快照后又出现未纳入清理的新客户端。
            closed = true;
            // ⑤ 复制剩余 UUID。并发 remove() 仍可取走其中的客户端，后面再次移除时会安全跳过。
            remaining = ids();
        }
        // ⑥ 退出管理器锁后遍历快照，避免持锁执行客户端断开和回调线程清理。
        for (UUID id : remaining) {
            try {
                // ⑦ 复用单个移除入口，由原子 remove 决定谁负责关闭该客户端。
                remove(id);
            } catch (RuntimeException error) {
                // ⑧ 记录当前标识的清理失败，继续释放其余客户端，避免一个异常打断整轮关闭。
                log.warn("failed to close client {}", id, error);
            }
        }
    }
}