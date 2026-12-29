[目录](README.md) · 入门示例 [JNI](04-JNI.md) / [JNA](07-JNA.md) / [FFM](11-FFM.md)

# 12 JNI、JNA、FFM 调用 C 的性能实测与选型

**先按项目条件缩小范围。** 新项目能用 JDK 22 或更高版本，目标库提供普通 C 函数，可以先试 FFM。项目固定在 JDK 17，已有设备厂商 DLL，且调用频率不高，可以先试 JNA。已有成熟 JNI 代码或需要在 C 端深入操作 Java 对象，保留 JNI 通常更省事。只有当实际性能影响业务时，再针对热点比较不同实现。

## 1. 同一个 C 函数，三种接法

以 `int64_t add(int32_t a, int32_t b)` 为例。

| 比较项 | JNI | JNA | FFM |
| --- | --- | --- | --- |
| Java 怎么声明 | native 方法 | 继承 Library 的接口 | FunctionDescriptor 描述签名 |
| 调用链 | Java → JNI 包装函数 → C | Java → JNA 代理与原生分派 → C | Java → MethodHandle → C |
| 接入已有普通 C 库 | 通常需要额外写 C/C++ 适配层 | 通常直接映射导出函数 | 通常直接查符号并绑定 |
| 依赖 | JDK 中的 JNI 接口、平台适配库 | JNA JAR 及其原生支持库 | JDK 22+ 正式 API |
| 内存与指针 | 通过 JNI 函数获取、释放数组和引用 | Pointer、Memory、Structure 等 | Arena、MemorySegment、MemoryLayout 等 |
| C 回调 Java | 用 JNIEnv 和方法 ID，管理引用与线程 | Callback 接口，需保留有效引用 | upcallStub，需保持句柄相关资源和 Arena 有效 |
| 优点 | 可控制本地逻辑和 JVM 对象交互，适合已有本地工程 | 代码量少，现成 C 接口接入快 | 无第三方 Java 依赖，内存生命周期和签名可显式表达 |
| 代价 | 适配层需要按平台构建，引用与异常管理复杂 | 接口代理及部分参数转换有额外成本，第三方依赖需维护 | 有 JDK 版本门槛，需理解 ABI、精确类型和内存所有权 |
| 典型场景 | 现有 C++ 引擎、需要 Java 对象交互的本地模块 | 设备 SDK、低频系统调用、旧版 JDK 项目 | 新版 JDK 的数值库、批量原生计算、长期复用堆外缓冲区 |

三者都在 Java 进程里执行本地代码，目标库仍然必须匹配操作系统和 CPU 架构。只有 C++ 类接口时，通常需要额外提供 C 风格导出函数或编写 JNI 适配层。若库经常发生原生崩溃，应先评估进程隔离。

## 2. 本机 JMH 实测

测试关注**预热后每次操作的平均耗时**，单位 ns/op，数值越小越快。一次数组操作包含整个 1024 个元素的求和。表中 ± 为 JMH 报告的 99.9% 置信区间半宽，保留一位小数。可下载 [原始汇总 CSV](ffm/bench/windows-x64-jdk25.csv) 查看完整精度。

| 任务 | JNI | JNA 接口映射 | FFM 普通 downcall |
| --- | ---: | ---: | ---: |
| 两个 int 相加并返回 long | 16.8 ± 3.1 | 702.8 ± 230.4 | 22.4 ± 8.1 |
| 每次从 Java int[1024] 开始求和 | 857.8 ± 113.9 | 2601.2 ± 352.8 | 1065.9 ± 422.6 |

**额外实验**　FFM 在计时前把同一份数据复制到堆外，后续直接复用地址，得到 **478.6 ± 115.0 ns/op**。这条路径少做了每次分配、复制和释放的工作，要求输入可以复用，或本来就在原生内存中。它与表中第二行起点不同。JNI 和 JNA 也能通过直接缓冲区或指针设计复用方案，本次未测这些变体。

### 怎么解读

1. **短函数容易暴露调用开销。** 加法只做极少计算。本次 JNA 接口映射耗时较高。若一次调用本身要等待设备几毫秒，这个量级的差别就可能不影响用户体验。
2. **没有证据给 JNI 与 FFM 排出固定名次。** 两组任务中 JNI 的样本均值更低，但各自与 FFM 的误差区间重叠。若业务确实在意几纳秒，应延长测量、增加独立 JVM 数量并在目标机器复测。
3. **优先看数据怎么移动。** 每次把 4096 字节的数组交给 C，其中可能包含内存分配、复制和释放。把 1024 次逐项调用改成一次批量调用，或复用确实不变的缓冲区，往往比更换接口更值得先试。
4. **普通整数加法直接用 Java。** 这里选择加法是为了观察调用成本。没有测纯 Java 基线，也没有测启动、并发、回调、字符串转换、吞吐量或尾延迟，不能从表格推断大型应用的整体性能。

## 3. 如何保证计算内容一致

[NativeBench.java](ffm/bench/NativeBench.java) 把三个入口都连到同一动态库。[calc.c](jna/calc.c) 只编译一份，JNI 的 [bridge.c](ffm/bench/bridge.c) 只负责转发和数组访问。JNA 通过 Native.load 加载相同路径，FFM 通过 loaderLookup 查找由 System.load 加载的符号。

- 标量输入为 20 和 22。数组中第 i 项为 i − 100，i 从 0 到 1023。Java 在每次试验开始前自行算出期望值，并校验七个方法。任何一个结果不符都终止测试。
- JNI 用 GetIntArrayElements 获取元素，JVM 可以选择复制或直接提供地址。只读求和完成后用 JNI_ABORT 释放，无需把副本写回 Java。
- JNA 使用 Library 接口映射，传 int[] 和长度。本次没有测试 JNA Direct Mapping。
- FFM 的 ffmSum 每次创建局部 Arena 并复制，ffmCached 使用预存的 MemorySegment。两者都复用已绑定的句柄。
- 每个测试返回 long，交给 JMH 消费。计时区间内没有打印、编译或加载动态库。

**环境**　Windows x64、Intel Core i5-10210U、OpenJDK 25.0.1、MinGW-w64 GCC 8.1.0，C 使用 -O3，JNA 5.16.0，JMH 1.37。每个方法使用 1 个工作线程、2 个独立 JVM。每个 JVM 先预热 3 轮，再测量 5 轮，每轮 500 毫秒，共 10 个正式测量样本。一次样本中会执行很多次操作。

## 4. 在自己电脑上复测

只想运行 FFM 入门示例时，无需安装 Maven 或 JMH。做本节性能实验才需要 [Maven 依赖](ffm/bench/pom.xml)、完整 JDK 22+ 和本机 C 编译器。从专题根目录打开终端。

### Windows PowerShell

```powershell
Set-Location ffm/bench
mvn -q org.apache.maven.plugins:maven-dependency-plugin:3.3.0:copy-dependencies
if ($LASTEXITCODE) { throw "Maven" }
$jdk = 'D:/Java/SDK/jdk25'
& "$jdk/bin/javac" --release 22 -cp "target/dependency/*" -processor org.openjdk.jmh.generators.BenchmarkProcessor -d target/classes -h target NativeBench.java
if ($LASTEXITCODE) { throw "javac" }
gcc -O3 -shared -Itarget -I"$jdk/include" -I"$jdk/include/win32" ../../jna/calc.c bridge.c -o target/benchcalc.dll
if ($LASTEXITCODE) { throw "gcc" }
& "$jdk/bin/java" --enable-native-access=ALL-UNNAMED -cp "target/classes;target/dependency/*" org.openjdk.jmh.Main NativeBench -foe true -rf csv -rff target/results.csv
Get-Content target/results.csv
```

`$jdk` 改为你的 JDK 路径。本机 Maven 用原 JDK 下载依赖，后面的编译和运行都明确使用 JDK 25。执行 javac 时显式指定 JMH 注解处理器，由它生成测试代码和基准清单。`-h target` 同时生成 JNI 头文件。

### Linux 或 macOS

先将 JAVA_HOME 指向 JDK 22 或更高版本。

```bash
cd ffm/bench
mvn -q org.apache.maven.plugins:maven-dependency-plugin:3.3.0:copy-dependencies
"$JAVA_HOME/bin/javac" --release 22 -cp "target/dependency/*" -processor org.openjdk.jmh.generators.BenchmarkProcessor -d target/classes -h target NativeBench.java
# Linux
gcc -O3 -shared -fPIC -Itarget -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" ../../jna/calc.c bridge.c -o target/libbenchcalc.so
# macOS 用下面这条代替上一条
# clang -O3 -dynamiclib -Itarget -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/darwin" ../../jna/calc.c bridge.c -o target/libbenchcalc.dylib
"$JAVA_HOME/bin/java" --enable-native-access=ALL-UNNAMED -cp "target/classes:target/dependency/*" org.openjdk.jmh.Main NativeBench -foe true -rf csv -rff target/results.csv
```

本机运行 JMH 1.37 时 JDK 25 输出了 sun.misc.Unsafe 弃用警告，七项测试仍正常完成。看到 `Benchmark result is saved` 后检查 target/results.csv。若遇到找不到 BenchmarkList，请核对注解处理器、工作目录和 classpath 分隔符。Windows 用分号，Linux 和 macOS 用冒号。

**下一步实验**　把数组长度从 1024 改为 16 或 65536，重新编译并运行。若需要更稳定的结果，可在 JMH 命令末尾增加 `-f 3 -wi 5 -i 10 -w 1s -r 1s`。保存每次的 CSV，避免下一次覆盖。比较前先核对数组长度、复制策略和 JDK 配置。

接下来用同一份 C 接口对照学习 [字符串、数组、结构体和指针](13-NativeData.md) 与 [C 回调 Java 方法](14-Callback.md)。

参考 [OpenJDK JMH](https://openjdk.org/projects/code-tools/jmh/) 与 [JNI 数组操作](https://docs.oracle.com/en/java/javase/25/docs/specs/jni/functions.html)。
