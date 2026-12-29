[目录](README.md) · 对照 [Python 子进程](02-Python.md) · 下一篇 [GraalJS](09-GraalJS.md)

# 08 用 Jep 把 CPython 嵌入 Java

这里的 Jep 指 Java Embedded Python，与 OpenJDK 的 JDK Enhancement Proposal 无关。CPython 是常见的 Python 解释器实现。Jep 通过 JNI 和 CPython 的 C 接口让 Java 在自己的进程里执行 Python。

本节重复第 02 篇的两个任务。输入“你好 Java”得到 7，输入 Java、Python、JS 三个单词得到总长度 12。现在可以直接给函数传 Java 数据，结果也不必从 stdout 解析。

## 1. 先弄清要安装什么

```text
JepDemo.java
  └─ jep-4.3.1.jar       Java API，由 -cp 指定
       └─ jep.dll / libjep.so 等原生库，由 JVM 加载
            └─ CPython 动态库、标准库、jep Python 包
                 └─ analysis.py 中的业务函数
```

仅在 Maven 中添加 JAR 无法完成整个安装。这里让 pip 构建配套的 JAR 和原生库，避免混装版本。示例使用 JDK 17、64 位 CPython 3.12 和 Jep 4.3.1。请在新的终端里操作，环境变量只需对本次实验生效。

**选一条路线即可。** 有 Microsoft C++ Build Tools 的 Windows 用户优先用 A。Linux 用户用 B。与本机一样只有 MinGW-w64 的 Windows 用户可用 C 复现实验。

## 2A. Windows PowerShell 常规安装

先安装 [Microsoft C++ Build Tools](https://visualstudio.microsoft.com/visual-cpp-build-tools/) 的 C++ 桌面开发工具与 Windows SDK。确认 `JAVA_HOME` 为 JDK 根目录，Python 安装包含头文件和导入库。在专题根目录运行

```powershell
cd jep
java -version
python --version
Test-Path "$env:JAVA_HOME/include/jni.h"
python -m venv .venv
$py = (Resolve-Path .venv/Scripts/python.exe).Path
& $py -m pip install jep==4.3.1
```

安装成功后，在同一终端执行

```powershell
$homePy = & $py -c "import sys; print(sys.base_prefix)"
$site = & $py -c "import sysconfig; print(sysconfig.get_path('purelib'))"
$lib = Join-Path $site jep
Get-ChildItem $lib
$env:PATH = "$homePy;$lib;$env:PATH"
$env:PYTHONPATH = $site
$env:PYTHONHOME = $homePy
java "-Djava.library.path=$lib" -cp "$lib/*" JepDemo.java
```

`$homePy` 用来找 CPython 的 DLL 和标准库。`$site` 指向虚拟环境的 site-packages，里面应有 jep 子目录。建议用 `& $py -m pip show jep` 检查安装位置，直接在普通 Python 中执行 `import jep` 可能提示不支持独立导入。修改 Python 环境变量后，安装其他包前请另开干净终端。

## 2B. Linux Bash 常规安装

需要 GCC、JDK、与 Python 匹配的开发头文件、venv 支持和共享版 libpython。以系统已有 python3.12 为例，从专题根目录执行

```bash
cd jep
export JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"
python3.12 -m venv .venv
.venv/bin/python -m pip install jep==4.3.1
site=$(.venv/bin/python -c "import sysconfig; print(sysconfig.get_path('purelib'))")
pylib=$(.venv/bin/python -c "import sysconfig; print(sysconfig.get_config_var('LIBDIR'))")
lib="$site/jep"
ls "$lib"
PYTHONPATH="$site" LD_LIBRARY_PATH="$lib:$pylib:${LD_LIBRARY_PATH:-}" \
  java "-Djava.library.path=$lib" -cp "$lib/*" JepDemo.java
```

如果使用自定义安装的 Python，确保当前运行时能找到该版本的标准库。不同发行版的开发包名和共享库路径可能不同。

## 2C. Windows MinGW-w64 备用实验（本机实测）

本机没有 MSVC，默认 pip 构建提示 Microsoft Visual C++ 14.0 or greater is required。随附的 [构建脚本](jep/build_mingw.py) 只为这个教学实验编译官方源码，未启用 NumPy 支持，也不会把 Jep 安装到全局环境。请使用 **64 位 CPython 3.12、JDK 17、x86_64 MinGW-w64 和 PowerShell**。需有 python312.lib、Python.h、javac、jar、gcc 和 tar。

在专题根目录另开终端执行。以下命令从 PyPI 获取固定版本源码，并核对下载摘要。

```powershell
python --version
gcc -dumpmachine
Test-Path "$env:JAVA_HOME/lib/jvm.lib"
New-Item -ItemType Directory -Force build | Out-Null
Set-Location build
python -m venv venv
$source = (Invoke-RestMethod https://pypi.org/pypi/jep/4.3.1/json).urls |
    Where-Object { $_.packagetype -eq "sdist" }
Invoke-WebRequest $source.url -OutFile src.tar.gz
if ((Get-FileHash src.tar.gz).Hash -ne $source.digests.sha256) { throw "Download mismatch" }
tar -xf src.tar.gz
Set-Location jep-4.3.1
../venv/Scripts/python ../../jep/build_mingw.py
if ($LASTEXITCODE -ne 0) { throw "Build failed" }
Set-Location ../../jep
```

等待编译结束。在 `jep` 目录中执行以下命令，以后在新终端中重跑时也只需此段。

```powershell
$src = (Resolve-Path ../build/jep-4.3.1).Path
$lib = "$src/build/demo"
$env:PYTHONHOME = (python -c "import sys; print(sys.base_prefix)")
$env:PATH = "$env:PYTHONHOME;$env:PATH"
$env:PYTHONPATH = "$src/src/main/python"
java "-Djava.library.path=$lib" -cp "$lib/jep.jar" JepDemo.java
```

**限制**　本机 MinGW GCC 8.1 编译时出现 PyImport_GetMagicNumber 的 dllimport 警告。这个构建调用 `runScript` 曾触发 JVM 原生崩溃，原因尚未确认。配套示例使用 Java 读取文件，再用 `exec` 执行，已跑通下面两项计算。此路线仅适合复现实验，实际项目优先使用标准工具链并测试所需的原生扩展。

## 3. 检查结果，读懂两种传参方法

三条路线目标输出相同。

```text
count = 7
total = 12
```

打开 [analysis.py](jep/analysis.py) 和 [JepDemo.java](jep/JepDemo.java)。Python 端只保留业务函数，不再处理 sys.argv 或退出码。

```python
def count(text):
    if not isinstance(text, str) or not text:
        raise ValueError("expected non-empty text")
    return len(text)

def total(items):
    return sum(count(item) for item in items)
```

**方式一：给解释器设置变量，再取回结果。** Java 用 `Files.readString` 读取可信脚本，`py.exec(script)` 定义函数。下面三行都在同一个解释器里执行。

```java
py.set("text", text);
py.exec("n = count(text)");
Long n = py.getValue("n", Long.class);
```

这里 `text` 是数据。即使里面带引号或换行，也无需把输入拼到 Python 源码中。Python 整数可超过 Java long 的范围，实际项目应先确定数值范围。

**方式二：直接调用已定义的函数。**

```java
Object result = py.invoke("total", List.of("Java", "Python", "JS"));
long total = ((Number) result).longValue();
```

Python 可以迭代传入的 Java List，依次计算每个字符串的长度。Java 获得的对象类型取决于返回值。此处约定结果为整数，故通过 Number 读取。把 `total` 改为返回字典时，必须同步修改 Java 端的处理逻辑。

## 4. 生命周期、异常和并发

- `try (Interpreter py = new SharedInterpreter())` 在退出代码块时自动关闭解释器。创建、使用、关闭应安排在同一 Java 线程。不要把一个实例作为 Spring 单例任由多个请求线程同时调用。
- SharedInterpreter 实例有各自的全局变量，但共享导入的模块及其中的状态。若模块维护可变缓存，需考虑不同请求之间的影响。
- 本例 CPython 3.12 的全局解释器锁（GIL）会限制纯 Python 计算的线程并行能力。可先尝试批量处理，再根据实际负载评估多进程或独立服务。
- Python 函数抛出 ValueError 时，Java 端可捕获 `jep.JepException`。可用启动命令末尾追加 `""` 测试空字符串，部分旧版 PowerShell 会丢弃空参数。原生库崩溃无法依靠 Java 的 catch 恢复。

| 报错 | 优先检查 |
| --- | --- |
| package jep does not exist | -cp 指向的目录是否有 Jep 的 JAR |
| no jep in java.library.path | 指定目录下是否有匹配的原生库，是否选对了 A/B/C 路线 |
| Can't find dependent libraries | CPython 动态库搜索路径和位数 |
| No module named jep 或 encodings | 区分 PYTHONPATH 的包目录和 PYTHONHOME 的解释器根目录 |
| Invalid thread access | 是否从其他线程操作了已创建的解释器 |

**练习**　在 analysis.py 增加 `def twice(n): return n * 2`，在 try 内调用 `System.out.println(py.invoke("twice", 21));`。若输出 42，说明方法名、参数和返回值已贯通。

参考 [Jep 入门](https://github.com/ninia/jep/wiki/Getting-Started)、[工作原理](https://github.com/ninia/jep/wiki/How-Jep-Works) 和 [解释器共享规则](https://github.com/ninia/jep/wiki/SharedInterpreter-vs-SubInterpreter)。
