# Runtime执行CMD-Shell命令

> **定位**：从入门 → 进阶 → 生产实践
>
> **适用人群**：Java 后端 / 运维自动化 / 工具开发
>
> **目标**：
>
> - 正确、安全地在 Java 中执行 CMD / Shell 命令
> - 避免死锁、乱码、阻塞、注入等经典坑
> - 能在生产环境中“放心用”

## 章节目录

| 学习路线 | 章节 |
| --- | --- |
| 基础 API | [一、方式对比](#choice) · [二、Runtime](#runtime) · [三、ProcessBuilder](#builder) |
| 平台与封装 | [四、CMD 与 Shell](#platform) · [五、Commons Exec](#commons) · [六、工具类](#tools) |
| 排障与上线 | [七、常见陷阱](#debug) · [八、安全与生产实践](#production) |
| 应用实战 | [九、实用案例](#examples) · [十、本地和远程脚本](#scripts) · [选型总结](#summary) |

**按任务查代码**　[异步执行与退出码](#exec-demo) · [通用执行器](#runner) · [FFmpeg](#ffmpeg) · [WinRAR 压缩解压](#rar) · [路径含空格](#spaces) · [Beyond Compare 批量报告](#compare)

> 原有示例按知识点演示。要直接运行新增模板，请用 JDK 17，按类名保存为 UTF-8 的 `.java` 文件。Commons Exec 示例独立运行，两个 Windows 工具共用第六章的 `CommandRunner.java`。下文 PowerShell 命令均在源码所在目录执行。

## 整体知识地图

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

> **学习建议**：先完整看一遍 → 再回到对应章节查用法。

---

## 前言

在 Java 中执行外部命令（系统命令、脚本、第三方工具）有两种主流 API：

| API              | 特点                 | 推荐度         |
| :--------------- | :------------------- | :------------- |
| `Runtime.exec()` | 古老、简洁、但缺陷多 | ❌ 不推荐新项目 |
| `ProcessBuilder` | 灵活、可控、安全     | ✅ **首选**     |

两者都返回 `Process` 对象，用于控制子进程（输入输出流、退出码、销毁等）。

---

<a id="choice"></a>

## 一、Java 执行外部命令的方式对比

| 特性 / 项目      | Runtime.exec()                                           | ProcessBuilder                                               |
| ---------------- | -------------------------------------------------------- | ------------------------------------------------------------ |
| **推荐程度**     | ❌ 不推荐新项目                                           | ✅ **推荐方式**                                               |
| **参数传递**     | 支持字符串或字符串数组                                   | 支持独立参数，仍需校验输入                |
| **环境变量设置** | 不能直接设置，需通过 `String[] envp` 参数传入            | 可通过 `pb.environment().put(key, value)` 动态修改,更灵活    |
| **工作目录**     | 默认当前进程工作目录，可在第三个参数传入 `File` 对象指定 | 可通过 `pb.directory(File)` 设置,可独立指定运行路            |
| **错误输出合并** | 不支持直接合并                                           | 可通过 `pb.redirectErrorStream(true)` 合并标准输出和错误输出 |
| **输出读取**     | 需手动获取 `Process.getInputStream()`                    | 可重定向到文件 / 继承父进程，如 `pb.redirectOutput(File)`    |
| **执行结果**     | 仅返回 `Process` 对象，需要自行处理流                    | 同样返回 `Process`，但支持更多控制                           |
| **可维护性**     | 较差                                                     | 较高                                                         |
| **错误处理**     | 不支持自动捕获                                           | 可通过异常或合并流方式处理                                   |

> 🔥 **重点**：：新代码一律使用 `ProcessBuilder`。

---

<a id="runtime"></a>

## 二、Runtime.exec() 详解（理解即可，不建议新项目使用）

### 1. 基本用法

```java
// Windows 内部命令必须通过 cmd /c
Process process = Runtime.getRuntime().exec("cmd /c dir");

// Linux 外部命令 数组形式传递参数可避免空格和特殊字符问题
Process process = Runtime.getRuntime().exec(new String[]{"/bin/sh", "-c", "ls -l"});
```

> windows cmd
>
> - `/c`：执行后关闭
> - `/k`：执行后不关闭（交互场景）



### 2. 输出流阻塞（最经典坑）

> ⚠️ **易错点**：子进程的 stdout / stderr 缓冲区有限，如果父进程不读取，子进程会阻塞等待，导致程序“卡死”。

**正确做法**：异步并发读取两个流。

```java
// JDK 9+
new Thread(() -> process.getInputStream().transferTo(System.out)).start();
new Thread(() -> process.getErrorStream().transferTo(System.err)).start();

// JDK 8 兼容方案（手动复制流）
// 使用方式
copyStream(process.getInputStream(), System.out);
copyStream(process.getErrorStream(), System.err);
private static void copyStream(InputStream in, OutputStream out) {
    new Thread(() -> {
        try (BufferedInputStream bis = new BufferedInputStream(in)) {
            byte[] buffer = new byte[1024];
            int len;
            while ((len = bis.read(buffer)) != -1) {
                out.write(buffer, 0, len);
                out.flush();
            }
        } catch (IOException e) { /* log */ }
    }).start();
}
```



### 3. 获取退出值

```java
int exitCode = process.waitFor();   // 阻塞等待
// 0 表示成功，非0表示失败
```

---

### 4.设置环境变量

```java
Process p = Runtime.getRuntime().exec(cmdArray, envp, workDir);
```

windows 

```java
String[] cmd = {"cmd.exe", "/c", "echo %MY_VAR%"};
String[] envp = {"MY_VAR=HelloFromJava"};
File workDir = new File("C:\\temp");
Process process = Runtime.getRuntime().exec(cmd, envp, workDir);
```



linux:

```java
public class RuntimeEnvExample {
    public static void main(String[] args) throws Exception {
        // 命令（Linux 示例，Windows 可改为 cmd /c echo）
        String[] cmd = {"/bin/bash", "-c", "echo $MY_VAR"};

        // 设置环境变量（格式 "KEY=VALUE"）
        String[] envp = {"MY_VAR=HelloFromJava"};

        Process process = Runtime.getRuntime().exec(cmd, envp, null);

        // 读取输出
        BufferedReader reader = new BufferedReader(
            new InputStreamReader(process.getInputStream())
        );

        String line;
        while ((line = reader.readLine()) != null) {
            System.out.println(line);
        }

        process.waitFor();
        reader.close();
    }
}
```



### 5. 完整案例（带超时控制）

> 🔥 **重点**：生产环境必须加入超时控制，防止命令永久挂起。

```java
public class RuntimeExecExample {
  public static void main(String[] args) {
    try {
      String command = getSystemCommand(); // 根据系统生成命令
      System.out.println("执行命令: " + command);
      String output = execCommand(command, 5, TimeUnit.SECONDS);
      System.out.println("命令输出：\n" + output);
    } catch (Exception e) {
      e.printStackTrace();
    }
  }

  // 根据操作系统生成测试命令
  private static String getSystemCommand() {
    String os = System.getProperty("os.name").toLowerCase();
    if (os.contains("win")) {
      return "cmd /c ping 127.0.0.1 -n 3"; // Windows ping 3次
    } else {
      return "/bin/sh -c ping -c 3 127.0.0.1"; // Linux/macOS ping 3次
    }
  }

  /** 执行命令并返回结果（带超时控制） */
  public static String execCommand(String command, long timeout, TimeUnit unit) {
    StringBuilder result = new StringBuilder();
    Process process = null;
    ExecutorService executor = Executors.newSingleThreadExecutor();

    try {
      process = Runtime.getRuntime().exec(command);
      String charset = Charset.defaultCharset().name();

      // 异步读取输出流和错误流
      Process finalProcess = process;
      Future<?> outputFuture =
          executor.submit(
              () -> {
                readStream(finalProcess.getInputStream(), result, charset, false);
                readStream(finalProcess.getErrorStream(), result, charset, true);
              });

      // 等待执行完成或超时
      boolean finished = process.waitFor(timeout, unit);
      if (!finished) {
        process.destroyForcibly(); // 超时强制终止
        result.append("[警告] 命令执行超时（已强制终止）\n");
      }

      outputFuture.get(1, TimeUnit.SECONDS); // 等待流读取完成
      result.append("\n[进程退出码]: ").append(process.exitValue());
    } catch (Exception e) {
      result.append("[执行异常]: ").append(e.getMessage()).append("\n");
    } finally {
      executor.shutdownNow();
      if (process != null) process.destroy();
    }

    return result.toString();
  }

  // 读取流内容到字符串
  private static void readStream(
      InputStream is, StringBuilder result, String charset, boolean isError) {
    try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, charset))) {
      String line;
      while ((line = reader.readLine()) != null) {
        synchronized (result) {
          result.append(isError ? "[错误] " : "").append(line).append("\n");
        }
      }
    } catch (IOException e) {
      result.append("[流读取异常]: ").append(e.getMessage()).append("\n");
    }
  }
}
```

| 功能           | 实现说明                                                     |
| -------------- | ------------------------------------------------------------ |
| ⏱ 超时控制     | 使用 `process.waitFor(timeout, TimeUnit.SECONDS)` 控制执行时长 |
| 🧵 异步读取输出 | 通过线程池异步读取 stdout 与 stderr，防止阻塞                |
| 🧹 安全退出     | 超时后强制销毁子进程 `process.destroyForcibly()`             |
| 🔤 编码兼容     | 自动识别系统默认编码，避免中文乱码                           |
| 🪶 可扩展       | 可轻松封装成工具类供业务调用                                 |



<a id="builder"></a>

## 三、ProcessBuilder 详解（核心重点）

### 1. 基础用法

```java
// Windows
ProcessBuilder pb = new ProcessBuilder("cmd", "/c", "dir");
// Linux
ProcessBuilder pb = new ProcessBuilder("/bin/sh", "-c", "ls -l");
Process process = pb.start();
```

### 2. 核心功能配置

```java
// 设置工作目录
pb.directory(new File("/home/user"));

// 合并错误流到标准输出（强烈推荐）
pb.redirectErrorStream(true);

// 设置环境变量
Map<String, String> env = pb.environment();
env.put("APP_ENV", "production");
env.remove("TEMP");

// 重定向输出到文件
pb.redirectOutput(ProcessBuilder.Redirect.to(new File("out.log")));
```



> 🔥 **重点**：`redirectErrorStream(true)` 是生产环境默认选项，能避免单独处理 stderr，简化并发读取逻辑。

```java
ProcessBuilder pb = new ProcessBuilder();

// 创建ProcessBuilder对象并设置命令
pb.command("cmd.exe", "/c", "echo %MY_VAR%");
// pb.command("/bin/bash", "-c", "echo $MY_VAR"); // Linux版本

// 设置环境变量
pb.environment().put("MY_VAR", "HelloFromProcessBuilder");
// 设置工作目录
pb.directory(new File("F:\\gg\\ing"));

// 合并错误流和输出流
pb.redirectErrorStream(true);

// 启动进程
Process process = pb.start();

// 读取输出
try (BufferedReader reader =
        new BufferedReader(new InputStreamReader(process.getInputStream(), "GBK"))) {
    reader.lines().forEach(System.out::println);
}

process.waitFor();
```




### 3.ProcessBuilder IO 处理

`ProcessBuilder` 在启动外部进程时，**核心难点不在命令本身，而在 IO（输入 / 输出 / 错误流）处理**。

Java 为子进程提供了三类 IO 处理方式：

| 方式                | 说明                             | 适用场景                 |
| :------------------ | :------------------------------- | :----------------------- |
| **默认 PIPE**       | Java 代码通过流读取              | 需要解析输出内容         |
| **Redirect 到文件** | 输出直接写入文件                 | 日志量大、无需实时读取   |
| **inheritIO()**     | 子进程 IO 直接绑定到父进程控制台 | 调试、本地工具、CLI 程序 |



其中，**`inheritIO()` 是最简单、最容易忽略但非常实用的一种方式**。

java

```java
pb.inheritIO();   // 等价于下面三行
// pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
// pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
// pb.redirectError(ProcessBuilder.Redirect.INHERIT);
```

✅ **优点**：代码极简，无阻塞风险，输出实时显示
❌ **缺点**：无法程序化获取输出，不适合后台服务

📌 **执行效果等同于你在终端里直接敲这条命令**

**典型使用场景**：

```java
// 编译项目
new ProcessBuilder("mvn", "clean", "package").inheritIO().start().waitFor();

// 音视频转码
new ProcessBuilder("ffmpeg", "-i", "in.mp4", "out.mp3").inheritIO().start();
```

> ⚠️ **易错点**：使用 `inheritIO()` 后不要再调用 `getInputStream()`，否则无意义。

> inheritIO vs redirectErrorStream
>
> | 组合方式                                    | 实际效果                 |
> | ------------------------------------------- | ------------------------ |
> | `inheritIO()`                               | stdout / stderr 各自输出 |
> | `redirectErrorStream(true)`                 | stderr 合并到 stdout     |
> | `inheritIO()` + `redirectErrorStream(true)` | ❌ 无意义                 |
> | `inheritIO()` + `redirectOutput(File)`      | ⚠️ 后者覆盖前者           |
>
> 📌 **inheritIO 是一次性全继承，优先级低于单独 redirect**



### 4.ProcessBuilder 完整案例（5 种典型场景）

- 重定向输出到文件 + 环境变量 + 超时
- `inheritIO()` 直接控制台输出
- 内存中并发读取 stdout/stderr（避免死锁）
- 向子进程 stdin 写入数据（交互式命令）
- 合并错误流后单流读取

```java
/** ProcessBuilder 完整用法学习指南. 
假设在 'target/other-program.jar' 存在一个可执行的 JAR 文件. 
*/
public class ProcessBuilderCompleteStudy {

  // --- 全局配置 ---
  private static final Duration PROCESS_TIMEOUT = Duration.ofSeconds(10);
  private static final Path BASE_DIR = Paths.get(System.getProperty("user.dir"));
  private static final Path JAR_PATH = BASE_DIR.resolve("target").resolve("other-program.jar");
  private static final String JAVA_EXECUTABLE =
      Paths.get(System.getProperty("java.home"), "bin", "java").toString();

  public static void main(String[] args) throws Exception {

    // 确保我们的演示 JAR 存在
    if (!JAR_PATH.toFile().exists()) {
      System.err.println("错误: 演示 JAR 文件未找到: " + JAR_PATH.toAbsolutePath());
      System.err.println("请先准备一个可运行的 'target/other-program.jar' 以运行此示例.");
      // return; // 在实际运行中取消注释
    }

    runExample1_RedirectToFileAndEnv(); 
    runExample2_InheritIO();
    runExample3_ReadOutputInMemory();
    runExample4_WriteToInput();
    runExample5_MergeErrorStream();
  }

  /**
   * 示例 1: 重定向 I/O 到文件, 传递参数, 并设置环境变量.
   *
   * <p>适用场景: 运行批处理作业, 记录日志, 不需要与进程实时交互.
   */
  public static void runExample1_RedirectToFileAndEnv() throws IOException {
    printHeader("示例 1: 重定向 I/O 到文件, 设置环境变量, 异步超时");

    Path outputFile = BASE_DIR.resolve("example1.output.log");
    Path errorFile = BASE_DIR.resolve("example1.error.log");

    // 1. 构建命令 (包含 JAR 的参数)
    List<String> command =
        List.of(
            JAVA_EXECUTABLE,
            "-jar",
            JAR_PATH.toString(),
            "arg1", // 传递给 JAR 的参数
            "--error" // 模拟一个产生错误的参数
            );
    ProcessBuilder pb = new ProcessBuilder(command);

    // 2. 设置工作目录
    pb.directory(BASE_DIR.toFile());

    // 3. 设置环境变量 (关键优化)
    Map<String, String> env = pb.environment();
    env.put("MY_CUSTOM_VAR", "HelloFromProcessBuilder"); // 添加或修改环境变量
    // env.remove("PATH"); // 也可以移除变量

    // 4. 重定向 I/O (追加模式)
    pb.redirectOutput(ProcessBuilder.Redirect.appendTo(outputFile.toFile()));
    pb.redirectError(ProcessBuilder.Redirect.appendTo(errorFile.toFile()));

    Process process = null;
    try {
      process = pb.start();
      ProcessHandle handle = process.toHandle();
      System.out.println("  [示例 1] 进程启动, PID: " + handle.pid());

      // 5. 异步等待和超时 (v3 优化)
      CompletableFuture<ProcessHandle> onExit =
          handle.onExit().orTimeout(PROCESS_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);

      onExit.get(); // 阻塞等待, 直到进程退出或超时

      System.out.println("  [示例 1] 进程结束, 退出码: " + process.exitValue());
      System.out.println("  [示例 1] 输出已追加到: " + outputFile.getFileName());
      System.out.println("  [示例 1] 错误已追加到: " + errorFile.getFileName());

    } catch (Exception e) {
      e.printStackTrace();
    }
  }

  /** 示例 2: 继承 I/O. * 适用场景: 运行一个工具 (如 'mvn', 'git', 'npm'), 并希望其输出/错误/输入直接连接到当前 Java 程序的控制台. */
  public static void runExample2_InheritIO() {
    printHeader("示例 2: 继承 I/O (输出将直接显示在下方)");

    ProcessBuilder pb =
        new ProcessBuilder(JAVA_EXECUTABLE, "-jar", JAR_PATH.toString(), "arg-for-inherit");

    // 关键: 将子进程的 stdout, stderr, stdin
    //       与当前 Java 进程的 System.out, System.err, System.in 绑定.
    pb.inheritIO();

    try {
      Process process = pb.start();

      // 对于 inheritIO, 我们通常只关心它何时结束.
      int exitCode = process.waitFor();

      System.out.println("\n  [示例 2] 继承的进程结束, 退出码: " + exitCode);

    } catch (Exception e) {
      e.printStackTrace();
    }
  }

  /**
   * 示例 3: 在内存中读取 I/O (标准输出和标准错误). 
   * 适用场景: 运行一个命令并需要捕获其输出 (例如, 运行 'git status') 以在 Java 程序中解析结果. 
   * 陷阱警告: 必须并发读取 stdout 和 stderr, 否则可能导致死锁! (如果子进程写满了 stdout 缓冲区, 它会等待被读取, 此时如果主线程在等待读取 stderr,
   * 双方将永远等待下去).
   */
  public static void runExample3_ReadOutputInMemory() {
    printHeader("示例 3: 在内存中读取 I/O (并发读取)");

    ProcessBuilder pb =
        new ProcessBuilder(
            JAVA_EXECUTABLE,
            "-jar",
            JAR_PATH.toString(),
            "arg-for-memory",
            "--error" // 确保 stderr 也有输出
            );

    Process process = null;
    try {
      process = pb.start();

      // 关键: 不使用 redirect. 而是获取输入流.
      InputStream stdOutStream = process.getInputStream();
      InputStream stdErrStream = process.getErrorStream();

      // 使用 CompletableFuture 异步读取流 (避免死锁)
      CompletableFuture<String> stdOutFuture = readStreamAsync(stdOutStream);
      CompletableFuture<String> stdErrFuture = readStreamAsync(stdErrStream);

      // 等待进程结束
      boolean finished = process.waitFor(PROCESS_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);

      if (!finished) {
        System.err.println("  [示例 3] 进程超时!");
        forcefullyTerminate(process);
      } else {
        // 等待异步读取完成
        String output = stdOutFuture.get();
        String error = stdErrFuture.get();

        System.out.println("  [示例 3] 进程结束, 退出码: " + process.exitValue());
        System.out.println(
            "  [示例 3] 捕获的 Stdout:\n--- (stdout) ---\n" + output + "--- (stdout end) ---");
        System.out.println(
            "  [示例 3] 捕获的 Stderr:\n--- (stderr) ---\n" + error + "--- (stderr end) ---");
      }

    } catch (Exception e) {
      e.printStackTrace();
    }
  }

  /**
   * 示例 4: 向进程写入数据 (标准输入 stdin). 
   * 适用场景: 运行需要交互式输入的程序 (例如, 提示输入 'yes/no'). 这里我们使用一个简单的系统命令 'cat -n'
   * (Linux/macOS) 或 'findstr /N ^' (Windows) 来演示, 它们会给输入加上行号并回显.
   */
  public static void runExample4_WriteToInput() {
    printHeader("示例 4: 向进程写入 Stdin (管道输入)");

    // 构造一个能回显 stdin 的 OS 特定命令
    boolean isWindows = System.getProperty("os.name").toLowerCase().startsWith("windows");
    List<String> command = isWindows ? List.of("cmd", "/c", "findstr /N ^") : List.of("cat", "-n");

    ProcessBuilder pb = new ProcessBuilder(command);
    Process process = null;

    try {
      process = pb.start();

      // 1. 获取进程的输出流 (即它的 stdin)
      OutputStream stdin = process.getOutputStream();
      // 2. 获取进程的输入流 (即它的 stdout)
      InputStream stdout = process.getInputStream();

      // 3. 异步读取进程的 stdout (这样我们写入时它就不会阻塞)
      CompletableFuture<String> outputFuture = readStreamAsync(stdout);

      // 4. (在主线程) 向进程的 stdin 写入数据
      // 使用 try-with-resources 确保流被关闭
      try (BufferedWriter writer =
          new BufferedWriter(new OutputStreamWriter(stdin, StandardCharsets.UTF_8))) {
        writer.write("这是第一行\n");
        writer.write("这是第二行\n");
        writer.write("Hello Process!\n");

        // 关键: 必须 flush() 和 close()
        // close() 会向子进程发送 EOF (文件结束) 信号,
        // 告诉 'cat' 或 'findstr' 我们已经写完了.
      }

      // 5. 等待进程终止
      process.waitFor(PROCESS_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);

      // 6. 获取异步读取的结果
      String output = outputFuture.get();
      System.out.println("  [示例 4] 进程结束, 退出码: " + process.exitValue());
      System.out.println("  [示例 4] 进程的响应 (带行号):\n" + output);

    } catch (Exception e) {
      e.printStackTrace();
    }
  }

  /** 示例 5: 合并标准错误到标准输出. * 适用场景: 类似 示例 3, 但你不在乎输出是来自 stdout 还是 stderr, 你只想按时间顺序捕获所有输出. */
  public static void runExample5_MergeErrorStream() {
    printHeader("示例 5: 合并 Stderr 到 Stdout");

    ProcessBuilder pb =
        new ProcessBuilder(
            JAVA_EXECUTABLE, "-jar", JAR_PATH.toString(), "arg-for-merge", "--error" // 产生 stderr 输出
            );

    // 关键: 将 stderr 合并到 stdout
    pb.redirectErrorStream(true);

    Process process = null;
    try {
      process = pb.start();

      // 因为合并了, 我们只需要读取 getInputStream()
      InputStream mergedStream = process.getInputStream();

      // 注意: getErrorStream() 现在将返回 null
      // InputStream stdErrStream = process.getErrorStream(); // (stdErrStream == null)

      CompletableFuture<String> mergedOutputFuture = readStreamAsync(mergedStream);

      if (!process.waitFor(PROCESS_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
        System.err.println("  [示例 5] 进程超时!");
        forcefullyTerminate(process);
      } else {
        String output = mergedOutputFuture.get();
        System.out.println("  [示例 5] 进程结束, 退出码: " + process.exitValue());
        System.out.println(
            "  [示例 5] 捕获的合并后输出:\n--- (merged output) ---\n" + output + "--- (merged end) ---");
      }

    } catch (Exception e) {
      e.printStackTrace();
    }
  }

  // --- 辅助方法 ---

  /** (辅助) 打印一个清晰的标题头 */
  private static void printHeader(String title) {
    System.out.println("\n" + "===========================");
    System.out.println(" " + title);
    System.out.println("===========================");
  }

  /** (辅助) 健壮地终止一个进程 (先礼后兵) */
  private static void forcefullyTerminate(Process process) {
    if (process == null || !process.isAlive()) {
      return;
    }
    try {
      System.err.println("  [辅助] 尝试正常终止 (SIGTERM)...");
      process.destroy();
      if (!process.waitFor(2, TimeUnit.SECONDS)) {
        System.err.println("  [辅助] 正常终止失败, 强制终止 (SIGKILL)...");
        process.destroyForcibly();
      } else {
        System.err.println("  [辅助] 进程已终止.");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      process.destroyForcibly();
    }
  }

  /**
   * (辅助) 异步读取 InputStream 并返回一个包含其所有内容的 String 的 Future. 这是处理进程流以避免死锁的标准模式 (又名 "StreamGobbler").
   */
  private static CompletableFuture<String> readStreamAsync(InputStream is) {
    // 使用 supplyAsync 在 Java 公共的 ForkJoinPool 中运行此任务
    return CompletableFuture.supplyAsync(
        () -> {
          try (BufferedReader reader =
              new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            // readLine() 是阻塞的, 这就是为什么它必须在单独的线程中
            return reader.lines().collect(Collectors.joining(System.lineSeparator()));
          } catch (IOException e) {
            return "读取流时出错: " + e.getMessage();
          }
        });
  }
}

```



<a id="platform"></a>

## 四、平台差异与命令执行机制（难点）

### 1. 内部命令 vs 外部命令

| 类型     | 说明            | 示例                 | 调用方式                                               |
| :------- | :-------------- | :------------------- | :----------------------------------------------------- |
| 内部命令 | 集成在 shell 中 | `dir`, `echo`, `cd`  | 必须通过解释器：`cmd /c dir` 或 `/bin/sh -c "cd /tmp"` |
| 外部命令 | 独立可执行文件  | `ping`, `ls`, `java` | 可直接调用：`new ProcessBuilder("ping", "127.0.0.1")`  |



### Windows
- 内部命令如 `dir`, `echo` 必须通过 `cmd.exe` 解释执行。
- 外部程序（如 `notepad.exe ping`）可直接调用。

```cmd
cmd /c dir       // 执行后关闭窗口
cmd /k dir       // 执行后保持窗口

/c → 批处理或快捷方式一次性命令。
/k → 调试或希望执行后继续操作。
/q → 输出干净，不想显示“Microsoft Windows”开头。
/s → 命令里有引号或特殊字符时用，防止报错。
```

### Linux / macOS

- Shell 命令通过 `/bin/sh` 或 `/bin/bash` 执行。

```bash
/bin/sh -c "ls -l | grep txt"
```

---

### 环境变量作用

- **`PATH`**：系统查找可执行文件的目录列表
- **`PATHEXT`**：Windows 下自动补全的文件扩展名（.exe, .bat 等）
- 示例：输入 `ping` 时，系统会在 `PATH` 目录中查找 `ping.exe`
- 对于不同的操作系统来说， 环境变量的处理可能会有一些不统一的地方， 比如说： 不区分大小写 等等。

> 环境变量不生效排查
>
> + 环境变量未生效  通过**检查打印当时环境变量**
> + **检查环境变量是否配置**或者i**dea重启，生效变量**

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
| **查看当前 Shell**                              | 无直接命令                                          | `echo $SHELL`                                       | 显示当前使用的 shell                    |
| **查看用户所有环境变量（包含 shell 脚本配置）** | 无直接命令                                          | `set`                                               | 包括系统变量和用户自定义变量            |
| **配置/修改环境变量**                           | 系统界面：控制面板 → 系统 → 高级系统设置 → 环境变量 | 编辑 `~/.bashrc`, `~/.bash_profile`, `/etc/profile` | 修改后 Linux 用 `source ~/.bashrc` 生效 |



Java 获取环境变量的方式也很简单：

```java
//System.getEnv()  得到所有的环境变量
//System.getEnv(key) 得到某个环境变量的值

Map map = System.getenv();
    Iterator it = map.entrySet().iterator();
    while(it.hasNext()) {
        Entry entry = (Entry)it.next();
        System.out.print(entry.getKey()+"=");
        System.out.println(entry.getValue());
    }
```

 系统变量除了可以获取之外， 还可以通过System.setProperty(key, value)  的方式设置自己需要的系统变量。

默认情况下， java 设置了哪些系统变量：

```java
//System.getProperties()  得到所有的系统变量
//System.getProperty(key)  得到某个系统变量的值   

Properties properties = System.getProperties();
    Iterator it =  properties.entrySet().iterator();
    while(it.hasNext()){
        Entry entry = (Entry)it.next();
        System.out.print(entry.getKey()+"=");
        System.out.println(entry.getValue());
}
```

```java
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
java.ext.dirs 一个或多个扩展目录的路径
os.name 操作系统的名称
os.arch 操作系统的架构
os.version 操作系统的版本
file.separator 文件分隔符(在 UNIX 系统中是"/")
path.separator 路径分隔符(在 UNIX 系统中是":")
line.separator 行分隔符(在 UNIX 系统中是"/n")
user.name 用户的账户名称
user.home 用户的主目录
user.dir 用户的当前工作目录
```

### Windows常用命令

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

------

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
| `netstat -ano` | 查看端口占用与PID   | `netstat -ano            |
| `tracert`      | 跟踪网络路径        | `tracert www.google.com` |
| `nslookup`     | 查询DNS解析         | `nslookup www.baidu.com` |
| `arp -a`       | 查看局域网ARP缓存表 | `arp -a`                 |
| `route print`  | 查看路由表          | `route print`            |

------

#### 四、程序运行相关（Java开发非常常用）

| 命令                | 说明             | 示例                            |
| ------------------- | ---------------- | ------------------------------- |
| `javac`             | 编译 Java 源码   | `javac Hello.java`              |
| `java`              | 运行 Java 程序   | `java Hello`                    |
| `mvn compile`       | Maven 编译       | `mvn compile`                   |
| `mvn clean package` | Maven 打包       | `mvn clean package -DskipTests` |
| `java -jar`         | 运行 jar 文件    | `java -jar app.jar`             |
| `set PATH`          | 临时添加环境变量 | `set PATH=%PATH%;C:\Java\bin`   |

------

####  五、系统管理与调试命令

| 命令           | 说明           | 示例                           |
| -------------- | -------------- | ------------------------------ |
| `chkdsk`       | 检查磁盘       | `chkdsk C:`                    |
| `sfc /scannow` | 系统文件修复   | `sfc /scannow`                 |
| `shutdown`     | 关机/重启      | `shutdown /r /t 0`（立即重启） |
| `taskmgr`      | 打开任务管理器 | `taskmgr`                      |
| `services.msc` | 打开服务管理器 | `services.msc`                 |
| `regedit`      | 打开注册表     | `regedit`                      |

------

#### 六、实用技巧（开发常用快捷用法）

| 功能             | 命令                     | 说明                     |
| ---------------- | ------------------------ | ------------------------ |
| 一行执行多个命令 | `cmd1 && cmd2`           | 前成功才执行后面         |
| 忽略错误继续执行 | `cmd1 & cmd2`            | 不论成功失败都继续       |
| 重定向输出       | `> log.txt / >> log.txt` | 输出写入文件             |
| 管道传递         | `cmd1 | cmd2`            | 前命令输出作为后命令输入 |
| 暂停执行         | `pause`                  | 等待按键继续             |
| 执行脚本         | `mytool.bat`             | 执行批处理文件           |



#### 七、Java 项目常用 CMD 实践示例

##### 1️⃣ 编译 + 运行 Java 文件

```cmd
cd C:\Users\gouwe\Desktop\mytool && javac PortChecker.java && java PortChecker
```

##### 2️⃣ 查看某端口是否被占用

```cmd
netstat -ano | findstr :8080
```

##### 3️⃣ 杀掉占用端口的进程

```cmd
for /f "tokens=5" %a in ('netstat -ano ^| findstr :8080') do taskkill /F /PID %a
```

##### 4️⃣ 打包并运行 Spring Boot 应用

```cmd
mvn clean package -DskipTests && java -jar target\myapp.jar
```

------

####  八、批处理脚本示例（保存为 `.bat`）

```bat
@echo off
echo 编译并运行 Java 程序...
cd C:\Users\gouwe\Desktop\mytool
javac PortChecker.java
if %errorlevel% neq 0 (
    echo 编译失败！
    pause
    exit /b
)
java PortChecker
pause
```

### Linux命令

#### **1️⃣ 文件与目录操作**

| 命令       | 作用                          | 示例                         |
| ---------- | ----------------------------- | ---------------------------- |
| `ls -lh`   | 列出文件/目录，显示大小和权限 | `ls -lh /home/user`          |
| `cd`       | 切换目录                      | `cd /opt/java`               |
| `pwd`      | 显示当前目录路径              | `pwd`                        |
| `mkdir -p` | 创建目录（可创建多级）        | `mkdir -p /opt/java/project` |
| `rm -rf`   | 删除文件或目录                | `rm -rf /tmp/test`           |
| `cp -r`    | 复制文件/目录                 | `cp -r src/ backup/`         |
| `mv`       | 移动或重命名                  | `mv old.jar new.jar`         |

------

#### **2️⃣ 文件查看与编辑**

| 命令              | 作用                 | 示例                                    |
| ----------------- | -------------------- | --------------------------------------- |
| `cat`             | 查看文件内容         | `cat pom.xml`                           |
| `less`            | 分页查看文件         | `less /var/log/syslog`                  |
| `tail -f`         | 实时查看文件新增内容 | `tail -f /opt/tomcat/logs/catalina.out` |
| `head`            | 查看文件前几行       | `head -n 20 build.log`                  |
| `grep`            | 文件内容搜索         | `grep "Exception" app.log`              |
| `vi / vim / nano` | 编辑文件             | `vim application.properties`            |

------

#### **3️⃣ 系统与进程管理**

| 命令          | 作用                   | 示例                 |
| ------------- | ---------------------- | -------------------- |
| `top`         | 实时查看系统进程/资源  | `top`                |
| `htop`        | 增强版 top，可交互操作 | `htop`               |
| `ps -ef`      | 查看进程列表           | `ps -ef              |
| `kill -9 PID` | 强制结束进程           | `kill -9 12345`      |
| `free -h`     | 查看内存使用情况       | `free -h`            |
| `df -h`       | 查看磁盘空间           | `df -h`              |
| `du -sh`      | 查看目录大小           | `du -sh /opt/tomcat` |

------

#### **4️⃣ 网络相关**

| 命令             | 作用                   | 示例                                      |
| ---------------- | ---------------------- | ----------------------------------------- |
| `ping`           | 测试网络连通性         | `ping www.baidu.com`                      |
| `netstat -tulnp` | 查看端口占用           | `netstat -tulnp                           |
| `ss -tulnp`      | 替代 netstat，查看端口 | `ss -tulnp`                               |
| `curl`           | 测试 HTTP 接口         | `curl http://localhost:8080/health`       |
| `wget`           | 下载文件               | `wget https://repo1.maven.org/maven2/...` |

------

#### **5️⃣ 压缩与归档**

| 命令                         | 作用          | 示例                                        |
| ---------------------------- | ------------- | ------------------------------------------- |
| `tar -czvf file.tar.gz dir/` | 打包并压缩    | `tar -czvf backup.tar.gz /opt/java/project` |
| `tar -xzvf file.tar.gz`      | 解压 tar.gz   | `tar -xzvf backup.tar.gz`                   |
| `zip / unzip`                | zip 压缩/解压 | `zip -r project.zip src/`                   |

------

#### **6️⃣ 权限与用户管理**

| 命令    | 作用             | 示例                               |
| ------- | ---------------- | ---------------------------------- |
| `chmod` | 修改权限         | `chmod 755 run.sh`                 |
| `chown` | 修改文件所有者   | `chown tomcat:tomcat catalina.out` |
| `sudo`  | 提升权限执行命令 | `sudo systemctl restart tomcat`    |

------

#### **7️⃣ Java 环境 & 构建相关**

| 命令                | 作用           | 示例                            |
| ------------------- | -------------- | ------------------------------- |
| `java -version`     | 查看 Java 版本 | `java -version`                 |
| `javac -version`    | 查看编译器版本 | `javac -version`                |
| `javac`             | 编译 Java 文件 | `javac HelloWorld.java`         |
| `java`              | 运行 Java 程序 | `java HelloWorld`               |
| `jar -cvf / -xvf`   | 打包/解包 jar  | `jar -cvf app.jar *.class`      |
| `mvn clean install` | Maven 构建项目 | `mvn clean install -DskipTests` |
| `gradle build`      | Gradle 构建    | `gradle build`                  |

------

#### **8️⃣ 日志与调试辅助**

| 命令                 | 作用                   | 示例                                    |
| -------------------- | ---------------------- | --------------------------------------- |
| `tail -f`            | 实时查看日志           | `tail -f /opt/tomcat/logs/catalina.out` |
| `grep -R "关键字" .` | 递归搜索               | `grep -R "Exception" ./target`          |
| `watch`              | 周期执行命令           | `watch -n 2 "ps -ef                     |
| `lsof -i :端口`      | 查看端口被哪个进程占用 | `lsof -i :8080`                         |



<a id="commons"></a>

## 五、Apache Commons Exec 进程管理


 `Apache Commons Exec` 是 Apache Commons 项目中的一个专门用于**执行外部进程**的库，它在功能上类似于 `Runtime.exec()` 或 `ProcessBuilder`，但**更强大、更安全、更易扩展**。

### 1. 为什么需要它？

`Apache Commons Exec` 是对 Java 自带进程管理 API 的高级封装，
 提供了以下功能增强：

| 功能                 | 说明                                            |
| -------------------- | ----------------------------------------------- |
| ✅ 超时控制           | 使用 `ExecuteWatchdog` 自动终止长时间运行的进程 |
| ✅ 异步执行           | 支持异步命令执行与结果回调                      |
| ✅ 环境变量与工作目录 | 灵活设置运行环境                                |
| ✅ 跨平台支持         | 同时兼容 Windows / Linux / macOS                |
| ✅ 输出流与错误流管理 | 可自定义日志记录或输出重定向                    |

> 💡 推荐用于需要执行外部命令、脚本、系统工具等的生产环境项目。

------

### 2. Maven 依赖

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

------

### 3. 核心功能示例

#### 同步执行 + 超时

```java
CommandLine cmd = new CommandLine("ping");
cmd.addArgument("www.baidu.com");
ExecuteWatchdog watchdog = ExecuteWatchdog.builder().setTimeout(java.time.Duration.ofSeconds(5)).get(); // 5秒超时
DefaultExecutor executor = DefaultExecutor.builder().get();
executor.setWatchdog(watchdog);
int exitCode = executor.execute(cmd);
```



------

#### 异步执行 + 结果回调

```java
CommandLine cmd = new CommandLine("ping").addArgument("baidu.com");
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

------

#### 捕获输出流

```java
ByteArrayOutputStream out = new ByteArrayOutputStream();
PumpStreamHandler streamHandler = new PumpStreamHandler(out);
executor.setStreamHandler(streamHandler);
executor.execute(cmd);
System.out.println(out.toString(StandardCharsets.UTF_8));
```

> 🔥 **重点**：Commons Exec 内部已经处理了并发读取流的问题，无需自己写线程。

------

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

------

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

------

### 6. 最佳实践建议

1. **优先使用 `CommandLine` 构造参数**，避免字符串拼接造成注入风险；
2. **始终使用 `ExecuteWatchdog`** 防止命令卡死；
3. **通过 `PumpStreamHandler` 捕获输出**，不要使用 `System.out` 直写；
4. **记录日志**（工具名、退出码、脱敏摘要）；
5. **针对跨平台命令封装**，在调用前判断系统类型。

------

### 7. 总结

| 功能            | 说明                                       |
| --------------- | ------------------------------------------ |
| 同步 / 异步执行 | ✅ 支持                                     |
| 超时控制        | ✅ 内置 `ExecuteWatchdog`                   |
| I/O 流管理      | ✅ `PumpStreamHandler`                      |
| 环境变量        | ✅ 支持自定义                               |
| 工作目录        | ✅ 支持设置                                 |
| 推荐场景        | 高可靠任务执行、运维脚本调用、网络工具封装 |

---

<a id="tools"></a>

## 六、Java Shell 命令工具类封装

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

### 2. 跨平台命令执行工具类（仅用于可信的固定 Shell 命令）

```java
/** 命令执行工具类：用于执行系统命令并读取输出结果 支持 Windows (cmd) 和 Unix (sh) 系统，自动适配命令解释器 */
public class CommandExecutor {

  // 默认超时时间（秒）
  private static final int DEFAULT_TIMEOUT = 30;
  // 默认字符集（Windows 常用 GBK，其他系统常用 UTF-8）
  private static final Charset DEFAULT_CHARSET =
      isWindows() ? Charset.forName("GBK") : StandardCharsets.UTF_8;

  public static void main(String[] args) {
    // 示例1：执行简单命令（Windows 示例）
    CommandExecutor.CommandResult result1 = CommandExecutor.execute("dir");
    System.out.println("示例1结果:\n" + result1);

    // 示例2：执行带参数的命令（Linux/macOS 示例）
    if (!CommandExecutor.isWindows()) {
      CommandExecutor.CommandResult result2 = CommandExecutor.execute("ls -l /tmp");
      System.out.println("\n示例2结果:\n" + result2);
    }

    // 示例3：使用命令列表（更安全的参数传递方式）
    CommandExecutor.CommandResult result3 =
        CommandExecutor.execute(
            List.of("ping", "127.0.0.1", "-n", "3") // Windows ping 3次
            // List.of("ping", "127.0.0.1", "-c", "3") // Linux/macOS ping 3次
            );
    System.out.println("\n示例3结果:\n" + result3);

    // 示例4：自定义超时和编码
    CommandExecutor.CommandResult result4 =
        CommandExecutor.execute("echo 测试中文输出", 10, TimeUnit.SECONDS, StandardCharsets.UTF_8);
    System.out.println("\n示例4结果:\n" + result4);
  }

  /**
   * 执行命令并返回结果（使用默认超时和字符集）
   *
   * @param command 命令字符串（如 "dir" 或 "ls -l"）
   * @return 命令执行结果封装对象
   */
  public static CommandResult execute(String command) {
    return execute(command, DEFAULT_TIMEOUT, TimeUnit.SECONDS, DEFAULT_CHARSET);
  }

  /**
   * 执行命令并返回结果（自定义超时）
   *
   * @param command 命令字符串
   * @param timeout 超时时间
   * @param unit 时间单位
   * @return 命令执行结果封装对象
   */
  public static CommandResult execute(String command, long timeout, TimeUnit unit) {
    return execute(command, timeout, unit, DEFAULT_CHARSET);
  }

  /**
   * 执行命令并返回结果（完全自定义参数）
   *
   * @param command 命令字符串
   * @param timeout 超时时间
   * @param unit 时间单位
   * @param charset 字符集（用于处理输出流编码）
   * @return 命令执行结果封装对象
   */
  public static CommandResult execute(
      String command, long timeout, TimeUnit unit, Charset charset) {
    // 构建跨平台命令数组
    String[] cmdArray = buildCommandArray(command);
    Process process = null;
    ExecutorService executor = Executors.newSingleThreadExecutor();
    CommandResult result = new CommandResult();

    try {
      // 启动进程
      ProcessBuilder pb = new ProcessBuilder(cmdArray).redirectErrorStream(true); // 合并错误流到标准输出
      process = pb.start();
      result.setCommand(command);

      // 异步读取输出流
      Process finalProcess = process;
      Future<String> outputFuture =
          executor.submit(() -> readInputStream(finalProcess.getInputStream(), charset));

      // 等待进程完成或超时
      boolean finished = process.waitFor(timeout, unit);
      if (!finished) {
        process.destroyForcibly(); // 超时强制终止
        result.setSuccess(false);
        result.setOutput("命令执行超时（已强制终止）");
        return result;
      }

      // 获取执行结果
      int exitCode = process.exitValue();
      result.setExitCode(exitCode);
      result.setSuccess(exitCode == 0);
      result.setOutput(outputFuture.get(1, TimeUnit.SECONDS)); // 等待输出读取完成

    } catch (TimeoutException e) {
      result.setSuccess(false);
      result.setOutput("读取命令输出超时: " + e.getMessage());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt(); // 恢复中断状态
      result.setSuccess(false);
      result.setOutput("线程被中断: " + e.getMessage());
    } catch (Exception e) {
      result.setSuccess(false);
      result.setOutput("执行命令失败: " + e.getMessage());
    } finally {
      // 确保资源释放
      if (process != null) {
        process.destroy();
      }
      executor.shutdownNow();
    }

    return result;
  }

  /**
   * 执行命令列表（适合多参数命令，避免字符串分割问题）
   *
   * @param commands 命令列表（如 ["ping", "127.0.0.1", "-n", "3"]）
   * @return 命令执行结果封装对象
   */
  public static CommandResult execute(List<String> commands) {
    return execute(commands, DEFAULT_TIMEOUT, TimeUnit.SECONDS, DEFAULT_CHARSET);
  }

  /**
   * 执行命令列表（完全自定义参数）
   *
   * @param commands 命令列表
   * @param timeout 超时时间
   * @param unit 时间单位
   * @param charset 字符集
   * @return 命令执行结果封装对象
   */
  public static CommandResult execute(
      List<String> commands, long timeout, TimeUnit unit, Charset charset) {
    if (commands == null || commands.isEmpty()) {
      CommandResult result = new CommandResult();
      result.setSuccess(false);
      result.setOutput("命令列表不能为空");
      return result;
    }

    Process process = null;
    ExecutorService executor = Executors.newSingleThreadExecutor();
    CommandResult result = new CommandResult();
    result.setCommand(String.join(" ", commands));

    try {
      // 启动进程（直接使用命令列表，不通过解释器包装）
      ProcessBuilder pb = new ProcessBuilder(commands).redirectErrorStream(true);
      process = pb.start();

      // 异步读取输出流
      Process finalProcess = process;
      Future<String> outputFuture =
          executor.submit(() -> readInputStream(finalProcess.getInputStream(), charset));

      // 等待进程完成或超时
      boolean finished = process.waitFor(timeout, unit);
      if (!finished) {
        process.destroyForcibly();
        result.setSuccess(false);
        result.setOutput("命令执行超时（已强制终止）");
        return result;
      }

      // 获取执行结果
      int exitCode = process.exitValue();
      result.setExitCode(exitCode);
      result.setSuccess(exitCode == 0);
      result.setOutput(outputFuture.get(1, TimeUnit.SECONDS));

    } catch (Exception e) {
      result.setSuccess(false);
      result.setOutput("执行命令失败: " + e.getMessage());
    } finally {
      if (process != null) process.destroy();
      executor.shutdownNow();
    }

    return result;
  }

  /** 构建跨平台命令数组（自动添加 cmd/sh 解释器） */
  private static String[] buildCommandArray(String command) {
    if (isWindows()) {
      return new String[] {"cmd.exe", "/c", command};
    } else {
      return new String[] {"/bin/sh", "-c", command};
    }
  }

  /** 读取输入流内容（带字符集处理） */
  private static String readInputStream(InputStream is, Charset charset) throws IOException {
    try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, charset))) {
      return reader.lines().collect(Collectors.joining(System.lineSeparator()));
    }
  }

  /** 判断当前系统是否为 Windows */
  private static boolean isWindows() {
    String os = System.getProperty("os.name").toLowerCase();
    return os.contains("win");
  }

  /** 命令执行结果封装类 */
  @Data
  static class CommandResult {
    private String command; // 执行的命令
    private int exitCode = -1; // 退出码（0表示成功）
    private boolean success; // 是否执行成功
    private String output; // 命令输出内容
  }
}

```

---

### 3. CMD 通过 OutputStream 连续输入命令

```java


import java.io.*;
import java.util.Scanner;

public class Test1 {

    public static void main(String[] args) {

        try {
            Runtime runtime = Runtime.getRuntime();
            String[] cmds = {"cmd", "/k"};//此处必须用/k参数
            Process exec = runtime.exec(cmds);

            BufferedReader ResultErrorBuff = new BufferedReader(new InputStreamReader(exec.getErrorStream(), "gbk"));
            BufferedReader ResultSuccessBuff = new BufferedReader(new InputStreamReader(exec.getInputStream(), "gbk"));

            //处理回显
            new Thread(() -> processingReturnValues(ResultSuccessBuff)).start();
            new Thread(() -> processingReturnValues(ResultErrorBuff)).start();


            BufferedWriter bufferedWriter = new BufferedWriter(new OutputStreamWriter(exec.getOutputStream(), "gbk"));
            Scanner scanner = new Scanner(System.in);
            while (true) {
                System.out.print("输入需要执行的命令>>>");
                String inCmd = scanner.nextLine();

                if (inCmd.equals("break")) {
                    bufferedWriter.write("exit");
                    bufferedWriter.newLine();
                    bufferedWriter.flush();
                    //等价于
                    exec.destroy();
                    break;
                }
                bufferedWriter.write(inCmd);
                bufferedWriter.newLine();//必须输入换行符  cmd默认按换行符 拆包
                bufferedWriter.flush();
            }
            System.out.println("exec.waitFor() = " + exec.waitFor());

        } catch (IOException | InterruptedException e) {
            throw new RuntimeException(e);
        }
    }
    //处理回显函数
    private static void processingReturnValues(BufferedReader ResultErrorBuff) {
        try {
            String line = null;
            while ((line = ResultErrorBuff.readLine()) != null) {
                System.out.println(line);
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        } finally {
            if (ResultErrorBuff != null) {
                try {
                    ResultErrorBuff.close();
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }
        }
    }
}

```



<a id="debug"></a>

## 七、经典陷阱与调试技巧（必读）

| 问题现象              | 根本原因                      | 解决方案                                         |
| :-------------------- | :---------------------------- | :----------------------------------------------- |
| 程序卡死、无响应      | 未读取输出流导致缓冲区满      | 并发读取 stdout 和 stderr                        |
| 命令执行无结果        | Windows 内部命令缺少 `cmd /c` | 使用 `cmd.exe /c 命令`                           |
| 中文乱码              | 编码不匹配                    | 明确指定字符集（Windows 用 GBK，Linux 用 UTF-8） |
| 路径带空格出错        | 字符串参数未正确分割          | 使用数组/列表形式传递参数                        |
| 命令注入              | 拼接用户输入                  | 参数化：`new ProcessBuilder("ping", userInput)`  |
| 进程无法终止          | 未设置超时                    | 使用 `waitFor(timeout)` 或 `ExecuteWatchdog`     |
| 脚本权限不足（Linux） | 无执行权限                    | `chmod +x script.sh`                             |



### Java解惑82 

如果你用一行命令行带上参数 slave 去运行这个程序，它会打印什么呢？如果你使用的命令行不带任何参数，它又会打印什么呢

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



解惑：

如果你使用参数 slave 来运行该程序，它就会打印出那首激动人心的名为”99 Bottles of Beer on the Wall”的童谣的歌词，这没有什么神秘的。如果你不使用该参数来运行这个程序，它会启动一个 slave 进程来打印这首歌谣，但是你看不到 slave 进程的输出。主进程会等待 slave 进程结束，然后打印出 slave进程的退出值(exit value)。根据惯例，0 值表示正常结束，所以 0 就是你可能期望该程序打印的东西。如果你运行了程序，你可能会发现该程序只会悬挂在那里，不会打印任何东西，看起来 slave 进程好像永远都在运行着。所以你可能会觉得你应该一直都能听到”99 Bottles of Beer on the Wall”这首童谣，即使是这首歌被唱走调了也是如此，但是这首歌只有 99 句，而且，电脑是很快的，你假设的情况应该是不存在的，那么这个程序出了什么问题呢？

这个秘密的线索可以在 Process 类的文档中找到，它叙述道：“由于某些本地平台只提供有限大小的缓冲，所以如果未能迅速地读取子进程(subprocess)的输出流，就有可能会导致子进程的阻塞，甚至是死锁” [Java-API]。这恰好就是这里所发生的事情：没有足够的缓冲空间来保存这首冗长的歌谣。为了确保 slave进程能够结束，父进程必须排空(drain)它的输出流，而这个输出流从 master线程的角度来看是输入流。下面的这个工具方法会在后台线程中完成这项工作：

```java
static void drainInBackground(final InputStream is) {
    new Thread(new Runnable(){
            public void run(){
            try{
                while( is.read() >= 0 );
            } catch(IOException e){
            // return on IOException
            }
    }
}).start();
```

如果我们修改原有的程序，在等待 slave 进程之前调用这个方法，程序就会打印出 0：

```java
}else{ // Master
Process process = Runtime.getRuntime().exec(COMMAND);
drainInBackground(process.getInputStream());
int exitValue = process.waitFor();
System.out.println("exit value = " + exitValue);
}
```

这里的教训是：**为了确保子进程能够结束，你必须排空它的输出流；对于错误流（error stream）也是一样**，而且它可能会更麻烦，因为你无法预测进程什么时候会倾倒（dump）一些输出到这个流中。在 5.0 版本中，加入了一个名为ProcessBuilder 的类用于排空这些流。它的 redirectErrorStream 方法将各个流合并起来，所以你只需要排空这一个流**。如果你决定不合并输出流和错误流，你必须并行地（concurrently）排空它们**。试图顺序化地（sequentially）排空它们会导致子进程被挂起。多年以来，很多程序员都被这个缺陷所刺痛。这里对于 API 计者们的教训是，Process 类应该避免这个错误，也许应该自动地排空输出流和错误流，除非用户表示要读取它们。更一般的讲，API 应该设计得更容易做出正确的事，而很难或不可能做出错误的事。

<a id="production"></a>

## 八、安全性最佳实践与生产环境接入

### 1. 命令注入防护

```java
// ❌ 极度危险
Runtime.getRuntime().exec("ping " + userInput);

// 先将 userInput 限定为获准的主机名或 IP，再独立传参
new ProcessBuilder("ping", userInput).start();
```

### 2. 资源释放

- 使用 `try-with-resources` 自动关闭流
- 在 `finally` 中调用 `process.destroy()`

### 3. 超时控制

```java
if (!process.waitFor(10, TimeUnit.SECONDS)) {
    process.destroyForcibly();
    throw new RuntimeException("命令超时");
}
```

### 4. 记录审计日志

建议记录：工具名、退出码、脱敏后的输出摘要、耗时。

### 5. 合并输出流后仍需消费输出

```java
pb.redirectErrorStream(true);
pb.redirectOutput(ProcessBuilder.Redirect.INHERIT); // 或者重定向到文件
```



---

### 6. 生产环境如何接入后台任务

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

### 案例 1：动态执行系统命令并捕获输出

```java
public static void execAndPrint(String command) throws Exception {
    Process process = new ProcessBuilder("cmd", "/c", command).start();
    try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), "GBK"))) {
        String line;
        while ((line = reader.readLine()) != null) {
            System.out.println(line);
        }
    }
    System.out.println("退出码: " + process.waitFor());
}
```

调用：

```java
execAndPrint("tasklist"); // 查看当前进程列表
execAndPrint("dir C:\\Windows"); // 查看目录
```

### 案例 2：执行多条命令（Windows）

```java
String command = "echo Start && dir && echo Done";
Process process = Runtime.getRuntime().exec(new String[]{"cmd.exe", "/c", command});
copyStream(process.getInputStream(), System.out);

// Windows 编译java 命令如下
// cd c:\Users\gouwe\Desktop\mytool && mvn compile
// cd c:\Users\gouwe\Desktop\mytool && java -cp target/classes com.g.PortStatusChecker
```

### 案例 3：调用外部程序

```java
Runtime.getRuntime().exec("notepad.exe D:/example.txt");
```

### 案例 4：在 Linux 中执行 Shell 脚本

```java
ProcessBuilder pb = new ProcessBuilder("/bin/bash", "/home/user/test.sh");
Process process = pb.start();
copyStream(process.getInputStream(), System.out);
```

### 案例 5：跨平台 Ping 工具

```java
String host = "www.google.com";
String command = System.getProperty("os.name").toLowerCase().contains("win") ?
    "ping " + host : "ping -c 4 " + host;
System.out.println(ShellUtil.exec(command));
```

### 案例6：netstat -ano 查询端口占用

```java
/**
 * PortStatusChecker类用于c
 *
 * <p>该类提供端口连接状态检测功能，可以验证指定主机和端口是否可访问
 */
public class PortStatusChecker {
  private static final boolean IS_WINDOWS =
      System.getProperty("os.name").toLowerCase().contains("win");

  public static void main(String[] args) {
    String port = "21";
    Process process = null;
    try {
      // 创建命令行参数
      String[] cmd = getCommands(port);

      ProcessBuilder builder = new ProcessBuilder(cmd);
      // 设置环境变量
      Map<String, String> environment = builder.environment();
      environment.put("LANG", "zh_CN.UTF-8");

      builder.redirectErrorStream(true);
      process = builder.start();
      // 读取进程输出并显示结果
      try (BufferedReader reader =
          new BufferedReader(new InputStreamReader(process.getInputStream(), getEncoding()))) {
        displayResults(reader, port);
        process.waitFor();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      System.err.println("进程执行被中断: " + e.getMessage());
    } catch (IOException e) {
      System.err.println("IO操作出错: " + e.getMessage());
      e.printStackTrace();
    } catch (Exception e) {
      System.err.println("执行命令时发生未知错误: " + e.getMessage());
      e.printStackTrace();
    } finally {
      if (process != null) {
        process.destroy();
      }
    }
  }

  private static String[] getCommands(String port) {
    if (IS_WINDOWS) {
      return new String[] {"cmd.exe", "/c", "netstat -ano | findstr :" + port};
    } else {
      return new String[] {"sh", "-c", "netstat -tuln | grep :" + port};
    }
  }

  private static String getEncoding() {
    return IS_WINDOWS ? "GBK" : "UTF-8";
  }

  private static void displayResults(BufferedReader reader, String port) throws IOException {
    String line;
    boolean found = false;
    System.out.println("正在查询端口：" + port + " 的占用情况...\n");

    while ((line = reader.readLine()) != null) {
      System.out.println(line);
      found = true;
    }

    if (!found) {
      System.out.println("未发现端口 " + port + " 被占用。");
    }
  }
}
```



<a id="ffmpeg"></a>

### 案例7：Java 调用FFmpeg 

给你一套**Java 调用 FFmpeg 的完整实战方案**，从“最简单命令调用”到“进阶封装”，直接能用。

---

#### 一、方式选择（先看这个）

Java 调 FFmpeg 常见有 3 种方式：

1️⃣ **Runtime / ProcessBuilder（推荐）**

* 本质：调用系统里的 `ffmpeg.exe`
* 优点：简单、稳定、无 JNI
* 缺点：依赖本地环境

2️⃣ **JavaCV（FFmpeg 封装库）**

* 优点：纯 Java 调用
* 缺点：包大、复杂

3️⃣ **JNA / JNI**

* 优点：底层控制强
* 缺点：复杂（不推荐）

👉 实战建议：**90% 场景用 ProcessBuilder**

---

#### 二、前置准备

###### 1️⃣ 安装 FFmpeg

下载：
[https://ffmpeg.org/download.html](https://ffmpeg.org/download.html)

配置环境变量后测试：

```bash
ffmpeg -version
```

---

#### 三、基础案例：Java 调用 FFmpeg 转码

##### 🎯 示例：MP4 转 mp3

###### ✅ Java 代码（推荐写法）

```java
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class FFmpegDemo {

    /**
     * 从视频文件中提取音频并转换为MP3格式
     *
     * <p>使用FFmpeg工具将输入的视频文件中的音频轨道提取出来，
     * 并使用libmp3lame编码器转换为MP3格式。
     * </p>
     *<pre>
     *     ffmpeg -i input_video.mp4 -vn -c:a libmp3lame output_audio.mp3
     *          -i input_video.mp4: 指定输入视频文件。
     *          -vn: 禁用视频流（Video None），即不处理视频。
     *          -c:a libmp3lame: 指定音频编码器为 LAME（MP3标准编码器）。
     *          output_audio.mp3: 输出的 MP3 文件名。
     *</pre>
     * 
     * @param input  输入文件名（包含扩展名），例如："有声书 听书 看见（柴静）01.mp4"
     * @param output 输出文件名（包含扩展名），例如："有声书 听书 看见（柴静）01.mp3"
     * @param path   FFmpeg执行的工作目录路径，视频和音频文件所在的目录
     */
    public static void extractAudio(String input, String output, String path) {
        String[] cmds = {
                "ffmpeg",
                "-i", input,
                "-vn", "-c:a", "libmp3lame", "-q:a", "2",
                output};

        ProcessBuilder pb = new ProcessBuilder(cmds);
        pb.directory(new File(path));//设置工作目录
        pb.redirectErrorStream(true);// 错误信息输出到标准输出

        try {
            Process process = pb.start();

            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    System.out.println(Thread.currentThread().getName() + " - " + line);
                }
            }

            int exitCode = process.waitFor();
            if (exitCode == 0) {
                System.out.println(Thread.currentThread().getName() + " - 执行成功: " + output);
            } else {
                System.err.println(Thread.currentThread().getName() + " - 执行失败，退出码: " + exitCode + ", 文件: " + output);
            }

        } catch (Exception e) {
            System.err.println("执行FFmpeg命令时出错: " + e.getMessage());
            Thread.currentThread().interrupt();
        }
    }

    public static void main(String[] args) {
        String rootpath = "F:\\BaiduNetdiskDownload\\看见";
        File rootDir = new File(rootpath);
        File[] files = rootDir.listFiles();
        int threadPoolSize = 4;
        ExecutorService executor = Executors.newFixedThreadPool(threadPoolSize);

        for (File file : files) {

            String fileName = file.getName();
            int lastDotIndex = fileName.lastIndexOf('.');

            // 获取文件名和后缀
            String suffix = fileName.substring(lastDotIndex + 1);
            String name = fileName.substring(0, lastDotIndex);

            if ("mp4".equalsIgnoreCase(suffix)) {

                String inputFileName = name + "." + "mp4";
                String outputFileName = name + "." + "mp3";

                executor.submit(() -> {
                    try {
                        extractAudio(inputFileName, outputFileName, rootpath);
                    } catch (Exception e) {
                        System.err.println("处理文件失败: " + inputFileName + ", 错误: " + e.getMessage());
                        Thread.currentThread().interrupt();
                    }
                });
            }
        }

        executor.shutdown();
        try {
            if (!executor.awaitTermination(1, TimeUnit.HOURS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }

        System.out.println("所有任务处理完成");
    }

}
```

---

#### 四、进阶案例

##### 1. 获取视频信息（类似 ffprobe）

```java
ProcessBuilder pb = new ProcessBuilder(
        "ffmpeg",
        "-i", "input.mp4"
);
```

👉 FFmpeg 会把信息输出到 stderr（已合并）

---

##### 2. 截取视频片段

```java
ProcessBuilder pb = new ProcessBuilder(
        "ffmpeg",
        "-ss", "00:00:10",
        "-to", "00:00:20",
        "-i", "input.mp4",
        "-c", "copy",
        "output.mp4"
);
```

#####  3. 截图（生成缩略图）

```java
ProcessBuilder pb = new ProcessBuilder(
        "ffmpeg",
        "-i", "input.mp4",
        "-ss", "00:00:05",
        "-vframes", "1",
        "cover.jpg"
);
```

---

##### 4. 压缩视频

```java
ProcessBuilder pb = new ProcessBuilder(
        "ffmpeg",
        "-i", "input.mp4",
        "-b:v", "1000k",
        "-b:a", "128k",
        "output.mp4"
);
```

---

#### 五、实时读取转码日志的基础封装

> 此处逐行读取直到结束。服务端需要独立的超时控制，可改用第六章的 CommandRunner 并将日志重定向到文件。

##### ✅ 工具类封装

```java
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.List;

public class FFmpegUtil {

    public static int execute(List<String> command) {
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);

            Process process = pb.start();

            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream())
            );

            String line;
            while ((line = reader.readLine()) != null) {
                System.out.println("[FFmpeg] " + line);
            }

            return process.waitFor();

        } catch (Exception e) {
            throw new RuntimeException("FFmpeg 执行失败", e);
        }
    }
}
```

---

##### ✅ 使用方式

```java
import java.util.Arrays;

public class Test {
    public static void main(String[] args) {
        int code = FFmpegUtil.execute(Arrays.asList(
                "ffmpeg",
                "-i", "input.mp4",
                "-vf", "scale=1280:720",
                "output.mp4"
        ));

        System.out.println("exit code = " + code);
    }
}
```

---

#### 六、关键坑点（非常重要）

###### ⚠️ 1. 中文路径问题

```java
new ProcessBuilder("ffmpeg", "-i", "D:\\视频\\测试.mp4", ...)
```

👉 Windows 可能乱码
✔ 解决：统一 UTF-8 或避免中文路径

---

###### ⚠️ 2. FFmpeg 不在 PATH

```java
"ffmpeg"
```

👉 会报错

✔ 解决：

```java
"D:\\ffmpeg\\bin\\ffmpeg.exe"
```

---

###### ⚠️ 3. 阻塞问题

必须消费输出流，否则：

👉 **进程卡死**

---

###### ⚠️ 4. 大文件建议异步执行

```java
CompletableFuture.runAsync(() -> FFmpegUtil.execute(cmd));
```

---





### 案例 8：WinRAR 安装路径查找、压缩与解压

#### 一、最可靠方案 ⭐⭐⭐⭐⭐

👉 通过 Windows 注册表查找（官方安装信息）

> **WinRAR 正规安装一定会写注册表**

常见注册表位置（64 / 32 位）

```
HKEY_LOCAL_MACHINE\SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths\WinRAR.exe
HKEY_LOCAL_MACHINE\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\App Paths\WinRAR.exe
```

------

##### Java 示例：通过 `reg query` 查询

##### 1️⃣ 查询注册表

```java
public static String findWinRARByRegistry() throws Exception {
    String[] keys = {
        "HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\App Paths\\WinRAR.exe",
        "HKLM\\SOFTWARE\\WOW6432Node\\Microsoft\\Windows\\CurrentVersion\\App Paths\\WinRAR.exe"
    };

    for (String key : keys) {
        String cmd = "reg query \"" + key + "\" /ve";
        Process process = new ProcessBuilder("cmd", "/c", cmd)
                .redirectErrorStream(true)
                .start();

        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(process.getInputStream(), "GBK"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.contains("REG_SZ")) {
                    // 示例输出： (默认)    REG_SZ    C:\Program Files\WinRAR\WinRAR.exe
                    return line.substring(line.lastIndexOf("REG_SZ") + 6).trim();
                }
            }
        }
    }
    return null;
}
```

##### 2️⃣ 使用结果

```java
String winrarPath = findWinRARByRegistry();
if (winrarPath != null) {
    System.out.println("WinRAR 路径：" + winrarPath);
}
```

服务端调用前应检查超时和资源回收策略。

------

#### 二、通过环境变量 PATH 查找 ⭐⭐⭐⭐

> 如果 WinRAR 被加入了 PATH

##### Java 实现

```java
public static String findWinRARByWhere() throws Exception {
    Process process = new ProcessBuilder("cmd", "/c", "where winrar")
            .redirectErrorStream(true)
            .start();

    try (BufferedReader br = new BufferedReader(
            new InputStreamReader(process.getInputStream(), "GBK"))) {
        return br.readLine(); // 第一行就是路径
    }
}
```

✔ 简单
 ❌ 不保证一定存在（取决于用户是否配置 PATH）

------

#### 三、从常见安装目录猜测 ⭐⭐⭐

> 作为兜底方案（不严谨）

##### 常见目录

```
C:\Program Files\WinRAR\
C:\Program Files (x86)\WinRAR\
```

##### Java 示例

```java
public static String findWinRARByCommonPath() {
    String[] paths = {
        "C:\\Program Files\\WinRAR\\WinRAR.exe",
        "C:\\Program Files (x86)\\WinRAR\\WinRAR.exe"
    };
    for (String path : paths) {
        if (new File(path).exists()) {
            return path;
        }
    }
    return null;
}
```

------

#### 四、推荐的「组合式查找策略」（工程级）

> **这是我强烈建议你实际使用的方案**

```java
public static String findWinRAR() throws Exception {
    String path;

    path = findWinRARByRegistry();
    if (path != null) return path;

    path = findWinRARByWhere();
    if (path != null) return path;

    path = findWinRARByCommonPath();
    return path;
}
```

------

#### 五、找到 WinRAR 后如何安全调用（示例）

```java
String winrar = findWinRAR();
if (winrar == null) {
    throw new RuntimeException("未找到 WinRAR，请确认已安装");
}

ProcessBuilder pb = new ProcessBuilder(
        winrar,
        "x",
        "test.rar",
        "output\\"
);
pb.redirectErrorStream(true);
int code = CommandRunner.run(pb, 300);
if (code != 0) throw new java.io.IOException("解压失败 " + code);
```

✔ 参数拆分
 ✔ 防止空格路径问题
 ✔ 不拼字符串





---

> ✨ **总结：**
>
> - `ProcessBuilder` 是现代推荐方案；
> - 始终处理 I/O 流，避免死锁；
> - 控制执行超时、清理资源；
> - 跨平台封装可极大提升可维护性。



<a id="rar"></a>

#### 六、压缩、校验与解压（WinRARUtil.java）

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

**问题的现象是**：在 Java 中使用 `Runtime.getRuntime().exec()` 执行带空格的路径（例如 `D:/Program Files`）时，系统无法正确识别，导致命令执行失败。

**问题的根本原因是**：在 CMD 控制台中，**空格**是默认的**参数分隔符**。因此，`"D:/Program Files"` 会被错误地拆分为 `"D:/Program"` 和 `"Files"` 两个独立的参数，从而导致路径解析失败

原文中提到了两种主要的解决思路：

- **使用 CMD 的 start 命令**：可以为路径设置一个空的窗口标题（title），从而将其作为一个整体参数传递。

  ```java
  Runtime.getRuntime().exec("cmd /c start \"\" \"D:/Program Files\"");
  ```

  该命令的作用是打开 `D:/Program Files` 文件夹。

- **使用引号包裹**：将整个包含空格的路径用**英文双引号**（ASCII码为 `"`）包裹起来，强制 CMD 将其识别为一个完整的参数。`"D:/Program Files"`



- **`Runtime.exec()` 的局限**：正如之前的笔记中提到的，`Runtime.exec()` 本质上是启动了一个独立的进程，但**不会经过 Shell（如 cmd.exe）的解析**。它只是简单地将命令字符串按空格分割成一个数组。当遇到含有空格的路径时，这种简单的分割就会出错。

- **`ProcessBuilder` 的改进**：相比之下，`ProcessBuilder` 在设计上通过接受 `String...` 类型的命令列表，**可保留参数边界，传给 CMD 的内容仍会被解释**。使用 `ProcessBuilder`，你可以清晰地定义命令的每个部分：

  

  ```java
  // 用列表的形式传递参数，每个参数独立，空格不再成为障碍
  ProcessBuilder pb = new ProcessBuilder("cmd", "/c", "start", "", "D:/Program Files");
  ```

  

- **核心要点**：在处理文件路径，特别是可能包含空格的路径时，最安全的做法是**使用 `ProcessBuilder` 并将路径作为独立的命令参数传递**，而不是将其拼接在命令字符串中。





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
        Path exe = Path.of(args[0]).toRealPath();
        Path script = Path.of(args[1]).toRealPath();
        Path left = Path.of(args[2]).toRealPath();
        Path right = Path.of(args[3]).toRealPath();
        Path dir = Files.createDirectory(Path.of(args[4])).toRealPath();
        Path report = dir.resolve("diff.html");
        CommandRunner.check(60, exe.toString(), "@" + script,
                dir.resolve("compare.log").toString(), report.toString(),
                left.toString(), right.toString());
        if (!Files.isRegularFile(report) || Files.size(report) == 0)
            throw new java.io.IOException("未生成报告，请检查 " + dir);
        System.out.println(report);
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

#### 5. 与压缩任务串联

在同一 Java 项目中，下面的方法先生成报告，再打包。`job` 为本次任务独占的空目录，`bc` 和 `script` 来自受信配置。压缩包包含报告和日志，若交付给外部用户，改为仅压缩 `report.resolve("diff.html")`。

```java
static java.nio.file.Path buildReport(java.nio.file.Path job, String bc,
        String script, String left, String right) throws Exception {
    var report = job.resolve("report");
    CompareReport.main(new String[]{bc, script, left, right, report.toString()});
    var archive = job.resolve("report.rar");
    WinRARUtil.compress(report, archive);
    return archive;
}
```

[脚本语法参考](https://www.scootersoftware.com/v4help/scripting_reference.html) · [原案例来源](https://blog.csdn.net/m0_37727363/article/details/105823518)

<a id="scripts"></a>

## 十、执行本地与远程脚本

### 1. 核心原理

Java 调用系统命令的方式主要有两种：**`Runtime.getRuntime().exec()`**、 **`ProcessBuilder`**两者都能执行 Linux 命令或 `.sh` 脚本。

当需要在 Windows 上运行 Java 程序控制远程 Linux 服务器时，可**使用 JSch 库**。

------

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

然后给脚本加执行权限：

```bash
chmod +x /home/gouwe/test.sh
```

------

### 3. 本地调用方式（推荐用 ProcessBuilder）

```java
import java.io.BufferedReader;
import java.io.InputStreamReader;

public class RunShell {
    public static void main(String[] args) {
        // 要执行的命令
        String[] cmd = {"/bin/bash", "/home/gouwe/test.sh", "HelloFromJava"};

        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true); // 合并错误输出
            Process process = pb.start();

            // 读取脚本输出
            BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream())
            );

            String line;
            while ((line = reader.readLine()) != null) {
                System.out.println(line);
            }

            int exitCode = process.waitFor();
            System.out.println("脚本执行结束，退出码：" + exitCode);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
```

------

### 4. 如果脚本需要管理员权限（sudo）

你可以在命令数组中加上：

```java
String[] cmd = {"sudo", "-n", "/home/gouwe/test.sh", "arg1"};
```

> 后台任务使用非交互模式。由管理员仅授权指定账户运行固定脚本，并限制脚本的写权限。

------

### 5. 调用远程 Linux 脚本

如果你想在 Windows 上运行 Java 程序，远程执行 Linux 脚本：

- 可以通过 **SSH** 调用，比如用：
  - **JSch（纯 Java SSH 库）**
  - **Apache Mina SSHD**
  - 或调用系统 `ssh` 命令。

#### 示例（使用 JSch 连接远程服务器执行脚本）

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
        session.connect(10000);

        ChannelExec channel = (ChannelExec) session.openChannel("exec");
        channel.setCommand(command);
        channel.setInputStream(null);
        channel.setErrStream(System.err);

        java.io.InputStream in = channel.getInputStream();
        channel.connect();

        byte[] tmp = new byte[1024];
        while (true) {
            while (in.available() > 0) {
                int i = in.read(tmp, 0, 1024);
                if (i < 0) break;
                System.out.print(new String(tmp, 0, i));
            }
            if (channel.isClosed()) break;
            Thread.sleep(500);
        }

        channel.disconnect();
        session.disconnect();
    }
}
```

> 💡 替代方案：使用 Apache Mina SSHD 或直接调用系统 `ssh` 命令。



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

### 核心原则（牢记）

1. ✅ **始终消费子进程的输出流和错误流**
2. ✅ **始终设置超时控制**
3. ✅ **使用参数化命令避免注入**
4. ✅ **明确指定字符集（以工具实际输出编码为准）**
5. ✅ **优先使用 ProcessBuilder 而非 Runtime.exec**
6. ✅ **对于复杂需求，引入 Apache Commons Exec**

------

## 📚 参考资料

- [Oracle Docs - ProcessBuilder](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/ProcessBuilder.html)
- [Apache Commons Exec](https://commons.apache.org/proper/commons-exec/)
- [JSch - Java Secure Channel](http://www.jcraft.com/jsch/)

