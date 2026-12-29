[目录](README.md) · 上一篇 [并发回调与线程池](17-ConcurrentStream.md) · 对照 [Java 主动调用 C 的 JMH 测试](12-NativeComparison.md)

# 18 JNI、JNA、FFM 多线程回调实测与选型

第 12 篇测 Java 主动调用 C 的成本。本篇让 C 从多条原生线程反过来调用 Java，继续经过数据复制、阻塞队列、线程池和完整性校验。两个实验的调用方向和计时范围不同。

## 1. 先看结果

同一台 Windows x64 电脑，每轮成功处理 32,000 条消息。下表为 5 轮正式测量的吞吐量中位数，单位为**条/秒**，越高越好。每个事件占 64 字节。不同线程数下总消息量保持不变。

| 绑定 | 1 条 C 线程 | 4 条 C 线程 | 四线程相对单线程 | 4 线程处理完整批次的中位耗时 |
| --- | ---: | ---: | ---: | ---: |
| JNI | 831,795 | 1,537,708 | 1.85 倍 | 20.81 ms |
| JNA | 23,048 | 30,264 | 1.31 倍 | 1057.38 ms |
| FFM | 1,383,766 | 1,713,365 | 1.24 倍 | 18.68 ms |

查看 [30 轮原始结果 CSV](stream/windows-jdk25.csv)。四条 C 线程下，JNI 的五轮范围约为 151.1 万～169.8 万条/秒，FFM 为 166.7 万～176.0 万条/秒，JNA 为 2.45 万～3.67 万条/秒。JNI 与 FFM 的观测区间部分重叠。这里展示这套代码在本机的表现，不做跨平台固定排名。

### 如何理解这个数字

以四线程 FFM 为例。一轮处理 32,000 条，耗时 18,676,700 纳秒。吞吐量为 32,000 × 1,000,000,000 ÷ 18,676,700，约为每秒 171 万条。每条消息都经过消费者校验。四条 C 线程并发发送，不能把批次时间除以条数当作某个事件从产生到处理完成的延迟。测端到端延迟要记录每条消息的时间戳，分别统计排队和业务处理时间。

**三个值得留意的现象**

1. 四条 C 线程都没有达到单线程吞吐量的四倍。消费者固定为两条，生产者共享一个有界队列，竞争和下游处理都可能限制扩展。没有做剖析，不能仅凭吞吐量确定瓶颈。
2. 这次 FFM 四线程的中位数比 JNI 高约 11%。控制变量还包括调用路径、线程如何进入 JVM、JIT 和 GC 等。五次短批次的结果不足以证明 FFM 一直更快。
3. JNA 默认回调在本机的耗时明显更高。该实现使用常规 Callback 分派与默认线程策略，JNI 则在线程入口和出口手动管理附加。测试没有分离线程附加、参数封送和内存分配各自占比。不要直接把差值全部归因于某一个机制。

## 2. 三套实现的关键差异

三者都运行 [stream.c](stream/stream.c) 的 produce 循环，都将独立的 Java byte[] 交给 [Pipeline.accept](stream/Pipeline.java)。C 端没有延时和设备 I/O。

| 对比项 | JNI | JNA | FFM |
| --- | --- | --- | --- |
| 线程入口 | 自定义 jni_worker | 公共 worker | 公共 worker |
| 进入 JVM | 每条 C 线程 GetEnv，必要时附加一次，退出时分离 | JNA 生成的回调入口处理，使用默认策略 | JDK 生成的 upcall 入口处理 |
| 每条消息的复制 | NewByteArray + SetByteArrayRegion | Pointer.getByteArray | reinterpret + toArray |
| 跨线程状态 | 共享 JavaVM 和全局引用，每条线程拥有独立 JNIEnv | 共享一个被强引用的 Callback，业务字段需并发安全 | 共享一个 upcallStub 及共享 Arena，业务字段需并发安全 |
| 每次循环的资源 | 每条消息删除一个局部引用 | 不把 Pointer 存入队列 | 不把外部 MemorySegment 视图存入队列 |
| 停机后 | 删除全局引用，释放 Binding | 解除会话保活，回调对象可回收 | 关闭会话 Arena，动态库全局加载 |
| 接入成本 | 需要编译额外 C 适配层 | Java 接口映射，依赖 JNA | 需要 JDK 22+ 和准确的函数描述符 |

### 2.1 JNI 如何避免每条消息都附加 JVM

[第 16 篇](16-AsyncBindings.md) 在每次同步进入 Java 的边界判断是否需要附加、分离。本例可以控制生产线程的整个生命周期，所以把附加移动到 [bridge.c](stream/bridge.c) 的 jni_worker 入口。伪代码如下。

```text
每条 C 线程开始
    读取共享的 JavaVM
    获取当前线程自己的 JNIEnv，必要时附加
    构造只在该线程栈上使用的 Local
    produce 循环
        分配 Java 数组并复制本帧
        CallIntMethod 调用 accept
        释放本次局部引用，检查 JNI 异常
    如果由自己附加，则退出前分离
每条 C 线程结束
```

全局引用让 Java 接收对象持续可达，并不意味着可以在线程之间共享 JNIEnv。注册时查找一次 accept 的方法 ID，所有工作线程复用它。如果使用由第三方 SDK 控制的线程，必须先知道线程退出时能否执行清理，不能直接照搬本例。

### 2.2 JNA 回调分派与线程策略

[JnaStream.java](stream/JnaStream.java) 中 callback 是实例字段，外层 LIVE 集合保活整个 Pipeline。C 会从多条线程调用同一个对象，Lambda 里只保留本次调用的局部变量和共享线程安全入口。若把临时 byte[] 设成实例字段供所有线程复用，会出现数据覆盖。

高频场景可在确认线程生命周期之后，单独评估 [CallbackThreadInitializer](https://java-native-access.github.io/jna/5.16.0/javadoc/com/sun/jna/CallbackThreadInitializer.html) 控制的线程行为，也可以让 C 一次传多帧。修改附加策略时需核对线程退出与分离流程。本次数据没有覆盖这些优化。

### 2.3 FFM 为什么只创建一个回调入口

[FfmStream.java](stream/FfmStream.java) 在 open 时为本次注册创建一个共享 Arena 和一个绑定当前实例的 stub。生产者复用这个函数地址。入参是 C 栈缓冲区地址及长度。地址有效期与 stub 的有效期不同，前者只到本次回调返回，后者持续到所有生产者退出。

整个批次只绑定一次入口。若每条消息都查找方法、生成 stub 或创建新的 Arena，测到的就包含额外初始化成本。平台 ABI、回调签名和线程安全仍需自己确认。

## 3. 复测方法

从本专题 README 所在目录执行。两个脚本都先做功能验证，再为每种方案单独启动一个性能测试 JVM。

**Windows PowerShell**

```powershell
./stream/run.ps1 -Jdk 'D:/Java/SDK/jdk25' -Bench
```

只测 JNI 可以增加 `-Mode jni`。若希望把测量行保存到自己的 CSV 文件，可以运行下面一组命令。最后一行写入本次终端所在目录的 my-stream.csv。

```powershell
$lines = ./stream/run.ps1 -Jdk 'D:/Java/SDK/jdk25' -Bench
$rows = $lines | Where-Object { $_ -match '^(JNI|JNA|FFM),' }
if ($rows.Count -ne 30) { throw "Incomplete benchmark" }
@('binding,producers,round,processed,elapsed_ns,events_per_second') + $rows | Set-Content -Encoding utf8 my-stream.csv
```

**Linux 或 macOS**

```bash
bash stream/run.sh all bench
```

将 all 换成 jni、jna 或 ffm 即可只测一套。功能验证不启用 bench 时不会输出性能测量行。

### 基准配置和计时边界

| 配置 | 本机设置 |
| --- | --- |
| 环境 | Windows x64、Intel Core i5-10210U、OpenJDK 25.0.1、MinGW-w64 GCC 8.1、JNA 5.16.0 |
| C 编译参数 | -O2 -std=c11 -pthread，动态库 |
| 生产者 | 1 × 32,000 条，或 4 × 8,000 条 |
| 消费者 | 固定线程池，两个常驻消费者 |
| 队列 | ArrayBlockingQueue，容量 256，使用 WAIT，必须无丢弃 |
| 业务逻辑 | 验证长度、编号、序号、59 个填充字节、原子查重 |
| 重复方式 | 每个绑定单独 JVM，先测单线程再测四线程，每组先预热 2 轮，记录 5 轮 |
| 计时 | System.nanoTime，处理完成数除以总秒数 |

计时起点在 [Pipeline.run](stream/Pipeline.java) 初始化队列与线程池对象之后、提交消费者任务之前。计时包含实际线程启动、注册、回调、复制、排队、校验、注销、排空和线程退出。JVM 启动、编译、验证器查重表分配和打印结果在计时区间外。本实验是端到端批次测量，没有使用 JMH 测量单次回调。只测一个进程内的几轮数据，不能替代长时间稳定性或原生内存泄漏测试。

## 4. 如何把实验改成业务容量测试

建议每次只改一项，保持其他条件一致。改动位置是 [Demo.benchmark](stream/Demo.java)。

| 想验证的问题 | 操作 | 观察指标 |
| --- | --- | --- |
| 生产线程太多是否反而变慢 | 把线程数组改成 1、2、4、8，保持总条数能整除 | 吞吐量、CPU、上下文切换 |
| 消费线程够不够 | 将 run 的第三个参数从 2 改为 1、4、8 | 吞吐量、排队时间、数据库连接占用 |
| 队列多大合适 | 将容量 256 改为 16、256、4096 | 队列高水位、等待比例、尾延迟 |
| 每帧都进入 JVM 是否划算 | 增加一个 C 端批量回调接口，明确帧数和总字节数 | 每秒有效帧数、单帧延迟、内存分配速率 |
| 回调能否允许丢弃 | 在单独实验中改为 DROP，并同步修改零丢弃断言 | 同时报告收到、处理、丢弃的数量，不能只报回调次数 |

如果加入文件写入、数据库或网络请求，业务耗时可能主导整个流程。先确认能否批处理、是否要求同一设备有序、积压时能否丢数据，再根据绑定成本选型。对于固定在 JDK 17 的高频库，若可以维护 C 适配层，可优先验证 JNI。已有低频设备回调接口时，JNA 的开发成本往往更低。对 JDK 22+ 项目，可先用 FFM 验证现有 C 接口能否直接映射，并在目标机器复测。

进一步阅读 [JNI 线程附加](https://docs.oracle.com/en/java/javase/25/docs/specs/jni/invocation.html)、[FFM 回调入口](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/foreign/Linker.html) 和 [线程池工作队列](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/ThreadPoolExecutor.html)。
