[toc]

# 08-Java 内存泄漏定位实战

> 适用环境为 HotSpot JDK 17/21。下文用订单查询服务举例，命令中的 12345 需替换为实际 Java 进程 PID。

**定位堆内存泄漏，要回答三个问题：哪些对象越来越多？谁还持有它们？业务上它们应该在什么时候释放？** 前两个问题可以用 JVM 工具回答，最后一个问题决定了修复方案。

## 1. 先判断内存增长发生在哪里

内存泄漏（Memory Leak）指已经失去用途的内存长期得不到释放。在 Java 堆中，常见原因是无用对象仍能通过强引用从 GC Roots 到达。GC 能判断可达性，却不知道一笔订单的处理是否已经结束。

内存溢出（OutOfMemoryError，简称 OOM）表示某次资源分配无法满足。一次加载几千万行数据也可能触发 OOM，即使请求结束后所有对象都能释放。

| 观察到的现象 | 优先检查 | 下一步 |
| --- | --- | --- |
| 预热结束、流量稳定后，GC 后的堆占用低点仍不断升高 | 长期存活的对象 | 对比直方图，再查 MAT 引用链 |
| 分配很快、Young GC 频繁，回收后低点稳定 | 临时对象分配压力 | 用 JFR 查看分配热点 |
| 流量高峰时堆增长，队列排空后回落 | 任务积压、消费能力 | 对照队列长度、吞吐量和请求耗时 |
| 堆占用稳定，进程常驻内存 RSS 持续增长 | 已提交的堆、直接内存、线程栈、元空间、本地库 | 见第 6 节 |
| 突然出现 OOM | 异常消息、单次大分配、容器限制 | 对照 [OOM 分类及解决方案](./06-OOM分类及解决方案.md) |

### 如何读 GC 曲线

假设服务已预热，重复相同批次的请求，每轮结束时队列均已排空。在可比的老年代回收周期后记录堆使用量，示意如下。

| 场景 | 第 1 轮 | 第 2 轮 | 第 3 轮 | 第 4 轮 |
| --- | ---: | ---: | ---: | ---: |
| 正常波动 | 220 MB | 235 MB | 227 MB | 232 MB |
| 有界缓存逐渐填满 | 220 MB | 310 MB | 350 MB | 351 MB |
| 疑似泄漏 | 220 MB | 310 MB | 400 MB | 490 MB |

重点看**回收后的低点**。仅凭一次老年代使用率高、Full GC 次数增加或 RSS 没有下降，无法确认泄漏。G1 可以通过并发标记和混合回收清理老年代，排查时无需等待 Full GC。

## 2. 现场采集：先观察，再抓快照

### 2.1 找进程、看 GC

在目标 JVM 所在环境中，使用与目标进程相同的系统用户执行。容器内外的 PID 可能不同。

```bash
jcmd -l
jcmd 12345 VM.flags
jcmd 12345 GC.heap_info
jstat -gcutil 12345 1000 10
```

最后一条每秒采样一次，共 10 次，适合快速查看现场。判断长期趋势还需要结合监控和 [GC 日志](./05-分析GC日志.md)。

| jstat 指标 | 含义 |
| --- | --- |
| S0、S1、E | 两个 Survivor 区、Eden 区的使用率 |
| O、M | 老年代、元空间相对于当前容量的使用率 |
| YGC、YGCT | Young GC 累计次数、累计耗时（秒） |
| FGC、FGCT | Full GC 累计次数、累计耗时（秒） |
| GCT | GC 累计耗时（秒） |

不同收集器的输出有差异。容量会随 JVM 调整，比较百分比时也要看实际字节数。记录采样时刻、请求量、活跃用户数、队列长度和缓存条目数，方便解释增长来源。

### 2.2 对比对象直方图

> **生产环境提醒**：直方图和堆转储都可能引起明显停顿。优先选择低峰期或摘流后的副本，避免循环执行。转储前检查目标机器的可用空间和目录权限，按堆大小预留空间。快照可能包含密码、令牌和业务数据，应限制访问并及时清理。

```bash
jcmd 12345 GC.class_histogram > before.txt
# 等待一轮有代表性的业务操作完成，再采集第二次
jcmd 12345 GC.class_histogram > after.txt
```

比较同一类的实例数（#instances）和实例自身的总字节数（#bytes）。例如：

| 类名 | 操作前 | 操作后 | 判断 |
| --- | ---: | ---: | --- |
| com.example.Order | 10 万 | 30 万 | 订单对象增长了 20 万 |
| java.util.concurrent.ConcurrentHashMap$Node | 12 万 | 32 万 | 可能有 Map 在保存订单 |
| [B | 45 万 | 70 万 | byte[] 增长，需继续追查持有者 |

即使两个类的增量一致，也不能证明它们属于同一个集合。直方图按类汇总，无法直接展示对象之间的引用关系。

### 2.3 导出堆快照

以下命令按操作系统任选一条。目标目录需要事先存在，文件名应使用新名称。

```bash
# Linux
jcmd 12345 GC.heap_dump /data/dump/order-01.hprof
```

```powershell
# Windows
jcmd 12345 GC.heap_dump D:\dump\order-01.hprof
```

默认会请求一次 Full GC。加上 `-all` 会包含不可达对象，分析存活对象时要注意这个区别。也可以提前在应用启动时配置自动转储：

```bash
java -XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/data/dump/ -jar order-service.jar
```

操作系统或容器直接杀死进程时，JVM 可能没有机会生成快照。

## 3. 用 Eclipse MAT 找到持有对象的业务字段

使用 [Eclipse MAT](https://eclipse.dev/mat/) 打开 `.hprof` 文件，依次完成以下检查。

| 功能 | 操作 | 要回答的问题 |
| --- | --- | --- |
| Leak Suspects Report | 查看占比大的嫌疑对象 | 从哪里开始查？ |
| Histogram | 搜索 Order，查看实例数量 | 增长的是哪一类对象？ |
| Dominator Tree | 按 Retained Heap 降序展开 | 哪个对象使大量数据一直存活？ |
| Path to GC Roots | 右键某个实例，优先排除弱、软、虚引用等路径 | 哪条强引用链阻止了回收？ |

**Shallow Heap** 是对象自身的大小。**Retained Heap** 是该对象变得不可达后，会随之一起变得不可达的对象所占的总空间，包含自身。若另一个对象仍能独立访问某笔订单，这笔订单就不会计入该集合独占的保留内存。详见 [浅堆、深堆与内存泄露](./补充：浅堆深堆与内存泄露.md)。

支配树体现对象的存活依赖，树上的父子关系未必是直接字段引用。要找具体字段，继续查看 GC Roots 路径。以下将示例路径按从根到对象的方向简化展示：

```text
GC Root
└── OrderCache.class
    └── static CACHE
        └── ConcurrentHashMap
            └── table → Node[] → Node
                                 └── val → Order
```

回到代码搜索 `OrderCache.CACHE`，检查写入、删除、过期和容量限制。抽查多个早已处理完的订单，看它们是否都被同一个字段持有。堆快照能说明当前谁持有对象，若还需要追查分配位置，可以配合 JFR 分配采样。

## 4. 案例：订单缓存只进不出

假设每次查询新订单都会写入以下缓存：

```java
private static final Map<Long, Order> CACHE = new ConcurrentHashMap<>();

public Order getOrder(long id) {
    return CACHE.computeIfAbsent(id, key -> orderMapper.selectById(key));
}
```

一笔订单只访问一次，也会一直保留在 Map 中。线程安全只能保证并发访问的正确性，无法约束缓存容量。即使去掉 static，只要所属对象是长期存活的 Spring 单例，问题仍可能存在。

如果业务不需要复用订单，直接移除缓存。如果需要复用，可以引入 Caffeine 并设置容量与过期策略：

```java
private final Cache<Long, Order> cache = Caffeine.newBuilder()
        .maximumSize(10_000)
        .expireAfterWrite(Duration.ofMinutes(30))
        .build();

public Order getOrder(long id) {
    return cache.get(id, key -> orderMapper.selectById(key));
}
```

这里使用 Caffeine 的 Cache、Caffeine 和 java.time.Duration。1 万条、30 分钟仅用于演示。条目数不能保证字节数上限，订单大小差异明显时可以按权重淘汰。订单更新后还要根据一致性要求主动失效或刷新。

## 5. 本地实验：亲手验证引用释放

将下面的代码保存为 `LeakDemo.java`。实验只保留 32 个 1 MiB 数组，按回车分阶段采样，无需等到 OOM。

```java
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;

public class LeakDemo {
    private static final List<byte[]> CACHE = new ArrayList<>();

    public static void main(String[] args) {
        Scanner input = new Scanner(System.in);
        System.out.println("PID=" + ProcessHandle.current().pid());
        System.out.println("A: empty. Press Enter to fill.");
        input.nextLine();

        for (int i = 0; i < 32; i++) {
            CACHE.add(new byte[1024 * 1024]);
        }
        System.out.println("B: 32 MiB retained. Press Enter to clear.");
        input.nextLine();

        CACHE.clear();
        System.out.println("C: cleared. Press Enter to exit.");
        input.nextLine();
    }
}
```

终端一执行：

```bash
javac LeakDemo.java
java -Xms128m -Xmx128m LeakDemo
```

终端二用程序打印的 PID 替换 12345。每个阶段只执行对应的命令，采集完成后回到终端一按一次回车。

```bash
# A：记录基线
jcmd 12345 GC.class_histogram > a.txt

# B：填充后采集，可把快照导入 MAT
jcmd 12345 GC.class_histogram > b.txt
jcmd 12345 GC.heap_dump leak-demo-b.hprof

# C：清空集合后采集
jcmd 12345 GC.class_histogram > c.txt
```

比较三个文件中 `[B` 一行的字节数。B 应比 A 多约 32 MiB，C 应接近 A。JVM 本身也使用 byte[]，因此 C 不会降到零。在 MAT 里找一个 1 MiB 的数组，沿引用路径应能看到 `ArrayList.elementData` 和 `LeakDemo.CACHE`。

调用 clear() 后，列表仍然存在，但内部数组中原来指向各个 byte[] 的引用已被置空。只要没有其他强引用，这些 byte[] 就可以被回收。进程 RSS 不一定同步下降。

## 6. 堆稳定但 RSS 上涨，怎么查？

`-Xmx` 只限制 Java 堆。先对照堆的 used、committed 与 RSS，再检查其他区域。若已启用 HotSpot Native Memory Tracking（NMT），可以比较同一进程两个时刻的差异。

```bash
# 需要在启动 JVM 时开启
java -XX:NativeMemoryTracking=summary -jar order-service.jar

# 预热后建立基线
jcmd 12345 VM.native_memory baseline

# 运行一段时间后比较
jcmd 12345 VM.native_memory summary.diff
```

关注 committed 增量。reserved 表示保留的虚拟地址空间，committed 也不等于操作系统统计的 RSS。

| 增长项 | 下一步 |
| --- | --- |
| Thread | 用 `jcmd 12345 Thread.print` 检查同名前缀的线程是否持续增加 |
| Class / Metaspace | 用 `jcmd 12345 VM.classloader_stats` 查看类加载器数量，检查动态代理、重复部署 |
| 直接缓冲区 | 用 JMX 的 BufferPoolMXBean 查看 direct 池的 Count 和 MemoryUsed，结合 Netty 分配器指标 |
| RSS 增长而 NMT 变化很小 | 检查本地库、内存映射、分配器保留内存，Linux 可对照 /proc/12345/smaps_rollup |

NMT 主要跟踪 HotSpot 内部内存，不能覆盖所有第三方本地代码的分配。未提前开启时，先保留当前进程的监控、线程和操作系统数据，避免重启丢失现场。

## 7. 常见原因与修复验证

| 引用来源 | 检查点 | 常见修复 |
| --- | --- | --- |
| 静态字段、Spring 单例 | 集合是否只有 put 或 add | 限制容量、按生命周期删除 |
| 线程池工作线程 | ThreadLocalMap 的 Entry 是否长期持有业务对象 | 在 finally 中 remove |
| 监听器、回调 | 注册者是否比被监听对象存活更久 | 在生命周期结束时注销 |
| 线程池任务队列 | 任务提交速度是否长期超过消费速度 | 有界队列、背压、合理的拒绝策略 |
| 旧类加载器 | 线程上下文类加载器或注册表是否仍引用旧应用 | 停止相关线程、取消注册 |
| Netty ByteBuf | 引用计数与所有权转移是否匹配 | 按所有权规则释放，避免重复释放 |

ThreadLocal 的键是弱引用，值仍由 Entry 强引用。在线程池中，工作线程可能远比请求活得久。若当前方法负责建立和清理请求上下文，可采用以下写法：

```java
try {
    USER.set(user);
    processRequest();
} finally {
    USER.remove();
}
```

### 如何确认修复有效

1. 用相同 JVM 参数、并发量和数据规模复测。订单缓存案例要持续引入新订单 ID，避免只命中少数旧键。
2. 运行到超过缓存容量或过期周期，观察缓存条目数、队列长度和 GC 后堆占用是否趋于稳定。
3. 对比修复前后的对象直方图，抽查过期订单是否仍由原字段持有。
4. 检查延迟、错误率、缓存命中率和数据库负载，确认修复没有造成新的性能问题。

## 8. 面试速记

先区分 Java 堆增长和进程 RSS 增长。若同等负载下 GC 后的存活量持续上涨，先对比对象直方图，再抓取堆快照。用 MAT 支配树找到保留内存大的对象，沿 GC Roots 路径定位业务字段，结合对象应有的生命周期确认泄漏。修复后用相同负载复测。若堆稳定，则结合 NMT、线程数和直接缓冲区指标继续排查。

## 参考资料

- [Oracle JDK 21 内存泄漏排查指南](https://docs.oracle.com/en/java/javase/21/troubleshoot/troubleshooting-memory-leaks.html)
- [Oracle JDK 21 jcmd 命令参考](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jcmd.html)
- [本地笔记：JVM 监控及诊断工具命令行篇](./02-JVM监控及诊断工具-命令行篇.md)
- [本地笔记：JVM 监控及诊断工具 GUI 篇](./03-JVM监控及诊断工具-GUI篇.md)
