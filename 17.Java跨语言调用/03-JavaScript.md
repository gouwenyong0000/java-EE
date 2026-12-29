[目录](README.md) · 上一篇 [Python](02-Python.md) · 下一篇 [C 与 JNI](04-JNI.md)

# 03 Java 调用 JavaScript

## 1. 让 Node.js 负责运行 JS

JavaScript 是语言，Node.js 是能在终端中执行 JavaScript 的运行环境。没有安装时可从 [Node.js 官网](https://nodejs.org/) 获取 LTS 版本。本例没有 npm 依赖。进入 `scripts`，依次执行

```shell
node --version
node count.js "hello world"
java Call.java js "hello world"
```

依次看到版本号、`11`、`count = 11`。在 [Call.java](scripts/Call.java) 中，`List.of("node", "count.js", args[1])` 等价于上面的第二条命令。已经有 npm 包的项目，应在依赖安装好的项目中编写入口脚本，并确保 Java 能找到它。

JDK 15 已移除内置 Nashorn 引擎。用 JDK 17 照搬旧教程时，`getEngineByName("JavaScript")` 可能返回 null。这里把脚本交给 Node.js。若必须在 JVM 内执行表达式，可以单独评估 GraalJS，并确认所用库是否依赖 Node.js 专有 API。参见 [OpenJDK JEP 372](https://openjdk.org/jeps/372)。

## 2. 读懂脚本

打开 [count.js](scripts/count.js)。可以临时在开头加 `console.error(process.argv)`，再次运行来观察参数。日志会从 Java 的错误流显示出来，整数结果仍可正常解析。

| Node.js 表达式 | 本例含义 |
| --- | --- |
| `process.argv[0]` | Node 可执行文件路径 |
| `process.argv[1]` | JS 脚本路径 |
| `process.argv[2]` | 第一项用户参数，值为 hello world |
| `console.log(n)` | 把数字写到 stdout |
| `console.error(message)` | 把诊断信息写到 stderr |
| `process.exitCode = 2` | 程序自然结束时报告失败 |

拿到网页中的 JS，先检查它依赖什么。纯计算函数一般可以抽出来直接用。`document.querySelector` 和 `window.location` 依赖浏览器环境，把它们搬到 Node 可能报 `document is not defined`。可以让页面负责收集输入，把纯函数改成通过参数接收数据。

## 3. 为什么没用 text.length

在终端输入 `node` 进入交互模式，逐行执行，最后输入 `.exit`。

```js
const text = "A\u{1F600}B"
text.length
Array.from(text).length
```

结果依次是 4 和 3。中间的笑脸占两个 UTF-16 代码单元，合起来是一个 Unicode 码点。本例统一统计码点，空格也算。Java 的对应写法是 `text.codePointCount(0, text.length())`，Python 3 是 `len(text)`。组合重音或家庭表情可能由多个码点组成，统计屏幕上看到的字形还需要考虑字素簇。

在本机 Windows、JDK 17.0.2、默认编码 GBK 的测试中，直接向 Node 和 Python 传入 `A😀B` 都得到 3，经过 Java 启动参数却得到 4。用 [HTTP 实验](05-HTTP.md) 可对照 Java 收到的原文长度和服务返回的长度。实际应用可从明确指定 UTF-8 的文件读取原文，再用标准输入或请求体传输。

## 4. 调用异步函数

如果已有函数返回 Promise，直接打印函数的返回值可能得到 `Promise { ... }`，Java 无法把它解析成数字。在 `scripts` 下新建 `async-count.js` 做替换练习。

```js
async function count(text) {
    if (!text) throw new Error("expected non-empty text");
    return Array.from(text).length;
}

async function main() {
    const n = await count(process.argv[2]);
    console.log(n);
}

main().catch(error => {
    console.error(error.message);
    process.exitCode = 2;
});
```

先运行 `node async-count.js "abc"`，应输出 3。再把 Call.java 中的 `"count.js"` 换成 `"async-count.js"`，运行 `java Call.java js "abc"`。用 `await` 等待最终值，异常由最外层统一处理。如果结果已经打印但进程一直不退出，检查脚本有没有打开的服务器、数据库连接或定时器。
