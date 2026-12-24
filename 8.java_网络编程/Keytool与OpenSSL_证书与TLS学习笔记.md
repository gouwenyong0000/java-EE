# Keytool 与 OpenSSL：证书、密钥管理与 TLS 实战笔记

订单服务发给仓库的金额从 100 变成了 900。仓库如何发现变化？如果金额没变，如何判断是谁发的？先在本地用一份文件验证，再看 TLS（传输层安全协议）怎样把这些机制用于网络连接。双向 TLS（mTLS）要求通信双方都验证对方的身份。

**实验目标**　在本机用 Java 建立双向 TLS 连接。客户端验证服务端身份，服务端拒绝没有证书的连接，随后仍能接收合法客户端并返回 `Hello Mutual TLS Client`。

## 从哪里开始

| 你的目标 | 建议顺序 | 完成标志 |
|---|---|---|
| 第一次接触密码学 | [订单实验](#basics) → [证书与信任链](#ch2) → [TLS 握手](#ch5) → [签发证书](#ch9) → [Java 联调](#ch10) | 能解释保密、验签、证书校验和授权分别解决什么问题 |
| 只装了 JDK，先跑通一次 | [环境准备](#prepare) → [第 9 章](#ch9) → [第 10 章](#ch10) | 看到双方身份和一行业务响应 |
| 已有 PEM 文件，想接入 Java | [判断文件内容](#ch4) → [格式转换](#ch12) → [检查条目](#inspect) | 私钥和叶子证书属于同一个别名 |
| 从零学习 OpenSSL 签发 | [环境准备](#prepare) → [第 8 章](#ch8) → [第 10 章](#ch10) | 证书离线验收和在线握手都通过 |
| 已遇到握手失败 | [错误速查](#ch13) → [对照实验](#negative) | 能指出哪一端拒绝了哪份证书及原因 |

<a id="prepare"></a>

### 实验环境与文件隔离

使用 JDK 17 和 Bash。Windows 可打开 Git Bash，PowerShell 不识别下文的反斜杠续行和 Bash 的 `read` 语法。预备课中的命令行密码学实验、第 8 章与部分诊断命令另需 OpenSSL 3.x。

```bash
java -version
javac -version
keytool -help
openssl version
```

在仓库外打开一个终端，创建独立工作目录。下面的命令每执行一次就产生一个新目录。记下最后输出的路径，第二个终端也要进入同一目录。

```bash
umask 077
lab=$(mktemp -d "$HOME/tls-lab.XXXXXXXX") && cd "$lab" && pwd
```

- 第 8、9 章是两条独立路线，**选一条即可**。若要比较两条路线，分别创建目录，避免覆盖同名私钥或混用两个同名的根 CA。
- 第 6、7 章是命令手册。只运行实验指定的小节，尤其不要反复生成同名密钥。第 8 章的叶子私钥文件未加密，仅用于隔离的本机实验。在 Windows 上另行确认目录访问权限。
- 为四个应用库分别记录密码，实验可用至少 8 位的临时 ASCII 口令。根 CA 私钥使用单独的密码。不要把私钥、口令、身份库提交到 Git 或复制到笔记中。

## 章节导航

**预备课　用一份订单理解密码学**

- [业务场景](#basics) → [编码与摘要](#digest) → [对称加密与 HMAC](#symmetric) → [公钥加密](#asymmetric) → [数字签名](#signature)

**第一篇　证书与 TLS 原理**

- [1. 全局认识：Keytool、OpenSSL 与 PKI](#ch1)
- [2. 基础原理：密钥、证书、CA 与信任链](#ch2)
- [3. X.509 证书结构与关键扩展](#ch3)
- [4. 常见文件格式与容器](#ch4)
- [5. TLS 与双向 TLS 原理](#ch5)
  - [1.2 时序图](#tls12) · [1.3 时序图](#tls13) · [双向认证时序图](#mtls-flow)
  - [证书验证](#tls-check) · [密钥派生](#tls-keys) · [记录加密](#tls-record) · [抓包](#tls-observe)

**第二篇　命令手册**

- [6. Keytool 使用手册](#ch6)
- [7. OpenSSL 使用手册](#ch7)

**第三篇　制证与 Java 联调**

- [8. 实战一：使用 OpenSSL 创建私有 CA 并签发证书](#ch8)
- [9. 实战二：使用 Keytool 创建 Java 双向 TLS 证书](#ch9)
- [10. Java JSSE 双向 TLS 示例](#ch10)
  - [运行 Java 实验](#run) · [对比四组握手日志](#tls-lab)

**第四篇　部署与格式转换**

- [11. Spring Boot、Nginx 与 Apache 配置](#ch11)
- [12. Keytool 与 OpenSSL 互操作](#ch12)

**第五篇　故障排查与运维**

- [13. 常见错误与排查路径](#ch13)
- [14. 安全规范与生产环境建议](#ch14)

**第六篇　速查与参考**

- [15. 常用命令速查](#ch15)
- [16. 需要牢牢记住的结论](#ch16)
- [17. 参考资料](#ch17)

---

<a id="basics"></a>

## 预备课　用一份订单理解密码学

### 0.1 先把业务问题说清楚

假设订单服务要向仓库发送 `order=42&amount=100`。仓库只接受授权订单服务发来的消息，希望旁人看不到内容，并且同一张订单只能发货一次。把一个“安全发送”的要求拆开，就能分别验证每个目标。

| 仓库关心的问题 | 安全目标 | 用什么验证 |
|---|---|---|
| 传输途中有人能看见金额吗？ | 机密性 | 用密钥加密，接收方用合适的密钥解密 |
| 收到的字节与发送时一致吗？ | 完整性 | 校验认证标签或数字签名 |
| 这份订单是谁发的？ | 来源认证 | 用已核实归属的公钥验签，或在双方约定的共享密钥下验证消息 |
| 同一份有效订单再次到达，要再发一次货吗？ | 防重放与业务幂等 | 校验请求时效，持久化订单号并原子地去重 |

实验在一台机器上模拟两个角色。先在[新建的实验目录](#prepare)运行以下 Bash 命令。0.2、0.5、0.6 使用 OpenSSL 3.x，0.3～0.4 的 Java 实验只需要 JDK 17 和这两个文件。

```bash
printf '%s' 'order=42&amount=100' > order.txt
printf '%s' 'order=42&amount=900' > changed.txt
wc -c order.txt changed.txt
```

两个文件都是 **19 字节**，只有一个字节不同。这里用 `printf` 避免额外换行。密码学工具处理的是字节，同样的文字换成其他编码、加上换行或改变 JSON 字段顺序，都可能改变参与计算的输入。

<a id="digest"></a>

### 0.2 编码、摘要和加密有什么区别？

**编码**约定如何表示数据。Base64 可以把任意字节表示为可打印字符，知道规则的人都能还原。**摘要**是哈希函数对输入计算出的固定长度结果，常用于比对内容。**加密**使用密钥把明文变成密文，持有相应解密密钥的一方才能恢复原文。

```bash
openssl base64 -A -in order.txt -out order.b64
openssl base64 -d -A -in order.b64 -out decoded.txt
cmp order.txt decoded.txt && echo 'Base64 round trip OK'
openssl dgst -sha256 order.txt decoded.txt changed.txt
```

先比较输出中的十六进制部分，忽略文件名。原文和解码结果的摘要相同，改过金额的文件得到不同摘要。SHA-256 输出 256 位，即 32 字节，写成十六进制是 64 个字符。即使输入是一个很大的安装包，输出长度也不变。摘要没有解密步骤，不能从摘要还原订单。

**为什么下载文件时还要看摘要从哪里来？** 如果仓库事先通过可信渠道获得了原订单的摘要，就能用它核对收到的文件。如果文件和摘要都来自同一个未经认证的来源，两者吻合只能说明彼此一致，无法确认是谁发布了这份订单。

这也解释了后面两种常见操作。PEM 文件中的 Base64 内容可以被解码，私钥是否加密要看实际格式。证书指纹通常对证书的 DER 字节计算摘要，直接对整份 PEM 文本运行 `dgst` 得到的值通常不同。可在[证书指纹实验](#fingerprint)中验证。

<a id="symmetric"></a>

### 0.3 对称加密和消息认证

**对称加密**指加密方和解密方使用同一把秘密密钥。以订单为例，订单服务和仓库都持有这把密钥，网络上只需传递密文及相关参数。实际系统还要解决双方如何安全获得密钥的问题。

**消息认证码（MAC）**用于验证内容是否得到共享密钥持有者的认可。HMAC 是使用哈希函数构造消息认证码的一种方法。仓库收到原文与 HMAC 后，用约定的密钥和收到的原文重新计算并比较。没有加密原文时，旁人仍能读到金额。由于双方都能生成标签，单靠 HMAC 不能向第三方区分究竟是哪一方生成了它。

**AES-GCM** 同时提供加密和认证，属于带关联数据的认证加密（AEAD）。本例不需要额外的关联数据，先认清四个量。

| 名称 | 本实验中的作用 | 能随密文发送吗？ |
|---|---|---|
| 密钥 Key | 双方共享的 AES 秘密密钥 | 必须保密 |
| 随机数 Nonce / IV | 标识本次加密，本例使用 12 字节 | 可以，同一密钥下每次加密必须使用不同的值 |
| 密文 Ciphertext | 加密后的订单内容 | 可以 |
| 认证标签 Tag | 解密时验证数据完整性，本例使用 16 字节 | 可以，必须验证通过后才能使用明文 |

如果需要让路由程序看见订单类型，同时防止它被悄悄改动，可以把类型作为关联数据（AAD）。AAD 参与认证，内容保持可见。收发双方必须提供完全相同的 AAD。

### 0.4 Java 实验：同一份订单，分别验证和加密

把下面的代码保存为 `OrderCrypto.java`。前半段只用 HMAC 验证，后半段单独使用 AES-GCM。两种实验各自生成独立密钥，密钥只保留在当前进程中。

```java
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;

public class OrderCrypto {
    public static void main(String[] args) throws Exception {
        byte[] order = Files.readAllBytes(Path.of("order.txt"));
        byte[] changed = Files.readAllBytes(Path.of("changed.txt"));

        // 发送方生成标签，接收方用同一把 HMAC 密钥重新计算。
        var macKey = KeyGenerator.getInstance("HmacSHA256").generateKey();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(macKey);
        byte[] tag = mac.doFinal(order);
        System.out.println("Original: " + MessageDigest.isEqual(tag, mac.doFinal(order)));
        System.out.println("Changed: " + MessageDigest.isEqual(tag, mac.doFinal(changed)));

        // 另起一个实验。生成一次性实验密钥和本次加密使用的 IV。
        var generator = KeyGenerator.getInstance("AES");
        generator.init(128);
        var key = generator.generateKey();
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        var params = new GCMParameterSpec(128, iv); // 标签长度的单位是位
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, params);
        byte[] sealed = cipher.doFinal(order);
        System.out.println("Ciphertext + tag: " + sealed.length);

        cipher.init(Cipher.DECRYPT_MODE, key, params);
        byte[] plain = cipher.doFinal(sealed);
        System.out.println("Decrypted: " + new String(plain, StandardCharsets.UTF_8));

        // 模拟传输时发生一个比特的变化，接收方必须拒绝该消息。
        byte[] damaged = sealed.clone();
        damaged[0] ^= 1;
        cipher.init(Cipher.DECRYPT_MODE, key, params);
        try {
            cipher.doFinal(damaged);
            throw new IllegalStateException("Expected authentication failure");
        } catch (AEADBadTagException expected) {
            System.out.println("Damaged: rejected");
        }
    }
}
```

```bash
javac -encoding UTF-8 OrderCrypto.java
java -cp . OrderCrypto
```

```text
Original: true
Changed: false
Ciphertext + tag: 35
Decrypted: order=42&amount=100
Damaged: rejected
```

**为什么输出 35？** 19 字节明文产生 19 字节密文，Java 的 GCM 加密结果末尾还有 16 字节认证标签。IV 单独保存在数组中，未计入 35。程序只加密了一次，后面两次解密都使用该次加密的 IV。真实应用中还需管理密钥、安排每把密钥下唯一的 IV 和处理重放，网络通信优先使用成熟的 TLS 实现。

<a id="asymmetric"></a>

### 0.5 非对称加密：收件人怎样保守秘密？

**非对称密码**使用一对相关的密钥。公钥可以分发，私钥由持有者保管。公钥加密、数字签名和密钥协商用途不同，具体密钥能做什么取决于算法和使用约束。

先看保密场景。仓库生成密钥对，订单服务拿到经核实的**仓库公钥**后，用 RSA-OAEP 加密短消息。仓库使用自己的私钥解密。请为下面的实验私钥设置临时口令，按提示输入，后续读取私钥时使用同一口令。

```bash
# 仓库生成密钥，只把 warehouse-pub.pem 交给订单服务
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -aes-256-cbc -out warehouse-key.pem
openssl pkey -in warehouse-key.pem -pubout -out warehouse-pub.pem

# 订单服务加密
openssl pkeyutl -encrypt -pubin -inkey warehouse-pub.pem \
  -pkeyopt rsa_padding_mode:oaep -pkeyopt rsa_oaep_md:sha256 \
  -pkeyopt rsa_mgf1_md:sha256 -in order.txt -out order.bin

# 仓库解密
openssl pkeyutl -decrypt -inkey warehouse-key.pem \
  -pkeyopt rsa_padding_mode:oaep -pkeyopt rsa_oaep_md:sha256 \
  -pkeyopt rsa_mgf1_md:sha256 -in order.bin -out received.txt
cmp order.txt received.txt && echo 'Decryption OK'
```

能看到 `Decryption OK`，说明仓库恢复了原始字节。任何拿到仓库公钥的人都能给仓库加密消息，因此这一步还无法判断发送方是谁。

RSA-OAEP 能处理的明文长度受密钥与摘要算法限制，这里只用 19 字节演示。大文件常用混合加密，由随机对称密钥加密文件，再保护这把密钥。第 5 章介绍的 TLS 1.3 通过密钥协商等机制派生流量密钥，不会用这里的 RSA 命令逐条加密订单。

<a id="signature"></a>

### 0.6 数字签名：仓库怎样核实发布者？

这次轮到**订单服务**生成自己的签名密钥对。它用私钥对订单签名，仓库用事先核实的订单服务公钥验证。签名随订单一起交付，订单本身仍然可读。两次实验故意使用不同角色、不同密钥，避免混淆“发给谁”和“谁发的”。

```text
订单服务    order.txt + 订单服务私钥   → 签名 → order.sig
仓库        order.txt + order.sig + 订单服务公钥 → 验签 → 通过或拒绝
```

```bash
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -aes-256-cbc -out issuer-key.pem
openssl pkey -in issuer-key.pem -pubout -out issuer-pub.pem
openssl dgst -sha256 -sign issuer-key.pem -out order.sig order.txt
openssl dgst -sha256 -verify issuer-pub.pem -signature order.sig order.txt
```

最后一条应输出 `Verified OK`。`dgst -sha256 -sign` 已在签名过程中处理消息摘要，直接输入原文件即可。验签使用完整的签名算法，不需要把摘要字符串再手工加密。

接下来逐条运行两次预期失败的对照，每次只变一个条件。

```bash
# 保留签名和公钥，只改订单金额
openssl dgst -sha256 -verify issuer-pub.pem -signature order.sig changed.txt

# 保留签名和订单，误用了仓库自己的公钥
openssl dgst -sha256 -verify warehouse-pub.pem -signature order.sig order.txt
```

两次都应出现 `Verification failure` 并返回非零状态。一次是内容不一致，另一次是验证公钥不匹配。仅看验签失败，无法断言一定有人改了金额，还需检查文件编码、密钥和算法配置。

**验签成功还有什么前提？** 仓库必须知道 `issuer-pub.pem` 确实属于获准发单的服务。实验在一个目录中生成材料，模拟了已经核实公钥归属的环境。实际系统可使用受信任的证书颁发机构（CA）签发的证书绑定身份和公钥，再由应用决定这个身份是否有发单权限。

### 0.7 把实验对应到 TLS

| 实验中的动作 | 验证时需要什么 | 在后文哪里出现 |
|---|---|---|
| 计算 SHA-256 摘要 | 原始字节，核对时还需可信的参考值 | [证书指纹](#fingerprint)、握手记录摘要 |
| 使用 HMAC | 共享秘密密钥 | TLS 1.3 的 Finished 消息验证 |
| 使用 AES-GCM | 对应方向的密钥、IV、密文、标签和约定的关联数据 | TLS 记录保护 |
| RSA-OAEP 加密 | 收件人的私钥用于解密 | 理解公钥加密的独立实验，TLS 1.3 不使用 RSA 密钥传输 |
| 验证数字签名 | 已确认归属的签名方公钥、签名和原消息 | [CA 签发证书](#ch2)、[TLS 握手签名](#ch5) |

**试着判断**　仓库再次收到完全相同的订单和有效签名，验签还会成功吗？会。验签说明这组消息、签名与公钥匹配。是否已发货要查业务记录，跨连接重复提交仍需应用层处理。

继续学习时先读[第 1～2 章](#ch1)，搞清楚公钥如何与身份绑定，再看[第 5 章](#ch5)如何建立会话。运行制证实验前重新创建独立目录，避免混用本节的订单密钥和第 8、9 章的 CA 密钥。

---

## 第一篇　证书与 TLS 原理

<a id="ch1"></a>

### 1. 全局认识：Keytool、OpenSSL 与 PKI

公钥基础设施（PKI）把“如何核实公钥归属”落实到身份审核、证书签发、信任分发、更新与吊销。Keytool 和 OpenSSL 能操作其中的密钥、证书和文件。先看两者的分工，具体命令留到第 6、7 章查阅。

#### 1.1 两个工具的定位

| 维度 | Keytool | OpenSSL |
|---|---|---|
| 所属生态 | JDK 自带的密钥和证书管理命令行工具 | 跨平台密码学、证书和 TLS 工具集及开发库 |
| 核心职责 | 管理 Java `KeyStore` 中的密钥条目、证书和证书链 | 生成密钥、创建 CSR、签发/检查证书、验证证书链、格式转换、测试 TLS 连接等 |
| 常见格式 | JKS、PKCS12 | PEM、DER、PKCS12，以及多种密钥编码格式 |
| 典型使用场景 | Java 服务端身份密钥库、客户端密钥库、信任库 | 私有 CA、Nginx 证书、证书签发与验证、密钥格式转换、TLS 连通性诊断 |
| 私钥处理 | 可生成、保存、导入和使用私钥；不提供通用的私钥 PEM 直接导出命令 | 可生成、读取、转换和导出私钥；必须谨慎保护导出文件 |
| CA 能力 | `-gencert` 可以对 CSR 签名，适合简单实验和证书链演示 | 提供较完整的证书操作能力；`openssl ca` 可维护 CA 数据库、序列号和吊销信息 |

**不要把工具定位理解成“Keytool 不能签发证书”。** Keytool 可以通过 `-gencert` 对 CSR 签名，但它不是完整的 CA 运营系统，不适合单独承担生产 CA 的生命周期管理。

#### 1.2 什么时候用哪个工具

| 任务 | 建议工具 | 原因 |
|---|---|---|
| Java 应用生成测试密钥库 | Keytool | 直接生成 Java 可加载的密钥库 |
| Java 服务端加载私钥和证书链 | Keytool / Java `KeyStore` API | 与 JSSE 直接衔接 |
| 创建私有根 CA、签发服务器或客户端证书 | OpenSSL | 证书扩展和签发控制更灵活 |
| Nginx、Apache 使用 PEM 证书和私钥 | OpenSSL | 常见部署接口直接使用 PEM 文件 |
| JKS 与 PKCS12 转换 | Keytool | `-importkeystore` 可迁移密钥库条目和证书链 |
| PEM / DER / PKCS12 转换 | OpenSSL | 提供多种证书、私钥和容器转换命令 |
| 排查远程 HTTPS 服务 | OpenSSL | `s_client` 可直接观察握手和证书链 |
| Java TLS 程序调试 | Keytool + JSSE 调试参数 | Keytool 检查本地密钥库；JSSE 日志定位握手行为 |

#### 1.3 先区分三个层次

理解证书工具时，建议把问题拆成三个层次：

1. **密码学材料层**：私钥、公钥、证书、证书签名请求（CSR）。
2. **存储与编码层**：JKS、PKCS12、PEM、DER 等文件格式或容器。
3. **通信协议层**：TLS 如何验证身份、协商密钥并保护通信。

例如：

- RSA 私钥属于密码学材料；
- `server.p12` 是保存私钥和证书链的容器；
- TLS 是使用这些材料完成身份认证和安全通信的协议。

这三个层次不能混为一谈。**证书不是密钥库，PEM 不是证书类型，TLS 也不是证书格式。**

---

<a id="ch2"></a>

### 2. 基础原理：密钥、证书、CA 与信任链

#### 2.1 公钥与私钥

非对称密码算法会形成一对数学上相关的密钥：

- **私钥（Private Key）**：由密钥所有者保管，不应随意外发。
- **公钥（Public Key）**：可以公开分发，通常放在数字证书中。

常见用途包括：

| 机制 | 私钥作用 | 公钥作用 | 主要解决的问题 |
|---|---|---|---|
| 数字签名 | 按签名算法对消息生成签名 | 验证签名 | 数据完整性、签名者持有对应私钥的证明 |
| RSA 旧式密钥传输 | 解密由公钥加密的密钥材料 | 加密密钥材料 | 传统 RSA 密钥交换场景中的密钥传输 |
| ECDHE / DHE 临时密钥协商 | 使用本方临时私密参数参与协商 | 交换临时公有参数 | 双方协商共享秘密，通常提供前向保密 |

需要注意：**数字签名不是“私钥加密、公钥解密”的通用表述。** 现代签名算法有各自的数学定义，正确理解应是“私钥生成签名，公钥验证签名”。

#### 2.2 数字证书是什么

数字证书（通常指 X.509 证书）可以理解为一份由签发者数字签名的身份声明，核心内容包括：

- 证书主体（Subject）：证书代表谁，例如服务域名或组织。
- 证书公钥（Subject Public Key）：主体对应的公钥。
- 证书颁发者（Issuer）：谁签发了证书。
- 序列号（Serial Number）：由签发者分配，用于标识证书。
- 有效期（Validity）：证书允许使用的起止时间。
- 签名算法与签名值：用于验证证书内容是否被签发者认可。
- X.509 扩展：例如 SAN、Key Usage、Extended Key Usage、Basic Constraints。

X.509 公钥证书**不包含主体私钥**。服务器证书公开给客户端，私钥留在服务器一侧。

#### 2.3 CA 是什么

CA（Certificate Authority，证书颁发机构）负责依据一定的身份验证和签发策略，为主体的公钥签发证书。

典型过程：

1. 申请方本地生成密钥对。
2. 申请方把公钥和申请信息写入 CSR，并用对应私钥签名。
3. 申请方把 CSR 提交给 CA。
4. CA 验证申请主体及申请内容，并决定是否签发。
5. CA 使用自己的 CA 私钥对证书内容签名，生成证书。
6. 申请方取得证书，并与自己的私钥配合使用。

关键点：**申请方通常不需要把自己的私钥交给 CA。** CSR 中携带的是公钥及申请信息，并由申请方使用对应私钥对 CSR 内容签名，以证明其持有该私钥。

#### 2.4 CSR 是什么

CSR（Certificate Signing Request，证书签名请求）通常遵循 PKCS#10 格式，包含：

- 申请主体信息（Subject）；
- 申请公钥（Subject Public Key）；
- 可选的扩展请求，例如 SAN；
- 使用对应私钥生成的 CSR 自签名。

CSR **不是证书**，也不代表 CA 已经信任申请方。

CA 可以接受、修改或忽略 CSR 中请求的扩展。不能假定“CSR 里写了 SAN，签发出来的证书就一定有 SAN”。签发策略必须显式配置。

##### 从订单签名到证书签名，谁在签什么？

| 场景 | 谁用私钥签 | 签名覆盖什么 | 验证方使用哪把公钥 |
|---|---|---|---|
| 订单文件 | 订单服务 | 约定格式的订单字节 | 已核实的订单服务公钥 |
| CSR 申请 | 证书申请者 | 申请信息，包括请求绑定的公钥 | CSR 中申请者的公钥，另需审核身份 |
| X.509 证书 | CA | 待签名证书部分，包括主体公钥、有效期和扩展 | 签发 CA 的公钥，需能建立信任 |
| TLS 1.3 CertificateVerify | 当前握手中出示证书的一方 | 带角色上下文和握手记录摘要的签名输入 | 该方叶子证书中的公钥 |

以仓库作为 TLS 服务端为例，CA 在签发时签一次证书，仓库在每次需要证书签名的完整握手中对本次握手签名。订单服务用 CA 的公钥验证仓库证书，再用证书中的仓库公钥验证握手签名。CA 不参与每次下单，TLS 也不会自动给数据库里保存的每一份订单附上可独立验证的文件签名。

#### 2.5 证书链与信任链

常见的证书链结构：

```text
客户端 / 服务端信任库中的根 CA（Trust Anchor）
                 │ 签发
                 ▼
             中间 CA
                 │ 签发
                 ▼
          服务器 / 客户端终端证书
```

- **根 CA（Root CA）**：通常是自签名证书，作为信任锚预先分发到客户端或服务端的信任库。
- **中间 CA（Intermediate CA）**：由上级 CA 签发，用于进一步签发终端证书。
- **终端证书（Leaf / End-Entity Certificate）**：代表网站、服务或客户端，不应再作为 CA 签发其他证书。

证书链验证并不是“证书文件里写了某个 CA 名称就可信”。验证方需要从终端证书开始，检查签名能否逐级验证，最终是否到达本地信任的信任锚，并检查有效期、用途、名称和算法策略等约束。

#### 2.6 自签名证书与 CA 签发证书

| 类型 | 含义 | 默认是否被任意客户端信任 |
|---|---|---|
| 自签名终端证书 | 证书由其自身对应的私钥签名 | 否，需要客户端显式信任或采用其他信任机制 |
| 自签名根 CA 证书 | CA 根证书由自身私钥签名 | 否，必须通过安全渠道预先安装为信任锚 |
| CA 签发的终端证书 | 终端证书由受信 CA 或其下级 CA 签名 | 取决于验证方是否信任该 CA 链，以及名称、有效期和用途是否符合要求 |

“自签名”只说明签名者和证书主体相同，不代表证书天然可信。

#### 2.7 Keystore 与 Truststore

| 名称 | 主要用途 | 常见内容 | TLS 中的典型角色 |
|---|---|---|---|
| Keystore（密钥库） | 保存本方身份凭据 | 私钥、对应证书、证书链；也可保存受信任证书 | 提供本端身份，交给 KeyManager 使用 |
| Truststore（信任库） | 保存本端信任的证书或信任锚 | 根 CA、中间 CA 或明确选择信任的证书 | 验证远端身份，交给 TrustManager 使用 |

这是按**用途**进行的逻辑区分，并不是两种完全不同的文件格式。Java 中两者都通过 `KeyStore` API 加载；同一个 PKCS12 文件在技术上也可能同时包含私钥条目和受信任证书条目。

实际部署建议分开管理：

- `server-identity.p12`：服务端私钥和服务端证书链。
- `server-trust.p12`：服务端用来验证客户端证书的 CA。
- `client-identity.p12`：客户端私钥和客户端证书链。
- `client-trust.p12`：客户端用来验证服务端证书的 CA。

---

<a id="ch3"></a>

### 3. X.509 证书结构与关键扩展

#### 3.1 Subject Distinguished Name（DN）

DN 是证书主体的名称属性集合，常见字段：

| 字段 | 含义 | 示例 | 说明 |
|---|---|---|---|
| CN | Common Name | `CN=api.example.com` | 历史上常用于主机名；现代 TLS 主机名校验应以 SAN 为准 |
| OU | Organizational Unit | `OU=Platform` | 组织单元或部门 |
| O | Organization | `O=Example Ltd` | 组织名称 |
| L | Locality | `L=Singapore` | 城市或地区 |
| ST | State / Province | `ST=Singapore` | 州或省 |
| C | Country | `C=SG` | 通常使用 ISO 3166-1 alpha-2 两位国家代码 |

根 CA 的 CN 可以写 `Example Root CA`；服务器证书的 CN 可以写域名，但**不要把 CN 当作现代主机名校验的唯一依据**。

#### 3.2 SAN：Subject Alternative Name

SAN 是主体备用名称扩展。现代 TLS 客户端会使用 SAN 校验访问的 DNS 名称或 IP 地址。

示例：

```text
DNS:api.example.com
DNS:www.example.com
IP:192.0.2.10
IP:127.0.0.1
```

注意：

- 通过域名访问，应使用 `DNS` 类型 SAN。
- 通过 IP 地址访问，应使用 `IP` 类型 SAN。
- `IP:127.0.0.1` 与 `DNS:127.0.0.1` 不是同一回事。
- [RFC 9525](https://www.rfc-editor.org/rfc/rfc9525.html#section-6.3) 要求通过 SAN 标识服务。即使某些旧实现仍会回退到 CN，也应签发包含正确 SAN 的证书。

#### 3.3 Basic Constraints（基本约束）

用于说明证书主体是否为 CA，以及证书链路径长度约束。

| 配置 | 意义 |
|---|---|
| `CA:TRUE` | 证书可作为 CA 证书使用（仍须满足其他约束） |
| `CA:FALSE` | 终端证书，不用于签发其他证书 |
| `pathlen:0` | 路径验证时，该 CA 下方允许的非自颁发中间 CA 数量为 0，仍可直接签发叶子证书 |

路径长度约束由验证方检查，不能阻止私钥持有者执行签名。作为本地信任锚的根证书，其扩展是否受到检查还取决于验证实现和信任策略。见 [RFC 5280 §4.2.1.9](https://www.rfc-editor.org/rfc/rfc5280#section-4.2.1.9)。

根 CA 通常需要 `Basic Constraints: critical, CA:TRUE`。终端证书应明确为 `CA:FALSE`，或者按适用标准省略该扩展。

#### 3.4 Key Usage（KU）

限制证书公钥可以用于哪些密码学操作。

| KU | 含义 | 常见用途 |
|---|---|---|
| `digitalSignature` | 数字签名 | TLS 证书认证签名、代码签名等 |
| `keyEncipherment` | 密钥加密/封装相关用途 | 传统 RSA 密钥传输场景 |
| `keyAgreement` | 密钥协商 | DH / ECDH 等密钥协商用途 |
| `keyCertSign` | 签发证书 | CA 证书 |
| `cRLSign` | 签发 CRL | CA 证书 |
| `dataEncipherment` | 直接加密数据 | 现代 TLS 服务器证书通常不需要依赖此用途 |

KU 是“允许做什么”的约束，不是算法名称。

#### 3.5 Extended Key Usage（EKU）

EKU 用于进一步限制证书用途。

| EKU | 含义 |
|---|---|
| `serverAuth` | TLS 服务器身份认证 |
| `clientAuth` | TLS 客户端身份认证 |
| `codeSigning` | 代码签名 |
| `emailProtection` | 邮件保护 |
| `timeStamping` | 时间戳 |

用于双向 TLS 时：

- 服务端证书应包含 `serverAuth`；
- 客户端证书应包含 `clientAuth`；
- 若一张证书确实需要兼任两种角色，可以按签发策略同时包含两种 EKU，但通常建议按角色分开签发。

#### 3.6 证书的签名到底保护什么

CA 按签名算法对待签名部分（TBSCertificate）的 DER 编码生成数字签名。以本实验的 SHA256withRSA 为例，算法内部会对这部分字节计算 SHA-256 摘要。验证方使用 CA 公钥验证签名。

因此：

- 签名用于证明证书内容没有被篡改，并验证其签发来源；
- 证书本身通常是公开信息，不靠加密来保密；
- 证书中的公钥属于证书主体，签发者的公钥用于验证证书签名，两者角色不同。

---

<a id="ch4"></a>

### 4. 常见文件格式与容器

#### 4.1 文件扩展名对照

| 扩展名 / 名称 | 实际含义 | 常见内容 | 重要提醒 |
|---|---|---|---|
| `.jks` | Java KeyStore 容器 | 私钥条目、证书链、受信任证书 | JKS 是一种具体密钥库格式，不是所有 Java 密钥库的统称 |
| `.p12` / `.pfx` | PKCS#12 容器 | 私钥、证书、证书链 | 跨平台使用广泛，Java 与 OpenSSL 均支持 |
| `.pem` | PEM 文本封装格式 | 证书、私钥、公钥、CSR 或多份证书链 | PEM 是编码/封装形式，不代表内容一定是证书 |
| `.der` | DER 二进制编码 | 证书、CSR、公钥等 ASN.1 对象 | DER 描述编码形式，不专属于证书 |
| `.crt` / `.cer` | 常见证书文件扩展名 | 证书，可能为 PEM 或 DER | 扩展名不能可靠判断内部编码 |
| `.key` | 常见密钥文件扩展名 | 私钥或公钥 | 需看文件内容和 PEM 标签判断具体类型 |
| `.csr` | 证书签名请求 | PKCS#10 CSR，可能为 PEM 或 DER | 不是证书，也不包含申请方私钥 |
| `.pub` | 常见公钥文件扩展名 | 公钥 | 具体编码取决于生成工具 |

#### 4.2 PEM 与 DER 的区别

- **DER**：ASN.1 数据的二进制编码形式。
- **PEM**：通常把 DER 数据进行 Base64 编码，再加上文本边界标记。

例如：

```text
-----BEGIN CERTIFICATE-----
MIID...
-----END CERTIFICATE-----
```

PEM 文件中不同的边界标记代表不同对象：

| PEM 标记 | 内容 |
|---|---|
| `BEGIN CERTIFICATE` | X.509 证书 |
| `BEGIN PRIVATE KEY` | PKCS#8 未加密私钥 |
| `BEGIN ENCRYPTED PRIVATE KEY` | 加密的 PKCS#8 私钥 |
| `BEGIN RSA PRIVATE KEY` | 传统 PKCS#1 RSA 私钥 |
| `BEGIN PUBLIC KEY` | SubjectPublicKeyInfo 公钥 |
| `BEGIN CERTIFICATE REQUEST` | CSR |

所以，一个 `.pem` 文件可能包含证书、私钥，也可能连续包含多张证书。**不能仅凭 `.pem` 后缀判断内容。**

#### 4.3 JKS 与 PKCS12

| 对比项 | JKS | PKCS12 |
|---|---|---|
| 标准化 | Java 生态历史格式 | 标准化、跨平台容器 |
| Java 支持 | 支持 | 支持 |
| OpenSSL 互操作 | 通常需要先转为 PKCS12 | 原生支持 |
| 典型用途 | 旧 Java 项目兼容 | 新项目、跨平台交换 |

从 **JDK 9 开始，PKCS12 成为默认密钥库类型**；JKS 仍可显式使用。不要再把“Keytool 默认就是 JKS”当成普遍结论。具体工具也可以通过 `-storetype` 显式指定格式。

#### 4.4 文件名和内容不是一一对应

以下说法不准确：

- `.crt` 一定是 PEM；
- `.cer` 一定是 DER；
- `.key` 一定是 RSA 私钥；
- `.keystore` 一定是 JKS；
- `.pem` 一定只包含证书。

更可靠的方式是使用工具解析内容：

```bash
openssl x509 -in server.crt -noout -text
openssl x509 -inform DER -in server.cer -noout -text
openssl pkey -in server.key -noout -text_pub
keytool -list -v -keystore server.p12 -storetype PKCS12
```

---

<a id="ch5"></a>

### 5. TLS 与双向 TLS 原理

[读图准备](#tls-start) · [TLS 1.2](#tls12) · [TLS 1.3](#tls13) · [双向认证](#mtls-flow) · [证书验证](#tls-check) · [密钥派生](#tls-keys) · [数据加密](#tls-record) · [实测与抓包](#tls-observe) · [命令复现](#tls-lab)

<a id="tls-start"></a>

#### 5.1 从一次仓库连接开始

订单服务作为**客户端**，通过 TCP 连接本机模拟的**仓库服务端** `127.0.0.1:8443`，期望的服务名为 `localhost`。为了只观察 TLS，第 10 章服务端握手成功后主动写回一行 `Hello Mutual TLS Client`，不解析 HTTP 或订单。下文另用预备课的 19 字节订单说明业务请求如何加密。

先区分两个独立选择。**TLS 1.2 和 1.3 是协议版本，mTLS 是双向证书认证方式。** 单向认证的连接也会加密两个方向的数据。

| 组合 | 客户端检查什么 | 服务端检查什么 |
|---|---|---|
| TLS 1.2 单向 | 服务端证书、名称、临时参数签名、Finished | 客户端 Finished |
| TLS 1.3 单向 | 服务端证书、名称、CertificateVerify、Finished | 客户端 Finished |
| TLS 1.2 / 1.3 双向 | 与对应版本的单向认证相同 | 额外检查客户端证书链、用途和 CertificateVerify |

**先认清三类密钥。** 仓库的证书私钥用于证明身份，临时密钥对用于本次协商，派生出的对称密钥用于保护记录。签发证书的 CA 在握手前已经完成签发，根 CA 私钥不会出现在业务主机上。

以下时序图从 TCP 建连之后开始，时间从上向下。用证书认证、临时密钥协商 ECDHE 和 AES-GCM 做首次完整握手，先省略会话票据、兼容消息、重试和关闭通知。每个箭头表示一条协议消息，多个消息可能装在同一条 TLS 记录中，一条消息也可能跨多条记录。TCP 分段又是另一层边界。

> **读图时跟踪三个问题**　什么时候双方能算出相同的秘密？什么时候确认了对方身份？什么时候应用能放心处理订单？这三个时刻未必重合。

<a id="tls12"></a>

#### 5.2 TLS 1.2 单向认证：先验签，再交付客户端临时公钥

实测套件为 `ECDHE-RSA-AES256-GCM-SHA384`。ECDHE 表示临时密钥协商，RSA 表示服务端用 RSA 证书密钥进行签名认证，AES-256-GCM 保护记录，SHA-384 用于这套协议的伪随机函数（PRF）。本例没有用 RSA 加密预主密钥。

```mermaid
sequenceDiagram
    participant C as 订单服务（客户端）
    participant S as 仓库（服务端）
    C->>S: ① ClientHello
    S->>C: ② ServerHello
    S->>C: ③ Certificate
    S->>C: ④ ServerKeyExchange
    S->>C: ⑤ ServerHelloDone
    Note over C: 校验证书、名称和临时参数签名
    C->>S: ⑥ ClientKeyExchange
    Note over C,S: 双方分别计算共享秘密并派生记录密钥
    C->>S: ⑦ ChangeCipherSpec
    C->>S: ⑧ Finished（已加密）
    Note over S: 验证客户端 Finished
    S->>C: ⑨ ChangeCipherSpec
    S->>C: ⑩ Finished（已加密）
    Note over C: 验证服务端 Finished
    S->>C: ⑪ Application Data（加密问候语）
```

| 步骤 | 客户端做什么 | 服务端做什么 |
|---|---|---|
| ① ClientHello | 生成客户端随机数，列出版本、套件、支持的协商组和签名算法。本例用 SNI 提示需要 `localhost` | 根据能力和配置选取交集，选择对应的服务身份 |
| ② ServerHello | 检查返回的版本、套件和扩展是否合法，保存服务端随机数 | 返回选定的 TLS 1.2、套件及随机数。这里还没有发送 ECDHE 临时公钥 |
| ③ Certificate | 取到仓库叶子证书和可用中间证书，按 [5.5](#tls-check) 验证信任链、用途和名称 | 从身份库取出证书链发送，私钥留在本地 |
| ④ ServerKeyExchange | 用已验证的仓库证书公钥检查签名，核对协商组和临时公钥 | 生成临时密钥对，发送组与临时公钥。用证书私钥签署客户端随机数、服务端随机数及临时密钥参数 |
| ⑤ ServerHelloDone | 确认服务器这一轮消息结束，验证通过后继续 | 表示该轮参数发完，等待客户端消息 |
| ⑥ ClientKeyExchange | 生成临时密钥对，发送临时公钥。用自己的临时私钥与仓库临时公钥计算共享秘密 | 以自己的临时私钥和收到的客户端临时公钥独立算出同一秘密，双方按 [5.6](#tls-keys) 派生密钥 |
| ⑦～⑧ 客户端切换 | 发送 ChangeCipherSpec（CCS），将写方向切到新密钥。随后发送受保护的 Finished | 收到 CCS 后切换读方向，解密并核对 Finished。此时只确认对方掌握协商秘密，尚无客户端证书身份 |
| ⑨～⑩ 服务端切换 | 切换读方向，检查服务端 Finished。验证成功后握手完成 | 切换写方向，发送自己的 Finished，其计算涵盖先前的客户端 Finished |
| ⑪ 应用数据 | 用服务端方向的记录密钥验证标签并解密，读到问候语 | 把业务字节交给 TLS 记录层加密发送 |

**为什么需要两个 Finished？** 仓库对临时参数的签名只覆盖特定输入。Finished 还要确认双方掌握了相同的秘密，并且各自看到的握手历史一致。两端发送时的握手历史和角色标签不同，所以验证值也不同。CCS 是切换记录保护状态的独立协议消息，不属于握手摘要中的 Handshake 消息。

<a id="tls13"></a>

#### 5.3 TLS 1.3 单向认证：先建立握手加密，再验证身份

客户端通常在第一条消息里带上可用的临时公钥。服务端接受该组并返回自己的临时公钥后，双方就能保护接下来的握手。**此时客户端仍需验证证书、握手签名和 Finished**，才能把这次协商与仓库身份联系起来。

```mermaid
sequenceDiagram
    participant C as 订单服务（客户端）
    participant S as 仓库（服务端）
    C->>S: ① ClientHello + key_share
    S->>C: ② ServerHello + key_share
    Note over C,S: 派生两方向握手密钥
    S->>C: ③ EncryptedExtensions
    S->>C: ④ Certificate
    S->>C: ⑤ CertificateVerify
    S->>C: ⑥ Finished
    Note over C: 验证证书、握手签名与 Finished
    Note over C,S: 基于截至服务端 Finished 的记录派生应用流量秘密
    C->>S: ⑦ Finished（客户端握手密钥）
    Note over S: 验证客户端 Finished
    S->>C: ⑧ Application Data（服务端应用密钥）
```

| 步骤 | 客户端做什么 | 服务端做什么 |
|---|---|---|
| ① ClientHello | 用 `supported_versions` 声明版本，`supported_groups` 列出可用组，`key_share` 携带已准备好的临时公钥，同时声明签名算法、套件等 | 选择版本、套件和可用密钥份额。本机测试选中 X25519 |
| ② ServerHello | 检查选定版本和组，结合本地临时私钥算出共享秘密 | 返回选定的版本、套件与本方临时公钥。双方结合 Hello 消息摘要派生握手读写密钥 |
| ③ EncryptedExtensions | 用服务端握手密钥解开这条记录，检查协商结果 | 发送无需在 ServerHello 中明示的扩展结果，例如双方使用 ALPN 时选定的应用协议 |
| ④ Certificate | 按照本地信任策略检查仓库证书链和 `localhost`，取得叶子公钥 | 在握手加密保护下发送证书链 |
| ⑤ CertificateVerify | 用叶子公钥验证签名，确认仓库掌握证书私钥，且签名绑定本次握手 | 用仓库证书私钥签署规定的上下文和截至 Certificate 的握手摘要 |
| ⑥ 服务端 Finished | 重新计算验证值并比较。通过后可派生用于接收服务端应用数据的密钥 | 用服务端握手流量秘密派生的 finished_key 和此前握手摘要生成验证值 |
| ⑦ 客户端 Finished | 用客户端的 finished_key 生成验证值，仍以客户端握手密钥发送这条消息，随后改用应用写密钥 | 验证客户端 Finished，确认本次握手，后续按应用密钥接收 |
| ⑧ 应用数据 | 认证并解密，交给 `BufferedReader` | 本例在 `startHandshake()` 成功返回之后才写问候语 |

**为什么通常少等一轮？** 对于图中的首次握手，TLS 1.2 客户端通常要等约 2 个网络往返（RTT）才可发送应用数据。TLS 1.3 客户端首轮已提交临时公钥，收到并验证服务端这一轮后即可发 Finished 和后续应用数据，通常约 1 RTT。这里没有计入 TCP 建连、证书状态查询和业务处理时间。

**协议允许与本例行为的区别**　TLS 1.3 服务端发出自己的 Finished 后，可以先发送应用数据，但此时可能还没验证客户端身份。仓库要求 mTLS 时，应等客户端认证和授权完成后再返回受保护的订单信息。

<a id="mtls-flow"></a>

#### 5.4 双向 TLS：仓库也要确认是谁连接了它

把仓库端设为 `setNeedClientAuth(true)`。仓库除了出示自己的身份，还会发 `CertificateRequest`。订单服务根据签名算法、可接受的 CA 等条件选择自己的证书和对应私钥。**请求证书、发送证书、证明持有私钥**是三件不同的事。

##### TLS 1.2 双向认证

```mermaid
sequenceDiagram
    participant C as 订单服务
    participant S as 仓库
    C->>S: ClientHello
    S->>C: ServerHello
    S->>C: Certificate（仓库证书链）
    S->>C: ServerKeyExchange（签名的临时参数）
    S->>C: ① CertificateRequest
    S->>C: ServerHelloDone
    Note over C: 验证仓库身份并选择客户端证书
    C->>S: ② Certificate（订单服务证书链）
    C->>S: ClientKeyExchange（客户端临时公钥）
    C->>S: ③ CertificateVerify（客户端签名）
    Note over S: 检查订单服务证书链和握手签名
    C->>S: ChangeCipherSpec
    C->>S: Finished（加密）
    S->>C: ChangeCipherSpec
    S->>C: Finished（加密）
    S->>C: Application Data
```

1. **请求**　仓库在 ServerKeyExchange 之后、ServerHelloDone 之前发出请求。客户端检查仓库身份，并从 `client-identity.p12` 选择合适的签名条目。
2. **提交**　客户端先发证书链，再发临时公钥。仓库用 `server-trust.p12` 构建验证路径。证书中的长期公钥和 ClientKeyExchange 里的临时公钥承担不同角色。
3. **证明**　订单服务用客户端证书私钥对之前的握手消息签名，覆盖到 ClientKeyExchange。仓库用客户端叶子公钥验签，再检查客户端 Finished。服务端自己的身份签名已在 ServerKeyExchange 中完成。

##### TLS 1.3 双向认证

```mermaid
sequenceDiagram
    participant C as 订单服务
    participant S as 仓库
    C->>S: ClientHello + key_share
    S->>C: ServerHello + key_share
    Note over C,S: 下列握手消息均已加密
    S->>C: EncryptedExtensions
    S->>C: ① CertificateRequest
    S->>C: Certificate（仓库证书链）
    S->>C: CertificateVerify（仓库签名）
    S->>C: Finished（仓库）
    Note over C: 验证仓库身份和 Finished
    C->>S: ② Certificate（订单服务证书链）
    C->>S: ③ CertificateVerify（订单服务签名）
    C->>S: ④ Finished（订单服务）
    Note over S: 检查证书、握手签名和 Finished
    S->>C: Application Data
```

1. **请求提前**　仓库在 EncryptedExtensions 之后、自己的 Certificate 之前发请求。请求本身也由握手密钥保护。
2. **先验证仓库，再提交身份**　订单服务先检查服务端证书、CertificateVerify 和 Finished，随后发送客户端证书链。
3. **双方都有 CertificateVerify**　客户端签名使用客户端角色的上下文，覆盖到客户端 Certificate 的握手历史。服务端检查该签名，不能把此前自己的签名当作客户端证明。
4. **最后确认**　客户端 Finished 覆盖此前的客户端认证消息。仓库验证完成后获得对端证书主体。实际下单还需将证书身份映射到获准操作的账户或服务。

**如果订单服务没有合适的证书呢？** 在上述证书请求场景中，客户端发送空证书列表，省略客户端 CertificateVerify。要求认证的仓库会拒绝该连接。若只是请求可选证书，服务端可以允许没有证书的客户端继续，但仍要检查客户端实际提交的证书。单向认证场景中服务端根本没有发 CertificateRequest，客户端自然也不会提交证书。

<a id="tls-check"></a>

#### 5.5 收到 Certificate 后，究竟验证了什么？

用第 8、9 章的根直接签发叶子证书。两端各有自己的身份库、信任库。以下是逻辑检查项，具体实现可能合并步骤或在首次出错时提前终止。

| 检查项 | 订单服务检查仓库 | 仓库检查订单服务 |
|---|---|---|
| 本地信任从哪里来 | `client-trust.p12` 的 root-ca | `server-trust.p12` 的 root-ca |
| 对端出示的叶子 | `server`，主体含 `CN=localhost` | `client`，主体含 `CN=example-client` |
| 用途 | serverAuth，签名所需的 digitalSignature | clientAuth，签名所需的 digitalSignature |
| 期望身份 | DNS SAN 匹配 `localhost`，按 IP 访问则核对 IP SAN | 按应用约定识别客户端，例如受控的 URI SAN 或注册身份 |
| 私钥持有证明 | TLS 1.2 验仓库临时参数签名，TLS 1.3 验仓库 CertificateVerify | 两个版本都验证客户端 CertificateVerify |

**第一关，构建证书路径。** 从叶子开始寻找签发者，结合对端提供的中间证书和本地信任材料，尝试构建到本地信任锚的路径。签发者名称只帮助寻找候选证书。验证方要用签发者公钥逐级验证签名。即使对端把根证书一起发来，也不能凭此获得本地信任。

**第二关，检查证书是否适用于当前连接。** 检查路径中待验证证书的有效期、算法策略、CA 基本约束、路径长度、密钥用途及扩展限制。按已配置的策略处理吊销状态。本实验未搭建 OCSP 或 CRL 服务，握手成功不能证明已完成在线吊销检查。

**第三关，匹配预期身份。** `127.0.0.1` 决定 TCP 连到哪里，SNI 帮仓库选择服务证书，`-verify_hostname localhost` 或 JSSE 的 HTTPS 端点校验决定是否接受该身份。第 10 章把预期名称改成 `wrong.invalid` 后，TCP 仍然连接本机，证书链仍可受信，但 SAN 不匹配。服务端验证客户端时通常不按连接来源 IP 做 HTTPS 名称匹配。

**第四关，验证本次握手。** CA 签名将公钥与身份绑定。对端的握手签名把这次连接与证书私钥联系起来。Finished 再验证双方的握手历史与派生秘密。三者缺一，图中的证书认证流程就没有完整通过。

> **应用边界**　第 10 章只打印客户端主体。若仓库内有两个都持有效客户端证书的服务，一个有下单权限，另一个只能查询库存，应用还要分别执行授权。证书链受信不能代替接口权限检查。

<a id="tls-keys"></a>

#### 5.6 双方怎样得到一致的密钥？

##### 第一步：交换临时公钥

订单服务和仓库各自生成临时密钥对。实测协商组是 X25519。临时私钥保留在本端，临时公钥在 TLS 1.2 的两条 KeyExchange 消息或 TLS 1.3 的两个 Hello 中交换。

```text
订单服务：本地临时私钥 + 仓库临时公钥     → 共享秘密 Z
仓库端：  本地临时私钥 + 订单服务临时公钥 → 相同的 Z
```

共享秘密不在网络上传输。双方用同一套协议规定的派生过程，将它和本次握手上下文结合。握手历史摘要（transcript hash）按顺序覆盖规定的握手消息及其握手头，不把 TCP 头、TLS 记录头或 CCS 算进去。计算某条 Finished 时，只包含此前的规定消息。

##### 第二步：从共享秘密派生不同用途的密钥

| 环节 | TLS 1.2，本例 ECDHE + AES-GCM | TLS 1.3，本例首次完整握手 |
|---|---|---|
| 输入 | ECDHE 结果作为预主秘密 | 没有预共享密钥时从规定的初始状态开始，再混入 ECDHE 结果 |
| 中间结果 | PRF 生成主秘密。传统方式结合两端随机数，协商扩展主秘密（EMS）时改用会话握手摘要 | 用 HKDF 分阶段产生握手秘密和主秘密 |
| 记录密钥 | 主秘密和两端随机数展开为密钥块，分出客户端、服务端的写密钥和固定 IV 部分 | 两个 Hello 之后派生握手流量秘密。服务端 Finished 纳入摘要后派生初始应用流量秘密，再各自导出写密钥和 IV |
| Finished | PRF 结合主秘密、发送方标签及此前握手摘要生成验证值 | 从对应方向的握手流量秘密派生 finished_key，对此前握手摘要计算 HMAC |
| 何时切换 | 各方向通过 CCS 启用协商状态，随后保护 Finished | 握手消息和应用数据分别使用不同阶段的密钥，按发送与接收进度切换 |

##### 第三步：把密钥按方向配对

```text
订单服务的应用写密钥  ── 保护请求 ──→  仓库的应用读密钥
订单服务的应用读密钥  ←─ 保护响应 ──  仓库的应用写密钥
```

每一行的两端使用相同的密钥材料，两行之间使用不同的密钥。TLS 1.3 中即使初始应用秘密已经可以派生，客户端证书、CertificateVerify 和 Finished 仍用客户端握手密钥保护。

**前向保密**　在这两组使用临时 ECDHE 的实验里，若临时秘密已妥善清除，日后单独泄露证书长期私钥，通常也不能据此恢复此前的会话。这不涵盖端点已泄露的会话秘密或保存的明文。

<a id="tls-record"></a>

#### 5.7 19 字节订单怎样变成一条加密记录？

假定把第 10 章程序扩展为客户端发送 `order=42&amount=100`，仓库读取并处理。下面是**记录长度推演**，原程序实际发送的仍是服务端问候语。为便于计算，假设订单独占一条记录、无换行、无额外填充，两个版本都使用 16 字节 GCM 标签。

1. **客户端编码**　应用按 UTF-8 得到 19 字节。TLS 决定记录边界，一次 Java `write()` 与一条 TLS 记录没有固定对应关系。
2. **客户端构造参数**　取客户端应用写密钥，按本方向的记录状态生成本条记录的 nonce。双方还按协议构造参与验证的关联数据（AAD）。
3. **客户端加密**　AES-GCM 输出密文和认证标签，TLS 组成记录后交给 TCP。线上可观察到长度等元数据，订单金额处于加密保护中。
4. **仓库接收**　TCP 提供有序字节流，TLS 根据记录头取齐数据，用客户端方向的读密钥、正确的 nonce 和 AAD 验证并解密。认证失败时终止连接，不向业务交付这条记录的明文。
5. **仓库回复**　应用检查消息格式、权限和订单号。响应使用服务端方向自己的写密钥和记录序号。即使请求和响应的字节相同，也使用不同的方向状态。

| 长度组成 | TLS 1.2 AES-GCM | TLS 1.3 AES-GCM |
|---|---|---|
| nonce 的来源 | 4 字节固定部分与记录中携带的 8 字节显式部分拼接 | 本方向的静态 IV 与补齐长度的记录序号异或，无需另传显式 nonce |
| AAD | 记录序号、类型、版本和明文长度等 | 外层加密记录头 |
| 受加密保护的输入 | 19 字节订单 | 19 字节订单 + 1 字节内部内容类型 |
| TLS 记录头中的长度值 | 8 + 19 + 16 = **43** | 19 + 1 + 16 = **36** |
| 包含 5 字节记录头的总长度 | **48 字节** | **41 字节** |

上述长度不含 TCP、IP 或以太网首部。TLS 1.3 的外层类型常显示为 Application Data，真正的内部类型要解密后才能区分。因此抓到一条标为 Application Data 的记录，不能直接判断业务订单已经发出。TLS 1.3 中它还可能携带加密的握手消息或告警。

<a id="tls-observe"></a>

#### 5.8 对照本机实测，学会读日志和抓包

##### 四组连接里哪些内容相同？

本机使用 JDK 17.0.2 的 JSSE 服务端和 OpenSSL 3.5.9 客户端，按[第 10.8 节](#tls-lab)分别建立新连接。下表记录本机结果，协商参数随实现和策略而变。

| 连接 | 客户端看到的套件 | 服务端请求客户端证书 | 客户端发出 CertificateVerify | 收到问候语 |
|---|---|---|---|---|
| 1.2 单向 | `ECDHE-RSA-AES256-GCM-SHA384` | 否 | 否 | 是 |
| 1.2 双向 | `ECDHE-RSA-AES256-GCM-SHA384` | 是 | 是 | 是 |
| 1.3 单向 | `TLS_AES_256_GCM_SHA384` | 否 | 否 | 是 |
| 1.3 双向 | `TLS_AES_256_GCM_SHA384` | 是 | 是 | 是 |

四组都观察到 `Peer Temp Key: X25519` 和 `Signature type: rsa_pss_rsae_sha256`。前者描述临时密钥协商，后者描述服务端握手签名。TLS 1.3 套件名中的 SHA384 用于握手摘要及 HKDF，因此与握手签名中的 SHA256 可以同时出现。CA 签发证书时的算法还需单独查看证书。

##### 看见这些差异，先判断所处的阶段

| 日志现象 | 如何解释 |
|---|---|
| TLS 1.3 也出现 ChangeCipherSpec | 本机看到了兼容消息，它不负责切换 TLS 1.3 密钥。用 ServerHello 的 supported_versions 或协商结果判断版本 |
| 1.2 的 NewSessionTicket 出现在服务端 Finished 之前，1.3 的在握手之后 | 这是本次观察到的票据签发顺序。票据用于后续恢复连接，出现票据不代表当前连接已恢复 |
| 1.3 出现第二条 ClientHello | 服务端可能发了 HelloRetryRequest，请客户端补发可用组的 key_share 等信息，通常增加一次往返 |
| 再次连接看不到完整证书交换 | 先确认是否恢复会话。TLS 1.3 用恢复 PSK 时可以省略证书认证消息。可选的 0-RTT 早期数据有重放风险，下单、扣款等有副作用的请求应避免使用 |
| 客户端显示 Verification: OK，但没有问候语 | 这只表明客户端验证服务端通过。检查服务端拒绝客户端的告警、超时和应用日志 |

##### Wireshark 和端点日志各能看到什么？

本机实验选择回环抓包接口，先用 `tcp.port == 8443` 过滤。若工具未自动识别 TLS，可将该端口按 TLS 解码。选中一条连接后用 `tcp.stream eq N` 缩小范围，将 N 换成实际流编号。

| 要查的消息 | Wireshark 显示过滤器 | 注意事项 |
|---|---|---|
| 两个 Hello | `tls.handshake.type == 1 || tls.handshake.type == 2` | 对照版本、套件和 key_share |
| Certificate | `tls.handshake.type == 11` | 首次完整 TLS 1.2 握手通常可见，1.3 在 ServerHello 后已加密 |
| CertificateRequest | `tls.handshake.type == 13` | TLS 1.3 在普通未解密抓包中不可见，需看端点日志 |
| CertificateVerify | `tls.handshake.type == 15` | 1.2 本例只出现在客户端认证阶段，1.3 双向时两端都有 |
| Finished | `tls.handshake.type == 20` | 两个版本的 Finished 都受记录保护，普通抓包未必能解析 |

OpenSSL `-msg` 和 JSSE 握手日志是在端点内部观察协议，因此能显示已加密的握手内容。调试时优先对照两端日志，避免把包含证书身份、票据等信息的原始日志公开。

---

## 第二篇　命令手册

<a id="ch6"></a>

### 6. Keytool 使用手册

#### 6.1 Keytool 常用命令总览

| 命令 | 功能 |
|---|---|
| `-genkeypair` | 生成公私钥对，并创建自签名证书条目 |
| `-certreq` | 根据密钥条目生成 CSR |
| `-gencert` | 使用已有 CA 私钥对 CSR 签名生成证书 |
| `-exportcert` | 导出证书，不导出私钥 |
| `-importcert` | 导入证书或证书链 |
| `-importkeystore` | 在不同密钥库之间导入条目/转换格式 |
| `-list` | 查看密钥库条目 |
| `-delete` | 删除条目 |
| `-storepasswd` | 修改密钥库密码 |
| `-keypasswd` | 修改 JKS 私钥条目密码，JDK 17 的 Keytool 不支持对 PKCS12 执行此操作 |
| `-changealias` | 修改条目别名 |
| `-printcert` | 查看独立证书内容 |
| `-printcertreq` | 查看 CSR 内容 |

#### 6.2 生成密钥对和自签名证书

```bash
keytool -genkeypair \
  -alias server \
  -keyalg RSA \
  -keysize 2048 \
  -sigalg SHA256withRSA \
  -keystore server.p12 \
  -storetype PKCS12 \
  -validity 397 \
  -dname "CN=localhost, OU=Dev, O=Example, C=SG" \
  -ext BC=ca:false \
  -ext KU:critical=digitalSignature,keyEncipherment \
  -ext EKU=serverAuth \
  -ext SAN=dns:localhost,ip:127.0.0.1
```

参数说明：

| 参数 | 含义 |
|---|---|
| `-genkeypair` | 生成公私钥对，同时创建初始自签名证书 |
| `-alias` | 条目别名 |
| `-keyalg` | 密钥算法，例如 RSA、EC |
| `-keysize` | 密钥长度；对 EC 算法通常应考虑使用曲线组参数 |
| `-sigalg` | 证书签名算法 |
| `-keystore` | 密钥库文件 |
| `-storetype` | 密钥库格式，例如 PKCS12、JKS |
| `-validity` | 证书有效期，单位为天 |
| `-dname` | Subject DN |
| `-ext` | X.509 扩展，例如 SAN、KU、EKU、Basic Constraints |

说明：

- 此处生成的是自签名证书，适合本地实验；除非客户端显式信任它，否则不自动可信。
- `CN=localhost` 不能替代 SAN，因此示例显式设置了 DNS 和 IP SAN。
- 示例有效期是实验参数，不代表生产证书期限建议。

#### 6.3 查看密钥库内容

```bash
keytool -list -v -keystore server.p12 -storetype PKCS12
```

常见条目类型：

| 条目类型 | 含义 | 是否包含私钥 |
|---|---|---|
| `PrivateKeyEntry` | 私钥条目，通常带有对应证书链 | 是 |
| `trustedCertEntry` | 受信任证书条目 | 否 |

生产排查时尤其要确认：服务端身份别名是不是 `PrivateKeyEntry`，而不是只有一个 `trustedCertEntry`。

#### 6.4 导出公钥证书

```bash
keytool -exportcert \
  -alias server \
  -keystore server.p12 \
  -storetype PKCS12 \
  -rfc \
  -file server.crt
```

- `-exportcert` 只导出证书，不导出私钥。
- `-rfc` 表示输出 PEM 文本形式；不指定时通常输出 DER 二进制形式。

#### 6.5 生成 CSR

```bash
keytool -certreq \
  -alias server \
  -keystore server.p12 \
  -storetype PKCS12 \
  -file server.csr \
  -ext SAN=dns:localhost,ip:127.0.0.1 \
  -ext KU:critical=digitalSignature,keyEncipherment \
  -ext EKU=serverAuth
```

CSR 使用密钥库中 `server` 条目对应的私钥生成签名，但 CSR 文件中不会包含该私钥。

注意：CSR 请求的扩展不等于最终证书一定会包含这些扩展，签发方可以按照自己的策略重新指定。

#### 6.6 导入 CA 证书或可信证书

```bash
keytool -importcert \
  -alias root-ca \
  -file root-ca.crt \
  -keystore truststore.p12 \
  -storetype PKCS12
```

含义：将 CA 证书作为受信任证书条目导入信任库。导入前应通过可信渠道确认 CA 证书指纹，不能对未知证书盲目输入信任。

#### 6.7 将 CA 签发的证书装回原私钥条目

先确认当前身份库可以构建签发链，详见下方说明。当密钥库中已经存在某个别名的 `PrivateKeyEntry`，并且该别名曾用于生成 CSR 时，应把 CA 返回的证书导入到**同一个别名**：

```bash
keytool -importcert \
  -alias server \
  -file server.crt \
  -keystore server.p12 \
  -storetype PKCS12
```

如果密钥库中已有可用的 CA/中间证书，Keytool 可以据此构建证书链，并将签发证书关联回原私钥条目。

不要把上述操作误认为“导入一张 `.crt` 就能恢复私钥”。私钥必须仍存在于原来的密钥库或其他安全存储中。

第 6.6 节写入的是独立的 `truststore.p12`。本节操作的是 `server.p12`，Keytool 不会自动去前一个文件寻找签发者。直接签发时，先在 `server.p12` 的独立别名下导入已核实的根证书，再按本节命令安装回执。完整顺序见[第 9 章](#ch9)。

#### 6.8 删除条目

```bash
keytool -delete \
  -alias old-server \
  -keystore server.p12 \
  -storetype PKCS12
```

#### 6.9 修改密钥库密码和条目密码

修改密钥库密码：

```bash
keytool -storepasswd -keystore server.p12 -storetype PKCS12
```

**JDK 17 的 Keytool 对 PKCS12 不支持 `-keypasswd`。** 对本实验的 `.p12` 使用上面的 `-storepasswd` 修改库口令，先在副本上操作，再用第 10 章实际加载私钥验证。下列独立修改条目密码的示例仅用于已有的 JKS 库。

```bash
keytool -keypasswd -alias server -keystore server.jks -storetype JKS
```

修改后，应用也要更新对应密码。只执行 `-list` 能看到证书，并不能证明应用能够解开私钥条目。

#### 6.10 JKS 转 PKCS12

```bash
keytool -importkeystore \
  -srckeystore old.jks \
  -srcstoretype JKS \
  -destkeystore new.p12 \
  -deststoretype PKCS12
```

可指定别名：

```bash
keytool -importkeystore \
  -srckeystore old.jks \
  -srcstoretype JKS \
  -srcalias server \
  -destkeystore new.p12 \
  -deststoretype PKCS12 \
  -destalias server
```

注意：转换时需要正确提供源密钥库密码、源私钥条目密码和目标密钥库密码。转换后应重新执行 `keytool -list -v`，确认别名、条目类型和证书链完整。

#### 6.11 Keytool 的 `-ext` 常见扩展

| 写法示例 | 含义 |
|---|---|
| `-ext BC:critical=ca:true,pathlen:0` | CA 证书，路径长度为 0 |
| `-ext BC=ca:false` | 终端证书 |
| `-ext KU:critical=keyCertSign,cRLSign` | CA 签名用途 |
| `-ext KU:critical=digitalSignature,keyEncipherment` | 常见 RSA TLS 服务器证书用途 |
| `-ext EKU=serverAuth` | TLS 服务端用途 |
| `-ext EKU=clientAuth` | TLS 客户端用途 |
| `-ext SAN=dns:api.example.com,ip:192.0.2.10` | DNS 与 IP SAN |

Keytool `-gencert` 有一个容易忽略的行为：**CSR 中请求的扩展默认不会全部自动沿用到签发证书中**。为了避免证书缺少 SAN、KU、EKU 等扩展，应在签发命令中显式加入所需 `-ext` 参数，或明确配置扩展继承策略。

---

<a id="ch7"></a>

### 7. OpenSSL 使用手册

#### 7.1 OpenSSL 常用子命令

| 子命令 | 用途 |
|---|---|
| `genpkey` | 生成私钥 |
| `pkey` | 读取、检查、转换密钥 |
| `req` | 生成、查看 CSR；也可创建自签名证书 |
| `x509` | 查看、转换、签发或处理 X.509 证书 |
| `verify` | 验证证书链和证书用途等 |
| `pkcs12` | 创建或解析 PKCS12 容器 |
| `s_client` | 作为 TLS 客户端连接服务端，检查握手 |
| `s_server` | 启动测试 TLS 服务端 |
| `rand` | 生成随机数据 |
| `dgst` | 计算摘要或执行相关签名操作 |

#### 7.2 生成 RSA 私钥

推荐使用较通用的 `genpkey`：

```bash
openssl genpkey \
  -algorithm RSA \
  -pkeyopt rsa_keygen_bits:3072 \
  -aes-256-cbc -out ca.key
```

生成普通服务器私钥时，也可以使用 RSA 2048（需结合部署环境和安全策略）；更重要的是使用受支持的算法、合适的密钥参数和安全存储方式。对于 EC 密钥，可使用支持的曲线组，例如：

```bash
openssl genpkey \
  -algorithm EC \
  -pkeyopt ec_paramgen_curve:P-256 \
  -out server-ec.key
```

检查私钥：

```bash
openssl pkey -in ca.key -check -noout
```

私钥如果设置了密码，OpenSSL 在读取时会提示输入密码。不要为了方便而默认生成无密码私钥。

#### 7.3 生成 CSR

本节假定已有 `server.key`。Git Bash 若将 `/CN=...` 误当作文件路径，可在当前 Bash 会话执行 `export MSYS2_ARG_CONV_EXCL="/CN="`。

```bash
openssl req -new \
  -key server.key \
  -out server.csr \
  -subj "/CN=api.example.com/O=Example/C=SG" \
  -addext "subjectAltName=DNS:api.example.com,DNS:www.example.com"
```

查看 CSR：

```bash
openssl req -in server.csr -noout -text -verify
```

其中 `-verify` 用于验证 CSR 自身签名；这不等于 CA 已经验证申请主体的身份。

<a id="rootpem"></a>

#### 7.4 创建自签名根 CA 证书

如果已在 7.2 创建 `ca.key`，跳过下面第一条命令，直接使用原私钥。重新生成会覆盖原文件。

实验环境可使用如下命令直接生成自签名根证书：

```bash
openssl genpkey \
  -algorithm RSA \
  -pkeyopt rsa_keygen_bits:3072 \
  -aes-256-cbc -out ca.key

openssl req -x509 -new \
  -key ca.key \
  -sha256 \
  -days 3650 \
  -out ca.crt \
  -subj "/CN=Example Root CA/O=Example/C=SG" \
  -addext "basicConstraints=critical,CA:TRUE,pathlen:0" \
  -addext "keyUsage=critical,keyCertSign,cRLSign" \
  -addext "subjectKeyIdentifier=hash"
```

生成文件：

- `ca.key`：根 CA 私钥，必须严格保密。
- `ca.crt`：根 CA 公钥证书，可分发给需要信任该 CA 的系统。

这只是便于实验的简化 CA。生产环境通常不应让在线业务服务直接持有根 CA 私钥，而应使用离线根 CA 和中间 CA 的分层结构。

<a id="serverpem"></a>

#### 7.5 CA 签发服务器证书

##### 步骤一：生成服务器私钥

```bash
openssl genpkey \
  -algorithm RSA \
  -pkeyopt rsa_keygen_bits:2048 \
  -out server.key
```

##### 步骤二：生成 CSR

```bash
openssl req -new \
  -key server.key \
  -out server.csr \
  -subj "/CN=localhost/O=Example/C=SG" \
  -addext "subjectAltName=DNS:localhost,IP:127.0.0.1"
```

##### 步骤三：准备服务器证书扩展

创建 `server-ext.cnf`：

```ini
[server_cert]
basicConstraints = critical,CA:FALSE
keyUsage = critical,digitalSignature,keyEncipherment
extendedKeyUsage = serverAuth
subjectAltName = @alt_names
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid,issuer

[alt_names]
DNS.1 = localhost
IP.1 = 127.0.0.1
```

##### 步骤四：由 CA 签发

```bash
openssl x509 -req \
  -in server.csr \
  -CA ca.crt \
  -CAkey ca.key \
  -CAcreateserial \
  -out server.crt \
  -days 397 \
  -sha256 \
  -extfile server-ext.cnf \
  -extensions server_cert
```

最终得到：

- `server.key`：服务器私钥；
- `server.csr`：服务器证书签名请求；
- `server.crt`：CA 签发的服务器证书。

**容易遗漏的关键点：** `openssl x509 -req` 不会因为 CSR 中请求了 SAN 就自动保证签发证书带有这些扩展。应在签发时通过 `-extfile` / `-extensions` 明确指定证书扩展。

<a id="clientpem"></a>

#### 7.6 CA 签发客户端证书

客户端也需要单独的私钥和 CSR：

```bash
openssl genpkey \
  -algorithm RSA \
  -pkeyopt rsa_keygen_bits:2048 \
  -out client.key

openssl req -new \
  -key client.key \
  -out client.csr \
  -subj "/CN=example-client/O=Example/C=SG"
```

创建 `client-ext.cnf`：

```ini
[client_cert]
basicConstraints = critical,CA:FALSE
keyUsage = critical,digitalSignature
extendedKeyUsage = clientAuth
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid,issuer
```

签发客户端证书：

```bash
openssl x509 -req \
  -in client.csr \
  -CA ca.crt \
  -CAkey ca.key \
  -CAcreateserial \
  -out client.crt \
  -days 397 \
  -sha256 \
  -extfile client-ext.cnf \
  -extensions client_cert
```

#### 7.7 查看证书、密钥和 CSR

查看证书：

```bash
openssl x509 -in server.crt -noout -text
```

只查看常用字段：

```bash
openssl x509 -in server.crt -noout \
  -subject -issuer -serial -dates -ext subjectAltName
```

查看公钥：

```bash
openssl x509 -in server.crt -pubkey -noout
```

从私钥文件查看公钥参数。普通 `-text` 会把私钥参数打印到终端，排障时避免把它写入日志。

```bash
openssl pkey -in server.key -noout -text_pub
```

查看 CSR：

```bash
openssl req -in server.csr -noout -text -verify
```

#### 7.8 验证证书链和用途

仅验证 CA 链：

```bash
openssl verify -CAfile ca.crt server.crt
```

验证服务器证书用途与主机名：

```bash
openssl verify \
  -CAfile ca.crt \
  -purpose sslserver \
  -verify_hostname localhost \
  server.crt
```

验证客户端证书用途：

```bash
openssl verify \
  -CAfile ca.crt \
  -purpose sslclient \
  client.crt
```

注意：只验证签发链，不一定验证应用实际使用的域名。排查主机名问题时要显式验证 SAN/hostname。

##### 有中间 CA 时如何验证？

假设另一个环境的链为 `leaf.pem → issuing-ca.pem → root.pem`，其中只有根预先受信。让 OpenSSL 用中间证书补链，并打印构建出的路径。

```bash
openssl verify -show_chain -CAfile root.pem -untrusted issuing-ca.pem \
  -purpose sslserver -verify_hostname api.example.com leaf.pem
```

`-CAfile` 提供信任材料，`-untrusted` 提供构链候选证书。服务端应按叶子、中间 CA 的顺序发送证书，根通常由对端预置。第 8、9 章的根直接签发叶子，无需中间文件。

#### 7.9 PEM 与 DER 转换

PEM 转 DER：

```bash
openssl x509 -in server.crt -outform DER -out server.der
```

DER 转 PEM：

```bash
openssl x509 -inform DER -in server.der -out server.pem
```

以上示例针对 X.509 证书。私钥、CSR 等对象应使用对应的 OpenSSL 子命令处理，不能把证书转换命令直接套用于所有文件。

<a id="fingerprint"></a>

##### 实验：为什么同一张证书会算出不同的摘要？

完成第 8 或第 9 章后，在对应的实验目录里执行。两条路线的 `server.crt` 都采用 PEM 编码。这里的 `-outform DER` 只输出第一张证书的二进制编码。

```bash
openssl x509 -in server.crt -noout -fingerprint -sha256
openssl x509 -in server.crt -outform DER -out leaf-check.der
openssl dgst -sha256 leaf-check.der
openssl dgst -sha256 server.crt
keytool -printcert -file server.crt
```

先忽略大小写和冒号，比较第一条输出、DER 文件摘要和 Keytool 的 SHA-256 指纹。三者应相同。直接计算 PEM 文件摘要时，输入还包含头尾标记、Base64 字符和换行，因此得到不同值。

指纹覆盖整张证书，CA 签名覆盖证书内的 TBSCertificate，第 13 章匹配私钥时比较的则是公钥编码。即使续期时沿用原密钥，只要证书序列号或有效期改变，证书指纹也会随之改变。

#### 7.10 PKCS12 创建与解析

将私钥、服务器证书和 CA 证书链打包为 PKCS12：

```bash
openssl pkcs12 -export \
  -inkey server.key \
  -in server.crt \
  -certfile ca.crt \
  -name server \
  -out server.p12
```

查看 PKCS12 内容：

```bash
openssl pkcs12 -in server.p12 -info -noout
```

提取证书（不提取私钥）：

```bash
openssl pkcs12 -in server.p12 -clcerts -nokeys -out server-cert.pem
```

提取 CA 证书：

```bash
openssl pkcs12 -in server.p12 -cacerts -nokeys -out ca-chain.pem
```

提取私钥并加密保存：

```bash
openssl pkcs12 -in server.p12 -nocerts -out server-key.pem
```

如确实需要输出不加密的私钥（高风险，仅限受控临时环境）：

```bash
openssl pkcs12 -in server.p12 -nocerts -noenc -out server-key-plain.pem
```

说明：OpenSSL 3.0 起 `-nodes` 已弃用，建议使用 `-noenc`。无加密私钥文件必须有严格的文件权限和清理措施。

<a id="sclient"></a>

#### 7.11 使用 s_client 测试 TLS 服务

| 参数 | 作用 | 如何判断 |
|---|---|---|
| `-connect 127.0.0.1:8443` | 建立到指定地址的 TCP 连接 | 拒绝连接时先查监听地址和端口 |
| `-servername localhost` | 用 SNI 提示服务端选择虚拟主机 | 还要单独设置期待的身份 |
| `-verify_hostname localhost` | 按 DNS 名称校验证书 | 预期身份是 IP 时改用 `-verify_ip 127.0.0.1` |
| `-verify_return_error` | 验证失败时中止 | 默认调试模式可能报告错误后继续握手 |
| `-showcerts` | 显示对端发送的证书列表 | 本地实际构建的路径可能不同 |

以下使用第 8 章的 PEM 文件。连接第 10 章服务时，第一条会因缺少客户端证书被拒绝，第二条应读到问候语。

检查服务器证书链和主机名：

```bash
openssl s_client \
  -connect 127.0.0.1:8443 \
  -servername localhost \
  -CAfile ca.crt \
  -verify_return_error \
  -verify_hostname localhost
```

测试 mTLS 时提供客户端证书和私钥：

```bash
openssl s_client \
  -connect 127.0.0.1:8443 \
  -servername localhost \
  -CAfile ca.crt \
  -cert client.crt \
  -key client.key \
  -verify_return_error \
  -verify_hostname localhost
```

常见用途：

- 查看服务端返回的证书链；
- 验证 CA 是否受信；
- 检查 SAN / 主机名是否匹配；
- 判断服务端是否要求客户端证书；
- 排查 TLS 版本、密码套件和证书链问题。

---

## 第三篇　制证与 Java 联调

<a id="ch8"></a>

### 8. 实战一：使用 OpenSSL 创建私有 CA 并签发证书

本节把前面的命令串成完整实验。实验目标：创建一套私有 CA，分别签发服务端和客户端证书，用于本地 mTLS 测试。

#### 8.1 文件规划

```text
cert-lab/
├── ca.key                 # 根 CA 私钥（严格保密）
├── ca.crt                 # 根 CA 证书
├── ca.srl                 # 简化签发流程生成的序列号文件
├── server.key             # 服务端私钥
├── server.csr             # 服务端 CSR
├── server.crt             # 服务端证书
├── server-ext.cnf         # 服务端证书扩展配置
├── client.key             # 客户端私钥
├── client.csr             # 客户端 CSR
├── client.crt             # 客户端证书
└── client-ext.cnf         # 客户端证书扩展配置
```

#### 8.2 在空目录内按顺序签发

先完成[环境准备](#prepare)。在 Git Bash 中先运行以下命令，避免以 `/CN=` 开头的主题名被改写成 Windows 路径。

```bash
export MSYS2_ARG_CONV_EXCL="/CN="
```

| 顺序 | 运行哪些内容 | 完成后核对 |
|---|---|---|
| 1 | [7.4 创建根 CA](#rootpem) 的两条命令 | `ca.key` 受口令保护，`ca.crt` 有 `CA:TRUE` |
| 2 | [7.5 签发服务端](#serverpem) 的四步 | 把 INI 代码块保存为 `server-ext.cnf`，再执行签发 |
| 3 | [7.6 签发客户端](#clientpem) 的全部步骤 | 同样保存 `client-ext.cnf`，得到独立的 `client.crt` 和 `client.key` |
| 4 | 执行下面的检查，再继续 8.3～8.6 | 根证书指纹用于核对后续两次信任导入 |

```bash
openssl x509 -in ca.crt -noout -fingerprint -sha256 -ext basicConstraints
openssl req -in server.csr -verify -noout
openssl req -in client.csr -verify -noout
openssl x509 -in server.crt -noout -ext subjectAltName,extendedKeyUsage
openssl x509 -in client.crt -noout -ext extendedKeyUsage
```

若服务端证书缺少 `DNS:localhost` 或 `IP Address:127.0.0.1`，先修正扩展文件并重新签发，随后重新打包。修改 CSR 或配置文件不会更新已有证书。

接下来两次 `Enter Export Password` 分别是服务端和客户端的身份库密码。8.5 新建的是两个独立信任库，按提示设置密码，核对根证书 SHA-256 指纹后再确认信任。

#### 8.3 打包服务端身份密钥库

```bash
openssl pkcs12 -export \
  -inkey server.key \
  -in server.crt \
  -certfile ca.crt \
  -name server \
  -out server-identity.p12
```

#### 8.4 打包客户端身份密钥库

```bash
openssl pkcs12 -export \
  -inkey client.key \
  -in client.crt \
  -certfile ca.crt \
  -name client \
  -out client-identity.p12
```

#### 8.5 创建双方信任库

服务端信任签发客户端证书的 CA：

```bash
keytool -importcert \
  -alias root-ca \
  -file ca.crt \
  -keystore server-trust.p12 \
  -storetype PKCS12
```

客户端信任签发服务端证书的 CA：

```bash
keytool -importcert \
  -alias root-ca \
  -file ca.crt \
  -keystore client-trust.p12 \
  -storetype PKCS12
```

若服务端与客户端证书由不同 CA 签发，应分别导入正确的 CA 链，而不是机械地共用一个根证书。

#### 8.6 验证证书用途

```bash
openssl verify -CAfile ca.crt -purpose sslserver -verify_hostname localhost server.crt
openssl verify -CAfile ca.crt -purpose sslclient client.crt
```

两条验证均应成功后，再进入 Java TLS 程序测试。

#### 8.7 关于该实验的边界

这里使用 `openssl x509 -req -CAcreateserial` 直接签发，目的是演示证书签发原理。它不等于完整 CA 运维流程：没有维护完整的签发数据库、吊销数据库、审批策略和审计流程。生产 CA 应使用具有明确生命周期管理能力的方案，并将根 CA 私钥离线保护。

---

<a id="ch9"></a>

### 9. 实战二：使用 Keytool 创建 Java 双向 TLS 证书

本节使用 Keytool 完成一个简化私有 CA 实验。重点是理解：CA 私钥用于签发；服务端和客户端各自保留自己的私钥；双方分别信任签发对端证书的 CA。

先完成[环境准备](#prepare)，从新目录开始。以下命令全部使用 Keytool。每次看到密码提示，以命令中的 `-keystore` 文件名为准。新建库时设置密码，以后访问同一库时使用相同密码。

#### 9.1 创建根 CA

```bash
keytool -genkeypair \
  -alias root-ca \
  -keyalg RSA \
  -keysize 3072 \
  -sigalg SHA256withRSA \
  -dname "CN=Example Root CA, O=Example, C=SG" \
  -validity 3650 \
  -keystore root-ca.p12 \
  -storetype PKCS12 \
  -ext BC:critical=ca:true,pathlen:0 \
  -ext KU:critical=keyCertSign,cRLSign
```

导出根 CA 证书：

```bash
keytool -exportcert \
  -alias root-ca \
  -keystore root-ca.p12 \
  -storetype PKCS12 \
  -rfc \
  -file root-ca.crt
```

记录根证书的 SHA-256 指纹。后续 9.4、9.6 和 9.7 导入根证书时，核对指纹后再确认信任。

```bash
keytool -printcert -file root-ca.crt
```

#### 9.2 创建服务端密钥对与 CSR

```bash
keytool -genkeypair \
  -alias server \
  -keyalg RSA \
  -keysize 2048 \
  -sigalg SHA256withRSA \
  -dname "CN=localhost, O=Example, C=SG" \
  -validity 397 \
  -keystore server-identity.p12 \
  -storetype PKCS12 \
  -ext BC=ca:false \
  -ext KU:critical=digitalSignature,keyEncipherment \
  -ext EKU=serverAuth \
  -ext SAN=dns:localhost,ip:127.0.0.1
```

生成 CSR：

```bash
keytool -certreq \
  -alias server \
  -keystore server-identity.p12 \
  -storetype PKCS12 \
  -file server.csr \
  -ext KU:critical=digitalSignature,keyEncipherment \
  -ext EKU=serverAuth \
  -ext SAN=dns:localhost,ip:127.0.0.1
```

#### 9.3 使用根 CA 签发服务端证书

```bash
keytool -gencert \
  -alias root-ca \
  -keystore root-ca.p12 \
  -storetype PKCS12 \
  -infile server.csr \
  -outfile server.crt \
  -rfc \
  -validity 397 \
  -ext BC=ca:false \
  -ext KU:critical=digitalSignature,keyEncipherment \
  -ext EKU=serverAuth \
  -ext SAN=dns:localhost,ip:127.0.0.1
```

这里显式为签发证书指定 SAN、KU、EKU 和 Basic Constraints，避免仅依赖 CSR 扩展请求。

#### 9.4 把根证书和签发证书导回服务端密钥库

先导入根 CA 证书，帮助 Keytool 构建证书链：

```bash
keytool -importcert \
  -alias root-ca \
  -file root-ca.crt \
  -keystore server-identity.p12 \
  -storetype PKCS12
```

再导入 CA 签发的服务端证书，别名必须对应原私钥条目：

```bash
keytool -importcert \
  -alias server \
  -file server.crt \
  -keystore server-identity.p12 \
  -storetype PKCS12
```

#### 9.5 创建客户端密钥对与 CSR

```bash
keytool -genkeypair \
  -alias client \
  -keyalg RSA \
  -keysize 2048 \
  -sigalg SHA256withRSA \
  -dname "CN=example-client, O=Example, C=SG" \
  -validity 397 \
  -keystore client-identity.p12 \
  -storetype PKCS12 \
  -ext BC=ca:false \
  -ext KU:critical=digitalSignature \
  -ext EKU=clientAuth

keytool -certreq \
  -alias client \
  -keystore client-identity.p12 \
  -storetype PKCS12 \
  -file client.csr \
  -ext KU:critical=digitalSignature \
  -ext EKU=clientAuth
```

#### 9.6 使用根 CA 签发客户端证书

```bash
keytool -gencert \
  -alias root-ca \
  -keystore root-ca.p12 \
  -storetype PKCS12 \
  -infile client.csr \
  -outfile client.crt \
  -rfc \
  -validity 397 \
  -ext BC=ca:false \
  -ext KU:critical=digitalSignature \
  -ext EKU=clientAuth
```

导入根 CA 和客户端证书：

```bash
keytool -importcert \
  -alias root-ca \
  -file root-ca.crt \
  -keystore client-identity.p12 \
  -storetype PKCS12

keytool -importcert \
  -alias client \
  -file client.crt \
  -keystore client-identity.p12 \
  -storetype PKCS12
```

#### 9.7 创建双方 Truststore

```bash
keytool -importcert \
  -alias root-ca \
  -file root-ca.crt \
  -keystore server-trust.p12 \
  -storetype PKCS12

keytool -importcert \
  -alias root-ca \
  -file root-ca.crt \
  -keystore client-trust.p12 \
  -storetype PKCS12
```

#### 9.8 最终文件关系

| 文件 | 应包含内容 | 由谁使用 |
|---|---|---|
| `root-ca.p12` | 根 CA 私钥和根 CA 证书 | CA 签发环境，不能随意分发 |
| `root-ca.crt` | 根 CA 公钥证书 | 分发给需要信任该 CA 的系统 |
| `server-identity.p12` | 服务端私钥、服务端证书及证书链 | Java 服务端 KeyManager |
| `server-trust.p12` | 服务端信任的客户端 CA 证书 | Java 服务端 TrustManager |
| `client-identity.p12` | 客户端私钥、客户端证书及证书链 | Java 客户端 KeyManager |
| `client-trust.p12` | 客户端信任的服务端 CA 证书 | Java 客户端 TrustManager |

**绝对不要把 `root-ca.p12` 复制到业务服务端或客户端。** 业务程序只需要自己的身份密钥库和对端信任库，不需要 CA 根私钥。

---

<a id="ch10"></a>

### 10. Java JSSE 双向 TLS 示例

<a id="inspect"></a>

#### 10.0 运行前先检查四个库

完成第 8 或第 9 章后，留在对应实验目录。按提示输入每个库的密码，检查指定别名。

```bash
keytool -list -v -storetype PKCS12 -keystore server-identity.p12 -alias server
keytool -list -v -storetype PKCS12 -keystore client-identity.p12 -alias client
keytool -list -v -storetype PKCS12 -keystore server-trust.p12 -alias root-ca
keytool -list -v -storetype PKCS12 -keystore client-trust.p12 -alias root-ca
```

| 检查项 | 本实验的预期结果 | 异常时回看 |
|---|---|---|
| `server` | `PrivateKeyEntry`，叶子含 serverAuth、localhost 和 127.0.0.1 | 8.3 或 9.4 |
| `client` | `PrivateKeyEntry`，叶子含 clientAuth | 8.4 或 9.6 |
| 两个 `root-ca` | `trustedCertEntry`，SHA-256 指纹与本路线生成的根一致 | 8.5 或 9.7 |

把以下三个完整代码块分别保存为 `TlsContexts.java`、`MutualTlsServer.java`、`MutualTlsClient.java`，和四个库放在同一目录。启动步骤见[编译与运行](#run)。

#### 10.1 Java TLS 的关键类

| 类 / 接口 | 职责 |
|---|---|
| `KeyStore` | 加载和管理密钥库、证书条目 |
| `KeyManagerFactory` | 从身份密钥库创建 KeyManager |
| `KeyManager` | 选择并提供本端身份凭据 |
| `TrustManagerFactory` | 从信任库创建 TrustManager |
| `TrustManager` | 判断远端证书链是否可信 |
| `SSLContext` | 组合密钥管理、信任管理和安全随机数，创建 TLS Socket / Engine |
| `SSLSocket` | TLS 客户端或已接受连接的 TLS Socket |
| `SSLServerSocket` | 监听并接受 TLS 连接 |
| `SSLParameters` | 配置协议、密码套件、主机名验证等参数 |

可以将 TLS 配置理解为：

```text
身份密钥库 ──> KeyStore ──> KeyManagerFactory ──> KeyManager ─┐
                                                             ├─> SSLContext
信任库     ──> KeyStore ──> TrustManagerFactory ─> TrustManager ┘
```

KeyManager 解决“我用什么证书向对方证明自己”；TrustManager 解决“对方出示的证书是否可信”。

#### 10.2 通用 SSLContext 创建方法

以下代码以 Java 17 为例，使用 PKCS12。示例通过文件路径读取，生产环境应从安全配置或密钥管理系统获取密码，避免硬编码。

```java
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;

public final class TlsContexts {

    private TlsContexts() {
    }

    public static char[] password(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("Missing environment variable: " + name);
        }
        return value.toCharArray();
    }

    public static SSLContext create(
            Path identityStorePath,
            char[] identityStorePassword,
            char[] privateKeyPassword,
            Path trustStorePath,
            char[] trustStorePassword) throws Exception {

        KeyStore identityStore = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(identityStorePath)) {
            identityStore.load(input, identityStorePassword);
        }

        KeyManagerFactory keyManagerFactory = KeyManagerFactory.getInstance(
                KeyManagerFactory.getDefaultAlgorithm());
        keyManagerFactory.init(identityStore, privateKeyPassword);

        KeyStore trustStore = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(trustStorePath)) {
            trustStore.load(input, trustStorePassword);
        }

        TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(
                TrustManagerFactory.getDefaultAlgorithm());
        trustManagerFactory.init(trustStore);

        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(
                keyManagerFactory.getKeyManagers(),
                trustManagerFactory.getTrustManagers(),
                null);

        return sslContext;
    }
}
```

说明：

- `KeyManagerFactory` 从身份密钥库读取本端私钥及证书链。
- `TrustManagerFactory` 从信任库加载远端信任锚。
- `SSLContext.getInstance("TLS")` 表示请求 TLS 协议族，由运行时协商具体版本；并不表示强制使用某一个 TLS 版本。
- 使用 `getDefaultAlgorithm()` 可以减少对某个 provider 算法名称的硬编码。
- `privateKeyPassword` 是私钥条目密码；PKCS12 在不同 JDK/provider 组合下的密码处理需要实际验证。

#### 10.3 Java 服务端：要求客户端证书

```java
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.net.InetAddress;
import java.io.IOException;

public class MutualTlsServer {

    public static void main(String[] args) throws Exception {
        char[] identityPassword = TlsContexts.password("SERVER_KEYSTORE_PASSWORD");
        char[] trustPassword = TlsContexts.password("SERVER_TRUSTSTORE_PASSWORD");

        SSLContext sslContext = TlsContexts.create(
                Path.of("server-identity.p12"),
                identityPassword,
                identityPassword,
                Path.of("server-trust.p12"),
                trustPassword);

        try (SSLServerSocket serverSocket = (SSLServerSocket)
                sslContext.getServerSocketFactory().createServerSocket(
                        8443, 20, InetAddress.getByName("127.0.0.1"))) {

            if (args.length > 1 || (args.length == 1 && !"--one-way-lab".equals(args[0]))) {
                throw new IllegalArgumentException("Usage: MutualTlsServer [--one-way-lab]");
            }
            boolean mutual = args.length == 0;
            serverSocket.setNeedClientAuth(mutual);
            serverSocket.setEnabledProtocols(new String[]{"TLSv1.3", "TLSv1.2"});

            System.out.println(mutual ? "mTLS server listening on 8443"
                    : "One-way TLS lab listening on 8443");

            while (true) {
                SSLSocket accepted = (SSLSocket) serverSocket.accept();
                try (SSLSocket socket = accepted) {
                    socket.setSoTimeout(5000);
                    socket.startHandshake();
                    var session = socket.getSession();
                    System.out.println(session.getProtocol() + " " + session.getCipherSuite());
                    if (mutual) {
                        var peer = (X509Certificate) session.getPeerCertificates()[0];
                        System.out.println("Client: " + peer.getSubjectX500Principal());
                    }

                    BufferedWriter writer = new BufferedWriter(
                            new OutputStreamWriter(
                                    socket.getOutputStream(), StandardCharsets.UTF_8));
                    writer.write("Hello Mutual TLS Client\n");
                    writer.flush();
                } catch (IOException e) {
                    System.err.println("Connection failed: " + e.getMessage());
                }
            }
        }
    }
}
```

关键点：

- 默认不传参数时 `mutual` 为 `true`，等效于 `setNeedClientAuth(true)`。仅[第 10.8 节](#tls-lab)在本机显式使用 `--one-way-lab` 对照。默认模式下服务端要求客户端必须提交有效证书；客户端没有证书或证书校验失败时，握手不能正常完成。
- 服务端 TrustManager 必须信任签发客户端证书的 CA。
- 示例为便于说明使用单线程 accept 循环；生产服务应考虑线程池/异步 IO、超时、连接数限制、日志、优雅关闭等。
- 服务端证书的 SAN 必须包含客户端实际访问的 DNS 名称或 IP。

#### 10.4 Java 客户端：提供证书并验证服务端主机名

```java
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

public class MutualTlsClient {

    public static void main(String[] args) throws Exception {
        char[] identityPassword = TlsContexts.password("CLIENT_KEYSTORE_PASSWORD");
        char[] trustPassword = TlsContexts.password("CLIENT_TRUSTSTORE_PASSWORD");

        SSLContext sslContext = TlsContexts.create(
                Path.of("client-identity.p12"),
                identityPassword,
                identityPassword,
                Path.of("client-trust.p12"),
                trustPassword);

        // TCP 固定连接回环地址，TLS 单独验证预期的服务名。
        String host = args.length == 0 ? "localhost" : args[0];
        try (var tcp = new java.net.Socket()) {
            tcp.connect(new java.net.InetSocketAddress("127.0.0.1", 8443), 5000);
            try (SSLSocket socket = (SSLSocket) sslContext.getSocketFactory()
                    .createSocket(tcp, host, 8443, true)) {
                socket.setSoTimeout(5000);

                socket.setEnabledProtocols(new String[]{"TLSv1.3", "TLSv1.2"});

                // 对原始 SSLSocket 显式开启 HTTPS 主机名校验。
                SSLParameters parameters = socket.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                socket.setSSLParameters(parameters);

                socket.startHandshake();
                var session = socket.getSession();
                System.out.println("Server: " + session.getPeerPrincipal());
                System.out.println(session.getProtocol() + " " + session.getCipherSuite());

                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
                    String line = reader.readLine();
                    if (!"Hello Mutual TLS Client".equals(line)) {
                        throw new java.io.IOException("Missing expected greeting");
                    }
                    System.out.println(line);
                }
            }
        }
    }
}
```

客户端关键点：

- 客户端 KeyManager 在本地选择证书链与私钥。发给服务端的是证书链和签名，私钥留在本机。
- 客户端 TrustManager 验证服务端证书链。
- `setEndpointIdentificationAlgorithm("HTTPS")` 用于启用 HTTPS 规则下的主机名校验。仅使用原始 `SSLSocket` 建立连接时，不应想当然地认为主机名校验一定已自动开启。
- 示例使用 `localhost` 连接，因此服务器证书必须包含 `DNS:localhost` SAN。
- 连接超时限制 TCP 建连等待，`setSoTimeout` 限制单次阻塞读取。整个握手和业务请求仍需独立的总时间预算。

<a id="run"></a>

#### 10.5 编译与运行

**终端 A · 服务端**　在实验目录执行以下 Bash 命令。密码输入时不回显。先输入服务端身份库密码，再输入服务端信任库密码。

```bash
javac -encoding UTF-8 TlsContexts.java MutualTlsServer.java MutualTlsClient.java
read -rsp 'server-identity.p12: ' SERVER_KEYSTORE_PASSWORD && echo
read -rsp 'server-trust.p12: ' SERVER_TRUSTSTORE_PASSWORD && echo
export SERVER_KEYSTORE_PASSWORD SERVER_TRUSTSTORE_PASSWORD
java -cp . MutualTlsServer
```

看到 `mTLS server listening on 8443` 后保持该终端运行。程序仅监听本机 IPv4 回环地址。

**终端 B · 客户端**　用 `cd` 进入终端 A 的实验目录。两个终端的变量互不共享。

```bash
read -rsp 'client-identity.p12: ' CLIENT_KEYSTORE_PASSWORD && echo
read -rsp 'client-trust.p12: ' CLIENT_TRUSTSTORE_PASSWORD && echo
export CLIENT_KEYSTORE_PASSWORD CLIENT_TRUSTSTORE_PASSWORD
java -cp . MutualTlsClient
```

终端 A 应打印包含 `CN=example-client` 的客户端主体。终端 B 的输出示例如下，协议版本、密码套件和主体字段顺序可能不同。

```text
Server: CN=localhost, O=Example, C=SG
TLSv1.3 TLS_AES_256_GCM_SHA384
Hello Mutual TLS Client
```

客户端使用 HTTPS 的名称匹配规则，但应用层只传输一行 UTF-8 文本。这里没有 HTTP 请求或响应，不能用浏览器能否打开网页作为验收条件。

<a id="negative"></a>

#### 10.6 对照实验：证明验证确实生效

保持终端 A 运行，以下命令在终端 B **逐条**执行。失败用例预期会返回非零状态或打印 TLS 告警。

**实验一 · 只换预期身份**　连接地址始终为 `127.0.0.1:8443`，参数只改变 TLS 希望验证的身份，不会连接外部主机。

```bash
java -cp . MutualTlsClient 127.0.0.1
java -cp . MutualTlsClient wrong.invalid
```

第一条匹配 IP SAN，能读到问候语。第二条应在客户端出现名称不匹配的握手异常。信任同一个 CA 不能替代名称校验。

**实验二 · 不提交客户端证书**　此项需要 OpenSSL。按当前路线选择根文件，再连接同一个服务端。

```bash
root=ca.crt
if [ -f root-ca.crt ]; then root=root-ca.crt; fi
openssl s_client -connect 127.0.0.1:8443 -servername localhost \
  -CAfile "$root" -verify_hostname localhost -verify_return_error -brief -ign_eof
```

客户端可能已经显示服务端证书验证成功，随后才收到 `certificate required` 或 `bad certificate`。本机 JDK 17.0.2 与 OpenSSL 3.5.9 联调时，未携带客户端证书得到的是 `bad certificate`（告警 42）。这个告警也可能由其他证书问题触发，需结合服务端日志判断。服务端应记录连接失败，客户端收不到问候语。TLS 版本不同会影响报错文本。若第 8 章的 PEM 文件可用，再用 [7.11 的第二条命令](#sclient)携带客户端证书进行比较。

**实验三 · 交换证书用途**　沿用实验二的 `root` 变量，离线检查客户端证书。最后恢复正常 Java 请求。

```bash
openssl verify -CAfile "$root" -purpose sslclient client.crt
openssl verify -CAfile "$root" -purpose sslserver client.crt
java -cp . MutualTlsClient
```

第一条预期为 `client.crt: OK`，第二条应提示用途不适合。第三条应再次输出问候语，说明单次错误连接未终止监听。

需要跟踪 TLS 1.3 的客户端认证时，在终端 B 运行以下命令。查找 `CertificateRequest`、客户端的 `Certificate`、`CertificateVerify` 和 `Finished`。若要查看无证书连接的服务端日志，先在终端 A 用 Ctrl+C 停止程序，再以同一调试参数运行 `MutualTlsServer` 并重做实验二。

```bash
java -Djavax.net.debug=ssl,handshake -cp . MutualTlsClient
```

**实验结束**　若准备做[四组握手对照](#tls-lab)，先保留终端与环境变量。全部实验结束后，在终端 A 用 Ctrl+C 停止监听。分别在对应终端清除口令变量，确认不再需要后清理实验目录中的临时密钥和库。

```bash
# 终端 A
unset SERVER_KEYSTORE_PASSWORD SERVER_TRUSTSTORE_PASSWORD
# 终端 B
unset CLIENT_KEYSTORE_PASSWORD CLIENT_TRUSTSTORE_PASSWORD
```

#### 10.7 常见 Java TLS 系统属性

在使用 JSSE 默认 SSLContext 时，可以通过系统属性指定默认密钥库和信任库，例如：

```text
-Djavax.net.ssl.keyStore=/path/client-identity.p12
-Djavax.net.ssl.keyStoreType=PKCS12
-Djavax.net.ssl.keyStorePassword=***
-Djavax.net.ssl.trustStore=/path/client-trust.p12
-Djavax.net.ssl.trustStoreType=PKCS12
-Djavax.net.ssl.trustStorePassword=***
```

注意：

- 这类系统属性主要影响使用默认 JSSE 配置的代码；如果程序自己创建并初始化 `SSLContext`，应检查其是否采用了这些材料。
- 不要把密码直接写在启动脚本、命令历史、容器镜像或进程参数中；示例中的 `***` 仅为占位。
- 不要通过自定义 `TrustManager` 无条件信任所有证书来“解决”握手错误，这会破坏身份认证。

<a id="tls-lab"></a>

#### 10.8 四组握手对照实验

先完成[第 8 章](#ch8)和[第 10.5 节](#run)，使用同一目录的 Java 服务端和 OpenSSL 客户端。以下命令依赖 `ca.crt`、`client.crt` 和 `client.key`。第 9 章的纯 Keytool 路线可直接用 Java 客户端配合 JSSE 日志，不必为本实验导出业务私钥。

##### 第一步：在终端 B 准备查看函数

使用 Bash。下面的函数每次创建一个新客户端进程。它只向本机连接，日志保存到当前实验目录。以 `>>>` 开头的是客户端发出的消息，以 `<<<` 开头的是客户端收到的消息。`-ign_eof` 让客户端继续读取，直到本例服务端发完一行问候语并关闭连接。

```bash
observe_tls() {
    local log="$1"
    shift
    local result=0
    openssl s_client -connect 127.0.0.1:8443 -servername localhost \
      -CAfile ca.crt -verify_hostname localhost -verify_return_error \
      -brief -ign_eof -msg "$@" </dev/null >"$log" 2>&1 || result=$?
    grep -E 'Handshake \[|ChangeCipherSpec|Protocol version|Ciphersuite|Peer Temp|Signature type|Verification:|Hello Mutual|alert|error' "$log"
    return "$result"
}
```

##### 第二步：先看双向认证，再故意省略证书

终端 A 按 10.5 不带参数运行 `java -cp . MutualTlsServer`，保持默认的强制双向认证。终端 B 逐条执行。

```bash
observe_tls mutual12.log -tls1_2 -cert client.crt -key client.key
observe_tls mutual13.log -tls1_3 -cert client.crt -key client.key
```

先在两份日志中找 `CertificateRequest`，再找客户端发出的 Certificate 和 CertificateVerify。下面摘录本机双向认证的关键消息，省略了消息长度、兼容消息、票据和重复字段。

```text
TLS 1.2                              TLS 1.3
>>> ClientHello                      >>> ClientHello
<<< ServerHello                      <<< ServerHello
<<< Certificate                      <<< EncryptedExtensions
<<< ServerKeyExchange                <<< CertificateRequest
<<< CertificateRequest               <<< Certificate
<<< ServerHelloDone                  <<< CertificateVerify
>>> Certificate                      <<< Finished
>>> ClientKeyExchange                >>> Certificate
>>> CertificateVerify                >>> CertificateVerify
>>> Finished                         >>> Finished
<<< Finished
Hello Mutual TLS Client              Hello Mutual TLS Client
```

左右两列独立阅读。注意 1.3 中服务端 Finished 早于客户端 Certificate。下面两次省略客户端身份材料，预期失败，各自单独执行。

```bash
observe_tls missing12.log -tls1_2
observe_tls missing13.log -tls1_3
```

两次都不应读到问候语。查看终端 A 的连接失败信息，再看客户端日志最后的告警。若未显示摘要，打开对应日志检查命令参数、证书路径与服务端是否在监听。

##### 第三步：用同一服务端切换为本机单向认证

仅用于本机对照。在终端 A 按 Ctrl+C 停止进程，保留密码变量，显式传入实验参数。

```bash
java -cp . MutualTlsServer --one-way-lab
```

终端 B 仍然不提供客户端证书。

```bash
observe_tls server12.log -tls1_2
observe_tls server13.log -tls1_3
```

这两次都应收到同一句问候语。与前两次失败相比，只改变了服务端是否要求客户端证书。与成功的 mTLS 日志相比，单向认证少了 CertificateRequest、客户端 Certificate 和客户端 CertificateVerify。TLS 1.3 的**服务端** CertificateVerify 依然存在。固定问候语只用于证明应用字节到达，实际认证模式由配置和握手消息确认。

##### 第四步：恢复默认模式

终端 A 按 Ctrl+C，重新运行 `java -cp . MutualTlsServer`。终端 B 再运行 `java -cp . MutualTlsClient`，确认 Java 客户端仍能通过双向认证。完成后按 10.6 清理口令变量。日志仅供本地学习，按实验材料的方式保管。

---

## 第四篇　部署与格式转换

<a id="ch11"></a>

### 11. Spring Boot、Nginx 与 Apache 配置

#### 11.1 Spring Boot 单向 TLS

将应用库放在工作目录中，避免把私钥打进 JAR。下面的 `TLS_KEYSTORE_PASSWORD` 和 `TLS_TRUSTSTORE_PASSWORD` 分别对应第 10 章服务端的两个库密码。先停止占用 8443 的示例程序。

```properties
server.port=8443
server.ssl.enabled=true
server.ssl.key-store=file:./server-identity.p12
server.ssl.key-store-type=PKCS12
server.ssl.key-store-password=${TLS_KEYSTORE_PASSWORD}
server.ssl.key-alias=server
```

#### 11.2 Spring Boot 双向 TLS

```properties
server.port=8443
server.ssl.enabled=true

# 服务端身份密钥库
server.ssl.key-store=file:./server-identity.p12
server.ssl.key-store-type=PKCS12
server.ssl.key-store-password=${TLS_KEYSTORE_PASSWORD}
server.ssl.key-alias=server

# 用于验证客户端证书的信任库
server.ssl.trust-store=file:./server-trust.p12
server.ssl.trust-store-type=PKCS12
server.ssl.trust-store-password=${TLS_TRUSTSTORE_PASSWORD}

# none：不要求客户端证书
# want：请求客户端证书，但允许客户端不提供
# need：必须提供有效客户端证书
server.ssl.client-auth=need
```

注意：Spring Boot 的属性名称和支持能力应以项目实际 Spring Boot 版本的配置元数据/参考文档为准。客户端一侧还需要配置其身份密钥库和服务端信任库。

#### 11.3 Nginx 单向 TLS

```nginx
server {
    listen 443 ssl;
    server_name api.example.com;

    ssl_certificate     /etc/nginx/certs/server-fullchain.pem;
    ssl_certificate_key /etc/nginx/certs/server.key;

    ssl_protocols TLSv1.2 TLSv1.3;
}
```

`server-fullchain.pem` 通常包含服务器叶子证书及所需中间证书链。根证书通常由客户端系统的信任库提供，不应简单地把所有链证书混为一份而不理解其角色。

#### 11.4 Nginx 双向 TLS

```nginx
server {
    listen 443 ssl;
    server_name api.example.com;

    ssl_certificate     /etc/nginx/certs/server-fullchain.pem;
    ssl_certificate_key /etc/nginx/certs/server.key;

    # 用于验证客户端证书的 CA 证书链
    ssl_client_certificate /etc/nginx/certs/client-ca-chain.pem;
    ssl_verify_client on;

    ssl_protocols TLSv1.2 TLSv1.3;
}
```

`ssl_verify_client on` 表示要求客户端提供证书并验证。客户端证书所对应的 CA 必须在服务端配置的信任范围内。

#### 11.5 Apache 基本 TLS 配置

```apache
<VirtualHost *:443>
    SSLEngine on
    SSLCertificateFile      "/path/to/server-fullchain.pem"
    SSLCertificateKeyFile   "/path/to/server.key"

    # mTLS 时配置客户端 CA，并要求客户端证书
    SSLCACertificateFile    "/path/to/client-ca-chain.pem"
    SSLVerifyClient require
    SSLVerifyDepth 2
</VirtualHost>
```

Apache 指令和具体文件链配置需要结合运行版本、模块和发行版打包方式确认。

---

<a id="ch12"></a>

### 12. Keytool 与 OpenSSL 互操作

#### 12.1 JKS 转 PKCS12

```bash
keytool -importkeystore \
  -srckeystore server.jks \
  -srcstoretype JKS \
  -destkeystore server.p12 \
  -deststoretype PKCS12
```

#### 12.2 PKCS12 提取私钥和证书

提取证书：

```bash
openssl pkcs12 -in server.p12 -clcerts -nokeys -out extracted-server.crt
```

提取加密私钥：

```bash
openssl pkcs12 -in server.p12 -nocerts -out extracted-server.key
```

只有在受控环境确实需要时才使用 `-noenc` 输出未加密私钥。

#### 12.3 PEM 证书导入 Java Truststore

如果 PEM 文件只包含证书，可以导入：

```bash
keytool -importcert \
  -alias server-ca \
  -file ca.crt \
  -keystore truststore.p12 \
  -storetype PKCS12
```

导入后它通常是 `trustedCertEntry`，不包含私钥。

#### 12.4 PEM 私钥与证书组合为 PKCS12

```bash
openssl pkcs12 -export \
  -inkey server.key \
  -in server.crt \
  -certfile ca.crt \
  -name server \
  -out server.p12
```

再使用 Keytool 查看或导入到其他密钥库：

```bash
keytool -list -v -keystore server.p12 -storetype PKCS12
```

#### 12.5 根据别名判断导入结果

| 执行前的状态 | 使用的命令 | 执行成功后 |
|---|---|---|
| 目标别名不存在 | `-importcert` 导入已核实的 CA 证书 | 新建 `trustedCertEntry`，没有私钥 |
| 同名 `PrivateKeyEntry` 已存在 | `-importcert` 导入公钥匹配且证书链可验证的回执 | 保留原私钥，替换关联证书链 |
| 源 PKCS12 中已有私钥和证书链 | `-importkeystore` 迁移该身份条目 | 目标库中得到 `PrivateKeyEntry` |

若手里只有 PEM 私钥和证书，先按 12.4 打包，再做迁移。导入前后分别用 `keytool -list -v -alias server -keystore server.p12` 检查条目类型、链长度、叶子序列号和指纹。

---

## 第五篇　故障排查与运维

<a id="ch13"></a>

### 13. 常见错误与排查路径

#### 13.1 错误现象速查

| 错误现象 / 提示 | 常见原因 | 排查与解决 |
|---|---|---|
| `Keystore was tampered with, or password was incorrect` | 密钥库密码错误、类型不匹配、文件损坏 | 核对密码和 `-storetype`；确认文件确实是 JKS/PKCS12 |
| `UnrecoverableKeyException` | 私钥条目密码错误，或 provider 无法解开该条目 | 核对 key password；检查 PKCS12/JDK 兼容性 |
| `Alias name ... does not identify a key entry` | 别名对应的是可信证书条目而不是私钥条目 | `keytool -list -v` 检查条目类型，确认加载了含私钥的 identity keystore |
| `PKIX path building failed` | 找不到可信根 CA，缺少中间证书，或链不正确 | 检查 Truststore、证书链顺序、Issuer/Subject 和签名 |
| `unable to find valid certification path` | 远端证书链无法构建到本地信任锚 | 导入正确的 CA 链；检查服务器是否发送必要中间证书 |
| `No subject alternative DNS name matching ...` | SAN 中没有访问的域名 | 重新签发包含正确 DNS SAN 的证书 |
| IP 地址访问失败 | 证书只有 DNS SAN，没有对应 IP SAN | 增加 `IP:x.x.x.x` 类型 SAN |
| `CertificateExpiredException` | 证书已过期，或系统时间不正确 | 检查证书有效期、服务器与客户端系统时间，更新证书 |
| `bad_certificate` / `certificate_required` | mTLS 客户端证书缺失、链不可信或用途不正确 | 检查客户端是否发送证书、服务端是否信任 CA、EKU/KU 是否匹配 |
| `handshake_failure` | 协议版本、密码套件、证书算法或 mTLS 配置不兼容 | 检查双方支持的 TLS 版本、算法策略和证书用途 |
| `no suitable certificate` | KeyManager 找不到符合要求的密钥条目 | 检查别名、密钥算法、证书 EKU/KU、证书链和 KeyManager 配置 |
| `certificate_unknown` | 对端证书验证失败，或对端不接受证书 | 检查完整证书链、用途、有效期、信任锚及协议日志 |

#### 13.2 推荐排错顺序

遇到 TLS 握手失败，不要直接关闭证书验证。按以下顺序定位：

##### 第一步：确认文件本身是否正确

```bash
keytool -list -v -keystore server-identity.p12 -storetype PKCS12
openssl x509 -in server.crt -noout -text
openssl pkey -in server.key -check -noout
```

检查：

- 文件格式是否正确；
- 私钥是否存在；
- 证书是否过期；
- SAN、KU、EKU、Basic Constraints 是否正确。

##### 第二步：确认私钥与证书是否匹配

在 Bash 下开启 `pipefail`，分别计算公钥 DER 摘要。任一命令报错都应先停止比较，避免把空输入的相同摘要误判为匹配。

```bash
set -o pipefail
openssl pkey -in server.key -pubout -outform DER | openssl dgst -sha256
openssl x509 -in server.crt -pubkey -noout \
  | openssl pkey -pubin -outform DER \
  | openssl dgst -sha256
```

两边摘要应相同。该方法适用于 RSA/EC 等常见密钥类型。

##### 第三步：验证证书链和用途

```bash
openssl verify -CAfile ca.crt -purpose sslserver -verify_hostname localhost server.crt
openssl verify -CAfile ca.crt -purpose sslclient client.crt
```

##### 第四步：确认应用加载了正确密钥库

Java 中重点检查：

- `KeyStore` 实际加载的路径、格式和密码；
- KeyManager 使用的是身份密钥库，而不是只有 CA 证书的 Truststore；
- TrustManager 使用的是正确对端 CA；
- 别名是否对应 `PrivateKeyEntry`；
- 程序是否真的使用了预期的 `SSLContext`。

##### 第五步：检查主机名和 mTLS 配置

- 客户端实际访问的域名/IP 是否匹配服务器证书 SAN；
- 服务端是否设置 `need` / `setNeedClientAuth(true)`；
- 客户端是否提供了客户端证书；
- 服务端 Truststore 是否信任客户端证书签发链；
- 客户端 Truststore 是否信任服务端证书签发链。

##### 第六步：查看握手日志

OpenSSL（使用第 8 章的材料）：

```bash
openssl s_client -connect 127.0.0.1:8443 -servername localhost -showcerts \
  -verify_hostname localhost -verify_return_error -CAfile ca.crt -cert client.crt -key client.key
```

Java：

```bash
java -Djavax.net.debug=ssl,handshake,trustmanager -cp . MutualTlsClient
```

JSSE 调试信息可能包含证书和连接细节，生产环境应限制日志访问，并避免长期打开高详细度日志。

#### 13.3 不建议的“解决方法”

以下做法可能暂时让程序连上，但会破坏安全目标：

- 信任所有证书（Trust All）；
- 关闭主机名校验；
- 关闭证书链校验；
- 为消除报错而启用过时 TLS 版本或弱密码套件；
- 把服务端证书私钥复制到客户端，或把 CA 私钥分发给业务系统。

正确方式是定位证书链、SAN、用途、密钥库、信任库和协议协商中的具体问题。

---

<a id="ch14"></a>

### 14. 安全规范与生产环境建议

#### 14.1 私钥保护

1. 私钥不能提交到 Git 仓库、公开制品库或普通日志中。
2. 限制密钥文件权限，避免所有用户可读。
3. 使用密钥管理服务、HSM、操作系统安全存储或受控 Secret 管理机制保存生产密钥。
4. 避免使用未加密私钥文件；如临时导出，确保权限限制和及时清理。
5. 根 CA 私钥应离线或以更严格的方式保护，不应放入普通业务容器。

#### 14.2 CA 分层

建议的生产信任结构：

```text
离线根 CA
   │
   └── 签发中间 CA
           │
           ├── 签发服务端证书
           └── 签发客户端证书
```

这样可以降低根 CA 私钥在线暴露的风险，并为不同用途、不同环境划分签发权限和策略。

#### 14.3 证书生命周期

证书不是生成一次就永久有效。需要设计：

- 证书申请与身份验证；
- 审批和签发策略；
- 证书部署与更新；
- 到期监控和自动续期；
- 私钥轮换；
- 证书吊销和异常处置；
- CA 密钥轮换与信任链迁移。

CRL 和 OCSP 是常见吊销状态机制，但客户端是否检查、如何检查，取决于运行时和应用配置。不能简单假设“只要证书过期或被吊销，所有 Java 客户端都会自动以相同方式处理”。

##### 实操：检查未来 30 天内是否需要续期

在第 8 或第 9 章的目录中，从应用身份库导出实际配置的叶子证书，再检查指纹和有效期。

```bash
keytool -exportcert -rfc -alias server -keystore server-identity.p12 \
  -storetype PKCS12 -file current-server.pem
openssl x509 -in current-server.pem -noout -subject -issuer -serial -dates -fingerprint -sha256
openssl x509 -in current-server.pem -noout -checkend 2592000
```

`2592000` 是 30 天的秒数。最后一条命令返回 0 表示到期时间晚于检查窗口。返回非零时，先区分文件解析错误和证书即将到期。该检查只涉及这一张证书的到期时间，中间 CA 也需要单独检查。

1. **更新前**记录旧证书序列号和 SHA-256 指纹，保留可回滚的身份库副本。
2. **切换前**在新文件中组装身份库，检查 SAN、用途、证书链和私钥匹配关系。若更换 CA，先让验证端在迁移期信任新旧两条合法路径。
3. **切换后**重新加载密钥材料。第 10 章在启动时加载文件，需要重启服务端。用新连接完成一次 mTLS 请求，并核对实际提供的叶子证书序列号。仅检查磁盘文件无法确认运行中的服务已更新。
4. **收尾**确认所有实例都已切换，再按回滚期限和信任策略处理旧材料。若私钥已经泄露，应按事件响应流程撤销并替换，避免回滚到泄露的身份。

#### 14.4 TLS 协议与算法

- 优先使用 TLS 1.2 / TLS 1.3，并根据业务兼容性逐步淘汰过时协议。
- 不应为了兼容旧系统而无评估地启用弱算法或过时套件。
- 选择 RSA、ECDSA 等密钥算法时，要同时考虑客户端兼容性、证书签名算法、TLS 配置和性能。
- 证书算法、密钥长度和密码套件应遵循组织安全基线及运行时支持策略。

#### 14.5 证书内容最小化与用途隔离

- 为服务端和客户端分别签发合适用途的证书。
- 服务端证书填写准确的 DNS/IP SAN。
- 根 CA 和中间 CA 使用 CA 专用 KU / Basic Constraints。
- 终端证书不要误设置 `keyCertSign`。
- 不要把 CN、OU、O 等文本字段当作完整的身份认证授权机制；应用层仍需进行权限校验。

#### 14.6 mTLS 不等于业务授权

mTLS 可以证明对端持有某张可信证书对应的私钥，但不自动决定它可以访问哪些接口或数据。

应用仍需根据证书身份（例如受控的 Subject、SAN URI、证书指纹映射、注册的客户端 ID）执行：

- 客户端身份映射；
- 角色和权限判断；
- 租户隔离；
- 访问审计；
- 证书轮换期间的身份迁移。

不能仅凭“握手成功”就认为业务授权已经完成。

---

## 第六篇　速查与参考

<a id="ch15"></a>

### 15. 常用命令速查

#### 15.1 Keytool

| 需求 | 命令 |
|---|---|
| 生成密钥对 | `keytool -genkeypair -alias server -keyalg RSA -keysize 2048 -keystore server.p12 -storetype PKCS12` |
| 查看密钥库 | `keytool -list -v -keystore server.p12 -storetype PKCS12` |
| 导出证书 PEM | `keytool -exportcert -rfc -alias server -keystore server.p12 -file server.crt` |
| 生成 CSR | `keytool -certreq -alias server -keystore server.p12 -file server.csr` |
| 导入 CA 证书 | `keytool -importcert -alias root-ca -file ca.crt -keystore trust.p12` |
| 导入 CA 签发的本方证书 | `keytool -importcert -alias server -file server.crt -keystore server.p12` |
| JKS 转 PKCS12 | `keytool -importkeystore -srckeystore old.jks -srcstoretype JKS -destkeystore new.p12 -deststoretype PKCS12` |
| 删除条目 | `keytool -delete -alias server -keystore server.p12` |
| 修改库密码 | `keytool -storepasswd -keystore server.p12` |
| 修改 JKS 条目密码 | `keytool -keypasswd -alias server -keystore server.jks -storetype JKS` |

> 速查命令省略部分密码和格式参数时，应根据实际文件格式补齐。不要把真实密码照搬到命令行明文参数中。

#### 15.2 OpenSSL

| 需求 | 命令 |
|---|---|
| 生成 RSA 私钥 | `openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out server.key` |
| 检查私钥 | `openssl pkey -in server.key -check -noout` |
| 生成 CSR | `openssl req -new -key server.key -out server.csr` |
| 查看 CSR | `openssl req -in server.csr -noout -text -verify` |
| 创建自签名证书 | `openssl req -x509 -new -key ca.key -out ca.crt -days 3650`（实际 CA 还需正确配置 CA 扩展） |
| 查看证书 | `openssl x509 -in server.crt -noout -text` |
| 验证证书链 | `openssl verify -CAfile ca.crt server.crt` |
| 验证服务器用途和域名 | `openssl verify -CAfile ca.crt -purpose sslserver -verify_hostname localhost server.crt` |
| PEM 转 DER | `openssl x509 -in server.crt -outform DER -out server.der` |
| 创建 PKCS12 | `openssl pkcs12 -export -inkey server.key -in server.crt -out server.p12` |
| 查看 PKCS12 | `openssl pkcs12 -in server.p12 -info -noout` |
| 提取证书 | `openssl pkcs12 -in server.p12 -clcerts -nokeys -out extracted-server.crt` |
| 提取私钥（加密输出） | `openssl pkcs12 -in server.p12 -nocerts -out extracted-server.key` |
| 测试 TLS 连接 | `openssl s_client -connect host:443 -servername host -verify_hostname host -verify_return_error -CAfile ca.crt -showcerts` |

---

<a id="ch16"></a>

### 16. 需要牢牢记住的结论

#### 16.1 回到那份订单

| 自测 | 核对答案 |
|---|---|
| 仓库把订单转成 Base64 再发，金额保密了吗？ | 没有。Base64 可直接解码。 |
| 用仓库公钥加密就证明订单来自订单服务吗？ | 没有。收件人公钥允许其他发送方加密。 |
| 两个系统共享 HMAC 密钥，谁能生成标签？ | 双方都能。需要独立验签时可让签名方独占私钥。 |
| 客户端拿到了合法证书，为什么还要验证握手签名？ | 证书可以公开复制，握手签名证明当前对端持有相应私钥，并关联本次握手。 |
| 开启 mTLS 就可以省略订单号去重吗？ | 不可以。合法客户端也可能因为超时重复提交同一订单。 |

#### 16.2 从证书到部署

1. **私钥不等于证书。** 证书通常包含公钥及身份信息，不包含对应私钥。
2. **CSR 不等于证书。** CSR 是申请材料，CA 验证后才会签发证书。
3. **证书签名不等于加密。** CA 用私钥对证书内容签名，验证方用 CA 公钥验证。
4. **KeyStore 和 TrustStore 是用途概念。** Java 中都可以由 `KeyStore` API 加载；文件格式可以相同。
5. **JKS 和 PKCS12 是容器格式；PEM 和 DER 是编码/封装形式。** `.crt`、`.cer`、`.key` 等扩展名并不能可靠说明文件内部格式。
6. **Keytool 不只是生成证书，也可以生成 CSR、导入证书、构建证书链和对 CSR 签名。** 但它不是完整的生产 CA 管理系统。
7. **OpenSSL 能处理密钥、CSR、证书、PKCS12 和 TLS 调试。** 简化签发命令不等于完整 CA 生命周期管理。
8. **现代 TLS 主机名校验要看 SAN。** 只写 CN 不足以保证域名/IP 校验成功。
9. **mTLS 双方都要配置身份密钥库和对端信任库。** 客户端证书不是简单“导入服务端 keystore”就结束。
10. **TLS 1.2/1.3 的握手机制不同。** 现代 ECDHE/TLS 1.3 不能用“RSA 公钥加密预主密钥”概括。
11. **握手成功不等于业务授权成功。** mTLS 负责通道身份认证，应用仍需执行授权。
12. **排错应先定位证书链、SAN、用途、密钥库、信任库和协议协商。** 不要通过信任所有证书或关闭主机名校验来掩盖问题。

---

<a id="ch17"></a>

### 17. 参考资料

以下资料用于核对命令参数、Java JSSE 行为和协议原理：

1. Oracle JDK 17 `keytool` 官方文档：<https://docs.oracle.com/en/java/javase/17/docs/specs/man/keytool.html>
2. Oracle Java 17 JCA 参考指南（PKCS12 默认类型等）：<https://docs.oracle.com/en/java/javase/17/security/java-cryptography-architecture-jca-reference-guide.html>
3. Oracle JSSE 参考指南：<https://docs.oracle.com/en/java/javase/25/security/java-secure-socket-extension-jsse-reference-guide.html>
4. OpenSSL 3.5 `openssl req`：<https://docs.openssl.org/3.5/man1/openssl-req/>
5. OpenSSL 3.5 `openssl x509`：<https://docs.openssl.org/3.5/man1/openssl-x509/>
6. OpenSSL 3.5 `openssl pkcs12`：<https://docs.openssl.org/3.5/man1/openssl-pkcs12/>
7. RFC 5280：Internet X.509 Public Key Infrastructure Certificate and CRL Profile：<https://www.rfc-editor.org/rfc/rfc5280>
8. RFC 8446：The Transport Layer Security (TLS) Protocol Version 1.3：<https://www.rfc-editor.org/rfc/rfc8446>
9. [OpenSSL s_client 的验证行为与调试选项](https://docs.openssl.org/3.5/man1/openssl-s_client/)
10. [OpenSSL 路径构建、用途、DNS 和 IP 验证](https://docs.openssl.org/3.5/man1/openssl-verification-options/)
11. [RFC 9525 服务身份验证](https://www.rfc-editor.org/rfc/rfc9525.html)
12. [JDK 17 SSLParameters 与端点身份校验](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/javax/net/ssl/SSLParameters.html)
13. [OpenSSL pkey 的公钥输出选项](https://docs.openssl.org/3.5/man1/openssl-pkey/)
14. [JDK 17 Cipher 的 AEAD 与 GCM 使用说明](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/javax/crypto/Cipher.html)
15. [JDK 17 Mac 与 HMAC](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/javax/crypto/Mac.html)
16. [OpenSSL dgst 摘要、签名和验签](https://docs.openssl.org/3.5/man1/openssl-dgst/)
17. [OpenSSL pkeyutl 公钥操作与 OAEP 参数](https://docs.openssl.org/3.5/man1/openssl-pkeyutl/)
18. [RFC 5246 §7.4 TLS 1.2 握手消息](https://www.rfc-editor.org/rfc/rfc5246#section-7.4)
19. [RFC 8446 §7.1 TLS 1.3 密钥派生](https://www.rfc-editor.org/rfc/rfc8446#section-7.1)
20. [RFC 8422 §5 TLS 1.2 椭圆曲线握手消息](https://www.rfc-editor.org/rfc/rfc8422#section-5)
21. [RFC 7627 扩展主秘密](https://www.rfc-editor.org/rfc/rfc7627)
22. [RFC 5288 §3 TLS 1.2 AES-GCM 记录格式](https://www.rfc-editor.org/rfc/rfc5288#section-3)
23. [RFC 8446 §4.4 TLS 1.3 认证消息](https://www.rfc-editor.org/rfc/rfc8446#section-4.4)
24. [RFC 8446 §5 TLS 1.3 记录保护](https://www.rfc-editor.org/rfc/rfc8446#section-5)
25. [RFC 5077 TLS 1.2 会话票据流程](https://www.rfc-editor.org/rfc/rfc5077)
26. [Wireshark TLS 显示过滤字段](https://www.wireshark.org/docs/dfref/t/tls.html)
