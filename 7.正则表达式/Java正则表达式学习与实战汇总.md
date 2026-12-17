# Java 正则表达式学习与实战汇总

> 示例以 JDK 17 为准。初学时先运行第 1.3 节的完整程序。查语法看第 3、4 节，查业务规则看第 7 节，接口校验和日志提取看第 8 节。
>
> 表格中的正则原文按 Java 正则语法书写，写进 Java 字符串时按第 3.5 节转义。后续片段默认导入 `java.util.regex.*`，普通语句放在方法内，静态字段和方法放在类体内。框架示例另列依赖。 表格按渲染后的内容复制。若直接读 Markdown 源码，本页表格中的 `\|` 要还原成分支符 `|`。

## 目录

1. [正则表达式是什么：从原理入门](#1-正则表达式是什么从原理入门)
2. [Java 正则 API 与匹配过程](#2-java-正则-api-与匹配过程)
3. [基础语法速查](#3-基础语法速查)
4. [高级语法](#4-高级语法)
5. [Java 使用陷阱与工程实践](#5-java-使用陷阱与工程实践)
6. [常见实战例子](#6-常见实战例子)
7. [常见业务规则与边界](#7-常见业务规则与边界)
8. [Java 后端开发实战](#8-java-后端开发实战)
9. [常见面试题与自测](#9-常见面试题与自测)
10. [一页速查表](#10-一页速查表)
11. [学习资料来源](#11-学习资料来源)

---

## 1. 正则表达式是什么：从原理入门

正则表达式（Regular Expression，Regex）是一种描述**字符串模式**的小型语言。它可以用一个模式描述一组文本，然后交给正则引擎执行匹配。

常见用途：

- **校验**：输入是否符合格式，例如用户名或固定格式的编号。
- **查找 / 提取**：从较长文本中找到日期、数字、链接片段等。
- **替换**：批量删除、脱敏、重排文本。
- **拆分**：按逗号、空白或其他分隔符拆分字符串。

### 1.1 正则是如何工作的

可以把匹配理解为：**正则引擎在输入中的某个位置尝试执行模式，模式中的字面字符、字符类、分组、量词和断言共同决定能否成功。**

例如，模式 `\d{4}` 表示连续四个数字。对于文本 `版本 2025 发布`，查找时引擎从左向右尝试位置，跳过不匹配的字符，到 `2025` 时匹配成功，记录匹配的文本及起止索引，之后可以继续查找下一处。

Java 的 `Pattern` 使用回溯式匹配策略。遇到量词、分支等有多种选择的结构时，引擎可能先作出一种选择，如果后续模式失败，会尝试其他选择。这使表达式灵活，也意味着某些模式在特定输入上会产生大量回溯。

匹配索引采用**左闭右开**区间：`start()` 指向匹配起点，`end()` 指向匹配结束后的索引。因此匹配 `"foo"` 时，起止索引是 `0` 和 `3`。

### 1.2 从需求翻译成模式

推荐按下面的顺序构造表达式：

1. 明确目标是整串校验，还是长文本中的局部查找。
2. 写出需要匹配的字符类型，例如数字 `\d`、字母 `[A-Za-z]`。
3. 标注数量，例如 `{4}`、`+`、`?`。
4. 用括号组合需要整体重复或提取的部分。
5. 需要限制位置时再添加边界、锚点或断言。
6. 用正例、反例、边界值和超长输入进行测试。

例如“提取 `2025-12-04` 这样的日期片段”：

```regex
\d{4}-\d{2}-\d{2}
```

“校验整个输入只有日期格式”则还需要整串匹配（例如 `Matcher.matches()`），不能只在文本中找到了一个日期就算通过。

### 1.3 从文本中提取年份的完整示例

需求是从 `2000年发布，2004年更新，编号12005年` 中取出前两个年份。先把条件拆开。

| 条件 | 正则原文 | 作用 |
| --- | --- | --- |
| 前面不能紧挨数字 | `(?<![0-9])` | 防止从五位编号中截出后四位 |
| 取四位数字 | `(?<year>[0-9]{4})` | 把数字保存为名为 year 的组 |
| 后面必须有“年” | `(?=年)` | 检查后文，结果中不包含“年” |

把下面的代码保存为 `YearDemo.java`，执行 `javac -encoding UTF-8 YearDemo.java` 和 `java YearDemo`。

```java
import java.util.regex.Matcher;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public class YearDemo {
    private static final Pattern YEAR =
        Pattern.compile("(?<![0-9])(?<year>[0-9]{4})(?=年)");

    public static void main(String[] args) {
        String text = "2000年发布，2004年更新，编号12005年";
        Matcher m = YEAR.matcher(text);
        while (m.find()) {
            System.out.printf("%s [%d, %d)%n",
                m.group("year"), m.start(), m.end());
        }
    }
}
```

```text
2000 [0, 4)
2004 [8, 12)
```

---

## 2. Java 正则 API 与匹配过程

`java.util.regex` 的主要类：

| 类 | 职责 |
| --- | --- |
| `Pattern` | 编译后的正则模式。可重复用于创建多个匹配器。 |
| `Matcher` | 将一个模式应用到输入文本，执行查找、全匹配、提取、替换等操作。 |
| `PatternSyntaxException` | 正则语法错误时抛出的非检查异常，包含错误描述和索引。 |

下面用一次循环提取两个日期，并打印年份和匹配位置。

```java
Pattern pattern = Pattern.compile("(\\d{4})-(\\d{2})-(\\d{2})");
Matcher matcher = pattern.matcher("发布于 2025-12-04，更新于 2026-01-09");

while (matcher.find()) {
    System.out.println(matcher.group(0)); // 完整匹配
    System.out.println(matcher.group(1)); // 年
    System.out.println(matcher.start() + " .. " + matcher.end());
}
```

### 2.1 `matches()`、`find()`、`lookingAt()`

| 方法 | 行为 | 常见用途 |
| --- | --- | --- |
| `matches()` | 要求整个匹配区域都符合模式 | 校验 |
| `find()` | 查找下一个匹配的子串，可循环调用 | 提取、搜索 |
| `lookingAt()` | 从匹配区域开头尝试匹配，不要求覆盖整段 | 判断是否以某模式开头 |

同一条规则 `[0-9]+`，每格都从新的匹配器开始。

| 输入 | `matches()` 整个区域 | `lookingAt()` 从区域开头 | `find()` 搜索下一处 |
| --- | --- | --- | --- |
| `123` | true | true | true |
| `123元` | false | true | true |
| `价格123元` | false | false | true |

- **校验**用 `input.matches(regex)` 或 `pattern.matcher(input).matches()`。默认区域是整个输入，无须再加首尾锚点。频繁调用时预编译。
- **提取**用 `while (m.find())`，每次成功后立即读取结果。普通匹配默认互不重叠。循环前额外调用一次 `find()` 会跳过第一项。
- **位置**用 `start()` 和 `end()`，左闭右开，单位为 UTF-16 代码单元。对字符串输入，`text.substring(m.start(), m.end())` 等于 `m.group()`。
- **重新查找**用 `m.reset()`，换输入用 `m.reset(other)`。只处理一段文本可用 `m.region(from, to)`。重置会恢复整个输入区域。`find(int start)` 会先重置再查找，不能用它维持之前的区域限制。

只校验编号中间的数字段时，索引仍按原串计算。默认情况下，区域边缘可作为锚点，前后断言则看不到区域外的字符。

```java
Matcher part = Pattern.compile("[0-9]+").matcher("A123B").region(1, 4);
boolean ok = part.matches();            // true
int offset = part.start();              // 1
boolean whole = part.reset().matches(); // false
```

若要在下一次查找后保留当前结果，可在匹配成功时保存 `MatchResult hit = m.toMatchResult();`。不要把同一个不断变化的 `Matcher` 反复放入集合。

### 2.2 分组、编号与匹配状态

只有在 `find()`、`matches()` 或 `lookingAt()` 成功后，才能读取本次匹配的位置和内容。`groupCount()` 在匹配前也能使用。

用 `((\d{2})(\d{2}))(-[A-Z])?` 匹配 `2024`。按捕获组左括号从左到右编号。

| 读取方式 | 值 | 原因 |
| --- | --- | --- |
| `group()` 或 `group(0)` | `"2024"` | 整次匹配 |
| `group(1)` | `"2024"` | 最外层捕获组 |
| `group(2)`、`group(3)` | `"20"`、`"24"` | 两个内层捕获组 |
| `group(4)` | `null` | 可选后缀未参与匹配，其起止位置均为 -1 |
| `groupCount()` | 4 | 不计第 0 组 |

参与匹配但只捕获空串的组返回 `""`。例如 `(a*)b` 匹配 `b` 时，第 1 组为空串。重复捕获通常只保留最后一次成功捕获的值，逐项提取应循环调用 `find()`。

### 2.3 编译、线程与性能

假设旧版编号由两位大写英文字母和八位数字组成。反复搜索同一类编号时，可预编译并复用 `Pattern`。这里允许编号紧邻中文，拒绝从更长的 ASCII 标识符中间截取。

```java
private static final Pattern LEGACY_ID =
    Pattern.compile("(?<![A-Za-z0-9_])[A-Z]{2}[0-9]{8}(?![A-Za-z0-9_])");

static boolean containsLegacyId(String text) {
    return text != null && LEGACY_ID.matcher(text).find();
}
```

`Pattern` 可安全共享，`Matcher` 保存一次匹配过程的可变状态，不应在并发任务之间共享。`String.matches()`、`replaceAll()` 等便捷方法适合简单场景，高频使用时可显式复用 `Pattern`。
### 2.4 用一个小工具观察匹配过程

把下面的方法放进第 1.3 节的 `YearDemo` 类中，在 `main` 里调用 `inspect("(\\d)(\\d{3})", "2000年，2001年");`。这样在 IDE 中也能直接调试，无须依赖 `System.console()`。

```java
static void inspect(String regex, String input) {
    try {
        Pattern rule = Pattern.compile(regex);
        Matcher m = rule.matcher(input);
        int count = 0;
        while (m.find()) {
            System.out.println("匹配 #" + (++count));
            for (int i = 0; i <= m.groupCount(); i++) {
                System.out.printf("组 %d [%d,%d) <%s>%n",
                    i, m.start(i), m.end(i), m.group(i));
            }
        }
        if (count == 0) System.out.println("未匹配");
    } catch (PatternSyntaxException ex) {
        System.out.println(ex.getMessage());
    }
}
```

| 匹配轮次 | 第 0 组 | 第 1 组 | 第 2 组 |
| --- | --- | --- | --- |
| 第一次 | `2000 [0,4)` | `2 [0,1)` | `000 [1,4)` |
| 第二次 | `2001 [6,10)` | `2 [6,7)` | `001 [7,10)` |

第二轮从索引 4 开始继续搜索，跳过“年”和逗号，到索引 6 找到下一处。改用 `"\\d{4}"` 后，整次匹配的范围相同，捕获组数量降为 0。再试 `inspect("a*", "ba")` 观察空匹配，或 `inspect("[", "abc")` 查看语法错误位置。

原课程图解可对照查看[不分组的匹配过程](./正则表达式深入学习_韩顺平.assets/image-20210616222055809.png)和[带分组的匹配过程](./正则表达式深入学习_韩顺平.assets/image-20210616222341616.png)。调试时以公开 API 返回的分组和索引为准。

### 2.5 String、Pattern 与 Matcher 如何对应

设 `String s` 是输入，`String regex` 是正则原文，`Pattern p = Pattern.compile(regex)`。

| 单次调用 | 复用已编译模式 | 注意事项 |
| --- | --- | --- |
| `s.matches(regex)` | `p.matcher(s).matches()` | 静态写法为 `Pattern.matches(regex, s)` |
| `s.split(regex, limit)` | `p.split(s, limit)` | 拆分结果见第 6.6 节 |
| `s.replaceFirst(regex, r)` | `p.matcher(s).replaceFirst(r)` | 只替换第一处 |
| `s.replaceAll(regex, r)` | `p.matcher(s).replaceAll(r)` | 两者都解释替换模板 |
| `s.replace("a.b", "$1")` | 可直接使用左侧写法 | 点号和美元符号均按字面处理 |

排查动态规则可先看 `p.pattern()` 和 `p.flags()`，分别得到模式文本和标志位。若从控制台直接输入正则原文，输入 `\d+` 即可。只有写成 Java 字符串字面量时才写 `"\\d+"`。

---

## 3. 基础语法速查

### 3.1 字符与字符类

| 语法 | 含义 | 示例 |
| --- | --- | --- |
| `abc` | 普通字符匹配自身 | `cat` 匹配 `cat` |
| `.` | 任意单个字符，默认不匹配行终止符 | `a.c` 可匹配 `abc` |
| `\.` | 字面量点号 | 匹配 `a.txt` 中的 `.` |
| `[abc]` | `a`、`b`、`c` 中任意一个字符 | `[ch]at` |
| `[^abc]` | 除 `a`、`b`、`c` 外的任意一个字符 | `[^0-9]` |
| `[a-z]` | 范围内的一个字符 | `[A-F0-9]` |
| `[a-d[m-p]]` | 字符类联合 | a-d 或 m-p |
| `[a-z&&[def]]` | 字符类交集 | d、e 或 f |
| `[a-z&&[^m-p]]` | 字符类减法 | a-l 或 q-z |

字符类只匹配一个字符。`^` 紧跟 `[` 时表示取反，`-` 放在末尾可表示字面连字符。`[A-z]` 还会接受下划线等标点，英文大小写写成 `[A-Za-z]`。

### 3.2 常用预定义字符类

| 正则原文 | 含义或示例 |
| --- | --- |
| `\d`、`\D` | 默认等同于 `[0-9]` 及其补集 |
| `\w`、`\W` | 默认等同于 `[a-zA-Z_0-9]` 及其补集 |
| `\s`、`\S` | 默认匹配空格、制表、换行、垂直制表、换页、回车，或其补集 |
| `\h`、`\R` | 水平空白、换行序列。后者可把 CRLF 当作一次换行 |

`\p{L}` 匹配各语言字母，`\p{Nd}` 匹配十进制数字，`\P{...}` 取属性的补集。`\p{IsHan}` 按 Han 脚本选字符，`\p{InCJKUnifiedIdeographs}` 仅选一个 Unicode 区块。指定单个码点可写 `\x{1F600}`。

### 3.3 量词

| 次数 | 贪婪 | 懒惰 | 占有 |
| --- | --- | --- | --- |
| 零次或一次 | `X?` | `X??` | `X?+` |
| 零次或多次 | `X*` | `X*?` | `X*+` |
| 一次或多次 | `X+` | `X+?` | `X++` |
| 恰好 n 次 | `X{n}` | `X{n}?` | `X{n}+` |
| 至少 n 次 | `X{n,}` | `X{n,}?` | `X{n,}+` |
| n 到 m 次 | `X{n,m}` | `X{n,m}?` | `X{n,m}+` |

量词只修饰前一个单元。`ab+` 匹配一个 a 后跟若干 b，`(?:ab)+` 重复整个 ab。

### 3.4 锚点与边界

| 正则原文 | 匹配的位置 |
| --- | --- |
| `^`、`$` | 默认在输入开头和结尾附近，`$` 也能匹配最后一个行终止符之前。多行模式下可匹配各行首尾 |
| `\A`、`\z` | 输入开始、严格结束 |
| `\Z` | 输入结束或最后一个行终止符之前 |
| `\b`、`\B` | 单词边界、非单词边界。中文分词需要额外规则 |
| `\G` | 上次匹配结束处，首次通常为输入起点，可用来连续读取字段 |

例如，`\bcat\b` 查找单词边界上的 `cat`，不会把 `catalog` 中的 `cat` 当作完整单词。`\b` 是位置，不是空格，其“单词字符”定义也不等同于自然语言中的所有单词字符。

### 3.5 选择与转义

`cat|dog` 在两个分支中选择，`[cat|dog]` 只匹配一个字符，连竖线也算。共用后缀时写 `(?:cat|dog)s`。按从左到右的顺序尝试分支，`Java|JavaScript` 对 `JavaScript` 调用 `find()` 先得到 `Java`，调用 `matches()` 则会继续尝试第二个分支以覆盖整串。

用 `\Q...\E` 可将其中的内容按字面量匹配。动态输入优先使用 `Pattern.quote()`。

Java 编译器先处理字符串转义，正则引擎再解释得到的文本。最常见的错误是少写一个反斜杠。

| 目标 | 正则原文 | Java 字符串 |
| --- | --- | --- |
| 一串数字 | `\d+` | `"\\d+"` |
| 字面点号 | `\.` | `"\\."` |
| 左括号 | `\(` | `"\\("` |
| 一个反斜杠 | `\\` | `"\\\\"` |
| 单词边界 | `\b` | `"\\b"` |
| 连续空白 | `\s+` | `"\\s+"` |
| 第 1 组捕获的原文 | `\1` | `"\\1"` |

在 Java 17 中，`"\b"` 表示退格符，`"\s"` 表示一个普通空格。这两种写法都能编译，却容易让匹配结果偏离预期。

---

## 4. 高级语法

### 4.1 贪婪、懒惰与占有量词

| 类型 | 写法 | 行为 |
| --- | --- | --- |
| 贪婪 | `*`、`+`、`{n,m}` | 尽可能多匹配，必要时可回溯 |
| 懒惰（勉强） | `*?`、`+?`、`{n,m}?` | 尽可能少匹配，仍可回溯 |
| 占有 | `*+`、`++`、`{n,m}+` | 尽可能多匹配，不把已匹配部分交还回溯 |

对 `a1b2b` 执行一次 `find()`，观察最后一个 b 如何影响结果。

- `a.*b` 得到 `a1b2b`。贪婪量词先吃到末尾，再退回一个字符，让末尾的 b 匹配成功。
- `a.*?b` 得到 `a1b`。懒惰量词先尝试零次，逐步扩大到第一个能匹配 b 的位置。
- `a.*+b` 失败。占有量词吃到末尾后不回退，后面的 b 无法匹配。

如果字段由逗号分隔且不允许引号转义，`[^,]*+,` 可一次读到下一个逗号。字符类已经排除逗号，量词无需回退。原子组 `(?>[^,]*),` 在这里有同样效果。

懒惰量词只改变匹配策略，不等于“安全”或“只匹配一个”。占有量词可用于消除不必要的回溯，但必须确认不会改变预期结果。

### 4.2 捕获组、非捕获组与命名组

```regex
(\d{4})-(\d{2})-(\d{2})
```

- `(pattern)`：分组并捕获，便于提取和反向引用。
- `(?:pattern)`：只分组，不捕获，适合只为控制优先级或量词范围的场景。
- `(?<year>\d{4})`：命名捕获组，可用 `matcher.group("year")` 读取。

减少不需要的捕获组可以让模式和组编号更易维护。

### 4.3 反向引用与替换引用

| 用途 | 数字编号 | 命名组 |
| --- | --- | --- |
| 捕获 | `([A-Z]+)` | `(?<word>[A-Z]+)` |
| 模式内要求内容相同 | `\1` | `\k<word>` |
| 在替换模板中输出 | `$1` | `${word}` |
| 匹配后读取 | `m.group(1)` | `m.group("word")` |

命名捕获组也有编号。Java 的组名以英文字母开头，后续只能用英文字母或数字。例如 `orderId` 合法，`order_id` 会触发 `PatternSyntaxException`。

反向引用在正则模式内部引用前面捕获的内容：

```regex
(\d\d)\1
```

该模式查找两个相同的两位数字，例如 `1212`，不会匹配 `1234`。

同一对单词可用名字引用两次。Java 字符串中的反斜杠要转义，替换模板中的美元符号直接保留。

```java
String reduced = "GO GO".replaceAll("(?<word>[A-Z]+) \\k<word>", "${word}"); // GO
```

日期重排见第 6.5 节。若改用编号，按年、月、日依次捕获后，替换模板为 `$3/$2/$1`。

### 4.4 零宽断言（lookaround）

断言只检查当前位置的前后条件，不把检查的字符计入匹配结果。下表统一在 `A12元 B34件` 中查找。

| 类型 | 正则原文 | 结果 |
| --- | --- | --- |
| 正向先行，右边是“元” | `[0-9]{2}(?=元)` | 12 |
| 负向先行，右边没有“元” | `[0-9]{2}(?!元)` | 34 |
| 正向后行，左边是 A | `(?<=A)[0-9]{2}` | 12 |
| 负向后行，左边没有 A | `(?<!A)[0-9]{2}` | 34 |

注意回溯。在 `12元` 中查找 `[0-9]+(?!元)`，可能得到 `1`，因为它后面是 2。若要完整提取后面不跟“元”的数字串，可用 `(?<![0-9])[0-9]+(?![0-9]|元)`。

示例：`\d+(?= USD)` 查找后面跟着 ` USD` 的数字，但结果不包含单位。Java 各版本对后行断言可变长度的支持细节不同，为了兼容和可读性，优先使用固定长度后行断言，复杂场景先确认目标 JDK 行为。

**对照练习：后缀参与匹配吗？**

在 `梦想天空分外蓝啊、分外蓝呀、分外蓝` 上循环调用 `find()`。先预测 `group()`，再用第 2.4 节的工具核对。

| 正则原文 | 次数 | 每次得到的内容 |
| --- | --- | --- |
| `分外蓝(?:啊\|呀)` | 2 | 分外蓝啊、分外蓝呀 |
| `分外蓝(?=啊\|呀)` | 2 | 前两处的“分外蓝” |
| `分外蓝(?!啊\|呀)` | 1 | 最后一处的“分外蓝” |

非捕获组仍会消耗后缀，只是不单独编号。若三个版本都要匹配且尽量保留后缀，可写 `分外蓝(?:啊|呀)?`。把最短分支写在最前面的 `分外蓝|分外蓝啊|分外蓝呀` 会提前匹配成功。

### 4.5 编译标志

Java 把模式直接传给 `Pattern.compile`。其他语言中常见的 `/abc/gi` 可写为 `Pattern.compile("abc", Pattern.CASE_INSENSITIVE)`，再循环 `find()`。

| Pattern 常量 | 内嵌形式 | 效果 |
| --- | --- | --- |
| `CASE_INSENSITIVE` | `(?i)` | 忽略大小写，默认针对 ASCII |
| `UNICODE_CASE` | `(?u)` | 配合 `i` 使用 Unicode 大小写规则 |
| `UNICODE_CHARACTER_CLASS` | `(?U)` | 扩展预定义字符类和 POSIX 字符类，并隐含 `u` |
| `MULTILINE` | `(?m)` | 改变 `^` 和 `$` 的行边界行为 |
| `DOTALL` | `(?s)` | 允许点号匹配行终止符 |
| `COMMENTS` | `(?x)` | 忽略未转义的模式空白，允许用 # 写行注释 |
| `UNIX_LINES` | `(?d)` | 对点号、行首、行尾只认 LF 换行 |
| `CANON_EQ` | 无 | 按 Unicode 规范等价匹配，有额外开销 |
| `LITERAL` | 无 | 将整条模式按字面量处理 |

多个标志用按位或组合，如 `Pattern.MULTILINE | Pattern.CASE_INSENSITIVE`。也可以局部生效，`(?i:java)EE` 能匹配 `JavaEE`，不能匹配 `Javaee`。

```java
String lines = "A\nB";
boolean line = Pattern.compile("(?m)^B$").matcher(lines).find(); // true
boolean span = lines.matches("(?s)A.B");                       // true
boolean ascii = "１２".matches("\\d+");                        // false
boolean unicode = "１２".matches("(?U)\\d+");                 // true
```

### 4.6 中英文混排与字符计数

在 JDK 17 上，默认的 `\w` 只覆盖 ASCII 单词字符，但 `\b` 判断边界时也会考虑汉字等 Unicode 字母。对 `学Java开发` 查找 Java 字符串 `"\\bJava\\b"` 会失败。若业务只要求两侧不能紧邻英文字母、数字或下划线，直接写出这个约束，可避免依赖默认边界行为。

升级对照见 [JDK 19 的 Pattern 文档](https://docs.oracle.com/en/java/javase/19/docs/api/java.base/java/util/regex/Pattern.html)。该版本按 `\w` 与 `\W` 的分界定义 `\b`，默认模式下上例会找到 `Java`。迁移时要用目标 JDK 复测中英文混排输入。

```java
Pattern token = Pattern.compile("(?<![A-Za-z0-9_])Java(?![A-Za-z0-9_])");
boolean mixed = token.matcher("学Java开发").find();     // true
boolean longer = token.matcher("JavaScript").find();   // false
```

另一个常见误区是用 `String.length()` 统计屏幕上的字符。单个 😀 占两个 UTF-16 代码单元，匹配后 `end() - start()` 为 2。若需求是按扩展字素簇计数，可用 `Pattern.compile("\\X").matcher(text).results().count()`。

---

## 5. Java 使用陷阱与工程实践

### 5.1 限定了 region，为什么替换了整串？

`region(from, to)` 适合局部查找，但 [Matcher 的 replaceAll 和 replaceFirst](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/regex/Matcher.html#replaceAll(java.lang.String)) 会先重置匹配器。如果只想改一个字段，先切出字段再替换。

```java
String record = "id=12,qty=34";
Pattern digits = Pattern.compile("[0-9]+");
String all = digits.matcher(record).region(3, 5).replaceAll("**"); // id=**,qty=**
String one = record.substring(0, 3)
    + digits.matcher(record.substring(3, 5)).replaceAll("**")
    + record.substring(5); // id=**,qty=34
```

### 5.2 配置文件中的反斜杠

同样是按点号拆分，传给正则引擎的内容必须是 `\.`。下面是交给 [Properties.load](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/Properties.html#load(java.io.Reader)) 读取的文件原文。

```properties
separator=\\.
```

只写 `separator=\.` 时，加载器会丢弃反斜杠，剩下的点号匹配任意普通字符。排查时用 `p.pattern()` 核对加载结果，再用 `a.b` 和 `abc` 验证拆分应分别得到两个和一个字段。

### 5.3 零长度匹配与可选量词

对 `ba` 循环查找 `a*`，会得到 `[0,0)`、`[1,2)`、`[2,2)`。首尾两次都成功，结果为空串。连续调用无参 `find()` 会自动推进。若每次都用 `find(m.end())` 重新搜索，空匹配会在同一位置反复出现。需要非空结果时可改用 `a+`。

### 5.4 跨平台处理换行

`split("\\n")` 读取 Windows 文本时可能在字段末尾留下回车。若要按换行序列切分并保留末尾空行，可以用下面的写法。

```java
String[] rows = "A\r\nB\n".split("\\R", -1); // ["A", "B", ""]
```

### 5.5 动态搜索词和动态替换值

如果用户输入的是普通文本，优先用 `contains`、`indexOf` 或 `String.replace`。需要拼进正则时，分别处理模式和替换文本。

```java
String key = "a.b";
String value = "$5";
String result = "a.b axb".replaceAll(
    Pattern.quote(key), Matcher.quoteReplacement(value));
// $5 axb
```

`Pattern.quote` 使点号按字面匹配。`Matcher.quoteReplacement` 使美元符号和反斜杠按原样输出。整条模式都按字面处理时也可使用 `Pattern.LITERAL`。

### 5.6 选择合适的解析方式

HTML 的嵌套、实体和属性引号交给 HTML 解析器处理，例如 Jsoup。XML 使用对应的 XML 解析器。日期合法性见第 7.1 节，网址拆分见第 7.5 节，本目录链接提取的反例见第 8.5 节。

### 5.7 回溯与 ReDoS

含重叠选择或嵌套量词的模式可能在失败输入上尝试大量路径，例如：

```regex
(a+)+b
```

当输入是很长的一串 `a`、末尾没有 `b` 时，回溯成本可能急剧增加。防护建议：

1. 尽量避免嵌套、可重叠的贪婪量词和冗余分支。
2. 让字符集合互斥、表达式边界明确，可考虑占有量词或原子组，但先验证正确性。
3. 对用户可控输入限制长度，并对关键表达式进行压力测试。
4. 不要只用正常样例测试，包含超长、重复字符和近似匹配失败的输入。

对上面的例子，只需判断整串是否通过时，`a+b` 就能表达同一需求。读取逗号前的非空字段时，可写 `[^,]+` 来明确终点。

### 5.8 按报错和异常结果排查

| 现象 | 优先检查 |
| --- | --- |
| 编译模式时报 `PatternSyntaxException` | 用 `getDescription()`、`getPattern()`、`getIndex()` 查看原因、模式和错误位置。位置未知时为 -1 |
| 读取编号组时报 `IndexOutOfBoundsException` | 合法编号为 0 到 `groupCount()`。非捕获组不占编号 |
| 替换时报 `IllegalArgumentException` | 检查组名是否存在、模板是否含孤立的 `$`。动态字面值见第 5.5 节 |
| 读取分组时报 `IllegalStateException` | 最近一次匹配是否成功？循环结束时最后一次 `find()` 已返回 false |
| 只匹配到一部分 | 校验是否误用 `find()`？分支顺序是否让短分支先成功？ |
| 跨行匹配失败 | 需要点号跨行用 `(?s)`，需要逐行定位用 `(?m)` |
| 数据量增大时明显变慢 | 检查嵌套量词、重叠分支和过长输入，尤其测试接近成功但末尾失败的情况 |

---

## 6. 常见实战例子

以下示例用于说明常见写法，需根据具体业务规则调整。

### 6.1 提取年份和命名日期字段

```java
Pattern datePattern = Pattern.compile(
        "(?<![0-9])(?<year>[0-9]{4})-(?<month>[0-9]{2})-(?<day>[0-9]{2})(?![0-9])");
Matcher dateMatcher = datePattern.matcher("上线日期：2025-12-04");

if (dateMatcher.find()) {
    System.out.println(dateMatcher.group("year"));  // 2025
    System.out.println(dateMatcher.group("month")); // 12
    System.out.println(dateMatcher.group("day"));   // 04
}
```

首尾的断言阻止从 `12025-12-04` 或 `2025-12-041` 截取日期。要判断闰年和每月天数，用第 7.1 节的 `validDate`。

### 6.2 校验中国大陆手机号的常见形状

```java
String phone = "13800138000";
boolean looksLikeMainlandMobile = phone.matches("1[3-9][0-9]{9}");
```

这是格式筛选示例，不保证号码已分配、可用或属于某个人。

### 6.3 校验有限格式的十进制整数或小数

```java
String input = "+12.50";
String decimalPattern = "[+-]?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?";
boolean validShape = input.matches(decimalPattern);
```

这个版本允许正负号。第 7 节表格中的十进制规则只允许负号。两者均不接受前导零（除 `0` 本身）、千位分隔符或 `.5` 这样的简写。金额和精度语义建议结合 `BigDecimal` 与业务校验处理。

### 6.4 提取独立单词并记录位置

```java
Pattern wordPattern = Pattern.compile("\\b[A-Za-z]+\\b");
Matcher wordMatcher = wordPattern.matcher("Java regex is useful");

while (wordMatcher.find()) {
    System.out.printf("%s: %d..%d%n",
            wordMatcher.group(), wordMatcher.start(), wordMatcher.end());
}
```

如需匹配中文或其他语言的“词”，需要重新定义字符边界，`\b` 和 `[A-Za-z]` 示例只适合这里的英文场景。

### 6.5 用命名组重排日期，用反向引用去重

```java
String date = "2024-03-08".replaceAll(
    "(?<y>[0-9]{4})-(?<m>[0-9]{2})-(?<d>[0-9]{2})",
    "${d}/${m}/${y}"); // 08/03/2024

String compact = "我我学学学Java".replaceAll("(.)\\1+", "$1"); // 我学Java
String words = "go go go home".replaceAll(
    "\\b([A-Za-z]+)(?:\\s+\\1)+\\b", "$1"); // go home
```

`replaceFirst` 只改第一处，`replaceAll` 改全部，两者都返回新字符串。字符去重会把“谢谢”改成“谢”，只适合明确需要压缩连续字符的输入。单词去重若不能跨行，把 `\\s+` 改成 `\\h+`。

### 6.6 按多个分隔符拆分

```java
String[] fields = "Tom#18;Beijing".split("[#;]");
```

`String.split()` 的参数是正则表达式。若分隔符本身是用户输入的任意文本，应先用 `Pattern.quote()` 构造安全模式。

| Java 调用 | 结果 |
| --- | --- |
| `"a,,b,".split(",")` | `["a", "", "b"]` |
| `"a,,b,".split(",", -1)` | `["a", "", "b", ""]` |
| `"a,,b,".split(",", 2)` | `["a", ",b,"]` |
| `"a, b；c".split("[,，;；\\s]+")` | `["a", "b", "c"]` |
| `"a.b".split("\\.")` | `["a", "b"]` |

默认 `limit=0` 丢弃尾部空字段，负数保留，正数限制结果数量。分隔符后加 `+` 会合并连续分隔符，读取定长列时要留意空列。 对带引号、转义或字段内换行的 CSV，应使用 CSV 解析器。

### 6.7 逐次计算替换值

把每个数量加一，同时保留原有的商品名、空格和标点。约定数量紧跟在水平空白和小写 x 后，包含 1～3 位数字，后面是中文逗号、句号或输入结尾。这能避开商品名 `box2`，也不会把 `x2.5` 改成 `x3.5`。 假定数量无多余前导零，999 加一后会输出四位的 1000。

```java
Matcher items = Pattern.compile("(?<=\\h)x(0|[1-9][0-9]{0,2})(?=[，。]|\\z)")
    .matcher("茶 x2，咖啡 x10。");
StringBuffer out = new StringBuffer();
while (items.find()) {
    int next = Integer.parseInt(items.group(1)) + 1;
    items.appendReplacement(out, "x" + next);
}
items.appendTail(out);
System.out.println(out); // 茶 x3，咖啡 x11。
```

`appendReplacement` 依次写入前面尚未复制的文本和当前替换值。`appendTail` 补齐最后一处匹配后的内容，漏掉它会丢失句号。
### 6.8 用反向引用找对称数字

四位数的第 3 位须等于第 2 位，第 4 位须等于第 1 位。写成正则就是先捕获两位，再按相反顺序引用。

```java
Pattern mirror = Pattern.compile("(?<![0-9])([0-9])([0-9])\\2\\1(?![0-9])");
var hits = mirror.matcher("1221 1111 123213 1234").results()
    .map(MatchResult::group).toList(); // [1221, 1111]
```

两组允许捕获相同的数字，所以 `1111` 也符合规则。若要求前两位不同，可在第一组后面插入负向断言 `(?!\1)`。两端的数字断言用来避免从长编号里截出四位。

### 6.9 分两步清理文本，再按版本替换

```java
String raw = "我...我要....学学学学....编程java！";
String joined = raw.replace(".", "");                // 我我要学学学学编程java！
String clean = joined.replaceAll("(.)\\1+", "$1"); // 我要学编程java！

String versions = "JDK1.3、JDK1.4、JDK1.30、JDK1.5";
String normalized = versions.replaceAll("(JDK)1\\.[34](?![0-9.])", "$1");
// JDK、JDK、JDK1.30、JDK1.5
```

清理顺序会影响结果。先去掉点号，两个“我”才会相邻。对版本号，点号需要按字面匹配，末尾断言阻止把 `1.30` 或 `1.3.1` 的前缀一起替换。这里假设输入只含格式固定的版本列表。

---

## 7. 常见业务规则与边界

本节共 51 条带正反例的规则。先看常用格式，再按需查找[数字与字符](#72-数字与字符)、[时间与编号](#73-时间联系方式与编号)、[网络与文件](#74-网络文件与编码)和 [IPv4 与网址](#75-分段判断-ipv4端口和网址)。

下表均按 `matches()` 使用。最后一列给出一个应当失败的输入，便于修改规则时做回归测试。

| 需求 | 正则原文 | 通过 | 拒绝 |
| --- | --- | --- | --- |
| 正整数，无前导零 | `[1-9][0-9]*` | 12 | 012 |
| 十进制数，可带负号，不接受加号或多余前导零 | `-?(?:0\|[1-9][0-9]*)(?:\.[0-9]+)?` | -0.5 | .5 |
| 非负金额，最多两位小数 | `(?:0\|[1-9][0-9]*)(?:\.[0-9]{1,2})?` | 19.90 | 19.900 |
| 字母开头的 4～16 位账号 | `[A-Za-z][A-Za-z0-9_]{3,15}` | java_8 | 8java |
| 仅汉字 | `\p{IsHan}+` | 学习 | Java学习 |
| 大陆手机号常见格式 | `1[3-9][0-9]{9}` | 13800138000 | 12800138000 |
| 六位邮编格式 | `[0-9]{6}` | 100000 | 10000 |
| 邮箱粗筛 | `(?U)[^\s@]+@[^\s@.]+(?:\.[^\s@.]+)+` | a@b.cn | a@@b.cn |
| 日期外形 | `[0-9]{4}-[0-9]{2}-[0-9]{2}` | 2024-02-29 | 2024-2-9 |
| 24 小时时分 | `(?:[01][0-9]\|2[0-3]):[0-5][0-9]` | 23:59 | 24:00 |
| 三段版本号 | `[0-9]+(?:\.[0-9]+){2}` | 1.2.3 | 1.2 |
| RGB 十六进制颜色 | `#(?:[0-9a-fA-F]{3}){1,2}` | #09f | #09ff |
| 冒号分隔的 MAC 地址 | `(?i)[0-9a-f]{2}(?::[0-9a-f]{2}){5}` | 00:11:22:AA:BB:CC | 00:11:22 |
| 图片文件名后缀 | `(?i).+\.(?:jpe?g\|png\|gif)` | a.JPG | a.jpg.exe |

### 7.1 从日期格式检查到日历校验

`2023-02-29` 满足日期外形，日历上却没有这一天。先限制为四位年、两位月和两位日，再让 `LocalDate.parse` 检查日历规则。该方法按 ISO 年份处理，允许 `0000` 年，业务若只接受公元 1 年起的日期，需另加限制。

```java
static boolean validDate(String s) {
    if (s == null || !s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
        return false;
    }
    try {
        java.time.LocalDate.parse(s);
        return true;
    } catch (java.time.format.DateTimeParseException e) {
        return false;
    }
}
```
### 7.2 数字与字符

| 需求 | 正则原文 | 通过 | 拒绝 |
| --- | --- | --- | --- |
| 整数，允许 0，拒绝负零 | `(?:0\|-?[1-9][0-9]*)` | `0` | `-0` |
| 负整数 | `-[1-9][0-9]*` | `-12` | `-01` |
| 非负整数 | `(?:0\|[1-9][0-9]*)` | `123` | `-1` |
| 非正整数 | `(?:0\|-[1-9][0-9]*)` | `-10` | `1` |
| 恰好一位小数 | `-?(?:0\|[1-9][0-9]*)\.[0-9]` | `-0.1` | `0.10` |
| 必须有小数部分 | `-?(?:0\|[1-9][0-9]*)\.[0-9]+` | `0.00` | `1.` |
| 同一个数字连续至少两次 | `([0-9])\1+` | `777` | `778` |
| 同一段非空单行文本重复至少两次 | `(.+?)\1+` | `abcabc` | `abca` |
| 全大写英文 | `[A-Z]+` | `ABC` | `Abc` |
| 只含汉字或半角数字 | `[\p{IsHan}0-9]+` | `第2章` | `A2` |
| 汉字、英文、数字或下划线 | `[\p{IsHan}A-Za-z0-9_]+` | `课程_JDK17` | `JDK-17` |
| 非空且不含英文字母 | `[^A-Za-z]+` | `中文123` | `中文A` |
| 可打印 ASCII，含空格 | `[\x20-\x7E]+` | `A 1` | `Ａ` |
| 全角英文字母或数字 | `[Ａ-Ｚａ-ｚ０-９]+` | `Ａ９` | `A9` |

**调整规则时先约定输入范围。** 数字必填用 `[0-9]+`，改成星号就允许空串。固定六位用 `[0-9]{6}`，至少六位用 `[0-9]{6,}`，六至八位用 `[0-9]{6,8}`。正负小数可以先通过第 6.3 节的格式检查，再用 `new java.math.BigDecimal(input).signum()` 区分正、负、零，避免把 `-0.00` 判成负数。

### 7.3 时间、联系方式与编号

| 需求 | 正则原文 | 通过 | 拒绝 |
| --- | --- | --- | --- |
| 24 小时时分秒 | `(?:[01][0-9]\|2[0-3]):[0-5][0-9]:[0-5][0-9]` | `00:00:00` | `24:00:00` |
| 12 小时时间，含 AM 或 PM | `(?i)(?:0?[1-9]\|1[0-2]):[0-5][0-9] (?:AM\|PM)` | `9:30 pm` | `13:30 PM` |
| 手机号，可带 +86 或 0086 | `(?:(?:\+\|00)86)?1[3-9][0-9]{9}` | `+8613800138000` | `8613800138000` |
| 固话，约定区号和连字符必填 | `0[0-9]{2,3}-[0-9]{7,8}` | `010-12345678` | `01012345678` |
| 汉字姓名，可用间隔号分段 | `\p{IsHan}+(?:·\p{IsHan}+)*` | `阿·明` | `阿··明` |
| 英文姓名，允许空格、撇号和短横线 | `[A-Za-z]+(?:[ '-][A-Za-z]+)*` | `O'Neil` | `-Neil` |
| 车次子集，大写字母加数字 | `[GCDZTKS][0-9]{1,4}` | `G123` | `G12345` |
| 15 位设备编号外形 | `[0-9]{15}` | `123456789012345` | `12345` |
| 18 位身份证号外形 | `[1-9][0-9]{16}[0-9Xx]` | `12345620000101001X` | `12345620000101001Z` |
| 信用代码字符与长度 | `[0-9A-HJ-NPQRTUWXY]{18}` | `91310000AAAAAAAAAA` | `91310000AAAAAAAAAI` |
| QQ 号风格的数字账号 | `[1-9][0-9]{4,}` | `12345` | `01234` |
| 微信号风格的账号 | `[A-Za-z][A-Za-z0-9_-]{5,19}` | `java_8` | `8java_` |
| 市场前缀加六位代码 | `(?i)(?:sh\|sz)[0-9]{6}` | `sh600000` | `sz123` |
| 仅接受 16 或 19 位的卡号字段 | `[0-9]{16}(?:[0-9]{3})?` | `1234567890123456` | `12345678901234567` |

姓名、账号、设备编号和证件示例仅代表表内约定。姓名可能含其他文字或符号，证件还涉及日期和校验位。

### 7.4 网络、文件与编码

| 需求 | 正则原文 | 通过 | 拒绝 |
| --- | --- | --- | --- |
| 单个 ASCII 主机标签 | `[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?` | `api-01` | `api-` |
| 十六进制串，不带前缀 | `[0-9A-Fa-f]+` | `a0FF` | `0xFF` |
| 32 位十六进制串，如 MD5 文本 | `(?i)[0-9a-f]{32}` | `0123456789abcdef0123456789ABCDEF` | `abc` |
| UUID 分段外形 | `(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}` | `123e4567-e89b-12d3-a456-426614174000` | `1-2-3-4-5` |
| 标准 Base64，非空且按需补齐 | `(?=.)(?:[A-Za-z0-9+/]{4})*+(?:[A-Za-z0-9+/]{2}==\|[A-Za-z0-9+/]{3}=)?` | `YQ==` | `YQ=` |
| 常见视频后缀 | `(?i).+\.(?:mp4\|webm\|mov\|mkv)` | `a.MP4` | `a.mp4.tmp` |
| 常见文档后缀 | `(?i).+\.(?:docx?\|pdf\|txt)` | `a.docx` | `aXpdf` |
| 小写 Java 包名约定 | `[a-z][a-z0-9_]*(?:\.[a-z][a-z0-9_]*)*` | `com.demo.v2` | `com..demo` |
| IPv4 前缀长度，十进制 | `(?:[0-9]\|[12][0-9]\|3[0-2])` | `32` | `33` |

Base64 表格只检查标准字母表、分组和补位形状，读取数据时再用 `java.util.Base64.getDecoder().decode(value)`。若输入是 Data URL，先分离前缀和负载。

### 7.5 分段判断 IPv4、端口和网址

把地址拆成四段，用同一条短规则判断各段外形，再做数值比较。这里拒绝多余前导零，端口按服务配置要求只接受 1～65535。

```java
private static final Pattern OCTET = Pattern.compile("0|[1-9][0-9]{0,2}");

static boolean validIPv4(String ip) {
    if (ip == null || ip.length() > 15) return false;
    String[] parts = ip.split("\\.", -1);
    if (parts.length != 4) return false;
    for (String part : parts) {
        if (!OCTET.matcher(part).matches() || Integer.parseInt(part) > 255) {
            return false;
        }
    }
    return true;
}

static boolean validPort(String port) {
    return port != null && port.matches("[1-9][0-9]{0,4}")
        && Integer.parseInt(port) <= 65535;
}
```

| 方法 | 应通过 | 应拒绝 |
| --- | --- | --- |
| `validIPv4` | `0.0.0.0`、`192.168.1.255` | `192.168.1.256`、`1.2.3.4.`、`001.2.3.4` |
| `validPort` | `1`、`65535` | `0`、`080`、`65536` |

对完整网址，以 `https://example.org:8443/images/a.JPG?size=2#preview` 为例。先分离结构，再判断文件后缀，就不会把查询参数当作文件名的一部分。

```java
var uri = java.net.URI.create("https://example.org:8443/images/a.JPG?size=2#preview");
String host = uri.getHost();   // example.org
int port = uri.getPort();      // 8443，未指定时为 -1
String path = uri.getPath();   // /images/a.JPG
boolean image = Pattern.compile("(?i)\\.(?:jpe?g|png|gif)\\z").matcher(path).find();
```

外部输入要处理 `URI.create` 抛出的 `IllegalArgumentException`，检查协议、主机及路径是否符合业务要求。含 IPv6 的网址如 `https://[2001:db8::1]:8443/a`，地址内部已有冒号，不能靠 `split(":")` 区分主机和端口。

### 7.6 其他速查场景如何处理

| 场景 | 建议 |
| --- | --- |
| 日期加时间 | 固定格式如 `2024-02-29T23:59:59` 可直接用 `java.time.LocalDateTime.parse`，输入含时区偏移时选择对应类型 |
| 车牌、历史证件格式、银行卡 | 先区分业务接受的类别，再分别处理长度、字符范围和校验位。避免用单一长度覆盖所有类型 |
| 密码组合条件 | 练习先行断言可用 `(?=.*[A-Za-z])(?=.*[0-9])[A-Za-z0-9]{8,16}`，它只检查这个练习约定的组合与长度 |
| Windows 与 Linux 路径 | 处理本机路径用 `java.nio.file.Path`。读取异平台路径时先明确分隔符和盘符约定，文件存在性需要单独检查 |
| Java 包名 | 表中规则只覆盖小写命名约定。需判断语言层面的合法性时可用 `javax.lang.model.SourceVersion.isName(name)`，例如 `com.class` 会被拒绝 |
| SQL、下载链接及其他协议 | SQL 关键字匹配只能用于文本分类。磁力、ED2K、迅雷等链接可先按协议前缀分类，再按各自格式解析内容 |

---

## 8. Java 后端开发实战

### 8.1 接口入参校验与空值处理

假设订单号固定为大写 `OD-` 加八位半角数字。用字符串接收，保留前导零。纯 Java 服务层可以把规则定义在类中，多次调用只编译一次。

```java
private static final Pattern ORDER_NO = Pattern.compile("OD-[0-9]{8}");

static boolean validOrderNo(String value) {
    return value != null && ORDER_NO.matcher(value).matches();
}
```

| 输入 | 预期 | 检查点 |
| --- | --- | --- |
| `OD-00001234` | true | 保留前导零 |
| `null`、空串、纯空格 | false | 必填 |
| `OD-1234567`、`OD-123456789` | false | 长度上下界 |
| `OD-１２３４５６７８` | false | 排除全角数字 |
| `"OD-12345678\n"` | false | 排除末尾换行 |

在使用 Jakarta Validation 的 Spring MVC 项目中，可以把同一约束声明在请求对象上。下例需要校验 API、校验实现和 Spring MVC，单独安装 JDK 无法运行。

```java
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record OrderRequest(
    @NotBlank(message = "请填写订单号")
    @Pattern(regexp = "OD-[0-9]{8}", message = "订单号应为 OD- 加八位数字")
    String orderNo
) {}
```

在控制器方法中使用 `@Valid @RequestBody OrderRequest request`，其中 `@Valid` 来自 `jakarta.validation`。单独使用 `@Pattern` 会放行 `null`，必填字段要另加约束。空串可能同时触发两条提示。注意注解 `Pattern` 与正则类 `java.util.regex.Pattern` 同名，同一文件混用时可将其中一个写成全限定名。

参考 [Jakarta Validation 规范第 8.19 节](https://jakarta.ee/specifications/bean-validation/3.1/jakarta-validation-spec-3.1.pdf#page=236) 和 [Spring MVC 参数校验](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-controller/ann-validation.html)。

### 8.2 从日志中提取指定字段

假设日志由ASCII 空白分隔的 `key=value` 组成，字段值不含空格。只提取独立的 `orderId`，防止误取 `old_orderId` 或截断过长的值。

```java
String log = "old_orderId=OD-00000001 orderId=OD-00000002 orderId=OD-123456789";
Pattern field = Pattern.compile("(?<!\\S)orderId=(OD-[0-9]{8})(?!\\S)");
var ids = field.matcher(log).results()
    .map(hit -> hit.group(1))
    .toList(); // [OD-00000002]
```

`(?<!\S)` 要求前面没有非空白字符，行首也可以。`(?!\S)` 同理限定右侧。Java 9 起可用 `results()` 得到匹配结果流，Java 16 起可用 `Stream.toList()`。若日志是 JSON，应按字段解析，以免把字符串值里的相似文本当成字段。

### 8.3 批量筛选时区分“包含”和“整串符合”

这里复用第 8.1 节定义的 `ORDER_NO`。

```java
var inputs = java.util.stream.Stream.of(null, "OD-00001234", "备注OD-00001234")
    .filter(java.util.Objects::nonNull)
    .filter(ORDER_NO.asMatchPredicate())
    .toList(); // [OD-00001234]
```

`asPredicate()` 对应 `find()`，也会保留带“备注”的那条。`asMatchPredicate()` 从 Java 11 起可用，对应 `matches()`。Java 8 可改用 `s -> ORDER_NO.matcher(s).matches()` 和 `collect(java.util.stream.Collectors.toList())`。

### 8.4 替换模板中的变量

只识别形如 `{name}` 的占位符，未提供的变量保持原样。Java 9 起可用函数计算每处替换值。即使由函数返回，替换内容仍按替换模板解释。

```java
var vars = java.util.Map.of("price", "$5", "path", "C:\\tmp");
Pattern slot = Pattern.compile("\\{([A-Za-z][A-Za-z0-9_]*)\\}");
String filled = slot.matcher("{price} {path} {other}").replaceAll(hit ->
    Matcher.quoteReplacement(vars.getOrDefault(hit.group(1), hit.group())));
// $5 C:\tmp {other}
```

这里要保护动态值中的美元符号和反斜杠。若有意使用第 6 节的 `$1` 分组引用，就应保留该模板的特殊含义。

### 8.5 对照本目录代码排查问题

| 代码位置 | 可复现的情况 | 改进建议 |
| --- | --- | --- |
| [RegexUtils.java](RegexUtils.java) 的 `findGroup` | `findGroup("A1", "A([0-9])", 2)` 只有一组，匹配成功后读取第 2 组会抛出 `IndexOutOfBoundsException`。传 0 又会被工具方法拒绝 | 先约定是否支持整次匹配，再校验编号上限。至少要把非法编号与正常查找结果区分开 |
| 同文件的 `isIpAddress` | `001.002.003.004` 会通过 | 如果协议禁止前导零，按第 7 节分段验证，并拒绝长度大于 1 且以 0 开头的段 |
| [XmlRegexParser.java](XmlRegexParser.java) 的 `extractLinks` | `<a href = "a">甲</a>` 会漏掉，`<a data-href="b">乙</a>` 会误取，`<a href=c>丙</a>` 会取到空地址 | 用 HTML 解析器选择带 href 属性的 a 元素，分别读取属性和可见文字。相对地址需结合基准 URI 解析 |

一个可选的工具方法设计是把参数错误与“未找到”分开。下面允许读取第 0 组，约定输入和模式非空，无匹配或可选组未参与时返回空 Optional。若要区分后两种状态，可直接返回匹配快照并让调用方检查分组。

```java
static java.util.Optional<String> firstGroup(String input, Pattern rule, int index) {
    Matcher m = rule.matcher(input);
    if (index < 0 || index > m.groupCount()) {
        throw new IllegalArgumentException("无效的分组编号 " + index);
    }
    return m.find() ? java.util.Optional.ofNullable(m.group(index))
                    : java.util.Optional.empty();
}
```

### 8.6 批量导入时拒绝跳过坏字段

导入一行 `商品编号:数量` 数据时，单用 `find()` 可能跳过非法内容。例如 `A:2,?,B:3` 仍能提取两个合法片段。若约定整行必须有效，先用 `matches()` 检查整行，再逐项提取。下面用 `\G` 演示另一种做法，在一次提取中记录已读位置并报告第一个未通过校验的字段。

```java
private static final Pattern ITEM =
    Pattern.compile("\\G(?:\\A|(?<=[0-9]),)([A-Z]{1,8}):([1-9][0-9]{0,3})(?=,|\\z)");

static int totalQuantity(String row) {
    if (row == null || row.isEmpty()) throw new IllegalArgumentException("空行");
    Matcher item = ITEM.matcher(row);
    int total = 0;
    int from = 0;
    while (item.find()) {
        total = Math.addExact(total, Integer.parseInt(item.group(2)));
        if (item.end() == row.length()) return total;
        from = item.end() + 1;
    }
    throw new IllegalArgumentException("字段错误，起始索引 " + from);
}
```

`A:2,B:3` 得到 5。`A:2,?,B:3` 与 `A:2,` 都在索引 4 报错。数量限定为 1～9999。`\G` 让下次匹配只能从上一次结束处开始，第一项从 `\A` 开始，后续项只消费紧跟数字的逗号，防止接受开头的空字段。末尾断言要求数量后面紧跟逗号或到达行尾。处理数据库导入时，在整行校验成功后再写入，避免只写入前半行。

### 8.7 日志中只处理指定字段

如果能拿到结构化字段，优先在拼接日志之前处理。下面仅针对约定的空白分隔日志格式，保留手机号前三位和后四位。

```java
Pattern mobile = Pattern.compile("(?<!\\S)(phone=1[3-9][0-9])[0-9]{4}([0-9]{4})(?!\\S)");
String masked = mobile.matcher("phone=13800138000 id=13800138000")
    .replaceAll("$1****$2"); // phone=138****8000 id=13800138000
```

这条规则会跳过带国家码、分隔符或引号的值。若字段必须脱敏，遇到未知格式应省略该字段，避免原文进入日志。

更多 API 细节可查阅 JDK 17 的 [Pattern](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/regex/Pattern.html) 和 [Matcher](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/regex/Matcher.html)。

---

## 9. 常见面试题与自测

### Q1：`matches()`、`find()` 和 `lookingAt()` 有什么区别？

- `matches()`：整段完全匹配。
- `find()`：在任意位置查找下一个子串匹配。
- `lookingAt()`：从当前匹配区域开头开始匹配，不要求匹配到结尾。

### Q2：捕获组从哪里开始编号？`group(0)` 是什么？

捕获组按左括号出现顺序从 1 开始编号，`group(0)` 是整个匹配。`(?:...)` 不捕获、不计入组编号。

### Q3：正则里的 `\1` 与替换字符串里的 `$1` 有何不同？

`\1` 在模式内部引用此前捕获的内容，`$1` 在替换文本中插入第一个捕获组。Java 源码中正则反斜杠还要额外转义，例如 `"\\1"`。

### Q4：贪婪、懒惰、占有量词的区别？

贪婪量词先尝试较长匹配，失败时可回溯，懒惰量词先尝试较短匹配，失败时仍可扩展，占有量词不回溯已消费的内容。它们不仅影响性能，也会影响结果。

### Q5：`Pattern` 和 `Matcher` 是否线程安全？

`Pattern` 可复用并安全共享，`Matcher` 保存可变匹配状态，不应由多个线程同时共享。

### Q6：`Pattern.quote()` 与 `Matcher.quoteReplacement()` 分别解决什么问题？

- `Pattern.quote()`：把字符串安全地作为**模式中的字面量**。
- `Matcher.quoteReplacement()`：把字符串安全地作为**替换文本中的字面量**。

### Q7：什么是 ReDoS？如何减轻风险？

ReDoS 是由高复杂度正则回溯导致的拒绝服务风险。避免重叠嵌套量词，限制输入长度，审查失败路径，并对恶意形状的长输入进行性能测试。

### Q8：为什么通常不使用正则解析完整 HTML？

HTML 可嵌套且允许多种合法写法，字符串模式难以正确处理整个语法。使用 HTML 解析器能处理结构、属性、实体和异常格式，正则只适合边界明确的局部文本任务。

### 三道自测题

1. 对 `abc123` 使用 `[0-9]+`，哪种方法能成功？如何拿到数字起点？
2. 如何在 `12345` 中依次拿到 `123`、`234`、`345`？
3. 对 `a.b.` 按点号拆分，如何保留最后一个空字段？

<details>
<summary>展开答案</summary>

1. 调用 `find()`，成功后读取 `start()`，结果为 3。
2. 用 `Pattern.compile("(?=([0-9]{3}))")` 循环 `find()`，每次读取 `group(1)`。先行断言本身宽度为零，第 0 组为空串，第 1 组保存三位数字。
3. 使用 `"a.b.".split("\\.", -1)`，得到 `["a", "b", ""]`。

</details>

---

## 10. 一页速查表

| 类别 | 常用写法 |
| --- | --- |
| 任意字符 | `.`（默认不含行终止符） |
| 数字 / 空白 / 单词字符 | `\d` / `\s` / `\w` |
| 字符集合 / 取反集合 | `[abc]` / `[^abc]` |
| 重复 0+ / 1+ / 可选 | `*` / `+` / `?` |
| 指定重复次数 | `{n}`、`{n,}`、`{n,m}` |
| 懒惰 / 占有后缀 | `*?` / `*+`（其他量词同理） |
| 捕获 / 非捕获分组 | `(…)` / `(?:…)` |
| 分支 | `A\|B` |
| 单词边界 | `\b` |
| 正向先行 / 负向先行 | `(?=…)` / `(?!…)` |
| 正向后行 / 负向后行 | `(?<=…)` / `(?<!…)` |
| Java 整串校验 | `matcher.matches()` 或 `String.matches()` |
| Java 子串查找 | `while (matcher.find())` |
| Java 提取分组 | 成功匹配后调用 `group(n)` |
| Java 模式字面量 | `Pattern.quote(text)` |
| Java 替换字面量 | `Matcher.quoteReplacement(text)` |
| Java 多行锚点 / 点号跨行 | `MULTILINE` / `DOTALL` |

---

## 11. 学习资料来源

本汇总根据本目录中的课程笔记、速查表及 Java 示例重新组织：

- [Orcel课程-正则表达式.md](./Orcel课程-正则表达式.md)：Java `Pattern` / `Matcher` API、字符类、量词、捕获组、边界、标志和 Unicode。
- [正则表达式深入学习 _韩顺平.md](./正则表达式深入学习%20_韩顺平.md)：匹配过程、分组、反向引用、断言和 Java 示例。
- [基础正则表达式速查表.md](./基础正则表达式速查表.md)：常用语法及业务格式示例。
- [RegexUtils.java](./RegexUtils.java)：Java 中校验、查找、提取和替换的示例方法。
- [XmlRegexParser.java](./XmlRegexParser.java)：使用分组提取链接的示例，其正则只适用于特定输入，不应视为通用 HTML 解析方案。

原笔记还列出了[韩顺平课程视频](https://www.bilibili.com/video/BV1Eq4y1E79W)、[配套代码](https://github.com/CoderBleu/learn_regular)、[Regulex 可视化工具](https://jex.im/regulex/)和 [regex101 在线调试工具](https://regex101.com/)。在线演示的引擎可能与 Java 不同，尤其是反向引用、字符类交集和 Unicode 边界，最终可用第 2.4 节的工具复测。

业务正则仅作为起点。上线前请根据目标 JDK、输入范围和实际业务规则编写测试，并确认性能与边界行为。
