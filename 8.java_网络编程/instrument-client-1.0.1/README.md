# Instrument Client

Java 17 仪器客户端，支持 TCP、TLS 和可选的 8N1 串口。V1 使用常驻接收线程与双信号量协调同步请求。V2 支持异步请求、编号应答、自动恢复和多设备批量操作。

## 按任务查找

| 你要做什么 | 从这里开始 |
|---|---|
| 首次运行 | [本机测试](#quickstart) · [连接单台设备](#single) |
| 维护 V1 | [调用与配置](docs/V1.md) · [读写时序](docs/V1.md#timing) · [超时与部分结果](docs/V1.md#timeout) · [稳定性复验](docs/V1.md#checks) |
| 使用 V2 | [包结构与迁移](docs/V2.md#packages) · [协议与推送](docs/V2.md#protocol) · [串口接入](docs/V2.md#transport) · [TLS 本机证书与测试](docs/V2.md#tls) · [生产配置](docs/V2.md#config) · [编号与乱序应答](docs/V2.md#correlation) |
| 管理多台设备 | [批量操作示例](docs/V2.md#devices) · [设计模式与时序图](docs/V2.md#design) · [锁、队列与取消](docs/V2.md#concurrency) |
| 排查故障 | [线程与等待位置](docs/工程检视表.md#threads) · [V2 运行排障](docs/V2.md#diagnosis) · [历史复现记录](docs/工程检视表.md#history) |
| 测试与交付 | [回归测试入口](docs/工程检视表.md#tests) · [设计、测试、发布检视表](docs/工程检视表.md#review) |
| 理解原理 | [网络编程参考](docs/网络编程参考.md) |

<a id="quickstart"></a>

## 先跑一个测试

在包含 `pom.xml` 的目录中，使用 JDK 17 和 Maven 3.6+ 执行下列命令。

```shell
mvn test "-Dtest=InstrumentClientTest#pingPong"
```

打开 [InstrumentClientTest](src/test/java/com/example/v2/integration/InstrumentClientTest.java)，先读 `pingPong()`。它会启动一台本机模拟仪器，检查收到的命令和行尾，再回复一行数据。端口由系统分配，不需要真实仪器或预先启动服务端。

```text
客户端发出    PING\r\n
仪器回复      PONG\r\n
reply.text()  PONG
```

运行全部回归测试使用 `mvn test`。按版本、故障场景和压力参数复验时，见[测试入口](docs/工程检视表.md#tests)。

<a id="single"></a>

## 连接一台仪器

[ClientExample](src/main/java/com/example/v2/example/ClientExample.java) 可直接在 IDE 中运行。它需要在 `127.0.0.1:5025` 上启动支持 `PING` 和 `MEAS:VOLT?` 的设备或模拟服务。连接真实设备时替换地址和命令。

```java
import com.example.v2.client.InstrumentClients;
import com.example.v2.model.Command;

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

如果设备会主动推送告警，请匹配明确的应答字段，避免把推送当作查询结果。写入成功只代表本机完成写操作，不能证明仪器执行了指令。

## 版本差异与迁移

| 行为 | V1 | V2 |
|---|---|---|
| 文本正则 | 默认包含行尾 | 匹配正文，不包含行尾 |
| 监听 | 可看到已匹配的完整应答 | 普通请求只分发未匹配帧，未知编号应答会丢弃 |
| 应答超时 | 有数据时先检查 `isPartial()` 和 `isTruncated()`，无数据时抛异常 | 普通请求超时会关闭旧连接，编号请求只注销本条 |
| 重发 | 写入或刷新失败默认重发一次。不可重复命令请关闭 `retrySendOnWriteFailure` | 默认不重发命令。只有明确配置幂等性和重试次数才允许重发 |

- 原 V2 三参数同步 `request(command, matcher, timeout)` 仍可用。新代码可直接用 `sendAndMatch` 或 `sendAndRegex`。
- 旧五参数与六参数配置仍可用。高级参数通过 `ClientConfig.builder()` 设置。同步请求使用独立的 `sendWithOptions` 入口，避免旧代码传入 `null` 时与 Duration 重载冲突。
