[目录](README.md) · 对照 [JNI](04-JNI.md) / [JNA](07-JNA.md) · 下一篇 [三种方式实测](12-NativeComparison.md)

# 11 用 FFM API 调用 C 函数

假设已经拿到一个计算库，头文件里有两个函数。第一个把两个整数相加，第二个接收一个指针和元素个数。如何在 Java 中直接调用它们，又能在用完后及时释放内存？

Project Panama 的 Foreign Function & Memory API（FFM）把这两件事放进了 JDK。**Foreign Function** 负责按本机调用约定调用外部函数，**Foreign Memory** 负责描述和管理 Java 堆以外的内存。本篇只需要 JDK 和 C 编译器，没有 Maven 依赖，也不用写 JNI 包装函数。

## 1. 先选对 JDK

FFM 在 [JDK 22 正式定版](https://openjdk.org/jeps/454)，包名为 `java.lang.foreign`。本篇使用 JDK 22 正式 API，实测环境为 Windows x64、OpenJDK 25.0.1 和 MinGW-w64 GCC 8.1。前面章节使用的 JDK 17 无法直接编译本例。JDK 21 的预览版也有 API 差异。

使用 IDE 时把这个示例的模块 SDK 和语言级别调整到 22 或更高。终端里要同时检查 java 和 javac。下面只给本次命令指定 JDK，不要求修改全局 PATH。若还没有合适版本，可以从 [OpenJDK](https://jdk.java.net/) 获取。

## 2. 从零跑通

示例复用第 07 篇的 [calc.c](jna/calc.c)，Java 端是 [FfmDemo.java](ffm/FfmDemo.java)。从本专题 README 所在目录打开终端。**不必先做 JNA 实验。**

### Windows PowerShell

把第一行改成自己的 JDK 根目录。已配置好新版 JAVA_HOME 时可以写 `$jdk = $env:JAVA_HOME`。

```powershell
$jdk = 'D:/Java/SDK/jdk25'
& "$jdk/bin/java" -version
& "$jdk/bin/javac" -version
gcc -dumpmachine
cd ffm
New-Item -ItemType Directory -Force target | Out-Null
gcc -O3 -shared ../jna/calc.c -o target/calc.dll
& "$jdk/bin/javac" --release 22 -d target FfmDemo.java
& "$jdk/bin/java" --enable-native-access=ALL-UNNAMED -cp target FfmDemo
```

### Linux 或 macOS

确认 PATH 中的 java 和 javac 都来自 JDK 22 或以上。两条 C 编译命令按平台选一条。

```bash
cd ffm
mkdir -p target
# Linux
gcc -O3 -shared -fPIC ../jna/calc.c -o target/libcalc.so
# macOS 用下面这条代替上一条
# clang -O3 -dynamiclib ../jna/calc.c -o target/libcalc.dylib
javac --release 22 -d target FfmDemo.java
java --enable-native-access=ALL-UNNAMED -cp target FfmDemo
```

### 对照输出

| 输出 | 输入 | 验证点 |
| --- | --- | --- |
| 42 | 20 和 22 | 成功找到并调用 add |
| 2147483648 | Integer.MAX_VALUE 和 1 | C 在相加前提升到 64 位，Java 按 long 接收 |
| 42 | [10, -2, 34] | 指针、负数和数组长度传递正确 |
| 0 | 空数组 | Java 端直接返回，避免让 C 处理无元素的地址 |

这里的 `--release 22` 让较新的 javac 按 JDK 22 的标准 API 编译。`-cp target` 用于寻找 class 文件，动态库路径由示例代码自行解析。

`--enable-native-access=ALL-UNNAMED` 允许类路径上的未命名模块执行受限原生操作。使用命名模块时应写具体模块名，例如 `--enable-native-access=com.example.calc`。IDE 中放入 VM options。启用该选项并不会检查 C 签名是否正确。它和启用 Java 预览特性的选项无关。参见 [JEP 472](https://openjdk.org/jeps/472)。

## 3. 从 C 声明推导 Java 调用

先摘出两个声明，省略导出宏。

```c
int64_t add(int32_t a, int32_t b);
int64_t sum_array(const int32_t *items, int32_t size);
```

用 Java 调用已有 C 函数称为 downcall。反方向由 C 回调 Java 称为 upcall。本篇只需要 downcall。

```text
动态库路径 → SymbolLookup → 函数地址 ─┐
                                      ├─ Linker.downcallHandle → MethodHandle → invokeExact
C 函数声明 → FunctionDescriptor ──────┘
```

| Java 类型 | 负责什么 | 本例中的用法 |
| --- | --- | --- |
| Arena | 管理资源生命周期 | 一个管理动态库，另一个管理临时数组 |
| SymbolLookup | 按导出名查找函数或变量 | 按名字查找 add 与 sum_array |
| MemorySegment | 描述一段内存或一个地址 | 表示函数入口，也表示数组首地址 |
| ValueLayout | 描述单个值的大小、对齐和字节序等 | JAVA_INT、JAVA_LONG、ADDRESS |
| FunctionDescriptor | 记录返回值和各参数的布局 | 把 C 函数签名描述给链接器 |
| Linker | 按当前平台 ABI 组织调用 | nativeLinker 获取本机链接器 |
| MethodHandle | 类型明确、可重复执行的调用入口 | 用 invokeExact 传参并接收结果 |

### 第一步：加载库，找到函数地址

```java
Path library = Path.of("target", System.mapLibraryName("calc")).toRealPath();
SymbolLookup symbols = SymbolLookup.libraryLookup(library, lifetime);
MemorySegment address = symbols.find("add").orElseThrow();
```

这里的 lifetime 来自主方法里的 `Arena.ofConfined()`。库的加载生命周期与该 Arena 绑定。关闭后不要继续使用这个查找器或由它得到的函数地址。查找过程只按名称匹配，不能根据符号自动推断 C 参数类型。拿到第三方 DLL 时还要有匹配的头文件或准确的接口文档。

### 第二步：把 C 签名写成描述符

```java
FunctionDescriptor signature = FunctionDescriptor.of(JAVA_LONG, JAVA_INT, JAVA_INT);
MethodHandle add = Linker.nativeLinker().downcallHandle(address, signature);
```

`of` 的第一项永远是返回值，后面依次是入参。没有返回值时用 `ofVoid`。本例的常量来自静态导入 `java.lang.foreign.ValueLayout.*`。

| C 类型 | 布局 | invokeExact 需要的 Java 类型 |
| --- | --- | --- |
| int32_t | JAVA_INT | int |
| int64_t | JAVA_LONG | long |
| double | JAVA_DOUBLE | double |
| const int32_t * | ADDRESS | MemorySegment |

C 的 `long` 在不同平台宽度可能不同，不能看到 long 就机械地写 JAVA_LONG。本例刻意选用固定宽度整数。若头文件使用平台相关的 C 基本类型，应查阅 ABI 和 `Linker.nativeLinker().canonicalLayouts()`。

### 第三步：用精确类型调用

```java
long value = (long) add.invokeExact(20, 22);
```

两个参数是 int，返回值是 long。可以打印 `add.type()`，应看到 `(int,int)long`。这里的 `(long)` 告诉编译器调用点需要的返回类型。如果写成 `(int) add.invokeExact(20, 22)`，JVM 会以错误的返回类型匹配句柄，抛出 WrongMethodTypeException。若要缩小结果，先按 long 接收，再用 `Math.toIntExact` 检查范围。

`invokeExact` 声明可能抛出 Throwable，所以示例方法也声明 `throws Throwable`。业务项目可以把句柄封装在小型适配类中，向调用者提供类型清晰的方法。示例构造时绑定函数，循环调用时复用句柄。

## 4. 数组和指针怎样对应

```java
long sum(int[] items) throws Throwable {
    if (items.length == 0) return 0;
    try (Arena buffer = Arena.ofConfined()) {
        MemorySegment data = buffer.allocateFrom(JAVA_INT, items);
        return (long) sumArray.invokeExact(data, items.length);
    }
}
```

以 `{10, -2, 34}` 为例，`allocateFrom` 分配 12 字节的原生内存，把三个 int 复制进去。C 收到首地址和数量 3。**最后一个参数是元素个数，不能传字节数 12**，否则 C 循环会越界。

| 字节偏移 | 0～3 | 4～7 | 8～11 |
| --- | --- | --- | --- |
| C 访问 | items[0] | items[1] | items[2] |
| Java 读取 | data.getAtIndex(JAVA_INT, 0) | data.getAtIndex(JAVA_INT, 1) | data.getAtIndex(JAVA_INT, 2) |
| 值 | 10 | -2 | 34 |

`MemorySegment.ofArray(items)` 创建的是堆数组视图，不能直接替换这里普通 downcall 所需的原生地址。若 C 会写回结果，还要在关闭 Arena 前读取或复制修改后的数据。本例 C 接收 const 指针，只读不写。

## 5. 内存什么时候释放

- `Arena.ofConfined()` 适合单线程同步调用。创建线程负责访问和关闭。退出 try 代码块后释放关联资源。
- `Arena.ofShared()` 允许跨线程访问。需要保证所有调用结束后再关闭，同时确认 C 库本身支持并发访问。
- `Arena.ofAuto()` 由垃圾回收机制决定回收时机，不适合需要确定释放时间的资源。
- `Arena.global()` 生命周期覆盖整个 JVM，避免用它反复分配短期缓冲区。

如果 C 在函数返回后还保存指针，不能照搬本例的局部 try 块。应让 Arena 存活到 C 明确停止使用这段内存。C 库自己分配的内存通常还要调用库提供的释放函数。Java 对 MemorySegment 的边界检查不能约束 C 代码内部的指针运算。

## 6. 排错与练习

| 现象 | 处理方法 |
| --- | --- |
| release version 22 not supported | 检查实际执行的 javac 版本和 IDE 模块 SDK |
| UnsupportedClassVersionError | 运行时 JDK 太旧，检查 java 的完整路径 |
| NoSuchFileException | 检查当前目录为 ffm，库文件已生成在 target 中 |
| 找不到符号，orElseThrow 抛异常 | 检查函数拼写、导出宏、C++ 名称修饰 |
| WrongMethodTypeException | 打印句柄的 type，逐项核对返回类型和参数 |
| WrongThreadException 或已关闭的段访问异常 | 检查 Arena 的所属线程与关闭时机 |

**练习一**　在 sum 方法分配 data 后添加 `System.out.println(data.byteSize());`，观察三个 int 占用的字节数。然后改成四个元素，预期长度从 12 变成 16。

**练习二**　观察 [性能实验源码](ffm/bench/NativeBench.java) 中的 ffmSum 和 ffmCached。对于一组重复读取且不会变化的数据，尝试把分配和复制移动到循环外。若原 Java 数组随后修改，旧的堆外副本不会自动更新。

继续阅读 [JNI、JNA、FFM 性能实测与选型](12-NativeComparison.md)、[Linker API](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/foreign/Linker.html) 和 [Arena API](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/foreign/Arena.html)。
