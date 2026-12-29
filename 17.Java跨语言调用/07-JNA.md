[目录](README.md) · 对照 [JNI](04-JNI.md) · 下一篇 [Jep](08-Jep.md)

# 07 用 JNA 直接调用 C 动态库

假设设备厂商提供一个 DLL 和一份 C 头文件。你能读懂函数声明，但无法修改厂商源码。JNA（Java Native Access）允许你在 Java 接口中描述这些函数，由它处理动态库加载、查找符号和参数转换。底层仍有原生代码，使用者通常无须编写 JNI 适配函数。

本实验用 [calc.c](jna/calc.c) 模拟厂商提供的库，前两组输入与 JNI 篇一致，第三组演示数组传递。

## 1. 先运行

在专题根目录打开终端，检查 `mvn -v`。应显示 Maven 和 JDK 17。还没有 Maven 可参考 [安装说明](https://maven.apache.org/install.html)。进入目录并下载 [pom.xml](jna/pom.xml) 中的 JNA 5.16.0。

```shell
cd jna
mvn org.apache.maven.plugins:maven-dependency-plugin:3.3.0:copy-dependencies
```

看到 BUILD SUCCESS 后，检查 `target/dependency` 下有 `jna-5.16.0.jar`。本专题用 Maven 管理依赖，用 Java 源文件模式直接启动，命令要在有 pom.xml 的目录运行。

按平台选择一条编译命令。已拿到匹配的二进制库时可以跳过编译，但函数名、参数和路径必须与示例一致。

| 平台 | 命令 |
| --- | --- |
| Windows PowerShell，MinGW-w64 | `gcc -shared -o target/calc.dll calc.c` |
| Linux | `gcc -shared -fPIC -o target/libcalc.so calc.c` |
| macOS | `clang -dynamiclib -o target/libcalc.dylib calc.c` |

在同一目录运行 [JnaDemo.java](jna/JnaDemo.java)。

```shell
java -cp "target/dependency/*" JnaDemo.java
```

```text
42
2147483648
42
```

第一行是 20 + 22，第二行是 2147483647 + 1，第三行是 10 − 2 + 34。这里有两个独立的加载步骤。Java 从 classpath 找到 JNA 的 JAR，JNA 再从磁盘加载你编译的动态库。仅完成其中一步无法运行。

## 2. 怎么从 C 声明写出 Java 接口

```c
API int64_t add(int32_t a, int32_t b);
API int64_t sum_array(const int32_t *items, int32_t size);
```

`API` 是本例定义的宏，在 Windows 展开为 `__declspec(dllexport)`，让函数可以从 DLL 外部访问。这里使用普通 C 函数名，C 文件不需要包含 jni.h。

```java
public interface Calc extends Library {
    long add(int a, int b);
    long sum_array(int[] items, int size);
}
```

| C 接口 | JNA 侧 | 需要核对的细节 |
| --- | --- | --- |
| int32_t | int | 32 位有符号 |
| int64_t | long | 64 位有符号 |
| C long | NativeLong | 宽度因平台而异，尤其要区分 Windows 和 64 位 Linux |
| double | double | 双精度浮点数 |
| const int32_t * | 本例用 int[] | 只在调用期间访问，长度另传 |
| void * | Pointer | 先查谁分配、何时释放、能否为空 |
| const char * | 若为以零结尾的文本可用 String | 必须明确字符编码及指针生命周期 |

接口继承 `Library`。默认按方法名查找导出符号，所以 `sum_array` 保留了下划线。若库使用其他调用约定，例如 32 位 Windows 的 stdcall，需核对厂商说明并选择相应映射。若是 C++，先确认是否有稳定的 C 接口，名称修饰和 C++ 类布局都可能影响调用。

## 3. 加载与调用究竟发生了什么

```java
Path library = Path.of("target", System.mapLibraryName("calc")).toRealPath();
Calc calc = Native.load(library.toString(), Calc.class);
long answer = calc.add(20, 22);
```

1. `mapLibraryName` 按操作系统拼出库文件名。`toRealPath` 检查文件存在并取得真实路径。
2. `Native.load` 返回实现 Calc 接口的代理对象。首次调用方法时，JNA 根据方法声明查找函数并按映射传参。
3. C 先执行 `(int64_t)a + b`，将结果交回 Java 的 long。若返回类型写成 int，第二组测试就可能暴露截断问题。

**数组为什么要额外传长度？** C 接收的是首元素地址，无法从地址推导出 Java 数组长度。包装方法 `sum` 使用 `items.length` 并单独处理空数组。不要让外部调用者任意指定长度，也不要让 C 保存这个临时地址供下次使用。越界读取可能直接令 JVM 崩溃。大量数据时，优先评估一次整批传入和多次逐项传入的耗时差异。

## 4. 常见错误与练习

| 现象 | 排查顺序 |
| --- | --- |
| package com.sun.jna does not exist | 检查 Maven 下载结果、当前目录和 -cp 参数 |
| NoSuchFileException | 检查 target 下库文件名与当前系统是否匹配 |
| Unable to load library | 确认 JVM、动态库位数和 CPU 架构一致，检查间接依赖 |
| Error looking up function | 用 `objdump -p target/calc.dll` 查看导出名，核对大小写、导出宏和调用约定 |

练习时给 C 增加 `API int64_t multiply(int32_t a, int32_t b) { return (int64_t)a * b; }`，接口增加 `long multiply(int a, int b);`。重新编译库，在 main 中调用 `calc.multiply(50000, 50000)` 应得到 2500000000。对照 [JNI 乘法练习](06-Practice.md)，观察两种方式分别需要维护哪些文件。

**选型建议**　已有稳定 C 接口、希望减少适配代码时优先试 JNA。需要大量操作 Java 对象、自定义内存布局或对转换成本有严格要求时，考虑 JNI 并用真实输入测量。两者都与 JVM 共享进程，原生库不稳定时应考虑把它放在独立进程中。

继续用同一份 calc.c 练习 [FFM 调用 C](11-FFM.md)，或查看 [三种方案的性能实测](12-NativeComparison.md)。扩展阅读 [JNA 官方入门](https://github.com/java-native-access/jna/blob/master/www/GettingStarted.md)。
