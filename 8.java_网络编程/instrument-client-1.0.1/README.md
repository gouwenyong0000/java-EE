# Instrument Client

面向实验室仪器、测试设备及支持 TCP 自定义协议设备的 Java 17 通信客户端框架。提供 TCP
连接管理、协议编解码、请求/响应匹配、异步数据接收、断线自动重连、命令幂等性重试、拦截器链、运行时指标与诊断能力。

## 主要功能

| 能力       | 说明                                                                                  |
|------------|---------------------------------------------------------------------------------------|
| 连接管理   | TCP 连接建立、状态监听、优雅关闭及自动重连（指数退避 + 抖动）                         |
| 协议编解码 | 行协议（LF/CRLF）和长度字段二进制协议，可扩展自定义协议                               |
| 请求模式   | 同步请求 `request()`、异步请求 `requestAsync()`、无应答发送 `send()`                  |
| 响应匹配   | 通过 `ResponseMatcher` 区分请求响应与非请求数据，支持 contains/equals/regex/predicate |
| 异步数据   | `DataListener` 事件监听、`BlockingDataListener` 阻塞式读取、溢出策略                  |
| 拦截器链   | `ClientInterceptor` 拦截请求/响应生命周期，用于日志、监控、审计                       |
| 幂等重试   | `CommandIdempotency` 标记命令幂等性，控制网络异常时的重试行为                         |
| 指标与诊断 | `ClientMetrics` 运行时指标快照、`ClientDiagnostics` 诊断报告                          |

## 环境要求

- JDK 17 或更高版本
- Maven 3.6 或更高版本

## 架构概览

```
┌─────────────────────────────────────────────────────────────┐
│                     业务调用方                               │
│         client.request() / client.send() / ...              │
└────────────────────────┬────────────────────────────────────┘
                         │
                         ▼
┌─────────────────────────────────────────────────────────────┐
│                  api 层（面向用户）                           │
│  InstrumentClient  InstrumentClients  ResponseMatcher        │
│  DataListener  ConnectionListener  ClientInterceptor         │
│  BlockingDataListener                                       │
└────────────────────────┬────────────────────────────────────┘
                         │
                         ▼
┌─────────────────────────────────────────────────────────────┐
│               transport 层（核心实现）                        │
│  ┌──────────────┐  ┌──────────────┐  ┌──────────────┐       │
│  │InstrumentClientImpl│  │ RequestManager │  │ResponseDispatcher│  │
│  └──────────────┘  └──────────────┘  └──────────────┘       │
│  ┌──────────────┐  ┌──────────────┐  ┌──────────────┐       │
│  │   Receiver    │  │PendingRequest │  │  ReconnectPolicy │  │
│  └──────────────┘  └──────────────┘  └──────────────┘       │
│                         │                                   │
│            ┌────────────┼────────────┐                      │
│            ▼            ▼            ▼                      │
│     ┌──────────┐  ┌──────────┐  ┌──────────┐               │
│     │TcpConnection│  │ProtocolEncoder│  │ProtocolDecoder│    │
│     └──────────┘  └──────────┘  └──────────┘               │
└─────────────────────────────────────────────────────────────┘
                         │
                         ▼
┌─────────────────────────────────────────────────────────────┐
│              core 层（配置、模型、异常、指标、诊断）            │
│  ClientConfig  CommandFrame  Response  CommandIdempotency         │
│  ClientMetrics  ClientDiagnostics  InstrumentException       │
└─────────────────────────────────────────────────────────────┘
```

## 包结构

### V2（`com.example.v2`）

通过 `bootstrap.InstrumentClients` 创建单个客户端，或通过 `bootstrap.ConnectionManager` 管理多个客户端。两者共用同一个 TCP 客户端工厂。

| 包 | 职责 |
| --- | --- |
| `api` | 客户端接口、监听器、拦截器和响应匹配器 |
| `bootstrap` | 工厂、多连接管理和 TCP 实例组装 |
| `client` | 客户端生命周期、请求上下文、等待响应的请求、接收循环和响应分发 |
| `core` | 配置、命令与响应模型、连接状态、异常、指标和诊断 |
| `protocol` | 编解码接口、分隔符协议和长度字段协议 |
| `transport` | 连接接口、`tcp` 下的 Socket 实现和 `reconnect` 下的重连策略 |
| `example` | 客户端使用示例 |

升级时，以下公开类型需要更新导入并重新编译。表中省略了 `com.example.v2.` 前缀。

| 原路径 | 新路径 |
| --- | --- |
| `api.InstrumentClients` | `bootstrap.InstrumentClients` |
| `api.ConnectionManager` 或 `transport.ConnectionManager` | `bootstrap.ConnectionManager` |
| `transport.InstrumentClientImpl` | `client.InstrumentClientImpl` |
| `core.model.RequestContext` | `client.RequestContext` |
| `transport.reconnect.ReconnectConfig` | `core.config.ReconnectConfig` |
| `transport.tcp.ConnectionState` | `core.model.ConnectionState` |
| `transport.tcp.Connection` | `transport.Connection` |

#### V2 第二轮重构的接入变化

- 推荐通过 `InstrumentClients.tcp(address, protocol, config)` 构建客户端。直接构造 `InstrumentClientImpl` 时，第四个参数为 `Supplier<? extends Connection>`。每次调用都应返回独立的连接实例，自定义实现须提供 `disconnect()` 并解除阻塞中的读写。
- `ConnectionLifecycle` 管理每次连接的接收器和请求槽。`ReconnectController` 为一次断线维护一个恢复任务。自动重连和幂等命令重试共享结果，重发期间保持命令顺序。手动 `disconnect()` 取消恢复，排队请求和在途请求失败，之后须显式调用 `connect()`。关闭客户端和多连接管理器后不能复用。
- `ReconnectPolicy.delay(attempt)` 接替 `ReconnectConfig.delayForAttempt(attempt)`。网络连接尝试次数由 `ReconnectConfig.maxAttempts` 设置，幂等命令重发次数由 `ClientConfig.Builder.requestMaxRetries(n)` 设置，默认沿用网络重连次数上限。设为 0 可保留自动重连并禁止重发。响应超时按单次发送计算，超时不会重发。
- 连接通知和数据监听器各自使用独立的串行执行器，回调可能在 API 返回之后执行。回调队列各自以 `asyncQueueCapacity` 为上限，满时丢弃新通知并增加 `listenerErrors`。拦截器在请求线程同步运行，响应匹配器在接收线程执行，应快速返回。
- `BLOCK` 策略在独立线程等待消费队列空间。写入任务缓冲区也受 `asyncQueueCapacity` 限制，满时丢弃新数据并增加 `droppedAsync`。关闭时中断等待并丢弃未执行的回调。需要无损采集时应按吞吐量配置容量、持续消费并监控丢弃计数。
- 诊断报告保留最近 128 条请求和最近一次状态变化。通过共享 `ClientMetrics` 读取实际重连尝试次数，移除了 `ClientDiagnostics.recordReconnect()` 和 `mergeMetrics()`。统计发送字节时包含协议帧头和分隔符。

在 JDK 17 环境运行 V2 测试。架构测试调用 JDK 自带的 `jdeps` 检查编译产物的包循环与分层依赖。

```shell
mvn clean test "-Dtest=com.example.v2.**.*Test,com.example.v2.ArchitectureTest"
```

### 原包结构（`com.example.instrument`）

```text
com.example.v2
├── api                         # 客户端接口与公共 API
│   ├── InstrumentClient        # 核心客户端接口（connect/request/send/close）
│   ├── InstrumentClients       # 静态工厂 + Builder
│   ├── ResponseMatcher         # 响应匹配器（函数式接口）
│   ├── DataListener            # 异步数据监听器
│   ├── BlockingDataListener    # 阻塞式数据监听器
│   ├── ConnectionListener      # 连接状态监听器
│   └── ClientInterceptor       # 请求/响应拦截器
├── protocol                    # 协议抽象与内置实现
│   ├── Protocol                # 协议接口（newEncoder/newDecoder）
│   ├── ProtocolEncoder         # 编码器接口
│   ├── ProtocolDecoder         # 解码器接口（处理半包/粘包）
│   ├── LineProtocol            # 行分隔符协议（LF/CRLF）
│   ├── LengthFieldProtocol     # 长度字段二进制协议（STX+长度+数据+校验和）
│   └── ProtocolException       # 协议异常
├── transport                   # 传输层核心实现
│   ├── InstrumentClientImpl    # 客户端核心实现（双锁、线程模型、重连调度）
│   ├── RequestManager          # 请求生命周期管理（AtomicReference + CAS）
│   ├── PendingRequest          # 待处理请求（CompletableFuture + Matcher）
│   ├── ResponseDispatcher      # 响应分发（匹配 → 异步队列 → 监听器）
│   ├── Receiver                # 接收线程（循环 read → decode → dispatch）
│   ├── ConnectionState         # 连接状态枚举（有限状态机）
│   ├── tcp/
│   │   ├── Connection          # 连接接口（connect/read/write/close）
│   │   └── TcpConnection       # Socket 实现（BIO、Socket 选项、状态机）
│   └── reconnect/
│       ├── ReconnectConfig     # 重连配置（指数退避 + 抖动）
│       └── ReconnectPolicy     # 重连策略（canAttempt/delay）
├── core                        # 公共基础
│   ├── config/
│   │   └── ClientConfig        # 客户端配置（Builder 模式）
│   ├── model/
│   │   ├── CommandFrame             # 命令（不可变、字节存储）
│   │   ├── Response            # 响应（不可变、帧/体双存储）
│   │   └── CommandIdempotency  # 幂等性枚举（IDEMPOTENT/NON_IDEMPOTENT/UNKNOWN）
│   ├── exception/
│   │   ├── InstrumentException # 基础异常
│   │   ├── ConnectionException # 连接异常
│   │   ├── RequestTimeoutException # 请求超时异常
│   │   ├── RequestCancelledException # 请求取消异常
│   │   └── ConfigurationException # 配置异常
│   ├── metrics/
│   │   └── ClientMetrics       # 指标收集器（LongAdder + Snapshot）
│   └── diagnostics/
│       └── ClientDiagnostics   # 诊断信息（状态历史、请求记录、错误统计）
└── example/
    └── ClientExample           # 使用示例
```

## 快速开始

### 最简示例

使用行协议连接本机 `5025` 端口的仪器（如 SCPI 兼容设备）：

```java
InstrumentClient client = InstrumentClients.tcp(
        new InetSocketAddress("127.0.0.1", 5025),
        LineProtocol.crlf(StandardCharsets.UTF_8),
        ClientConfig.defaults());

try {
    client.connect();
    var response = client.request(
            CommandFrame.text("*IDN?", StandardCharsets.UTF_8),
            ResponseMatcher.any(),
            Duration.ofSeconds(3),
            CommandIdempotency.IDEMPOTENT);
    System.out.println(response.text(StandardCharsets.UTF_8));
} finally {
    client.close();
}
```

### Builder 方式创建

```java
InstrumentClient client = InstrumentClients.builder("192.168.1.100", 5025,
        LineProtocol.crlf(StandardCharsets.UTF_8))
    .connectTimeout(Duration.ofSeconds(10))
    .responseTimeout(Duration.ofSeconds(5))
    .build();
```

### 自定义配置

```java
ClientConfig config = ClientConfig.builder()
    .connectTimeout(Duration.ofSeconds(10))
    .responseTimeout(Duration.ofSeconds(30))
    .receiveBufferSize(16384)
    .sendBufferSize(8192)
    .tcpNoDelay(true)
    .keepAlive(true)
    .soLingerSeconds(-1)
    .overflowPolicy(ClientConfig.OverflowPolicy.DROP_OLDEST)
    .asyncQueueCapacity(512)
    .reconnect(ReconnectConfig.defaults())
    .build();
```

### 异步请求

```java
CompletableFuture<Response> future = client.requestAsync(
    CommandFrame.text("MEAS:VOLT?", StandardCharsets.UTF_8),
    ResponseMatcher.contains("VOLT"),
    Duration.ofSeconds(5),
    CommandIdempotency.IDEMPOTENT);

future.thenAccept(r -> System.out.println(r.text(StandardCharsets.UTF_8)))
      .exceptionally(e -> { System.err.println(e.getMessage()); return null; });
```

### 无应答发送

```java
client.send(CommandFrame.text("*RST", StandardCharsets.UTF_8));
```

### 连接状态监听

```java
client.addConnectionListener(new ConnectionListener() {
    @Override public void onConnected() {
        System.out.println("已连接");
    }
    @Override public void onDisconnected(Throwable cause) {
        System.out.println("已断开: " + (cause != null ? cause.getMessage() : "主动断开"));
    }
    @Override public void onReconnecting(int attempt, Duration delay, Throwable cause) {
        System.out.println("重连中... 第" + attempt + "次，" + delay + "后重试");
    }
    @Override public void onReconnectFailed(Throwable cause) {
        System.err.println("重连失败: " + cause.getMessage());
    }
});
```

### 异步数据接收

```java
// 方式一：事件监听
client.addDataListener(response ->
    System.out.println("异步数据: " + response.text(StandardCharsets.UTF_8)));

// 方式二：阻塞式读取
BlockingDataListener listener = client.blockingDataListener();
Response data = listener.poll(Duration.ofSeconds(10));
```

### 拦截器

```java
client.addInterceptor(new ClientInterceptor() {
    @Override public void beforeRequest(CommandFrame cmd, CommandIdempotency idempotency) {
        log.info(">>> {}", cmd.text());
    }
    @Override public void afterResponse(CommandFrame cmd, Response resp, Duration latency) {
        log.info("<<< {} ({}ms)", resp.text(), latency.toMillis());
    }
    @Override public void afterFailure(CommandFrame cmd, Throwable t) {
        log.error("!!! {} failed: {}", cmd.text(), t.getMessage());
    }
});
```

### 指标与诊断

```java
ClientMetrics.Snapshot snapshot = client.metrics();
System.out.printf("发送: %d帧/%dB, 接收: %d帧(匹配%d/异步%d), 丢弃: %d, 重连: %d, 超时: %d%n",
    snapshot.sentFrames(), snapshot.sentBytes(),
    snapshot.receivedFrames(), snapshot.matchedFrames(), snapshot.asyncFrames(),
    snapshot.droppedAsync(), snapshot.reconnects(), snapshot.timeouts());

DiagnosticReport report = client.diagnostics();
System.out.println(report);
```

## 协议支持

### 行协议（LineProtocol）

通过 `FixedDelimiterProtocol` 配置 LF 或 CRLF 行结束符及字符集，适用于 SCPI 等文本命令/响应设备。解码器内部使用
`ByteArrayOutputStream` 缓存不完整数据，正确处理半包和粘包。

```java
Protocol protocol = LineProtocol.crlf(StandardCharsets.UTF_8);           // CRLF 分隔
Protocol protocol2 = LineProtocol.lf(StandardCharsets.UTF_8);            // LF 分隔
Protocol protocol3 = LineProtocol.crlf(StandardCharsets.UTF_8)           // 自定义最大帧长
    .withMaxFrameLength(4096);
```

### 长度字段协议（LengthFieldProtocol）

帧格式：`[STX=0xAA][长度(2字节,大端)][数据][XOR校验和]`。解码器使用 `ByteBuffer` 管理读写状态，处理半包/粘包/非法帧。

```java
Protocol protocol = LengthFieldProtocol.defaults(StandardCharsets.UTF_8);
Protocol protocol2 = new LengthFieldProtocol(StandardCharsets.UTF_8, 1024); // 最大载荷 1024
```

如设备使用 CRC 等其他校验算法，应实现与设备协议一致的编解码逻辑。

### 自定义协议

实现 `Protocol` 接口，提供自定义的 `ProtocolEncoder` 和 `ProtocolDecoder`。解码器需要正确处理半包、粘包及非法帧，并设置最大帧长度限制。

## 配置说明

### ClientConfig 参数

| 参数                      | 默认值      | 说明                                       |
|---------------------------|-------------|--------------------------------------------|
| `connectTimeout`          | 5s          | TCP 连接建立超时                           |
| `responseTimeout`         | 10s         | 默认请求响应超时                           |
| `socketReadTimeoutMillis` | 0（无限）   | Socket SO_TIMEOUT，仅影响 read()           |
| `receiveBufferSize`       | 8192        | Socket SO_RCVBUF 接收缓冲区                |
| `sendBufferSize`          | 8192        | Socket SO_SNDBUF 发送缓冲区                |
| `soLingerSeconds`         | -1          | SO_LINGER：-1=优雅关闭, 0=RST, >0=等待秒数 |
| `tcpNoDelay`              | true        | 禁用 Nagle 算法，减少小包延迟              |
| `keepAlive`               | true        | 启用 TCP keepalive 探测                    |
| `asyncQueueCapacity`      | 256         | 异步响应队列容量                           |
| `overflowPolicy`          | DROP_OLDEST | 队列溢出策略                               |

### 溢出策略（OverflowPolicy）

| 策略          | 行为                             |
|---------------|----------------------------------|
| `DROP_OLDEST` | 丢弃队列中最老的响应，添加新响应 |
| `DROP_NEWEST` | 丢弃新响应，保留队列中已有响应   |
| `BLOCK`       | 阻塞直到队列有空位               |
| `FAIL`        | 直接抛出 IllegalStateException   |

### 重连配置（ReconnectConfig）

| 参数           | 默认值 | 说明                           |
|----------------|--------|--------------------------------|
| `enabled`      | true   | 是否启用自动重连               |
| `maxAttempts`  | 3      | 最大重试次数                   |
| `initialDelay` | 1s     | 初始延迟                       |
| `maxDelay`     | 30s    | 最大延迟                       |
| `jitterRatio`  | 0.20   | 随机抖动比例（避免雷鸣群效应） |

延迟计算：`min(initialDelay × 2^(attempt-1), maxDelay) ± jitter`

## 核心设计

### 线程模型

```
业务线程 ────→ requestLock ────→ [注册 pending] ────→ [write 命令] ────→ [等待 future]
                                                                        ↑
Receiver 线程 ──→ [read 数据] ──→ [decode 帧列表] ──→ [dispatch 响应] ──┘
                                                                  │
                                              ┌──────────────────┘
                                              ▼
                                        [异步队列 → DataListener]

Reconnect 线程 ──→ [退避延迟] ──→ [connect] ──→ [startReceiver]

Request 线程池 ──→ [requestAsync 委托执行]
```

### 双锁策略

- **`requestLock`（公平锁）**：保护"检查 pending → 注册 → 写入命令"的原子性，同一连接同一时刻只允许一个请求占用响应通道
- **`lifecycleLock`（公平锁）**：保护连接生命周期（connect/disconnect/reconnect/close），防止多线程同时操作 Socket

### 连接状态机

```
NEW ──► CONNECTING ──成功──► CONNECTED
 │          │                    │
 │      失败/断开           异常/对端关闭
 │          ▼                    ▼
 │      DISCONNECTED ◄──────────┘
 │          │
 │       close()
 │          ▼
 └────► CLOSING ──► CLOSED（终态，不可逆）
```

### 请求生命周期

```
register(matcher) ──► [pending 等待] ──► dispatch(response) ──► future.complete(response)
                         │
                    ┌────┼────┐
                    ▼    ▼    ▼
                 超时  中断  连接断开
                    │    │    │
                    ▼    ▼    ▼
                 remove  remove  fail(cause)
                    │    │    │
                    ▼    ▼    ▼
              RequestTimeoutException / ConnectionException
```

### 响应分发逻辑

```
收到响应 → RequestManager.dispatch(response)
              │
              ├── matcher 匹配成功 → complete pending future → metrics.receivedMatched()
              │
              └── 无匹配 → 异步队列（overflowPolicy） → DataListener.onData() → metrics.receivedAsync()
```

## 请求与重试注意事项

- `connectTimeout` 用于连接建立；请求等待时间由请求调用的 `timeout` 参数控制。
- `IDEMPOTENT` 适合重复执行不会产生额外副作用的命令（如查询）；控制类命令应根据设备行为谨慎选择 `NON_IDEMPOTENT` 或
  `UNKNOWN`。
- **超时不等于命令执行失败**：连接中断或响应超时，并不一定代表设备没有执行命令。对于启动、触发、复位、写入设定值等命令，不应未经判断就自动重发。
- `DataListener` 应尽量快速返回，耗时业务处理建议交给业务线程池，避免阻塞接收流程。
- 使用完客户端后调用 `close()` 释放连接和相关资源；关闭后不要继续使用该实例（终态保护）。
- 调试原始设备报文时注意日志可能包含设备数据或业务信息。

## 测试用例

测试代码位于 `src/test/java`，主要覆盖以下方面：

| 类别         | 测试类                                                                | 重点用例                                     |
|--------------|-----------------------------------------------------------------------|----------------------------------------------|
| 协议解析     | `FixedDelimiterProtocolTest` / `LengthFieldProtocolTest`              | 半包、粘包、连续多帧、非法长度、缓冲区扩容   |
| 请求响应     | `ClientRequestTest` / `RequestManagerTest` / `ResponseDispatcherTest` | 正常响应、超时、迟到响应、未知响应、并发请求 |
| 连接生命周期 | `ClientLifecycleTest` / `ClientRetryTest`                             | 连接、关闭、重连策略、网络故障               |
| 并发与异步   | `ClientConcurrencyTest` / `ClientAsyncDataTest`                       | 并发请求、异步数据接收、发送与关闭竞争       |
| 网络故障     | `NetworkFailureIntegrationTest`                                       | 断网恢复、设备重启、延迟响应                 |
| 协议边界     | `ProtocolBoundaryIntegrationTest`                                     | 半包/粘包边界、非法帧恢复                    |
| 配置与模型   | `ClientConfigTest` / `ModelTest` / `CommandModelTest`                 | 配置参数、命令/响应模型                      |
| 指标         | `ClientMetricsTest`                                                   | 指标计数与快照                               |

运行全部测试：

```bash
mvn clean test
```

## 构建

```bash
mvn clean package
```

## 依赖

| 依赖            | 版本   | 用途                   |
|-----------------|--------|------------------------|
| SLF4J API       | 2.0.17 | 日志门面               |
| Logback Classic | 1.5.18 | 日志实现               |
| JUnit Jupiter   | 5.12.2 | 单元测试（test scope） |

## 生产化加固说明（本版本）

### 本次调整

- **有界异步请求队列**：`requestAsync()` 不再使用无界单线程执行器队列；通过 `asyncRequestQueueCapacity`
  限制排队请求数。队列已满或客户端关闭时，返回异常完成的 `CompletableFuture`，避免负载持续增长导致内存压力。
- **收紧自动重试范围**：自动重试仅针对 `ConnectionException` 且命令明确标记为 `IDEMPOTENT`
  的请求。参数错误、并发冲突和响应超时不会被当成连接故障盲目重试。响应超时后设备是否已执行命令无法仅凭 TCP 判断。
- **读超时语义修正**：配置了 `socketReadTimeoutMillis` 时，`SocketTimeoutException` 仅作为周期性唤醒，不会直接触发断连和重连。
- **连接初始化原子化**：TCP Socket 的输入/输出流在局部初始化成功后再发布；初始化失败时清理字段并关闭临时 Socket。
- **配置和解码参数校验**：校验 `SO_LINGER` 范围，解码器拒绝非法数组切片参数。
- **新增测试**：覆盖解码器非法切片、异步请求队列配置和 `SO_LINGER` 配置边界。

### 安全与部署建议

1. 当前实现是**明文 TCP**，不提供 TLS、服务端身份认证或消息级认证。仅应连接可信网络中的设备；跨网段或不可信网络使用时，应通过
   VPN/专用网络或增加经过验证的 TLS 传输实现。
2. 不要在日志、拦截器或诊断记录中输出密码、密钥、个人数据等敏感命令内容。当前 `Command.toString()` 只输出长度，不输出命令正文。
3. 对外部输入设置合理的命令长度、响应长度、请求超时和异步队列容量。长度字段协议的最大载荷由 `LengthFieldProtocol`
   配置；自定义协议也必须限制缓存增长并校验输入边界。
4. **幂等标记必须由业务确认**。读状态类命令通常较容易做到幂等；启动动作、计数器递增、触发采样等命令通常不应轻率标记为幂等。
5. TCP `write()` 成功只代表数据交给本机网络栈，不代表仪器已收到或执行。连接断开时，客户端无法仅靠 TCP 判断命令是否已被对端执行。
6. `SO_KEEPALIVE` 的探测间隔由操作系统决定，不能替代业务心跳。需要快速发现设备失联时，应定义仪器协议级心跳和超时策略。
7. `request()` 使用同步等待；当前协议无请求 ID 时，同一连接上的请求响应必须串行匹配。若设备协议支持请求
   ID，应扩展协议与请求管理以支持多路并发，而不是移除串行保护。

### 测试

在 JDK 17+、Maven 3.6+ 环境运行：

```bash
mvn clean test
```

建议 CI 至少执行 JDK 17 与当前生产 JDK
的测试矩阵，并增加以下设备/网络验证：服务端主动关闭、连接拒绝、慢响应、响应超时、半包/粘包、噪声与坏校验和、并发提交、队列满、关闭期间提交请求、重连过程中再次断网。真实设备协议测试应与本地模拟服务器测试分开。
