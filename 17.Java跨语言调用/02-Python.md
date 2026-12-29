[目录](README.md) · 上一篇 [进程](01-Process.md) · 下一篇 [JavaScript](03-JavaScript.md)

# 02 用 Java 调用 Python 函数

## 1. 先单独验证解释器

在本专题的 `scripts` 目录执行以下命令。解释器是负责读取并执行 Python 代码的程序。

```shell
python --version
python -c "import sys; print(sys.executable)"
python -X utf8 count.py "你好 Java"
java Call.java py "你好 Java"
```

记下第二条打印的完整路径。后面两条分别打印 `7` 和 `count = 7`。若系统只提供 `python3`，将上面前三条中的 `python` 换成 `python3`，运行 Java 前在 Bash 中执行 `export PYTHON=python3`，PowerShell 中执行 `$env:PYTHON = "python3"`。这是 [Call.java](scripts/Call.java) 读取的自定义环境变量。

没有 Python 时可以从 [Python 官网](https://www.python.org/downloads/) 安装 Python 3，重新打开终端再检查版本。Windows 若只能用 `py -3`，先执行 `py -3 -c "import sys; print(sys.executable)"`，把输出路径赋给 `$env:PYTHON`。字符串 `py -3` 含有启动器和参数，不能整体当作一个文件名。

## 2. 给已有函数加一个命令行入口

阅读 [count.py](scripts/count.py)。把代码分成业务函数和命令行入口两部分。业务函数只计算长度，入口负责校验、调用和打印。这样在其他 Python 文件里导入 `count` 时不会自动执行命令行逻辑。

```python
if __name__ == "__main__":
    if len(sys.argv) != 2 or not sys.argv[1]:
        print("expected non-empty text", file=sys.stderr)
        sys.exit(2)
    print(count(sys.argv[1]))
```

| 位置 | Java 端 | Python 端 |
| --- | --- | --- |
| 第 0 项 | `args[0]` 是选择器 `py` | `sys.argv[0]` 是脚本名 `count.py` |
| 第 1 项 | `args[1]` 是用户文字 | `sys.argv[1]` 是收到的文字 |

Java 组装了新的命令，`py` 不会传给脚本。`-X utf8` 由 Python 解释器消费。若已有 `analysis.py` 中的函数 `score(text)`，可在同目录的入口文件里写 `from analysis import score`，再用 `print(score(sys.argv[1]))` 输出。若函数返回小数，同步修改 Java 返回类型和解析方法为 `double` 和 `Double.parseDouble`。

## 3. 项目依赖装在哪里

虚拟环境给每个项目独立的解释器入口和依赖目录。下面是可选练习，在 `scripts` 中执行。配套示例只用标准库。

Windows PowerShell

```powershell
python -m venv .venv
$env:PYTHON = (Resolve-Path .venv/Scripts/python.exe).Path
& $env:PYTHON -m pip --version
java Call.java py "abc"
Remove-Item Env:PYTHON
```

Linux 或 macOS

```bash
python3 -m venv .venv
.venv/bin/python -m pip --version
PYTHON="$PWD/.venv/bin/python" java Call.java py "abc"
```

预期结果是 `count = 3`。遇到 `ModuleNotFoundError`，对照 `sys.executable` 与 pip 打印的目录，确认安装依赖和运行脚本用的是同一个环境。IDE 启动的进程可能看不到另一个终端里的变量，可在运行配置中指定 `PYTHON`。

## 4. 一次传多条数据

运行 [Batch.java](scripts/Batch.java) 和 [batch.py](scripts/batch.py) 组成的第二个实验。

```shell
java Batch.java
```

Java 把固定 JSON 数组 `["Java","Python","JS"]` 通过标准输入交给 Python。Python 用 `json.load(sys.stdin)` 读完整份文档，分别得到 4、6、2，相加后输出 `12`。Java 打印 `total = 12`。只启动一次解释器就处理了三项。

注意写入放在 try-with-resources 内。离开花括号会关闭流，Python 才能知道输入已结束。如果保持流打开又等 Python 退出，就可能一直等到超时。实验的输入和输出非常小，错误直接显示在终端。动态构造复杂请求时可用 Jackson 等 JSON 库序列化，避免手工拼接引号和换行。
