# Instrument Client

Java 17 TCP 仪器客户端。[V1](src/main/java/com/example/v1/v1设计文档.md) 通过 `ClientITF` 统一收发命令，由常驻线程读 Socket、按协议解帧，用两个信号量协调串行发送和应答通知。V2 从一次同步查询开始介绍连接、收发、推送和断线处理。

## 先跑一个测试

在包含 `pom.xml` 的目录中，使用 JDK 17 和 Maven 3.6+ 执行下列命令。

```shell
mvn test "-Dtest=InstrumentClientTest#pingPong"
```

打开 [InstrumentClientTest](src/test/java/com/example/v2/testing/InstrumentClientTest.java)，先读 `pingPong()`。它会启动一台本机模拟仪器，检查收到的命令和行尾，再回复一行数据。端口由系统分配，不需要真实仪器或预先启动服务端。

```text
客户端发出    PING\r\n
仪器回复      PONG\r\n
reply.text()  PONG
```

运行所有 V2 测试，包括协议边界、并发和包依赖检查。

```shell
mvn clean test "-Dtest=com.example.v2.**.*Test,com.example.v2.ArchitectureTest"
```

直接运行 `mvn test` 可执行两个版本的测试。V1 和 V2 都使用本机临时端口。只验证 V1 时运行以下命令。

```shell
mvn test "-Dtest=com.example.v1.**.*Test"
```

**V1 调用方请先检查 `Response.isPartial()`。** 超时有数据时返回本次未匹配的完整帧和尾部半帧，最多保留前 2 MiB。没有可用数据时抛出 `SocketClientException`，原因为 `TimeoutException`。单次写入与等待应答共用时限，默认 10 秒，最长 5 分钟。

**V1 默认在写入或刷新失败时重连并重发一次。** 设备可能已执行原命令。不能重复执行的操作请将 `retrySendOnWriteFailure` 设为 `false`。应答超时不会触发重发。

V1 的设计与验证范围见 [V1 架构核对](V1架构核对.md) 与 [网络与长期运行稳定性检查](V1网络与长期运行稳定性检查.md)。

## 从线程名定位一次请求

两版都在写入前登记请求，接收线程持续读取字节，由协议识别完整帧。排查等待超时时，先看调用线程在等发送权还是应答，再看接收线程在读网络、解码还是执行匹配。

| 日志或线程转储中的名称 | 作用与生命周期 |
|---|---|
| `instrument-v1-request-timeout` | 所有 V1 客户端共享 `REQUEST_TIMEOUT_SCHEDULER`，只处理到期任务。关闭单个客户端时保留调度器 |
| `instrument-v1-receiver-主机:端口` | 每条物理连接一个接收线程，解帧后通知调用线程匹配 |
| `instrument-v1-listener-主机:端口` | 每个会话按需启动一个回调线程，依次通知监听器，完整应答也可被监听 |
| `instrument-v2-receiver-线程号` | 每条物理连接一个接收线程，在该线程内匹配应答。匹配器应快速返回 |
| `instrument-v2-listener-线程号` | 每个客户端一个单线程池 `listenerExecutor`，只分发未匹配帧，永久关闭客户端时停止 |

### 对照变量理解并发时序

| 要检查的问题 | V1 | V2 |
|---|---|---|
| 谁可以发送 | `sendPermit` 初始为 1，调用结束归还 | `sendLock` 是公平锁，两种发送方式共用 |
| 谁唤醒等待方 | `pendingReplies` 收到完整帧后释放 `responseReady`，调用线程取帧匹配 | `RequestManager` 通过原子操作移除当前 `PendingRequest`，再完成它的 `future` |
| 超时从何时计算 | `deadlineNanos` 在写入前确定，写入和应答共用剩余时间 | `responseTimeout` 限制写入成功后的应答等待时间 |
| 如何隔离旧连接 | 主动断开更换 `Session`，换 Socket 时重置协议缓存 | `generation` 标记主动断开，物理连接重建时创建新的解码器和请求槽 |
| 推送积压在哪里 | `blockingQueue` 与 `callbackQueue` 各自保存完整帧 | `pushQueue` 保存阻塞读取的数据，`listenerExecutor` 的队列保存待执行通知 |

源码入口包括 [V1 通信引擎](src/main/java/com/example/v1/engine/SocketClientITFImpl.java)、[V2 请求执行](src/main/java/com/example/v2/client/RequestExecutor.java)、[V2 会话切换](src/main/java/com/example/v2/client/ConnectionLifecycle.java) 和 [V2 响应分发](src/main/java/com/example/v2/client/ResponseDispatcher.java)。

## 连接一台仪器

[ClientExample](src/main/java/com/example/v2/example/ClientExample.java) 可直接在 IDE 中运行。它需要在 `127.0.0.1:5025` 上启动支持 `PING` 和 `MEAS:VOLT?` 的设备或模拟服务。连接真实设备时替换地址和命令。

```java
import com.example.v2.bootstrap.InstrumentClients;
import com.example.v2.core.model.Command;

try (var client = InstrumentClients.tcp("127.0.0.1", 5025)) {
    client.connect();

    var pong = client.sendAndRegex("PING", "PONG");
    System.out.println(pong.text());

    var voltage = client.sendAndMatch(Command.text("MEAS:VOLT?"),
            response -> response.text().startsWith("VOLT:"));
    System.out.println(voltage.text());
    System.out.println(client.getSendCount());  // 2
}
```

默认使用 UTF-8 和 CRLF。协议会自动添加行尾，正则匹配整个响应正文。需要检查完整帧时用 `bytes()`，只看正文时用 `body()` 或 `text()`。

| 需要做什么 | 调用方法 |
| --- | --- |
| 用正则匹配文本 | `client.sendAndRegex("PING", "PONG")` |
| 自定义判断或处理二进制数据 | `client.sendAndMatch(command, matcher)` |
| 指定单次等待时间 | 在上面两个方法的最后传入 `Duration.ofSeconds(2)` |
| 只写入一条无需应答的命令 | `client.send(Command.text("RANGE 10"))` |
| 查询或清零成功写入的命令数 | `client.getSendCount()`、`client.resetSendCount()` |
| 临时断开并重新使用 | `client.disconnect()`，再显式调用 `client.connect()` |
| 释放全部资源 | 使用 try-with-resources，退出时自动调用 `close()` |

### 把仪器推送和查询结果分开

假设发送 `MEAS:VOLT?` 后，依次收到 `ALARM:HOT` 和 `VOLT:3.30`。使用 `"VOLT:.*"` 可以跳过第一帧，取得第二帧。使用 `ResponseMatcher.any()` 则会把告警当成查询结果。

```java
client.addDataListener(frame -> System.out.println(frame.text())); // 回调收到 ALARM:HOT
var voltage = client.sendAndRegex("MEAS:VOLT?", "VOLT:.*");        // 返回 VOLT:3.30
var alarm = client.blockingDataListener().poll(Duration.ofSeconds(1));
```

未匹配的帧同时提供给监听器和阻塞读取端。两者可择一使用。多个读取端共享队列，`poll` 超时返回 `null`。两条队列各自有容量上限，满时淘汰最旧的等待项，适合关注最新读数的场景。

匹配器运行在接收线程，应快速返回。在匹配器内对同一客户端递归发送会抛出 `IllegalStateException`，避免与发送者互相等待。监听器在独立线程执行，可以在收到告警后同步查询详情。使用 `removeDataListener` 取消订阅，已经提交的回调仍可能执行。

### 更换协议或配置

```java
var config = new ClientConfig(
        Duration.ofSeconds(5),   // 建连时限
        Duration.ofSeconds(2),   // 默认响应时限
        Duration.ofSeconds(1),   // 两次建连之间的间隔
        2,                       // 最多再试两次
        64,                      // 每个推送队列最多等待 64 项
        Duration.ofSeconds(3));  // 单独限制一次写入和刷新
var protocol = FixedDelimiterProtocol.lf(StandardCharsets.UTF_8);
try (var client = InstrumentClients.tcp("127.0.0.1", 5025, protocol, config)) {
    client.connect();
    System.out.println(client.sendAndRegex("PING", "PONG").text());
}
```

- [ClientConfig](src/main/java/com/example/v2/core/config/ClientConfig.java) 默认建连 5 秒，写入和响应各 10 秒，重连间隔 1 秒，额外尝试 3 次，队列容量 256。
- 文本协议可选择 `FixedDelimiterProtocol.lf(...)` 或 `crlf(...)`。自定义分隔符可使用 `FixedDelimiterProtocol.of("<END>".getBytes(UTF_8), UTF_8)`，分隔符按原始字节匹配，允许跨多次读取，正文上限不包含分隔符。正则匹配使用协议字符集。读取非 UTF-8 正文时使用 `response.text(charset)`。
- 二进制协议使用 `LengthFieldProtocol.defaults(StandardCharsets.UTF_8)`。帧由 `AA`、两字节大端正文长度、正文和一字节异或校验组成。示例见 `InstrumentClientTest.binaryQuery()`。
- 多台仪器由 [ConnectionManager](src/main/java/com/example/v2/bootstrap/ConnectionManager.java) 按 UUID 管理。用 `add` 注册，`get(id).connect()` 连接，`remove(id)` 关闭其中一台，关闭管理器会释放剩余客户端。

### V2 自定义帧边界

```java
// 发送 PING<END>。接收同时识别 <END> 和单字节 00。
var text = FixedDelimiterProtocol.of("<END>".getBytes(StandardCharsets.UTF_8),
        StandardCharsets.UTF_8, new byte[]{0}).withMaxFrameLength(4096);

// 固定前缀 55 AA，长度字段为小端两字节，数值包含整个帧，无尾部校验。
// 正文 A 编码为 55 AA 05 00 41，帧头占 4 字节，调整量取 -4。
var binary = LengthFieldProtocol.builder(StandardCharsets.UTF_8, 4096)
        .prefix((byte) 0x55, (byte) 0xAA)
        .lengthField(2, java.nio.ByteOrder.LITTLE_ENDIAN)
        .lengthAdjustment(-4)
        .xorChecksum(false)
        .build();
```

- 分隔符协议参考 [Netty DelimiterBasedFrameDecoder](https://netty.io/4.1/api/io/netty/handler/codec/DelimiterBasedFrameDecoder.html)。V2 默认直接遍历缓存尾部，适合 LF、CRLF 等短分隔符。长分隔符或重复前缀较多时可用 `var kmp = text.withKmp();` 显式启用 KMP。两种方式遇到完整边界都立即输出。同一字节结束多个分隔符时取最长者，例如 CRLF 优先于 LF。若一个分隔符是另一个的完整前缀，短分隔符会先结束帧。正文自身包含分隔符时应先由上层转义。
- 长度字段参考 [Netty LengthFieldBasedFrameDecoder](https://netty.io/4.1/api/io/netty/handler/codec/LengthFieldBasedFrameDecoder.html) 和 [LengthFieldPrepender](https://netty.io/4.1/api/io/netty/handler/codec/LengthFieldPrepender.html)。偏移由固定前缀的字节数决定，可传空数组。字段宽度支持 1、2、3、4、8 字节。整帧长度等于前缀长度、字段宽度、字段值和调整量之和。字段只表示正文时，无校验取 0，带一字节 XOR 取 1。
- 两个协议均用 `Response.bytes()` 返回完整原帧，用 `Response.body()` 返回去掉帧边界的正文。长度上限按正文字节数计算。长度或校验异常时，有固定前缀可继续搜索下一帧，无固定前缀则抛出 `ProtocolException`，由客户端关闭当前连接。

构建器默认沿用原仪器布局。若长度字段只表示正文，省略 `lengthAdjustment` 即可，构建时会按是否启用 XOR 自动选择调整量。显式指定的调整量优先。两个原构造器继续可用。构建器限单线程装配，构建后的协议可复用，每条连接单独创建解码器。

### V2 设计模式与职责

| 模式或做法 | 代码入口 | 解决的问题 |
|---|---|---|
| 门面与工厂 | [InstrumentClients](src/main/java/com/example/v2/bootstrap/InstrumentClients.java)、[InstrumentClientImpl](src/main/java/com/example/v2/client/InstrumentClientImpl.java) | 调用方只操作客户端接口，每次物理重连由工厂创建独立传输 |
| 策略模式 | [FixedDelimiterProtocol](src/main/java/com/example/v2/protocol/FixedDelimiterProtocol.java) | 每个解码器在创建时选择直接遍历或 KMP，复用同一套长度检查、切帧和重置流程 |
| 建造者模式 | [LengthFieldProtocol.Builder](src/main/java/com/example/v2/protocol/LengthFieldProtocol.java) | 通过具名方法配置帧布局，编码和解码共用构造器验证过的参数 |
| 发送模板与回调 | [RequestExecutor.withSendLock](src/main/java/com/example/v2/client/RequestExecutor.java) | 固定排队、会话校验、编码和解锁顺序。只发命令直接写出，同步请求先登记、再写入、等待并清理 |
| 观察者模式 | [ResponseDispatcher](src/main/java/com/example/v2/client/ResponseDispatcher.java) | 将未匹配帧交给监听器快照，回调线程与接收线程独立 |

## 建议的测试阅读顺序

| 顺序 | 测试 | 重点 |
| --- | --- | --- |
| 1 | [InstrumentClientTest](src/test/java/com/example/v2/testing/InstrumentClientTest.java) | 心跳、电压、发送计数、告警、二进制正文和连接生命周期 |
| 2 | [FixedDelimiterProtocolTest](src/test/java/com/example/v2/protocol/FixedDelimiterProtocolTest.java) | 把一行分三次送入解码器，再把两行一次送入 |
| 3 | [LengthFieldProtocolTest](src/test/java/com/example/v2/protocol/LengthFieldProtocolTest.java) | 对照十六进制样本看长度、校验和坏帧恢复 |
| 4 | [ConnectionFailureTest](src/test/java/com/example/v2/testing/ConnectionFailureTest.java) | 无应答、半帧断线、手动断开、错误的匹配条件 |
| 5 | [ConnectionManagerTest](src/test/java/com/example/v2/testing/ConnectionManagerTest.java) | 两台仪器使用同一条查询命令，连接和结果彼此独立 |
| 6 | [ConcurrentClientTest](src/test/java/com/example/v2/testing/ConcurrentClientTest.java) | 两个线程发起查询，在告警回调中查询详情 |
| 7 | [LengthFieldRecoveryTest](src/test/java/com/example/LengthFieldRecoveryTest.java) | V1 和 V2 用同一组固定字节检查坏帧重同步、分片切点、旧半帧归属和重置 |
| 8 | [ProductionSafetyTest](src/test/java/com/example/v2/client/ProductionSafetyTest.java) | 建连排队中断、编码期间取消、重连时旧命令失效和资源释放 |
| 9 | [NetworkRegressionTest](src/test/java/com/example/v1/engine/NetworkRegressionTest.java)、[TestServerShutdownTest](src/test/java/com/example/v1/TestServerShutdownTest.java) | V1 送达后刷新失败、重复收发关闭，以及停服时释放文本和二进制连接 |

本机 TCP 测试使用 [TestInstrument](src/test/java/com/example/v2/testing/TestInstrument.java)。每个 `onConnection` 代表一次连接，`expect` 检查客户端实际发出的字节，`reply` 模拟一行应答，脚本结束时关闭该连接。拆包测试直接指定每次送入解码器的字节，避免依赖 TCP 恰好怎样分包。

## 读源码时跟踪一条命令

```text
InstrumentClients.tcp  创建客户端和连接工厂
  └─ InstrumentClientImpl.connect
       └─ ConnectionLifecycle  打开连接，启动独立的 Receiver

发送线程   sendAndRegex → RequestExecutor → 注册请求 → 写入 → 等待结果
接收线程   Receiver → 协议解码 → ResponseDispatcher
                                 ├─ 匹配成功 → RequestManager 唤醒发送者
                                 └─ 未匹配   → 推送队列和监听器
```

同一连接一次只等待一个响应。发送前先注册请求，收到回复后先清除等待对象再唤醒发送者。超时和接收同时发生时，以先移除等待对象的一方为准。见 [RequestManagerTest](src/test/java/com/example/v2/client/RequestManagerTest.java)。

### 断线和超时

1. 第一次使用和手动断开后需要调用 `connect()`。网络故障发生后，下一条命令可以按需重新建连。没有后台定时重连，纯推送设备断线后需要调用方重新连接。
2. 只有建连失败可以自动重试。写失败或响应超时都无法确定仪器是否执行了命令，客户端不会重发。见 [ConnectionLifecycleTest](src/test/java/com/example/v2/client/ConnectionLifecycleTest.java)。
3. 响应时限从写入完成后开始，不包含排队、建连和写入耗时。超时后关闭旧连接，防止迟到的响应误匹配下一条命令。新连接有独立的解码器和等待对象。
4. 当前传输为明文 TCP，部署时应使用可信网络。写入成功只代表本机完成写操作，发送计数不能作为设备执行次数。
5. 等待发送锁或建连锁时可用线程中断取消。编码返回后、写入开始前再次检查中断。若命令已开始写入，中断不能撤回已经发出的数据。
6. 设备在下一条命令发出后才补发旧应答时，请按业务序号或通道匹配。宽松正则无法区分两个同型应答。手动断开会保留订阅和积压的推送，永久关闭会清空队列。

### V2 生产运行与排障

| 观察到的现象 | 处理方式和边界 |
| --- | --- |
| 设备停止读取，发送线程卡在写入 | `writeTimeout` 到期时调度线程关闭对应会话，写入方报告 `ConnectionException`。五参数构造器沿用配置的 `responseTimeout` 数值作为独立的写入时限。单次调用传入的应答时限只影响应答等待。 |
| 同一次读取收到多个应答或推送 | 接收线程在解码前记录请求。首帧完成请求后，余下帧不能交给刚登记的新请求。内置解码器保留半帧起始时的归属，旧半帧在新请求期间补齐仍按旧归属处理。 |
| 调用方等不到下一条推送 | `disconnect()` 保留监听通道，允许手动重连后继续读取。`close()` 永久停止订阅，清理积压帧，等待中和以后调用的 `take()`、`poll()` 都会抛出 `ConnectionException`。正常轮询超时仍返回 `null`。 |
| 堆内存或线程数增长 | 每条活跃连接有一个接收线程。回调线程按需启动，空闲 30 秒后可回收。写超时调度器由客户端共享，取消的任务立即移出队列。队列按项数限流，大帧场景应同时调低帧长和队列容量。 |

- 串行排队不计入写入和响应时限。高并发业务应限制上游待发送任务数。协议没有请求 ID 时，客户端无法判断尚未读取的同形推送是否为本次应答，优先匹配设备序号或明确的响应字段。
- 自定义传输应实现阻塞读，连接关闭必须及时解除阻塞读写，避免在 `close()` 中等待接收线程结束。自定义增量解码器应实现 `hasPartialFrame()`，重新同步时用 `discardedPartialFrame()` 表明是否跳过了旧半帧。
- 关闭会请求中断正在执行的匹配和回调，用户代码仍需响应中断。不要在匹配器里做长时间计算或阻塞 I/O。建议使用 try-with-resources，在退出时调用 `close()`。
- [ProductionSafetyTest](src/test/java/com/example/v2/client/ProductionSafetyTest.java) 覆盖阻塞写入、请求归属、递归发送、回调关闭和接收线程退出。[ConnectionFailureTest](src/test/java/com/example/v2/testing/ConnectionFailureTest.java) 通过本机 TCP 对端检查连续收发与关闭。

## 从旧版本迁移

- V1 的初始化已合入 `connect()`。V2 的正则匹配正文，不需要把 `\r\n` 写进表达式。V2 只把未匹配帧送给监听器。
- 原 V2 三参数同步 `request(command, matcher, timeout)` 仍可用。新代码可直接用 `sendAndMatch` 或 `sendAndRegex`。
- 旧版的异步请求、命令幂等标记与自动重发、连接事件、拦截器、完整指标及诊断报告已移除。需要后台执行时由调用方选择线程池。
- 使用 `ClientConfig.defaults()`、五参数构造器或带独立写入时限的六参数构造器替代原有 Builder 和独立重连配置。只保留一种推送溢出策略，应用需要无损采集时须另行设计消费和流量控制。
