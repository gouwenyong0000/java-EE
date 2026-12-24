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
    // ① 示例只通过静态 main() 运行，无需创建保存状态的示例对象。
    private ClientExample() {}

    /**
     * 运行本地仪器查询示例。
     *
     * @param args 命令行参数，当前示例使用固定的本机地址和端口
     */
    public static void main(String[] args) {
        // ① 使用默认 UTF-8 和 CRLF 协议装配本地客户端。离开 try 块时自动关闭，包括请求抛出异常的路径。
        try (var client = InstrumentClients.tcp("127.0.0.1", 5025)) {
            // ② 先显式建立连接并启动接收线程，后续请求才可在网络故障后按需重连。
            client.connect();

            // ③ 发送心跳并等待整段正文匹配 PONG。分隔符由协议处理，正则中无需加入换行。
            Response pong = client.sendAndRegex("PING", "PONG");
            // ④ 打印已匹配的心跳正文，此时同步调用已取得结果。
            System.out.println("心跳应答 " + pong.text());

            // ⑤ 构造电压查询并给出快速前缀判断。接收线程逐帧匹配，发送方写完后最多等待三秒取得匹配结果。
            Response voltage = client.sendAndMatch(Command.text("MEAS:VOLT?"),
                    response -> response.text().startsWith("VOLT:"), Duration.ofSeconds(3));
            // ⑥ 读取匹配成功的电压正文，其他未匹配消息会进入推送路径。
            System.out.println("电压 " + voltage.text());
            // ⑦ 输出成功写出的命令数。计数在写入返回时递增，与收到的推送数量无关。
            System.out.println("已发送 " + client.getSendCount() + " 条命令");
        }
    }
}
