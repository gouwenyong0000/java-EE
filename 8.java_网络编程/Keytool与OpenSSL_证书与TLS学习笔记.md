# Keytool 与 OpenSSL：证书、密钥管理与 TLS 实战笔记

> 本文围绕 Java 开发、服务端部署和双向 TLS（mTLS）整理。内容分为原理、工具、实操、Java 配置、排错和安全规范。命令以 JDK 17+、OpenSSL 3.x 为主要参考；较旧版本在参数支持和默认行为上可能不同。
>
> **核心结论：** Keytool 是 Java 密钥库和证书管理工具；OpenSSL 是跨平台密码学与 PKI 工具集。二者不是互斥关系：常见做法是用 OpenSSL 创建/签发证书，再用 Keytool 将证书链和私钥组织成 Java 可用的 PKCS#12 密钥库。
>
> **学习时重点掌握三个知识链条：**
>
> 1. **PKI 信任链：** 私钥 → 公钥 → CSR → CA 签发 → 证书链验证。
> 2. **Java TLS：** KeyStore → KeyManager / TrustManager → SSLContext → SSLSocket。
> 3. **TLS 通信：** 身份认证 → 密钥协商 → 会话密钥 → 对称加密通信。

---

## 目录

1. [全局认识：Keytool、OpenSSL 与 PKI](#1-全局认识keytoolopenssl-与-pki)
2. [基础原理：密钥、证书、CA 与信任链](#2-基础原理密钥证书ca-与信任链)
3. [X.509 证书结构与关键扩展](#3-x509-证书结构与关键扩展)
4. [常见文件格式与容器](#4-常见文件格式与容器)
5. [TLS 与双向 TLS 原理](#5-tls-与双向-tls-原理)
6. [Keytool 使用手册](#6-keytool-使用手册)
7. [OpenSSL 使用手册](#7-openssl-使用手册)
8. [实战一：使用 OpenSSL 创建私有 CA 并签发证书](#8-实战一使用-openssl-创建私有-ca-并签发证书)
9. [实战二：使用 Keytool 创建 Java 双向 TLS 证书](#9-实战二使用-keytool-创建-java-双向-tls-证书)
10. [Java JSSE 双向 TLS 示例](#10-java-jsse-双向-tls-示例)
11. [Spring Boot、Nginx 与 Apache 配置](#11-spring-bootnginx-与-apache-配置)
12. [Keytool 与 OpenSSL 互操作](#12-keytool-与-openssl-互操作)
13. [常见错误与排查路径](#13-常见错误与排查路径)
14. [安全规范与生产环境建议](#14-安全规范与生产环境建议)
15. [常用命令速查](#15-常用命令速查)
16. [需要牢牢记住的结论](#16-需要牢牢记住的结论)
17. [参考资料](#17-参考资料)

---

# 1. 全局认识：Keytool、OpenSSL 与 PKI

## 1.1 两个工具的定位

| 维度 | Keytool | OpenSSL |
|---|---|---|
| 所属生态 | JDK 自带的密钥和证书管理命令行工具 | 跨平台密码学、证书和 TLS 工具集及开发库 |
| 核心职责 | 管理 Java `KeyStore` 中的密钥条目、证书和证书链 | 生成密钥、创建 CSR、签发/检查证书、验证证书链、格式转换、测试 TLS 连接等 |
| 常见格式 | JKS、PKCS12 | PEM、DER、PKCS12，以及多种密钥编码格式 |
| 典型使用场景 | Java 服务端身份密钥库、客户端密钥库、信任库 | 私有 CA、Nginx 证书、证书签发与验证、密钥格式转换、TLS 连通性诊断 |
| 私钥处理 | 可生成、保存、导入和使用私钥；不提供通用的私钥 PEM 直接导出命令 | 可生成、读取、转换和导出私钥；必须谨慎保护导出文件 |
| CA 能力 | `-gencert` 可以对 CSR 签名，适合简单实验和证书链演示 | 提供较完整的证书操作能力；`openssl ca` 可维护 CA 数据库、序列号和吊销信息 |

**不要把工具定位理解成“Keytool 不能签发证书”。** Keytool 可以通过 `-gencert` 对 CSR 签名，但它不是完整的 CA 运营系统，不适合单独承担生产 CA 的生命周期管理。

## 1.2 什么时候用哪个工具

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

## 1.3 先区分三个层次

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

# 2. 基础原理：密钥、证书、CA 与信任链

## 2.1 公钥与私钥

非对称密码算法会形成一对数学上相关的密钥：

- **私钥（Private Key）**：由密钥所有者保管，不应随意外发。
- **公钥（Public Key）**：可以公开分发，通常放在数字证书中。

常见用途包括：

| 机制 | 私钥作用 | 公钥作用 | 主要解决的问题 |
|---|---|---|---|
| 数字签名 | 对数据摘要执行签名 | 验证签名 | 数据完整性、签名者持有对应私钥的证明 |
| RSA 旧式密钥传输 | 解密由公钥加密的密钥材料 | 加密密钥材料 | 传统 RSA 密钥交换场景中的密钥传输 |
| ECDHE / DH 密钥协商 | 使用本方临时私密参数参与协商 | 交换临时公有参数 | 双方协商共享秘密，通常提供前向保密 |

需要注意：**数字签名不是“私钥加密、公钥解密”的通用表述。** 现代签名算法有各自的数学定义，正确理解应是“私钥生成签名，公钥验证签名”。

## 2.2 数字证书是什么

数字证书（通常指 X.509 证书）可以理解为一份由签发者数字签名的身份声明，核心内容包括：

- 证书主体（Subject）：证书代表谁，例如服务域名或组织。
- 证书公钥（Subject Public Key）：主体对应的公钥。
- 证书颁发者（Issuer）：谁签发了证书。
- 序列号（Serial Number）：由签发者分配，用于标识证书。
- 有效期（Validity）：证书允许使用的起止时间。
- 签名算法与签名值：用于验证证书内容是否被签发者认可。
- X.509 扩展：例如 SAN、Key Usage、Extended Key Usage、Basic Constraints。

证书通常**不包含主体私钥**。服务器证书公开给客户端，私钥留在服务器一侧。

## 2.3 CA 是什么

CA（Certificate Authority，证书颁发机构）负责依据一定的身份验证和签发策略，为主体的公钥签发证书。

典型过程：

1. 申请方本地生成密钥对。
2. 申请方使用私钥对应的公钥生成 CSR。
3. 申请方把 CSR 提交给 CA。
4. CA 验证申请主体及申请内容，并决定是否签发。
5. CA 使用自己的 CA 私钥对证书内容签名，生成证书。
6. 申请方取得证书，并与自己的私钥配合使用。

关键点：**申请方通常不需要把自己的私钥交给 CA。** CSR 中携带的是公钥及申请信息，并由申请方使用对应私钥对 CSR 内容签名，以证明其持有该私钥。

## 2.4 CSR 是什么

CSR（Certificate Signing Request，证书签名请求）通常遵循 PKCS#10 格式，包含：

- 申请主体信息（Subject）；
- 申请公钥（Subject Public Key）；
- 可选的扩展请求，例如 SAN；
- 使用对应私钥生成的 CSR 自签名。

CSR **不是证书**，也不代表 CA 已经信任申请方。

CA 可以接受、修改或忽略 CSR 中请求的扩展。不能假定“CSR 里写了 SAN，签发出来的证书就一定有 SAN”。签发策略必须显式配置。

## 2.5 证书链与信任链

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

## 2.6 自签名证书与 CA 签发证书

| 类型 | 含义 | 默认是否被任意客户端信任 |
|---|---|---|
| 自签名终端证书 | 证书由其自身对应的私钥签名 | 否，需要客户端显式信任或采用其他信任机制 |
| 自签名根 CA 证书 | CA 根证书由自身私钥签名 | 否，必须通过安全渠道预先安装为信任锚 |
| CA 签发的终端证书 | 终端证书由受信 CA 或其下级 CA 签名 | 取决于验证方是否信任该 CA 链，以及名称、有效期和用途是否符合要求 |

“自签名”只说明签名者和证书主体相同，不代表证书天然可信。

## 2.7 Keystore 与 Truststore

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

# 3. X.509 证书结构与关键扩展

## 3.1 Subject Distinguished Name（DN）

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

## 3.2 SAN：Subject Alternative Name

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
- 只设置 `CN=localhost`，但没有 `SAN=DNS:localhost`，现代客户端可能仍然拒绝连接。

## 3.3 Basic Constraints（基本约束）

用于说明证书主体是否为 CA，以及证书链路径长度约束。

| 配置 | 意义 |
|---|---|
| `CA:TRUE` | 证书可作为 CA 证书使用（仍须满足其他约束） |
| `CA:FALSE` | 终端证书，不用于签发其他证书 |
| `pathlen:0` | 该 CA 路径下不允许再出现下级 CA；可以签发终端证书 |

根 CA 通常需要 `Basic Constraints: critical, CA:TRUE`。终端证书应明确为 `CA:FALSE`，或者按适用标准省略该扩展。

## 3.4 Key Usage（KU）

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

## 3.5 Extended Key Usage（EKU）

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

## 3.6 证书的签名到底保护什么

证书签名不是把整个证书“加密”。CA 对证书中的待签名部分（TBSCertificate）计算摘要，再使用 CA 私钥生成数字签名。验证方使用 CA 公钥验证签名。

因此：

- 签名用于证明证书内容没有被篡改，并验证其签发来源；
- 证书本身通常是公开信息，不靠加密来保密；
- 证书中的公钥属于证书主体，签发者的公钥用于验证证书签名，两者角色不同。

---

# 4. 常见文件格式与容器

## 4.1 文件扩展名对照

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

## 4.2 PEM 与 DER 的区别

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

## 4.3 JKS 与 PKCS12

| 对比项 | JKS | PKCS12 |
|---|---|---|
| 标准化 | Java 生态历史格式 | 标准化、跨平台容器 |
| Java 支持 | 支持 | 支持 |
| OpenSSL 互操作 | 通常需要先转为 PKCS12 | 原生支持 |
| 典型用途 | 旧 Java 项目兼容 | 新项目、跨平台交换 |

从 **JDK 9 开始，PKCS12 成为默认密钥库类型**；JKS 仍可显式使用。不要再把“Keytool 默认就是 JKS”当成普遍结论。具体工具也可以通过 `-storetype` 显式指定格式。

## 4.4 文件名和内容不是一一对应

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
openssl pkey -in server.key -noout -text
keytool -list -v -keystore server.p12 -storetype PKCS12
```

---

# 5. TLS 与双向 TLS 原理

## 5.1 TLS 要解决什么问题

TLS 为应用层通信提供安全保护，核心目标包括：

1. **机密性**：通信内容不被旁路观察者直接读取。
2. **完整性**：通信内容被篡改时能够检测出来。
3. **身份认证**：通常由客户端验证服务器身份；mTLS 中服务器也验证客户端身份。

TLS 不是“证书加密传输”的简单过程。证书主要用于身份认证和公钥/签名密钥绑定；实际业务数据通常通过协商得到的对称流量密钥保护。

## 5.2 TLS 1.2 与 TLS 1.3 握手不能混为一谈

原始的“五步握手”描述把某些旧式 RSA 密钥交换场景泛化了。现代 TLS 需要区分协议版本和密钥交换方式。

### TLS 1.2（以常见 ECDHE + 证书认证为例）

可概括为：

1. ClientHello：客户端发送支持的 TLS 版本、密码套件、随机数以及密钥交换相关扩展。
2. ServerHello：服务器选择协议参数，并发送自己的随机数和 ECDHE 参数。
3. 服务器发送证书链，并通过握手签名证明其持有对应私钥。
4. 双方使用 ECDHE 临时密钥材料独立计算共享秘密。
5. 双方根据共享秘密、随机数和握手上下文派生对称密钥，并通过 Finished 消息确认握手完整性。
6. 后续应用数据由协商出的对称密钥保护。

**此流程不是“客户端生成预主密钥，再用服务器 RSA 公钥加密发送”。** 那种描述是旧式 RSA 密钥交换的特定流程；ECDHE 中双方通过临时密钥协商共享秘密，服务器证书私钥主要用于签名认证。

### TLS 1.3（简化视角）

典型完整握手可概括为：

```text
Client                                              Server
  |                                                   |
  | -------- ClientHello + key_share --------------> |
  |                                                   |
  | <------- ServerHello + key_share --------------- |
  | <------- EncryptedExtensions -------------------- |
  | <------- Certificate ---------------------------- |
  | <------- CertificateVerify ---------------------- |
  | <------- Finished ------------------------------- |
  |                                                   |
  | -------- Finished ------------------------------> |
  |                                                   |
  | <========== 加密应用数据双向传输 ================> |
```

理解重点：

- 双方通过 `key_share` 等机制协商密钥材料；
- `Certificate` 携带证书链；
- `CertificateVerify` 使用证书对应的私钥对握手上下文签名，证明持有私钥；
- `Finished` 用于验证握手过程的完整性并确认密钥；
- TLS 1.3 不再使用传统 RSA 密钥传输套件。

实际握手还受到会话恢复、PSK、HelloRetryRequest、客户端认证、扩展协商等因素影响，上图是便于理解的典型流程，不是所有连接的完整逐消息清单。

## 5.3 证书验证不等于只验证 CA 签名

客户端验证服务器证书时，通常需要综合检查：

1. **信任链**：能否构建到本地信任锚。
2. **签名**：各级证书签名是否有效。
3. **有效期**：当前时间是否处于证书有效期内。
4. **主机名**：访问域名/IP 是否与 SAN 匹配。
5. **用途**：Key Usage / Extended Key Usage 是否允许当前用途。
6. **算法策略**：密钥长度、签名算法等是否符合本地安全策略。
7. **吊销状态**：在配置并启用相应机制时，检查 CRL / OCSP 等状态。

证书签名合法，不代表它一定适用于当前服务器名或当前 TLS 用途。

## 5.4 对称加密为什么用于业务数据

非对称密码算法适合身份认证和密钥协商，但在大量数据加密场景中通常成本更高。TLS 握手完成后，会派生对称流量密钥，以 AEAD 算法（例如 AES-GCM 或 ChaCha20-Poly1305）保护应用数据。

可记为：

```text
非对称密码 / 数字签名：身份认证、密钥协商
                    ↓
             派生会话流量密钥
                    ↓
对称 AEAD 加密：高效保护大量业务数据
```

## 5.5 前向保密（Forward Secrecy）

使用临时 ECDHE/DHE 密钥协商时，即使服务器长期私钥未来泄露，攻击者通常也不能仅凭该长期私钥还原此前已经完成的会话密钥。这就是前向保密的重要价值。

因此，不应把“服务器证书公钥加密预主密钥”当成现代 TLS 的普遍原理。

## 5.6 单向 TLS 与双向 TLS（mTLS）

### 单向 TLS

```text
客户端                         服务端
  | ---- ClientHello ----------> |
  | <--- 服务端证书链 ----------- |
  | ---- 验证服务端身份 -------- |
  | <==== 建立加密通道 =========> |
```

客户端验证服务端；服务端通常不通过客户端证书认证客户端身份。

### 双向 TLS

```text
客户端                         服务端
  | ---- ClientHello ----------> |
  | <--- 服务端证书链 ----------- |
  | ---- 验证服务端身份 -------- |
  | <--- 请求客户端证书 -------- |
  | ---- 客户端证书链 ----------> |
  | ---- 客户端 CertificateVerify |
  | <--- 服务端验证客户端身份 --- |
  | <==== 建立双向认证通道 =====> |
```

mTLS 的核心是：

- 客户端信任服务端证书链；
- 服务端信任客户端证书链；
- 双方分别证明持有各自证书对应的私钥。

**mTLS 不是只把客户端证书导入服务端 keystore。** 双方都需要正确配置身份密钥材料和对端信任材料。

---

# 6. Keytool 使用手册

## 6.1 Keytool 常用命令总览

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
| `-keypasswd` | 修改密钥条目密码 |
| `-changealias` | 修改条目别名 |
| `-printcert` | 查看独立证书内容 |
| `-printcertreq` | 查看 CSR 内容 |

## 6.2 生成密钥对和自签名证书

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

## 6.3 查看密钥库内容

```bash
keytool -list -v -keystore server.p12 -storetype PKCS12
```

常见条目类型：

| 条目类型 | 含义 | 是否包含私钥 |
|---|---|---|
| `PrivateKeyEntry` | 私钥条目，通常带有对应证书链 | 是 |
| `trustedCertEntry` | 受信任证书条目 | 否 |

生产排查时尤其要确认：服务端身份别名是不是 `PrivateKeyEntry`，而不是只有一个 `trustedCertEntry`。

## 6.4 导出公钥证书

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

## 6.5 生成 CSR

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

## 6.6 导入 CA 证书或可信证书

```bash
keytool -importcert \
  -alias root-ca \
  -file root-ca.crt \
  -keystore truststore.p12 \
  -storetype PKCS12
```

含义：将 CA 证书作为受信任证书条目导入信任库。导入前应通过可信渠道确认 CA 证书指纹，不能对未知证书盲目输入信任。

## 6.7 导入 CA 签发的个人证书

当密钥库中已经存在某个别名的 `PrivateKeyEntry`，并且该别名曾用于生成 CSR 时，应把 CA 返回的证书导入到**同一个别名**：

```bash
keytool -importcert \
  -alias server \
  -file server.crt \
  -keystore server.p12 \
  -storetype PKCS12
```

如果密钥库中已有可用的 CA/中间证书，Keytool 可以据此构建证书链，并将签发证书关联回原私钥条目。

不要把上述操作误认为“导入一张 `.crt` 就能恢复私钥”。私钥必须仍存在于原来的密钥库或其他安全存储中。

## 6.8 删除条目

```bash
keytool -delete \
  -alias old-server \
  -keystore server.p12 \
  -storetype PKCS12
```

## 6.9 修改密钥库密码和条目密码

修改密钥库密码：

```bash
keytool -storepasswd -keystore server.p12 -storetype PKCS12
```

修改私钥条目密码：

```bash
keytool -keypasswd -alias server -keystore server.p12 -storetype PKCS12
```

密钥库密码和私钥条目密码在概念上可以不同；具体格式和 provider 对 PKCS12 密码组合的兼容行为需结合 JDK 版本测试。跨工具交换时，使用一致且兼容的密码策略通常更省事。

## 6.10 JKS 转 PKCS12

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

## 6.11 Keytool 的 `-ext` 常见扩展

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

# 7. OpenSSL 使用手册

## 7.1 OpenSSL 常用子命令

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

## 7.2 生成 RSA 私钥

推荐使用较通用的 `genpkey`：

```bash
openssl genpkey \
  -algorithm RSA \
  -pkeyopt rsa_keygen_bits:3072 \
  -out ca.key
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

## 7.3 生成 CSR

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

## 7.4 创建自签名根 CA 证书

实验环境可使用如下命令直接生成自签名根证书：

```bash
openssl genpkey \
  -algorithm RSA \
  -pkeyopt rsa_keygen_bits:3072 \
  -out ca.key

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

## 7.5 CA 签发服务器证书

### 步骤一：生成服务器私钥

```bash
openssl genpkey \
  -algorithm RSA \
  -pkeyopt rsa_keygen_bits:2048 \
  -out server.key
```

### 步骤二：生成 CSR

```bash
openssl req -new \
  -key server.key \
  -out server.csr \
  -subj "/CN=localhost/O=Example/C=SG" \
  -addext "subjectAltName=DNS:localhost,IP:127.0.0.1"
```

### 步骤三：准备服务器证书扩展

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

### 步骤四：由 CA 签发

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

## 7.6 CA 签发客户端证书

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

## 7.7 查看证书、密钥和 CSR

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

查看私钥：

```bash
openssl pkey -in server.key -noout -text
```

查看 CSR：

```bash
openssl req -in server.csr -noout -text -verify
```

## 7.8 验证证书链和用途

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

## 7.9 PEM 与 DER 转换

PEM 转 DER：

```bash
openssl x509 -in server.crt -outform DER -out server.der
```

DER 转 PEM：

```bash
openssl x509 -inform DER -in server.der -out server.pem
```

以上示例针对 X.509 证书。私钥、CSR 等对象应使用对应的 OpenSSL 子命令处理，不能把证书转换命令直接套用于所有文件。

## 7.10 PKCS12 创建与解析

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

## 7.11 使用 s_client 测试 TLS 服务

检查服务器证书链和主机名：

```bash
openssl s_client \
  -connect localhost:8443 \
  -servername localhost \
  -CAfile ca.crt \
  -verify_return_error \
  -verify_hostname localhost
```

测试 mTLS 时提供客户端证书和私钥：

```bash
openssl s_client \
  -connect localhost:8443 \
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

# 8. 实战一：使用 OpenSSL 创建私有 CA 并签发证书

本节把前面的命令串成完整实验。实验目标：创建一套私有 CA，分别签发服务端和客户端证书，用于本地 mTLS 测试。

## 8.1 文件规划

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

## 8.2 执行流程

```text
创建根 CA 私钥
      ↓
生成根 CA 自签名证书
      ↓
生成 server.key / server.csr
      ↓
CA 签发 server.crt（serverAuth + SAN）
      ↓
生成 client.key / client.csr
      ↓
CA 签发 client.crt（clientAuth）
      ↓
分别打包成 PKCS12，供 Java 使用
```

## 8.3 打包服务端身份密钥库

```bash
openssl pkcs12 -export \
  -inkey server.key \
  -in server.crt \
  -certfile ca.crt \
  -name server \
  -out server-identity.p12
```

## 8.4 打包客户端身份密钥库

```bash
openssl pkcs12 -export \
  -inkey client.key \
  -in client.crt \
  -certfile ca.crt \
  -name client \
  -out client-identity.p12
```

## 8.5 创建双方信任库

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

## 8.6 验证证书用途

```bash
openssl verify -CAfile ca.crt -purpose sslserver -verify_hostname localhost server.crt
openssl verify -CAfile ca.crt -purpose sslclient client.crt
```

两条验证均应成功后，再进入 Java TLS 程序测试。

## 8.7 关于该实验的边界

这里使用 `openssl x509 -req -CAcreateserial` 直接签发，目的是演示证书签发原理。它不等于完整 CA 运维流程：没有维护完整的签发数据库、吊销数据库、审批策略和审计流程。生产 CA 应使用具有明确生命周期管理能力的方案，并将根 CA 私钥离线保护。

---

# 9. 实战二：使用 Keytool 创建 Java 双向 TLS 证书

本节使用 Keytool 完成一个简化私有 CA 实验。重点是理解：CA 私钥用于签发；服务端和客户端各自保留自己的私钥；双方导入对方信任的 CA 证书。

## 9.1 创建根 CA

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

## 9.2 创建服务端密钥对与 CSR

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

## 9.3 使用根 CA 签发服务端证书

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

## 9.4 把根证书和签发证书导回服务端密钥库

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

## 9.5 创建客户端密钥对与 CSR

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

## 9.6 使用根 CA 签发客户端证书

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

## 9.7 创建双方 Truststore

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

## 9.8 最终文件关系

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

# 10. Java JSSE 双向 TLS 示例

## 10.1 Java TLS 的关键类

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

## 10.2 通用 SSLContext 创建方法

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

## 10.3 Java 服务端：要求客户端证书

```java
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.cert.Certificate;

public class MutualTlsServer {

    public static void main(String[] args) throws Exception {
        char[] identityPassword = System.getenv("SERVER_KEYSTORE_PASSWORD").toCharArray();
        char[] trustPassword = System.getenv("SERVER_TRUSTSTORE_PASSWORD").toCharArray();

        SSLContext sslContext = TlsContexts.create(
                Path.of("server-identity.p12"),
                identityPassword,
                identityPassword,
                Path.of("server-trust.p12"),
                trustPassword);

        try (SSLServerSocket serverSocket = (SSLServerSocket)
                sslContext.getServerSocketFactory().createServerSocket(8443)) {

            serverSocket.setNeedClientAuth(true);
            serverSocket.setEnabledProtocols(new String[]{"TLSv1.3", "TLSv1.2"});

            System.out.println("mTLS server listening on 8443");

            while (true) {
                try (SSLSocket socket = (SSLSocket) serverSocket.accept()) {
                    socket.startHandshake();

                    Certificate[] peerCertificates = socket.getSession().getPeerCertificates();
                    System.out.println("Authenticated client certificate: "
                            + peerCertificates[0].toString());

                    BufferedWriter writer = new BufferedWriter(
                            new OutputStreamWriter(
                                    socket.getOutputStream(), StandardCharsets.UTF_8));
                    writer.write("Hello Mutual TLS Client\n");
                    writer.flush();
                }
            }
        }
    }
}
```

关键点：

- `setNeedClientAuth(true)`：服务端要求客户端必须提交有效证书；客户端没有证书或证书校验失败时，握手不能正常完成。
- 服务端 TrustManager 必须信任签发客户端证书的 CA。
- 示例为便于说明使用单线程 accept 循环；生产服务应考虑线程池/异步 IO、超时、连接数限制、日志、优雅关闭等。
- 服务端证书的 SAN 必须包含客户端实际访问的 DNS 名称或 IP。

## 10.4 Java 客户端：提供证书并验证服务端主机名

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
        char[] identityPassword = System.getenv("CLIENT_KEYSTORE_PASSWORD").toCharArray();
        char[] trustPassword = System.getenv("CLIENT_TRUSTSTORE_PASSWORD").toCharArray();

        SSLContext sslContext = TlsContexts.create(
                Path.of("client-identity.p12"),
                identityPassword,
                identityPassword,
                Path.of("client-trust.p12"),
                trustPassword);

        try (SSLSocket socket = (SSLSocket) sslContext.getSocketFactory()
                .createSocket("localhost", 8443)) {

            socket.setEnabledProtocols(new String[]{"TLSv1.3", "TLSv1.2"});

            // 对原始 SSLSocket 显式开启 HTTPS 主机名校验。
            SSLParameters parameters = socket.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            socket.setSSLParameters(parameters);

            socket.startHandshake();

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
                System.out.println(reader.readLine());
            }
        }
    }
}
```

客户端关键点：

- 客户端 KeyManager 提供客户端证书和私钥。
- 客户端 TrustManager 验证服务端证书链。
- `setEndpointIdentificationAlgorithm("HTTPS")` 用于启用 HTTPS 规则下的主机名校验。仅使用原始 `SSLSocket` 建立连接时，不应想当然地认为主机名校验一定已自动开启。
- 示例使用 `localhost` 连接，因此服务器证书必须包含 `DNS:localhost` SAN。
- 生产代码还应设置连接超时、读取超时，并对异常和资源关闭进行更完整处理。

## 10.5 常见 Java TLS 系统属性

在使用 JSSE 默认 SSLContext 时，可以通过系统属性指定默认密钥库和信任库，例如：

```bash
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

---

# 11. Spring Boot、Nginx 与 Apache 配置

## 11.1 Spring Boot 单向 TLS

使用 PKCS12 密钥库的常见配置示例：

```properties
server.port=8443
server.ssl.enabled=true
server.ssl.key-store=classpath:server-identity.p12
server.ssl.key-store-type=PKCS12
server.ssl.key-store-password=${TLS_KEYSTORE_PASSWORD}
server.ssl.key-alias=server
```

## 11.2 Spring Boot 双向 TLS

```properties
server.port=8443
server.ssl.enabled=true

# 服务端身份密钥库
server.ssl.key-store=classpath:server-identity.p12
server.ssl.key-store-type=PKCS12
server.ssl.key-store-password=${TLS_KEYSTORE_PASSWORD}
server.ssl.key-alias=server

# 用于验证客户端证书的信任库
server.ssl.trust-store=classpath:server-trust.p12
server.ssl.trust-store-type=PKCS12
server.ssl.trust-store-password=${TLS_TRUSTSTORE_PASSWORD}

# none：不要求客户端证书
# want：请求客户端证书，但允许客户端不提供
# need：必须提供有效客户端证书
server.ssl.client-auth=need
```

注意：Spring Boot 的属性名称和支持能力应以项目实际 Spring Boot 版本的配置元数据/参考文档为准。客户端一侧还需要配置其身份密钥库和服务端信任库。

## 11.3 Nginx 单向 TLS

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

## 11.4 Nginx 双向 TLS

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

## 11.5 Apache 基本 TLS 配置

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

# 12. Keytool 与 OpenSSL 互操作

## 12.1 JKS 转 PKCS12

```bash
keytool -importkeystore \
  -srckeystore server.jks \
  -srcstoretype JKS \
  -destkeystore server.p12 \
  -deststoretype PKCS12
```

## 12.2 PKCS12 提取私钥和证书

提取证书：

```bash
openssl pkcs12 -in server.p12 -clcerts -nokeys -out server.crt
```

提取加密私钥：

```bash
openssl pkcs12 -in server.p12 -nocerts -out server.key
```

只有在受控环境确实需要时才使用 `-noenc` 输出未加密私钥。

## 12.3 PEM 证书导入 Java Truststore

如果 PEM 文件只包含证书，可以导入：

```bash
keytool -importcert \
  -alias server-ca \
  -file ca.crt \
  -keystore truststore.p12 \
  -storetype PKCS12
```

导入后它通常是 `trustedCertEntry`，不包含私钥。

## 12.4 PEM 私钥与证书组合为 PKCS12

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

## 12.5 一个必须牢记的区别

```text
证书文件导入（importcert）
        ↓
通常得到 trustedCertEntry
        ↓
只有证书，没有私钥

PKCS12 密钥库导入（importkeystore）
        ↓
可以迁移 PrivateKeyEntry 和证书链
        ↓
前提是源容器确实包含私钥并且密码正确
```

原笔记中“PEM → JKS”需要特别限定：如果 PEM 只包含证书，`keytool -importcert` 只能导入证书，不能凭空生成或导入私钥。若 PEM 同时包含私钥和证书，应先通过 OpenSSL 打包成 PKCS12，再通过 `keytool -importkeystore` 导入 Java 密钥库。

---

# 13. 常见错误与排查路径

## 13.1 错误现象速查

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

## 13.2 推荐排错顺序

遇到 TLS 握手失败，不要直接关闭证书验证。按以下顺序定位：

### 第一步：确认文件本身是否正确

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

### 第二步：确认私钥与证书是否匹配

可将私钥与证书的公钥分别导出为 DER，再比较摘要：

```bash
openssl pkey -in server.key -pubout -outform DER | openssl dgst -sha256
openssl x509 -in server.crt -pubkey -noout \
  | openssl pkey -pubin -outform DER \
  | openssl dgst -sha256
```

两边摘要应相同。该方法适用于 RSA/EC 等常见密钥类型。

### 第三步：验证证书链和用途

```bash
openssl verify -CAfile ca.crt -purpose sslserver -verify_hostname localhost server.crt
openssl verify -CAfile ca.crt -purpose sslclient client.crt
```

### 第四步：确认应用加载了正确密钥库

Java 中重点检查：

- `KeyStore` 实际加载的路径、格式和密码；
- KeyManager 使用的是身份密钥库，而不是只有 CA 证书的 Truststore；
- TrustManager 使用的是正确对端 CA；
- 别名是否对应 `PrivateKeyEntry`；
- 程序是否真的使用了预期的 `SSLContext`。

### 第五步：检查主机名和 mTLS 配置

- 客户端实际访问的域名/IP 是否匹配服务器证书 SAN；
- 服务端是否设置 `need` / `setNeedClientAuth(true)`；
- 客户端是否提供了客户端证书；
- 服务端 Truststore 是否信任客户端证书签发链；
- 客户端 Truststore 是否信任服务端证书签发链。

### 第六步：查看握手日志

OpenSSL：

```bash
openssl s_client -connect localhost:8443 -servername localhost -showcerts
```

Java：

```bash
-Djavax.net.debug=ssl,handshake,trustmanager
```

JSSE 调试信息可能包含证书和连接细节，生产环境应限制日志访问，并避免长期打开高详细度日志。

## 13.3 不建议的“解决方法”

以下做法可能暂时让程序连上，但会破坏安全目标：

- 信任所有证书（Trust All）；
- 关闭主机名校验；
- 关闭证书链校验；
- 为消除报错而启用过时 TLS 版本或弱密码套件；
- 把服务端证书私钥复制到客户端，或把 CA 私钥分发给业务系统。

正确方式是定位证书链、SAN、用途、密钥库、信任库和协议协商中的具体问题。

---

# 14. 安全规范与生产环境建议

## 14.1 私钥保护

1. 私钥不能提交到 Git 仓库、公开制品库或普通日志中。
2. 限制密钥文件权限，避免所有用户可读。
3. 使用密钥管理服务、HSM、操作系统安全存储或受控 Secret 管理机制保存生产密钥。
4. 避免使用未加密私钥文件；如临时导出，确保权限限制和及时清理。
5. 根 CA 私钥应离线或以更严格的方式保护，不应放入普通业务容器。

## 14.2 CA 分层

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

## 14.3 证书生命周期

证书不是生成一次就永久有效。需要设计：

- 证书申请与身份验证；
- 审批和签发策略；
- 证书部署与更新；
- 到期监控和自动续期；
- 私钥轮换；
- 证书吊销和异常处置；
- CA 密钥轮换与信任链迁移。

CRL 和 OCSP 是常见吊销状态机制，但客户端是否检查、如何检查，取决于运行时和应用配置。不能简单假设“只要证书过期或被吊销，所有 Java 客户端都会自动以相同方式处理”。

## 14.4 TLS 协议与算法

- 优先使用 TLS 1.2 / TLS 1.3，并根据业务兼容性逐步淘汰过时协议。
- 不应为了兼容旧系统而无评估地启用弱算法或过时套件。
- 选择 RSA、ECDSA 等密钥算法时，要同时考虑客户端兼容性、证书签名算法、TLS 配置和性能。
- 证书算法、密钥长度和密码套件应遵循组织安全基线及运行时支持策略。

## 14.5 证书内容最小化与用途隔离

- 为服务端和客户端分别签发合适用途的证书。
- 服务端证书填写准确的 DNS/IP SAN。
- 根 CA 和中间 CA 使用 CA 专用 KU / Basic Constraints。
- 终端证书不要误设置 `keyCertSign`。
- 不要把 CN、OU、O 等文本字段当作完整的身份认证授权机制；应用层仍需进行权限校验。

## 14.6 mTLS 不等于业务授权

mTLS 可以证明对端持有某张可信证书对应的私钥，但不自动决定它可以访问哪些接口或数据。

应用仍需根据证书身份（例如受控的 Subject、SAN URI、证书指纹映射、注册的客户端 ID）执行：

- 客户端身份映射；
- 角色和权限判断；
- 租户隔离；
- 访问审计；
- 证书轮换期间的身份迁移。

不能仅凭“握手成功”就认为业务授权已经完成。

---

# 15. 常用命令速查

## 15.1 Keytool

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
| 修改条目密码 | `keytool -keypasswd -alias server -keystore server.p12` |

> 速查命令省略部分密码和格式参数时，应根据实际文件格式补齐。不要把真实密码照搬到命令行明文参数中。

## 15.2 OpenSSL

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
| 提取证书 | `openssl pkcs12 -in server.p12 -clcerts -nokeys -out server.crt` |
| 提取私钥（加密输出） | `openssl pkcs12 -in server.p12 -nocerts -out server.key` |
| 测试 TLS 连接 | `openssl s_client -connect host:443 -servername host -showcerts` |

---

# 16. 需要牢牢记住的结论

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

# 17. 参考资料

以下资料用于核对命令参数、Java JSSE 行为和协议原理：

1. Oracle JDK 17 `keytool` 官方文档：<https://docs.oracle.com/en/java/javase/17/docs/specs/man/keytool.html>
2. Oracle Java 17 JCA 参考指南（PKCS12 默认类型等）：<https://docs.oracle.com/en/java/javase/17/security/java-cryptography-architecture-jca-reference-guide.html>
3. Oracle JSSE 参考指南：<https://docs.oracle.com/en/java/javase/25/security/java-secure-socket-extension-jsse-reference-guide.html>
4. OpenSSL 3.5 `openssl req`：<https://docs.openssl.org/3.5/man1/openssl-req/>
5. OpenSSL 3.5 `openssl x509`：<https://docs.openssl.org/3.5/man1/openssl-x509/>
6. OpenSSL 3.5 `openssl pkcs12`：<https://docs.openssl.org/3.5/man1/openssl-pkcs12/>
7. RFC 5280：Internet X.509 Public Key Infrastructure Certificate and CRL Profile：<https://www.rfc-editor.org/rfc/rfc5280>
8. RFC 8446：The Transport Layer Security (TLS) Protocol Version 1.3：<https://www.rfc-editor.org/rfc/rfc8446>

