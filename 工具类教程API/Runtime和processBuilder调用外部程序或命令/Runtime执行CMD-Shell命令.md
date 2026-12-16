# Java 调用外部程序与命令行：Runtime、ProcessBuilder 和 Commons Exec

先确定**谁解析参数**，再决定**输出交给谁**，最后约定**何时算任务成功**。例如，生成差异报告时，Java 负责传递文件路径，Beyond Compare 解析脚本，程序退出后还要校验新报告。

<a id="index"></a>

## 目录与模板索引

| 学习路线 | 章节 |
| --- | --- |
| 基础 API | [一、方式对比](#choice) · [二、Runtime](#runtime) · [三、ProcessBuilder](#builder) |
| 平台与封装 | [四、CMD 与 Shell](#platform) · [五、Commons Exec](#commons) · [六、工具类](#tools) |
| 排障与上线 | [七、常见陷阱](#debug) · [八、安全与生产实践](#production) |
| 应用实战 | [九、实用案例](#examples) · [十、本地和远程脚本](#scripts) · [选型总结](#summary) |

**第一次学习**　先看[参数如何传递](#choice)，再跑[五种 I/O 实验](#io-lab)，最后看[为什么 waitFor 会卡住](#beer)。

**日常查命令**　[Windows CMD](#windows) · [Linux](#linux) · [环境变量与 JVM 属性](#env) · [带空格的路径](#spaces) · [端口占用](#port)

| 要完成的任务 | 复制的源码 | 运行条件 |
| --- | --- | --- |
| [启动程序，限制运行时间](#runner) | `CommandRunner.java` | 仅 JDK |
| [捕获文本，限制内存占用](#capture) | `CommandExecutor.java` | 仅 JDK |
| [异步执行，处理完成通知](#exec-demo) | `ExecDemo.java` | Commons Exec 1.4.0 |
| [查询本地监听端口](#port) | `PortStatusChecker.java` | Windows 或 Linux，有 netstat |
| [批量提取 MP3](#ffmpeg) | `FFmpegDemo.java` + CommandRunner | FFmpeg |
| [压缩、校验、解压](#rar) | `WinRARUtil.java` + CommandRunner | Windows，Rar.exe |
| [比较文本并生成 HTML](#compare) | `CompareReport.java` + CommandRunner + `compare.txt` | Windows，BComp.com |
| [生成报告后打包](#pipeline) | `ReportJob.java` + 上面两行的文件 | 两个工具均已安装 |

**复制约定**　示例以 JDK 17 为基准。每个 `public class` 或 `public final class` 单独保存为同名 UTF-8 源文件，相关类放在同一目录。没有类声明的 Java 代码用于演示局部写法。PowerShell 命令从源码目录运行。

### 两分钟验证 Java 能否启动子进程

复制[第六章 CommandRunner.java](#runner)，执行以下命令。正常时会看到子进程打印的 JDK 版本。若 `javac` 本身找不到，先检查当前终端使用的 JDK。

```powershell
javac -encoding UTF-8 CommandRunner.java
java CommandRunner
```

<details>
<summary>展开整体知识地图</summary>

```
Java 执行系统命令
│
├── 基础 API
│   ├── Runtime.exec（旧）
│   └── ProcessBuilder（推荐）
│
├── 进程交互（核心难点）
│   ├── 标准输出 stdout
│   ├── 错误输出 stderr
│   └── 标准输入 stdin
│
├── 平台差异
│   ├── Windows（cmd.exe）
│   └── Linux / macOS（/bin/sh / bash）
│
├── 关键陷阱（必读）
│   ├── 死锁 → 并发读流或重定向
│   ├── 中文乱码 → 字符集
│   ├── 命令注入 → 安全
│   └── 超时与进程回收
│
├── 高级方案
│   ├── Apache Commons Exec
│   └── 工具类封装
│
└── 实战案例
    ├── 系统命令 / 端口检测 / ping
    ├── 调用 FFmpeg 转码
    ├── WinRAR 定位、压缩与解压
    ├── Beyond Compare 差异报告
    ├── 跨平台脚本执行
    └── 远程 SSH 执行
```

</details>

<a id="choice"></a>

## 一、Java 执行外部命令的方式对比

`Runtime.exec` 和 `ProcessBuilder.start` 都返回 `Process`。调用成功只说明进程已启动。要判断任务是否完成，还得看退出码和业务产物。

| 需求 | 选择 | 注意事项 |
| --- | --- | --- |
| 维护已有 `Runtime` 代码 | `exec(String[])` | `exec(String)` 按空白分词，不按 Shell 语法解析引号 |
| 直接运行程序、设置目录和环境 | `ProcessBuilder` | 程序路径和每个参数分别传入，启动前配好重定向 |
| 后台执行与结果回调 | `Commons Exec` | 显式设置成功码、看门狗和流处理器 |
| 使用管道、`&&`、内置命令 | 明确启动 `cmd.exe` 或 `/bin/sh` | 仅传入可信的固定脚本，动态数据优先经独立参数传递 |

例如，在 Windows 上直接运行带空格路径的程序，以下数组只有三个元素。路径中的空格属于文件名，双引号只用于 Java 字符串语法。

```java
String[] argv = {"C:/Program Files/Java/jdk-17/bin/java.exe", "-jar", "D:/my app/demo.jar"};
ProcessBuilder pb = new ProcessBuilder(argv);
```

**迁移老代码时先看三处**。`exec(cmd, envp, dir)` 的 `envp` 非空时提供整套环境，`pb.environment()` 初始为当前环境的副本。工作目录由 `pb.directory(dir)` 设置。`Runtime` 需要自己处理两条输出管道，`ProcessBuilder` 还可以在启动前选择合并、继承或重定向。

<a id="runtime"></a>

## 二、Runtime.exec() 用法与旧代码维护

### 1. 基本用法

```java
// 两种平台任选一行。dir 是 CMD 内置命令，ls 可直接启动。
Process process = Runtime.getRuntime().exec(new String[]{"cmd.exe", "/d", "/c", "dir"});
// Process process = Runtime.getRuntime().exec(new String[]{"ls", "-l"});
```

> Windows CMD
>
> - `/c`：执行后关闭
> - `/k`：执行后不关闭（交互场景）

### 2. 从父进程的角度理解三条流

| Java 方法 | 数据方向 | 常见失误 |
| --- | --- | --- |
| `getOutputStream()` | Java → 子进程 stdin | 写完没有关闭，对方一直等下一行 |
| `getInputStream()` | 子进程 stdout → Java | 先等退出再读，缓冲区写满后互相等待 |
| `getErrorStream()` | 子进程 stderr → Java | 只读 stdout，忽略大量诊断日志 |

只要两条输出管道都可能写入，就要同时消费。JDK 9 起可以使用 `InputStream.transferTo`。JDK 8 用下面的循环替代复制操作，分别在两个独立任务中调用。

```java
static void copyStream(java.io.InputStream in, java.io.OutputStream out)
        throws java.io.IOException {
    try (java.io.InputStream source = in) {
        byte[] buf = new byte[8192];
        for (int n; (n = source.read(buf)) != -1; ) out.write(buf, 0, n);
        out.flush();
    }
}
```

### 3. 获取退出值

```java
int exitCode = process.waitFor();   // 阻塞等待
// 0 通常表示成功，非零值的具体含义由目标程序定义。
```

---

### 4. 设置环境变量和工作目录

`envp` 传 `null` 时继承父进程环境。下面刻意只传一个变量，适合观察替换效果。实际业务只想改一项时，用[第三章](#builder)的 `pb.environment().put(...)`。

```java
Process p = Runtime.getRuntime().exec(cmdArray, envp, workDir);
```

**Windows**

```java
String[] cmd = {"cmd.exe", "/c", "echo %MY_VAR%"};
String[] envp = {"MY_VAR=HelloFromJava"};
File workDir = new File(".");
Process process = Runtime.getRuntime().exec(cmd, envp, workDir);
```

**Linux**

```java
import java.io.*;
public class RuntimeEnvExample {
    public static void main(String[] args) throws Exception {
        // 命令（Linux 示例，Windows 可改为 cmd /c echo）
        String[] cmd = {"/bin/bash", "-c", "echo \"$MY_VAR\""};

        // 设置环境变量（格式 "KEY=VALUE"）
        String[] envp = {"MY_VAR=HelloFromJava"};

        Process process = Runtime.getRuntime().exec(cmd, envp, null);

        // 固定的 echo 命令仅产生一行输出。通用双流处理见下节。
        try (var reader = process.inputReader()) {
            System.out.println(reader.readLine());
        }
        if (process.waitFor() != 0) throw new IOException("echo 失败");
    }
}
```

### 5. 完整案例：并发读取两路输出并限制等待时间

保存为 `RuntimeExecExample.java`。运行 `javac -encoding UTF-8 RuntimeExecExample.java` 和 `java RuntimeExecExample`，在本机回环地址上执行三次 Ping。示例直接转发原始字节，避免按 JVM 默认编码误解码。

```java
import java.io.*;
import java.util.concurrent.*;

public class RuntimeExecExample {
    public static void main(String[] args) throws Exception {
        boolean win = File.separatorChar == '\\';
        String[] command = {"ping", win ? "-n" : "-c", "3", "127.0.0.1"};
        Process p = Runtime.getRuntime().exec(command);
        ExecutorService readers = Executors.newFixedThreadPool(2);
        try {
            p.getOutputStream().close();
            Future<Long> out = readers.submit(() -> pump(p.getInputStream(), System.out));
            Future<Long> err = readers.submit(() -> pump(p.getErrorStream(), System.err));
            if (!p.waitFor(10, TimeUnit.SECONDS)) throw new TimeoutException("Ping 超时");
            out.get(2, TimeUnit.SECONDS);
            err.get(2, TimeUnit.SECONDS);
            System.out.println("退出码 " + p.exitValue());
        } finally {
            if (p.isAlive()) p.destroyForcibly();
            readers.shutdownNow();
        }
    }

    private static long pump(InputStream in, OutputStream out) throws IOException {
        try (in) {
            return in.transferTo(out);
        }
    }
}
```

**为什么用两个读取任务？** 单线程先读 stdout 到末尾，再去读 stderr，仍可能在第一步卡住。这里两个任务独立推进，主线程同时计时。`Future.get` 用于等待剩余字节传输完成并暴露读写异常。若程序还会启动其他进程，需考虑后代持有管道的情况，见[生产实践](#production)。

---

<a id="builder"></a>

## 三、ProcessBuilder 与进程 I/O

### 1. 基础用法

```java
// 按运行平台选择命令，所有配置完成后再调用 start()。
ProcessBuilder pb = java.io.File.separatorChar == '\\'
        ? new ProcessBuilder("cmd.exe", "/d", "/c", "dir")
        : new ProcessBuilder("ls", "-l");
```

### 2. 核心功能配置

```java
pb.directory(new java.io.File("."));
pb.environment().put("APP_ENV", "demo");
pb.redirectErrorStream(true);
pb.redirectOutput(new java.io.File("out.log"));
Process process = pb.start();
```

以上片段展示配置顺序。`redirectOutput(file)` 覆盖原文件，要追加请用 `ProcessBuilder.Redirect.appendTo(file)`。日志可以合并，若 stdout 是 JSON、图片或其他待解析的数据，必须让诊断消息保持独立。

### 3. I/O 处理方式对照

| 方式                | 说明                             | 适用场景                 |
| :------------------ | :------------------------------- | :----------------------- |
| **默认 PIPE**       | Java 代码通过流读取              | 需要解析输出内容         |
| **Redirect 到文件** | 输出直接写入文件                 | 日志量大、无需实时读取   |
| **inheritIO()**     | 子进程 IO 直接绑定到父进程控制台 | 调试、本地工具、CLI 程序 |

```java
pb.inheritIO();   // 等价于下面三行
// pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
// pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
// pb.redirectError(ProcessBuilder.Redirect.INHERIT);
```

`inheritIO()` 适合终端调试。它让子进程沿用父进程的标准输入、输出和错误句柄。Java 无法再从原管道捕获这些数据，子进程也可能等待键盘输入。

**典型使用场景**：

```java
// Linux / macOS 下在项目目录运行 Maven。Windows 的 mvn.cmd 需要 CMD。
new ProcessBuilder("mvn", "clean", "package").inheritIO().start().waitFor();

// 转码时禁止读取键盘输入，已有目标文件则拒绝覆盖。
new ProcessBuilder("ffmpeg", "-nostdin", "-n", "-i", "in.mp4", "out.mp3").inheritIO().start();
```

| 调用顺序 | stdout 去向 | stderr 去向 |
| --- | --- | --- |
| `inheritIO()` | 父进程 stdout | 父进程 stderr |
| `redirectErrorStream(true)` | Java 读取的管道 | 同一条管道 |
| `inheritIO().redirectErrorStream(true)` | 父进程 stdout | 父进程 stdout |
| `inheritIO().redirectOutput(file)` | 文件 | 父进程 stderr |
| `redirectOutput(file).inheritIO()` | 父进程 stdout | 父进程 stderr |

同一条流的重定向设置以最后一次为准。合并开关单独生效，打开后 `redirectError(...)` 设置不起作用。

<a id="io-lab"></a>

### 4. 五种 I/O 实验：用同一个 Java 类启动子进程

把下方代码保存为 `ProcessBuilderCompleteStudy.java`。父进程在命令行末尾加上 `child`，让新 JVM 进入子进程分支。这样能控制子进程的输入与输出，无需准备额外的 JAR。

```powershell
javac -encoding UTF-8 ProcessBuilderCompleteStudy.java
java ProcessBuilderCompleteStudy
```

| 实验 | 观察结果 |
| --- | --- |
| 1. 设置环境与重定向 | 打印临时目录，两个日志分别包含 `out:demo` 和 `err` |
| 2. 继承终端 | 终端直接看到 `out:default` 和 `err`，先后顺序可能不同 |
| 3. 分开捕获 | stdout 和 stderr 分别返回，便于单独解析 |
| 4. 写入 stdin | 子进程读到输入结束后回显两行文本 |
| 5. 合并输出 | 只读一条管道即可获得两路消息 |

```java
import java.io.*;
import java.nio.file.*;
import java.util.concurrent.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public class ProcessBuilderCompleteStudy {
    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            if ("echo".equals(args[0])) {
                System.in.transferTo(System.out);
            } else {
                System.out.println("out:" + System.getenv().getOrDefault("STUDY_VALUE", "default"));
                System.err.println("err");
            }
            return;
        }

        Path dir = Files.createTempDirectory("process-study-");
        System.out.println("1. " + dir);
        ProcessBuilder files = child("child");
        files.environment().put("STUDY_VALUE", "demo");
        files.redirectOutput(dir.resolve("out.log").toFile());
        files.redirectError(dir.resolve("err.log").toFile());
        run(files, "");

        System.out.println("2. 继承终端");
        run(child("child").inheritIO(), "");

        System.out.println("3. 分开捕获");
        run(child("child"), "");

        System.out.println("4. 写入 stdin");
        run(child("echo").redirectErrorStream(true), "第一行\n第二行\n");

        System.out.println("5. 合并输出");
        run(child("child").redirectErrorStream(true), "");
    }

    private static ProcessBuilder child(String mode) {
        String name = File.separatorChar == '\\' ? "java.exe" : "java";
        Path exe = Path.of(System.getProperty("java.home"), "bin", name);
        ProcessBuilder pb = new ProcessBuilder(exe.toString(), "-cp",
                System.getProperty("java.class.path"),
                ProcessBuilderCompleteStudy.class.getName(), mode);
        pb.environment().remove("STUDY_VALUE");
        return pb;
    }

    private static void run(ProcessBuilder pb, String input) throws Exception {
        Process p = pb.start();
        ExecutorService readers = Executors.newFixedThreadPool(2);
        try {
            // 已重定向的流返回空输入流，可以直接读到 EOF。
            Future<byte[]> out = readers.submit(() -> p.getInputStream().readAllBytes());
            Future<byte[]> err = readers.submit(() -> p.getErrorStream().readAllBytes());
            if (pb.redirectInput() == ProcessBuilder.Redirect.PIPE) {
                try (OutputStream stdin = p.getOutputStream()) {
                    stdin.write(input.getBytes(UTF_8));
                } // 关闭写端，子进程才能读到 EOF
            }
            p.onExit().get(10, TimeUnit.SECONDS);
            show("stdout", out);
            show("stderr", err);
            if (p.exitValue() != 0) throw new IOException("退出码 " + p.exitValue());
        } finally {
            if (p.isAlive()) p.destroyForcibly();
            readers.shutdownNow();
        }
    }

    private static void show(String label, Future<byte[]> result) throws Exception {
        byte[] bytes = result.get(2, TimeUnit.SECONDS);
        if (bytes.length > 0) System.out.println(label + " → " + new String(bytes, UTF_8).strip());
    }
}
```

**适用边界**　这里的输入与输出都很小且可控。`onExit().get(...)` 只限制等待退出的时间，超时后由 `finally` 清理进程。大输入要另行安排写入任务，避免写端阻塞主线程。持续输出可直接重定向到文件，若只需要前一段文字，用[第六章的限量捕获](#capture)。

<a id="platform"></a>

## 四、平台差异与命令速查

### 1. 如何判断是否需要 Shell

| 类型     | 说明            | 示例                 | 调用方式                                               |
| :------- | :-------------- | :------------------- | :----------------------------------------------------- |
| 内部命令 | 集成在 shell 中 | `dir`, `echo`, `cd`  | 必须通过解释器：`cmd /c dir` 或 `/bin/sh -c "cd /tmp"` |
| 外部命令 | 独立可执行文件  | `ping`, `ls`, `java` | 可直接调用：`new ProcessBuilder("ping", "127.0.0.1")`  |

#### Windows

`dir`、`cd` 等 CMD 内置命令要通过 `cmd.exe` 调用。`notepad.exe`、`ping.exe` 等外部程序可以直接启动。单独执行 `cd` 只会改变该 Shell 的目录，要设置下一个进程的工作目录请用 `pb.directory(...)`。

```cmd
cmd /d /c dir
cmd /d /k dir
```

`/d` 禁用 CMD AutoRun，`/c` 执行后退出，`/k` 执行后保留会话。`/q` 关闭命令回显。`/s` 会改变引号处理规则，不能用它通用地解决路径问题。

#### Linux / macOS

- Shell 命令通过 `/bin/sh` 或 `/bin/bash` 执行。

```bash
/bin/sh -c "ls -l | grep txt"
```

---

<a id="env"></a>

### 2. 环境变量与 JVM 系统属性

- **`PATH`**：系统查找可执行文件的目录列表
- **`PATHEXT`**：Windows 下自动补全的文件扩展名（.exe, .bat 等）
- 示例：输入 `ping` 时，系统会在 `PATH` 目录中查找 `ping.exe`
- 环境变量名在 Windows 通常不区分大小写，在 Linux 区分大小写。
- 终端能运行而 IDE 或服务找不到程序时，核对启动账户、当前进程继承的 PATH 和工作目录。修改系统环境后要让启动器重新加载环境。固定部署优先使用可执行文件绝对路径。

| 功能                                            | Windows 命令                                        | Linux 命令                                          | 说明                                    |
| ----------------------------------------------- | --------------------------------------------------- | --------------------------------------------------- | --------------------------------------- |
| **查看所有环境变量**                            | `set`                                               | `printenv` 或 `env`                                 | 显示当前用户的所有环境变量              |
| **查看单个环境变量**                            | `echo %VAR_NAME%`                                   | `echo $VAR_NAME`                                    | 查看指定环境变量值，如 PATH、JAVA_HOME  |
| **查看系统信息**                                | `systeminfo`                                        | `uname -a` / `cat /etc/os-release`                  | 包含操作系统版本、内核、安装日期等      |
| **查看内核版本**                                | 无单独命令，`systeminfo` 包含部分信息               | `uname -r`                                          | 仅显示内核版本                          |
| **查看CPU信息**                                 | 无单独命令，部分信息在 `systeminfo`                 | `lscpu`                                             | 显示 CPU 架构、核心数、型号             |
| **查看内存信息**                                | `systeminfo`                                        | `free -h`                                           | 显示总内存、可用内存、缓存等            |
| **查看磁盘信息**                                | `wmic logicaldisk get size,freespace,caption`       | `df -h`                                             | 显示磁盘容量和剩余空间                  |
| **查看网络信息**                                | `ipconfig`                                          | `ifconfig` 或 `ip addr`                             | 显示 IP 地址、子网掩码、网关            |
| **查看当前用户**                                | `echo %USERNAME%`                                   | `whoami`                                            | 显示当前登录用户名                      |
| **查看默认 Shell**                              | 无直接命令                                          | `echo $SHELL`                                       | 查看默认登录 Shell，当前解释器可能不同                    |
| **查看用户所有环境变量（包含 shell 脚本配置）** | 无直接命令                                          | `set`                                               | 包括系统变量和用户自定义变量            |
| **配置/修改环境变量**                           | 系统界面：控制面板 → 系统 → 高级系统设置 → 环境变量 | 编辑 `~/.bashrc`, `~/.bash_profile`, `/etc/profile` | 修改后 Linux 用 `source ~/.bashrc` 生效 |

| Java API | 影响范围 | 用法 |
| --- | --- | --- |
| `System.getenv("JAVA_HOME")` | 当前 JVM 继承的系统环境 | 查看某个变量，未定义时返回 `null` |
| `System.getProperty("java.home")` | 当前 JVM 的系统属性 | 定位实际运行的 JDK，可能与 JAVA_HOME 不同 |
| `System.setProperty("app.mode", "test")` | 当前 JVM 内共享的属性 | 不会修改系统环境，也不会自动传入子 JVM |
| `pb.environment().put("APP_MODE", "test")` | 该构建器后续启动的子进程 | 只对任务需要的变量做修改 |

排查时只输出必要的键，避免把令牌或密码打进日志。要给子 JVM 设置属性，使用 `java -Dapp.mode=test -jar app.jar`。

<details>
<summary>常用 JVM 系统属性速查</summary>

```text
java.version Java 运行时环境版本
java.vendor Java 运行时环境供应商
java.vendor.url Java 供应商的 URL
java.home Java 安装目录
java.vm.specification.version Java 虚拟机规范版本
java.vm.specification.vendor Java 虚拟机规范供应商
java.vm.specification.name Java 虚拟机规范名称
java.vm.version Java 虚拟机实现版本
java.vm.vendor Java 虚拟机实现供应商
java.vm.name Java 虚拟机实现名称
java.specification.version Java 运行时环境规范版本
java.specification.vendor Java 运行时环境规范供应商
java.specification.name Java 运行时环境规范名称
java.class.version Java 类格式版本号
java.class.path Java 类路径
java.library.path 加载库时搜索的路径列表
java.io.tmpdir 默认的临时文件路径
java.compiler 要使用的 JIT 编译器的名称

os.name 操作系统的名称
os.arch 操作系统的架构
os.version 操作系统的版本
file.separator 文件分隔符(在 UNIX 系统中是"/")
path.separator 路径分隔符(在 UNIX 系统中是":")
line.separator 行分隔符（Unix 上为 "\n"，Windows 上为 "\r\n"）
user.name 用户的账户名称
user.home 用户的主目录
user.dir 用户的当前工作目录
```

</details>

<a id="windows"></a>

### 3. Windows 常用命令

#### 一、目录与文件操作

| 命令          | 作用                   | 示例                         |
| ------------- | ---------------------- | ---------------------------- |
| `dir`         | 查看当前目录下的文件   | `dir`                        |
| `cd`          | 进入或返回上级目录     | `cd C:\Users` / `cd ..`      |
| `mkdir`       | 创建文件夹             | `mkdir logs`                 |
| `del`         | 删除文件               | `del test.txt`               |
| `rmdir /s /q` | 删除文件夹（含子目录） | `rmdir /s /q old_backup`     |
| `copy`        | 复制文件               | `copy a.txt D:\backup\a.txt` |
| `move`        | 移动文件               | `move a.txt D:\data`         |
| `ren`         | 重命名                 | `ren old.txt new.txt`        |

---

#### 二、系统与进程命令

| 命令               | 说明               | 示例                          |
| ------------------ | ------------------ | ----------------------------- |
| `tasklist`         | 查看当前进程       | `tasklist`                    |
| `taskkill`         | 结束指定进程       | `taskkill /PID 1234 /F`       |
| `systeminfo`       | 查看系统详细信息   | `systeminfo`                  |
| `set`              | 查看或设置环境变量 | `set JAVA_HOME=C:\Java\jdk17` |
| `echo %JAVA_HOME%` | 查看环境变量值     | `echo %JAVA_HOME%`            |
| `cls`              | 清屏               | `cls`                         |

#### 三、网络相关命令（Java开发常用）

| 命令           | 说明                | 示例                     |
| -------------- | ------------------- | ------------------------ |
| `ping`         | 测试网络连通性      | `ping www.baidu.com`     |
| `ipconfig`     | 查看本机IP信息      | `ipconfig /all`          |
| `netstat -ano` | 查看端口占用与PID   | `netstat -ano` |
| `tracert`      | 跟踪网络路径        | `tracert www.google.com` |
| `nslookup`     | 查询DNS解析         | `nslookup www.baidu.com` |
| `arp -a`       | 查看局域网ARP缓存表 | `arp -a`                 |
| `route print`  | 查看路由表          | `route print`            |

---

#### 四、程序运行相关（Java开发非常常用）

| 命令                | 说明             | 示例                            |
| ------------------- | ---------------- | ------------------------------- |
| `javac`             | 编译 Java 源码   | `javac Hello.java`              |
| `java`              | 运行 Java 程序   | `java Hello`                    |
| `mvn compile`       | Maven 编译       | `mvn compile`                   |
| `mvn clean package` | Maven 打包       | `mvn clean package -DskipTests` |
| `java -jar`         | 运行 jar 文件    | `java -jar app.jar`             |
| `set PATH`          | 临时添加环境变量 | `set PATH=%PATH%;C:\Java\bin`   |

---

#### 五、系统管理与调试命令

| 命令           | 说明           | 示例                           |
| -------------- | -------------- | ------------------------------ |
| `chkdsk`       | 检查磁盘       | `chkdsk C:`                    |
| `sfc /scannow` | 系统文件修复   | `sfc /scannow`                 |
| `shutdown`     | 关机/重启      | `shutdown /r /t 0`（立即重启） |
| `taskmgr`      | 打开任务管理器 | `taskmgr`                      |
| `services.msc` | 打开服务管理器 | `services.msc`                 |
| `regedit`      | 打开注册表     | `regedit`                      |

---

#### 六、实用技巧（开发常用快捷用法）

| 功能             | 命令                     | 说明                     |
| ---------------- | ------------------------ | ------------------------ |
| 一行执行多个命令 | `cmd1 && cmd2`           | 前成功才执行后面         |
| 忽略错误继续执行 | `cmd1 & cmd2`            | 不论成功失败都继续       |
| 重定向输出       | `> log.txt / >> log.txt` | 输出写入文件             |
| 管道传递         | `cmd1 \| cmd2`            | 前命令输出作为后命令输入 |
| 暂停执行         | `pause`                  | 等待按键继续             |
| 执行脚本         | `mytool.bat`             | 执行批处理文件           |

#### 七、Java 项目常用 CMD 实践示例

##### 1. 编译并运行 Java 文件

```cmd
javac -encoding UTF-8 PortStatusChecker.java && java PortStatusChecker 8080
```

##### 2. 查看本地监听端口（PowerShell）

```powershell
Get-NetTCPConnection -LocalPort 8080 -State Listen | Select-Object LocalAddress, LocalPort, OwningProcess
```

##### 3. 核实进程身份后再停止服务

用 `tasklist /FI "PID eq 1234"` 核对上一步的实际 PID，再通过服务管理器或应用自身的停止命令关闭。`findstr :8080` 也可能命中远端地址，不能把所有匹配行直接交给 `taskkill`。

##### 4. 打包并运行 Spring Boot 应用

```cmd
mvn clean package -DskipTests && java -jar target\myapp.jar
```

---

#### 八、批处理脚本示例（保存为 `.bat`）

```bat
@echo off
cd /d "%~dp0"
javac -encoding UTF-8 PortStatusChecker.java
if errorlevel 1 exit /b 1
java PortStatusChecker 8080
exit /b %errorlevel%
```

<a id="linux"></a>

### 4. Linux 常用命令

#### 1. 文件与目录操作

| 命令       | 作用                          | 示例                         |
| ---------- | ----------------------------- | ---------------------------- |
| `ls -lh`   | 列出文件/目录，显示大小和权限 | `ls -lh /home/user`          |
| `cd`       | 切换目录                      | `cd /opt/java`               |
| `pwd`      | 显示当前目录路径              | `pwd`                        |
| `mkdir -p` | 创建目录（可创建多级）        | `mkdir -p /opt/java/project` |
| `rm -rf`   | 删除文件或目录                | `rm -rf /tmp/test`           |
| `cp -r`    | 复制文件/目录                 | `cp -r src/ backup/`         |
| `mv`       | 移动或重命名                  | `mv old.jar new.jar`         |

---

#### 2. 文件查看与编辑

| 命令              | 作用                 | 示例                                    |
| ----------------- | -------------------- | --------------------------------------- |
| `cat`             | 查看文件内容         | `cat pom.xml`                           |
| `less`            | 分页查看文件         | `less /var/log/syslog`                  |
| `tail -f`         | 实时查看文件新增内容 | `tail -f /opt/tomcat/logs/catalina.out` |
| `head`            | 查看文件前几行       | `head -n 20 build.log`                  |
| `grep`            | 文件内容搜索         | `grep "Exception" app.log`              |
| `vi / vim / nano` | 编辑文件             | `vim application.properties`            |

---

#### 3. 系统与进程管理

| 命令          | 作用                   | 示例                 |
| ------------- | ---------------------- | -------------------- |
| `top`         | 实时查看系统进程/资源  | `top`                |
| `htop`        | 增强版 top，可交互操作 | `htop`               |
| `ps -ef`      | 查看进程列表           | `ps -ef` |
| `kill -9 PID` | 强制结束进程           | `kill -9 12345`      |
| `free -h`     | 查看内存使用情况       | `free -h`            |
| `df -h`       | 查看磁盘空间           | `df -h`              |
| `du -sh`      | 查看目录大小           | `du -sh /opt/tomcat` |

---

#### 4. 网络相关

| 命令             | 作用                   | 示例                                      |
| ---------------- | ---------------------- | ----------------------------------------- |
| `ping`           | 测试网络连通性         | `ping www.baidu.com`                      |
| `netstat -tulnp` | 查看端口占用           | `netstat -tulnp` |
| `ss -tulnp`      | 替代 netstat，查看端口 | `ss -tulnp`                               |
| `curl`           | 测试 HTTP 接口         | `curl http://localhost:8080/health`       |
| `wget`           | 下载文件               | `wget https://repo1.maven.org/maven2/...` |

---

#### 5. 压缩与归档

| 命令                         | 作用          | 示例                                        |
| ---------------------------- | ------------- | ------------------------------------------- |
| `tar -czvf file.tar.gz dir/` | 打包并压缩    | `tar -czvf backup.tar.gz /opt/java/project` |
| `tar -xzvf file.tar.gz`      | 解压 tar.gz   | `tar -xzvf backup.tar.gz`                   |
| `zip / unzip`                | zip 压缩/解压 | `zip -r project.zip src/`                   |

---

#### 6. 权限与用户管理

| 命令    | 作用             | 示例                               |
| ------- | ---------------- | ---------------------------------- |
| `chmod` | 修改权限         | `chmod 755 run.sh`                 |
| `chown` | 修改文件所有者   | `chown tomcat:tomcat catalina.out` |
| `sudo`  | 提升权限执行命令 | `sudo systemctl restart tomcat`    |

---

#### 7. Java 环境 & 构建相关

| 命令                | 作用           | 示例                            |
| ------------------- | -------------- | ------------------------------- |
| `java -version`     | 查看 Java 版本 | `java -version`                 |
| `javac -version`    | 查看编译器版本 | `javac -version`                |
| `javac`             | 编译 Java 文件 | `javac HelloWorld.java`         |
| `java`              | 运行 Java 程序 | `java HelloWorld`               |
| `jar -cvf / -xvf`   | 打包/解包 jar  | `jar -cvf app.jar *.class`      |
| `mvn clean install` | Maven 构建项目 | `mvn clean install -DskipTests` |
| `gradle build`      | Gradle 构建    | `gradle build`                  |

---

#### 8. 日志与调试辅助

| 命令                 | 作用                   | 示例                                    |
| -------------------- | ---------------------- | --------------------------------------- |
| `tail -f`            | 实时查看日志           | `tail -f /opt/tomcat/logs/catalina.out` |
| `grep -R "关键字" .` | 递归搜索               | `grep -R "Exception" ./target`          |
| `watch`              | 周期执行命令           | `watch -n 2 "ps -ef"` |
| `lsof -i :端口`      | 查看端口被哪个进程占用 | `lsof -i :8080`                         |

<a id="commons"></a>

## 五、Apache Commons Exec 进程管理

### 1. 什么时候引入依赖

只需运行一个程序并检查退出码时，可直接用[第六章的 JDK 模板](#runner)。需要异步完成通知、定制成功码或集中管理流处理器时，可以组合使用下面的组件。

| 功能                 | 说明                                            |
| -------------------- | ----------------------------------------------- |
| ✅ 超时控制           | 使用 `ExecuteWatchdog` 自动终止长时间运行的进程 |
| ✅ 异步执行           | 支持异步命令执行与结果回调                      |
| ✅ 环境变量与工作目录 | 灵活设置运行环境                                |
| ✅ 跨平台支持         | 同时兼容 Windows / Linux / macOS                |
| ✅ 输出流与错误流管理 | 可自定义日志记录或输出重定向                    |

---

### 2. Maven 与 Gradle 依赖

如果使用 Maven：

```xml
<dependency>
    <groupId>org.apache.commons</groupId>
    <artifactId>commons-exec</artifactId>
    <version>1.4.0</version>
</dependency>
```

Gradle：

```gradle
implementation 'org.apache.commons:commons-exec:1.4.0'
```

---

### 3. 核心功能示例

#### 同步执行 + 超时

```java
CommandLine cmd = new CommandLine("ping");
cmd.addArgument(java.io.File.separatorChar == '\\' ? "-n" : "-c").addArgument("1").addArgument("127.0.0.1");
ExecuteWatchdog watchdog = ExecuteWatchdog.builder().setTimeout(java.time.Duration.ofSeconds(5)).get(); // 5秒超时
DefaultExecutor executor = DefaultExecutor.builder().get();
executor.setWatchdog(watchdog);
int exitCode = executor.execute(cmd);
```

---

#### 异步执行 + 结果回调

```java
CommandLine cmd = new CommandLine("ping");
cmd.addArgument(java.io.File.separatorChar == '\\' ? "-n" : "-c").addArgument("1").addArgument("127.0.0.1");
DefaultExecuteResultHandler handler = new DefaultExecuteResultHandler() {
    @Override
    public void onProcessComplete(int exitValue) {
        super.onProcessComplete(exitValue);
        System.out.println("成功，退出码：" + exitValue);
    }
    @Override
    public void onProcessFailed(ExecuteException e) {
        super.onProcessFailed(e);
        System.err.println("失败：" + e.getMessage());
    }
};
DefaultExecutor executor = DefaultExecutor.builder().get();
executor.setWatchdog(ExecuteWatchdog.builder().setTimeout(java.time.Duration.ofSeconds(5)).get());
executor.execute(cmd, handler);
// 可选：handler.waitFor();
```

> 适合需要后台执行的任务，例如文件压缩、网络探测等。

---

#### 捕获输出流

```java
ByteArrayOutputStream out = new ByteArrayOutputStream();
PumpStreamHandler streamHandler = new PumpStreamHandler(out);
executor.setStreamHandler(streamHandler);
executor.execute(cmd);
System.out.println(out.toString(StandardCharsets.UTF_8));
```

> `PumpStreamHandler` 会处理两条输出流。仅在确认工具输出为 UTF-8 时用上述编码解码。

---

#### 指定工作目录与环境变量

```java
CommandLine cmd = new CommandLine("ls");
cmd.addArgument("-l");

DefaultExecutor executor = DefaultExecutor.builder().get();
executor.setWorkingDirectory(new File("/home/user")); // 设置目录

Map<String, String> env = new HashMap<>(System.getenv());
env.put("APP_MODE", "debug");

int exitCode = executor.execute(cmd, env);
```

---

<a id="exec-demo"></a>

### 4. 从打印文件到异步执行的完整模板

假设要把 `D:\Monthly Reports\April.pdf` 交给外部阅读器打印。先确认阅读器支持的开关，再分开传入程序、选项和文件。这里的 `/p`、`/h` 只演示支持这两个参数的阅读器。

```java
CommandLine print = new CommandLine(new File("C:/Tools/Reader.exe"));
print.addArgument("/p");
print.addArgument("/h");
print.addArgument("${file}");
Map<String, Object> vars = new HashMap<>();
vars.put("file", new File("D:/Monthly Reports/April.pdf"));
print.setSubstitutionMap(vars);
```

- **包含空格的路径**用 `File` 和占位符传递，避免拼接整行再交给 `parse`。占位符只负责替换，仍须检查路径。
- **成功码**由程序约定。仅当工具规定 1 代表成功时才写 `executor.setExitValue(1)`，这会替换默认的 0。两者都成功才写 `executor.setExitValues(new int[]{0, 1})`。
- **进程结束与业务完成**要分别判断。例如阅读器返回成功，可能只是将作业交给了打印队列。此时重试前要先核对队列，避免重复打印。

下面用本机 JDK 代替打印机验证执行流程。加入本章依赖后，保存为 `ExecDemo.java` 并运行。预期看到版本信息和退出码 0。

```java
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.time.Duration;
import java.util.concurrent.TimeoutException;
import org.apache.commons.exec.*;

public class ExecDemo {
    public static void main(String[] args) throws Exception {
        String exe = File.separatorChar == '\\' ? "java.exe" : "java";
        CommandLine cmd = new CommandLine(new File(System.getProperty("java.home"), "bin/" + exe));
        cmd.addArgument("-version");
        var buffer = new ByteArrayOutputStream();
        var watchdog = ExecuteWatchdog.builder().setTimeout(Duration.ofSeconds(10)).get();
        var executor = DefaultExecutor.builder().get();
        executor.setWatchdog(watchdog);
        executor.setStreamHandler(new PumpStreamHandler(buffer));
        executor.setExitValue(0);

        var result = new DefaultExecuteResultHandler();
        executor.execute(cmd, result);
        // 此处可并行处理其他工作。需要结果时再等待。
        result.waitFor();
        System.out.write(buffer.toByteArray());
        System.out.flush();
        if (watchdog.killedProcess()) throw new TimeoutException("执行超时");
        if (result.getException() != null) throw result.getException();
        System.out.println("退出码 " + result.getExitValue());
    }
}
```

`execute(cmd, result)` 提交后即可继续工作，`waitFor()` 会阻塞当前线程。只需同步结果时，可改用 `executor.execute(cmd)`，捕获 `ExecuteException` 后查看 `watchdog.killedProcess()` 和退出码。不要给多个并行任务共用同一个看门狗或缓冲区。

此处用字节缓冲区接收少量输出。需要分别解析两路输出时用 `new PumpStreamHandler(out, err)`。长任务按第八章设计日志去向，避免将整个日志保留在堆中。

### 5. 常见应用场景

| 场景       | 示例                                 |
| ---------- | ------------------------------------ |
| 文件压缩   | 调用 `tar`, `zip`, `7z` 命令         |
| 网络诊断   | 执行 `ping`, `traceroute`, `netstat` |
| 系统监控   | 运行 `top`, `ps`, `tasklist`         |
| 任务自动化 | 调用批处理、Shell 脚本或 Python 脚本 |
| 部署脚本   | CI/CD 环境执行构建或部署命令         |

---

### 6. 按结果排查

| 现象 | 优先核对 |
| --- | --- |
| 程序显示执行成功，Java 抛出 `ExecuteException` | 查看实际退出码和成功码集合，不要直接屏蔽所有失败 |
| 回调执行了，`handler.waitFor()` 仍在等待 | 重写默认处理器时保留对父类完成或失败方法的调用 |
| 输出包含诊断信息，无法解析 | 使用两个不同的缓冲区分别传给 `PumpStreamHandler` |
| 等待线程被中断 | 等待结束不等于子进程已取消，需按任务状态处理 |

---
<a id="tools"></a>

## 六、可复制的 Java 命令执行工具类

| 工具 | 输出处理 | 失败语义 |
| --- | --- | --- |
| `CommandRunner.check` | 输出到父进程，适合生成文件 | 非零退出码抛异常 |
| `CommandRunner.run` | 与上相同，可传入已设置环境的构建器 | 返回实际退出码 |
| `CommandExecutor.execute` | 合并两路文本，保留前 64 KiB | 返回退出码、文本和截断标记 |

三个入口都将超时作为异常向上传递。输入敏感、需要单独解析 stderr 或需要交互时，请按[第三章](#io-lab)单独配置。

<a id="runner"></a>

### 1. 直接运行外部程序（CommandRunner.java）

第九章的压缩和比较案例都调用这个类。直接传程序及参数，每个元素对应一个参数。它适用于不需交互、只关心退出状态或输出文件的任务。

```java
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class CommandRunner {
    // 非交互任务。输出和错误共用当前控制台。
    public static int run(ProcessBuilder pb, long seconds)
            throws IOException, InterruptedException, TimeoutException {
        if (seconds <= 0) throw new IllegalArgumentException("seconds <= 0");
        Process p = pb.redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.INHERIT).start();
        try {
            p.getOutputStream().close();
            if (!p.waitFor(seconds, TimeUnit.SECONDS)) {
                throw new TimeoutException("超时 " + seconds + " 秒");
            }
            return p.exitValue();
        } finally {
            if (p.isAlive()) {
                p.destroyForcibly();
                if (!p.waitFor(3, TimeUnit.SECONDS)) {
                    System.err.println("进程仍在运行，PID=" + p.pid());
                }
            }
        }
    }

    public static void check(long seconds, String... command) throws Exception {
        int code = run(new ProcessBuilder(command), seconds);
        if (code != 0) throw new IOException("退出码 " + code);
    }

    public static void main(String[] args) throws Exception {
        String exe = Path.of(System.getProperty("java.home"), "bin",
                java.io.File.separatorChar == '\\' ? "java.exe" : "java").toString();
        check(10, exe, "-version");
    }
}
```

```powershell
javac -encoding UTF-8 CommandRunner.java
java CommandRunner
```

看到 JDK 版本即通过。`check` 只接受 0。需要设置工作目录、环境变量或区分多种退出码时，使用 `run`。例如以下片段可以放进 `main`：

```java
ProcessBuilder pb = new ProcessBuilder(exe, "-version");
pb.directory(Path.of(".").toAbsolutePath().toFile());
pb.environment().put("APP_MODE", "demo");
int code = CommandRunner.run(pb, 10);
if (code != 0) throw new IOException("版本探测失败 " + code);
```

此实现会覆盖 `pb` 的输出重定向。控制台由父进程继承的系统输出句柄接收，服务部署时需由宿主采集。若要按任务保存日志，可将 `redirectOutput(ProcessBuilder.Redirect.INHERIT)` 换成 `redirectOutput(log.toFile())`，为每次执行传入独立的 `Path log`。

<a id="capture"></a>

### 2. 限制捕获的文本大小（CommandExecutor.java）

当需要在 Java 中分析输出时，用这个独立类。列表入口直接启动程序。字符串入口仅用于程序内写死的 Shell 命令。示例不依赖 Lombok。

```java
import java.io.*;
import java.nio.charset.Charset;
import java.util.List;
import java.util.concurrent.*;

public final class CommandExecutor {
    private static final int LIMIT = 64 * 1024;
    private static final boolean WINDOWS = File.separatorChar == '\\';

    public record CommandResult(int exitCode, String output, boolean truncated) {
        public boolean success() { return exitCode == 0; }
    }

    public static CommandResult execute(List<String> args) throws Exception {
        return execute(args, 30, TimeUnit.SECONDS, Charset.defaultCharset());
    }

    public static CommandResult execute(String fixedScript) throws Exception {
        return execute(fixedScript, 30, TimeUnit.SECONDS, Charset.defaultCharset());
    }

    public static CommandResult execute(String fixedScript, long timeout, TimeUnit unit)
            throws Exception {
        return execute(fixedScript, timeout, unit, Charset.defaultCharset());
    }

    public static CommandResult execute(String fixedScript, long timeout, TimeUnit unit,
                                        Charset charset) throws Exception {
        List<String> args = WINDOWS
                ? List.of("cmd.exe", "/d", "/c", fixedScript)
                : List.of("/bin/sh", "-c", fixedScript);
        return execute(args, timeout, unit, charset);
    }

    public static CommandResult execute(List<String> args, long timeout, TimeUnit unit,
                                        Charset charset) throws Exception {
        if (args.isEmpty() || timeout <= 0 || unit == null || charset == null)
            throw new IllegalArgumentException("检查命令、超时、单位和编码");
        Process p = new ProcessBuilder(args).redirectErrorStream(true).start();
        try {
            p.getOutputStream().close();
            FutureTask<byte[]> task = new FutureTask<>(() -> {
                try (InputStream in = p.getInputStream()) {
                    byte[] prefix = in.readNBytes(LIMIT + 1);
                    in.transferTo(OutputStream.nullOutputStream());
                    return prefix;
                }
            });
            Thread reader = new Thread(task, "command-output-" + p.pid());
            reader.setDaemon(true);
            reader.start();
            if (!p.waitFor(timeout, unit)) throw new TimeoutException("进程执行超时");
            byte[] bytes = task.get(2, TimeUnit.SECONDS);
            String text = new String(bytes, 0, Math.min(bytes.length, LIMIT), charset);
            return new CommandResult(p.exitValue(), text, bytes.length > LIMIT);
        } finally {
            if (p.isAlive()) {
                p.destroyForcibly();
                if (!p.waitFor(3, TimeUnit.SECONDS))
                    System.err.println("进程仍在运行，PID=" + p.pid());
            }
        }
    }

    public static void main(String[] args) throws Exception {
        CommandResult result = execute("echo hello");
        System.out.println(result);
    }
}
```

```powershell
javac -encoding UTF-8 CommandExecutor.java
java CommandExecutor
```

预期得到 `exitCode=0`、`hello` 和 `truncated=false`。已知工具输出 UTF-8 时，可调用 `execute(args, 10, TimeUnit.SECONDS, java.nio.charset.StandardCharsets.UTF_8)`。

**保留上限与读取上限不同。** 第 65537 个字节用于检测截断。后续数据仍要读到 EOF，否则子进程会卡在写入操作。截断点可能落在多字节字符中间，`truncated=true` 时不要把前缀当成完整 JSON 或据此判定“未找到”。进程结束后额外等待最多 2 秒收尾。需要保存全文时使用文件重定向。

### 3. CMD 通过 OutputStream 连续输入命令

适合在本地终端观察同一会话中的目录、环境变量和命令回显。保存为 `CmdSession.java`。仅限本机可信操作者使用，不要将此入口接到 HTTP 请求。

```java
import java.io.*;
import java.nio.charset.Charset;
import java.util.concurrent.TimeUnit;

public class CmdSession {
    public static void main(String[] args) throws Exception {
        Charset cs = args.length == 0 ? Charset.defaultCharset() : Charset.forName(args[0]);
        Process p = new ProcessBuilder("cmd.exe", "/d", "/q", "/k")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.INHERIT).start();
        try {
            var console = new BufferedReader(new InputStreamReader(System.in, cs));
            try (var writer = p.outputWriter(cs)) {
                for (String line; (line = console.readLine()) != null; ) {
                    if (line.equalsIgnoreCase("break") || line.equalsIgnoreCase("exit")) break;
                    writer.write(line);
                    writer.newLine();
                    writer.flush();
                }
                writer.write("exit");
                writer.newLine();
            }
            if (!p.waitFor(5, TimeUnit.SECONDS)) throw new IOException("CMD 未按时退出");
            System.out.println("退出码 " + p.exitValue());
        } finally {
            if (p.isAlive()) p.destroyForcibly();
        }
    }
}
```

运行 `java CmdSession` 后，依次输入 `set DEMO=hello`、`echo %DEMO%`、`break`。若工具和控制台都采用 GBK，可运行 `java CmdSession GBK`。这里的 5 秒只约束发送退出指令后的等待时间。

<a id="debug"></a>

## 七、常见故障与调试

| 问题现象              | 根本原因                      | 解决方案                                         |
| :-------------------- | :---------------------------- | :----------------------------------------------- |
| 程序卡死、无响应      | 未读取输出流导致缓冲区满      | 并发读取 stdout 和 stderr                        |
| 命令执行无结果        | Windows 内部命令缺少 `cmd /c` | 使用 `cmd.exe /c 命令`                           |
| 中文乱码 | 子进程输出与 Java 解码方式不一致 | 确认工具的实际输出编码，源码编码与进程编码分开检查 |
| 路径带空格出错        | 字符串参数未正确分割          | 使用数组/列表形式传递参数                        |
| 动态输入改变了命令含义 | Shell 展开或参数被解释为开关 | 限定允许值，固定程序和开关，按参数传递 |
| 进程无法终止          | 未设置超时                    | 使用 `waitFor(timeout, unit)` 或 `ExecuteWatchdog`     |
| 脚本权限不足（Linux） | 无执行权限                    | `chmod +x script.sh`                             |

<a id="beer"></a>

### Java 解惑 82：为什么先 waitFor() 可能卡住

下面是**故意保留的反例**。带 `slave` 参数时直接打印，省略参数时启动子进程。阅读时先想一想，哪个进程负责接收子进程写出的内容？

```java
public class BeerBlast {

    static final String COMMAND = "java BeerBlast slave";

    public static void main(String[] args) throws Exception {

        if (args.length == 1 && args[0].equals("slave")) {

            for (int i = 99; i > 0; i--) {
                System.out.println(i + " bottles of beer on the wall");
                System.out.println(i + " bottles of beer");
                System.out.println("You take on down, pass it around,");
                System.out.println((i - 1) + " bottles of beer on the wall");
                System.out.println();
            }
        } else {
            // Master
            Process process = Runtime.getRuntime().exec(COMMAND);
            int exitValue = process.waitFor();
            System.out.println("exit value = " + exitValue);
        }
    }
}
```

父进程只调用了 `waitFor()`，没有人读子进程的输出。若输出能装进管道缓冲区，父进程可能正常打印 0。若缓冲区先写满，子进程会等待读者，父进程又在等子进程退出。这个现象取决于输出量和运行平台。

**修复方式**　若不需要歌谣内容，可以把 `else` 中的逻辑替换为下面几行。需要保留输出时，改用[双流读取](#runtime)或[限量捕获](#capture)。

```java
Process process = new ProcessBuilder("java", "-cp", System.getProperty("java.class.path"),
        BeerBlast.class.getName(), "slave")
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.INHERIT)
        .start();
try {
    if (!process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
        throw new java.util.concurrent.TimeoutException();
    System.out.println("exit value = " + process.exitValue());
} finally {
    if (process.isAlive()) process.destroyForcibly();
}
```

<a id="production"></a>

## 八、安全性最佳实践与生产环境接入

### 1. 在启动进程前限制输入

把业务输入映射到固定的程序、选项与参数，拒绝其他值。例如只允许探测本机，可把调用封装在业务方法内。

```java
static void pingLocal() throws Exception {
    String count = java.io.File.separatorChar == '\\' ? "-n" : "-c";
    CommandRunner.check(10, "ping", count, "2", "127.0.0.1");
}
```

`Runtime.exec(String)` 的空白分词可能改变参数数量。`ProcessBuilder` 的参数列表保留边界，但目标程序仍可能把动态值解释成选项。若再经 `cmd /c` 或 `sh -c`，解释器还会处理脚本中的特殊字符。服务端只接受业务字段，由服务端决定可执行文件绝对路径、参数与工作目录。

### 2. 确定输出、超时和清理责任

- **启动前**配置输出去向。只需日志时合并后重定向，解析数据时把诊断流分开。
- **启动后**对非交互任务关闭 stdin，先安排读取任务再等待。顺序调用 `readLine()` 到 EOF 后才开始的超时计时无法保护读取阶段。
- **等待超时**时主动终止并限时确认。`destroyForcibly()` 发出请求后，进程可能短时间内仍然存在。
- **任务结束**时关闭本次打开的流，保留中断语义，记录退出码、用时与脱敏摘要。

### 3. 生产环境如何接入后台任务

以“上传两个版本 → 生成差异报告 → 打包下载”为例。接口接收文件 ID，服务端根据权限查出文件位置。比较、打包由后台工作线程执行。请求线程返回任务 ID，客户端按 ID 查询结果。

| 阶段 | 实现要点 | 如何验证 |
| --- | --- | --- |
| 接收 | 允许的任务类型映射到固定程序和脚本，校验文件归属、大小和格式 | 越权文件、目录穿越、以选项开头的输入均不能变成程序参数 |
| 排队 | 先持久化任务，再由工作线程领取，设置并发上限和队列容量 | 压满队列后返回繁忙或保留待处理状态 |
| 执行 | 每次尝试创建独立工作目录，使用低权限账户，限制 CPU、内存和磁盘 | 同名输入并发执行不会互相覆盖 |
| 验收 | 检查退出码和新报告，校验压缩包后才发布下载地址 | 旧文件、空文件或半成品不能被误报为成功 |
| 清理 | 删除过期工作目录，失败时短期保留脱敏诊断信息 | 定期统计残留进程、目录大小和超时率 |

#### 限制单机并发

例如单机先允许 2 个任务运行、8 个排队。根据单个任务的内存峰值和磁盘吞吐调整。以下代码放在服务初始化处，整个服务共享一个线程池。

```java
java.util.concurrent.ThreadPoolExecutor workers =
        new java.util.concurrent.ThreadPoolExecutor(
                2, 2, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
                new java.util.concurrent.ArrayBlockingQueue<>(8),
                new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
```

提交 `workers.execute(job)` 时捕获 `RejectedExecutionException`，明确反馈繁忙。任务内部捕获异常并更新状态。停止服务时先停止领取任务，再 `shutdown()` 并限时等待。内存队列在重启后会丢失，多实例部署要靠持久化任务表或消息队列协调领取和恢复。

#### 超时、取消与重试

| 观察到的结果 | 处理方式 |
| --- | --- |
| 启动抛出 IOException | 检查绝对路径、服务账号权限、工作目录和工具版本，配置错误不自动重试 |
| 等待超时 | 标记超时并检查进程是否仍存活，确认旧任务停止后再决定是否重跑 |
| InterruptedException | 向上抛出，或在工作线程边界恢复中断标志并标记取消 |
| 非零退出码 | 按工具文档区分警告、输入错误和临时故障，记录退出码与脱敏摘要 |
| 退出码正常但缺少产物 | 标记验收失败，检查输出路径、脚本日志及工具是否转交给其他进程 |

第六章的 `run` 在启动之后开始计时，只处理直接子进程，清理最多额外等待 3 秒。比较、压缩、校验各有自己的计时器。若整单只允许 5 分钟，应以 `System.nanoTime()` 计算剩余预算，每步启动前检查余额。需要强制回收整棵进程树时，在部署层使用独立容器或 Windows Job Object 并验证取消行为。

仅对可重复执行的临时故障做有限重试。每次重试使用新目录，用任务 ID 防止重复发布。日志建议保留任务 ID、工具名、版本、尝试次数、耗时、退出码和产物大小。不要写入密码、令牌、文件正文或完整命令行。

#### 上线前自测

1. 用实际服务账户执行一次含中文、空格路径的任务，核对产物内容。
2. 让测试程序同时向两路输出写大量数据，确认任务能结束且日志有容量上限。
3. 模拟程序挂起、退出码非零、输出目录不可写和任务取消，核对状态与清理结果。
4. 在产物生成后、状态提交前重启服务，验证恢复时不会重复发布。

---

<a id="examples"></a>

## 九、实用调用案例

### 案例 1：捕获 Windows 系统命令的输出

以下片段放在声明 `throws Exception` 的方法中。`tasklist.exe` 可直接启动，`dir` 交给 CMD 解释。列表中的值不会被 Java 再按空格拆开。

```java
var tasks = CommandExecutor.execute(java.util.List.of("tasklist.exe"));
if (!tasks.success()) throw new java.io.IOException("tasklist 退出码 " + tasks.exitCode());
System.out.print(tasks.output());
if (tasks.truncated()) System.out.println("仅显示输出开头");
var listing = CommandExecutor.execute("dir /b C:\\Windows");
System.out.println(listing.output());
```

### 案例 2：执行多条命令（Windows）

```java
CommandRunner.check(30, "cmd.exe", "/d", "/c", "echo Start && dir && echo Done");
```

`&&` 只在上一条命令成功时继续。要为不同阶段设置不同的超时或分别记录退出码，拆成多次 `check`。

### 案例 3：打开桌面程序

```java
new ProcessBuilder("notepad.exe", "D:/my files/example.txt").inheritIO().start();
```

这里的目标是打开编辑器，调用方无需等用户关闭窗口。服务端没有交互桌面时不要依赖 GUI。

### 案例 4：在 Linux 中执行 Shell 脚本

```java
CommandRunner.check(60, "/bin/bash", "/home/user/test.sh", "one argument");
```

脚本通过 `"$1"` 获取一个带空格的参数，详见[第十章](#scripts)。

### 案例 5：跨平台 Ping

```java
boolean win = java.io.File.separatorChar == '\\';
CommandRunner.check(15, "ping", win ? "-n" : "-c", "3", "127.0.0.1");
```

<a id="port"></a>

### 案例 6：查询本地 TCP 监听端口

保存为 `PortStatusChecker.java`。只检查本地监听端口，避免子串匹配把 80 与 8080 混淆，也不把远端端口当成占用者。这里使用 Windows 的 `netstat -ano -p tcp` 和 Linux 的 `netstat -lnt`。Linux 需安装 net-tools。连接较多时，输出可能超过第六章的 64 KiB 上限。这里先重定向到临时文件，再逐行读取，最后删除快照。

```java
import java.io.*;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.*;

public class PortStatusChecker {
    public static void main(String[] args) throws Exception {
        int port = args.length == 0 ? 8080 : Integer.parseInt(args[0]);
        if (port < 1 || port > 65535) throw new IllegalArgumentException("端口超出范围");
        boolean win = File.separatorChar == '\\';
        List<String> cmd = win ? List.of("netstat", "-ano", "-p", "tcp")
                               : List.of("netstat", "-lnt");
        Path snapshot = Files.createTempFile("netstat-", ".txt");
        try {
            Process p = new ProcessBuilder(cmd).redirectOutput(snapshot.toFile())
                    .redirectError(ProcessBuilder.Redirect.INHERIT).start();
            try {
                p.getOutputStream().close();
                if (!p.waitFor(15, TimeUnit.SECONDS)) throw new TimeoutException("netstat 超时");
                if (p.exitValue() != 0) throw new IOException("netstat 退出码 " + p.exitValue());
            } finally {
                if (p.isAlive()) p.destroyForcibly().waitFor(3, TimeUnit.SECONDS);
            }
            boolean found = false;
            try (BufferedReader reader = new BufferedReader(new FileReader(snapshot.toFile()))) {
                for (String line; (line = reader.readLine()) != null; ) {
                    String[] cols = line.trim().split("\\s+");
                    if (win) {
                        if (cols.length < 5 || !cols[0].equalsIgnoreCase("TCP")
                                || !cols[3].equalsIgnoreCase("LISTENING")) continue;
                    } else if (cols.length < 6 || !cols[0].startsWith("tcp")) continue;
                    String local = cols[win ? 1 : 3];
                    if (local.endsWith(":" + port)) {
                        System.out.println(line);
                        found = true;
                    }
                }
            }
            if (!found) System.out.println("未匹配到 TCP 监听端口 " + port);
        } finally {
            Files.deleteIfExists(snapshot);
        }
    }
}
```

```powershell
javac -encoding UTF-8 PortStatusChecker.java
java PortStatusChecker 8080
```

该解析依赖上述列布局与 Windows 的 `LISTENING` 标签。若系统输出不同，请先查看原始输出。端口快照不能证明服务可达，也不能保证下一刻能绑定该端口。

<a id="ffmpeg"></a>

### 案例 7：用 FFmpeg 批量提取音频

#### 1. 准备与选型

已安装独立工具时，直接用 ProcessBuilder 调用 FFmpeg 即可。需要逐帧处理时可评估 JavaCV 或 JNI，它们还涉及本地库的部署。

从 [FFmpeg 下载页](https://ffmpeg.org/download.html) 安装工具，执行 `ffmpeg -version` 和 `ffprobe -version` 确认可用。服务账户找不到程序时，在代码中换成受信的绝对路径。

#### 2. 单文件提取与实时日志

```java
CommandRunner.check(300, "ffmpeg", "-nostdin", "-n", "-i", "my video.mp4",
        "-vn", "-c:a", "libmp3lame", "audio.mp3");
```

`-nostdin` 禁止键盘交互，`-n` 拒绝覆盖，`-vn` 关闭视频输出。需要构建版本支持 `libmp3lame`。FFmpeg 的进度消息通常写入 stderr，第六章 `CommandRunner` 会合并并转发到父进程输出。

#### 3. 目录批处理（FFmpegDemo.java）

输入目录只扫描第一层。每次运行使用新输出目录，最多两个转码进程同时运行。提交前等待空位，避免把整个目录积压到任务队列。线程数要结合 CPU 核数、单任务占用和磁盘吞吐调整。

```java
import java.nio.file.*;
import java.util.Locale;
import java.util.concurrent.*;

public class FFmpegDemo {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("输入目录 新输出目录");
        Path source = Path.of(args[0]).toRealPath();
        Path target = Files.createDirectory(Path.of(args[1])).toRealPath();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CompletionService<Path> done = new ExecutorCompletionService<>(pool);
        int pending = 0;
        try (var files = Files.list(source)) {
            var it = files.filter(Files::isRegularFile).iterator();
            while (it.hasNext()) {
                Path input = it.next();
                String name = input.getFileName().toString();
                if (!name.toLowerCase(Locale.ROOT).endsWith(".mp4")) continue;
                if (pending == 2) {
                    System.out.println(done.take().get());
                    pending--;
                }
                Path output = target.resolve(name + ".mp3");
                done.submit(() -> {
                    CommandRunner.check(300, "ffmpeg", "-nostdin", "-n", "-i",
                            input.toString(), "-vn", "-c:a", "libmp3lame", output.toString());
                    if (Files.size(output) == 0) throw new java.io.IOException("空文件 " + output);
                    return output;
                });
                pending++;
            }
            while (pending > 0) {
                System.out.println(done.take().get());
                pending--;
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
```

```powershell
javac -encoding UTF-8 CommandRunner.java FFmpegDemo.java
java FFmpegDemo ./videos ./audio-output
```

例如 `videos/demo.mp4` 会生成 `audio-output/demo.mp4.mp3`。保留源文件全名便于追溯。某个任务失败时，`get()` 抛出异常，线程池会请求中断剩余任务。失败目录可能有半成品，不能直接发布。

#### 4. 探测、剪辑、截图、压缩与缩放

下面每段独立使用，按需修改路径。若要解析 ffprobe 输出，应将 stdout 与 stderr 分开处理。

```java
// 探测时长，单位为秒
CommandRunner.check(30, "ffprobe", "-v", "error", "-show_entries", "format=duration",
        "-of", "default=noprint_wrappers=1:nokey=1", "input.mp4");

// 从第 10 秒开始截取 10 秒。流复制受关键帧位置影响。
CommandRunner.check(60, "ffmpeg", "-nostdin", "-n", "-ss", "10", "-i", "input.mp4",
        "-t", "10", "-c", "copy", "clip.mp4");

// 第 5 秒截图
CommandRunner.check(60, "ffmpeg", "-nostdin", "-n", "-ss", "5", "-i", "input.mp4",
        "-frames:v", "1", "cover.jpg");

// 缩放并控制目标码率，-2 保持宽高比且将高度调整为偶数
CommandRunner.check(600, "ffmpeg", "-nostdin", "-n", "-i", "input.mp4",
        "-vf", "scale=1280:-2", "-b:v", "1000k", "-b:a", "128k", "output.mp4");
```

### 案例 8：WinRAR 安装路径查找、压缩与解压

#### 1. 定位安装目录

桌面排查可以查注册表、PATH 和常见目录。后台服务优先由管理员指定 `RAR_EXE`。不要自动执行工作目录里匹配到的同名程序。

```powershell
reg query "HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths\WinRAR.exe" /ve
reg query "HKLM\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\App Paths\WinRAR.exe" /ve
where.exe WinRAR.exe
Test-Path "$env:ProgramFiles\WinRAR\Rar.exe"
```

#### 2. Java 查找示例（WinRARLocator.java）

该类用于辅助定位，依赖[CommandExecutor](#capture)。注册表值可能带引号。查询失败时尝试下一种方式，最终只打印实际存在的候选文件。按 `reg.exe` 和 `where.exe` 实际输出设置字符集。

```java
import java.nio.charset.Charset;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

public class WinRARLocator {
    public static void main(String[] args) throws Exception {
        Charset cs = args.length == 0 ? Charset.defaultCharset() : Charset.forName(args[0]);
        Set<Path> candidates = new LinkedHashSet<>();
        for (String view : List.of("/reg:64", "/reg:32")) {
            var query = CommandExecutor.execute(List.of("reg.exe", "query",
                    "HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\App Paths\\WinRAR.exe",
                    "/ve", view), 5, TimeUnit.SECONDS, cs);
            if (!query.success() || query.truncated()) continue;
            for (String line : query.output().lines().toList()) {
                String[] parts = line.split("REG_SZ", 2);
                if (parts.length == 2)
                    candidates.add(Path.of(parts[1].trim().replace("\"", "")).resolveSibling("Rar.exe"));
            }
        }
        var where = CommandExecutor.execute(List.of("where.exe", "WinRAR.exe"), 5, TimeUnit.SECONDS, cs);
        if (where.success() && !where.truncated())
            where.output().lines().filter(s -> !s.isBlank())
                    .forEach(s -> candidates.add(Path.of(s.trim()).resolveSibling("Rar.exe")));
        for (String key : List.of("ProgramFiles", "ProgramFiles(x86)")) {
            String dir = System.getenv(key);
            if (dir != null) candidates.add(Path.of(dir, "WinRAR", "Rar.exe"));
        }
        candidates.stream().filter(Files::isRegularFile).forEach(System.out::println);
    }
}
```

核实打印的文件来自目标安装目录后，将完整路径配置为 `RAR_EXE`。已经知道路径可直接跳到下一节。
<a id="rar"></a>

#### 3. 压缩、校验与解压（WinRARUtil.java）

前面定位的是图形程序 `WinRAR.exe`。后台任务可使用同一安装目录里的控制台程序 `Rar.exe`。优先读取服务配置 `RAR_EXE`，未配置时尝试默认目录。管理员可用前述注册表或 PATH 方法确定安装位置，再把绝对路径写入配置。

| 任务 | 命令与开关 | 说明 |
| --- | --- | --- |
| 创建 RAR | `a -ep1 -r` | 递归加入源目录，去掉上级路径 |
| 测试完整性 | `t -p-` | 不提示输入密码，测试普通未加密包 |
| 解压并保留层级 | `x -o- -p-` | 跳过已有文件，模板另要求目标为新目录 |
| 可选扩展 | `-x*.log`、`-v100m` | 排除日志、分卷。分卷后要调整校验入口和产物清单 |

将以下类和[第六章的 CommandRunner](#runner) 放在同一目录。只处理可信来源的普通 RAR 包。ZIP 需求可使用 `java.util.zip`，仅修改扩展名不会转换格式。

```java
import java.nio.file.*;
import java.util.Locale;

public class WinRARUtil {
    static String findWinRAR() {
        String configured = System.getenv("RAR_EXE");
        Path exe = configured == null
                ? Path.of(System.getenv().getOrDefault("ProgramFiles", "C:/Program Files"), "WinRAR", "Rar.exe")
                : Path.of(configured);
        if (!exe.isAbsolute() || !Files.isRegularFile(exe))
            throw new IllegalStateException("请将 RAR_EXE 设为 Rar.exe 的绝对路径");
        return exe.toString();
    }

    static void validate(Path archive) {
        if (!archive.toString().toLowerCase(Locale.ROOT).endsWith(".rar"))
            throw new IllegalArgumentException("需要 .rar 文件");
    }

    public static void compress(Path source, Path archive) throws Exception {
        validate(archive);
        source = source.toRealPath();
        archive = archive.toAbsolutePath().normalize();
        if (Files.exists(archive)) throw new FileAlreadyExistsException(archive.toString());
        Files.createDirectories(archive.getParent());
        if (archive.getParent().toRealPath().startsWith(source))
            throw new IllegalArgumentException("压缩包应放在源目录之外");
        CommandRunner.check(300, findWinRAR(), "a", "-ep1", "-r",
                archive.toString(), source.toString());
        CommandRunner.check(300, findWinRAR(), "t", "-p-", archive.toString());
    }

    public static void extract(Path archive, Path target) throws Exception {
        validate(archive);
        archive = archive.toRealPath();
        String exe = findWinRAR();
        Files.createDirectory(target);
        CommandRunner.check(300, exe, "x", "-o-", "-p-", archive.toString(),
                target.toAbsolutePath() + java.io.File.separator);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("a 源路径 新包.rar 或 x 包.rar 新目录");
        switch (args[0]) {
            case "a" -> compress(Path.of(args[1]), Path.of(args[2]));
            case "x" -> extract(Path.of(args[1]), Path.of(args[2]));
            default -> throw new IllegalArgumentException("请选择 a 或 x");
        }
    }
}
```

##### 验证一次完整往返

```powershell
# 自定义安装目录时取消下一行注释并修改路径
# $env:RAR_EXE = 'D:\Tools\WinRAR\Rar.exe'
javac -encoding UTF-8 CommandRunner.java WinRARUtil.java
$work = New-Item -ItemType Directory -Path ([guid]::NewGuid().ToString())
New-Item -ItemType Directory "$work/测试 目录"
'hello' | Set-Content "$work/测试 目录/data.txt"
java WinRARUtil a "$work/测试 目录" "$work/data file.rar"
java WinRARUtil x "$work/data file.rar" "$work/restored"
Get-Content "$work/restored/测试 目录/data.txt"
```

预期最后输出 `hello`。业务代码可直接调用 `WinRARUtil.compress(source, archive)` 和 `WinRARUtil.extract(archive, target)`，参数均为 `Path`。输出包放在源目录之外，解压目标的父目录必须存在。

压缩和校验分别限时 300 秒，任何非零退出码都按失败处理。失败可能留下部分文件，请在独立的新目录重跑。处理用户上传的压缩包还要隔离文件系统、限制解压体积和文件数，并检查路径与链接，不能仅凭扩展名放行。

<a id="spaces"></a>

### 案例 9：处理带空格的程序和文件路径

参考：https://www.cnblogs.com/philo-zhou/p/14225885.html

需要区分两层解析。`Runtime.exec(String)` 先按空白拆分字符串，命令里手写的引号未必能保留边界。显式启动 `cmd.exe` 后，CMD 还会处理引号、变量和特殊字符。

| 目的 | 示例 |
| --- | --- |
| 直接传路径 | `new ProcessBuilder("C:/Program Files/Tool/app.exe", "D:/my files/a.txt")` |
| 指定工作目录 | `pb.directory(new java.io.File("D:/my files"))` |
| 打开本地文件夹 | `new ProcessBuilder("explorer.exe", "D:/my files").start()` |

在交互式 CMD 中，`start "" "D:\my files"` 的第一对引号表示空窗口标题。`start` 可能在实际任务结束前返回，后台任务要等待退出码时，应直接启动目标程序。BComp 脚本中路径引号的作用见下一节。
<a id="compare"></a>

### 案例 10：Beyond Compare 批量比较文本并生成 HTML

目标是对照两个版本的文件，为每一对文件生成左右并排的差异报告。先跑通一对，再批量处理。

#### 1. 保存脚本 compare.txt

```text
log normal "%1"
text-report layout:side-by-side options:display-mismatches,line-numbers output-to:"%2" output-options:html-color "%3" "%4"
```

`display-mismatches` 只列出差异行，改成 `display-all` 可显示完整上下文。`line-numbers` 显示行号。若团队已定义非重要差异规则，可在选项中增加 `ignore-unimportant`。脚本保留引号以支持带空格的路径。

| 工具收到的参数 | 脚本用途 |
| --- | --- |
| `@脚本绝对路径` | 指定要执行的脚本，不占用 %1 |
| %1 | 写入 compare.log |
| %2 | 写入 diff.html |
| %3 | 读取左侧旧文件 |
| %4 | 读取右侧新文件 |

#### 2. 保存 CompareReport.java

Java 入口接收程序、脚本、左文件、右文件、新输出目录。内部按上表重排参数。**不要把两个输入文件传给 %1 和 %2**，它们是写入位置。使用[第六章的 CommandRunner](#runner) 等待任务完成。

```java
import java.nio.file.*;

public class CompareReport {
    public static void main(String[] args) throws Exception {
        if (args.length != 5) throw new IllegalArgumentException("程序 脚本 左文件 右文件 新输出目录");
        System.out.println(generate(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]),
                Path.of(args[3]), Path.of(args[4])));
    }

    public static Path generate(Path exe, Path script, Path left, Path right, Path target)
            throws Exception {
        exe = exe.toRealPath();
        script = script.toRealPath();
        left = left.toRealPath();
        right = right.toRealPath();
        Path dir = Files.createDirectory(target).toRealPath();
        Path report = dir.resolve("diff.html");
        CommandRunner.check(60, exe.toString(), "@" + script,
                dir.resolve("compare.log").toString(), report.toString(),
                left.toString(), right.toString());
        if (!Files.isRegularFile(report) || Files.size(report) == 0)
            throw new java.io.IOException("未生成报告，请检查 " + dir);
        return report;
    }
}
```

#### 3. 验证左右顺序

```powershell
$bc = 'C:\Program Files\Beyond Compare 5\BComp.com'
javac -encoding UTF-8 CommandRunner.java CompareReport.java
$work = New-Item -ItemType Directory -Path ([guid]::NewGuid().ToString())
'old price' | Set-Content "$work/left file.txt"
'new price' | Set-Content "$work/right file.txt"
java CompareReport "$bc" compare.txt "$work/left file.txt" "$work/right file.txt" "$work/report"
```

将 `$bc` 改为实际安装路径。打开打印出的 `diff.html`，左栏应为 old price，右栏应为 new price。退出码 0 表示报告任务成功，不能据此判断两份文件相同。排查失败时先看同目录的 `compare.log`。

#### 4. 批量比较两个目录的同名文本

沿用上面的 `$bc`，准备 `old` 和 `new` 两个子目录。以下循环以旧目录第一层的 txt 文件为准，提示缺失的对应文件，不统计仅在新目录中出现的文件。

```powershell
$out = New-Item -ItemType Directory -Path ([guid]::NewGuid().ToString())
foreach ($file in Get-ChildItem ./old -File -Filter *.txt) {
    $right = Join-Path ./new $file.Name
    if (!(Test-Path -LiteralPath $right -PathType Leaf)) {
        Write-Warning "缺少 $right"
        continue
    }
    java CompareReport "$bc" compare.txt $file.FullName "$right" "$out/$($file.BaseName)"
    if ($LASTEXITCODE -ne 0) { throw "比较失败 $file" }
}
```

<a id="pipeline"></a>

#### 5. 生成报告后打包（ReportJob.java）

将两个模板组合成一次任务。输出目录由任务独占，只将 `diff.html` 放进压缩包，日志留在本地。报告本身包含源文件内容，下载权限应与输入文件一致。

```java
import java.nio.file.*;

public class ReportJob {
    public static void main(String[] args) throws Exception {
        if (args.length != 5) throw new IllegalArgumentException("程序 脚本 左文件 右文件 新任务目录");
        Path job = Files.createDirectory(Path.of(args[4])).toRealPath();
        Path report = CompareReport.generate(Path.of(args[0]), Path.of(args[1]),
                Path.of(args[2]), Path.of(args[3]), job.resolve("report"));
        Path archive = job.resolve("report.rar");
        WinRARUtil.compress(report, archive);
        System.out.println(archive);
    }
}
```

沿用第 3 节的变量和样例文件。最后一行应为 `True`，表示解压得到的报告与原文件内容相同。

```powershell
javac -encoding UTF-8 CommandRunner.java CompareReport.java WinRARUtil.java ReportJob.java
if ($LASTEXITCODE -ne 0) { throw '编译失败' }
java ReportJob "$bc" compare.txt "$work/left file.txt" "$work/right file.txt" "$work/job"
if ($LASTEXITCODE -ne 0) { throw '报告任务失败' }
java WinRARUtil x "$work/job/report.rar" "$work/restored"
if ($LASTEXITCODE -ne 0) { throw '解压失败' }
(Get-FileHash "$work/job/report/diff.html").Hash -eq (Get-FileHash "$work/restored/diff.html").Hash
```

[脚本语法参考](https://www.scootersoftware.com/v4help/scripting_reference.html) · [原案例来源](https://blog.csdn.net/m0_37727363/article/details/105823518)

<a id="scripts"></a>

## 十、执行本地与远程脚本

### 1. 核心原理

Java 调用系统命令的方式主要有两种：**`Runtime.getRuntime().exec()`**、 **`ProcessBuilder`**两者都能执行 Linux 命令或 `.sh` 脚本。

当需要在 Windows 上运行 Java 程序控制远程 Linux 服务器时，可**使用 JSch 库**。

---

### 2. 前提准备

假设你有一个脚本：

```
/home/gouwe/test.sh
```

内容如下：

```bash
#!/bin/bash
echo "当前时间：$(date)"
echo "参数1：$1"
```

用 `/bin/bash script.sh` 调用时，脚本需要可读。若要通过路径直接执行，还需要正确的 shebang、可执行权限以及允许执行的文件系统。

```bash
chmod +x /home/gouwe/test.sh
```

---

### 3. 本地调用方式（复用第六章 CommandRunner）

```java
public class RunShell {
    public static void main(String[] args) throws Exception {
        CommandRunner.check(30, "/bin/bash", "/home/gouwe/test.sh", "Hello from Java");
    }
}
```

---

### 4. 如果脚本需要管理员权限（sudo）

你可以在命令数组中加上：

```java
String[] cmd = {"sudo", "-n", "/home/gouwe/test.sh", "arg1"};
```

> 后台任务使用非交互模式。由管理员仅授权指定账户运行固定脚本，并限制脚本的写权限。

---

### 5. 调用远程 Linux 脚本

如果你想在 Windows 上运行 Java 程序，远程执行 Linux 脚本：

- 可以通过 **SSH** 调用，比如用：
  - **JSch（纯 Java SSH 库）**
  - **Apache Mina SSHD**
  - 或调用系统 `ssh` 命令。

#### 示例（使用 JSch 连接远程服务器执行脚本）

项目需要引入提供 `com.jcraft.jsch` 包的 JSch 依赖，例如 Maven 坐标 `com.github.mwiede:jsch`（本例用 0.2.21 编译验证）。选择项目批准的版本，预先核验并保存主机公钥，替换示例主机和脚本路径。凭据由运行环境注入。

```java
import com.jcraft.jsch.*;

public class SSHExample {
    public static void main(String[] args) throws Exception {
        String host = "192.168.1.100";
        String user = System.getenv("SSH_USER");
        String password = System.getenv("SSH_PASSWORD");
        String command = "/home/gouwe/test.sh Hello";

        JSch jsch = new JSch();
        jsch.setKnownHosts(System.getProperty("user.home") + "/.ssh/known_hosts"); // 预先核验主机指纹
        Session session = jsch.getSession(user, host, 22);
        session.setPassword(password);
        session.setConfig("StrictHostKeyChecking", "yes");
        ChannelExec channel = null;
        try {
            session.connect(10_000);
            channel = (ChannelExec) session.openChannel("exec");
            channel.setCommand(command);
            channel.setInputStream(null);
            channel.setOutputStream(System.out, true);
            channel.setErrStream(System.err, true);
            channel.connect(10_000);
            long start = System.nanoTime();
            while (!channel.isClosed()) {
                if (System.nanoTime() - start >= java.util.concurrent.TimeUnit.SECONDS.toNanos(60))
                    throw new java.util.concurrent.TimeoutException("等待远程脚本超时");
                Thread.sleep(100);
            }
            int code = channel.getExitStatus();
            if (code != 0) throw new java.io.IOException("远程退出状态 " + code);
        } finally {
            if (channel != null) channel.disconnect();
            session.disconnect();
        }
    }
}
```

会话连接、通道连接和等待远端退出分别计时。断开 SSH 连接不能保证远端任务已经停止，重要任务还要在远端设置时限并提供状态查询。

<a id="summary"></a>

## 十一、总结与选型建议

| 场景                       | 推荐方案                                  |
| :------------------------- | :---------------------------------------- |
| 简单本地命令，偶尔执行     | `ProcessBuilder` + 手动处理流             |
| 需要超时、异步、健壮性     | **Apache Commons Exec**                   |
| 调试、命令行工具、快速验证 | `ProcessBuilder.inheritIO()`              |
| 远程执行 Linux 命令        | JSch 或 SSH 命令调用                      |
| 音视频处理、大量数据       | `ProcessBuilder` + 异步 + 超时 + 日志记录 |
| 生产环境通用封装           | 优先用第六章 `CommandRunner`，结合第八章管理任务   |

### 提交代码前自查

- [ ] 程序路径由部署配置决定，参数逐项传递，工作目录可控。
- [ ] stdin 有明确的结束方式，stdout 和 stderr 都有去向。
- [ ] 明确哪些退出码代表成功，验收本次生成的产物。
- [ ] 区分执行超时、读取超时与线程中断，避免失败后重复发布。
- [ ] 在目标账户下验证路径、权限和编码，日志中没有敏感参数。

[返回目录](#index)

## 参考资料

- [Oracle Docs - ProcessBuilder](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/ProcessBuilder.html)
- [Apache Commons Exec](https://commons.apache.org/proper/commons-exec/)
- [JSch - Java Secure Channel](http://www.jcraft.com/jsch/)
