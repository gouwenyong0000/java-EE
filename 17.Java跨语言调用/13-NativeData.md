[目录](README.md) · 前置 [JNI](04-JNI.md) / [JNA](07-JNA.md) / [FFM](11-FFM.md) · 下一篇 [C 回调 Java](14-Callback.md)

# 13 用 JNI、JNA、FFM 传递字符串、数组、结构体和指针

手里有一份 C 头文件，怎么判断 Java 应该传什么？先把每个参数标成**输入、输出或输入兼输出**，再明确长度单位、内存由谁分配、何时可以释放。单看一个星号，无法判断指针指向的是字符串、一个整数、数组还是某个对象。

本章让三套 Java 代码调用同一份 [lab.c](interop/lab.c)，执行同一组 [测试](interop/Lab.java)。先跑通一种，再按小节横向比较。所有接口都是同步调用，C 返回后不再保存 Java 传入的地址。

## 1. 先跑通，再看代码

从本专题 README 所在目录打开终端。Windows 需要 MinGW-w64 GCC，Linux 需要 GCC，macOS 使用 Clang。一次跑完三种方案需要 JDK 22+。只运行 JNI 或 JNA 可以用 JDK 17。仅 JNA 需要第三方依赖，脚本会复用 [第 07 篇的 pom.xml](jna/pom.xml)，缺少 JNA 5.16.0 时调用 Maven 下载。

**Windows PowerShell**　把 JDK 目录改成自己的实际路径。

```powershell
$jdk = 'D:/Java/SDK/jdk25'
& "$jdk/bin/javac" -version
gcc -dumpmachine
./interop/run.ps1 -Jdk $jdk
```

只跑一套可选下面任意一条。省略 -Jdk 时脚本使用 JAVA_HOME。

```powershell
./interop/run.ps1 -Jdk $jdk -Mode jni
./interop/run.ps1 -Jdk $jdk -Mode jna
./interop/run.ps1 -Jdk $jdk -Mode ffm
```

**Linux 或 macOS**　将 JAVA_HOME 设为完整 JDK 根目录。默认跑三种，也可在命令末尾加 jni、jna 或 ffm。

```bash
"$JAVA_HOME/bin/javac" -version
bash interop/run.sh
```

**预期输出**　下方为 JNI 的一组结果。另两组只有最后一行分别变成 JnaLab PASS 和 FfmLab PASS。脚本遇到编译或测试错误会停止。

```text
UTF-8 bytes = 14
array = [34, -2, 10]
point = Point[x=-7, y=-2.5]
box = 42
callback = 12
callback error handled after 2 calls
JniLab PASS
```

### 每个文件负责什么

| 文件 | 建议阅读顺序 |
| --- | --- |
| [lab.h](interop/lab.h) 和 [lab.c](interop/lab.c) | 先看函数声明，再看 C 端会读写哪些数据 |
| [Lab.java](interop/Lab.java) | 共用的 Java 接口、UTF-8 编解码、断言和回调异常处理 |
| [JniLab.java](interop/JniLab.java) 与 [adapter.c](interop/adapter.c) | 对照 native 方法和 C 适配函数 |
| [JnaLab.java](interop/JnaLab.java) | 看 Api 接口怎样映射 C 类型 |
| [FfmLab.java](interop/FfmLab.java) | 看布局、内存段、函数句柄如何组合 |
| [run.ps1](interop/run.ps1) 与 [run.sh](interop/run.sh) | 查看完整编译、链接、加载命令 |

脚本先切到 interop，生成文件都在其 target 目录下。JNI 用 javac -h 生成 JniLab.h，再把 adapter.c 和 lab.c 一起编成 labjni。JNA 与 FFM 只需要 lab.c 生成的 lab 动态库。若从 IDE 启动，工作目录选 interop，提前生成相应动态库，JNA 加入对应 JAR，JVM 参数填 `--enable-native-access=ALL-UNNAMED`。

## 2. 看懂指针的四种用途

| 头文件中的声明 | 例子 | 读写约定 |
| --- | --- | --- |
| const char *name | 一段以零结尾的 UTF-8 文本 | C 只读，到第一个零字节结束 |
| int32_t *items, int32_t count | 连续的整数数组 | C 读写 count 个元素 |
| Point *point | 一个结构体的地址 | C 原地修改字段 |
| const Box *box, int32_t *out | 只读句柄和一个输出位置 | C 通过 box 找数据，把结果写到 *out |

`const` 限制通过该指针对内容的写入，不说明地址的有效期限。`T *` 只表示指向 T 的地址。长度、可否传 NULL、是否转移所有权，要看函数契约。

## 3. 字符串：Java 传名字，C 返回问候语

```c
int32_t greet(const char *name, char *out, int32_t capacity);
```

调用者提供输入和输出缓冲区。成功返回写入的 UTF-8 字节数，不含末尾零字节。空间不足返回 -1。C 先验证容量，再复制前缀和名字，最后连同结尾的零一起复制。输入与输出是两块独立内存。

### 字符、字节和结束符

以“你好😀”为例。Java 的 String.length() 是 4，码点数是 3，UTF-8 编码后占 3 + 3 + 4 = 10 字节。前缀 `Hi, ` 占 4 字节。因此输出是 14 字节文本，缓冲区至少要 **15 字节**。

```text
输入    你(3) 好(3) 😀(4) 00(1)
输出    H i , 空格  你(3) 好(3) 😀(4) 00(1)
        └── 4 ──┘ └───── 10 ─────┘ 结束符
```

三种实现共用 Lab.greet。以下是关键步骤，完整代码还检查输入中的零字符、返回长度和结尾零。

```java
byte[] input = name.getBytes(UTF_8);
byte[] output = new byte[Math.addExact(input.length, 5)];
int n = greetBytes(Arrays.copyOf(input, input.length + 1), output);
if (n < 0) throw new IllegalStateException("buffer too small");
return new String(output, 0, n, UTF_8);
```

`Arrays.copyOf` 新增的字节默认是 0。返回 Java 时只解码有效区间，避免把结尾零和未使用空间也读进来。名字含有 U+0000 时直接拒绝，避免 C 的 strlen 提前停止。必须保留内嵌零时，应把 C 接口改成“指针 + 明确字节长度”，按二进制数据处理。

### 三条传输路径

| 方式 | 输入怎么交给 C | 输出怎么拿回来 |
| --- | --- | --- |
| JNI | GetByteArrayElements 获取输入字节，调用 greet | 输出用 ReleaseByteArrayElements 的模式 0 提交，输入只读用 JNI_ABORT |
| JNA | 接口声明 `int greet(byte[] name, byte[] out, int capacity)` | JNA 处理基本类型数组的传入与回写，Java 按返回长度解码 |
| FFM | allocateFrom(JAVA_BYTE, name) 分配并复制，输出用 allocate | 返回后把原生段复制到 MemorySegment.ofArray(out)，再关闭 Arena |

**为什么 JNI 不直接用 GetStringUTFChars？** JNI 的 GetStringUTFChars 和 NewStringUTF 使用 Modified UTF-8。它对零字符和补充平面字符的编码与标准 UTF-8 有差异。比如本例的笑脸在标准 UTF-8 中是 4 字节，在 Modified UTF-8 中由代理项分别编码，占 6 字节。第三方库要求标准 UTF-8 时，显式使用字节数组更容易对齐协议。

JNA 也支持 String 映射，但要明确编码和缓冲区是否可写。FFM 对普通零结尾 UTF-8 输入可以直接 `arena.allocateFrom(name)`，已知有终止符且段大小足够时可用 `segment.getString(0)`。本实验统一使用 byte[]，便于检查三条路径是否传递了完全相同的字节。

## 4. 数组：C 原地反转，Java 读回结果

```c
void reverse_items(int32_t *items, int32_t count);
```

Java 输入 [10, -2, 34]。C 交换首尾两个元素，结果应直接出现在原来的 Java 数组中。count 是 **3 个元素**，这组数据占 12 字节。传 12 会让 C 越界。三套适配代码对长度不足 2 的数组直接返回。

### JNI 显式提交修改

```c
jint *data = (*env)->GetIntArrayElements(env, items, NULL);
if (!data) return;
reverse_items((int32_t *)data, n);
(*env)->ReleaseIntArrayElements(env, items, data, 0);
```

n 来自 GetArrayLength。JVM 可以返回直接地址或副本。模式 0 让 JVM 在有副本时写回并释放资源。JNI_ABORT 会丢弃副本的变化，但不能撤销对直接地址已经发生的写入，所以不能依靠它实现回滚。需要明确控制部分复制时，可考虑 GetIntArrayRegion 和 SetIntArrayRegion。

### JNA 用基本类型数组

```java
void reverse_items(int[] data, int count);  // Api 接口
// Java 包装方法中调用
api.reverse_items(items, items.length);
```

普通基本类型数组适合这种同步、短期的读写。C 不应保留收到的临时地址。若需要在多次调用之间保留数据，可改为由 JNA Memory 管理的显式原生缓冲区，同时约定何时停止访问。

### FFM 要区分视图和副本

```java
try (Arena temp = Arena.ofConfined()) {
    MemorySegment data = temp.allocateFrom(JAVA_INT, items);
    reverse.invokeExact(data, items.length);
    MemorySegment.ofArray(items).copyFrom(data);
}
```

第一行分配的原生段有一份独立副本。最后一行的 ofArray 创建原 Java 数组的堆内视图，copyFrom 才真正把结果写回。试着临时注释掉 copyFrom，运行 FFM 测试，数组断言会失败。恢复后再次运行。已有数据长期存在堆外时，可直接使用原生段，减少往返复制，参见 [性能实验](12-NativeComparison.md)。

## 5. 结构体：字段顺序、对齐与读写

```c
typedef struct { int32_t x; double y; } Point;
void swap_sign(Point *point);
```

C 把两个坐标变号。传入 (7, 2.5)，期望得到 (-7, -2.5)。最小的 32 位有符号整数没有可表示的相反数，本例约定该值保持不变并单独测试。Java 端使用不可变的 record Point，调用后构造新记录返回。

本机 ABI 下，double 需要按 8 字节对齐。C 编译器在 x 后面插入 4 字节空隙。

| 偏移 | 0～3 | 4～7 | 8～15 |
| --- | --- | --- | --- |
| 内容 | x | 填充 | y |
| 字节数 | 4 | 4 | 8 |

合计是 16 字节。换编译器、平台或打包设置后布局可能改变。示例从 C 导出 point_size 和 point_y_offset，分别返回 sizeof(Point) 和 offsetof(Point, y)。JNA 与 FFM 在传递结构体之前先核对这两个数值。

**JNI**　Java 对象引用不能强制转成 Point 指针。adapter.c 通过 GetMethodID 查找 record 的 x() 和 y()，调用 CallIntMethod、CallDoubleMethod 取值，在 C 栈上构造 Point。调用 swap_sign(&p) 后再通过 NewObject 调用 Java 构造器。签名 `(ID)V` 表示接收 int 和 double 的构造器。实际内存布局由 C 编译器处理。

**JNA**　通过 Structure 表达字段。字段名和顺序必须与 C 的逻辑布局对应。

```java
@Structure.FieldOrder({"x", "y"})
public static class NativePoint extends Structure {
    public int x;
    public double y;
    int offsetY() { return fieldOffset("y"); }
}
```

本例将普通 Structure 作为函数参数，按指针传递，默认在调用前写入字段、调用后读回修改。若真实 C 函数声明是 `void f(Point p)`，参数按值传递，JNA 应使用 Structure.ByValue。按值修改的是副本，不能期待原对象自动改变。

**FFM**　显式声明对齐空隙，再按字段名取得 y 的偏移。

```java
StructLayout layout = MemoryLayout.structLayout(
    JAVA_INT.withName("x"), MemoryLayout.paddingLayout(4), JAVA_DOUBLE.withName("y"));
long y = layout.byteOffset(MemoryLayout.PathElement.groupElement("y"));
MemorySegment p = temp.allocate(layout);
p.set(JAVA_INT, 0, 7);
p.set(JAVA_DOUBLE, y, 2.5);
change.invokeExact(p);
double result = p.get(JAVA_DOUBLE, y);
```

这里 paddingLayout 的单位为字节。函数接收 Point*，描述符使用 ADDRESS。若函数按值接收 Point，则参数布局应使用结构体布局本身。两者即使 Java 一侧都用 MemorySegment 表达，ABI 传参方式也不同。

## 6. 指针：谁分配，谁负责释放

```c
typedef struct Box Box;
Box *box_new(int32_t value);
int32_t box_read(const Box *box, int32_t *out);
void box_free(Box *box);
```

Box 是不透明句柄。头文件只告诉你它是一个类型，内部字段定义留在 lab.c。Java 只需要保存地址并交还给对应函数。box_new 通过 malloc 分配，失败返回 NULL。box_read 用返回值报告状态，成功时把真正的数据写到 out。这样即使保存的业务值为 -1，也能和失败状态区分。最后一次使用后调用一次 box_free。

| 操作 | JNI | JNA | FFM |
| --- | --- | --- | --- |
| 保存句柄 | C 中的 Box * | Pointer | ADDRESS 返回的 MemorySegment |
| 判断空地址 | C 中检查 NULL，本例由 box_read 检查 | box == null | box.equals(MemorySegment.NULL) |
| 提供一个 int 输出位置 | 栈上 int32_t result，传 &result | IntByReference | temp.allocate(JAVA_INT) |
| 读取结果 | 取 result 返回 | out.getValue() | out.get(JAVA_INT, 0) |
| 释放 Box | C 适配层统一调用 box_free | finally 调用 api.box_free | finally 调用 free.invokeExact |

以 JNA 为例，按下面的结构把创建和释放放在同一作用域。

```java
Pointer box = api.box_new(value);
if (box == null) throw new IllegalStateException("box_new failed");
try {
    IntByReference out = new IntByReference();
    Lab.check(api.box_read(box, out) == 0);
    return out.getValue();
} finally {
    api.box_free(box);
}
```

FFM 代码里同时存在两个所有者。Arena 管理 Java 申请的 out，C 库管理 box_new 返回的 Box。关闭 Arena 不会调用 box_free。默认 ADDRESS 返回的段通常只有地址、可访问大小为 0；本例只转交地址，无需猜测 Box 大小或强行扩大可访问范围。

### 写代码前的检查清单

1. 编码是标准 UTF-8、Modified UTF-8 还是其他格式？长度是否包含结尾零？
2. 数组长度是元素个数还是字节数？C 端修改后需要复制回来吗？
3. 结构体按值还是按指针传入？大小、对齐和字段偏移是否与 C 匹配？
4. 指针是借用还是交给调用者持有？失败返回什么？最后用哪个函数释放？
5. C 会不会保存地址或在另一个线程继续访问？若会，局部变量的生命周期通常不够。

下一篇 [C 如何回调 Java 方法](14-Callback.md) 使用同一个实验，重点解释函数指针、回调参数和异常处理。进一步阅读 [JNI 函数规范](https://docs.oracle.com/en/java/javase/25/docs/specs/jni/functions.html)、[JNA 类型映射](https://github.com/java-native-access/jna/blob/master/www/Mappings.md) 和 [MemorySegment](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/foreign/MemorySegment.html)。
