[目录](README.md) · 上一篇 [HTTP](05-HTTP.md)

# 06 现场排错与综合练习

## 1. 先缩小范围

脚本调用按这个顺序排查。先在同一目录手工执行脚本，再确认 Java 启动的程序路径与参数，然后看退出码和 stderr，最后检查 stdout 格式。可以临时在 Java 中输出 `Path.of("").toAbsolutePath()` 确认工作目录。记录参数时记得隐藏敏感值。

| 现象 | 先检查哪里 | 处理方法 |
| --- | --- | --- |
| 找不到 java 或 javac | JDK 安装与 PATH | PowerShell 运行 `Get-Command java,javac`，核对安装目录 |
| `Cannot run program` | 可执行文件 | 用 `Get-Command python,node` 或 `command -v python3 node` 定位，必要时用绝对路径 |
| `can't open file` 或 `Cannot find module ...count.js` | 工作目录 | 进入 scripts，再执行 README 中的命令 |
| `exit=2 expected non-empty text` | 脚本主动拒绝输入 | 检查是否传入了空字符串 |
| `NumberFormatException` | stdout | 移除多余的提示文字，日志写到 stderr |
| `Timeout after 5 seconds` | 子进程状态 | 排查未关闭的 stdin、阻塞的任务或未释放的资源 |
| `jni.h: No such file` | 第一个 -I 目录 | 核对 JAVA_HOME/include |
| `jni_md.h: No such file` | 第二个 -I 目录 | 核对 win32、linux 或 darwin 子目录 |
| `no sum in java.library.path` | 库名及目录 | 在 jni 目录确认生成的文件名，JVM 参数写在类名之前 |
| `UnsatisfiedLinkError` 指向 add 方法 | 导出函数名或签名 | 重新运行 javac -h，比较头文件并重新编译 C |
| 库存在却提示无法加载 | 架构或间接依赖 | 核对 JVM 与编译目标，检查该动态库依赖的其他库 |
| `Address already in use` | 服务端口 | 检查是否重复启动，或同时修改客户端和服务端的端口 |
| `ConnectException` | 服务是否在线 | 确认终端 A 仍在运行，主机和端口一致 |
| `HTTP 400` | 服务端收到的内容 | 检查输入、字节长度和编码 |

## 2. 有意制造三次失败

在 `scripts` 目录做实验。每次只改一处，验证后恢复原代码，避免几个错误混在一起。

1. **少传一个参数。** 运行 `java Call.java py`。Java 输出 Usage，说明还没走到启动 Python 的阶段。再执行 `python count.py`，比较脚本自己的报错。
2. **让脚本输出日志。** 在 count.py 最后一个 print 前按原缩进插入 `print("start")`，执行 `java Call.java py "abc"`。虽然 Python 成功退出，Java 仍会解析失败。改为 `print("start", file=sys.stderr)` 后应能同时看到日志和结果。
3. **让脚本慢下来。** 在 count.py 顶部增加一行 `import time`，再在最后打印前按原缩进增加 `time.sleep(8)`。重新运行命令，观察 Java 在等待约 5 秒后报超时。移除这两行再验证正常结果。

## 3. 综合练习与参考思路

### 练习 A 让两个脚本忽略普通空格

输入 `"a b  c"`，两端都应返回 3。先想好规则，普通空格以外的制表符仍需计数。

- Python 把函数体改成 `return len(text.replace(" ", ""))`。
- JavaScript 改成 `return Array.from(text.split(" ").join("")).length;`。
- Java 参数和返回类型都不变。再测 `"   "`，预期输出 `count = 0`。此时进程退出码和结果恰好都是 0，含义各自独立。

### 练习 B 给 C 增加乘法

在 NativeSum 类增加 `public static native long multiply(int a, int b);`，在 main 中打印 `multiply(50000, 50000)`。用 `javac -h . NativeSum.java` 重新生成声明，再在 sum.c 末尾加入

```c
JNIEXPORT jlong JNICALL Java_NativeSum_multiply(JNIEnv *env, jclass cls, jint a, jint b) {
    return (jlong) a * b;
}
```

按 [JNI 篇](04-JNI.md) 重新编译并运行，第三行应为 `2500000000`。如果只重新编译 Java，旧动态库没有新增的函数。

### 练习 C 选一个适合的调用方式

- 每晚对一千条文本生成一次报告。可参考 [Batch.java](scripts/Batch.java)，一次传一批，避免重复启动解释器。
- 每个请求都要用同一个加载耗时较长的模型。参考 [HTTP 篇](05-HTTP.md)，在服务进程初始化时加载模型。
- 已经有一个导出 C 函数的本地库，需要在同一 JVM 中调用。参考 [JNI 篇](04-JNI.md)，先拿到头文件，确认参数、返回类型、内存所有权和平台依赖。

完成后试着用一句话回答每个方案中的三个问题。谁启动程序？数据从哪里进出？如何确认这次调用成功？
