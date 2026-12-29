# Java 跨语言调用入门

假设你已经有一个 Python 函数，想在 Java 里写出 `int n = count("你好 Java");`。Java 怎么找到它？字符串怎么传过去？函数报错了，Java 又怎么知道？

本专题介绍七种跨语言调用方式。01～09 篇以 **JDK 17** 为基础。11～12 篇使用 **JDK 22+** 的正式 FFM API，本机使用 JDK 25。每篇都可以单独练习。已有项目需要选型时，先看 [七种方案对比](10-Comparison.md)。只关心 C 调用性能时，可直接阅读 [JNI、JNA、FFM 实测](12-NativeComparison.md)。

## 第一次运行

在本 README 所在目录打开终端。先执行 `java -version` 和 `javac -version`，确认两者符合所选章节的要求。下面两条快速入门路线使用 JDK 17。

**已经安装 Python 3** 的同学运行

```shell
cd scripts
python count.py "你好 Java"
java Call.java py "你好 Java"
```

**已经安装 Node.js** 的同学从本 README 所在目录运行

```shell
cd scripts
node count.js "你好 Java"
java Call.java js "你好 Java"
```

第一条程序输出 `7`，第二条输出 `count = 7`。两个汉字、一个空格和四个英文字母加起来刚好是 7。引号把含空格的文字作为一个参数传递。已经进入 `scripts` 后切换语言时，跳过第二次 `cd scripts`。

如果只有 `python3` 命令，见 [Python 篇的解释器配置](02-Python.md)。如果用 IntelliJ IDEA，运行 Call 的时候将 Working directory 设为 `scripts` 的绝对路径，Program arguments 填 `py "你好 Java"`。Java 源文件可直接用 `java Call.java` 启动，JNI 篇需要先编译。

## 按问题选专题

| 顺序 | 你将完成的练习 | 需要的工具 |
| --- | --- | --- |
| 01 [进程与数据传递](01-Process.md) | 看懂 Java 如何发参数、拿结果、识别失败和超时 | JDK 和任一脚本环境 |
| 02 [调用 Python](02-Python.md) | 包装已有函数，指定虚拟环境，传一批数据 | Python 3 |
| 03 [调用 JavaScript](03-JavaScript.md) | 用 Node.js 运行脚本，理解参数下标、Unicode 和异步返回 | Node.js |
| 04 [调用 C](04-JNI.md) | 从 Java 方法生成头文件，编译并加载动态库 | JDK 和 C 编译器 |
| 05 [调用常驻服务](05-HTTP.md) | 启动一次 Python，连续接收多个 Java 请求 | Python 3 |
| 06 [排错与自测](06-Practice.md) | 通过故障定位调用失败的环节，独立改造示例 | 按所选路线准备 |
| 07 [JNA 调用 C](07-JNA.md) | 映射普通 C 函数，传递整数和数组 | Maven、C 编译器 |
| 08 [Jep 调用 Python](08-Jep.md) | 嵌入 CPython，传递变量和列表，调用 Python 函数 | CPython 3.12、原生编译工具 |
| 09 [GraalVM 调用 JS](09-GraalJS.md) | 在 JVM 中执行 JS 规则，读取对象字段 | Maven，无需 Node.js |
| 10 [七种方案对比](10-Comparison.md) | 对比优缺点、适用场景、部署与性能测试 | 无 |
| 11 [FFM 调用 C](11-FFM.md) | 绑定 C 函数，传递数组，管理原生内存 | JDK 22+、C 编译器 |
| 12 [JNI、JNA、FFM 性能与选型](12-NativeComparison.md) | 用 JMH 实测整数加法、数组求和与内存复用 | JDK 22+、C 编译器、Maven |
| 13 [字符串、数组、结构体和指针](13-NativeData.md) | 对照三种方案处理 UTF-8、数组写回、结构体对齐、句柄与内存释放 | JDK 17+，FFM 需 22+，C 编译器，JNA 需 Maven 获取依赖 |
| 14 [C 回调 Java 方法](14-Callback.md) | 通过 JNI、JNA Callback、FFM upcallStub 实现同步回调和异常传递 | 与第 13 篇共用示例 |
| 15 [C 子线程异步回调 Java](15-AsyncCallback.md) | 用 pthread 创建工作线程，注册、请求停止、等待注销，复现回调进行中的关闭操作 | 支持 pthread 的 C 编译器、JDK 17+，FFM 需 22+ |
| 16 [JNI、JNA、FFM 异步实现对比](16-AsyncBindings.md) | 管理线程附加、回调强引用、共享 Arena 和跨线程异常 | 与第 15 篇共用示例，JNA 需 Maven 获取依赖 |
| 17 [多线程高频回调与阻塞队列](17-ConcurrentStream.md) | 四条 C 线程并发回调，复制数据，使用 Java 线程池处理，验证背压和停机 | 支持 pthread 的 C 编译器、JDK 17+，FFM 需 22+ |
| 18 [并发回调性能实测与选型](18-StreamBench.md) | 对照 JNI、JNA、FFM 实现，比较 1 条与 4 条生产线程的端到端吞吐量 | 与第 17 篇共用示例，JNA 需 Maven 获取依赖 |

## 运行多线程回调和性能测试

第 17～18 篇使用独立的 [stream 示例](stream/)。Windows PowerShell 运行 `./stream/run.ps1 -Jdk 'D:/Java/SDK/jdk25'`，请把路径换成本机 JDK。加上 `-Bench` 可同时测速。Linux 或 macOS 配置 JAVA_HOME 后运行 `bash stream/run.sh all bench`。可以直接查看 [30 轮原始数据](stream/windows-jdk25.csv) 和 [测量方法](18-StreamBench.md)。

## 单独运行异步回调实验

第 15～16 篇的源码在 [async](async/) 中。Windows 使用支持 POSIX 线程的 MinGW-w64，执行 `./async/run.ps1 -Jdk 'D:/Java/SDK/jdk25'`，将路径换成本机 JDK。Linux 或 macOS 设置好 JAVA_HOME 后执行 `bash async/run.sh`。三种实现共用 [C 工作线程](async/worker.c) 和 [Java 并发测试](async/Demo.java)。分开运行和预期输出见 [第 15 篇](15-AsyncCallback.md)。

## 动手对比三种 C 调用方式

首次接触时，先选 [JNI](04-JNI.md)、[JNA](07-JNA.md) 或 [FFM](11-FFM.md) 跑通整数加法。进阶练习用同一份 [C 头文件](interop/lab.h) 和 [Java 测试](interop/Lab.java)，对比数据传递与反向回调。

Windows 下准备好 JDK 22+、MinGW-w64 GCC 和 Maven 后，从本目录运行 `./interop/run.ps1 -Jdk 'D:/Java/SDK/jdk25'`，将路径换成本机 JDK。Linux 或 macOS 配置好 JAVA_HOME 后运行 `bash interop/run.sh`。只有 JDK 17 时，参照 [第 13 篇的单独运行方式](13-NativeData.md) 选择 JNI 或 JNA。

## 七种调用方式怎么选

| 手里有什么 | 首选方式 | 成本与边界 |
| --- | --- | --- |
| 一个能在终端独立运行的脚本或可执行文件 | ProcessBuilder | 每次启动新进程，适合批处理和低频任务 |
| 一段 C 源码或本地函数库，需要频繁传少量数据 | JNI | 同进程调用，需要适配操作系统和 CPU 架构，C 越界可能导致整个 JVM 退出 |
| 初始化很慢的模型、已有的其他语言服务 | HTTP | 进程可长期复用，需要管理服务启动、超时和故障 |
| 已经导出普通 C 函数的动态库 | JNA | 用 Java 接口映射 C 函数，需准确匹配类型和调用约定 |
| JDK 22+ 项目中有普通 C 接口或可复用的原生缓冲区 | FFM | 用 JDK 标准 API 绑定函数，显式管理内存生命周期 |
| 需要在 Java 进程内反复调用的 Python 函数 | Jep | 可复用解释器，需要匹配 CPython 和原生库，遵守线程约束 |
| 不依赖 Node 或浏览器的 JS 规则 | GraalJS | 直接读取对象结果，需要管理上下文和引擎依赖 |

先认清交付物。拿到 `sum.exe`，可以像启动 Python 那样运行它。拿到 `sum.dll`，要查它导出了哪些函数、参数类型和调用约定。拿到一个网址和 API 文档，只需要按协议请求，通常无须安装对方使用的语言。

同一条思路也适用于 Go、Rust 和其他语言。能输出可执行文件就可以走进程路线，能提供 C 接口就可以写 JNI 适配层，能提供 HTTP 接口就可以直接用客户端。
