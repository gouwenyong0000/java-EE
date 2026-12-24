# FTP 协议详解：从报文字节到 Java 下载与 Wireshark 排错

同一账号登录成功，能查到文件有 65 536 字节，下载却只收到 8 192 字节。服务器甚至回了 `226 Complete`。这次下载算成功吗？

**先分别回答三个问题。** 控制连接上服务器答应了什么？数据连接实际送到了哪里？客户端最终写下了什么？本文用同一个文件把三份证据对起来。

| 想解决的问题 | 直接阅读 |
|---|---|
| 登录成功，为什么下载还会超时？ | [两条 TCP 连接](#network) · [主动与被动模式](#modes) |
| 如何从十六进制读懂 FTP？ | [协议帧与回复码](#wire) |
| 如何自己实现并复现问题？ | [Java 下载客户端](#java) · [本机实验](#lab) |
| 已经有抓包，先看哪条流？ | [Wireshark 操作](#capture) · [短文件分析](#case) · [故障速查](#diagnosis) |
| Windows 下怎么登录、上传和下载？ | [ftp.exe 常用命令与排错](#windows) |
| 如何用 Windows 被动下载并对比两种模式？ | [curl.exe 被动下载](#passive) · [Wireshark 对照实验](#compare) |
| 如何确认防火墙拦截？ | [双端抓包与丢弃日志](#firewall) |

> 只在获准的环境抓包。明文 FTP 的 `PASS` 和文件内容都能被读到，实验使用虚构账号。不要把原始抓包直接发到群里。FTPS 是加了 TLS 的 FTP，控制连接加密后通常只能看到 TLS 记录，数据连接是否加密还取决于保护级别。SFTP 运行在 SSH 上，本文的命令和过滤器不适用。

<a id="network"></a>
## 1. 跟着一次下载看网络原理

FTP（File Transfer Protocol，文件传输协议）运行在 TCP 之上。以下用最常见的文件结构、流模式和二进制传输举例。客户端 C 为 `192.0.2.10`，服务器 S 为 `192.0.2.20`。

```text
控制连接   C:51000  ─────── TCP ───────  S:21       命令、回复，贯穿会话
数据连接   C:51001  ─────── TCP ───────  S:50000    本次 RETR 的文件字节
                       ← 下载方向
```

TCP 用源 IP、源端口、目的 IP、目的端口区分连接。两条连接分别握手，各有自己的序列号、确认号、接收窗口和关闭过程。`230` 只能证明登录成功。数据端口可能仍被防火墙拦住。

```mermaid
sequenceDiagram
    participant C as Java 客户端
    participant S as FTP 服务器
    C->>S: 控制连接握手，目的端口 21
    S-->>C: 220 Ready
    C->>S: USER demo
    S-->>C: 331 Password required
    C->>S: PASS 已隐藏
    S-->>C: 230 Logged in
    C->>S: TYPE I
    S-->>C: 200 Binary
    C->>S: SIZE ok.bin
    S-->>C: 213 65536
    C->>S: EPSV
    S-->>C: 229 Entering Extended Passive Mode (|||50000|)
    C->>S: 数据连接握手，目的端口 50000
    C->>S: 控制连接发送 RETR ok.bin
    S-->>C: 150 Opening binary connection
    S->>C: 数据连接传输 65536 字节并关闭发送方向
    S-->>C: 控制连接返回 226 Complete
    C->>S: QUIT
    S-->>C: 221 Bye
```

这是配套客户端的调用顺序。其他客户端可能在 `RETR` 后才建立数据连接。两条 TCP 流独立传输，抓包里 `226` 和数据连接最后几个包的到达顺序可能变化。客户端需要等到数据读完和最终回复都满足要求。

`PWD` 查询当前目录，`CWD` 切换目录，均只用控制连接。`LIST`、`MLSD` 的目录列表也走数据连接。一次列目录成功后，下一次 `RETR` 下载或 `STOR` 上传通常会另开数据连接，端口可能变化。排查时先锁定文件名，避免把列表当成文件。

<a id="modes"></a>
### 1.1 主动和被动，看谁发起数据连接

| 模式 | 控制连接里的协商 | 数据连接的第一个 SYN |
|---|---|---|
| 主动 | 客户端监听，用 `PORT` 或 `EPRT` 告知地址和端口 | 服务器 → 客户端，传统默认服务器源端口为 20 |
| 被动 | 服务器监听，客户端用 `PASV` 或 `EPSV` 查询端口 | 客户端 → 服务器协商出的端口 |

两种模式下载时文件都从服务器流向客户端。区分模式看 SYN 的方向，文件内容的方向相同。

- `227 Entering Passive Mode (192,0,2,20,195,80)` 表示 IPv4 地址 `192.0.2.20`，端口为 `195 × 256 + 80 = 50000`。主动模式的 `PORT 192,0,2,10,195,80` 用相同算法，监听方换成客户端。
- `229 Entering Extended Passive Mode (|||50000|)` 只给十进制端口，客户端沿用控制连接的服务器地址。扩展命令可用于 IPv4 和 IPv6。主动模式示例为 `EPRT |1|192.0.2.10|50000|`，其中 `1` 表示 IPv4。
- 客户端在 NAT 后面时，主动模式的入站 SYN 可能找不到映射。被动模式便于客户端向外连接，但服务器仍要让被动端口范围可达。`PASV` 若通告了内网地址，检查客户端真正发往哪个 IP，有的客户端会忽略通告地址。`EPSV` 可避免地址通告错误，端口映射仍需正确配置。

<a id="wire"></a>
## 2. 协议帧怎么读

### 2.1 从链路层到 FTP 命令

以没有 VLAN 的普通以太网为例，抓到的一帧可能长这样。本机回环抓包的链路层头会不同。

```text
| 以太网头 14 B | IPv4 头 ≥20 B | TCP 头 ≥20 B | TCP 负载（可为空） |
  MAC、类型       IP 地址、协议    端口、Seq、Ack    控制行的一部分或多行
                                                   或数据连接上的文件片段
```

TCP 提供有序字节流。FTP 控制报文靠行尾划分，没有统一的“长度 + 命令号”二进制帧头。一个命令可以跨多个 TCP 段，多个回复也可能出现在同一段里。不要用一次 `read()` 或 TCP 的 PSH 位判断一行结束。

```text
请求    命令 [空格 参数] CR LF
回复    三位数字 空格 说明 CR LF

RETR ok.bin\r\n
52 45 54 52  20  6f 6b 2e 62 69 6e  0d 0a
 R  E  T  R  空格  o  k  .  b  i  n   CR LF

226 Complete\r\n
32 32 36 20 43 6f 6d 70 6c 65 74 65 0d 0a
```

`226` 在网络上是三个 ASCII 字符。多行回复以“状态码 + 连字符”开始，到**同一个状态码后跟空格**才结束。例如实验服务端的欢迎语如下，客户端读完第二行再发 `USER`。

```text
220-Local FTP lab
220 Ready
```

### 2.2 数据连接如何判断文件结束

`TYPE I` 按字节传输，适合 ZIP、图片、JAR 等。`TYPE A` 可能转换文本换行。默认流模式 `MODE S` 配合文件结构 `STRU F` 时，数据连接直接承载内容，没有每块 FTP 头，也没有约定的文件结束字符。即使文件中出现 `0d 0a` 或 `00` 也应原样写入。

正常关闭发送方向后，Java 读完缓存会得到 EOF。**EOF 只说明这条流读完了。** 服务端也可能提前关闭数据连接，再在控制连接上报告失败。`SIZE` 是可选扩展，应该在设好 `TYPE I` 后查询，同一模式、同一版本的完整下载才适合直接比较长度。

### 2.3 看回复码时带上前一条命令

| 首位 | 常见回复 | 客户端下一步 |
|---|---|---|
| 1xx 初步肯定 | `125` 数据连接已开，`150` 准备传输 | 处理数据，继续等最终回复 |
| 2xx 已完成 | `220` 就绪，`230` 登录成功，`213` 文件信息，`226/250` 可表示 RETR 完成 | 根据当前命令决定下一步 |
| 3xx 还需输入 | `331` 等密码，`350` 可表示已接受续传位置 | 发 `PASS` 或后续文件命令 |
| 4xx 暂时失败 | `421` 服务不可用，`425` 数据连接打不开，`426` 传输中止 | 查连接及日志，条件恢复后有限重试 |
| 5xx 请求失败 | `530` 未登录，`550` 文件不可用，`502` 命令未实现 | 先修正认证、路径、权限或命令 |

例如 `SIZE` 收到 `550`，服务器可能不允许查询大小，仍可尝试 `RETR`。若 `RETR` 本身收到 `550`，这次读取已被拒绝。还要留意 `ABOR` 后的 `226` 可能确认中止处理完成，不能拿它覆盖前面的 `426`。

<a id="java"></a>
## 3. 用 Java Socket 实现 FTP 下载

完整源码见 [FtpDownload.java](./ftp-lab/FtpDownload.java)。用 JDK 17 即可运行。示例只处理明文 FTP、可打印 ASCII 参数、EPSV 和单次二进制下载。只支持 PASV 的旧服务器会在 EPSV 步骤报错。

### 3.1 两个 Socket 各读什么

控制连接用 `BufferedReader.readLine()` 读文本，写命令时显式追加 `\r\n` 并刷新。`reply()` 处理多行回复，`command()` 校验当前步骤允许的状态码。数据连接直接读 `InputStream`，用字符流读二进制文件会破坏内容。

下面截取 `download()` 的核心逻辑。`peer` 来自控制连接的 `getInetAddress()`，`port` 从 `229` 解析，`expected` 在大小未知时为 `-1`。

```java
Path part = Files.createTempFile(target.getParent(), "ftp-", ".part");
try {
    long count;
    try (Socket data = connect(new InetSocketAddress(peer, port));
         OutputStream file = Files.newOutputStream(part)) {
        command("RETR " + remote, 125, 150);
        count = data.getInputStream().transferTo(file);
        System.out.println("Received " + count + " bytes, expected " + expected);
    }
    reply(226, 250);
    if (expected >= 0 && count != expected) throw new IOException("Size mismatch");
    Files.move(part, target);
    System.out.println("Saved " + target);
} finally {
    Files.deleteIfExists(part);
}
```

- `transferTo` 一直读到 EOF，返回复制的字节数。先关闭文件和数据连接，再读控制连接最终回复。若在接收数据前就等待 `226`，服务器可能因发送缓冲区写满而一直无法完成。
- 连接超时设为 5 秒，单次阻塞读取超时为 15 秒。大文件只要持续有数据，整个下载可以超过 15 秒。实际部署按网络和文件准备时间调整。
- 先写同目录临时文件，检查通过才改名，已有目标文件不会覆盖。没有 `SIZE` 时只能判断传输流程是否正常。重要文件还应与可信来源提供的 SHA-256 比对。

<a id="lab"></a>
## 4. 本机复现一次成功和三种失败

[实验服务端 FtpLab.java](./ftp-lab/FtpLab.java) 只绑定 `127.0.0.1`，按文件名在内存中生成字节，不访问磁盘、不验证真实身份。它只模拟本例需要的命令，每次会话分配一个数据端口。需要完整服务端可另看 [Spring Boot 整合 Apache FtpServer](../工具类教程API/教程-springboot整合apache-ftpServer详细教程.md)。

两个 PowerShell 窗口都从仓库根目录开始。窗口 A 启动服务，看到 `Listening` 后按[第 5 节](#capture)启动抓包。

```powershell
Set-Location .\8.java_网络编程\ftp-lab
java FtpLab.java
```

窗口 B 执行以下命令。后面三次报异常是预期效果。重复实验请换新的输出路径，避免触发已有文件保护。

```powershell
Set-Location .\8.java_网络编程\ftp-lab
$env:FTP_PASS = 'demo'
java FtpDownload.java 127.0.0.1 2121 demo ok.bin ok.out
java FtpDownload.java 127.0.0.1 2121 demo deny.bin deny.out
java FtpDownload.java 127.0.0.1 2121 demo cut.bin cut.out
java FtpDownload.java 127.0.0.1 2121 demo short.bin short.out
Get-FileHash .\ok.out -Algorithm SHA256
Remove-Item Env:FTP_PASS
```

| 请求 | RETR 之后的控制回复 | 文件负载 | 客户端结果 |
|---|---|---:|---|
| `ok.bin` | `150 → 226` | 65 536 B | 生成 `ok.out` |
| `deny.bin` | `550` | 0 B | 拒绝读取，即使数据握手成功也无文件 |
| `cut.bin` | `150 → 426` | 8 192 B | 发现服务器报告中止 |
| `short.bin` | `150 → 226` | 8 192 B | `Size mismatch`，发现长度不符 |

`ok.out` 由 `00` 到 `ff` 循环 256 次组成，SHA-256 应为 `7daca2095d0438260fa849183dfc67faa459fdf4936e1bc91eec6b281b27e4c2`。实验结束后停止抓包，窗口 A 按 Ctrl+C 停服。

<a id="capture"></a>
## 5. Wireshark 如何锁定这一次下载

### 5.1 开始抓包，保留两条连接

1. 本机实验选 Windows 的 Npcap 回环接口（名称通常含 Loopback），Linux 选 `lo`，macOS 选 `lo0`。跨机器时选实际承载流量的网卡或 VPN 接口。
2. **捕获过滤器**可以留空。本机可填 `tcp and host 127.0.0.1`，跨机已知两条连接都走同一服务器时可填 `tcp and host 192.0.2.20`。怀疑 PASV 指错地址时扩大到客户端侧 TCP 流量。只抓 `tcp port 21` 会永久漏掉动态数据端口。
3. 从登录前开始，复现一次问题，等客户端报错或保存完毕再停止。记录时间、远端路径、客户端异常和本地字节数。下面均为**显示过滤器**，可以随时清空。

### 5.2 先找到控制流，再切换到数据流

1. 输入 `tcp.port == 2121`，真实默认端口改为 `21`。若协议栏只显示 TCP，选一条控制报文，右键 **Decode As…（解码为）**，将 TCP 端口 2121 指定为 FTP。
2. 输入 `ftp.request.command == "RETR"`，从参数中找到 `short.bin`。展开 TCP，记下 **Stream index**，假设为 6。右键 **Follow → TCP Stream（追踪 TCP 流）**，查看该会话中的 `TYPE`、`SIZE`、最近一次 `EPSV/PASV`、`RETR` 及其最终回复。追踪窗口会显示明文密码。
3. 关闭追踪窗口后，**替换**原来的 `tcp.stream == 6`。假设 `229` 给出端口 5521，输入 `tcp.port == 5521 && tcp.flags.syn == 1 && tcp.flags.ack == 0`。找到相邻时间的初始 SYN。本例它在 `RETR` **之前**。核对双方地址、端口、时间，防止端口复用造成误判。
4. 从该 SYN 读出另一个流号，假设为 7。输入 `tcp.stream == 7` 看三次握手、数据和关闭。再用 `tcp.stream == 6 || tcp.stream == 7` 按时间对照。回环两端 IP 相同，靠端口区分方向。示例流号和端口都要换成本次抓包的值。

| 要找的证据 | 显示过滤器示例 |
|---|---|
| 端口协商回复 | `ftp.response.code == 227 || ftp.response.code == 229` |
| 控制流中的失败回复 | `tcp.stream == 6 && ftp.response.code >= 400` |
| 已被识别的 FTP 数据 | `ftp-data`，没有命中时仍应按端口或流号查 |
| 数据流中服务器发出的有效载荷 | `tcp.stream == 7 && tcp.srcport == 5521 && tcp.len > 0` |
| 连接关闭或复位 | `tcp.stream == 7 && (tcp.flags.fin == 1 || tcp.flags.reset == 1)` |
| 重传、快速重传、重复确认 | `tcp.stream == 7 && (tcp.analysis.retransmission || tcp.analysis.fast_retransmission || tcp.analysis.duplicate_ack)` |
| 接收窗口耗尽 | `tcp.stream == 7 && tcp.analysis.zero_window` |

### 5.3 怎样计算实际传了多少字节

选数据流的包，打开 **Follow → TCP Stream**，方向选服务器数据端口 → 客户端临时端口。看该方向重组字节数。需要比对时选 **Raw** 并用 **Save As** 保存为单独文件，再对导出文件和落盘文件运行 `Get-FileHash`。只对完整捕获、未加密、无缺口的二进制流这样做。

也可用 TCP 相对序列号交叉验证。若从握手开始抓，第一字节 `Seq=1`，连续收到 8 192 字节后，下一期待序号为 `8193`。FIN 也消耗一个序号，所以确认 FIN 的 ACK 可能是 `8194`。TCP ACK 表示对端 TCP 栈已接收，无法证明 Java 已写入磁盘。

不要把帧长度相加，里面有各种协议头。直接加 `tcp.len` 也会把重传算进去。遇到抓包丢包、截断或中途才开始捕获时，先检查捕获统计与序列缺口，再用两端日志核对。

<a id="case"></a>
## 6. 实例：为什么收到 226 还报错

下面摘自一次本机客户端运行日志，省略登录过程。`Received` 是 Java 统计的字节数，其他带方向的行来自控制连接。

```text
C> SIZE short.bin
S> 213 65536
C> EPSV
S> 229 Entering Extended Passive Mode (|||5521|)
C> RETR short.bin
S> 150 Opening binary connection
Received 8192 bytes, expected 65536
S> 226 Complete
java.io.IOException: Size mismatch
```

1. **先看声明。** `TYPE I` 已成功，没有 `REST`，所以本次完整下载预期 65 536 字节。
2. **再看实际数据。** 在自己的抓包中用当次 `229` 返回的端口找数据流。若重组后只有 8 192 字节，客户端也读到 8 192 字节，两者吻合，差额为 57 344 字节。继续检查服务器端文件版本、读取日志和发送计数。实验中 `FtpLab` 故意生成短数组后仍回复成功。
3. **做一次对照。** `cut.bin` 发送的字节数完全相同，最终回复换成 `426`，客户端会在 `reply` 处抛错。只看数据流无法区分两次失败。反过来，若客户端侧完整重组出 65 536 字节，本地文件却只有 8 192 字节，就优先检查读取循环、异常处理、磁盘空间以及文件是否被其他任务覆盖。

真实环境还需确认 `SIZE` 和 `RETR` 之间文件是否发生变化。单侧抓包只能说明抓包点看到的情况，不能直接断定哪台设备丢了数据。

<a id="diagnosis"></a>
## 7. 按最后一个成功步骤排查

| 现象 | 在包里找什么 | 下一步怎么验证 |
|---|---|---|
| 连接超时或无欢迎语 | 控制端口是否完成 SYN、SYN/ACK、ACK，握手后是否收到 `220` | 未握手查路由、监听和访问规则。已握手查服务日志与协议类型 |
| 登录成功但卡在 `229` 后 | 数据 SYN 是否发出、目标地址和端口是否正确 | 本例先连接再发 RETR，所以建连超时可能根本看不到 RETR 或 425 |
| 数据端口 SYN 重试，没有响应 | 同时在两端抓包，看服务器是否收到 SYN、是否发出 SYN/ACK | 分别核查去程、监听、被动端口映射和回程。若立即收到 RST，查未监听或主动拒绝 |
| 主动模式报 `425` | `PORT/EPRT` 通告的地址以及服务器回连 SYN | 核对客户端监听、NAT 和入站规则，用被动模式对照 |
| `RETR` 后立即 `550` | 命令参数、`PWD` 结果、大小写、文件名编码 | 用同一账号核对虚拟根目录、路径和读取权限 |
| `150` 后长时间停顿 | 数据连接是否有载荷，哪端通告零窗口，有无连续重传 | 客户端零窗口持续时查读线程和磁盘。窗口可用但服务端迟迟不发时查源文件读取 |
| 中途 RST 或 `426` | 首个异常前后的时间、复位方向、两条流是否都断开 | 对照超时、取消、进程退出和中间设备日志。RST 源地址不能单独证明谁触发故障 |
| 数据 EOF 后一直等 | 控制流是否有 `226/250`，或出现 `421`、FIN、RST | 查控制连接空闲超时、服务端收尾和客户端是否漏读最终回复 |
| 大小相同但打不开 | `TYPE I` 是否成功，是否有 `REST`，源端和落盘哈希是否相同 | 若 `REST 8192` 获 `350`，原长 65 536 时本次应收 57 344 字节，还要确认旧前缀来自同一版本 |

遇到偶发慢下载，先找最长的空白时间落在**握手前、首字节前、传输中还是 EOF 后**。用两条流的时间戳量出这一段，再查对应日志。Wireshark 的 TCP 分析标记是线索，乱序、抓包遗漏和网卡卸载也可能影响判断。

<a id="windows"></a>
## 8. Windows 下 FTP 常用命令

Windows 自带的 `ftp.exe` 可以在 CMD 或 PowerShell 中启动。下面沿用[《【知识windows】-Windows 命令行使用 FTP》](../面试+博文/【知识windows】-Windows%20命令行使用%20FTP.md)的操作流程，用下载一个 ZIP 文件演示本地目录、远端目录和传输模式如何配合。

### 8.1 登录、下载并核对保存位置

先准备一个可写的本地目录，例如 `C:\ftp-test`。以下地址仅用于示例，请替换成自己的 FTP 服务器地址。默认端口为 21，可以直接在终端输入 `ftp.exe 192.0.2.20`。指定其他端口时，先运行 `ftp.exe`，再输入 `open 192.0.2.20 2121`，地址与端口之间用空格分隔。

下面展示一次默认端口的交互过程。`C:\>` 和 `ftp>` 是提示符，用户名和密码按提示输入。

```text
C:\>ftp.exe
ftp> open 192.0.2.20
220 Ready
User: demo
331 Password required
Password:
230 Login successful
ftp> lcd C:\ftp-test
ftp> !chdir
C:\ftp-test
ftp> cd /pub
ftp> pwd
ftp> dir
ftp> binary
ftp> status
ftp> get release.zip release-local.zip
ftp> !dir release-local.zip
ftp> bye
```

这次操作把服务器上的 `/pub/release.zip` 下载为本机的 `C:\ftp-test\release-local.zip`。判断路径时记住两组命令。

| 操作 | 本机 Windows | 远端 FTP 服务器 |
|---|---|---|
| 查看当前位置 | `!chdir` 或 `!cd` | `pwd` |
| 切换目录 | `lcd C:\ftp-test` | `cd /pub`、`cd ..` |
| 查看文件 | `!dir` | `dir` 显示详细列表，`ls` 显示简短列表 |

默认本地目录是启动 `ftp.exe` 时所在的目录。`!` 会调用本地命令解释器，`!cd C:\ftp-test` 只改变子进程的目录。要让后续 `get` 和 `put` 使用新目录，执行 `lcd C:\ftp-test`。

### 8.2 上传、下载和批量传输

**第一个参数是源文件，第二个参数是目标文件。** 单文件传输省略第二个参数时，通常沿用原文件名。传输前核对目标目录和同名文件，避免覆盖。

| 在 `ftp>` 下输入 | 用途 | 抓包时关注 |
|---|---|---|
| `binary` | 按原始字节传输，适合 ZIP、JAR、图片和需要校验哈希的文件 | `TYPE I` |
| `ascii` | 文本模式，可能转换换行符 | `TYPE A` |
| `get release.zip` 或 `recv release.zip` | 下载到当前本地目录 | `RETR release.zip` |
| `put report.zip report-v2.zip` | 上传本地文件并在远端改名 | `STOR report-v2.zip` |
| `send report.zip` | 与 `put report.zip` 等价 | `STOR report.zip` |
| `mget *.zip` | 下载远端匹配的多个文件 | 可能先列文件名，再逐个 `RETR` |
| `mput *.log` | 上传本地匹配的多个文件 | 逐个 `STOR` |
| `prompt` | 切换批量操作时的逐文件确认，可用 `status` 查看当前状态 | 本地开关 |

例如，登录后要把本机 `C:\ftp-test` 下的报告上传到服务器的 `/incoming`，可依次输入以下命令。先用 `!dir` 确认源文件，再用 `dir` 检查远端结果。

```text
ftp> lcd C:\ftp-test
ftp> !dir report.zip
ftp> cd /incoming
ftp> binary
ftp> put report.zip report-v2.zip
ftp> dir report-v2.zip
ftp> bye
```

批量传输建议先用 `ls *.zip` 或 `!dir *.log` 核对匹配范围。`prompt` 每输入一次就切换一次，默认开启时直接执行 `mget` 或 `mput` 即可逐个确认。

### 8.3 会话管理和远端文件操作速查

| 命令 | 用途 |
|---|---|
| `help`、`?`、`help get` | 列出客户端命令或查看具体用法 |
| `user demo` | 在已连接的会话中提交用户名，按提示输入密码 |
| `status` | 查看连接、传输类型、交互提示和调试状态 |
| `debug` | 切换调试输出，观察客户端实际发送的命令。建议登录后再开启，分享日志前先脱敏 |
| `hash` | 切换传输进度标记，文件摘要需另用 PowerShell 的 `Get-FileHash` 计算 |
| `mkdir archive`、`rmdir archive` | 在远端创建目录、删除空目录 |
| `rename old.zip new.zip` | 给远端文件改名 |
| `delete old.zip` | 删除远端文件，执行前用 `pwd` 和 `dir` 核对路径 |
| `close`、`disconnect` | 断开当前连接，保留 `ftp>`，可继续 `open` |
| `bye`、`quit` | 断开连接并退出客户端 |

### 8.4 从 Windows 命令定位两类下载异常

**登录成功，`pwd` 正常，`dir` 或 `get` 却卡住。** 本机实测 Windows 自带的 `ftp.exe` 在 IPv4 下发送 `PORT`，由服务器回连客户端。Wireshark 用 `ftp.request.command == "PORT"` 找到对应命令。例如 `PORT 127,0,0,1,26,219` 指定的客户端端口为 `26 × 256 + 219 = 6875`。用 `tcp.dstport == 6875 && tcp.flags.syn == 1 && tcp.flags.ack == 0` 查服务器发来的初始 SYN，再按[第 7 节](#diagnosis)检查回连路径。

`quote PASV` 只能向服务器发送一条命令，收到 `227` 也不能让 `ftp.exe` 自动连接该端口。本文的 [FtpLab](#lab) 只实现了供 Java 客户端使用的 EPSV 下载流程，不支持 `PORT`、列目录或上传。练习本节完整流程时，请使用支持主动模式的 FTP 服务器。

**远端文件 986 字节，下载后变成 1 004 字节。** 参考文章中的 `150` 明确写着 `ASCII mode`。如果有 18 个单字节 LF 转成双字节 CRLF，正好会增加 18 字节。可用 `binary` 重新下载到新文件，再比较长度和哈希，验证是否为换行转换。

抓包时应看 **`RETR` 前最后一次成功生效的 `TYPE`**。本机测试中，即使已经设置 `binary`，执行 `dir` 时仍会看到 `TYPE A → PORT → LIST → TYPE I`，随后下载才是 `PORT → RETR`。只看列目录阶段的 `TYPE A` 容易误判文件传输模式。

更多用法见 Microsoft Learn 的 [ftp 启动参数](https://learn.microsoft.com/zh-cn/windows-server/administration/windows-commands/ftp)、[lcd](https://learn.microsoft.com/zh-cn/windows-server/administration/windows-commands/ftp-lcd)、[get](https://learn.microsoft.com/zh-cn/windows-server/administration/windows-commands/ftp-get)、[put](https://learn.microsoft.com/zh-cn/windows-server/administration/windows-commands/ftp-put) 和 [binary](https://learn.microsoft.com/zh-cn/windows-server/administration/windows-commands/ftp-binary)。

<a id="passive"></a>
### 8.5 Windows 用 curl.exe 被动下载文件

退出 `ftp>`，在 **PowerShell** 中执行以下命令。写全 `curl.exe` 可以避免部分 Windows PowerShell 版本把 `curl` 解析为其他命令。先用 `curl.exe --version` 检查 `Protocols` 一行是否包含 `ftp`。

把地址、端口、用户名和路径换成实际值。示例从登录后的工作目录进入 `pub`，将文件保存到当前本地目录。选用新的输出文件名，避免覆盖。只传用户名时，curl 会交互式询问密码。

```powershell
$url = 'ftp://192.0.2.20:21/pub/release.zip'
curl.exe --user demo --ftp-pasv --output .\passive.zip $url
if ($LASTEXITCODE -eq 0) {
    Get-FileHash .\passive.zip -Algorithm SHA256
}
```

- curl 默认使用二进制传输和被动模式。`--ftp-pasv` 明确指定被动模式，通常先尝试 `EPSV`。IPv4 服务器不支持时可回退到 `PASV`。看见 `229` 就按其中的端口查数据连接，无须再找 `227`。
- 需要验证传统 IPv4 `PASV` 时，在下一条命令中加入 `--disable-epsv`。只看到 `227` 仍要核对实际 SYN 的目标地址，客户端可能沿用控制连接的服务器 IP。
- 下载失败时磁盘上可能有不完整文件。先看 `$LASTEXITCODE` 和错误信息，再与可信来源的 SHA-256 比对。排查时可加 `--verbose`，输出可能包含账号、密码和路径，分享前先脱敏。

<a id="compare"></a>
## 9. Wireshark 实战：同一文件对比主动和被动下载

### 9.1 只改变数据连接模式

准备一台支持两种模式的 IPv4 FTP 服务器，使用同一客户端、账号、网络和文件。沿用上面的 `$url`。在实际通信网卡上开始抓包，按[第 5 节](#capture)保留动态端口流量。分别执行下面两条命令，建议各抓一次，保存为 `active.pcapng` 和 `pasv.pcapng`。

```powershell
# 主动模式。单独的减号让 curl 使用控制连接的本机地址，禁用 EPRT 以便观察 PORT
curl.exe --user demo --ftp-port - --disable-eprt --output .\active.zip $url

# 被动模式。禁用 EPSV 以便观察 PASV 和 227
curl.exe --user demo --ftp-pasv --disable-epsv --output .\pasv.zip $url
```

两次都成功时，用 `Get-FileHash .\active.zip, .\pasv.zip` 比较内容。要观察扩展被动模式，再抓一次第 8.5 节的下载。本文的 Java 实验服务端只实现了部分命令，这组对照需要完整 FTP 服务端。

### 9.2 先读协商报文，再找第一条 SYN

在两份抓包中分别输入下面的**显示过滤器**。如果使用非标准控制端口，先把它解码为 FTP。

```text
ftp.request.command == "PORT" || ftp.request.command == "EPRT" ||
ftp.request.command == "PASV" || ftp.request.command == "EPSV" ||
ftp.response.code == 227 || ftp.response.code == 229 ||
ftp.request.command == "RETR"
```

找到 `RETR release.zip`，沿同一条控制流向前找最近一次成功的协商。下图中的 C 为客户端 `192.0.2.10`，S 为服务器 `192.0.2.20`。端口是示例值。

```text
主动 PORT                                  被动 PASV
C → S  PORT 192,0,2,10,195,81              C → S  PASV
S → C  200 PORT command successful         S → C  227 (192,0,2,20,195,80)
C → S  RETR release.zip                    C:51001 → S:50000  SYN
S:20 → C:50001  SYN                        S:50000 → C:51001  SYN,ACK
C:50001 → S:20  SYN,ACK                    C:51001 → S:50000  ACK
S:20 → C:50001  ACK                        C → S  RETR release.zip
S → C  文件字节                            S → C  文件字节
```

图中省略了 `TYPE`、`SIZE`、`150`、`226` 等报文。被动模式的 `229 (|||50000|)` 与右侧示例的 `227` 指向相同的监听端口。**控制连接始终由客户端发起，下载内容始终从服务器流向客户端，变化的是数据连接由谁先发 SYN。**

| 对比项 | 主动模式 | 被动模式 |
|---|---|---|
| 谁监听 | 客户端，`195 × 256 + 81 = 50001` | 服务器，`195 × 256 + 80 = 50000` |
| 初始 SYN 显示过滤器 | `ip.dst == 192.0.2.10 && tcp.dstport == 50001 && tcp.flags.syn == 1 && tcp.flags.ack == 0` | `ip.dst == 192.0.2.20 && tcp.dstport == 50000 && tcp.flags.syn == 1 && tcp.flags.ack == 0` |
| 优先查哪边的入站策略 | 客户端及其前面的 NAT、边界防火墙 | 服务器及其前面的端口映射、边界防火墙 |

找到 SYN 后，右键选 **Follow → TCP Stream**，关闭追踪窗口并保留 `tcp.stream == N`。在包列表查看握手和数据。初始 SYN 过滤器会隐藏 SYN/ACK，判断有没有应答前一定要切回完整流。想看方向图，可以在 **Statistics → Flow Graph** 中只显示当前过滤出的包。

本机用 Windows curl 8.13.0 和临时回环测试服务做了三次下载，每次收到的 65 536 字节均与源数据一致。以下为**服务端记录的连接端点**，端口每次都会变化。

| 协商方式 | 数据连接发起方 → 监听方 |
|---|---|
| `PORT 127,0,0,1,31,95` | 服务器 8032 → 客户端 8031，`31 × 256 + 95 = 8031` |
| `PASV` | 客户端 8028 → 服务器 8027 |
| `EPSV` | 客户端 8025 → 服务器 8024 |

如果只筛选 `tcp.port == 20`，本次主动模式的数据连接就会被漏掉。回环实验可以验证协商和方向，跨机器的防火墙问题仍要在真实路径上复现。

<a id="firewall"></a>
## 10. 如何确认 FTP 数据被防火墙拦截

**只有 SYN 重传或下载超时，还不能确定是防火墙。** 双端抓包可以缩小故障范围。要确认具体设备拦截了本次连接，优先找与时间、方向和 TCP 五元组吻合的丢弃记录。五元组包括协议、源 IP、源端口、目的 IP 和目的端口。

### 10.1 两端同时抓，找出哪一步开始缺包

先校准两端时钟，记下时区。客户端和服务器都从登录前开始抓包，复现一次后记录 `RETR` 文件名、协商端口、报错时间和两端所见地址。跨 NAT 时先取得转换前后的地址和端口映射。两份抓包里的 `tcp.stream` 编号彼此独立。

以下把发起数据连接的一端叫 A，监听端叫 B。主动时 A 是服务器，被动时 A 是客户端。先排除抓错网卡、过滤条件过窄和抓包丢包。

| A 端看到 | B 端看到 | 能得出的结论和下一步 |
|---|---|---|
| 没有发出 SYN | 没有 SYN | 先查协商是否成功、实际目的 IP、应用是否调用连接及本机出站拦截日志 |
| SYN 多次重发 | 没有对应 SYN | 查 A 出站到 B 入站之间的路由、NAT、访问控制和设备日志 |
| SYN 重发 | SYN 到达，未见 SYN/ACK 或 RST | 查 B 的本机过滤日志和端口监听，核对绑定的网卡地址 |
| 收不到 SYN/ACK | 已发出 SYN/ACK，随后重发 | 查回程路由、NAT 状态和 A 的入站策略 |
| 收到 RST | 对照 B 是否发了同一 RST | 可能没有监听或策略主动拒绝，仅看 RST 源 IP 无法确定产生设备 |
| 握手成功但下载中断 | 对比两端最后相同的数据序号和 ACK | 查丢失方向、策略会话超时、零窗口和应用日志。握手成功只能证明当时可建连 |

**如果传了一半才卡住**，先在数据流用 `tcp.len > 0` 找到服务器重复发送的同一段，记录 `Seq` 和 `Len`，再在客户端找相同字节范围。若客户端已收到且发回 ACK，而服务器没有看到 ACK，优先查回程。若服务端已收到覆盖这些字节的 ACK，就继续查客户端写盘和控制流的最终回复。两端可能因网卡卸载而分段不同，比较字节范围比比较包数可靠。

### 10.2 Windows 本机查监听和丢弃日志

在监听方为 Windows 时，趁本次传输还在等待连接，另开 PowerShell。示例为被动端口 50000，主动模式则在 Windows 客户端换成本次 `PORT` 通告的端口。

```powershell
Get-NetTCPConnection -State Listen -LocalPort 50000 |
    Select-Object LocalAddress, LocalPort, OwningProcess

Get-NetConnectionProfile |
    Select-Object InterfaceAlias, NetworkCategory

Get-NetFirewallProfile -PolicyStore ActiveStore |
    Select-Object Name, Enabled, LogBlocked, LogFileName
```

数据端口通常临时监听，传输结束后再查可能已经关闭。`Test-NetConnection` 测试 21 端口只能说明控制端口是否可达，直接探测一次性的被动端口还可能抢占本次数据连接。

1. 按实际网卡找到正在使用的配置文件，核对 `LogBlocked` 和 `LogFileName`。需要相应的日志读取权限。若未开启丢弃日志，先前的失败无法靠事后开启日志补回。
2. 经授权后，可在 `wf.msc` 中打开“高级安全 Windows Defender 防火墙”属性，选择对应配置文件，在“日志记录 → 自定义”中将“记录丢弃的数据包”设为“是”。记录原值，复现后按原策略恢复。组织管理的设备请由策略管理员操作。
3. 按界面显示的实际日志路径读取。以下以常见默认路径为例，最后 300 行只适合刚刚复现的场景。按文件头 `#Fields` 核对字段顺序，繁忙主机还要检查更早的记录和轮转文件。

```powershell
$log = "$env:SystemRoot\System32\LogFiles\Firewall\pfirewall.log"
Get-Content -LiteralPath $log -Tail 300 |
    Select-String 'DROP TCP' |
    Select-String '\b50000\b'
```

例如，Wireshark 看到客户端 `192.0.2.10:51001` 在 14:32:08 向服务器 `192.0.2.20:50000` 发 SYN。服务器防火墙日志若出现下列记录（示意，仅列前八列），就有直接证据表明服务器防火墙丢弃了这次连接的包。

```text
date       time     action protocol src-ip     dst-ip     src-port dst-port
2026-01-15 14:32:08 DROP   TCP      192.0.2.10 192.0.2.20 51001    50000
```

若已启用相应的 Windows 筛选平台（WFP）失败审核，也可在“事件查看器 → Windows 日志 → 安全”查 **5152（阻止数据包）** 和 **5157（阻止连接）**。用有权限的 PowerShell 查询最近十分钟的事件。

```powershell
Get-WinEvent -FilterHashtable @{
    LogName = 'Security'
    Id = 5152, 5157
    StartTime = (Get-Date).AddMinutes(-10)
} | Select-Object TimeCreated, Id, Message | Format-List
```

核对方向、地址、端口、协议、应用路径和筛选器运行时 ID。WFP 也可由第三方安全软件使用，定位到 WFP 阻止后，还需核对筛选器归属。没有日志可能是未开启审核、策略不记录、记录已轮转，或拦截发生在其他设备。

### 10.3 边界防火墙如何确认

向网络管理员提供复现时间和时区、模式、文件名、两端五元组及 NAT 映射，请对照设备的流量日志、命中规则、动作和丢弃原因。若能在设备两侧同时抓包，检查同一段是否进入设备却没有从预期接口转出，并排查路由或地址转换失败。

- **已确认拦截**。同一次连接命中明确的 `DROP`、`DENY` 或 `REJECT` 记录。保留设备名、规则 ID、时间和方向。
- **仅能定位区间**。一侧有 SYN、另一侧没有，尚无匹配的丢弃记录。此时记录“在两抓包点之间未观察到转发”，继续查路径。
- **修复后复测**。按实际业务范围核对主动回连策略，或核对服务器配置的被动端口范围及对应映射。由管理员按需调整后，用相同模式重试，检查新端口的握手、文件字节、最终回复和哈希。无需关闭整个防火墙或开放所有高端口。

## 11. 参考资料

- [curl 命令手册](https://curl.se/docs/manpage.html#--ftp-pasv)介绍被动模式、[主动模式](https://curl.se/docs/manpage.html#--ftp-port)和扩展命令开关。
- Microsoft Learn 介绍了 [Windows 防火墙日志配置](https://learn.microsoft.com/en-us/windows/security/operating-system-security/network-security/windows-firewall/configure-logging)、[5152 数据包阻止事件](https://learn.microsoft.com/en-us/windows/security/threat-protection/auditing/event-5152)和 [5157 连接阻止事件](https://learn.microsoft.com/en-us/windows/security/threat-protection/auditing/event-5157)。

- [RFC 959](https://www.rfc-editor.org/rfc/rfc959.html) 第 3～5 节说明连接模型、传输模式、命令和回复。
- [RFC 2428](https://www.rfc-editor.org/rfc/rfc2428.html) 介绍 EPRT、EPSV 与端口格式。[RFC 3659](https://www.rfc-editor.org/rfc/rfc3659.html) 第 4、5 节说明 SIZE 和流模式续传。
- Wireshark 官方的 [FTP 字段](https://www.wireshark.org/docs/dfref/f/ftp.html)、[TCP 字段](https://www.wireshark.org/docs/dfref/t/tcp.html)和[追踪协议流](https://www.wireshark.org/docs/wsug_html_chunked/ChAdvFollowStreamSection.html)可用来核对过滤器与导出操作。
- 仓库内可继续阅读 [Wireshark 的基本用法](./56-Web协议详解与抓包实战/Wireshark%20的基本用法.md)和 [Java 网络编程粘包拆包](./Java网络编程粘包拆包.md)。
