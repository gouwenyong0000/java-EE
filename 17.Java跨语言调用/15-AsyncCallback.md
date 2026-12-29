[目录](README.md) · 上一篇 [同步回调](14-Callback.md) · 下一篇 [三套异步实现逐行对照](16-AsyncBindings.md)

# 15 C 创建子线程，异步回调 Java

假设扫码器厂商提供一个 C 库。Java 注册监听器后，程序要继续工作。设备每扫到一个码，C 就在自己的工作线程上调用 Java。用户关闭窗口时，如果扫码回调正执行到一半，还能立即释放监听器吗？

本章用连续编号 1、2、3 模拟扫码事件。C 调用 pthread_create 创建真正的原生线程。Java 发起注册后可以继续做别的事，C 线程负责逐次回调 Java。把设备替换成模拟数据后，普通电脑就能复现实验。

## 1. 先运行

从本专题 README 所在目录打开终端。使用 64 位 JDK 和同架构的 C 编译器。JNI、JNA 可使用 JDK 17，FFM 使用 JDK 22+ 正式 API。一次运行全部示例建议使用 JDK 25。

### Windows PowerShell

本机使用支持 POSIX 线程的 MinGW-w64 GCC 8.1。先执行 `gcc -v`，确认能看到 `Thread model: posix`。编译器需要提供 pthread.h、C11 原子操作和 pthread 库，MinGW 的 bin 目录要在 PATH 中。JNA 复用第 07 篇的 JAR，首次缺少它时脚本通过 Maven 下载。

```powershell
$jdk = 'D:/Java/SDK/jdk25'
& "$jdk/bin/java" -version
gcc -v
./async/run.ps1 -Jdk $jdk
```

将路径替换成本机 JDK 目录。只想看一种实现时单独运行对应命令，省略 -Jdk 则使用 JAVA_HOME。

```powershell
./async/run.ps1 -Jdk $jdk -Mode jni
./async/run.ps1 -Jdk $jdk -Mode jna
./async/run.ps1 -Jdk $jdk -Mode ffm
```

### Linux 或 macOS

配置好 JAVA_HOME。Linux 使用 GCC，macOS 使用 Clang，脚本带上 -pthread。只想运行某套实现时在脚本后面加 jni、jna 或 ffm。

```bash
"$JAVA_HOME/bin/java" -version
bash async/run.sh
```

### 如何判断成功

每套实现都输出下面一组结果，最后一行分别带有 JniSession、JnaSession 或 FfmSession。

```text
completed on worker: [1, 2, 3]
self-join rejected
stopped during callback: 1 event
exception delivered to owner: event 2 failed
JniSession PASS, live sessions = 0
```

| 输出 | 证明了什么 |
| --- | --- |
| completed on worker | 回调线程与创建会话的 Java 线程不同，事件顺序为 1、2、3 |
| self-join rejected | 回调里误调 close 被拒绝，避免线程等待自己 |
| stopped during callback | 第一次回调正在执行时请求停止，回调安全返回，没有进入第二次回调 |
| exception delivered to owner | 第二次回调抛出的原异常回到注册线程，第三次回调没有发生 |
| live sessions = 0 | 注册失败、重复关闭和 20 次立即关闭后，Java 保活集合已清空 |

最后一项是对 Java 端注册状态的断言。它不能单独证明原生堆没有泄漏。要检查真实工程还需结合原生内存分析工具、长时间压力测试与资源计数。

## 2. 阅读路线

| 文件 | 你会看到什么 |
| --- | --- |
| [worker.h](async/worker.h)、[worker.c](async/worker.c) | 一套共用的线程、回调、停止和注销接口 |
| [Session.java](async/Session.java) | 注册、强引用、异常转交、注销与自动关闭 |
| [Demo.java](async/Demo.java) | 三套实现共用的并发测试，包含可重复的竞态场景 |
| [JniSession.java](async/JniSession.java)、[bridge.c](async/bridge.c) | 附加 JVM、全局引用、JNI 异常处理 |
| [JnaSession.java](async/JnaSession.java) | Callback 接口、强引用、Pointer |
| [FfmSession.java](async/FfmSession.java) | 共享 Arena、upcallStub 和 MethodHandle |
| [run.ps1](async/run.ps1)、[run.sh](async/run.sh) | 分步编译和运行，产物都在 async/target |

JNI 把 bridge.c 和 worker.c 链接成 workerjni 动态库。JNA 与 FFM 只编译 worker.c，加载同一份 worker 动态库。Java 端每套实现都单独启动一个 JVM。

## 3. 从同步改成异步，哪些假设失效了

第 14 篇中，C 在 Java 调用返回前完成全部回调。现在 subscribe 创建线程之后就能返回，C 可能在另一个线程上继续运行。因此上次用到的局部变量地址、JNI 局部引用和只覆盖注册过程的临时 Arena 都不能继续沿用。

```text
注册线程（Java）                               工作线程（C 创建）
准备监听器、保存强引用
      │
调用 subscribe ─── pthread_create ────────────→ produce(job)
      │                                              │
拿到 Job*，继续其他工作                         listener(1, context)
      │                                              │
      │                                         进入 Java dispatch
      ├── request_stop，写入停止标记                   │
      │                                         完成本次业务并返回
      ├── join_unregister，等待                       │
      │                                         检查标记，退出循环
      │←──────────── pthread_join 返回 ───────────────┘
读取状态、释放 Job、解除引用、关闭 Arena
```

图中是一种可能顺序。线程调度没有保证新线程一定晚于 subscribe 返回。**第一次回调甚至可能早于 Java 拿到 Job 指针。** 因此要在创建线程前准备好监听器需要的全部状态，不能让回调依赖尚未赋值的句柄。

本例每个注册对应一个工作线程，单个注册内的回调串行执行。多个注册可以同时存在，彼此没有全局顺序保证。异步指注册线程可以继续执行。每次调用 Java 方法时，C 工作线程仍然等这个方法返回。

## 4. C 如何注册和创建线程

先看 [worker.h](async/worker.h) 的公共接口。

```c
typedef struct Job Job;
typedef int32_t (*Listener)(int32_t event, void *context);

Job *subscribe(Listener listener, void *context, int32_t count);
void request_stop(Job *job);
int32_t join_unregister(Job *job);
```

Listener 是函数指针。event 是事件编号，context 是由调用方提供、由 C 原样回传的上下文地址。回调返回 0 表示继续，非零表示失败并停止。count 决定最多生成多少条事件。调用者不需要知道 Job 里面有什么。

### 4.1 把状态放在堆上

```c
struct Job {
    pthread_t thread;
    atomic_int stop;
    Listener listener;
    void *context;
    int32_t count;
    int32_t status;
};
```

在 subscribe 中执行 `malloc(sizeof *job)`。即使 subscribe 返回，分配的对象也仍然存在。若改成 `Job job;` 并把局部地址交给新线程，函数返回后地址就失效，工作线程访问它会产生未定义行为。

注册函数先校验回调和 count，再初始化 stop、listener、context、count 和 status，最后启动线程。

```c
if (pthread_create(&job->thread, NULL, produce, job) != 0) {
    free(job);
    return NULL;
}
return job;
```

| 参数 | 在本例中的作用 |
| --- | --- |
| &job->thread | 保存线程标识，供后面 pthread_join 使用 |
| NULL | 使用默认线程属性，线程可以被 join |
| produce | 线程入口，签名为 void *produce(void *arg) |
| job | 传给线程入口的参数，工作线程在这里找到回调函数和上下文 |

若线程创建失败，本例释放刚申请的 Job 并返回 NULL。调用方负责回收自己创建的引用或 Arena。如果真实 SDK 的注册函数存在部分成功的情况，需要遵循该 SDK 的失败清理协议。

### 4.2 工作线程如何处理事件

```c
for (int32_t i = 0; i < job->count; ++i) {
    if (atomic_load(&job->stop)) {
        job->status = STOPPED;
        break;
    }
    if (job->listener(i + 1, job->context) != 0) {
        job->status = FAILED;
        break;
    }
}
```

stop 由注册线程写入、工作线程读取，所以选用 C11 atomic_int。普通的 C volatile 不能代替线程同步。其他配置在线程创建之前就写好，之后不再修改。status 只有工作线程在运行期间更新，注册线程仅在成功 join 后读取，因此这里不需要把每个字段都做成原子变量。

本例的事件由循环立即生成，没有人为休眠。真实设备可能阻塞在读取操作中。此时仅设置标记无法唤醒阻塞线程，还需要使用设备 SDK 的取消读取接口、可中断等待或条件变量等机制。

## 5. 停止、注销和释放是三件不同的事

| Java 操作 | C 操作 | 返回时能保证什么 |
| --- | --- | --- |
| start(count) | subscribe | 注册成功，启动过工作线程，可能已经完成 |
| requestStop() | request_stop | 停止标记已写入，仍可能存在正在执行或刚通过标记检查的回调 |
| awaitAndUnregister() | join_unregister | 成功 join 后工作线程已结束，Job 已释放，Java 可以清理回调资源 |
| close() | 先停止，再等待注销 | 正常返回时全部清理完成，重复调用不再访问旧句柄 |

**只想等全部事件处理完**，使用 awaitAndUnregister。**准备提前退出**，使用 close 或先 requestStop 再等待。不要把注册写进一个马上结束的 try 块却又期待一定收到所有事件。

```java
try (Session s = new JniSession(i -> System.out.println("event " + i)).start(3)) {
    // 这里可以并行做别的事
    int status = s.awaitAndUnregister();
    System.out.println("status = " + status);
}
```

这是可放进 JniSession.main 的替换练习。换成 JnaSession 或 FfmSession 就能使用相同流程。Java 示例的 Session 是一次性对象，重新注册需创建新实例。

### 5.1 为什么不能先 free 再 join

```c
if (pthread_join(job->thread, NULL) != 0) return -1;
int32_t status = job->status;
free(job);
return status;
```

工作线程还可能访问 job->stop 或调用 job->listener。先释放会让它访问已经无效的内存。成功 join 后读取 status，再 free，随后释放 Java 持有的资源。pthread_join 已经回收线程相关资源，本例不再对同一工作线程调用 pthread_detach。

| join_unregister 返回值 | 解释 | 是否可以释放回调资源 |
| --- | --- | --- |
| 0 DONE | 正常处理完指定数量 | 可以 |
| 1 FAILED | 回调报告失败，线程已经结束 | 可以，清理后报告异常 |
| 2 STOPPED | 循环观察到停止标记 | 可以 |
| -1 | join 失败，无法确认工作线程退出 | 保留注册及其引用，排查原因 |

停止请求与最后一次回调可能同时发生。如果程序已经执行完最后一个事件，最终仍可能是 DONE。这里的状态报告实际退出原因。

### 5.2 谁可以发起注销

示例限定创建 Session 的 Java 线程负责 start、requestStop、awaitAndUnregister 和 close。这样一个线程不会在另一个线程已经释放 Job 后再写 stop。回调里调用 close 会被 checkOwner 拒绝，否则可能出现工作线程试图 join 自己的问题。

实际项目如果需要从 UI、业务线程和关闭钩子同时请求停止，可以把管理操作都提交给同一个管理线程，由它串行执行。避免管理线程持有业务锁等待 join，而回调又在等待同一把锁。也不要在 UI 线程上执行可能长时间阻塞的 join。

## 6. 不靠 sleep 验证正在回调时注销

打开 [Demo.java](async/Demo.java)，找到 entered 和 resume 两个 CountDownLatch。它们初始值都为 1。

1. 第一次回调进入 Java，增加计数，然后调用 entered.countDown() 通知注册线程。
2. 工作线程停在 resume.await，保持此次回调尚未返回。
3. 注册线程确认 entered 已到达，调用两次 requestStop，验证重复发出请求不会释放句柄。
4. 注册线程在 finally 中调用 resume.countDown()。工作线程结束第一次回调，下一轮读到停止标记。
5. 注册线程等待注销，断言结果是 STOPPED 且回调次数恰好为 1。

两个门闩都设置了 10 秒等待上限，用来暴露测试流程卡住的问题。**这个超时只保护测试里的门闩，pthread_join 本身仍然会阻塞。** 如果业务回调永远不返回，close 也无法完成。生产服务应设计可中断的业务等待，必要时用独立进程隔离无法安全终止的库。

## 7. 三个动手练习

- 把正常流程改成 start(5)，同时把期望列表改成 1～5，观察三种实现的顺序。
- 在初始化线程和回调中分别打印 Thread.currentThread().getName()。同一条 C 线程多次附加与分离后，Java 侧的线程对象或名称可能变化，不能把它作为长期业务标识。
- 在 slow 的第一次回调中加入一小段有界的模拟处理，观察 requestStop 仍可返回，awaitAndUnregister 要等回调结束。保留 resume 的 finally，避免测试互相等待。

继续阅读 [第 16 篇：跨线程进入 JVM、回调保活和异常转交](16-AsyncBindings.md)。线程接口参考 [POSIX pthread_create](https://pubs.opengroup.org/onlinepubs/9799919799/functions/pthread_create.html) 和 [pthread_join](https://pubs.opengroup.org/onlinepubs/9799919799/functions/pthread_join.html)。
