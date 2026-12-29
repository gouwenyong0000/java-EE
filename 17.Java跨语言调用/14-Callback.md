[目录](README.md) · 上一篇 [字符串、数组、结构体和指针](13-NativeData.md) · 相关 [性能与选型](12-NativeComparison.md)

# 14 C 语言如何回调 Java 方法

假设设备 SDK 正在 C 端循环采集数据。每取得一个数，就想交给 Java 处理，处理结果再返回给 C。要实现这个过程，Java 先提供一个可以被 C 调用的入口，之后由 C 决定何时调用。这个入口在 C 中表现为函数指针。

本实验中 C 依次产生 1、2、3，Java 方法把每个值乘以 2，C 将返回值加起来，Java 最终得到 12。第二次实验让 Java 在处理 2 时抛出异常，验证 C 能及时停下来。

## 1. 运行与跟踪

从专题根目录打开 PowerShell，指定 JDK 22+，安装 GCC，准备好 Maven 或第 07 篇使用的 JNA JAR。

```powershell
./interop/run.ps1 -Jdk 'D:/Java/SDK/jdk25'
```

Linux 或 macOS 设置好 JAVA_HOME 后运行 `bash interop/run.sh`。只想运行一种方案可参考 [第 13 篇](13-NativeData.md)。同一个脚本会执行数据传递和回调两部分。在每组结果末尾找到

```text
callback = 12
callback error handled after 2 calls
```

先看 [Lab.java](interop/Lab.java) 的 run 方法。三套实现都提供 `visit(IntUnaryOperator action)`。IntUnaryOperator 是 Java 的函数式接口，接受一个 int，返回一个 int。

```java
long total = visit(i -> i * 2);
```

若习惯普通方法，在 Lab 接口中增加 `static int twice(int i) { return i * 2; }`，把上面这一行改成 `long total = visit(Lab::twice);`，效果相同。若使用对象的实例方法，也可传入 `handler::onValue`，只要参数和返回值匹配。

## 2. C 函数指针怎么读

[lab.h](interop/lab.h) 定义了两个不同层次的函数签名。

```c
typedef int32_t (*Visitor)(int32_t value, void *context);
int64_t visit_three(Visitor visitor, void *context);
```

- `Visitor` 是一个函数指针类型。它指向的函数接收 int32_t 和一个通用指针，返回 int32_t。
- `visit_three` 是 Java 主动调用的 C 函数。它接收函数指针和上下文，最终返回 64 位累加结果。
- `context` 让调用者把额外状态带进回调。C 循环只原样传递它。本例 JNI 用它保存调用信息，JNA 和 FFM 把状态绑定在 Java 端，传入空指针。

[lab.c](interop/lab.c) 中的实际循环如下。

```c
API int64_t visit_three(Visitor visitor, void *context) {
    if (!visitor) return -1;
    int64_t total = 0;
    for (int32_t i = 1; i <= 3; i++) {
        int32_t result = visitor(i, context);
        if (result < 0) return -1;
        total += result;
    }
    return total;
}
```

| 顺序 | 谁调用谁 | 传入 | 返回 |
| --- | --- | --- | --- |
| 1 | Java 调用 visit_three | 回调入口、上下文 | 等待 C 完成 |
| 2 | C 第一次回调 Java | 1 | 2 |
| 3 | C 第二次回调 Java | 2 | 4 |
| 4 | C 第三次回调 Java | 3 | 6 |
| 5 | C 返回 Java | 累加完成 | 12 |

这五步发生在同一条线程上。回调并不要求创建新线程。这里的 visitor 在 visit_three 返回后就不再被使用，这条约定决定了后面的内存和引用管理方式。

## 3. JNI：C 适配函数调用 Java 实例方法

源码 [JniLab.java](interop/JniLab.java) 和 [adapter.c](interop/adapter.c)。

Java 先创建保存业务函数的 Guard 对象，再把它传给 native 方法 visitNative。C 不能把普通 jobject 当作函数指针，需要提供签名匹配的 C 函数 call_java。

### 3.1 保存调用 Java 所需的信息

```c
typedef struct {
    JNIEnv *env;
    jobject guard;
    jmethodID apply;
} Callback;
```

| 成员 | 用途 |
| --- | --- |
| env | 当前线程操作 JNI 的入口 |
| guard | 要调用的 Java 实例 |
| apply | 目标实例方法的 ID，从类、方法名和签名查找 |

在 visitNative 中，核心步骤如下。完整源码还会判断类和方法是否查找成功。

```c
jclass cls = (*env)->GetObjectClass(env, guard);
jmethodID apply = (*env)->GetMethodID(env, cls, "apply", "(I)I");
Callback cb = {env, guard, apply};
return visit_three(call_java, &cb);
```

`(I)I` 中括号内是参数类型，右括号后是返回类型。I 代表 int。若改为 `void onProgress(int progress)`，签名应是 `(I)V`，并改用 CallVoidMethod。查看实际方法描述符可以在 interop 目录执行 `javap -classpath target -s 'Lab$Guard'`。如果目标是静态方法，使用 GetStaticMethodID 和对应的 CallStatic 系列方法。

### 3.2 C 回调再次进入 JVM

```c
static int32_t call_java(int32_t value, void *context) {
    Callback *cb = context;
    JNIEnv *env = cb->env;
    jint result = (*env)->CallIntMethod(env, cb->guard, cb->apply, (jint)value);
    return (*env)->ExceptionCheck(env) ? -1 : result;
}
```

这里把 context 还原成 Callback 指针，通过 CallIntMethod 调用 guard.apply(value)。如果存在待处理 Java 异常，停止调用并让 native 方法尽快返回。不要继续使用该次调用的返回值做业务计算。

为什么能传 `&cb`？因为 cb 是 visitNative 的局部变量，visit_three 在该栈帧退出之前完成所有回调。如果 SDK 在函数返回后才回调，这个地址就已经失效。

## 4. JNA：让 Java 接口代表 C 函数指针

源码 [JnaLab.java](interop/JnaLab.java)。

```java
public interface Visitor extends Callback {
    int invoke(int value, Pointer context);
}
```

Visitor 继承 com.sun.jna.Callback，声明与 C 回调对应的唯一方法。Api 接口还要声明外层入口 `long visit_three(Visitor visitor, Pointer context);`。外层返回 long，回调返回 int，注意区分。

```java
Guard guard = new Guard(action);
Visitor visitor = (value, context) -> guard.apply(value);
try {
    return guard.finish(api.visit_three(visitor, null));
} finally {
    Reference.reachabilityFence(visitor);
}
```

JNA 为 Java 回调生成可供 C 调用的入口。Lambda 捕获了 guard，C 端无需再保管额外状态。reachabilityFence 确保回调对象至少在这次调用结束前保持可达。如果 C 会长期保存函数指针，应把 Visitor 存放在能持续存活的对象字段中，直到注销完成且没有正在执行的回调。

若 SDK 要求特定调用约定，例如 32 位 Windows 下的 stdcall，还要核对回调入口的调用约定。只核对普通函数签名不够。

## 5. FFM：用 upcallStub 生成回调入口

源码 [FfmLab.java](interop/FfmLab.java)。先把两个方向分清。

| 方向 | FFM 方法 | 本例 |
| --- | --- | --- |
| Java → C | downcallHandle | 调用 visit_three |
| C → Java | upcallStub | 调用 onVisit |

### 5.1 描述 C 希望调用的函数

```java
FunctionDescriptor visitorType =
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS);
```

第一项是返回值 int，后两项是 int 和指针。它对应 `int32_t (*Visitor)(int32_t, void *)`。外层 visit_three 的描述符则是 `FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS)`。

### 5.2 将业务对象绑定到方法句柄

```java
private static int onVisit(Guard guard, int value, MemorySegment context) {
    return guard.apply(value);
}
```

Java 方法多了一个 Guard 参数。用 bindTo 提前填好它，剩下的调用签名就与 C 相符。

```java
MethodHandle target = MethodHandles.lookup().findStatic(FfmLab.class, "onVisit",
        MethodType.methodType(int.class, Guard.class, int.class, MemorySegment.class))
        .bindTo(guard);
```

| 时机 | Java 方法句柄类型 |
| --- | --- |
| 绑定前 | (Guard, int, MemorySegment) → int |
| 绑定后 | (int, MemorySegment) → int |

可以打印 `target.type()` 检查类型。若忘记 bindTo，额外的 Guard 参数会导致句柄和函数描述符无法匹配。

### 5.3 生成地址并传给 C

```java
MethodHandle visit = bind("visit_three", JAVA_LONG, ADDRESS, ADDRESS);
try (Arena temp = Arena.ofConfined()) {
    MemorySegment stub = LINKER.upcallStub(target, visitorType, temp);
    long total = (long) visit.invokeExact(stub, MemorySegment.NULL);
    return guard.finish(total);
}
```

bind 是本例在 FfmLab 中编写的辅助方法，内部调用 downcallHandle。stub 表示可由原生代码调用的入口地址。temp 关闭后该入口失效，因此本例在 visit_three 全部执行完之后才离开 try 块。传空地址时使用 MemorySegment.NULL。

## 6. 回调抛出异常时怎么办

本例约定回调只产生非负结果，负值保留为错误信号。共用的 [Guard.apply 和 Guard.finish](interop/Lab.java) 把一次失败拆成以下几步。

1. Java 处理 1 成功，返回正常结果。
2. 处理 2 时业务方法抛出异常。Guard.apply 捕获并保留原异常，向 C 返回 -1。
3. C 检查到负值，跳出循环并返回 -1，不再处理 3。
4. Java 回到普通方法调用栈，Guard.finish 重新抛出保存的异常，测试检查它是否就是原来的异常实例。

尤其要避免异常从 FFM 的 upcall 目标直接逃逸，这可能导致 JVM 非正常终止。JNA 也不应依赖默认的回调异常处理来传递业务失败。JNI 在 C 层额外检查 ExceptionCheck，处理超出业务保护范围的待处理异常。

如果业务允许合法负数，应重新设计协议。例如让回调返回状态码，用单独的 int32_t* 输出计算值。使用第三方库时按其文档规定的停止方式和错误码处理，不能自行假定 -1 有停止含义。

## 7. 从同步回调迁移到异步回调

本章**只实现同步、同线程回调**。有些设备 SDK 的 register 函数立即返回，之后由设备线程分发事件，直到 unregister。此时要先确认 SDK 如何通知“所有在途回调已经结束”。继续运行 [第 15 篇的异步实验](15-AsyncCallback.md)，再对照 [第 16 篇的三套实现](16-AsyncBindings.md) 查看每一步的资源管理。

| 事项 | JNI | JNA | FFM |
| --- | --- | --- | --- |
| 保存状态 | 持有 JavaVM 指针和 NewGlobalRef 创建的全局引用，上下文不能放在已退出的栈帧中 | 长期保存 Callback 的强引用和关联状态 | 用适合跨线程使用的共享 Arena 持有 stub 及相关内存 |
| 原生线程进入 Java | 用 GetEnv 查询，未附加时 AttachCurrentThread，只分离由自己附加的线程 | JNA 负责进入 Java，确认线程及业务同步要求 | 借助 upcall 入口进入 Java，避免从别的线程访问受限内存段 |
| 停止并清理 | 停止回调后 DeleteGlobalRef，释放原生上下文 | 停止并等待完成后释放强引用 | 确认 C 不再使用地址后关闭 Arena |
| 传递失败 | 将异常转换为事件或状态 | 将失败交给异步结果对象 | 在回调内捕获异常并通过异步通道报告 |

三种实现都要遵循同一个顺序：停止注册或请求停止 → 等待进行中的回调退出 → 释放引用和内存 → 最后卸载动态库。不要让回调线程等待它自己退出，也不要在持有业务锁时调用可能同步回调的 SDK，否则会有死锁风险。示例 Guard 只服务一次同步调用，多线程版本还需要处理状态同步与异常归属。

## 8. 自测练习

- 把 `visit(i -> i * 2)` 改成 `visit(i -> i * i)`，并把对应断言从 12 改为 14。三套实现应该都输出 14。
- 把失败测试中的 `i == 2` 改成 `i == 1`，同步调整调用次数断言和输出，确认 C 在第一次失败时就停止。
- 如果要回调 `int onValue(int value, void *context)`，先写出两项参数在 JNA 和 FFM 中的类型，再核对 Visitor 和 VISITOR 的定义。JNI 示例把 context 留在了适配层，所以传给 Guard.apply 的 Java 参数只有一个。

参考 [JNI 调用接口与线程](https://docs.oracle.com/en/java/javase/25/docs/specs/jni/invocation.html)、[JNA 回调](https://github.com/java-native-access/jna/blob/master/www/CallbacksAndClosures.md) 和 [FFM Linker.upcallStub](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/foreign/Linker.html)。
