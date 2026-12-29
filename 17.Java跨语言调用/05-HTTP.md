[目录](README.md) · 上一篇 [JNI](04-JNI.md) · 下一篇 [排错与自测](06-Practice.md)

# 05 让 Python 常驻，Java 多次调用

假设一个 Python 程序需要先花几秒加载模型，每次预测只需几十毫秒。若每次预测都重新启动，时间大多花在初始化。可以把模型加载放在服务启动时，Java 每次只发送待处理的数据。本节仍以统计文本长度为例，便于和进程方案比较。

## 1. 打开两个终端

两个终端都进入本专题的 `http` 目录。终端 A 运行 [server.py](http/server.py)。

```shell
python server.py
```

如果 Python 命令名是 `python3`，用 `python3 server.py`。看到 `Listening on http://127.0.0.1:8765/count` 后保持终端打开。127.0.0.1 代表当前机器，8765 是端口，/count 是处理文本的路径。

终端 B 运行 [Client.java](http/Client.java)。

```shell
java Client.java "你好 Java" "abc"
```

预期结果

```text
code points = 7
count = 7
code points = 3
count = 3
```

第一行由 Java 本地计算，第二行来自 Python。后两行对应第二个输入。观察终端 A，能看到两条 POST 日志，服务只启动了一次。直接在浏览器地址栏打开网址通常发送 GET，本例只实现了 POST，收到 501 属于预期。

## 2. 先看双方的约定

| 项目 | 值 |
| --- | --- |
| 方法和路径 | `POST /count` |
| 请求头 | `Content-Type: text/plain; charset=utf-8`，由客户端提供 Content-Length |
| 请求体 | UTF-8 纯文本，1 至 65536 字节 |
| 成功 | HTTP 200，响应体是十进制整数 |
| 失败 | 空文本、无效 UTF-8 或长度不合要求返回 400，POST 到错误路径返回 404 |

以“你好 Java”为例。两个汉字各占 3 个 UTF-8 字节，空格和四个字母共 5 个字节，Content-Length 为 11。Python 先按 11 字节读取，再解码成字符串，最后数出 7 个码点。**传输长度用字节，业务长度用码点。**

## 3. 对照两端代码

1. Java 复用一个 `HttpClient`，设置 2 秒连接超时。循环中每个输入创建一个请求，设置 5 秒请求超时。两者对应不同的等待阶段。
2. `BodyPublishers.ofString(text)` 默认用 UTF-8 编码。客户端计算字节长度，调用 `send` 后当前线程等待响应。
3. Python 的 `do_POST` 先检查路径和长度，再从 `rfile` 读取请求体。这里可以把 `len(text)` 换成自己的业务函数。
4. Python 将数字转成字符串再编码为字节，先发状态和响应头，再通过 `wfile` 写入正文。
5. Java 检查 `statusCode()`，只有 200 才解析 `body()`。错误响应可能是一段 HTML，直接解析会掩盖真正的错误。

## 4. 做一次编码对照

终端 B 依次执行

```shell
java Client.java
java Client.java "A😀B"
```

第一条从代码里的 `"A\uD83D\uDE00B"` 生成字符串，绕过终端参数转换。应当看到两个 3。第二条从启动参数取得相同文字。如果也得到两个 3，说明本次传输正常。如果是两个 4，检查终端和 Java 启动时的参数编码。若 Java 得到 3、远端得到其他值，则继续检查请求体、服务端解码与统计规则。

结束后在终端 A 按 Ctrl+C 停止服务。再运行客户端会出现连接失败，这和已经连接上、服务返回 400 是不同的故障。

## 5. 哪些地方还需要改进

[Python http.server](https://docs.python.org/3/library/http.server.html) 适合本地演示。本例只监听回环地址，单线程顺序处理，不提供认证。正式部署需要选择合适的服务框架和运行方式，补充访问控制、限流、日志与健康检查。请求超时后服务端可能仍在计算。像创建订单这样的操作，重试前要考虑如何避免重复执行。
