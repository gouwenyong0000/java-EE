[目录](README.md) · 上一篇 [JavaScript](03-JavaScript.md) · 下一篇 [HTTP](05-HTTP.md)

# 04 Java 通过 JNI 调用 C

JNI 是 Java Native Interface，规定了 Java 和本地代码如何交换参数、返回值和对象。本节完成一次整数加法。起点是 Java 方法，终点是 CPU 执行编译后的 C 函数。

```text
NativeSum.java ── javac -h . ──> NativeSum.class + NativeSum.h
                                                    │
sum.c ────────────────────────── C 编译器读取头文件 ──┘
  └──> sum.dll / libsum.so / libsum.dylib
                    ↑
             JVM 加载并调用
```

## 1. 先准备工具

在本专题的 `jni` 目录打开终端。使用完整 JDK 17 和与 JVM 架构匹配的 C 编译器。Windows 示例使用 MinGW-w64 GCC，Linux 使用 GCC，macOS 使用 Clang。没有编译器可先参考 [MSYS2](https://www.msys2.org/) 或对应系统的开发工具安装说明。

Windows PowerShell 先检查

```powershell
java -version
javac -version
gcc -dumpmachine
$env:JAVA_HOME
Test-Path "$env:JAVA_HOME/include/jni.h"
```

本机 Java 为 64 位，GCC 输出 `x86_64-w64-mingw32`，最后一项应是 True。JAVA_HOME 应指向包含 bin 和 include 的 JDK 根目录。若未设置，可用 `$env:JAVA_HOME = "D:\Java\jdk-17"` 临时指定，路径换成自己的实际安装位置。

## 2. 声明 Java 方法，生成头文件

阅读 [NativeSum.java](jni/NativeSum.java)，关键部分如下。

```java
static {
    System.loadLibrary("sum");
}
public static native long add(int a, int b);
```

静态代码块在类初始化时加载库。传给 `loadLibrary` 的是逻辑名 `sum`，JVM 会按平台映射为对应文件名。`native` 告诉 JVM 该方法由本地代码实现，声明末尾直接写分号。

所有系统先运行

```shell
javac -h . NativeSum.java
```

当前目录会多出 `NativeSum.class` 和 `NativeSum.h`。前者交给 JVM，后者提供 C 函数声明。打开头文件，找到 `Java_NativeSum_add`。每次改变包名、类名、方法签名后都要重新生成头文件，同步 C 实现并重新编译动态库。

## 3. 对照头文件理解 C 实现

[sum.c](jni/sum.c) 的完整内容如下。

```c
#include "NativeSum.h"

JNIEXPORT jlong JNICALL Java_NativeSum_add(JNIEnv *env, jclass cls, jint a, jint b) {
    return (jlong) a + b;
}
```

| 部分 | 含义 |
| --- | --- |
| `JNIEXPORT` 与 `JNICALL` | 使用 JNI 提供的导出及调用约定宏 |
| `Java_NativeSum_add` | JVM 查找的函数名，直接采用生成的声明 |
| `JNIEnv *env` | 当前线程访问 JNI 功能的入口，例如创建 Java 字符串 |
| `jclass cls` | 当前静态方法所属的类，实例方法此处接收 `jobject` |
| `jint a, jint b` | Java 传入的两个 32 位有符号整数 |
| `jlong` | 返回给 Java long 的 64 位有符号整数 |

先把 a 提升为 64 位再相加，这样 `2147483647 + 1` 也能正确计算。如果写成 `(jlong)(a + b)`，加法已先按原类型发生，在常见平台上 C 有符号整数溢出会导致未定义行为。

## 4. 编译动态库，三选一

Windows PowerShell + MinGW-w64

```powershell
gcc -shared -I"$env:JAVA_HOME/include" -I"$env:JAVA_HOME/include/win32" sum.c -o sum.dll
```

Linux Bash，使用系统路径中的 javac 推导 JDK 根目录

```bash
export JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"
gcc -shared -fPIC -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" sum.c -o libsum.so
```

macOS 终端

```bash
export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
clang -dynamiclib -fPIC -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/darwin" sum.c -o libsum.dylib
```

`-I` 增加头文件搜索目录。第一个目录包含 `jni.h`，第二个包含各平台的 `jni_md.h`。`-shared` 或 `-dynamiclib` 生成动态库，`-fPIC` 生成位置无关代码，`-o` 指定输出文件。

## 5. 加载并验证

所有系统在同一目录执行

```shell
java "-Djava.library.path=." NativeSum
```

预期输出

```text
42
2147483648
```

`.` 表示当前工作目录。JVM 在这里查找库。IDE 里把 `-Djava.library.path=动态库所在目录的绝对路径` 填入 VM options。部署时应使用受控的库目录，仅加载可信二进制文件。

## 6. 已有 DLL 怎么办

先查看库提供的头文件。假设厂商只导出 `int max_int(int a, int b)`，它缺少 JNI 要求的参数和导出名。可以在 Java 声明 `native int max(int a, int b)`，由生成的 JNI 函数在内部调用 `max_int(a, b)`。编译时引入厂商头文件并按其说明链接库，运行时确保系统能找到依赖库。仅复制 DLL 并把 Java 方法改成同名通常无法直接调用。

若主要是映射已有 C 接口，也可以了解 JNA（第三方依赖）或 JDK 22 正式提供的 [Foreign Function & Memory API](https://openjdk.org/jeps/454)。本节用 JNI 适配 JDK 17。扩展到字符串、数组时要按 JNI 约定获取和释放资源，不能直接把 Java 对象当作 C 指针。

继续学习 [JNA](07-JNA.md)、[FFM](11-FFM.md) 和 [三种方案的性能实测](12-NativeComparison.md)。

参考 [javac 的 -h 参数](https://docs.oracle.com/en/java/javase/17/docs/specs/man/javac.html) 与 [JNI 类型表](https://docs.oracle.com/en/java/javase/17/docs/specs/jni/types.html)。
