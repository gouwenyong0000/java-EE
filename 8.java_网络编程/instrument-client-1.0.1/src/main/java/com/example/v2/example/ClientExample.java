package com.example.v2.example;

import com.example.v2.bootstrap.InstrumentClients;
import com.example.v2.core.model.Command;
import com.example.v2.core.model.Response;

import java.time.Duration;

/**
 * 文本仪器的基本用法。运行前启动支持 CRLF 的仪器或模拟服务。
 * 无需设备的演示见测试目录中的 InstrumentClientTest。
 */
public final class ClientExample {
    private ClientExample() {}

    public static void main(String[] args) {
        try (var client = InstrumentClients.tcp("127.0.0.1", 5025)) {
            client.connect();

            // 一、简单查询。正则匹配正文，不需要写结尾的换行符。
            Response pong = client.sendAndRegex("PING", "PONG");
            System.out.println("心跳应答 " + pong.text());

            // 二、需要自定义判断条件时，直接检查收到的正文。
            Response voltage = client.sendAndMatch(Command.text("MEAS:VOLT?"),
                    response -> response.text().startsWith("VOLT:"), Duration.ofSeconds(3));
            System.out.println("电压 " + voltage.text());
            System.out.println("已发送 " + client.getSendCount() + " 条命令");
        }
    }
}
