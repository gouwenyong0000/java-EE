package com.example.v2.client;

import com.example.v2.api.InstrumentClient;
import com.example.v2.api.ResponseMatcher;
import com.example.v2.exception.ConnectionException;
import com.example.v2.exception.ErrorCode;
import com.example.v2.model.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * 多设备门面。注册成功后接管客户端，移除和关闭时负责释放连接。
 * 监视器只保护设备表和队列，网络调用、关闭和 Future 完成通知都在锁外执行。
 */
public final class DeviceGroup implements AutoCloseable {
    /** 单台设备的执行结果。单向发送和连接操作成功时 value 为 null，失败时保留原始异常。 */
    public record Result<T>(T value, Throwable error) {
        public boolean success() { return error == null; }
    }

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(DeviceGroup.class);

    private final class Device implements Runnable {
        final InstrumentClient client;
        final Deque<Job<?>> waiting = new ArrayDeque<>();
        // 从首次提交到最后一个任务结束，同一设备最多有一个调度任务。
        boolean scheduled;
        Device(InstrumentClient client) { this.client = client; }
        @Override public void run() { runNext(this); }

        // 已被线程取走时 remove 返回 false，由 runNext 在锁内检查队列是否仍有任务。
        void unscheduleIfEmpty() {
            if (waiting.isEmpty() && scheduled && workers.remove(this)) scheduled = false;
        }
    }

    private record Job<T>(Function<InstrumentClient, T> action, CompletableFuture<Result<T>> result) {
        void fail(ErrorCode code, String message) {
            result.complete(new Result<>(null, new ConnectionException(code, message, null, false)));
        }
    }

    private final Map<String, Device> devices = new LinkedHashMap<>();
    private final Set<InstrumentClient> owned = Collections.newSetFromMap(new IdentityHashMap<>());
    private final ThreadPoolExecutor workers;
    private final int capacity;
    private int outstanding;
    private boolean closed;

    /**
     * @param parallelism 最多同时执行操作的设备数
     * @param capacity 整个管理器允许的未完成设备操作数，含执行中和排队中
     */
    public DeviceGroup(int parallelism, int capacity) {
        if (parallelism < 1 || capacity < parallelism) throw new IllegalArgumentException("需要 1 <= parallelism <= capacity");
        this.capacity = capacity;
        workers = new ThreadPoolExecutor(parallelism, parallelism, 30, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(capacity), task -> {
                    Thread worker = new Thread(task);
                    worker.setName("instrument-v2-devices-" + worker.getId());
                    worker.setDaemon(true);
                    return worker;
                });
        workers.allowCoreThreadTimeOut(true);
    }

    /** 注册不触发建连。拒绝重复 ID 或同一实例的多个别名，失败时不关闭传入的客户端。 */
    public void register(String id, InstrumentClient client) {
        Objects.requireNonNull(client, "client");
        long clientId = client.metrics().clientId();
        synchronized (this) {
            checkOpen();
            if (id == null || id.isBlank() || devices.containsKey(id))
                throw new IllegalArgumentException("设备 ID 为空或重复");
            if (!owned.add(client)) throw new IllegalArgumentException("该客户端已被管理");
            devices.put(id, new Device(client));
        }
        LOG.debug("device={} client={} registered", id.replace('\r', '_').replace('\n', '_'), clientId);
    }

    /** 借用指定客户端配置监听器或执行单机操作，直接调用不经过批量队列。 */
    public synchronized InstrumentClient client(String id) {
        checkOpen();
        Device device = devices.get(id);
        if (device == null) throw new NoSuchElementException("设备未注册 " + id);
        return device.client;
    }

    private void checkOpen() {
        if (closed) throw new IllegalStateException("设备管理器已关闭");
    }

    /** 先固定成员再读取状态，避免持有管理器锁时进入客户端的生命周期锁。 */
    private <T> Map<String, T> snapshot(Function<InstrumentClient, T> read) {
        Map<String, Device> members;
        synchronized (this) { members = new LinkedHashMap<>(devices); }
        var values = new LinkedHashMap<String, T>();
        members.forEach((id, device) -> values.put(id, read.apply(device.client)));
        return Collections.unmodifiableMap(values);
    }

    public Map<String, ConnectionState> states() { return snapshot(InstrumentClient::state); }
    public Map<String, ClientMetrics> metrics() { return snapshot(InstrumentClient::metrics); }

    /** 并行建立连接，单台失败不回滚其他已建立的连接。 */
    public CompletableFuture<Map<String, Result<Void>>> connectAll() {
        return batch(null, (id, client) -> { client.connect(); return null; });
    }

    /** 按设备队列顺序断开，保留注册信息，可再次 connectAll。 */
    public CompletableFuture<Map<String, Result<Void>>> disconnectAll() {
        return batch(null, (id, client) -> { client.disconnect(); return null; });
    }

    /** 广播单向命令，成功只说明写入完成。 */
    public CompletableFuture<Map<String, Result<Void>>> sendAll(Command command) {
        Objects.requireNonNull(command);
        return batch(null, (id, client) -> { client.send(command); return null; });
    }

    /** 广播查询。多个设备可并发调用同一 matcher，匹配器应无状态或线程安全。 */
    public CompletableFuture<Map<String, Result<Response>>> queryAll(Command command, ResponseMatcher matcher,
                                                                     RequestOptions options) {
        Objects.requireNonNull(command);
        Objects.requireNonNull(matcher);
        Objects.requireNonNull(options);
        return batch(null, (id, client) -> client.sendWithOptions(command, matcher, options));
    }

    /**
     * @param commands 设备 ID 到命令的映射，提交时复制，只向指定设备发送
     * @param matcher 多台设备共享的线程安全应答匹配器
     * @param options 每台设备独立应用的等待与幂等重试策略
     */
    public CompletableFuture<Map<String, Result<Response>>> query(Map<String, Command> commands,
                                                                  ResponseMatcher matcher, RequestOptions options) {
        var copy = new LinkedHashMap<>(commands);
        copy.forEach((id, command) -> { Objects.requireNonNull(id); Objects.requireNonNull(command); });
        Objects.requireNonNull(matcher);
        Objects.requireNonNull(options);
        return batch(copy.keySet(), (id, client) -> client.sendWithOptions(copy.get(id), matcher, options));
    }

    private <T> CompletableFuture<Map<String, Result<T>>> batch(Set<String> selection,
                                                                BiFunction<String, InstrumentClient, T> action) {
        var results = new LinkedHashMap<String, CompletableFuture<Result<T>>>();
        synchronized (this) {
            checkOpen();
            // ① 在同一临界区固定成员和提交顺序。任务直接绑定旧对象，ID 复用不会转发旧命令。
            for (String id : selection == null ? devices.keySet() : selection) {
                var device = devices.get(id);
                var job = new Job<T>(client -> action.apply(id, client), new CompletableFuture<>());
                results.put(id, job.result);
                if (device == null) {
                    job.fail(ErrorCode.DEVICE_NOT_FOUND, "设备未注册 " + id);
                } else if (outstanding >= capacity) {
                    job.fail(ErrorCode.QUEUE_OVERFLOW, "设备管理器已满");
                } else {
                    outstanding++;
                    device.waiting.addLast(job);
                    if (!device.scheduled) {
                        device.scheduled = true;
                        workers.execute(device);
                    }
                }
            }
        }
        // ② 每个子任务都以 Result 结束。单台断线不会令其他设备的结果丢失。
        var batch = CompletableFuture.allOf(results.values().toArray(CompletableFuture[]::new)).thenApply(ignored -> {
            var ordered = new LinkedHashMap<String, Result<T>>();
            results.forEach((id, future) -> ordered.put(id, future.join()));
            return Collections.unmodifiableMap(ordered);
        });
        batch.whenComplete((value, error) -> {
            if (batch.isCancelled()) {
                // ③ 只撤销尚未开始的任务。已写出的指令不能撤回，也不关闭其他批次共享的连接。
                var cancelled = new HashSet<>(results.values());
                synchronized (this) {
                    for (var device : devices.values()) {
                        int before = device.waiting.size();
                        device.waiting.removeIf(job -> cancelled.contains(job.result));
                        outstanding -= before - device.waiting.size();
                        device.unscheduleIfEmpty();
                    }
                }
            }
        });
        return batch;
    }

    private void runNext(Device device) {
        Job<?> job;
        synchronized (this) {
            job = device.waiting.pollFirst();
            if (job == null) { device.scheduled = false; return; }
        }
        execute(device, job);
    }

    private <T> void execute(Device device, Job<T> job) {
        Result<T> outcome;
        try {
            outcome = new Result<>(job.action.apply(device.client), null);
        } catch (Throwable failure) {
            outcome = new Result<>(null, failure);
        }
        synchronized (this) {
            // 完成通知可能立即触发下一批提交，先归还容量，再在锁外完成 Future。
            outstanding--;
            if (device.waiting.isEmpty()) device.scheduled = false;
            else workers.execute(device);
        }
        job.result.complete(outcome);
        if (outcome.error instanceof Error fatal) throw fatal;
    }

    /** 移除成功时关闭原连接，排队任务按未写出处理。 */
    public boolean remove(String id) {
        Device device;
        List<Job<?>> skipped = new ArrayList<>();
        synchronized (this) {
            device = devices.remove(id);
            if (device == null) return false;
            drain(device, skipped);
        }
        try { device.client.close(); }
        finally {
            synchronized (this) { owned.remove(device.client); }
            skipped.forEach(job -> job.fail(ErrorCode.CLIENT_CLOSED, "设备已移除"));
        }
        return true;
    }

    private void drain(Device device, List<Job<?>> skipped) {
        outstanding -= device.waiting.size();
        skipped.addAll(device.waiting);
        device.waiting.clear();
        device.unscheduleIfEmpty();
    }

    /** 停止接单，清空排队命令，再逐台关闭。某台释放失败时继续处理其余设备。 */
    @Override public void close() {
        List<Device> members;
        List<Job<?>> skipped = new ArrayList<>();
        synchronized (this) {
            if (closed) return;
            closed = true;
            members = List.copyOf(devices.values());
            devices.clear();
            owned.clear();
            members.forEach(device -> drain(device, skipped));
            workers.shutdown();
        }
        RuntimeException failure = null;
        for (Device device : members) {
            try { device.client.close(); }
            catch (RuntimeException error) {
                if (failure == null) failure = error;
                else if (failure != error) failure.addSuppressed(error);
            }
        }
        skipped.forEach(job -> job.fail(ErrorCode.CLIENT_CLOSED, "设备管理器已关闭"));
        if (failure != null) throw failure;
    }
}
