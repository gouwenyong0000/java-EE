[目录](README.md) · 对照 [Node.js](03-JavaScript.md) · 下一篇 [方案选型](10-Comparison.md)

# 09 用 GraalVM Polyglot API 在 Java 中执行 JS

假设前端和后端都要检查昵称长度。已有一段纯 JavaScript 规则，Java 希望直接调用它，拿到长度和是否通过两个字段。这里用 GraalJS 执行规则，无需启动 Node.js。

## 1. 运行第一个示例

在专题根目录打开终端。使用普通 JDK 17 和 Maven 即可完成本实验。GraalVM 是运行平台，GraalJS 是 JavaScript 实现，Polyglot API 是 Java 用来执行脚本和访问返回值的接口。

```shell
cd graaljs
mvn -v
mvn org.apache.maven.plugins:maven-dependency-plugin:3.3.0:copy-dependencies
java -cp "target/dependency/*" JsDemo.java
```

[示例 pom.xml](graaljs/pom.xml) 固定两个依赖为 23.1.5。`org.graalvm.polyglot:polyglot` 提供 Context、Value 等 Java 类。`org.graalvm.polyglot:js-community` 使用 pom 类型，引入 JS 语言实现及运行依赖。只复制 polyglot 的 JAR 会缺少语言实现。升级时应成套更新版本，重新检查 JDK 要求，避免 classpath 混入旧版 JAR。

本机普通 OpenJDK 提示 `fallback runtime` 和 `JVMCI is not enabled`，含义是当前运行环境无法使用相应的运行时编译优化。它仍可完成计算。确认最后有两行

```text
count = 7, accepted = false
count = 3, accepted = true
```

再试一次边界值

```shell
java -cp "target/dependency/*" JsDemo.java "12345" "123456"
```

长度 5 会通过，长度 6 会被拒绝。如果准备部署高频计算，应在候选运行环境中分别测量首次执行和预热后的速度。隐藏警告不会改变运行性能。

## 2. 规则文件能做什么

[rules.js](graaljs/rules.js) 中的 count 检查输入非空并按 Unicode 码点计数，inspect 把结果封装成对象。

```js
function inspect(text) {
    const size = count(text);
    return { size, accepted: size <= 5 };
}
```

`{ size, accepted: ... }` 是 JavaScript 对象简写。第一次默认输入为“你好 Java”，第二次为“A😀B”。示例在 Java 源码里用 Unicode 转义生成输入，避免命令行编码影响对照实验。脚本既不用 `process.argv`，也不用 `console.log`，全部数据通过参数和返回值交换。

## 3. 按调用顺序看 Java

打开 [JsDemo.java](graaljs/JsDemo.java)。

| 代码 | 含义 |
| --- | --- |
| `Files.readString(Path.of("rules.js"))` | 由 Java 读取 UTF-8 文件，工作目录应为 graaljs |
| `Context.newBuilder("js")` | 创建执行 JS 的上下文，保存变量和函数 |
| `js.eval("js", script)` | 执行一次脚本，注册顶层函数 |
| `js.getBindings("js").getMember("inspect")` | 查找名为 inspect 的全局成员 |
| `inspect.canExecute()` | 确认找到的是可调用值 |
| `inspect.execute(text)` | 将 Java 字符串作为参数传入，得到 Value |
| `result.getMember("size").asInt()` | 取数字字段并转换成 int |
| `result.getMember("accepted").asBoolean()` | 取布尔字段 |
| try-with-resources | 使用完毕后关闭上下文 |

Value 是 Java 访问 JS 值的入口。对象可以直接按成员访问，省去了 JSON 序列化。如果规则可能变化，先用 `hasMember`、`fitsInInt`、`isBoolean` 检查，再转换。若返回数组，可用 `hasArrayElements()`、`getArraySize()` 和 `getArrayElement(i)` 读取。

只需要长度时，可以在同一个 try 块中直接写

```java
Value count = js.getBindings("js").getMember("count");
int n = count.execute("Java").asInt();
System.out.println(n);
```

切勿把用户输入拼成一段 JS 再 eval。示例中脚本由项目提供，用户只提供函数参数。对于金额和超大整数，还需留意 JS Number 的整数精度范围，优先约定可精确表示的单位和范围。

## 4. 复用、权限与故障定位

**复用**　示例每次启动只加载一次脚本，然后在循环中调用多次。同一个上下文的全局状态会保留。不要让多个线程同时操作同一个 JS 上下文。需要并发时可以按任务隔离上下文，考虑共享 Engine，并通过实测决定是否值得增加管理成本。关闭上下文前把结果转换为 Java 数据。

**权限**　示例关闭 Java 宿主成员访问和宿主类查找。脚本文件由 Java 读取，JS 无须直接操作文件。限制 API 不会自动解决无限循环或内存消耗问题。不要把本例直接当作运行陌生脚本的隔离环境。

**容易遇到的问题**

| 现象 | 如何处理 |
| --- | --- |
| NoSuchFileException: rules.js | 在 graaljs 目录运行 |
| 找不到 js 语言或缺少 Polyglot 实现 | 检查 js-community 传递依赖和 -cp 通配符 |
| Missing function inspect | 检查函数名和作用域，本例使用普通顶层函数声明 |
| PolyglotException | 阅读 JS 异常信息，区分语法错误和运行期输入错误 |
| require、process、document 未定义 | 当前是嵌入式 JS；依赖 Node API 的代码可改走 Node 子进程，依赖 DOM 的代码要剥离页面操作 |

**练习**　将规则改为长度在 2 到 5 之间，即 `size >= 2 && size <= 5`。运行时传入 `"a" "ab" "abcde" "abcdef"`，应依次得到 false、true、true、false。只改规则文件时不需要重新下载依赖。

参考 [GraalVM 嵌入语言指南](https://www.graalvm.org/jdk21/reference-manual/embed-languages/) 和 [Java 与 JavaScript 互操作](https://www.graalvm.org/jdk21/reference-manual/js/JavaInteroperability/)。
