package com.example.v2.example;

import com.example.v2.api.InstrumentClient;
import com.example.v2.bootstrap.InstrumentClients;
import com.example.v2.api.ResponseMatcher;
import com.example.v2.core.config.ClientConfig;
import com.example.v2.core.model.Command;
import com.example.v2.core.model.CommandIdempotency;
import com.example.v2.protocol.FixedDelimiterProtocol;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * 仪器客户端使用示例。
 */
public final class ClientExample {
    private ClientExample() {
    }

    /**
     * 连接本机 5025 端口，查询仪器标识并打印响应正文。
     *
     * <p>运行前需要启动支持 CRLF 行协议和 {@code *IDN?} 查询的设备或模拟服务。
     * 示例假设设备不会主动上报数据；如存在主动上报，应按响应内容选择更严格的匹配器。</p>
     *
     * @param args 示例不读取命令行参数
     */
    public static void main(String[] args) {
        ClientConfig config = ClientConfig.defaults();
        // 创建客户端只完成配置与组件组装，实际连接在下面的 connect 中建立。
        InstrumentClient client = InstrumentClients.tcp(
                new InetSocketAddress("127.0.0.1", 5025),
                FixedDelimiterProtocol.crlf(StandardCharsets.UTF_8), config);
        try {
            client.connect();
            // 查询设备标识通常可以安全重复执行。会改变设备状态的命令需要单独评估幂等性。
            var response = client.request(
                    Command.text("*IDN?", StandardCharsets.UTF_8),
                    ResponseMatcher.any(), Duration.ofSeconds(3), CommandIdempotency.IDEMPOTENT);
            System.out.println(response.text(StandardCharsets.UTF_8));
        } finally {
            // 建连、发送或解析响应失败时也要释放连接和后台线程。
            client.close();
        }
    }
}