# Java UDP 通信详解：单播、广播与多播

控制端知道设备监听 UDP 1500，却不知道设备的 IP。它该把请求发到哪里？设备收到请求后，又怎么知道该回给谁？本文用一次局域网设备发现串起这两个问题。

| 学习阶段 | 先做什么 | 学完后试着回答 |
|---|---|---|
| 初识网络 | [看懂一次往返](#network) → [认识 UDP](#udp) | 回复为什么能回到发请求的程序？ |
| 确定接收范围 | [选择通信方式](#modes) → [判断广播域](#domain) → [算广播地址](#ipv4) | 为什么同一台交换机上的两台电脑也可能收不到彼此的广播？ |
| 动手验证 | [Java API](#api) → [本机回显](#unicast) → [两机单播](#lan) → [广播](#broadcast) → [多播](#multicast) | 哪个参数指定本机网卡，哪个参数指定目的地址？ |
| 综合应用 | [发现设备](#discovery) → [抓包定位](#capture) | 收到零条回复，如何区分请求没到、设备没回和应用丢弃？ |

只有一台电脑时，可以先完成本机回显，再对照[消息边界示例](#boundaries)理解读取结果。跨机器实验需要可互访的测试网络。下文聚焦 IPv4，地址和端口均为示例。

## 目录

[预备课：从程序到网卡](#network)

1. [UDP 的消息边界与可靠性](#udp)
2. [单播、广播与多播怎么选](#modes)
3. [IPv4 子网与广播地址计算](#ipv4)
4. [Java UDP 收发 API](#api)
5. [基础实验：单播、广播与多播](#labs)
6. [综合实验：局域网设备发现](#discovery)
7. [原始示例复盘](#review)
8. [工程实践与故障排查](#troubleshooting)
9. [复习速查与面试题](#recap)
10. [附录 A：原始设备发现示例](#original)

---

<a id="network"></a>

## 预备课：从程序到网卡

### 先看一次已知地址的通信

暂时假设知道设备 A 的地址。控制端和设备 A 在同一个以太网中，控制端发送一条查询，设备 A 向请求来源回复。下图的 `IP:端口` 表示一次 UDP 通信的一端。

```text
控制端 192.168.73.88:53000  ── 查询 ──→  设备 A 192.168.73.89:1500
控制端 192.168.73.88:53000  ←─ 回复 ───  设备 A 192.168.73.89:1500
```

- **IP 地址**标识网络接口上的逻辑地址。一台电脑可以同时有有线、Wi-Fi 和虚拟网卡，每张网卡还可能配置多个 IP。
- **端口**帮助操作系统把收到的数据交给对应的套接字。设备事先约好监听 UDP 1500，控制端没有指定端口，系统这次分配了临时端口 53000。TCP 1500 和 UDP 1500 属于不同的端口空间。
- **套接字（Socket）**是程序向操作系统申请的通信端点。把套接字关联到本机地址和端口叫作绑定（bind）。程序用它收发数据，关闭后就不能再通过它接收回复。

从设备 A 看，请求的**源**是 `.88:53000`，**目的**是 `.89:1500`。回复时交换这两端即可。设备无需事先知道 53000，收到请求后就能读出它。这里没有经过地址转换，下文的简写 `.88` 表示 `192.168.73.88`。

### 从一段字节到一帧以太网数据

程序提供业务数据，操作系统依次添加传输层和网络层信息，再交给网卡发送。以这次同网段通信为例，接收时按相反方向逐层解析。

| 层次 | 本例中携带的信息 | 它回答的问题 |
|---|---|---|
| 应用层 | 查询内容、字段格式 | 收到后要做什么？ |
| 传输层 UDP | 源端口 53000、目的端口 1500、长度、校验和 | 交给哪个套接字？ |
| 网络层 IPv4 | 源 IP `.88`、目的 IP `.89`、上层协议 UDP | 发往哪个 IP，收到后交给哪种协议？ |
| 数据链路层 Ethernet | 源 MAC、目的 MAC | 在这一段以太网上交给哪个接口？ |

```text
应用数据                                [查询内容]
UDP 数据报                     [UDP 首部][查询内容]
IPv4 数据包          [IPv4 首部][UDP 首部][查询内容]
以太网帧  [以太网首部][IPv4 首部][UDP 首部][查询内容][帧尾]
```

**MAC 地址**用于本地链路上的帧交付。**交换机**根据目的 MAC 在同一二层网络内转发帧。**路由器**根据目的 IP 选择下一跳，再为下一段链路重新封装。家用路由器往往把路由、交换和无线接入点（AP）做进同一台设备，理解通信范围时要看它实际执行哪种功能。

> **先预测**　设备 A 已经收到以太网帧，但只运行了监听 TCP 1500 的程序，UDP 查询能交给它吗？不能。IP 层先根据协议字段把数据交给 UDP，再由 UDP 查找匹配的套接字。

---

<a id="udp"></a>

## 1. UDP 的消息边界与可靠性

### 1.1 UDP 的定位

UDP（User Datagram Protocol，用户数据报协议）是传输层协议，位于 IP 之上。应用程序将一份份独立的数据报交给操作系统，由 IP 层尽最大努力发送到目标主机。

UDP 的主要特点：

- **无连接**：发送前不需要像 TCP 那样建立连接。
- **面向数据报**：每次发送一份独立数据报，接收端以数据报为单位接收。
- **尽最大努力交付**：不保证送达、不保证顺序，也不保证不重复。
- **首部开销小**：UDP 首部固定为 8 字节。
- **不提供内建流量控制和拥塞控制**：需要时由应用层设计。

> UDP 并不意味着必然比 TCP 快。它减少了传输层维护连接和可靠性所需的机制，但如果应用层还要实现确认、重传、排序、去重和拥塞控制，也会引入额外成本。

### 1.2 UDP 与 TCP 的关键区别

| 对比维度 | UDP | TCP |
|---|---|---|
| 通信模型 | 无连接 | 面向连接 |
| 数据模型 | 数据报 | 有序字节流 |
| 可靠性 | 不保证送达、顺序和去重 | 提供可靠、有序的字节流 |
| 首部长度 | 固定 8 字节 | 最小 20 字节，含选项时更长 |
| 流量控制 | 无内建流量控制 | 有接收窗口流量控制 |
| 拥塞控制 | 无内建拥塞控制 | 有拥塞控制 |
| 消息边界 | 保留数据报边界 | 不保留应用消息边界 |
| 广播/多播 | 可承载 IPv4 广播/多播数据报 | TCP 不提供广播/多播通信 |
| 常见用途 | DNS、NTP、实时音视频、局域网发现、游戏同步、QUIC | HTTP/1.1、HTTP/2、文件传输、数据库连接、远程登录 |

**消息边界**指一条消息从哪里开始、在哪里结束。连续写入 `HELLO` 和 `WORLD` 时，TCP 接收方只能依次读到这 10 个字节，需要应用约定分界。UDP 发送两份数据报，假设都按序到达，接收方就能分别取出两份数据报。

如果第一次只给 3 字节空间，两者都会读到 `HEL`。TCP 可以继续读剩余的 `LO`，UDP 会丢掉第一份数据报中放不下的 `LO`。学完收发 API 后，可用[第 4.4 节](#boundaries)的代码验证。

### 1.3 UDP 报文结构

**UDP 数据报 = 8 字节固定首部 + 可变长度的应用数据（载荷）。**

下图每行宽 32 位（4 字节）。前两行是首部，四个字段各占 16 位（2 字节）。载荷从字节偏移 8 开始，可以为空。

```text
 0                              16                             32  bit
 +-------------------------------+-------------------------------+
 |          Source Port          |       Destination Port        |
 +-------------------------------+-------------------------------+
 |            Length             |           Checksum            |
 +-------------------------------+-------------------------------+
 |                       Payload (0..N bytes)                    |
 +---------------------------------------------------------------+
```

| 字节偏移（从 0 开始） | 字段 | 如何理解 |
|:---:|---|---|
| `0–1` | 源端口（Source Port） | 对方通常向这个端口回复。值为 0 表示未提供源端口 |
| `2–3` | 目的端口（Destination Port） | 接收主机据此将数据交给对应的套接字 |
| `4–5` | 长度（Length） | 首部和载荷的总字节数，最小为 8 |
| `6–7` | 校验和（Checksum） | 用于检测传输差错。IPv4 中为 0 表示未使用校验和，IPv6 通常要求使用 |
| `8` 起 | 载荷（Payload） | 应用程序实际发送的字节，例如文本或二进制协议数据 |

#### 为什么抓包显示 40 字节，Java 却只收到 32 字节？

以[第 6 章的设备发现请求](#discovery)为例，控制端从临时端口 `53000` 向设备端口 `1500` 发送 32 字节载荷。假设接收缓冲区足够大，三个位置看到的长度如下。

| 查看位置 | 长度 | 包含的内容 |
|---|---:|---|
| Java · `packet.getLength()` | **32 字节** | 20 字节协议标识 + 12 字节零填充 |
| Wireshark · `udp.length` | **40 字节** | 8 字节 UDP 首部 + 32 字节载荷 |
| Wireshark · `ip.len` | **60 字节** | 20 字节 IPv4 首部（无选项）+ 40 字节 UDP 数据报 |

> **IPv4 载荷上限**　按最小 IPv4 首部计算，单个 UDP 数据报最多携带 `65,535 − 20 − 8 = 65,507` 字节应用数据。实际发送时还要考虑沿途链路能通过的最大 IP 包长度（路径 MTU），尽量避免 [IP 分片](#mtu)。

### 1.4 UDP 不可靠意味着什么

UDP 本身不提供：

- 送达确认；
- 丢包重传；
- 顺序保证；
- 重复数据报去重；
- 接收端流量控制；
- 网络拥塞控制。

如果业务需要可靠性，应由应用层实现：

1. 为消息分配唯一 ID 或序列号；
2. 接收端返回 ACK；
3. 发送端在超时后进行有限次数重试；
4. 接收端按消息 ID 去重；
5. 使用退避策略限制重试速率；
6. 为消息设置有效期，避免过期指令被执行；
7. 对具有副作用的操作实现幂等性。

**特别注意：超时不代表请求没有到达。** 请求可能已经执行，只是响应丢失。直接重试可能造成重复执行。

---

<a id="modes"></a>

## 2. 单播、广播与多播怎么选

### 2.1 三种方式对比

先看发送方知道什么。知道设备地址时，用单播直接问它。只知道设备在本地网络、监听某个端口时，可以在广播能传播到的范围（广播域）内提问。若收发双方事先约好了组地址，可以让感兴趣的接收方加入多播组。

| 维度 | 单播 | 广播 | 多播 |
|---|---|---|---|
| 目标 | 一个指定主机 | 一个广播域中的主机 | 加入指定组的主机 |
| 地址 | 单播 IP | IPv4 广播地址 | IPv4 多播组地址 |
| 接收条件 | 目标主机和端口可达 | 处于可接收的广播域 | 已加入组且网络允许转发 |
| 跨网段 | 由路由决定 | 通常不转发 | 需要多播路由支持 |
| 典型用途 | 请求/响应 | 局域网设备发现 | 一对多数据分发 |

“客户端/服务端”是应用角色；“单播/广播/多播”是网络分发模型。广播接收端可以通过单播向请求者回复。

### 2.2 单播（Unicast）

单播是一台主机向另一台指定主机发送数据，目标由 IP 地址和 UDP 端口确定。

典型场景：

- 客户端向服务端发送请求；
- 设备向控制端上报状态；
- 服务端向某个客户端回复。

UDP 单播不需要建立 TCP 式连接。Java 的 `DatagramSocket.connect()` 只是为 UDP Socket 设置默认对端，并过滤非该对端的数据报，不会执行 TCP 三次握手，也不提供可靠性。

### 2.3 广播（Broadcast）

在 IPv4 上发送 UDP 广播时，要同时考虑两个范围。二层决定广播帧可以传播到哪里，接收主机再根据 IP、协议、端口等条件决定是否交给程序。

<a id="domain"></a>

#### 什么是广播域？

**广播域是一个二层广播帧能够传播到的网络范围。** 以普通以太网为例，目的 MAC 为 `ff:ff:ff:ff:ff:ff` 表示广播。交换机把它复制到同一虚拟局域网（VLAN）内允许转发的其他端口。路由器不会把这个二层帧直接复制到另一个网络。

假设一台可管理交换机划分了两个 VLAN。图中省略了交换机与路由器的具体接线，`/26` 表示地址前 26 位是网络前缀，下一章再计算地址范围。

```text
VLAN 10    192.168.73.64/26                 VLAN 20    192.168.73.128/26

控制端 .88 ──┐
设备 A .89 ──┼── [二层交换] ── .65 [路由器] .129 ── [二层交换] ── 设备 C .130
设备 B .90 ──┘
```

控制端从 `192.168.73.88:53000` 向 `192.168.73.127:1500` 发出本子网广播。假设没有额外过滤，先预测谁会回复，再对照下表。

| 接收方 | 能否收到这份二层广播帧 | 程序的结果 |
|---|---|---|
| A 在 VLAN 10，监听 UDP 1500 | 能 | 请求内容通过校验后，单播回复 `.88:53000` |
| B 在 VLAN 10，只监听 UDP 9999 | 能 | 没有匹配 UDP 1500 的套接字，9999 上的程序读不到请求 |
| C 在 VLAN 20，监听 UDP 1500 | 不能 | 两个 VLAN 隔离广播，即使端口相同也收不到这份请求 |

**广播域和 IP 子网有什么区别？**

| 概念 | 由什么决定 | 如何判断 |
|---|---|---|
| 广播域（二层） | 交换机端口的 VLAN、网桥和转发拓扑 | 查 VLAN 配置，或在接收网卡抓取对方发出的广播帧 |
| IP 子网（三层） | 接口 IP 与网络前缀长度 | 用地址和掩码求网络地址，再看双方路由表 |

常见网络给一个 VLAN 分配一个 IP 子网，两者容易被混淆。同一 VLAN 能跨多台交换机，一台交换机也能划分多个 VLAN。在两个隔离的 VLAN 里手工配置相同前缀，设备仍然无法直接交换广播帧。反过来，同一 VLAN 上也可以配置多个 IP 子网，此时收到二层广播帧的主机未必把目标 IP 识别为本子网广播地址。

#### 广播帧和 IPv4 广播地址如何对应？

本例在以太网中使用目的 MAC `ff:ff:ff:ff:ff:ff`，IPv4 首部写入 `192.168.73.127`，UDP 首部写入目的端口 `1500`。三者属于不同层次。下面两种地址都属于 IPv4 层。

| 类型 | 地址 | 说明 |
|---|---|---|
| 受限广播 | `255.255.255.255` | 仅限本地链路，不由路由器转发 |
| 定向广播 | 某子网的广播地址，例如 `192.168.1.255`（/24） | 指向特定 IPv4 子网；路由器通常默认禁止转发 |

#### 为什么连着同一个 Wi-Fi 也可能发现不了设备？

- **广播并不等于所有“同一局域网”设备都一定能收到。** VLAN、无线客户端隔离、交换机广播抑制、防火墙和主机网络配置都可能影响广播接收。
- 广播通常不跨越路由器。若要跨子网发现设备，可以考虑发现代理、中继、服务注册或让拥有多个直连接口的控制端分别在各接口所属子网发送。
- IPv6 不使用广播，相关功能通过多播实现。

### 2.4 多播（Multicast）

多播是一台发送方将数据发往一个多播组地址，加入该组的接收方可以接收数据。

IPv4 多播地址范围为 `224.0.0.0`～`239.255.255.255`，即 `224.0.0.0/4`：

- `224.0.0.0/24`：链路本地控制用途地址范围，通常不被路由转发。
- `239.0.0.0/8`：管理范围多播地址，常用于组织内部规划。
- 多播接收端需要加入指定组，并选择正确的网络接口。
- 跨子网多播需要网络支持多播路由，仅设置多播地址无法保证跨网段交付。

以 `239.1.2.3:8899` 为例，接收端需要完成两个动作。

1. **绑定 UDP 8899**，让操作系统知道哪个套接字要接收这个端口的数据。
2. **在指定网卡加入 239.1.2.3 组**，让操作系统知道从哪张网卡接收这个组的流量。只在有线网卡入组，不能据此期待 Wi-Fi 接口也收到该组的数据。

发送端只发送时无需入组。多播组成员关系针对组地址与接口，UDP 端口由主机的传输层处理。即使加入同一个组，监听 UDP 9999 的程序也读不到发往 8899 的消息。

**IGMP（互联网组管理协议）** 用于 IPv4 主机向相邻多播路由器报告组成员关系；交换机可通过 **IGMP Snooping** 优化多播转发，避免把多播流量泛洪到未订阅该组的端口。

---

<a id="ipv4"></a>

## 3. IPv4 子网与广播地址计算

### 3.1 IPv4 地址与子网掩码

IPv4 地址为 32 bit，通常写成四段十进制数，例如 `192.168.1.6`。子网掩码中连续的 `1` 表示网络前缀，后续连续的 `0` 表示主机位。

例如：

```text
子网掩码：255.255.255.192
二进制：  11111111.11111111.11111111.11000000
CIDR：    /26
```

`/26` 表示前 26 位是网络前缀，剩余 6 位是主机位。

### 3.2 网络地址计算

网络地址 = IP 地址 AND 子网掩码。

示例：

- IP：`192.168.73.88`
- 掩码：`255.255.255.192`（`/26`）

最后一个字节：

```text
IP：      88  = 01011000
掩码：   192  = 11000000
AND：         = 01000000 = 64
```

网络地址为 `192.168.73.64`。

### 3.3 广播地址计算

广播地址 = 网络地址 OR 子网掩码取反。

对于 `/26`，主机位有 6 位，广播地址的主机位全部置 1：

- 网络地址：`192.168.73.64`
- 广播地址：`192.168.73.127`
- 常规可用主机范围：`192.168.73.65`～`192.168.73.126`

该子网共包含 `2^6 = 64` 个地址，传统子网规划下可用主机地址数为 `64 - 2 = 62`。

### 3.4 二进制推导

```text
IP 地址       192.168.73.88
              11000000.10101000.01001001.01011000

子网掩码      255.255.255.192
              11111111.11111111.11111111.11000000

网络地址      IP AND 掩码
              11000000.10101000.01001001.01000000
              192.168.73.64

广播地址      网络地址 OR (~掩码)
              11000000.10101000.01001001.01111111
              192.168.73.127
```

### 3.5 常见子网掩码

| CIDR | 子网掩码 | 地址总数 | 常规可用主机数 |
|---|---|---:|---:|
| /24 | 255.255.255.0 | 256 | 254 |
| /25 | 255.255.255.128 | 128 | 126 |
| /26 | 255.255.255.192 | 64 | 62 |
| /27 | 255.255.255.224 | 32 | 30 |
| /28 | 255.255.255.240 | 16 | 14 |
| /29 | 255.255.255.248 | 8 | 6 |
| /30 | 255.255.255.252 | 4 | 2 |

“可用主机数 = 地址总数 - 2”是常见传统子网规则，并非所有前缀都适用。例如 `/31` 可用于点到点链路，`/32` 表示单个地址。

### 3.6 私有 IPv4 地址

| 网段 | CIDR | 地址范围 |
|---|---|---|
| 10 网段 | `10.0.0.0/8` | 10.0.0.0～10.255.255.255 |
| 172 网段 | `172.16.0.0/12` | 172.16.0.0～172.31.255.255 |
| 192.168 网段 | `192.168.0.0/16` | 192.168.0.0～192.168.255.255 |

**为什么不能直接把最后一段改成 255？** 对于上面的 `192.168.73.88/26`，最后一段的前两位仍属于网络前缀。改成 `255` 会落入 `192.168.73.192/26`。程序可以直接读取网卡的 `InterfaceAddress.getBroadcast()`，见[广播实验](#broadcast)。

### 3.7 发给设备本身，还是先发给网关？

**默认网关**是没有更具体路由时使用的下一跳路由器。操作系统先查路由表，通常优先采用匹配前缀最长的路由。假设控制端只有 `192.168.73.64/26` 的直连路由和经 `.65` 的默认路由，没有其他特殊路由。

| 目的 IPv4 | 从控制端 .88 看 | 这一跳的以太网目的 MAC |
|---|---|---|
| `.89` | 同一子网的单播地址 | 设备 A 的 MAC |
| `.127` | 本子网的广播地址 | `ff:ff:ff:ff:ff:ff` |
| `.130` | 另一个子网的单播地址 | 网关 .65 的 MAC，IP 目的地址仍是 .130 |

**ARP（地址解析协议）**用来在本地链路上查找某个 IPv4 地址对应的 MAC。发送单播前，如果邻居缓存中没有下一跳的 MAC，主机会广播询问谁拥有该 IP，通常由持有者单播应答。发往 `.130` 时，控制端查询的是本地网关 `.65` 的 MAC。发往本子网广播地址时已经知道广播 MAC，无需逐台询问。

这也解释了两种抓包现象。第一次 UDP 单播前可能先出现 ARP 广播，缓存有效时再次发送就可能看不到。ARP 没有 UDP 端口，使用 `udp.port == 1500` 过滤会把它隐藏。

**随堂练习**　设备 C 的地址为 `192.168.73.130/26`。它所在子网的广播地址是什么？控制端能否直接向它单播？

**核对**　每个子网有 64 个地址，130 落在 128～191 这一段，所以广播地址是 `192.168.73.191`。若路由、回程路径与访问策略允许，控制端可以通过网关与 C 单播通信。即使单播成功，C 仍收不到 VLAN 10 内发往 `.127` 的广播。

---

<a id="api"></a>

## 4. Java UDP 收发 API

本章展示方法和代码片段。第 4.4 节对照 TCP 和 UDP 的读取结果，初学时可以先看表格。可独立编译运行的完整类从[第 5 章](#labs)开始。

### 4.1 DatagramSocket

`DatagramSocket` 是 Java UDP 通信的主要 API，负责发送和接收数据报。

```java
// 两种绑定方式，实际使用时通过 try-with-resources 关闭套接字
// 由系统分配临时端口
DatagramSocket client = new DatagramSocket();

// 绑定指定端口
DatagramSocket server = new DatagramSocket(1500);
```

Java 绑定本地端口时传入 `0`，表示请系统分配可用端口。用 `getLocalPort()` 可以查看分配结果。

| 方法 | 作用 |
|---|---|
| `send(DatagramPacket)` | 发送一个 UDP 数据报 |
| `receive(DatagramPacket)` | 阻塞等待并接收一个数据报 |
| `setSoTimeout(int)` | 设置接收超时，单位毫秒 |
| `setBroadcast(boolean)` | 设置是否允许广播 |
| `connect(InetAddress, int)` | 设置 UDP 默认对端并过滤其他来源，不建立 TCP 连接 |
| `close()` | 关闭 Socket，释放资源 |
| `getLocalPort()` | 获取本地端口 |

- `receive()` 默认阻塞。设置 `setSoTimeout(2000)` 后，等待超过 2 秒会抛出 `SocketTimeoutException`，但不会自动关闭 Socket。
- 若需要非阻塞 I/O 或 `Selector` 多路复用，可考虑 `java.nio.channels.DatagramChannel`。

#### 监听地址应该怎么选？

| 本地绑定 | 含义 | 适合的实验 |
|---|---|---|
| `127.0.0.1:8888` | 回环接口，数据留在本机 | 本机回显 |
| `192.168.73.89:8888` | 绑定设备 A 自己的一个地址 | 接收发往该地址的单播 |
| `0.0.0.0:1500` | IPv4 通配绑定，接受匹配本地端口的各接口流量 | 广播监听 |

Java 的 `new DatagramSocket(1500)` 使用通配地址。为了跨平台接收广播，优先用这种方式监听。只绑定本机单播地址时，系统可能不会投递目的地址为广播地址的包。通配绑定扩大了监听范围，应配合接口和防火墙策略。客户端发送时填写实际目标地址。

`setBroadcast(true)` 允许套接字发送广播。它不会选择子网、加入多播组或让路由器转发广播。指定本地源地址有助于控制源 IP，实际出口还要结合路由表判断。

### 4.2 DatagramPacket

发送数据：

```java
byte[] data = "hello".getBytes(StandardCharsets.UTF_8);
DatagramPacket packet =
        new DatagramPacket(data, data.length, targetAddress, targetPort);
socket.send(packet);
```

接收数据：

```java
byte[] buffer = new byte[2048];
DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
socket.receive(packet);

int length = packet.getLength();
int offset = packet.getOffset();

String message = new String(
        packet.getData(), offset, length, StandardCharsets.UTF_8);
```

关键点：

- `getData()` 返回底层缓冲区，不代表全部字节都是本次有效数据。
- `getLength()` 是本次实际收到的数据长度。
- `getOffset()` 是有效数据在缓冲区中的起始偏移。
- 接收缓冲区太小，数据报超出部分会被截断，不会在下一次 `receive()` 继续返回。
- 应使用明确的字符集（如 `StandardCharsets.UTF_8`），不能依赖平台默认字符集。

### 4.3 String.length() 不等于字节长度

Java `String.length()` 统计 UTF-16 代码单元数量，不等于 UTF-8 编码后的字节数。

例如 `"你好".length()` 为 2，UTF-8 编码后占 6 字节。下面的错误写法只发出前 2 字节，连第一个汉字都不完整。

```java
String message = "你好";
byte[] data = message.getBytes(StandardCharsets.UTF_8);

DatagramPacket packet =
        new DatagramPacket(data, message.length(), address, port);
```

改用编码后的数组长度，才能发出完整的 6 字节。

```java
byte[] data = "你好".getBytes(StandardCharsets.UTF_8);

DatagramPacket packet =
        new DatagramPacket(data, data.length, address, port);
```

<a id="boundaries"></a>

### 4.4 两次发送，接收端能读到什么？

假设发送端先发 `HELLO`，再发 `WORLD`。这两条消息用 UTF-8 编码后各占 5 字节。接收端第一次只给出 **3 字节**的空间，读到了 `HEL`。剩下的 `LO` 去了哪里？

- **TCP** 保留尚未读取的字节。连接正常时，下一次读取会从 `L` 开始。
- **UDP** 会丢弃当前数据报中放不下的 `LO`。如果下一份到达的数据报是 `WORLD`，下一次接收就从 `W` 开始。

#### TCP 如何读取连续的字节？

发送端对同一条 TCP 连接的输出流连续调用两次 `write()`。接收端能看到按顺序排列的 10 个字节，无法从字节流本身得知两次写入的分界点。

```text
write("HELLO")     write("WORLD")
       ↓                  ↓
   H  E  L  L  O  W  O  R  L  D
   └─────┘  └─────┘  └─────┘  ↓
     HEL      LOW      ORL    D
```

上图是每次最多读取 3 字节时的一种结果。第二次读到的 `LOW` 横跨两次写入，既有第一条消息末尾的 `LO`，也有第二条消息开头的 `W`。

| 每次最多读取 | 各次 `read()` 可能依次读到的内容 | 发生了什么 |
|---:|---|---|
| 10 字节 | `HELLOWORLD` | 一次读取包含两条消息，常称为“粘包” |
| 10 字节 | `HE` → `LLO` → `WORLD` | 第一条消息分两次读完，常称为“拆包” |
| 5 字节 | `HELLO` → `WORLD` | 这次恰好对齐，下一次运行仍可能不同 |
| 3 字节 | `HEL` → `LOW` → `ORL` → `D` | 一条消息可以分多次读取，一次读取也能跨消息 |

**缓冲区大小只决定一次最多读多少。** 对于非空缓冲区，阻塞式 `InputStream.read(buf)` 有数据可读时就可能返回，未必等到缓冲区填满。返回值是本次读到的字节数，返回 `-1` 表示到达流末尾。

如果业务要求每次处理一条完整消息，双方就要约定消息边界。例如本例约定每条消息固定为 5 字节，接收端可以用 `DataInputStream.readFully()` 循环读取，直到凑齐一条消息。若流提前结束，它会抛出 `EOFException`。

```java
// socket 是已连接的 TCP Socket，发送端按约定连续写入两条 5 字节消息
DataInputStream in = new DataInputStream(socket.getInputStream());
byte[] message = new byte[5];
for (int i = 0; i < 2; i++) {
    in.readFully(message);
    System.out.println(new String(message, StandardCharsets.UTF_8));
}
// 依次输出 HELLO、WORLD
```

对于变长消息，可以约定分隔符（如每行一条），或先发送长度字段，再发送正文。采用长度字段时，应先校验字节数上限，再分配缓冲区并读取正文。

#### UDP 如何逐份接收数据报？

发送端用同一个 UDP 套接字调用两次 `send()`，第一次发送 `HELLO`，第二次发送 `WORLD`。**每次成功的 `receive()` 只取出一份数据报**，即使缓冲区还有空间，也不会再拼入下一份数据报。

为单独观察消息边界，下面假设两份数据报都按发送顺序到达，且没有重复。

| 第一次接收容量 | 第一次收到 | 第二次接收容量 | 第二次收到 | 结果 |
|---:|---|---:|---|---|
| 10 字节 | `HELLO` | 10 字节 | `WORLD` | 两份数据报分别交付，每次只用 5 字节 |
| 3 字节 | `HEL` | 10 字节 | `WORLD` | 第一份的 `LO` 已丢弃，扩大缓冲区也无法补读 |
| 3 字节 | `HEL` | 3 字节 | `WOR` | 两份数据报分别被截断，`LO` 和 `LD` 都已丢弃 |

下面的 Java 片段演示第二行。若发送端只发了 `HELLO`，且没有其他数据报到达，第二次 `receive()` 会一直等待，直到超时或套接字关闭。

```java
// socket 是已绑定端口的 DatagramSocket
socket.setSoTimeout(3000);
for (int capacity : new int[]{3, 10}) {
    byte[] buffer = new byte[capacity];
    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
    socket.receive(packet);
    String text = new String(packet.getData(), packet.getOffset(),
            packet.getLength(), StandardCharsets.UTF_8);
    System.out.printf("容量=%d，收到=%d，内容=%s%n",
            capacity, packet.getLength(), text);
}
// 容量=3，收到=3，内容=HEL
// 容量=10，收到=5，内容=WORLD
```

**如何判断 UDP 数据报是否被截断？** 如果容量为 3，`getLength()` 返回 3，单凭这个值无法区分对方发的是 `HEL` 还是 `HELLO`。若协议规定载荷最多为 32 字节，可以给 `DatagramPacket` 分配 33 字节接收空间。收到 33 字节就能判定原报文超长并拒绝处理。[第 6 章的设备发现示例](#discovery)采用了这个做法。

> 这里的接收容量指传给 `DatagramPacket` 的可写字节数。操作系统的套接字接收缓冲区（`SO_RCVBUF`）负责排队存放尚未取走的数据报。调大队列容量，仍然无法让一个 3 字节的 `DatagramPacket` 装下 5 字节的消息。

---

<a id="labs"></a>

## 5. 基础实验：单播、广播与多播

以下实验使用 JDK 17 和 IPv4。把每个完整类保存为同名的 `.java` 文件，放在同一个空目录。两个终端都进入该目录，先启动接收端，再运行发送端。持续监听的程序用 `Ctrl+C` 停止。

| 实验 | 终端 A | 终端 B | 观察结果 |
|---|---|---|---|
| [单播](#unicast) | `java UnicastServer` | `java UnicastClient` | 客户端收到原文 |
| [广播](#broadcast) | `java BroadcastServer` | `java BroadcastClient 192.168.73.88` | 客户端打印首个有效回复 |
| [多播](#multicast) | `java MulticastReceiver 192.168.73.89` | `java MulticastSender 192.168.73.88` | 加入组的接收端打印消息 |
| [设备发现](#discovery) | `java DiscoveryDevice` | `java DiscoveryController 192.168.73.88` | 控制端汇总两秒内的回复 |

表中广播、多播、设备发现的 IP 参数均为**运行该命令的机器自己的 IPv4 地址**。在 Windows 用 `ipconfig` 查看，在 Linux 用 `ip -4 addr` 查看。广播和多播建议用同一测试网段的两台主机，分别编译所需文件。同机测试时两端填写同一个局域网地址。

<a id="unicast"></a>

### 5.1 单播：在本机验证一次往返

服务端绑定 `127.0.0.1:8888`。客户端使用临时端口，服务端从收到的包中读取这个端口，原样发回有效字节。

```shell
javac -encoding UTF-8 UnicastServer.java UnicastClient.java
```

#### UnicastServer.java

```java
import java.net.*;

public class UnicastServer {
    public static void main(String[] args) throws Exception {
        InetAddress local = InetAddress.getByName("127.0.0.1");
        try (DatagramSocket socket = new DatagramSocket(8888, local)) {
            System.out.println("Listening on 127.0.0.1:8888");
            byte[] buffer = new byte[2048];
            while (true) {
                DatagramPacket request = new DatagramPacket(buffer, buffer.length);
                socket.receive(request);
                DatagramPacket reply = new DatagramPacket(
                        request.getData(), request.getOffset(), request.getLength(),
                        request.getSocketAddress());
                socket.send(reply);
            }
        }
    }
}
```

#### UnicastClient.java

```java
import java.net.*;
import java.nio.charset.StandardCharsets;

public class UnicastClient {

    public static void main(String[] args) throws Exception {
        InetAddress serverAddress = InetAddress.getByName("127.0.0.1");
        int serverPort = 8888;

        try (DatagramSocket socket = new DatagramSocket()) {
            socket.connect(serverAddress, serverPort);
            socket.setSoTimeout(3000);

            String message = "Hello UDP";
            byte[] data = message.getBytes(StandardCharsets.UTF_8);

            DatagramPacket request = new DatagramPacket(
                    data, data.length, serverAddress, serverPort);

            socket.send(request);

            byte[] buffer = new byte[2048];
            DatagramPacket response =
                    new DatagramPacket(buffer, buffer.length);

            try {
                socket.receive(response);

                String reply = new String(
                        response.getData(),
                        response.getOffset(),
                        response.getLength(),
                        StandardCharsets.UTF_8);

                System.out.println("Reply: " + reply);
            } catch (SocketTimeoutException e) {
                System.out.println("Response timeout");
            }
        }
    }
}
```

正常时终端 B 输出 `Reply: Hello UDP`。把消息改为 `你好` 再编译运行，可以验证第 4 章的字节长度规则。

<a id="lan"></a>

#### 从本机回显过渡到两台机器

把已经跑通的回显程序复制到单独的实验目录。在允许测试的同一局域网内，设备 A 运行服务端，控制端运行客户端。**两处都写设备 A 的地址**，但一个用来绑定本机，另一个用来指定远端。

| 文件 | 只修改这一行 | 原因 |
|---|---|---|
| `UnicastServer.java` | `InetAddress local = InetAddress.getByName("192.168.73.89");` | 让服务端监听设备 A 的局域网地址 |
| `UnicastClient.java` | `InetAddress serverAddress = InetAddress.getByName("192.168.73.89");` | 让客户端向设备 A 发送，端口仍为 8888 |

1. 分别用 `ipconfig` 或 `ip -4 addr` 确认两机地址，用真实地址替换表里的示例。保持原始的单播回显逻辑。
2. 设备 A 先执行 `javac -encoding UTF-8 UnicastServer.java`，再执行 `java UnicastServer`。
3. 控制端执行 `javac -encoding UTF-8 UnicastClient.java`，再执行 `java UnicastClient`。看到 `Reply: Hello UDP` 表示这次 UDP 8888 往返成功。测试完停止回显服务。
4. 若失败，先查设备 A 的监听地址和 UDP 8888 入站规则。若成功而下一节广播失败，注意下一节同时换成了 UDP 8889，先核对新端口，再查广播地址和 VLAN。

> 两端都使用 `127.0.0.1` 时，每台机器访问的是自己。`ping` 使用 ICMP，能够收到回显也不能证明某个 UDP 端口上有应用等待接收。

<a id="broadcast"></a>

### 5.2 广播：向一个子网提问，等待第一条回复

客户端向所选网卡对应的广播地址发送 `DISCOVERY`，服务端从 UDP 8889 单播回复 `DEVICE_OK`。这里单独使用 8889，避免与第 6 章的二进制请求混用。

```shell
javac -encoding UTF-8 NetworkUtils.java BroadcastServer.java BroadcastClient.java
```

#### NetworkUtils.java

三个局域网实验共用这个类。传入本机地址后，广播程序读取对应的广播地址，多播程序用它确定收发接口。

```java
import java.net.*;

public final class NetworkUtils {
    private NetworkUtils() {}

    public static InterfaceAddress localAddress(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("请传入本机网卡的 IPv4 地址");
        }
        InetAddress ip = InetAddress.getByName(args[0]);
        NetworkInterface ni = NetworkInterface.getByInetAddress(ip);
        if (!(ip instanceof Inet4Address) || ni == null || !ni.isUp() || ni.isLoopback()) {
            throw new IllegalArgumentException("请选择已启用的非回环 IPv4 网卡");
        }
        for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
            if (ip.equals(ia.getAddress())) {
                return ia;
            }
        }
        throw new SocketException("找不到本机地址");
    }

    public static InterfaceAddress broadcastInterface(String[] args) throws Exception {
        InterfaceAddress ia = localAddress(args);
        if (ia.getBroadcast() == null) {
            throw new SocketException("该地址没有对应的广播地址");
        }
        return ia;
    }

    public static NetworkInterface multicastInterface(String[] args) throws Exception {
        InetAddress ip = localAddress(args).getAddress();
        NetworkInterface ni = NetworkInterface.getByInetAddress(ip);
        if (ni == null || !ni.supportsMulticast()) {
            throw new SocketException("网卡不可用或不支持多播");
        }
        return ni;
    }
}
```

#### BroadcastServer.java

```java
import java.net.*;
import java.nio.charset.StandardCharsets;

public class BroadcastServer {

    public static void main(String[] args) throws Exception {
        int port = 8889;
        byte[] buffer = new byte[2048];

        try (DatagramSocket socket = new DatagramSocket(port)) {
            System.out.println("Listening on UDP " + port);

            while (true) {
                DatagramPacket request =
                        new DatagramPacket(buffer, buffer.length);

                socket.receive(request);

                String message = new String(
                        request.getData(),
                        request.getOffset(),
                        request.getLength(),
                        StandardCharsets.UTF_8);

                if (!"DISCOVERY".equals(message)) {
                    continue;
                }

                System.out.printf(
                        "Received %s from %s:%d%n",
                        message,
                        request.getAddress().getHostAddress(),
                        request.getPort());

                String reply = "DEVICE_OK";
                byte[] replyData = reply.getBytes(StandardCharsets.UTF_8);

                DatagramPacket response = new DatagramPacket(
                        replyData,
                        replyData.length,
                        request.getAddress(),
                        request.getPort());

                socket.send(response);
            }
        }
    }
}
```

#### BroadcastClient.java

```java
import java.net.*;
import java.nio.charset.StandardCharsets;

public class BroadcastClient {
    public static void main(String[] args) throws Exception {
        InterfaceAddress ia = NetworkUtils.broadcastInterface(args);
        byte[] data = "DISCOVERY".getBytes(StandardCharsets.UTF_8);
        try (DatagramSocket socket = new DatagramSocket(0, ia.getAddress())) {
            socket.setBroadcast(true);
            socket.send(new DatagramPacket(data, data.length, ia.getBroadcast(), 8889));
            System.out.println("Sent to " + ia.getBroadcast().getHostAddress());

            byte[] buffer = new byte[128];
            long start = System.nanoTime();
            while (true) {
                long remaining = 3000 - (System.nanoTime() - start) / 1_000_000;
                if (remaining <= 0) break;
                socket.setSoTimeout((int) remaining);
                DatagramPacket reply = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(reply);
                } catch (SocketTimeoutException e) {
                    break;
                }
                String text = new String(reply.getData(), reply.getOffset(),
                        reply.getLength(), StandardCharsets.UTF_8);
                if (reply.getPort() == 8889 && "DEVICE_OK".equals(text)) {
                    System.out.println(reply.getSocketAddress() + " -> " + text);
                    return;
                }
            }
            System.out.println("Response timeout");
        }
    }
}
```

本例收到第一条有效回复就结束。若想列出所有响应设备，需要像第 6 章那样继续接收。这里也不能照搬单播客户端的 `connect()`，因为回复的源地址是各台设备的单播地址。

<a id="multicast"></a>

### 5.3 多播：加入同一个组

接收端绑定 UDP 8899，再在指定网卡上加入 `239.1.2.3`。发送端只需指定出口网卡和组地址。可以在两台接收机上分别入组，观察一次发送能否让两端都打印 `Received: Hello Multicast Group`。

```shell
javac -encoding UTF-8 NetworkUtils.java MulticastReceiver.java MulticastSender.java
```

#### MulticastReceiver.java

```java
import java.net.*;
import java.nio.charset.StandardCharsets;

public class MulticastReceiver {

    public static void main(String[] args) throws Exception {
        InetAddress group = InetAddress.getByName("239.1.2.3");
        int port = 8899;

        NetworkInterface networkInterface =
                NetworkUtils.multicastInterface(args);

        try (MulticastSocket socket = new MulticastSocket(port)) {
            socket.setNetworkInterface(networkInterface);

            SocketAddress groupAddress =
                    new InetSocketAddress(group, port);

            socket.joinGroup(groupAddress, networkInterface);

            try {
                byte[] buffer = new byte[2048];

                while (true) {
                    DatagramPacket packet =
                            new DatagramPacket(buffer, buffer.length);

                    socket.receive(packet);

                    String message = new String(
                            packet.getData(),
                            packet.getOffset(),
                            packet.getLength(),
                            StandardCharsets.UTF_8);

                    System.out.println("Received: " + message);
                }
            } finally {
                socket.leaveGroup(groupAddress, networkInterface);
            }
        }
    }
}
```

#### MulticastSender.java

```java
import java.net.*;
import java.nio.charset.StandardCharsets;

public class MulticastSender {

    public static void main(String[] args) throws Exception {
        InetAddress group = InetAddress.getByName("239.1.2.3");
        int port = 8899;

        byte[] data =
                "Hello Multicast Group".getBytes(StandardCharsets.UTF_8);

        try (MulticastSocket socket = new MulticastSocket()) {
            socket.setNetworkInterface(NetworkUtils.multicastInterface(args));
            socket.setTimeToLive(1);

            DatagramPacket packet =
                    new DatagramPacket(data, data.length, group, port);

            socket.send(packet);
        }
    }
}
```

`setTimeToLive(1)` 将多播限制在本地链路。TTL 控制转发跳数，接收等待时间由 `setSoTimeout()` 控制。

---

<a id="discovery"></a>

## 6. 综合实验：局域网设备发现

### 6.1 从一次广播收集多条回复

假设控制端为 `192.168.73.88/26`，系统分配了临时端口 `53000`。沿用[第 2.3 节的拓扑](#domain)，这次让设备 B 也从 UDP 9999 改为监听 UDP 1500。设备 A 和 B 都运行本章的设备端程序，回包时直接使用请求的源地址和源端口。

```text
控制端 .88:53000  ── 32 字节请求 ──→  广播地址 .127:1500
设备 A .89:1500   ── DEVICE_OK ───→  控制端 .88:53000
设备 B .90:1500   ── DEVICE_OK ───→  控制端 .88:53000
```

本例沿用附录的请求标识、长度和端口，响应改为固定文本。请配套运行本章的控制端与设备端。实际设备的格式以厂商协议为准。

| 项目 | 约定 |
|---|---|
| 请求标识 | `NESOFTECHOOHCETFOSEN` |
| 请求载荷长度 | 32 字节 |
| 编码 | ASCII |
| 填充 | 标识之后使用 `0x00` 填充 |
| 设备监听端口 | UDP 1500 |
| 请求发送方式 | IPv4 广播 |
| 设备响应方式 | 向请求源 IP 和源端口单播响应 |
| 响应内容 | UTF-8 文本 `DEVICE_OK`（9 字节） |

**按字节检查请求**。偏移 0～19 存放 20 个 ASCII 字节，偏移 20～31 补 12 个零。抓包时 UDP 长度字段为 `8 + 32 = 40`，Java 接收端的 `getLength()` 返回 32。设备端使用 33 字节缓冲区，这样超过 32 字节的请求即使被截断，也不会误通过长度校验。

### 6.2 编译与运行

把[第 5 章的 NetworkUtils.java](#broadcast) 与下面三个类放在一起。编译后按[实验表](#labs)先启动设备端，再运行控制端。

```shell
javac -encoding UTF-8 NetworkUtils.java DiscoveryProtocol.java DiscoveryDevice.java DiscoveryController.java
```

### 6.3 DiscoveryProtocol.java

```java
import java.nio.charset.StandardCharsets;

public final class DiscoveryProtocol {

    private DiscoveryProtocol() {
    }

    public static final int PORT = 1500;
    public static final int PACKET_LENGTH = 32;
    public static final String MAGIC = "NESOFTECHOOHCETFOSEN";

    private static final byte[] MAGIC_BYTES =
            MAGIC.getBytes(StandardCharsets.US_ASCII);

    public static byte[] createRequest() {
        if (MAGIC_BYTES.length > PACKET_LENGTH) {
            throw new IllegalStateException("Magic is longer than packet");
        }

        // 新建数组默认以 0 填充
        byte[] packet = new byte[PACKET_LENGTH];
        System.arraycopy(
                MAGIC_BYTES, 0,
                packet, 0,
                MAGIC_BYTES.length);

        return packet;
    }

    public static boolean isValidRequest(
            byte[] data, int offset, int length) {

        if (data == null
                || offset < 0
                || length != PACKET_LENGTH
                || offset > data.length - length) {
            return false;
        }

        // 校验固定协议标识
        for (int i = 0; i < MAGIC_BYTES.length; i++) {
            if (data[offset + i] != MAGIC_BYTES[i]) {
                return false;
            }
        }

        // 校验剩余填充区全部为 0
        for (int i = MAGIC_BYTES.length; i < length; i++) {
            if (data[offset + i] != 0) {
                return false;
            }
        }

        return true;
    }
}
```

### 6.4 DiscoveryDevice.java

```java
import java.net.*;
import java.nio.charset.StandardCharsets;

public class DiscoveryDevice {

    public static void main(String[] args) throws Exception {
        try (DatagramSocket socket =
                     new DatagramSocket(DiscoveryProtocol.PORT)) {

            System.out.println(
                    "Device discovery listener started on UDP "
                            + DiscoveryProtocol.PORT);

            byte[] buffer = new byte[DiscoveryProtocol.PACKET_LENGTH + 1];

            while (true) {
                DatagramPacket request =
                        new DatagramPacket(buffer, buffer.length);

                socket.receive(request);

                boolean valid = DiscoveryProtocol.isValidRequest(
                        request.getData(),
                        request.getOffset(),
                        request.getLength());

                if (!valid) {
                    continue;
                }

                String responseText = "DEVICE_OK";
                byte[] responseData =
                        responseText.getBytes(StandardCharsets.UTF_8);

                // 向请求的源 IP 和源端口单播回复
                DatagramPacket response = new DatagramPacket(
                        responseData,
                        responseData.length,
                        request.getAddress(),
                        request.getPort());

                socket.send(response);

                System.out.printf(
                        "Replied to %s:%d%n",
                        request.getAddress().getHostAddress(),
                        request.getPort());
            }
        }
    }
}
```

生产版本建议在响应中增加设备唯一 ID、型号、协议版本、服务端口和能力字段。不要把未经认证的发现请求当成可信控制命令。

### 6.5 DiscoveryController.java

```java
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

public class DiscoveryController {
    public static void main(String[] args) throws Exception {
        InterfaceAddress ia = NetworkUtils.broadcastInterface(args);
        Set<SocketAddress> devices = new HashSet<>();
        try (DatagramSocket socket = new DatagramSocket(0, ia.getAddress())) {
            socket.setBroadcast(true);
            byte[] data = DiscoveryProtocol.createRequest();
            socket.send(new DatagramPacket(data, data.length,
                    ia.getBroadcast(), DiscoveryProtocol.PORT));

            long start = System.nanoTime();
            byte[] buffer = new byte[128];
            while (true) {
                // 每轮只等待剩余时间，避免每收到一条回复就重新等两秒
                long remaining = 2000 - (System.nanoTime() - start) / 1_000_000;
                if (remaining <= 0) break;
                socket.setSoTimeout((int) remaining);
                DatagramPacket response = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(response);
                } catch (SocketTimeoutException e) {
                    break;
                }

                String text = new String(response.getData(), response.getOffset(),
                        response.getLength(), StandardCharsets.UTF_8);
                if (response.getPort() != DiscoveryProtocol.PORT
                        || !"DEVICE_OK".equals(text)) {
                    continue;
                }
                if (devices.add(response.getSocketAddress())) {
                    System.out.println("Device " + response.getSocketAddress());
                }
            }
        }
        System.out.println("Total: " + devices.size());
    }
}
```

### 6.6 如何读结果

按开头的例子，控制端可能打印以下内容。两条回复的先后顺序可以互换。

```text
Device /192.168.73.89:1500
Device /192.168.73.90:1500
Total: 2
```

- 同一个套接字负责发送和接收。若发送后立刻关闭，设备回复的临时端口就可能无人监听。
- `Total` 统计窗口内不同的源 IP 与端口组合。同一设备通过两张网卡回复可能被算两次，生产协议可加入设备唯一 ID 和请求 ID。
- `Total: 0` 只说明窗口内没有收到符合条件的回复。可按[抓包步骤](#capture)区分网络问题和协议问题。

---

<a id="review"></a>

## 7. 原始示例复盘

对照[附录 A](#original)时，先追踪一次按下回车后发出的字节，再看回复如何被打印。

| 检查点 | 附录中的行为 | 改进方式 |
|---|---|---|
| 发送时机 | 每读到一行非 `bye` 输入时发送一次，输入内容被覆盖 | 明确区分触发动作与协议内容，输入流只创建一次 |
| 广播地址 | 写死 `129.9.255.255`，在其他子网可能成为普通单播目标 | 从所选网卡读取广播地址 |
| 报文长度 | 分配 32 字节后写入标识，剩余位置为零 | 约定编码和填充规则，见[报文布局](#discovery) |
| 请求校验 | 注释提到校验，但收到任意数据就回复 | 检查长度、标识和每个填充字节 |
| 响应编码 | 将地址列表填入 1024 字节数组，按整个数组发送 | 约定字符集和有效长度，避免多余零字节及写入溢出 |
| 地址获取 | `getHostName()` 可能触发反向解析并返回主机名 | 数字 IP 用 `getHostAddress()`，服务地址单独配置 |
| 退出条件 | `bye` 只结束发送线程，另一线程仍可能阻塞 | 关闭共享套接字，接收线程识别关闭异常后退出 |

**多网卡设备如何上报地址？** `packet.getAddress()` 给出对端地址。设备端收到请求时，读到的是控制端 IP。控制端收到回复时，读到的是设备的回包源 IP。若业务服务监听在另一地址或端口，应在响应中明确公布服务端点。仅靠 `InetAddress.getLocalHost()` 无法判断哪个地址对控制端可达。

---

<a id="troubleshooting"></a>

## 8. 工程实践与故障排查

### 8.1 超时与阻塞

`receive()` 默认阻塞。请求/响应模式应设置合理超时：

```java
socket.setSoTimeout(3000);

try {
    socket.receive(packet);
} catch (SocketTimeoutException e) {
    // 在指定等待时间内没有收到数据
}
```

超时不代表请求一定没有送达，也不代表目标设备一定离线。

### 8.2 超时后是否重试

查询设备状态时，可以有限重试并逐次延长等待时间。若命令是“计数器加一”，首次请求可能已执行，仅回复丢失。此时重试必须沿用同一请求 ID，设备端识别重复请求后返回已有结果，避免再次累加。

<a id="mtu"></a>

### 8.3 报文长度与 IP 分片

**MTU（最大传输单元）**限制一条链路能承载的 IP 包长度。路径 MTU 取沿途这类限制中的最小值。假设路径 MTU 为 1500 字节，IPv4 首部没有选项，单个 UDP 数据报不分片时最多能装下 `1500 − 20 − 8 = 1472` 字节应用数据。隧道、VPN 等可能降低可用值。

| 发生位置 | 具体情形 | 接收程序看到什么 |
|---|---|---|
| IP 层 | IPv4 允许分片，且所有分片都能重组 | 仍是一份 UDP 数据报 |
| IP 层 | 无法分片且超过路径 MTU，或缺少分片 | 可能发送报错或收不到这份数据报 |
| Java 接收端 | 完整数据报已到达，接收容量只有 3 字节 | 只得到前 3 字节，其余被丢弃 |

因此，调整 Java 接收数组只能解决最后一行的问题。第 6 章的 32 字节请求加上两个首部也只有 60 字节，排查它的超时时可优先检查网卡、端口与广播域。

较大的 UDP 数据报可能在 IP 层发生分片。任意一个分片丢失，整个 IP 数据报都可能无法重组交付。

建议：

- 控制单个 UDP 数据报大小；
- 不要把 UDP 理论最大长度当作推荐长度；
- 大数据传输优先评估 TCP、QUIC 或应用层分片；
- 应用层分片需要消息 ID、分片序号、总片数、超时清理和总长度限制；
- 对外部长度字段设置上限，防止内存耗尽。

### 8.4 端口与防火墙

- 目标端口：接收程序监听的端口；
- 源端口：发送 Socket 本地端口；未指定时通常由系统分配；
- 回复目标端口：通常使用请求数据报的源端口。

排查时检查：

1. 接收程序是否绑定正确端口；
2. 发送程序是否发往正确 IP 和端口；
3. 本机防火墙是否允许对应 UDP 流量；
4. 路由器、交换机、无线 AP 是否启用客户端隔离或广播抑制；
5. 双方是否处于同一 VLAN/广播域；
6. 报文是否从预期网卡发出。

### 8.5 多线程与 Socket 生命周期

发送线程和接收线程可以共享同一个 `DatagramSocket` 进行收发，但必须明确资源生命周期：

- 明确由哪个线程/对象负责关闭 Socket；
- `receive()` 阻塞时，关闭 Socket 通常会使其异常退出；
- 普通布尔变量不能自动唤醒阻塞中的接收线程；
- 停止标记应使用 `volatile`、原子变量等线程安全方式发布；
- 线程退出后再释放依赖资源；
- 避免每轮循环重复创建不必要的流和缓冲区。

### 8.6 安全性

UDP 源 IP 和源端口可能被伪造，不能把收到请求视为可信身份认证。

设备发现协议应考虑：

- 限制请求报文最大长度；
- 严格校验 Magic、版本、消息类型和字段边界；
- 限制响应频率，防止广播触发大量响应；
- 避免在未认证响应中暴露敏感信息；
- 后续控制命令应有认证和完整性保护；
- 对有副作用的命令进行授权、重放保护和幂等处理。

### 8.7 常见故障排查表

| 现象 | 常见原因 | 排查方向 |
|---|---|---|
| 广播发送成功但设备无响应 | 广播地址错误、端口错误、设备未监听 | 核对网段掩码、广播地址、端口和设备状态 |
| 本机能收，其他机器收不到 | 防火墙、AP 客户端隔离、VLAN 隔离 | 检查网络策略与抓包 |
| 只有部分网卡可发现设备 | 多网卡路由选择不符合预期 | 枚举接口、绑定源地址、指定接口 |
| 收到乱码 | 两端字符集不一致或报文格式错误 | 固定字符集，按字节协议解析 |
| 字符串尾部有乱码/空字符 | 使用整个缓冲区解码 | 使用 `getOffset()` 和 `getLength()` |
| 报文内容不完整 | 接收缓冲区太小 | 按协议最大长度分配缓冲区 |
| 客户端一直阻塞 | `receive()` 没有设置超时 | 设置 `setSoTimeout()` |
| 设备响应 IP 不正确 | 多网卡下使用 `getLocalHost()` | 根据请求到达接口确定响应地址 |
| 多播接收不到 | 未加入组、网卡错误、IGMP/交换机配置问题 | 检查组地址、接口、IGMP Snooping 和路由 |
| 广播跨网段失败 | 路由器默认不转发广播 | 使用发现代理、中继或服务注册机制 |

<a id="capture"></a>

### 8.8 用 Wireshark 定位设备发现故障

#### 先确认主机与网络配置

| 核对目标 | Windows PowerShell | Linux |
|---|---|---|
| 本机 IPv4 与掩码 | `ipconfig` | `ip -4 addr` |
| 直连路由和默认网关 | `route print -4` | `ip -4 route` |
| IPv4 邻居缓存 | `arp -a` | `ip -4 neigh` |
| 设备端 UDP 1500 绑定 | `Get-NetUDPEndpoint -LocalPort 1500` | `ss -lun 'sport = :1500'` |

先启动设备端再检查端口。若看到通配地址和 1500，说明本机有套接字绑定该端口，仍要核实对应进程。邻居缓存只记录已学习到的邻居，不能据此列出广播域中的全部设备。

#### 再按发送顺序核对报文

在普通以太网上，可先用 `arp || udp.port == 1500` 观察地址解析与收发顺序。若要只看广播请求，用 `eth.dst == ff:ff:ff:ff:ff:ff && udp.dstport == 1500`。回包是单播，记得移除广播 MAC 条件。回环或未提供以太网头的抓包接口不适用 `eth.dst`。

在控制端和设备端选择各自的实验网卡，使用显示过滤器 `udp.port == 1500`。以下过滤条件对应第 6 章的协议。

| 顺序 | 显示过滤器 | 应看到什么 | 缺失时优先检查 |
|---|---|---|---|
| 1. 控制端发出 | `udp.dstport == 1500 && udp.length == 40` | 目的地址是本子网广播地址，记下源端口 | 本机 IP、掩码、出口网卡 |
| 2. 设备端收到 | `udp.dstport == 1500` | 与步骤 1 相同的请求 | VLAN、无线客户端隔离、广播抑制 |
| 3. 设备端回包 | `udp.srcport == 1500 && udp.length == 17` | 9 字节的 `DEVICE_OK`，目的端口与步骤 1 的源端口一致 | 防火墙、监听进程、请求标识和填充 |
| 4. 控制端收到 | `udp.srcport == 1500` | 各设备发来的单播回复 | 回程路由、入站规则、接收窗口和内容校验 |

抓包能看到回复而应用没有打印时，先确认目标端口仍由原套接字监听，再检查代码中的过滤条件。

---

<a id="recap"></a>

## 9. 复习速查与面试题

### 9.1 核心概念速查

| 概念 | 关键理解 |
|---|---|
| UDP | 无连接、面向数据报、尽最大努力交付 |
| DatagramSocket | Java UDP Socket，负责发送和接收 |
| DatagramPacket | 一份 UDP 数据报及其数据缓冲区 |
| 单播 | 发往一个指定 IP |
| 广播 | IPv4 中发往广播地址，面向广播域 |
| 多播 | 发往多播组地址，接收方主动加入组 |
| 子网掩码 | 确定网络前缀与主机位 |
| 网络地址 | IP AND 子网掩码 |
| 广播地址 | 网络地址 OR 掩码取反 |
| IGMP | IPv4 主机与多播路由器之间的组成员管理协议 |
| TTL | IP 转发跳数限制，不是秒数 |
| 广播域 | 一个二层广播帧能传播到的范围，通常由 VLAN 划分 |
| ARP | 查询本地链路上下一跳 IPv4 地址对应的 MAC |
| 默认网关 | 没有更具体路由时使用的下一跳 |
| 路径 MTU | 沿途各段链路允许的最大 IP 包长度中的最小值 |

### 9.2 面试常见问题

**Q1：UDP 为什么不可靠？**

UDP 不提供确认、重传、排序、去重和流量控制机制，只负责尽最大努力将数据报交给 IP 层发送。需要可靠性时由应用层实现。

**Q2：UDP 是面向报文还是面向字节流？**

面向数据报。每次发送是一份独立数据报，接收端按数据报接收；接收缓冲区过小会导致该数据报被截断。

**Q3：UDP 是否需要建立连接？**

不需要。`DatagramSocket.connect()` 只是设置默认对端并过滤其他来源的数据报，不会执行 TCP 三次握手。

**Q4：广播为什么通常不能跨路由器？**

广播的作用域通常限制在本地广播域。路由器默认不转发受限广播，定向广播也通常默认关闭转发，以降低广播风暴和安全风险。

**Q5：广播和多播有什么区别？**

广播面向一个广播域内的主机；多播面向加入特定组的主机。多播减少无关主机处理数据的负担，但依赖组成员管理和网络设备支持。

**Q6：为什么 UDP 接收端要使用 `packet.getLength()`？**

`getData()` 返回底层缓冲区，缓冲区可能比实际报文长。`getLength()` 才是当前收到的数据报有效长度。

**Q7：UDP 如何实现可靠传输？**

在应用层增加消息 ID、序列号、ACK、超时重传、去重、幂等、退避和拥塞控制等机制。重试可能导致重复执行，必须考虑业务幂等。

**Q8：设备发现为什么常用“广播请求 + 单播响应”？**

广播让同一广播域中地址未知的设备有机会收到发现请求；设备再根据请求源 IP 和端口单播回复，减少所有设备重复广播响应造成的流量。

### 9.3 综合自测

1. **两台机器单播互通，但跨 VLAN 发现失败，首先怀疑什么？** 单播可以经路由器转发，二层广播受 VLAN 限制。先确认两端的广播域，再决定是否在各网段部署发现代理。
2. **设备能抓到正确的请求，却没有发送回复，下一步查哪里？** 先看防火墙和 UDP 1500 的监听地址，再对照 32 字节协议检查标识和补零。抓包点看到帧并不保证应用已经收到。
3. **控制端只收到一台设备的回复，就能断言只有一台在线吗？** 不能。第 5 章广播客户端收到第一条有效回复就退出。第 6 章会持续收集，但仍受超时、丢包和去重方式影响。

### 9.4 延伸阅读

- [RFC 2644](https://www.rfc-editor.org/rfc/rfc2644) 说明路由器对定向广播的默认处理。
- [RFC 1112](https://www.rfc-editor.org/rfc/rfc1112) 说明 IPv4 主机如何发送多播及按接口加入多播组。
- [RFC 8085 §3.2](https://www.rfc-editor.org/rfc/rfc8085#section-3.2) 讨论 UDP 消息大小、路径 MTU 和分片。
- [JDK 17 DatagramSocket](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/net/DatagramSocket.html) 说明广播接收时的通配绑定、超时和收发行为。

---

<a id="original"></a>

## 附录 A：原始设备发现示例

以下两段代码保留原样，供[第 7 章](#review)逐项对照。固定地址 `129.9.255.255` 未必是本机所在子网的广播地址，且接收端没有实际校验请求。动手实验请使用[第 6 章](#discovery)。

### SendUDP.java

```java
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.ByteBuffer;

public class SendUDP {
  public static void main(String[] args) throws Exception {
    // Use this port to send broadcast packet 使用此端口发送广播数据包
    final DatagramSocket detectSocket = new DatagramSocket(); // 无参构造 port=0 随机绑定本地可用端口
    detectSocket.setBroadcast(true); // 允许广播

    // Send packet thread 向 129.9.255.255:1500 广播，用于发现局域网内的设备， 用于告知被探测设备上报的ip和端口
    new Thread(
            () -> {
              System.out.println("Send thread started.");
              while (true) {
                try {

                  // 获取报文内容
                  BufferedReader stdin = new BufferedReader(new InputStreamReader(System.in));
                  String outMessage = stdin.readLine();

                  if (outMessage.equals("bye")) break;

                  outMessage = "NESOFTECHOOHCETFOSEN"; // 协议固定消息内容，用于设备识别

                  // Send packet to hostAddress:1500, server that listen
                  // 1500 would reply this packet
                  // fix： 搜不到局域网IP 时排查报文长度必须大于一定值
                  int capacity = 32;
                  ByteBuffer buff = ByteBuffer.allocate(capacity);
                  buff.put(outMessage.getBytes());

                  // Broadcast address 129.9.255.255:1500
                  InetAddress hostAddress = InetAddress.getByName("129.9.255.255");
                  int packetPort = 1500; // 需要与接收端ReceiveUDP监听端口一致
                  DatagramPacket out =
                      new DatagramPacket(buff.array(), capacity, hostAddress, packetPort);
                  detectSocket.send(out); // 发送到 129.9.255.255:1500 路由器内进行广播

                  System.out.println("Send " + outMessage + " to " + hostAddress);
                } catch (IOException e) {
                  e.printStackTrace();
                }
              }
            })
        .start();

    // Receive packet thread 接收来自设备的响应
    new Thread(
            new Runnable() {
              @Override
              public void run() {
                System.out.println("Receive thread started.");
                while (true) {
                  byte[] buf = new byte[1024];
                  DatagramPacket packet = new DatagramPacket(buf, buf.length);
                  try {
                    // detectSocket.setSoTimeout(1000);//设置超时
                    detectSocket.receive(packet);
                    String rcvd =
                        "Received from "
                            + packet.getSocketAddress()
                            + ", Data="
                            + new String(packet.getData(), 0, packet.getLength());
                    System.out.println(rcvd);
                  } catch (IOException e) {
                    e.printStackTrace();
                  }
                }
              }
            })
        .start();
  }
}
```

### ReceiveUDP.java

```java
import java.net.*;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

// 接收端监听1500端口的UDP广播，接收到后判断是否满足协议
// 满足后获取发送端ip和端口，单播回ip地址列表
public class ReceiveUDP {
    public static void main(String[] args) throws Exception {

        int listenPort = 1500;
        DatagramSocket responseSocket = new DatagramSocket(listenPort);
        System.out.println("Server  started,  Listen  port:  " + listenPort);

        while (true) {
            byte[] buf = new byte[32];
            DatagramPacket packet = new DatagramPacket(buf, buf.length); // 按协议接受32个字节
            responseSocket.receive(packet); // 接受广播消息

            SocketAddress srcAddress = packet.getSocketAddress(); // 获取发送端 ip和端口

            String rcvd = "Received  " + new String(packet.getData()) + "  from  address:  " + srcAddress;
            System.out.println(rcvd); // 打印广播源地址

            // Send a response packet to sender 上报本机ip列表 按协议填充到1024
            String backData = getIpAddress().toString();
            byte[] data = backData.getBytes();
            int receiveLen = 1024;
            ByteBuffer buffer = ByteBuffer.allocate(receiveLen);
            buffer.put(data);
            System.out.println("Send  " + backData + "  to  " + srcAddress);
            DatagramPacket backPacket = new DatagramPacket(buffer.array(), receiveLen, srcAddress);
            responseSocket.send(backPacket);
        }
    }

    public static List<String> getIpAddress() {
        List<String> ips = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> allNetInterfaces = NetworkInterface.getNetworkInterfaces();
            InetAddress ip = null;
            while (allNetInterfaces.hasMoreElements()) {
                NetworkInterface netInterface = (NetworkInterface) allNetInterfaces.nextElement();
                if (netInterface.isLoopback() || netInterface.isVirtual() || !netInterface.isUp()) {
                    continue;
                } else {
                    Enumeration<InetAddress> addresses = netInterface.getInetAddresses();
                    while (addresses.hasMoreElements()) {
                        ip = addresses.nextElement();
                        if (ip != null && ip instanceof Inet4Address) {
                            ips.add(ip.getHostName());
                        }
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("IP地址获取失败" + e.toString());
        }
        return ips;
    }
}
```
