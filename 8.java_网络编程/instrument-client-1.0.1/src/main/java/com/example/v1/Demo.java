package com.example.v1;

import com.example.v1.api.ClientITF;
import com.example.v1.engine.SocketClientConfig;
import com.example.v1.engine.SocketClientITFImpl;
import com.example.v1.engine.SocketConnectionManager;
import com.example.v1.model.Command;
import com.example.v1.model.Response;
import com.example.v1.protocol.LengthFieldProtocol;
import com.example.v1.protocol.LineProtocol;

import java.time.Duration;
import java.util.UUID;

/** 业务适配层示例。创建客户端时选择协议，业务操作统一依赖 ClientITF。 */
public class Demo {

    /**
     * 运行单连接、多连接和二进制协议示例。
     *
     * @param args 命令行参数，当前示例不读取
     */
    public static void main(String[] args) {
        System.out.println("===== Demo A: 通过 ClientITF 操作单台仪器 =====");
        demoSingleClient();

        System.out.println("\n===== Demo B: SocketConnectionManager 多连接管理 =====");
        demoMultiConnection();

        System.out.println("\n===== Demo C: LengthFieldProtocol 二进制协议 =====");
        demoBinaryProtocol();

        System.out.println("\n===== 全部 Demo 完成 =====");
    }

    /**
     * 模式 A：通过 ClientITF 操作单台仪器
     * 适合简单脚本、单仪器测试工具。
     */
    static void demoSingleClient() {
        var config = SocketClientConfig.defaults("127.0.0.1", 5025);
        try (ClientITF client = new SocketClientITFImpl(config, new LineProtocol())) {
            client.init();
            client.connect();

            System.out.println("[单连接] 电压 " + readVoltage(client) + " V");

            Response pong = client.sendAndRegex("PING", "PONG.*", Duration.ofSeconds(3));
            printReply("[单连接] PING", pong);
        } catch (Exception e) {
            System.err.println("[单连接] 出错: " + e.getMessage());
        }
    }

    /**
     * 模式 B：SocketConnectionManager 多连接管理
     * 适合同时连多台仪器的场景。
     */
    static void demoMultiConnection() {
        try (var mgr = new SocketConnectionManager()) {
            UUID scope = mgr.createConnection("127.0.0.1", 5025, new LineProtocol());
            UUID gen = mgr.createConnection("127.0.0.1", 5025, new LineProtocol());

            mgr.addListener(scope, r -> System.out.println("[示波器] " + r.text().trim()));

            System.out.println("[多连接] 示波器电压 " + readVoltage(mgr.getConnection(scope)) + " V");

            Response p = mgr.sendAndRegex(gen, "PING", "PONG.*");
            printReply("[多连接] gen 心跳", p);

            System.out.println("[多连接] 当前连接数: " + mgr.size());
        }
    }

    /**
     * 模式 C：LengthFieldProtocol 二进制协议
     */
    static void demoBinaryProtocol() {
        var config = SocketClientConfig.defaults("127.0.0.1", 9000);
        try (ClientITF client = new SocketClientITFImpl(config, new LengthFieldProtocol())) {
            client.init();
            client.connect();

            System.out.println("[二进制] 电压 " + readVoltage(client) + " V");
            Response resp = client.sendAndMatch(
                    Command.of("PING"),
                    r -> r.text().startsWith("PONG"),
                    Duration.ofSeconds(3));
            printReply("[二进制] PING", resp);
        } catch (Exception e) {
            System.err.println("[二进制] 出错: " + e.getMessage());
        }
    }

    /**
     * 将仪器应答转成业务能直接使用的电压值。文本帧带 CRLF，二进制帧的 text() 只有正文。
     * 两种协议都先匹配整帧，检查超时标记后再解析，避免把截断的数字当成有效读数。
     *
     * @param client 已初始化的仪器客户端，由调用方负责关闭
     */
    static double readVoltage(ClientITF client) {
        Response reply = client.sendAndRegex("MEAS:VOLT?", "VOLT:[+-]?\\d+(?:\\.\\d+)?(?:\\r\\n)?",
                Duration.ofSeconds(3));
        if (reply.isPartial()) {
            throw new IllegalStateException("电压应答超时，保留 " + reply.frameLength() + " 字节"
                    + (reply.isTruncated() ? "（已截断）" : ""));
        }
        return Double.parseDouble(reply.text().substring("VOLT:".length()).trim());
    }

    /**
     * 超时数据可能跨帧或缺少校验字节，只报告接收情况，不把它当作测量值。
     *
     * @param command 用于标识本次操作的显示名称，不会再次发送
     * @param reply   待打印的响应，可能是应答超时后保留的部分数据
     */
    private static void printReply(String command, Response reply) {
        if (reply.isPartial()) {
            System.err.printf("%s 应答超时，保留 %d 字节%s%n", command, reply.frameLength(),
                    reply.isTruncated() ? "（已截断）" : "");
        } else {
            System.out.println(command + " -> " + reply.text().trim());
        }
    }
}
