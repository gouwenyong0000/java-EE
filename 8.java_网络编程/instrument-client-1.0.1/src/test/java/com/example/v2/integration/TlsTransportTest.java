package com.example.v2.integration;

import com.example.v2.api.InstrumentClient;
import com.example.v2.client.InstrumentClients;
import com.example.v2.client.TlsContexts;
import com.example.v2.config.ClientConfig;
import com.example.v2.exception.ConnectionException;
import com.example.v2.protocol.DelimiterProtocol;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.AfterAll;

import javax.net.ssl.*;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.cert.CertificateException;
import java.util.concurrent.FutureTask;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

/** 仅使用回环地址和临时证书。每个测试创建独立上下文，避免会话缓存影响握手结果。 */
@Timeout(30)
class TlsTransportTest {
    private static final String HOST = "127.0.0.1";
    private static final char[] PASSWORD = "local-test-only".toCharArray();
    private static Path directory;
    private static Path serverKeys, wrongKeys, clientKeys, clientTrust, serverTrust;

    @BeforeAll
    static void certificates() throws Exception {
        directory = Files.createTempDirectory(Files.createDirectories(Path.of("target")), "tls-local-");
        // ① 两台模拟设备与客户端各持有自己的私钥。错误 IP 证书仍受信，用于单独验证主机身份。
        serverKeys = identity("device", "SAN=IP:127.0.0.1,DNS:localhost", "serverAuth");
        wrongKeys = identity("wrong", "SAN=IP:127.0.0.2", "serverAuth");
        clientKeys = identity("operator", "SAN=DNS:operator.test", "clientAuth");
        // ② 仅复制公开证书。客户端与服务端互相不知道对方私钥。
        clientTrust = trusted("client-trust", serverKeys, wrongKeys);
        serverTrust = trusted("server-trust", clientKeys);
    }

    @AfterAll
    static void cleanup() throws IOException {
        if (directory == null) return;
        // 只清理由本次测试在项目构建目录下创建的文件。
        try (var files = Files.list(directory)) {
            for (Path file : files.toList()) Files.deleteIfExists(file);
        }
        Files.deleteIfExists(directory);
    }

    private static Path identity(String alias, String san, String usage) throws Exception {
        Path file = directory.resolve(alias + ".p12");
        String tool = java.io.File.separatorChar == '\\' ? "keytool.exe" : "keytool";
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", tool).toString(),
                "-genkeypair", "-alias", alias, "-keyalg", "EC", "-dname", "CN=" + alias,
                "-ext", san, "-ext", "EKU=" + usage, "-validity", "1", "-keystore", file.toString(),
                "-storetype", "PKCS12", "-storepass:env", "V2_TEST_PASS");
        builder.environment().put("V2_TEST_PASS", new String(PASSWORD));
        var process = builder.inheritIO().start();
        try {
            assertTrue(process.waitFor(30, SECONDS));
            assertEquals(0, process.exitValue());
        } finally { process.destroyForcibly(); }
        return file;
    }

    private static Path trusted(String name, Path... identities) throws Exception {
        var store = KeyStore.getInstance("PKCS12");
        store.load(null, PASSWORD);
        for (Path path : identities) {
            var keys = KeyStore.getInstance(path.toFile(), PASSWORD);
            String alias = keys.aliases().nextElement();
            store.setCertificateEntry(alias, keys.getCertificate(alias));
        }
        Path path = directory.resolve(name + ".p12");
        try (var output = Files.newOutputStream(path)) { store.store(output, PASSWORD); }
        return path;
    }

    /** 服务端仅绑定本机随机端口。需要双向认证时，显式要求客户端提供受信身份。 */
    private SSLServerSocket listen(Path identity, boolean mutual) throws Exception {
        var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(KeyStore.getInstance(identity.toFile(), PASSWORD), PASSWORD);
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(KeyStore.getInstance(serverTrust.toFile(), PASSWORD));
        var context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), trust.getTrustManagers(), null);
        var server = (SSLServerSocket) context.getServerSocketFactory()
                .createServerSocket(0, 1, InetAddress.getByName(HOST));
        server.setSoTimeout(5000);
        server.setNeedClientAuth(mutual);
        return server;
    }

    private InstrumentClient connectTo(SSLServerSocket server, SSLContext context) {
        return InstrumentClients.tls(HOST, server.getLocalPort(), DelimiterProtocol.crlf(UTF_8),
                ClientConfig.builder().maxReconnectAttempts(0).build(), context);
    }

    /** 模拟设备与客户端都必须握手成功，随后校验真正经过加密通道的命令帧。 */
    private void ping(boolean mutual) throws Exception {
        var context = mutual ? TlsContexts.mutual(clientTrust, PASSWORD, clientKeys, PASSWORD)
                : TlsContexts.client(clientTrust, PASSWORD);
        try (var server = listen(serverKeys, mutual); var client = connectTo(server, context)) {
            var reply = new FutureTask<Void>(() -> {
                try (var peer = (SSLSocket) server.accept()) {
                    peer.setSoTimeout(5000);
                    peer.startHandshake();
                    if (mutual) assertEquals(KeyStore.getInstance(clientKeys.toFile(), PASSWORD).getCertificate("operator"),
                            peer.getSession().getPeerCertificates()[0]);
                    assertArrayEquals("PING\r\n".getBytes(UTF_8), peer.getInputStream().readNBytes(6));
                    peer.getOutputStream().write("PONG\r\n".getBytes(UTF_8));
                }
                return null;
            });
            new Thread(reply, "simulated-tls-instrument").start();
            client.connect();
            assertEquals("PONG", client.sendAndRegex("PING", "PONG").text());
            reply.get(6, SECONDS);
        }
    }

    @Test void trustedServerAnswersPing() throws Exception { ping(false); }
    @Test void mutualTlsAuthenticatesClientAndServer() throws Exception { ping(true); }

    private void rejected(Path identity, Path trust, boolean mutual) throws Exception {
        try (var server = listen(identity, mutual);
             var client = connectTo(server, TlsContexts.client(trust, PASSWORD))) {
            // TLS 1.3 下服务端可能在客户端 connect 返回后才拒绝空证书，此处固定 1.2 验证握手阶段异常。
            if (mutual) server.setEnabledProtocols(new String[]{"TLSv1.2"});
            var handshake = new FutureTask<Void>(() -> {
                try (var peer = (SSLSocket) server.accept()) {
                    peer.setSoTimeout(5000);
                    var rejection = assertThrows(IOException.class, peer::startHandshake);
                    // 缺失客户端身份时，拒绝发生在服务端。客户端可能先观察到 TCP 重置。
                    if (mutual) assertInstanceOf(SSLHandshakeException.class, rejection);
                }
                return null;
            });
            new Thread(handshake, "simulated-tls-rejection").start();
            var failure = assertThrows(ConnectionException.class, client::connect);
            assertFalse(client.isConnected());
            assertEquals(0, client.getSendCount());
            handshake.get(6, SECONDS);
            assertEquals(com.example.v2.exception.ErrorCode.CONNECT_FAILED, failure.errorCode());
            if (mutual) {
                assertTrue(failure.getCause() instanceof SSLException || failure.getCause() instanceof java.net.SocketException);
            } else {
                var cause = assertInstanceOf(SSLHandshakeException.class, failure.getCause());
                if (identity.equals(wrongKeys)) assertInstanceOf(CertificateException.class, cause.getCause());
            }
        }
    }

    @Test void untrustedCertificateIsRejected() throws Exception {
        rejected(serverKeys, trusted("unrelated", wrongKeys), false);
    }

    @Test void trustedCertificateForAnotherIpIsRejected() throws Exception {
        rejected(wrongKeys, clientTrust, false);
    }

    @Test void mutualTlsRejectsMissingClientCertificate() throws Exception {
        rejected(serverKeys, clientTrust, true);
    }

    @Test void badPasswordAndSwappedFilesFailBeforeNetworkAccess() {
        assertThrows(IOException.class, () -> TlsContexts.client(clientTrust, "wrong-password".toCharArray()));
        assertThrows(KeyStoreException.class, () -> TlsContexts.client(serverKeys, PASSWORD));
        assertThrows(KeyStoreException.class, () -> TlsContexts.mutual(clientTrust, PASSWORD, serverTrust, PASSWORD));
    }

    @Test
    void silentHandshakeClosesTransportAndReportsTimeout() throws Exception {
        var config = ClientConfig.builder().maxReconnectAttempts(0)
                .connectTimeout(java.time.Duration.ofMillis(400)).build();
        try (var listener = new java.net.ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             var c = InstrumentClients.tls("127.0.0.1", listener.getLocalPort(),
                     DelimiterProtocol.crlf(UTF_8), config, SSLContext.getDefault())) {
            listener.setSoTimeout(2000);
            var failure = assertThrows(ConnectionException.class, c::connect);
            assertEquals(com.example.v2.exception.ErrorCode.CONNECT_TIMEOUT, failure.errorCode());
            assertFalse(c.isConnected());
            try (var peer = listener.accept()) {
                peer.setSoTimeout(2000);
                assertTrue(peer.getInputStream().readAllBytes().length > 0);
            }
        }
    }
}
