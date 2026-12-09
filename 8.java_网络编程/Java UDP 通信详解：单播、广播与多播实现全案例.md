# Java UDP 通信原理与实践

## 文档导航

1. [UDP 原理](#一udp原理)
2. [单播、广播、多播对比](#二单播广播多播的原理)
3. [IPv4、子网掩码与广播地址](#三ipv4地址与广播地址)
4. [Java UDP API 与关键细节](#四java-udp-api与关键细节)
5. [原代码问题与修正说明](#五原代码问题与修正说明)
6. [优化版设备发现代码](#六优化版局域网设备发现代码)
7. [优化版单播、广播、多播代码](#七优化版单播广播多播案例)
8. [工程实践与故障排查](#八工程实践与故障排查)
9. [学习总结](#九学习总结)
10. [附录 A：原始示例（保留对照）](#附录-a探测局域网内设备-简单版)

---

# 一、UDP 原理

## 1. UDP 的定位

UDP（User Datagram Protocol，用户数据报协议）是传输层协议，位于 IP 之上。应用程序将一份份独立的数据报交给操作系统，由 IP 层尽最大努力发送到目标主机。

UDP 的主要特点：

- **无连接**：发送前不需要像 TCP 那样建立连接。
- **面向数据报**：每次发送一份独立数据报，接收端以数据报为单位接收。
- **尽最大努力交付**：不保证送达、不保证顺序，也不保证不重复。
- **首部开销小**：UDP 首部固定为 8 字节。
- **不提供内建流量控制和拥塞控制**：需要时由应用层设计。

> UDP 并不意味着必然比 TCP 快。它减少了传输层维护连接和可靠性所需的机制，但如果应用层还要实现确认、重传、排序、去重和拥塞控制，也会引入额外成本。

## 2. UDP 与 TCP 的关键区别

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
| 常见用途 | DNS、NTP、实时音视频、局域网发现、游戏同步、QUIC | HTTP、HTTPS、文件传输、数据库连接、远程登录 |

**关键理解：**

TCP 的一次 `write()` 不对应对端的一次 `read()`，TCP 是字节流；UDP 每次 `send()` 发送一个数据报，接收端一次 `receive()` 接收一个数据报。若接收缓冲区过小，数据报可能被截断，剩余部分不会留到下一次 `receive()`。

## 3. UDP 报文结构

UDP 首部固定为 8 字节：

| 字段 | 长度 | 含义 |
|---|---:|---|
| 源端口 | 16 bit | 发送方应用程序端口（0～65535，0 表示未指定/动态分配） |
| 目的端口 | 16 bit | 接收方应用程序端口（1～65535） |
| 长度 | 16 bit | UDP 首部与数据部分总长度，最小为 8 |
| 校验和 | 16 bit | 用于检测传输差错；IPv4 中可为 0（表示不计算），IPv6 中通常必须使用 |

- UDP 长度字段表示 **UDP 首部 + 数据** 的总长度，不是单纯的业务数据长度。
- IPv4 下 UDP 数据报的理论数据部分上限为 **65,507 字节**（IPv4 最大总长度 65,535 减去最小 IPv4 首部 20 字节和 UDP 首部 8 字节）。但这不是推荐的业务报文大小：路径 MTU、IP 分片、操作系统和网络设备都会影响实际可用大小，工程上应尽量避免 IP 分片。

## 4. UDP 不可靠意味着什么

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

# 二、单播、广播、多播的原理

## 1. 单播（Unicast）

单播是一台主机向另一台指定主机发送数据，目标由 IP 地址和 UDP 端口确定。

典型场景：

- 客户端向服务端发送请求；
- 设备向控制端上报状态；
- 服务端向某个客户端回复。

UDP 单播不需要建立 TCP 式连接。Java 的 `DatagramSocket.connect()` 只是为 UDP Socket 设置默认对端，并过滤非该对端的数据报，不会执行 TCP 三次握手，也不提供可靠性。

## 2. 广播（Broadcast）

广播是 IPv4 的通信方式。发送方将数据报发往广播地址，使符合网络转发规则的同一广播域内主机有机会接收。

| 类型 | 地址 | 说明 |
|---|---|---|
| 受限广播 | `255.255.255.255` | 仅限本地链路，不由路由器转发 |
| 定向广播 | 某子网的广播地址，例如 `192.168.1.255`（/24） | 指向特定 IPv4 子网；路由器通常默认禁止转发 |

需要纠正的常见误解：

- **广播并不等于所有“同一局域网”设备都一定能收到。** VLAN、无线客户端隔离、交换机广播抑制、防火墙和主机网络配置都可能影响广播接收。
- 广播通常不跨越路由器。若要跨子网发现设备，可以考虑发现代理、中继、服务注册或由控制端逐网段探测等方案。
- IPv6 不使用广播，相关功能通过多播实现。

## 3. 多播（Multicast）

多播是一台发送方将数据发往一个多播组地址，加入该组的接收方可以接收数据。

IPv4 多播地址范围为 `224.0.0.0`～`239.255.255.255`，即 `224.0.0.0/4`：

- `224.0.0.0/24`：链路本地控制用途地址范围，通常不被路由转发。
- `239.0.0.0/8`：管理范围多播地址，常用于组织内部规划。
- 多播接收端需要加入指定组，并选择正确的网络接口。
- 跨子网多播需要网络支持多播路由，并非使用 D 类地址就自然能够跨网段。

**IGMP** 用于 IPv4 主机向相邻多播路由器报告组成员关系；交换机可通过 **IGMP Snooping** 优化多播转发，避免把多播流量泛洪到未订阅该组的端口。

## 4. 三种方式对比

| 维度 | 单播 | 广播 | 多播 |
|---|---|---|---|
| 目标 | 一个指定主机 | 一个广播域中的主机 | 加入指定组的主机 |
| 地址 | 单播 IP | IPv4 广播地址 | IPv4 D 类地址 |
| 接收条件 | 目标主机和端口可达 | 处于可接收的广播域 | 已加入组且网络允许转发 |
| 跨网段 | 由路由决定 | 通常不转发 | 需要多播路由支持 |
| 典型用途 | 请求/响应 | 局域网设备发现 | 一对多数据分发 |

“客户端/服务端”是应用角色；“单播/广播/多播”是网络分发模型。广播接收端可以通过单播向请求者回复。

---

# 三、IPv4 地址与广播地址

## 1. IPv4 地址与子网掩码

IPv4 地址为 32 bit，通常写成四段十进制数，例如 `192.168.1.6`。子网掩码中连续的 `1` 表示网络前缀，后续连续的 `0` 表示主机位。

例如：

```text
子网掩码：255.255.255.192
二进制：  11111111.11111111.11111111.11000000
CIDR：    /26
```

`/26` 表示前 26 位是网络前缀，剩余 6 位是主机位。

## 2. 网络地址计算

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

## 3. 广播地址计算

广播地址 = 网络地址 OR 子网掩码取反。

对于 `/26`，主机位有 6 位，广播地址的主机位全部置 1：

- 网络地址：`192.168.73.64`
- 广播地址：`192.168.73.127`
- 常规可用主机范围：`192.168.73.65`～`192.168.73.126`

该子网共包含 `2^6 = 64` 个地址，传统子网规划下可用主机地址数为 `64 - 2 = 62`。

## 4. 二进制推导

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

## 5. 常见子网掩码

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

## 6. 私有 IPv4 地址

| 网段 | CIDR | 地址范围 |
|---|---|---|
| 10 网段 | `10.0.0.0/8` | 10.0.0.0～10.255.255.255 |
| 172 网段 | `172.16.0.0/12` | 172.16.0.0～172.31.255.255 |
| 192.168 网段 | `192.168.0.0/16` | 192.168.0.0～192.168.255.255 |

原笔记中的 `129.9.255.255` 不能直接称为通用局域网广播地址。只有结合实际子网掩码，确认它是目标子网的定向广播地址时，才有相应意义。

---

# 四、Java UDP API 与关键细节

## 1. DatagramSocket

`DatagramSocket` 是 Java UDP 通信的主要 API，负责发送和接收数据报。

```java
// 绑定随机可用本地端口
DatagramSocket socket = new DatagramSocket();

// 绑定指定端口
DatagramSocket socket = new DatagramSocket(1500);
```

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

## 2. DatagramPacket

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

## 3. String.length() 不等于字节长度

Java `String.length()` 统计 UTF-16 代码单元数量，不等于 UTF-8 编码后的字节数。

错误：

```java
String message = "你好";
byte[] data = message.getBytes(StandardCharsets.UTF_8);

DatagramPacket packet =
        new DatagramPacket(data, message.length(), address, port);
```

正确：

```java
byte[] data = message.getBytes(StandardCharsets.UTF_8);

DatagramPacket packet =
        new DatagramPacket(data, data.length, address, port);
```

---

# 五、原代码问题与修正说明

本节不修改附录中的原始代码，只说明问题，并在后续章节提供新的优化实现。

| 原代码/原说明 | 问题 | 优化方向 |
|---|---|---|
| 固定使用 `129.9.255.255` | 不一定是当前网段广播地址 | 从目标网卡的 `InterfaceAddress.getBroadcast()` 获取 |
| 将 32 字节称为“最小长度要求” | 没有说明填充规则和协议依据 | 明确有效字段、报文总长度、填充字节和校验规则 |
| `Arrays.copyOf(data, 32)` | 会补零或截断，但两端必须约定 | 明确固定长度协议后再填充 |
| `String.length()` 作为数据包长度 | 字符数不等于编码字节数 | 使用 `byte[].length` |
| `new String(packet.getData())` | 会解码整个缓冲区，可能包含无效尾部 | 使用 offset、length 和明确字符集 |
| `getHostName()` 获取 IP | 可能触发反向 DNS，返回主机名 | 使用 `getHostAddress()` |
| `InetAddress.getLocalHost()` 作为设备 IP | 多网卡环境下不一定是请求到达的接口地址 | 根据实际接收接口确定对外地址 |
| 注释写校验协议但未实际校验 | 任意报文均会触发回复 | 严格校验长度、Magic、版本和字段 |
| `startsWith()` 判断协议 | 只验证前缀，未严格校验报文长度和格式 | 校验长度、Magic、版本和字段 |
| 每次循环创建输入流 | 不必要的资源和对象重复创建 | 将输入流放在循环外 |
| 接收线程无限阻塞 | 普通停止标记无法唤醒阻塞的 `receive()` | 使用超时轮询或关闭 Socket 结束接收 |
| 多播使用旧式 `joinGroup(group)` | 多网卡环境下接口选择不明确 | 使用 `joinGroup(SocketAddress, NetworkInterface)` |
| 把多播跨网段当成默认能力 | 跨网段需要多播路由支持 | 明确依赖 IGMP、路由器和网络配置 |

## 1. 关于原设备发现报文长度

原协议标识为 `NESOFTECHOOHCETFOSEN`，原示例使用 32 字节报文。

必须区分：

- **有效内容长度**：协议标识实际编码后的字节数；
- **数据报长度**：本次发送的数据报字节数；
- **缓冲区容量**：用于存放数据的数组容量。

如果设备协议规定必须发送 32 字节，就必须明确剩余字节的填充方式和接收端验证规则。不能仅凭经验断言“报文必须大于某个长度”，除非设备协议文档明确规定。

## 2. 关于设备端 IP 地址

`InetAddress.getLocalHost()` 不能保证得到设备在当前网络接口上的可访问地址。多网卡、VPN、虚拟网卡和容器环境中尤其如此。设备发现程序应根据请求到达的接口确定本机地址，或在配置中明确指定对外服务地址。

---

# 六、优化版局域网设备发现代码

本节给出一套与原示例并列的优化实现。保留原协议标识、UDP 端口和 32 字节请求格式作为教学约定，但**这不代表所有厂商设备都采用该协议**。

## 1. 设计约定

| 项目 | 约定 |
|---|---|
| 请求标识 | `NESOFTECHOOHCETFOSEN` |
| 请求长度 | 32 字节 |
| 编码 | ASCII |
| 填充 | 标识之后使用 `0x00` 填充 |
| 设备监听端口 | UDP 1500 |
| 请求发送方式 | IPv4 广播 |
| 设备响应方式 | 向请求源 IP 和源端口单播响应 |
| 响应内容 | 教学示例使用 UTF-8 文本，生产协议应定义结构化二进制/文本格式 |

## 2. DiscoveryProtocol.java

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
                || offset + length > data.length) {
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

## 3. NetworkUtils.java：获取网卡广播地址

```java
import java.net.*;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

public final class NetworkUtils {

    private NetworkUtils() {
    }

    public static List<InterfaceAddress> getIpv4BroadcastAddresses()
            throws SocketException {

        List<InterfaceAddress> result = new ArrayList<>();

        Enumeration<NetworkInterface> interfaces =
                NetworkInterface.getNetworkInterfaces();

        while (interfaces.hasMoreElements()) {
            NetworkInterface ni = interfaces.nextElement();

            if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) {
                continue;
            }

            for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                InetAddress address = ia.getAddress();
                InetAddress broadcast = ia.getBroadcast();

                if (address instanceof Inet4Address && broadcast != null) {
                    result.add(ia);
                }
            }
        }

        return result;
    }
}
```

这里返回所有符合条件的网卡广播地址，而不是简单取枚举到的第一个。多网卡设备可能连接多个网段，应按业务选择目标接口，必要时向多个接口分别发送。

## 4. DiscoveryDevice.java：设备端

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

            byte[] buffer = new byte[2048];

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

## 5. DiscoveryController.java：控制端

```java
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class DiscoveryController {

    public static void main(String[] args) throws Exception {
        List<InterfaceAddress> interfaces =
                NetworkUtils.getIpv4BroadcastAddresses();

        if (interfaces.isEmpty()) {
            throw new IllegalStateException(
                    "No active IPv4 broadcast interface found");
        }

        // 示例：对枚举到的每个 IPv4 广播地址发送请求。
        // 实际工程应允许配置网卡，避免向不相关网络广播。
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            socket.setSoTimeout(500);

            byte[] requestData = DiscoveryProtocol.createRequest();

            for (InterfaceAddress ia : interfaces) {
                InetAddress broadcast = ia.getBroadcast();

                DatagramPacket request = new DatagramPacket(
                        requestData,
                        requestData.length,
                        broadcast,
                        DiscoveryProtocol.PORT);

                socket.send(request);

                System.out.printf(
                        "Discovery sent to %s via local interface address %s%n",
                        broadcast.getHostAddress(),
                        ia.getAddress().getHostAddress());
            }

            // 收集响应：设置总时间窗口，而不是只接收一条回复
            long deadline = System.nanoTime() + 2_000_000_000L;
            byte[] responseBuffer = new byte[2048];
            Set<String> seenDevices = new HashSet<>();

            while (System.nanoTime() < deadline) {
                DatagramPacket response = new DatagramPacket(
                        responseBuffer,
                        responseBuffer.length);

                try {
                    socket.receive(response);
                } catch (SocketTimeoutException timeout) {
                    // 单次等待超时，继续检查总时间窗口
                    continue;
                }

                String message = new String(
                        response.getData(),
                        response.getOffset(),
                        response.getLength(),
                        StandardCharsets.UTF_8);

                // 示例按 "IP:端口" 简单去重；生产中建议按设备唯一 ID 去重
                String deviceKey = response.getAddress().getHostAddress()
                        + ":" + response.getPort();
                if (seenDevices.add(deviceKey)) {
                    System.out.printf(
                            "Device %s -> %s%n",
                            deviceKey,
                            message);
                }
            }
        }
    }
}
```

说明：

- 这里的 2 秒是示例发现窗口，应按设备数量和网络环境调整。
- `setSoTimeout(500)` 是单次 `receive()` 等待超时；外层 `deadline` 控制整个收集窗口。
- 生产代码应以设备唯一 ID（如 MAC/序列号/UUID）去重，而不是仅按 IP 或源端口去重。
- 同一个 Socket 发送请求和接收响应，响应会返回到该 Socket 的临时源端口。

---

# 七、优化版单播、广播、多播案例

## 1. 单播客户端：正确处理超时和字节长度

```java
import java.net.*;
import java.nio.charset.StandardCharsets;

public class UnicastClient {

    public static void main(String[] args) throws Exception {
        InetAddress serverAddress = InetAddress.getByName("127.0.0.1");
        int serverPort = 8888;

        try (DatagramSocket socket = new DatagramSocket()) {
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

## 2. 广播客户端：使用真实网卡广播地址

```java
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class BroadcastClient {

    public static void main(String[] args) throws Exception {
        int port = 1500;
        byte[] data = "DISCOVERY".getBytes(StandardCharsets.UTF_8);

        List<InterfaceAddress> interfaces =
                NetworkUtils.getIpv4BroadcastAddresses();

        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);

            for (InterfaceAddress ia : interfaces) {
                InetAddress broadcastAddress = ia.getBroadcast();
                DatagramPacket packet = new DatagramPacket(
                        data, data.length, broadcastAddress, port);

                socket.send(packet);
                System.out.printf(
                        "Broadcast sent to %s (interface %s)%n",
                        broadcastAddress.getHostAddress(),
                        ia.getAddress().getHostAddress());
            }
        }
    }
}
```

`255.255.255.255` 是受限广播地址，在多网卡或特定子网场景下未必符合预期；指定网卡或子网时，应优先使用该网卡实际的定向广播地址（`InterfaceAddress.getBroadcast()`）。

## 3. 广播服务端：接收后单播回复

```java
import java.net.*;
import java.nio.charset.StandardCharsets;

public class BroadcastServer {

    public static void main(String[] args) throws Exception {
        int port = 1500;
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

## 4. 多播接收端：明确指定网卡

```java
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;

public class MulticastReceiver {

    public static void main(String[] args) throws Exception {
        InetAddress group = InetAddress.getByName("239.1.2.3");
        int port = 8899;

        NetworkInterface networkInterface =
                findMulticastInterface();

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

    private static NetworkInterface findMulticastInterface()
            throws SocketException {

        Enumeration<NetworkInterface> interfaces =
                NetworkInterface.getNetworkInterfaces();

        while (interfaces.hasMoreElements()) {
            NetworkInterface ni = interfaces.nextElement();

            if (ni.isUp()
                    && !ni.isLoopback()
                    && ni.supportsMulticast()) {
                return ni;
            }
        }

        throw new SocketException(
                "No multicast-capable network interface found");
    }
}
```

生产程序应将网卡选择做成配置项，不应简单假设第一个支持多播的网卡就是目标网卡。

## 5. 多播发送端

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
            socket.setTimeToLive(1);

            DatagramPacket packet =
                    new DatagramPacket(data, data.length, group, port);

            socket.send(packet);
        }
    }
}
```

TTL 是 IP 转发跳数限制，不是秒数。设置为 1 通常用于限制在本地链路范围，最终行为仍受网络设备配置影响；在多网卡环境中，也可通过 `socket.setNetworkInterface(...)` 显式指定发送接口。

---

# 八、工程实践与故障排查

## 1. 超时与阻塞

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

## 2. 丢包、乱序与重复

UDP 允许丢包、乱序和重复。若业务需要可靠性，应考虑：

- sequence number：序列号；
- message ID：消息唯一标识；
- ACK：确认响应；
- timeout：确认等待超时；
- retry：有限次数重试；
- deduplication：接收端去重；
- idempotency：业务幂等；
- backoff：退避重试。

## 3. 报文长度与 IP 分片

较大的 UDP 数据报可能在 IP 层发生分片。任意一个分片丢失，整个 IP 数据报都可能无法重组交付。

建议：

- 控制单个 UDP 数据报大小；
- 不要把 UDP 理论最大长度当作推荐长度；
- 大数据传输优先评估 TCP、QUIC 或应用层分片；
- 应用层分片需要消息 ID、分片序号、总片数、超时清理和总长度限制；
- 对外部长度字段设置上限，防止内存耗尽。

## 4. 端口与防火墙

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

## 5. 多线程与 Socket 生命周期

发送线程和接收线程可以共享同一个 `DatagramSocket` 进行收发，但必须明确资源生命周期：

- 明确由哪个线程/对象负责关闭 Socket；
- `receive()` 阻塞时，关闭 Socket 通常会使其异常退出；
- 普通布尔变量不能自动唤醒阻塞中的接收线程；
- 停止标记应使用 `volatile`、原子变量等线程安全方式发布；
- 线程退出后再释放依赖资源；
- 避免每轮循环重复创建不必要的流和缓冲区。

## 6. 安全性

UDP 源 IP 和源端口可能被伪造，不能把收到请求视为可信身份认证。

设备发现协议应考虑：

- 限制请求报文最大长度；
- 严格校验 Magic、版本、消息类型和字段边界；
- 限制响应频率，防止广播触发大量响应；
- 避免在未认证响应中暴露敏感信息；
- 后续控制命令应有认证和完整性保护；
- 对有副作用的命令进行授权、重放保护和幂等处理。

## 7. 常见故障排查表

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

建议使用 Wireshark 等抓包工具验证数据报是否真正离开本机、目标 IP/端口是否正确、接收端是否有响应。应用日志只能证明程序调用了 `send()`，不能证明目标主机已经收到。

---

# 九、学习总结

## 1. 核心概念速查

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

## 2. 面试常见问题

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

广播让未知地址的设备都能收到发现请求；设备再根据请求源 IP 和端口单播回复，减少所有设备重复广播响应造成的流量。

---

# 附录 A：探测局域网内设备-简单版

> 说明：本附录保留原始教学示例，便于对照第 5 章指出的问题；实际开发建议使用第 6 章的优化版代码。

## 功能概述

UDP 广播允许一台主机向同一局域网中所有设备发送数据包，用于设备发现、状态同步等。

**实现思路：**

- **发送端**：周期性或按需向局域网广播固定格式的探测报文。
- **接收端（设备端）**：监听指定端口，收到报文后判断协议是否匹配，若匹配则回复设备信息。

- **发送线程**：
   持续向广播地址 `129.9.255.255:1500` 发送固定内容的 UDP 报文（`NESOFTECHOOHCETFOSEN`）。
   这相当于局域网设备发现报文（discovery packet），用来让设备响应自己的 IP 和端口。
- **接收线程**：
   监听来自任何设备的 UDP 回复包（例如：设备上报自身信息），打印收到的数据。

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