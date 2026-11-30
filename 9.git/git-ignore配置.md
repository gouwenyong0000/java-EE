# `.gitignore` 规则与实战指南

> **核心一句话**：`.gitignore` 通过逐行匹配「路径 + 通配符 + 否定规则」，告诉 Git 哪些**未跟踪**的文件或目录不要纳入版本控制。

---

## 一、 语法速查表

| 符号 / 写法 | 核心含义     | 典型示例         | 匹配说明                                                     |
| :---------- | :----------- | :--------------- | :----------------------------------------------------------- |
| `#`         | 注释         | `# 编译产物`     | 行首 `#` 表示注释；空行用于分组，均不参与匹配                |
| `\`         | 转义字符     | `\#file.txt`     | 匹配包含 `#`、`!` 或末尾空格的特殊文件名                     |
| `abc`       | 名称匹配     | `target`         | 匹配任意层级下名为 `abc` 的文件或目录                        |
| `abc/`      | 目录匹配     | `target/`        | 结尾带 `/`，**仅匹配目录**，不匹配同名文件                   |
| `/abc`      | 根目录匹配   | `/target/`       | 开头带 `/`，**仅匹配当前 `.gitignore` 所在层级**，不匹配深层子目录 |
| `abc/def`   | 相对路径匹配 | `src/test/`      | 包含中间 `/` 时，从 `.gitignore` 所在目录开始按路径结构匹配  |
| `*`         | 任意字符     | `*.class`        | 匹配 0 个或多个非 `/` 字符                                   |
| `?`         | 单个字符     | `test?.java`     | 匹配单个非 `/` 字符（如 `test1.java`，不匹配 `test12.java`） |
| `[]`        | 字符集合     | `file[0-9].txt`  | 匹配括号内的任意单个字符                                     |
| `**`        | 跨目录通配   | `a/**/b`         | 匹配任意层级的目录（如 `a/b`、`a/x/y/b`）                    |
| `!`         | 取消忽略     | `!important.log` | 排除前面的忽略规则（后写的规则覆盖先写的规则）               |

---

## 二、 核心机制与重点解析

### 1. `/` 的位置决定匹配范围（最关键）

在包含多个子项目的仓库（如同时包含多个 Java、前端项目的 Monorepo）中，区分斜杠位置尤为重要：

* **`target/`（推荐用于多项目仓库）**：匹配仓库中**所有层级**的 `target` 目录（如 `target/`、`project-a/target/`、`a/b/target/`）。
* **`/target/`（仅限根目录）**：仅匹配**仓库根目录**下的 `target/`，`project-a/target/` 不会被忽略。
* **`**/target/`**：语义上与 `target/` 效果一致；除非需要匹配 `a/**/b` 这种中间跨层路径，否则直接写 `target/` 即可，避免过度使用 `**`。

### 2. `*` 通配符的边界

`*` **不会匹配路径分隔符 `/`** ：

* `*.class` 之所以能忽略子目录里的文件，是因为规则里**没有任何 `/`**，Git 会对所有层级的 basename 进行匹配。
* 一旦规则中包含 `/`（例如 `logs/*.log`），`*` 就只匹配 `logs/` 这一层的文件，不会匹配 `logs/2026/app.log`（此时需用 `logs/**/*.log`）。

### 3. `!` 取消忽略与覆盖原则

* **自上而下覆盖**：同一文件中，后面的规则可以覆盖前面的规则。

  ```gitignore
  *.log           # 忽略所有日志
  !important.log  # 但保留 important.log
  ```

* **父目录被忽略的限制**：如果某个父目录已经被整目录忽略（如 `build/`），Git 在扫描时会直接跳过该目录，导致内部写 `!build/keep.jar` **无法生效**。必须改写为仅忽略内部文件（如 `build/*` 再配合 `!build/keep.jar`）。

### 4. 规则作用域与优先级

当多个地方配置了忽略规则时，Git 按以下优先级从高到低生效：

1. 命令行临时指定规则
2. 当前目录及各级父目录的 `.gitignore`（随代码提交，团队共享）
3. `.git/info/exclude`（仅当前本地仓库生效，不提交）
4. 全局忽略文件（通过 `git config --global core.excludesFile` 配置，适合存放个人操作系统或 IDE 规则）

---

## 三、 多项目仓库实战模板（Java + 前端通用）

建议按技术栈与工具分组编写，目录统一加上结尾 `/` 以提升可读性：

```gitignore
# ====================
# Java / Maven / Gradle
# ====================
*.class
*.jar
*.war
*.ear
target/
build/
out/
.gradle/
# 保留 Gradle Wrapper 必要文件
!gradle/wrapper/gradle-wrapper.jar

# ====================
# 前端 (Node / Vite / Webpack)
# ====================
node_modules/
dist/
.next/
.nuxt/
*.local

# ====================
# IDE 与编辑器
# ====================
.idea/
*.iml
*.iws
*.ipr
.vscode/
.classpath
.project
.settings/

# ====================
# 日志、环境变量与系统文件
# ====================
*.log
*.tmp
*.bak
*.swp
.env
!.env.example
.DS_Store
Thumbs.db
```

---

## 四、 常见踩坑与排查命令

### 1. 修改 `.gitignore` 后，已提交的文件依然在跟踪列表中？

* **原因**：`.gitignore` **只对未跟踪（Untracked）的文件生效**。已经被 `git commit` 进历史记录的文件，不会被自动移除。

* **解决**：使用 `--cached` 参数从暂存区移除跟踪（保留本地物理文件），然后重新提交：

  ```bash
  # 取消跟踪单个文件
  git rm --cached application.log
  
  # 取消跟踪整个目录
  git rm -r --cached target/
  
  # 提交变更
  git commit -m "chore: stop tracking ignored files"
  ```

### 2. 不确定某个文件为什么被忽略（或没被忽略）？

使用 `git check-ignore -v` 可以直接定位生效的具体 `.gitignore` 文件及行号：

```bash
git check-ignore -v module-a/target/app.jar
# 输出示例：.gitignore:5:target/    module-a/target/app.jar
```

---

## 五、 记忆思维模型

```text
                  .gitignore
                      │
        ┌─────────────┴─────────────┐
        ▼                           ▼
   匹配要忽略的                  排除不忽略的
        │                           │
  ┌─────┼─────┐                     ▼
  ▼     ▼     ▼                     !
  *     /     **               (覆盖前面规则)
  │     │     │
 字符  层级  跨目录
```

**日常编写黄金法则**：80% 的场景只需掌握 **`*`（通配）**、**目录末尾 `/`**、**`!`（例外）**，以及**修改后记得清理已跟踪缓存（`git rm --cached`）**即可。
