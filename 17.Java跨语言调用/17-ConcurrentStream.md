[目录](README.md) · 前置 [单线程异步回调](15-AsyncCallback.md) / [三种绑定](16-AsyncBindings.md) · 下一篇 [性能实测与选型](18-StreamBench.md)

# 17 多条 C 线程高频回调 Java，线程池如何接住数据

想象四路传感器同时上报数据。每一路由一条 C 线程读取设备，拿到数据后马上回调 Java。Java 还要解析、校验、入库。如果直接在回调里等待数据库，C 线程就无法继续收下一条数据。如果只把指针存起来以后读，C 可能已经用下一条数据覆盖了这块内存。

本章用四条 pthread 模拟设备，每条连续发送 1000 帧，不调用 sleep。Java 回调先复制，再放入有容量限制的阻塞队列。两条 Java 线程负责校验数据。示例不依赖真实设备和数据库。

## 1. 运行项目

在本专题 README 所在目录打开终端。下面的命令会编译并测试三种实现。Windows 需要支持 POSIX 线程的 MinGW-w64 GCC，Linux 用 GCC，macOS 用 Clang。全部运行需 JDK 22+，单独运行 JNI 或 JNA 可使用 JDK 17。JNA 复用第 07 篇的 JAR，缺少时脚本调用 Maven 下载。

**Windows PowerShell**　替换为本机 JDK 路径，检查 gcc -v 包含 Thread model: posix。

```powershell
$jdk = 'D:/Java/SDK/jdk25'
& "$jdk/bin/javac" -version
gcc -v
./stream/run.ps1 -Jdk $jdk
```

只运行其中一种，在命令末尾加 `-Mode jni`、`-Mode jna` 或 `-Mode ffm`。完整脚本见 [run.ps1](stream/run.ps1)。

**Linux 或 macOS**　将 JAVA_HOME 指向 JDK 根目录。

```bash
"$JAVA_HOME/bin/java" -version
bash stream/run.sh
```

也可运行 `bash stream/run.sh ffm` 等单独命令。详见 [run.sh](stream/run.sh)。

### 怎么读结果

下面是输出格式。尖括号中的数量取决于线程调度，每次都可能变化。

```text
JNI concurrent callbacks = 4
JNI verified = 4000
WAIT received=<停止前收到的条数> processed=<同样条数> dropped=0
DROP received=4000 processed=<处理数> dropped=<丢弃数>
JNI PASS: consumer failure propagated after shutdown
```

JNA 和 FFM 也会打印对应结果。最后一行代表程序主动制造并成功捕获了消费者异常。脚本中 JNI 功能测试打开了 -Xcheck:jni，性能测试关闭该诊断选项。

## 2. 一张图看清线程分工

```text
Java 控制线程   初始化 → 启动消费者 → 注册 C 回调 → 可请求停止 → 等待所有生产者 → 排空 → 返回
                                       │
C 线程 0 ──→ Java 回调（复制）──┐
C 线程 1 ──→ Java 回调（复制）──┤     ArrayBlockingQueue<byte[]>
C 线程 2 ──→ Java 回调（复制）──┼──→  [帧][帧][帧] ... ──┬──→ Java 消费者 A
C 线程 3 ──→ Java 回调（复制）──┘                        └──→ Java 消费者 B
```

这里有两层并发。不同 C 线程可以同时进入同一个 Java 回调方法。回调中的 Java 代码仍占用对应 C 线程，直到方法返回。真正与设备读取解耦的是后面那两条 Java 消费线程。

本例中主程序调用 Pipeline.run 等待整批工作完成。若集成到界面或服务中，可以让单独的管理线程运行它。不要让消费者回过头等待 run 返回，否则会形成循环等待。

| 文件 | 先看哪里 |
| --- | --- |
| [stream.h](stream/stream.h) 和 [stream.c](stream/stream.c) | Group、Lane、launch、produce、streams_join |
| [Pipeline.java](stream/Pipeline.java) | run 建立线程池，accept 入队，consume 取数据，drain 排空 |
| [Demo.java](stream/Demo.java) | 并发屏障、数据校验、队列满、主动停机、业务异常 |
| [JniStream.java](stream/JniStream.java) 与 [bridge.c](stream/bridge.c) | 每条线程附加一次，逐条复制并删除 JNI 局部引用 |
| [JnaStream.java](stream/JnaStream.java) | Callback 强引用、Pointer.getByteArray |
| [FfmStream.java](stream/FfmStream.java) | 共享 Arena、upcallStub、MemorySegment.toArray |

## 3. C 创建多条生产线程

### 3.1 为什么每条线程要有独立参数

[stream.h](stream/stream.h) 里 Group 代表一次注册。它拥有最多 16 个 Lane，每个 Lane 保存自己的编号、线程标识和所属 Group。生产线程只读已经初始化的配置，控制线程负责统计启动和回收进度。

```c
for (int i = 0; i < producers; i++) {
    Lane *lane = &g->lanes[i];
    lane->group = g;
    lane->id = i;
    if (pthread_create(&lane->thread, NULL, entry, lane) != 0) {
        fail_group(g);
        break;
    }
    g->started++;
}
```

不要把循环变量的地址 &i 传给所有线程。这样多个线程可能读到同一个不断变化的值，循环结束后该变量还可能失效。本例 Lane 位于堆上的 Group 内，直到所有线程 join 成功才释放。

如果目标是启动四条线程，第三条创建失败，前两条也可能已经开始回调。launch 会设置失败和停止标志，仍返回需要回收的 Group。控制线程按 started 只等待真正启动的线程。直接 free 整个 Group 会造成仍在执行的线程访问无效内存。

### 3.2 每条消息到底是什么

每条生产线程的 produce 函数在自己的栈上声明 `uint8_t bytes[64]`，循环中反复填充同一个数组。回调接收 `const uint8_t *data, int32_t size`，约定地址只在本次回调有效。

| 字节位置 | 存放内容 | 如何校验 |
| --- | --- | --- |
| 0 | 生产者编号 id，从 0 开始 | 必须小于生产者数量 |
| 1～4 | 该生产者的序号 seq，从 0 开始，小端序 | 按低字节在前拼回 int |
| 5～63 | 每个字节等于 (seq XOR id) 的低 8 位 | 逐字节检查是否被覆盖 |

例如生产者 2 的第 6 条消息，序号为 5，头五个字节是 `02 05 00 00 00`，后面都应为 `07`。Java 的 byte 是有符号数，解析无符号字节时用 `data[i] & 255` 避免符号扩展。

C 用 atomic_int 保存 stop 和 failed。任意线程发现回调失败就设置这两个标记，其他线程在下一轮检查时退出。正常停止只设置 stop。标记不会打断已经进入 JVM 的调用。

## 4. 回调里的第一件事是复制

假设只把 C 的地址传给 Java 队列。消费者尚未运行，C 已用相同地址写入第 2 帧。等消费者处理第 1 帧时，读到的可能是第 2 帧，甚至是正在修改的一半内容。线程退出后这个栈地址还会失效。队列只能安全传递它收到的对象，不能延长 C 地址的有效时间。

三种适配器都在回调返回前创建独立的 Java byte[]。成功入队后由消费者接管，生产者不再修改数组。

### JNI

```c
jbyteArray copy = (*env)->NewByteArray(env, n);
(*env)->SetByteArrayRegion(env, copy, 0, n, (const jbyte *)src);
rc = (*env)->CallIntMethod(env, receiver, accept, copy);
(*env)->DeleteLocalRef(env, copy);
```

上面省略错误检查，完整代码见 [send_copy](stream/bridge.c)。方法签名 `([B)I` 表示传入 byte[]、返回 int。DeleteLocalRef 删除当前线程的局部引用，队列或消费者仍然可以持有那个 Java 数组。高频循环如果一直不删除局部引用，附加线程在退出前可能积累大量引用。

### JNA

```java
if (size != WIDTH || data == null) throw new IllegalArgumentException("payload");
return accept(data.getByteArray(0, size));
```

getByteArray 创建 Java 数组。Pointer 和 Pointer.share 都表示原生地址，不能当作快照保存。回调接口对象由 JnaStream 字段持有。

### FFM

```java
if (size != WIDTH || data.address() == 0) throw new IllegalArgumentException("payload");
return accept(data.reinterpret(size).toArray(JAVA_BYTE));
```

回调的 ADDRESS 没有携带缓冲区大小。根据本例的固定 64 字节契约，先校验长度，再用 reinterpret 给地址建立可访问范围。这个操作不能证明任意外部地址确实有效。真正产生副本的是 toArray。共享 Arena 管理回调入口，不会接管 C 栈数组的所有权。

**如果传的是结构体**，要留意其中的指针字段。只复制结构体本身还会保留原地址，指针指向的字符串、图像或数组也要在回调返回前复制。若 SDK 明确提供 retain/release 或所有权转移协议，才可以据此设计延迟释放的零拷贝方案。

## 5. Java 线程池与有界阻塞队列

打开 [Pipeline.java](stream/Pipeline.java)。初始化的关键代码如下。

```java
queue = new ArrayBlockingQueue<>(capacity);
ExecutorService pool = Executors.newFixedThreadPool(consumers);
for (int i = 0; i < consumers; i++) pool.execute(this::consume);
```

线程池只提交固定数量的常驻消费循环。每条消息进 ArrayBlockingQueue，避免每条消息都向固定线程池内部的无界任务队列提交一个 Runnable。这样队列容量和过载行为都由业务代码控制。

- **生产者** 调用 offer。队列未满立即入队，已满则按策略处理。
- **消费者** 调用 take。队列暂时没有数据时阻塞等待，不需要 while 加 sleep 轮询。
- **发布可见性**　放入 BlockingQueue 之前对数组的写入，对另一个线程取出该元素后的操作可见。入队后仍修改同一个数组会引入新的竞态。
- **处理顺序**　队列按入队顺序取出，但多个消费者的完成顺序可能不同。若要求同一设备严格有序，可按设备编号分配到固定分区，每个分区只安排一名消费者。跨设备的全局顺序需要额外的序号和重排规则。

### 如何换成自己的业务

在 Demo.run 内把正常流程的处理器替换成自己的逻辑，保留验证实验作为独立回归测试。例如下面按设备计数，需要导入 java.util.concurrent.atomic.AtomicIntegerArray。

```java
AtomicIntegerArray byDevice = new AtomicIntegerArray(4);
Pipeline.Result result = create.get().run(
        4, 1000, 2, 128, Pipeline.Policy.WAIT,
        data -> byDevice.incrementAndGet(data[0] & 255),
        s -> {});
System.out.println(result.processed()); // 4000
System.out.println(byDevice);           // [1000, 1000, 1000, 1000]
```

前四个参数依次是 C 生产线程数、每条线程发送数量、Java 消费线程数和队列容量。最后的 control 在注册完成后、等待 C 线程前由控制线程执行，可用于请求停止。run 返回后该次 Pipeline 不再复用。

## 6. 队列满了怎么办

| 策略 | 示例实现 | 主要代价 | 可考虑的业务 |
| --- | --- | --- | --- |
| WAIT 等待空位 | offer 失败后每次最多等 20 ms，超时就检查失败状态并重试 | C 线程会停留在回调中，可能拖慢设备读取 | 上游允许减速，正常运行时不希望丢帧 |
| DROP 丢弃新帧 | offer 失败立即增加 dropped，向 C 返回成功并继续 | 明确丢失数据，且复制成本已经发生 | 允许缺样的监控或统计 |

WAIT 的 20 ms 是一次等待间隔。消费者一直不前进时，等待总时长没有上限。若 SDK 要求回调极快返回，不能直接照搬 WAIT。设备无法减速时，压力还可能转移到驱动缓冲区。部分实时应用需要保留最新值，可另行设计按设备合并的策略，本例 DROP 保留已入队的旧帧。

### 队列容量如何估算

假设峰值输入 50,000 条/秒，两名消费者合计处理 40,000 条/秒，峰值持续 0.2 秒。若队列起初为空，估计积压量是 (50,000 − 40,000) × 0.2 = 2,000 条。每条 64 字节时，仅载荷就占 128,000 字节。还要考虑数组对象头、队列引用、正在复制和处理的消息、业务对象及 GC 开销。

若输入长期大于消费能力，扩大队列只能推迟满载时间。应测量下游瓶颈，再决定是否增加消费者、批量写入、限速或明确丢弃。容量 256 只限制排队的条数，不能限制累计分配量。

## 7. 线程安全与验证方法

| 共享状态 | 本例选择 | 原因 |
| --- | --- | --- |
| C 消息缓冲区 | 每条工作线程独立栈数组 | 避免生产者互相覆盖 |
| C 停止和失败标记 | C11 atomic_int | 跨线程读写可见 |
| 待处理消息 | ArrayBlockingQueue | 有界、多生产者、多消费者 |
| 收到、接收、丢弃、完成计数 | LongAdder | 降低热点计数竞争，全部结束后再汇总 |
| 首个异常 | AtomicReference.compareAndSet | 多线程同时失败时只交付首个原因 |
| 查重表 | AtomicIntegerArray | 对每个编号和序号组合原子地从 0 改为 1 |

验证器使用 `index = id * count + seq`。如果两条消费线程收到相同编号和序号，只有一次 compareAndSet 能成功。正常测试还要求总数为 4000、没有丢弃，加上序号范围校验，就能发现重复和缺失。查重表占用与总消息数成正比，只用于有界实验，不适合无限数据流。

### 怎样确认回调确实并发

Demo 首先让 4 条 C 线程各发 1 条消息，在 Java 的 accept 中等待同一个 CyclicBarrier(4)。4 个回调同时到达后才能继续。若只有一条线程依次调用，第一条就会超时。这个探针不参与性能测试。它验证回调的生命周期有重叠，不要求机器恰好有 4 个物理核心。

队列满测试另用一个 CountDownLatch 暂停消费者，把容量降到 2。WAIT 路线等到第一次入队遇到满队列就请求停止，随后放行消费者。DROP 路线至少丢弃一条才放行。测试不依赖固定休眠时间，也不要求固定丢弃数量。

## 8. 优雅停机和失败处理

最危险的顺序是先关消费线程池，再等 C 线程退出。因为队列可能已满，C 线程正等 Java 消费者腾位置，而消费者已经停止。示例的正常顺序如下。

1. 主动停止时设置 C 的 stop 标志。自然结束时可直接等待全部生产者。
2. 保持消费线程运行。已进入 WAIT 的回调继续等空位，已复制的消息可以完成入队。
3. streams_join 逐一 pthread_join。所有生产者退出后释放 Group，再解除 JNI 全局引用、JNA 保活关系或 FFM 共享 Arena。
4. 向 FIFO 队列尾部放入与消费者数量相等的 END。每个消费者取到一个 END 后退出。END 用同一个私有对象的引用身份判断。
5. shutdown 禁止再提交线程池任务，awaitTermination 等所有消费者结束。控制线程如果在排空期间被中断，完成清理后恢复中断标记。
6. 成功路径最后检查 `received == accepted + dropped`、`accepted == processed` 和队列为空。

此时原生回调资源可以早于 Java 队列排空释放，因为队列只保存独立的 Java 数组。若队列仍引用原生缓冲区，释放顺序必须重新设计。

### 业务处理抛异常时

消费者保存首个异常。随后继续取出并跳过积压消息，让等待空位的回调能够返回。生产者观察到失败后向 C 返回 -1，C 停止整组生产者。控制线程完成清理后重新抛出原异常。Demo 通过对象身份检查验证这条路径。**失败路径会放弃尚未处理的消息**，没有持久化、重试或恰好一次交付保证。

若 pthread_join 本身失败，示例抛出错误并保留原生资源和回调引用，避免在仍有线程运行时释放地址。这个异常分支没有自动恢复机制。演示程序也没有强制终止卡死的业务处理器，生产环境应为外部 I/O 设置期限、监控积压及停机耗时，并按照业务要求设计失败补偿。

下一篇 [JNI、JNA、FFM 实现差异和性能实测](18-StreamBench.md)。扩展阅读 [BlockingQueue 的内存一致性约定](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/BlockingQueue.html) 和 [ThreadPoolExecutor 的排队策略](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/ThreadPoolExecutor.html)。
