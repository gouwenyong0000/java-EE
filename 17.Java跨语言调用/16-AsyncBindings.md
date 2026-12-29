[目录](README.md) · 上一篇 [运行异步回调实验与线程管理](15-AsyncCallback.md) · 对照 [同步回调](14-Callback.md)

# 16 JNI、JNA、FFM 如何接收 C 子线程回调

本篇沿用第 15 篇的代码。建议先运行 [启动脚本](async/run.ps1)，再把 [worker.c](async/worker.c) 与三种适配代码并排阅读。关注两个时间点：注册函数已经返回后，C 凭什么还能调用 Java？停止请求已经发出后，什么时候才可以销毁回调入口？

## 1. 从 C 线程进入 Java 的三条路线

| 关键步骤 | JNI | JNA | FFM |
| --- | --- | --- | --- |
| 提供给 C 的函数入口 | C 编写的 forward | JNA 根据 Callback 生成 | Linker.upcallStub 生成 |
| 怎样找到 Java 业务对象 | void* 指向 Binding，里面有全局引用 | Lambda 捕获当前实例 | 方法句柄 bindTo(this) |
| 谁处理线程进入 JVM | 适配代码调用 GetEnv、AttachCurrentThread | JNA 回调机制 | JDK 的 upcall 机制 |
| 注册期间保留什么 | JavaVM*、jmethodID、全局引用、堆上的 Binding | Callback 强引用、动态库接口、Job 指针 | 共享 Arena、回调入口、动态库和 Job 地址 |
| 工作线程退出后 | 删除全局引用，释放 Binding | 解除 Callback 强引用 | 关闭该注册的共享 Arena |
| 容易犯的错 | 跨线程复用 JNIEnv* 或局部引用 | 只在注册方法中临时创建回调 | 注册返回就关闭 Arena |
| 优先考虑 | 已有 JNI 桥接层，需要控制原生线程附加时机 | JDK 17 等环境接入已有 C 回调接口 | JDK 22+，希望显式控制函数地址和内存生命周期 |

无论采用哪种方式，pthread_create 和 pthread_join 都由同一个 C 库负责。Java 提供回调入口和业务逻辑。线程管理与回调入口管理是两个独立责任。

## 2. 三套实现共用的 Java 生命周期

打开 [Session.java](async/Session.java)。Session 是一次注册对应的管理对象，构造时保存当前线程 owner 与业务函数 listener。

```text
创建 Session → start → LIVE 保活 → register 启动 C 线程
                         │                    │
                         │                    ├─ 注册失败 → 清理未生效的资源
                         │                    └─ 注册成功 → 工作线程可反复回调
                         │                                        │
                         └──── join 成功后移出集合 ← awaitAndUnregister 或 close
```

### 注册之前为什么先保存强引用

C 原生内存里存放一个函数地址，并不意味着 Java 垃圾回收器会沿着这个地址找到回调对象。示例通过静态集合保存所有还没有完成注销的 Session。

```java
private static final Set<Session> LIVE = ConcurrentHashMap.newKeySet();
```

注册失败或确认 join 成功后移出集合。对 JNA 而言，保存关系是 `LIVE → JnaSession → callback`。即使回调对象与会话互相引用，若都没有外部可达路径，它们也可能一起被回收。这里用集合让这种保活关系一目了然。

代价是忘记注销会让集合一直持有对象。正常流程使用 try-with-resources，并在业务结束时明确关闭。若 join 失败，示例保留注册状态，调用方应保留会话句柄并排查故障。不要假定一次超时或失败等于线程已经退出。

### 为什么控制操作只允许 owner 执行

假设线程 A 从字段取出了 Job 地址，线程 B 在这一刻完成注销并释放 Job，A 再向该地址写停止标记就可能破坏内存。示例限制同一个 owner 串行操作每个会话，避免双重释放与并发使用旧指针。ConcurrentHashMap 只负责保存不同会话，本身不保护每个 C 指针。

## 3. JNI 手动附加原生线程

源码 [JniSession.java](async/JniSession.java) 和 [bridge.c](async/bridge.c)。

### 3.1 注册阶段：准备能够跨线程使用的状态

```c
typedef struct {
    JavaVM *vm;
    jobject receiver;
    jmethodID dispatch;
    Job *job;
} Binding;
```

| 成员 | 从哪里来 | 使用规则 |
| --- | --- | --- |
| vm | 注册时调用 GetJavaVM | 可在工作线程中用来获取该线程自己的 JNIEnv |
| receiver | 对 Java 会话调用 NewGlobalRef | 注册返回后仍可使用，最终必须 DeleteGlobalRef |
| dispatch | GetMethodID 查找 dispatch，签名 (I)I | 注册阶段查找并复用，该实例的类在注册期间保持可达 |
| job | subscribe 返回的 C 指针 | 注册线程据此请求停止、等待注销 |

Binding 通过 malloc 分配。C 工作线程只读已初始化的 vm、receiver 和 dispatch。job 字段可能在第一次回调之后才写好，因此 forward 不访问该字段。

Java 用 long 保存 Binding 的地址，C 通过 intptr_t 在指针和整数之间转换。这个 long 是内部句柄，禁止把任意数字当地址传入。外部业务代码只接触 Session 方法。若创建线程失败，适配代码删除全局引用并释放 Binding，Java 则处理注册失败。

### 3.2 回调阶段：工作线程取得自己的 JNIEnv

```c
JNIEnv *env = NULL;
jint state = (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_8);
if (state == JNI_EDETACHED) {
    if ((*vm)->AttachCurrentThread(vm, (void **)&env, NULL) != JNI_OK)
        return -1;
} else if (state != JNI_OK) {
    return -1;
}
```

JNIEnv 是当前线程使用 JNI 接口的入口。注册线程的 JNIEnv 不能直接交给 C 子线程。先用 JavaVM 查询当前线程。

- JNI_OK 表示已经附加，直接使用返回的 env。不要擅自分离别人附加的线程。
- JNI_EDETACHED 表示尚未附加，由本次回调附加。离开之前由本次回调负责分离。
- 其他结果或附加失败时返回失败状态，避免使用无效 env。

接下来调用 Java 实例方法。

```c
jint rc = (*env)->CallIntMethod(env, b->receiver, b->dispatch, (jint)event);
if ((*env)->ExceptionCheck(env)) {
    (*env)->ExceptionDescribe(env);
    (*env)->ExceptionClear(env);
    rc = -1;
}
if (state == JNI_EDETACHED && (*vm)->DetachCurrentThread(vm) != JNI_OK)
    return -1;
return rc;
```

正常业务异常已经在 Java 的 dispatch 中记录。这里额外检查未被保护逻辑捕获的 JNI 异常，输出诊断并报告失败。这个兜底路径没有保存原始异常对象，注册线程会得到通用的原生回调失败提示。

**什么时候附加一次就够？** 示例按每次回调附加和分离，便于给现成 C SDK 增加回调适配层。若自己掌握工作线程入口和退出流程，又需要高频回调，可以在线程启动时附加一次，在循环结束后统一分离。长生命周期的附加线程还要注意释放循环中产生的局部引用，可用 DeleteLocalRef 或 PushLocalFrame、PopLocalFrame。

JNI 的 DetachCurrentThread 解除 C 线程与 JVM 的关联。POSIX 的 pthread_join 等待原生线程退出并回收线程资源。两个步骤不能互相替代。

### 3.3 注销阶段：按依赖顺序释放

```c
int32_t status = join_unregister(b->job);
if (status >= 0) {
    (*env)->DeleteGlobalRef(env, b->receiver);
    free(b);
}
return status;
```

此时 env 来自注册线程当前执行的 native 方法。工作线程已结束，所以不会再访问 receiver 和 Binding。Java 最后将 handle 置为 0。若把 DeleteGlobalRef 放在 request_stop 之后、join 之前，尚未返回的回调仍可能访问无效引用。

## 4. JNA 用 Callback 保存注册

源码 [JnaSession.java](async/JnaSession.java)。

```java
public interface Listener extends Callback {
    int invoke(int event, Pointer context);
}
public interface Api extends Library {
    Pointer subscribe(Listener listener, Pointer context, int count);
    void request_stop(Pointer job);
    int join_unregister(Pointer job);
}
```

JNA 负责把接口实例转换为 C 函数入口，并处理原生线程进入 JVM 的过程。Java 端不需要编写 AttachCurrentThread 代码。真实 SDK 需要额外核对回调调用约定和参数位宽，尤其是不同平台的指针、long 和结构体。

```java
private Listener callback;
private Pointer job;

boolean register(int count) {
    callback = (event, context) -> dispatch(event);
    job = API.subscribe(callback, null, count);
    return job != null;
}
```

callback 是字段，外层 LIVE 集合继续保存该会话。第 14 篇中用于同步调用的 reachabilityFence 只能保证对象在指定位置之前保持可达。若在 subscribe 返回时就结束保护，之后 C 仍可能再次调用函数指针。

join_unregister 成功后，release 将 callback 和 job 置空。这样 JNA 关联的回调对象可以被回收。Job 已经在 C 中释放，不应再用 Native.free 释放第二次。若需配置回调线程名称、守护状态或是否分离，可以查阅 [CallbackThreadInitializer](https://java-native-access.github.io/jna/5.16.0/javadoc/com/sun/jna/CallbackThreadInitializer.html)。本例使用 JNA 默认行为。

## 5. FFM 使用共享 Arena 和 upcallStub

源码 [FfmSession.java](async/FfmSession.java)。FFM 需要明确三个独立的生命周期。

| 资源 | 所有者 | 何时结束 |
| --- | --- | --- |
| worker 动态库 | 本示例使用 Arena.global() | 覆盖 JVM 生命周期，所有会话复用 |
| 回调入口 stub | 每个会话的 Arena.ofShared() | 注册失败或成功 join 后关闭 |
| Job 指针指向的对象 | C 库 | join_unregister 成功后由 free 释放 |

```java
arena = Arena.ofShared();
MethodHandle target = MethodHandles.lookup().findVirtual(FfmSession.class, "onEvent",
        MethodType.methodType(int.class, int.class, MemorySegment.class)).bindTo(this);
MemorySegment stub = LINKER.upcallStub(target,
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS), arena);
job = (MemorySegment) START.invokeExact(stub, MemorySegment.NULL, count);
```

1. 选择共享 Arena，让来自原生工作线程的使用和注册线程的管理具有明确的跨线程生命周期。
2. findVirtual 找到实例方法，bindTo(this) 固定接收者。C 只需要传事件编号和上下文地址。
3. upcallStub 生成可被 C 调用的函数入口。描述符第一项是返回值 int，随后是事件 int、上下文指针 ADDRESS。
4. START 是外层 subscribe 的 downcall 句柄，接收函数地址、上下文地址和事件数量。C 若返回空指针则注册失败。

局部变量 stub 在 register 返回后离开作用域，入口的有效期由关联的 arena 管理。不能在 register 方法内部使用一个马上关闭的 try-with-resources 管理这个 Arena。它要一直活到注销完成。若实际项目还要动态卸载库，需等所有会话停止并释放回调之后，再关闭单独管理库的 Arena。

共享 Arena 允许从不同线程访问相关资源，不会自动保护业务对象中的可变字段。示例的错误传递仍使用 AtomicReference。FFM 回调目标必须保证异常不逃出 upcall 入口，否则可能导致整个 JVM 非正常终止。

## 6. 工作线程异常如何回到注册线程

注册线程上的 try/catch 只能捕获沿本线程调用栈传播的异常。异步回调发生时，注册函数可能已经返回。因此示例把异常保存和异常报告拆成两步。

**第一步，在回调边界保存原异常。**

```java
public final int dispatch(int event) {
    try {
        if (Thread.currentThread() == owner) throw new AssertionError("not a worker");
        listener.accept(event);
        return 0;
    } catch (Throwable cause) {
        error.compareAndSet(null, cause);
        return -1;
    }
}
```

error 是每个会话独立的 AtomicReference。compareAndSet 只保存首次失败，注册线程随后可以读到这个引用。回调返回 -1，C 把任务状态设为 FAILED 并结束循环。这里捕获 Throwable 的范围仅限跨语言边界，目的在于让 C 得到明确结果，并在 Java 侧报告错误。

**第二步，在注册线程完成清理后报告失败。**

```java
if (status < 0) throw new IllegalStateException("join failed; registration retained");
dispose();
Throwable cause = error.get();
if (cause != null) throw unchecked(cause);
if (status == 1) throw new IllegalStateException("native callback failed");
```

注意区分两个返回位置。回调返回 -1 代表业务失败，C 会结束并让 join_unregister 返回 1，此时可以释放。join_unregister 自身返回 -1 表示等待失败，此时不能假定工作线程已经停止。

[Demo.java](async/Demo.java) 特意在事件 2 抛出一个预先创建的 RuntimeException。接收方同时检查 `actual == expected` 和 `calls.get() == 2`，验证异常对象身份和停止行为。业务系统若不能等到 join 才获知失败，可以再向管理线程发送错误事件。不要在回调线程上同步执行会等待自身退出的关闭逻辑。

下一步练习 [多条 C 线程并发回调 Java](17-ConcurrentStream.md)，并对照 [端到端性能测试](18-StreamBench.md) 了解复制、排队和消费的成本。

## 7. 排错速查

| 现象 | 优先检查 |
| --- | --- |
| pthread.h 找不到，或 pthread_create 链接失败 | 编译器是否支持 pthread，编译链接是否使用 -pthread |
| Windows 能找到 worker.dll 却无法加载 | 检查 DLL 架构、MinGW bin 路径和 libwinpthread-1.dll 等依赖 |
| JNI 在子线程崩溃 | 是否复用了其他线程的 JNIEnv，是否保留了失效局部引用，使用 -Xcheck:jni 诊断 |
| JNA 运行一段时间后回调失效 | Callback 是否仅有局部引用，保活对象是否持续可达 |
| FFM 关闭后仍收到回调 | 确认注销接口保证没有在途回调后才关闭 Arena |
| close 一直不返回 | 查工作线程是否阻塞在设备读取、回调内部、业务锁或等待管理线程 |
| 停止之后偶尔还有一个事件 | 检查停止标记前后是否存在竞态，用 join 返回作为最终边界 |
| Java 主流程没看到异常 | 检查回调是否保存了异常，管理线程是否读取结果并实际处理 |

### 真实 SDK 接入前还要确认

本例掌握线程的创建和退出，所以可以用 pthread_join 证明没有后续回调。第三方 SDK 可能由线程池分派事件，也可能在 unregister 返回后继续投递队列里的数据。先查清注销语义、是否有等待在途回调完成的接口、是否允许在回调内调用 SDK，以及回调传来的原生地址能保存多久。如果只在本次回调内有效，需要在返回前复制业务数据，再交给 Java 线程池处理。即使原生线程已经退出，Java 队列里的任务也可能仍未完成，需要单独管理它们的停止与释放。

参考 [JNI Invocation API](https://docs.oracle.com/en/java/javase/25/docs/specs/jni/invocation.html)、[JNI 全局引用](https://docs.oracle.com/en/java/javase/25/docs/specs/jni/functions.html)、[FFM Linker](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/foreign/Linker.html) 和 [Arena](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/foreign/Arena.html)。
