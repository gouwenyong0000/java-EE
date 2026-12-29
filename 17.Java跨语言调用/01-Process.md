[目录](README.md) · 下一篇 [Python](02-Python.md)

# 01 从一次命令行调用看懂 ProcessBuilder

## 1. 把终端命令翻译成 Java

进程是操作系统中正在运行的一个程序实例。执行 `java Call.java py "你好 Java"` 时，Java 是父进程。它再启动一个 Python 子进程。两者有独立的内存，所以 Python 函数里的 `return 7` 只能返回给 Python 调用者。要把结果交给 Java，还需要约定传输方式。

打开 [Call.java](scripts/Call.java)，先把其中的 Python 分支想象成下面这三行。在 `scripts` 目录用 `jshell` 可以逐行试验。

```java
var builder = new ProcessBuilder("python", "-X", "utf8", "count.py", "你好 Java");
var child = builder.inheritIO().start();
System.out.println("exit = " + child.waitFor());
```

终端会出现脚本打印的 `7` 和 Java 打印的 `exit = 0`。用 `/exit` 退出 JShell。这里的 `inheritIO()` 让脚本直接使用当前终端，适合确认命令能跑。真正要拿到整数做计算时，改用配套程序里的输出重定向。

- 构造器收集命令和参数，`start()` 才真正启动程序。
- 第一个元素是程序名或可执行文件路径。每个参数单独占一个元素，包括含空格的路径。Java 字符串内无需再加一层命令行引号。
- 默认工作目录沿用父进程。要切换目录，可在启动前调用 `builder.directory(new java.io.File("scripts"))`，前提是父进程从专题根目录启动。
- `waitFor()` 阻塞当前线程直到子进程结束。退出码 0 表示本例执行成功。脚本计算得到的 7 走另一条通道。

## 2. 站在 Java 一侧看输入和输出

```text
Java                              Python / Node
命令行参数  -------------------->  argv
getOutputStream()  ------------>  stdin   标准输入
getInputStream()   <------------  stdout  标准输出
getErrorStream()   <------------  stderr  标准错误
exitValue()        <------------  进程结束时的退出码
```

初学者容易把两个流弄反。记住 Java 要“写给”对方，就取输出流。Java 要“读回”结果，就取输入流。调用 `redirectOutput` 后，标准输出已经写到指定文件，直接读文件即可。

本例的协议很小。输入是一段非空文本，成功时 stdout 只有一个十进制整数，失败时 stderr 写原因并以 2 退出。两端使用 UTF-8 读写结果。调试日志混进 stdout 会让 `Integer.parseInt` 解析失败。

## 3. 跟着源码走一次

| [Call.java](scripts/Call.java) 中的操作 | 解决的问题 |
| --- | --- |
| `switch (args[0])` | 只允许选择预先写好的命令，用户文字放在独立参数中 |
| `Files.createTempDirectory` | 每次调用有自己的结果文件，避免并发时互相覆盖 |
| `redirectOutput` 和 `redirectError` | 分开保存结果和日志，子进程可以持续写入 |
| `child.getOutputStream().close()` | 本例没有输入数据要写，明确发送输入结束信号 |
| `waitFor(5, TimeUnit.SECONDS)` | 返回 true 才读取退出码，false 表示等待超时 |
| `exitValue()` 与 `readString` | 先判断执行是否成功，再解析结果，`strip()` 去掉换行 |
| 两层 `finally` | 异常时终止仍存活的直接子进程，最后清理临时文件 |

为什么不用先等待、再读两个管道？操作系统给管道的缓存有限。假如脚本打印大量日志，管道写满后脚本等待 Java 读取，Java 又等待脚本退出，双方就卡住了。这里用临时文件换取简单性。若要实时查看进度，可让两个任务同时读取 stdout 和 stderr，再等待进程和读取任务结束。

示例适用于可信、输出很小的脚本。临时文件会占用磁盘，`readString` 会把整个文件读进内存。真实系统要限制并发、输入和输出大小。5 秒只限制等待阶段，清理也需要时间，杀掉直接子进程也不保证它启动的孙进程结束。

## 4. 如何传复杂数据

| 数据 | 建议 | 双方需要约定 |
| --- | --- | --- |
| 短名称、编号 | 单独命令行参数 | 顺序、空值、数字范围 |
| 多行文本或 JSON | stdin 写入，stdout 返回 | 编码、字段、结束标记 |
| 大文件或图片 | 传受控文件路径 | 路径权限、格式、谁负责删除 |
| 多次持续请求 | [HTTP](05-HTTP.md) | 地址、方法、请求体、响应码 |

避免把口令等敏感内容放在可被查看的命令行中。固定可执行程序和脚本路径，避免把外部输入拼接到 `cmd /c` 或 `sh -c`。独立参数仍可能被目标程序当作选项，按目标程序的规则校验。

进一步阅读 [JDK 17 Process](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/Process.html) 和 [ProcessBuilder](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/ProcessBuilder.html)。
