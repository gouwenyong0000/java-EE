package com.example.v2.client;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.util.Collections;
import java.util.Objects;

/** 为单个仪器创建独立的 JSSE 上下文，不修改 JVM 默认信任库或其他客户端。 */
public final class TlsContexts {
    private TlsContexts() {}

    /**
     * 单向认证。客户端只需要信任设备证书或签发它的 CA。
     * @param trustStore PKCS12 信任库，只含受信证书
     * @param password 信任库口令，调用方负责用后清除
     */
    public static SSLContext client(Path trustStore, char[] password) throws GeneralSecurityException, IOException {
        return create(trustStore, password, null);
    }

    /**
     * 双向认证。服务端请求客户端证书时，由 JSSE 选择客户端身份并证明私钥持有权。
     * @param trustStore 用于验证设备的 PKCS12 信任库
     * @param trustPassword 信任库口令
     * @param identity 客户端自己的 PKCS12 身份库，包含私钥和证书链
     * @param identityPassword 客户端身份库与私钥共用的口令
     */
    public static SSLContext mutual(Path trustStore, char[] trustPassword, Path identity, char[] identityPassword)
            throws GeneralSecurityException, IOException {
        KeyStore keys = load(identity, identityPassword);
        boolean hasIdentity = false;
        for (String alias : Collections.list(keys.aliases())) {
            if (keys.entryInstanceOf(alias, KeyStore.PrivateKeyEntry.class)) hasIdentity = true;
        }
        if (!hasIdentity) throw new KeyStoreException("客户端身份库缺少私钥和证书链");
        var factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        factory.init(keys, identityPassword);
        return create(trustStore, trustPassword, factory);
    }

    private static SSLContext create(Path path, char[] password, KeyManagerFactory identity)
            throws GeneralSecurityException, IOException {
        // ① 显式区分身份和信任，防止把设备私钥误发给客户端。
        KeyStore store = load(path, password);
        if (store.size() == 0) throw new KeyStoreException("信任库为空");
        for (String alias : Collections.list(store.aliases())) {
            if (!store.isCertificateEntry(alias)) throw new KeyStoreException("信任库只能包含受信证书");
        }
        // ② 保留 JSSE 证书链校验。目标主机名由 TcpConnection 在握手前设置。
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        var context = SSLContext.getInstance("TLS");
        context.init(identity == null ? null : identity.getKeyManagers(), trust.getTrustManagers(), null);
        return context;
    }

    private static KeyStore load(Path path, char[] password) throws GeneralSecurityException, IOException {
        Objects.requireNonNull(password, "password");
        var store = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(path)) {
            store.load(input, password);
        }
        return store;
    }
}
