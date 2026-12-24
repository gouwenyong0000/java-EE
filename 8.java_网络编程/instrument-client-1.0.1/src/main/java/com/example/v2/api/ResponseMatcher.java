package com.example.v2.api;

import com.example.v2.core.model.Response;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 策略模式。调用者为每条命令选择应答条件，接收线程对已解码的完整帧进行判断。
 * 有推送的设备应尽量匹配明确的指令前缀或序号，any() 可能把无关的第一帧当成应答。
 * <p>
 * 该接口采用函数式接口设计，可以方便地使用 lambda 表达式或方法引用来定义匹配逻辑。
 * 主要用途是在等待响应时，根据响应内容判断其是否属于当前请求。
 * 匹配在接收线程上执行，应快速返回，不能等待同一客户端的响应。
 * 当前客户端协议没有请求 ID，同一客户端同一时刻只允许一个请求等待响应。
 *
 * <p>使用示例：</p>
 * <pre>{@code
 * // 使用内置工厂方法
 * ResponseMatcher matcher = ResponseMatcher.contains("OK");
 * ResponseMatcher matcher2 = ResponseMatcher.equalsText("ERROR");
 * ResponseMatcher matcher3 = ResponseMatcher.regex("^DATA:.*$");
 *
 * // 使用 lambda
 * ResponseMatcher matcher4 = response -> response.text().contains("success");
 * }</pre>
 *
 * @see Response
 * @see InstrumentClient#sendAndMatch(com.example.v2.core.model.Command, ResponseMatcher, java.time.Duration)
 */
@FunctionalInterface
public interface ResponseMatcher {

    /**
     * 判断给定响应是否符合匹配条件。
     *
     * @param response 要检查的响应，不能为空
     * @return 如果响应符合匹配条件返回 true，否则返回 false
     */
    boolean matches(Response response);

    /**
     * 创建一个始终返回 true 的匹配器，接受任何响应。
     * <p>
     * 适用于只有一个请求且关心任何响应结果的场景。
     *
     * @return 匹配任何响应的 ResponseMatcher 实例
     */
    static ResponseMatcher any() {
        // ① 接受交给当前请求的第一帧。仪器可能主动推送时，过宽的条件也可能把推送当成应答。
        return r -> true;
    }

    /**
     * 创建一个匹配包含指定文本的响应的匹配器。
     * <p>
     * 使用 UTF-8 编码进行文本比较。
     *
     * @param text 要查找的文本，不能为空
     * @return 匹配包含指定文本的 ResponseMatcher 实例
     * @throws NullPointerException 如果 text 为空
     */
    static ResponseMatcher contains(String text) {
        // ① 未指定字符集时选用 UTF-8，复用带编码参数的子串匹配逻辑。
        return contains(text, StandardCharsets.UTF_8);
    }

    /**
     * 创建一个匹配包含指定文本的响应的匹配器。
     *
     * @param text    要查找的文本，不能为空
     * @param charset 用于将响应转换为字符串的字符集，不能为空
     * @return 匹配包含指定文本的 ResponseMatcher 实例
     * @throws NullPointerException 如果 text 或 charset 为空
     */
    static ResponseMatcher contains(String text, Charset charset) {
        // ① 在创建匹配器时校验目标文本，避免收到候选帧时才在接收线程报错。
        Objects.requireNonNull(text);
        // ② 确认解码字符集可用，保证所有候选帧按相同规则解释。
        Objects.requireNonNull(charset);
        // ③ 捕获目标文本和字符集。逐帧解码正文并检查子串，允许目标前后还有其他字段。
        return r -> r.text(charset).contains(text);
    }

    /**
     * 创建一个匹配文本完全相等的响应的匹配器。
     * <p>
     * 使用 UTF-8 编码进行文本比较。
     *
     * @param text 要匹配的精确文本，不能为空
     * @return 匹配文本完全相等的 ResponseMatcher 实例
     * @throws NullPointerException 如果 text 为空
     */
    static ResponseMatcher equalsText(String text) {
        // ① 选用 UTF-8 进行正文全等比较，其他编码可使用下面的重载。
        return equalsText(text, StandardCharsets.UTF_8);
    }

    /**
     * 创建一个匹配文本完全相等的响应的匹配器。
     *
     * @param text    要匹配的精确文本，不能为空
     * @param charset 用于将响应转换为字符串的字符集，不能为空
     * @return 匹配文本完全相等的 ResponseMatcher 实例
     * @throws NullPointerException 如果 text 或 charset 为空
     */
    static ResponseMatcher equalsText(String text, Charset charset) {
        // ① 先确认目标字符串存在，空串仍可用来匹配正文为空的帧。
        Objects.requireNonNull(text);
        // ② 校验解码用的字符集，避免依赖运行环境的默认编码。
        Objects.requireNonNull(charset);
        // ③ 每次匹配只比较解码后的正文，保留大小写和空格差异，无需包含帧头或分隔符。
        return r -> r.text(charset).equals(text);
    }

    /**
     * 创建一个使用正则表达式匹配响应文本的匹配器。
     * <p>
     * 使用 UTF-8 编码，并将正则表达式编译为 DOTALL 模式（使 . 匹配换行符）。
     *
     * @param regex 用于匹配的正则表达式，不能为空
     * @return 匹配正则表达式的 ResponseMatcher 实例
     * @throws NullPointerException                   如果 regex 为空
     * @throws java.util.regex.PatternSyntaxException 如果正则表达式语法无效
     */
    static ResponseMatcher regex(String regex) {
        // ① 使用 UTF-8 解释响应正文，正则的编译与执行交给同一个重载。
        return regex(regex, StandardCharsets.UTF_8);
    }

    /**
     * 创建一个使用正则表达式匹配响应文本的匹配器。
     * <p>
     * 将正则表达式编译为 DOTALL 模式（使 . 匹配换行符）。
     *
     * @param regex   用于匹配的正则表达式，不能为空
     * @param charset 用于将响应转换为字符串的字符集，不能为空
     * @return 匹配正则表达式的 ResponseMatcher 实例
     * @throws NullPointerException                   如果 regex 或 charset 为空
     * @throws java.util.regex.PatternSyntaxException 如果正则表达式语法无效
     */
    static ResponseMatcher regex(String regex, Charset charset) {
        // ① 先确定候选帧使用的字符集，保证匹配时能从正文还原文本。
        Objects.requireNonNull(charset, "charset");
        // ② 创建策略时只编译一次，表达式有误可在发送前发现。DOTALL 允许点号匹配正文中的换行。
        Pattern pattern = Pattern.compile(regex, Pattern.DOTALL);
        // ③ 每次为当前正文创建独立 Matcher，复用编译结果并用 matches() 校验整段正文。
        return r -> pattern.matcher(r.text(charset)).matches();
    }

}
