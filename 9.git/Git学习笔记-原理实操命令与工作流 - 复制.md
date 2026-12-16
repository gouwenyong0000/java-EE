# Git 学习笔记：原理、命令、协作规范与故障恢复（内容校订与补充版）

> 本笔记按照“**理解模型 → 掌握本地操作 → 管理分支与历史 → 远程协作 → 工程化治理 → 工作流实践 → 故障恢复**”重新组织。保留原笔记中的原理推导、命令示例、案例、恢复流程、面试题和 Java 调用示例，并将远程协作、工程化专题移动到更合适的位置。
>
> 命令中的 `<参数>` 表示需要替换的占位内容；示例分支名 `main`、`master`、`dev` 仅用于说明，实际以仓库为准。涉及 `reset --hard`、`clean`、强制推送和历史重写等高风险操作时，先检查状态并备份。

## 阅读导航

| 部分 | 章节 | 核心内容 | 建议用途 |
| --- | ---: | --- | --- |
| 第一部分：核心原理与仓库模型 | 1–5 | 版本控制模型、三区流转、对象模型、分支与 HEAD、`.git` 目录 | 建立 Git 的整体认知 |
| 第二部分：本地基础操作 | 6–10 | 初始化、克隆、配置、忽略规则、暂存提交、差异与历史 | 日常开发入门 |
| 第三部分：分支与提交历史管理 | 11–20 | Branch、Merge、Rebase、Cherry-pick、Reset、Revert、Stash、Tag、恢复、Bisect | 管理代码演进与提交历史 |
| 第四部分：远程仓库与协作 | 21–26 | Remote、SSH、Fetch、Pull、Push | 多人协作与远程同步 |
| 第五部分：工程化能力与仓库治理 | 27–30 | Hooks、Worktree、Submodule/LFS、大仓库优化、敏感信息清理 | 提升项目可维护性与安全性 |
| 第六部分：常用开发工作流 | 31–38 | 日常提交、功能分支、团队协作、同步、Bug 修复、撤销、发布 | 将命令组合成稳定流程 |
| 第七部分：命令速查与风险控制 | 39–42 | 命令总表、辅助命令、概念对照、高风险操作 | 快速检索与操作前检查 |
| 第八部分：常见问题与故障排查 | 43–51 | 状态诊断、工作区、分支、冲突、远程、Stash、恢复 | 按现象定位问题 |
| 第九部分：实战事故与面试 | 52–53 | 误操作恢复、综合实战、原理与工程面试题 | 复盘事故与准备面试 |
| 附录 | A–C | 学习主线、常用命令组合、Java 调用 Git 示例、官方文档索引 | 复习与程序化调用 |

### 推荐阅读顺序

- **初学者**：第一部分 → 第二部分 → 第三部分 → 第四部分 → 第六部分。
- **日常开发查阅**：第七部分查命令，第八部分按问题定位；遇到高风险误操作再看第九部分。
- **团队工程实践**：重点阅读第 13 章的 Merge/Rebase 协作规范、第 21–26 章远程协作、第 27–30 章工程化治理，以及第 33、38 章工作流。

### 全文的三个重要边界

1. **原理章节与命令章节不同**：第一部分解释 Git 如何保存和组织数据；后续章节解释如何使用命令改变这些数据和引用。
2. **快速排障与事故复盘不同**：第八部分提供常见问题的短路径；第九部分展开高风险误操作的判断、止损和恢复边界。
3. **本地历史与公共历史不同**：个人未共享的提交可以按需整理；已经进入公共仓库、被他人依赖的历史，不应擅自改写。生产主干与发布分支的团队规范见第 13.5 节。

---

## 第一部分：核心原理与仓库模型

### 1. Git 是什么与版本控制系统分类

#### 1.1 集中式（CVCS）vs 分布式（DVCS）

在版本管理中主要包含两类系统（参考 [ProGit 中文版](https://git-scm.com/book/zh/v2)）：

| 类型 | 英文全称 | 代表工具 | 核心特点 |
| --- | --- | --- | --- |
| 集中式版本控制系统 | Centralized Version Control Systems (CVCS) | CVS、Subversion (SVN)、Perforce | 版本库集中存放在中央服务器；本地可以编辑文件，但更新、提交等版本库操作通常需要连接中央服务器 |
| 分布式版本控制系统 | Distributed Version Control System (DVCS) | Git、Mercurial、Bazaar、Darcs | 普通 `git clone` 默认会获取仓库的提交历史和对象数据，本地即可完成提交、分支、回退与历史查看；浅克隆（`--depth`）或部分克隆等方式可以按需减少获取的数据量 |

#### 1.2 Git 的核心能力

Git 通过记录项目在不同时间点的内容快照（Snapshot），保存项目的演进历史，使开发者能够：

* 追踪文件的新增（Added）、修改（Modified）、已暂存（Staged）、删除（Deleted）和重命名（Renamed）；
* 查看任意提交的内容及其差异；
* 回退、撤销或重新组织提交；
* 通过分支并行开发，再合并不同开发历史；
* 与远程仓库交换提交和引用。

Git 的核心不是简单地保存一份份完整目录副本，也不是只按文件记录增量补丁，而是通过对象数据库保存内容对象，并用 Tree、Commit 和引用组织这些对象。

### 2. Git 的三个本地区域与远程仓库

日常操作可以从三个本地区域和一个远程协作端点理解：

| 概念 | 英文 | 作用 |
| --- | --- | --- |
| 工作区 | Working Directory / Working Tree / Workspace | 你在磁盘上实际编辑项目文件的目录 |
| 暂存区 | Index / Staging Area | 中间区域，记录下一次提交准备包含的文件快照 |
| 本地仓库 | Local Repository | 保存 Git 对象和提交历史，通常位于 `.git` |
| 远程仓库 | Remote Repository | 位于服务器或网络上的仓库，如 GitHub、GitLab |

> **概念边界**：严格来说，工作区、暂存区（Index）和 Git 目录（本地仓库）构成本地版本管理的三个区域。远程仓库不是本地的“第四个区域”，而是用于共享和同步提交、引用的协作端点。为了完整说明数据流向，本文将远程仓库一并列出。

#### 2.1 标准提交流程

```text
工作区（编辑文件）
    │
    │ git add / git mv / git rm
    ▼
暂存区（准备提交的快照）
    │
    │ git commit
    ▼
本地仓库（形成 Commit）
    │
    │ git push
    ▼
远程仓库
```

#### 2.2 工作区、暂存区与本地仓库之间的数据流向

结合图解模型，四条基础命令负责在三区之间复制或移动状态：

* `git add <files>`：将工作区的当前文件放入暂存区；
* `git commit`：为暂存区生成快照并提交到本地仓库；
* `git reset -- <files>`（或 `git restore --staged <files>`）：撤销暂存，将文件从暂存区移回未暂存状态（不影响工作区内容）；
* `git checkout -- <files>`（或 `git restore <files>`）：把文件从暂存区（若暂存区无修改则从上次提交）复制到工作区，用来丢弃本地修改。

也可以跳过暂存区直接从仓库取出或直接提交：

* `git commit -a`：相当于把所有**已追踪文件**的修改自动暂存并提交（对未追踪的新文件无效）；
* `git commit <pathspec>`：对已被 Git 跟踪的指定路径，提交其当前工作区内容（`--only` 语义），本次提交不会包含其他路径已暂存的改动；它不是“从暂存区挑选指定文件提交”。未跟踪的新文件应先 `git add`。日常更推荐先 `git add <pathspec>`，再执行普通 `git commit`，以明确控制暂存内容；
* `git checkout HEAD -- <files>`：直接从最后一次提交回滚覆盖暂存区和工作区。

#### 2.3 从远程获取更新的方向

```text
远程仓库
    │
    │ git fetch
    ▼
本地远程跟踪引用（如 origin/main）
    │
    │ git merge / git rebase
    ▼
当前本地分支
```

`git pull` 通常可以理解为 `git fetch` 后接 `git merge`（也可以配置或指定 `--rebase` 变为 Rebase）。

#### 2.4 四区流转与 `diff` 作用域全景图

```mermaid
flowchart LR
    WD["工作区<br/>(Working Directory)"]
    SA["暂存区<br/>(Index / Stage)"]
    LR["本地仓库<br/>(Local Repo / HEAD)"]
    RR["远程仓库<br/>(Remote Repo)"]

    WD -->|"git add / mv / rm"| SA
    SA -->|"git commit"| LR
    WD -->|"git commit -a"| LR
    LR -->|"git push"| RR

    SA -->|"git restore / checkout --"| WD
    LR -->|"git restore --staged / reset HEAD"| SA
    LR -->|"git checkout HEAD --"| WD
    RR -->|"git fetch"| LR
    RR -->|"git pull (fetch + merge/rebase)"| WD

    WD <-.->|"git diff"| SA
    SA <-.->|"git diff --cached / --staged"| LR
    WD <-.->|"git diff HEAD"| LR
```

### 3. Git 对象模型

Git 的版本库可以理解为一个**内容寻址（Content-addressable）的对象数据库**。Git 将文件内容、目录结构、提交历史和标签信息拆分为不同类型的对象，再通过对象 ID 建立引用关系。

理解 Git 对象模型，建议按以下顺序掌握：

1. **先看整体**：Git 有哪些对象，各自负责什么；
2. **再看单个对象**：每种对象具体存储什么、不存储什么；
3. **最后看对象关系**：对象如何组合成一次提交，以及多个提交如何形成历史。

#### 3.1 对象模型总览

##### 3.1.1 四种核心对象及其职责

Git 的核心对象有四种：`Blob`、`Tree`、`Commit` 和 `Tag`。可以先用一句话记忆：

> **Blob 管文件内容，Tree 管目录结构，Commit 管提交快照和历史，Tag 管对象标记。**

| 对象 | 核心职责 | 存储内容 | 不负责什么 |
| --- | --- | --- | --- |
| **Blob** | 保存文件内容 | 文件的原始字节内容 | 不保存文件名、目录路径和文件权限 |
| **Tree** | 描述目录结构 | 目录项的名称、文件模式及其引用的对象 ID | 不保存文件正文，也不记录提交历史 |
| **Commit** | 描述一次提交 | 根 Tree 的对象 ID、父 Commit、作者、提交者、时间和提交说明 | 不直接保存项目中的全部文件正文 |
| **Tag** | 为对象添加带说明的标签 | 被标记对象的类型和 ID、标签名、标签者、时间、说明及可选签名 | 轻量标签本身不是 Tag 对象 |

需要注意：这里的 `Tag` 对象特指**附注标签（Annotated Tag）**。轻量标签（Lightweight Tag）只是一个直接指向目标对象的引用，不会在对象数据库中创建 Tag 对象，后文会详细说明。

##### 3.1.2 Git 对象的共同特点

四种对象虽然职责不同，但具有相同的基本存储特征：

| 特点 | 说明 |
| --- | --- |
| **类型明确** | 对象内容前有对象头，包含对象类型和内容长度，常见类型为 `blob`、`tree`、`commit`、`tag`。 |
| **内容寻址** | 对象 ID 根据对象类型和对象内容计算，而不是根据文件名或存储位置生成。 |
| **对象不可变** | 对象创建后不会原地修改；文件内容变化时会生成新的 Blob，目录状态变化时通常会生成新的 Tree。 |
| **相同对象可复用** | 类型和内容相同的对象会得到相同对象 ID，因此多个 Tree 或 Commit 可以引用同一个对象。 |
| **存储形式可优化** | 对象可以作为松散对象存放在 `.git/objects/`，也可以被打包到 `.git/objects/pack/` 中；压缩和打包不改变对象之间的逻辑关系。 |

**对象 ID 如何计算？**

Git 计算对象 ID 时，并非只对文件正文计算哈希，而是对以下逻辑数据计算哈希：

```text
对象类型 + 空格 + 内容长度 + NUL 分隔符 + 对象内容
```

例如，一个 Blob 对象的哈希输入在逻辑上类似：

```text
blob 11\0hello world
```

其中 `\0` 表示一个 NUL 字节，不是两个普通字符。对象内容或对象类型发生变化，计算出的对象 ID 通常也会变化。

> **对象 ID 补充**：传统及默认常见仓库使用 SHA-1，对象 ID 通常是 40 位十六进制字符串；Git 也支持 SHA-256 对象格式，对象 ID 为 64 位十六进制字符串。因此，“40 位 SHA-1”是常见情况，不应当作所有 Git 仓库的固定规则。对象压缩属于存储过程，哈希计算基于对象的规范化内容，而不是压缩后的字节流。 可用 `git rev-parse --show-object-format` 查看当前仓库的对象格式。SHA-1 与 SHA-256 仓库采用不同的对象 ID 格式，跨格式传输和托管平台兼容性应单独确认。

##### 3.1.3 哪些重要概念不是这四种对象

理解对象模型时，还要把对象与引用、暂存区区分开：

| 概念 | 是否属于四种核心对象 | 作用 |
| --- | --- | --- |
| **Index（暂存区索引）** | 否 | 记录下一次提交准备纳入的文件路径、模式和对象 ID；`git add` 会更新 Index。 |
| **HEAD** | 否 | 表示当前检出位置；通常是指向当前分支的符号引用，Detached HEAD 时直接指向某个 Commit。 |
| **Branch（分支引用）** | 否 | 指向某个 Commit 的可移动引用，例如 `refs/heads/main`。 |
| **Tag 引用** | 否 | 标签名对应的引用；轻量标签通常直接指向目标对象，附注标签引用则指向 Tag 对象。 |

记忆时可以这样区分：**对象负责保存数据，Index 负责准备下一次提交，引用负责找到对象。**

#### 3.2 Blob：保存文件内容

Blob（Binary Large Object）保存 Git 对象数据库中的文件内容字节，不知道文件叫什么，也不知道它位于哪个目录。文件名、目录层级和文件模式由 Tree 记录。需要注意：通过 `git add` 写入 Blob 前，Git 可能先按 `.gitattributes`、`core.autocrlf` 和 clean filter 规则规范化内容，因此 Blob 中的字节不一定与工作区文件的原始字节完全相同。

| 观察维度 | Blob 的特点 |
| --- | --- |
| 存什么 | Git 对象库实际记录的内容字节，包括文本或二进制内容；内容可能已经过 clean filter 或行尾规范化。 |
| 不存什么 | 文件名、目录路径、文件权限、修改时间。 |
| 对象 ID | 根据 Blob 类型及其内容计算；内容相同的文件可以共享同一个 Blob。 |
| 内容变化 | 文件内容改变，通常产生新的 Blob；旧 Blob 不会被原地覆盖。 |

```bash

# 新建空文件并写入对象库（空文件也会生成 Blob 对象）

touch test.txt
git hash-object -w test.txt

# SHA-1 仓库中的输出示例：e69de29bb2d1d6434b8b29ae775ad8c2e48c5391

# 写入内容后再次保存为对象；内容变化会生成另一个 Blob

echo 'hello world' > test.txt
git hash-object -w test.txt

# 输出示例：3b18e512dba79e4c8300dd08aeb37f8e728b8dad

# 查看对象类型、大小和内容

git cat-file -t 3b18e512dba79e4c8300dd08aeb37f8e728b8dad
git cat-file -s 3b18e512dba79e4c8300dd08aeb37f8e728b8dad
git cat-file -p 3b18e512dba79e4c8300dd08aeb37f8e728b8dad
```

**理解重点：**两个不同路径下的文件，只要字节内容完全相同，就可以引用同一个 Blob；反过来，即使文件名不变，只要内容改变，通常就会得到新的 Blob。

#### 3.3 Tree：保存目录结构

> Git 不会跟踪空目录。需要保留目录结构时，可放置一个有意义的占位文件（常见命名为 `.gitkeep`，它只是社区约定，并非 Git 特性）。

Tree（目录树对象）描述一个目录下有哪些条目。每个 Tree 条目主要记录三类信息：

- **文件模式（mode）**：描述条目的类型和权限，例如 `100644` 普通非可执行文件、`100755` 可执行文件、`120000` 符号链接、`160000` 子模块 gitlink；
- **对象 ID**：指向文件内容 Blob、子目录 Tree，或子模块所记录的 Commit；
- **名称**：文件名或子目录名。

Tree 不保存文件正文，而是保存目录项及其引用关系。对于普通文件，Tree 条目指向 Blob；对于子目录，Tree 条目指向另一个 Tree。符号链接的目标路径内容保存在 Blob 中，Tree 通过 `120000` 模式标识它是符号链接。Git 不保存完整的 Unix 权限位，只记录其支持的文件模式类别（例如普通文件的可执行位）。

`git update-index` 可以将文件路径、文件模式及 Blob 对象 ID 写入暂存区 Index；`git write-tree` 则把当前 Index 所描述的目录结构写成 Tree 对象。下面的 `--cacheinfo` 是底层演示用法，格式为 `mode,object-id,path`；日常开发通常使用 `git add`，不需要手动维护 Index。

```bash

# 手动向暂存区写入文件信息（100644 表示普通非可执行文件）

git update-index --add --cacheinfo 100644,3b18e512dba79e4c8300dd08aeb37f8e728b8dad,test.txt

# 查看暂存区索引内容

git ls-files --stage

# 将当前暂存区内容写成 Tree 对象

git write-tree

# 输出示例：c3b8bb102afeca86037d5b5dd89ceeb0090eae9d

# 查看 Tree 对象

git cat-file -p c3b8bb102afeca86037d5b5dd89ceeb0090eae9d

# 输出示例：100644 blob 3b18e512dba79e4c8300dd08aeb37f8e728b8dad    test.txt
```

目录结构示意：

```text
root Tree
 ├── README.md  ──> Blob（文件内容）
 ├── src/       ──> Tree（子目录）
 │    └── Main.java ──> Blob（文件内容）
 └── pom.xml    ──> Blob（文件内容）
```

**理解重点：**Tree 可以理解为一个目录清单。它通过“名称 + 文件模式 + 对象 ID”描述目录中的内容，而不是把文件内容复制到 Tree 中。多个 Tree 可以引用同一个 Blob，也可以复用相同的子 Tree。

#### 3.4 Commit：保存提交快照并连接提交历史

Commit（提交对象）是一次提交的入口。它不直接保存项目中的所有文件正文，而是记录本次提交对应的根 Tree，以及它与父提交之间的关系。

| 字段 | 保存内容 | 作用 |
| --- | --- | --- |
| `tree` | 根 Tree 的对象 ID | 指向本次提交的完整目录快照入口。 |
| `parent` | 父 Commit 的对象 ID，可有多个 | 连接提交历史；普通提交通常有一个父提交，合并提交通常有两个或更多父提交，首次提交没有父提交。 |
| `author` | 作者姓名、邮箱和作者时间 | 记录该变更的作者身份及作者时间；在 Cherry-pick、邮件补丁或 Amend 等场景中，作者与创建当前 Commit 的提交者可以不同。 |
| `committer` | 提交者姓名、邮箱和提交时间 | 记录创建该 Commit 对象的人及提交时间。 |
| 提交说明 | Commit Message | 描述本次提交的目的或变更。 |

```bash

# 根据 Tree 创建首个 Commit（底层演示命令）

echo "first commit" | git commit-tree c3b8bb102afeca86037d5b5dd89ceeb0090eae9d

# 输出示例：c9053865e9dff393fd2f7a92a18f9bd7f2caa7fa

# 指定父提交创建第二个 Commit

echo "second commit" | git commit-tree <new-tree-sha> -p c9053865e9dff393fd2f7a92a18f9bd7f2caa7fa

# 查看 Commit 对象原始信息

git cat-file -p c9053865e9dff393fd2f7a92a18f9bd7f2caa7fa
```

**理解重点：**Commit 通过 `tree` 字段找到本次提交的完整项目状态，通过 `parent` 字段连接之前的提交。也就是说，**Tree 解决“当时项目是什么样”，Commit 解决“这是哪一次提交、从哪里演进而来”。**

#### 3.5 Tag：给对象添加标签

Git 中有两种常见标签：轻量标签（Lightweight Tag）和附注标签（Annotated Tag）。二者都能为版本起一个便于识别的名字，但底层结构不同。

| 对比项 | 轻量标签（Lightweight Tag） | 附注标签（Annotated Tag） |
| --- | --- | --- |
| 是否创建 Tag 对象 | 否 | 是 |
| 标签引用指向 | 直接指向目标对象，通常是 Commit | 指向 Tag 对象，再由 Tag 对象指向目标对象 |
| 保存标签说明 | 不保存 | 保存 |
| 保存标签者和时间 | 不保存 | 保存 |
| 支持签名 | 不具备 Tag 对象级签名信息 | 可以附带 GPG/SSH 签名 |
| 常见用途 | 本地临时标记或简单版本标记 | 正式发布版本、需要说明或签名的版本标记 |

附注 Tag 对象记录被标记对象的类型和对象 ID、标签名、标签者、时间及说明。Tag 可以指向 Commit，也可以指向其他 Git 对象；实际发布场景中通常指向 Commit。

```bash

# 创建轻量标签：只创建引用，不会创建 Tag 对象

git tag v1.0.0

# 创建附注标签：会创建 Tag 对象

git tag -a v1.0.0-annotated -m "release v1.0.0"

# 查看标签引用最终指向的对象类型

git cat-file -t v1.0.0
git cat-file -t v1.0.0-annotated

# 常见结果分别为 commit、tag

# 查看附注 Tag 对象内容

git cat-file -p v1.0.0-annotated

# 创建签名附注标签（需配置签名密钥）
git tag -s v1.0.1 -m "signed release v1.0.1"

# 验证标签签名
git tag -v v1.0.1
```

**理解重点：**“标签名”是引用入口；只有附注标签会额外创建 Tag 对象。因此，讲 Git 四种对象时，`Tag` 指的是附注标签对象，而不是所有标签引用。

#### 3.6 四种对象之间的关系

掌握单个对象后，再把它们放到一起看。一次提交的基本关系是：

- Commit 指向一个根 Tree，表示本次提交的项目快照；
- 根 Tree 根据目录层级指向子 Tree 或 Blob；
- Commit 通过一个或多个 parent 指向父 Commit，形成提交历史；
- 附注标签引用指向 Tag 对象，Tag 对象再指向被标记对象；
- 轻量标签引用直接指向目标对象，不经过 Tag 对象。

```mermaid
flowchart TD
    HEAD["HEAD"] -->|通常符号引用| MAIN["refs/heads/main"]
    MAIN -->|指向| C2["Commit C2"]
    C2 -->|parent：历史关系| C1["Commit C1"]
    C2 -->|tree：本次快照入口| T2["根 Tree T2"]
    C1 -->|tree：上一次快照入口| T1["根 Tree T1"]
    T2 -->|README.md| B2["Blob：README 新内容"]
    T2 -->|src/| TS["Tree：src 目录"]
    TS -->|Main.java| B1["Blob：Main.java 内容"]
    T1 -->|README.md| B0["Blob：README 旧内容"]
    T1 -->|未变化的 src/ 目录，可复用| TS
    TAGREF["refs/tags/v1.0.0"] -->|附注标签引用| TAGOBJ["Tag 对象"]
    TAGOBJ -->|object：被标记对象| C2
    LIGHT["轻量标签引用"] -->|直接指向目标| C2
```

图中的箭头代表不同层次的引用关系：

| 起点 | 指向 | 关系含义 |
| --- | --- | --- |
| `HEAD` | 当前分支引用（通常） | 表示当前检出的是哪个分支；Detached HEAD 时，HEAD 会直接指向 Commit。 |
| 分支引用（如 `main`） | Commit | 分支是可移动引用，不是 Git 对象；提交后通常将它移动到新 Commit。 |
| Commit | 根 Tree | 指向该提交对应的完整项目快照入口。 |
| Commit | 父 Commit | 表示提交历史关系；合并提交可以有多个父节点。 |
| Tree | Blob / 子 Tree | 表示目录项到文件内容或子目录的关系。 |
| 附注标签引用 | Tag 对象 | 标签引用指向附注标签对象，再由 Tag 对象指向目标对象。 |
| 轻量标签引用 | 目标对象 | 不经过 Tag 对象，直接引用目标对象。 |

**关键区分：**分支、HEAD 和标签引用不是 Blob、Tree、Commit、Tag 这四种对象之一。它们是帮助 Git 找到对象的引用入口；对象之间则通过对象 ID 建立关系。

#### 3.7 从日常命令看对象如何生成

把对象模型与日常操作对应起来，可以理解 Git 是怎样把工作区的文件组织成一次提交的：

```text
工作区文件
   │
   │ git add
   ▼
生成或复用 Blob，并更新 Index（暂存区索引）
   │
   │ git commit
   ▼
根据 Index 写入 Tree
   │
   ▼
创建 Commit（引用根 Tree 和父 Commit）
   │
   ▼
移动当前分支引用，使其指向新 Commit
```

| 命令或步骤 | 对象模型中的作用 |
| --- | --- |
| `git add <file>` | 根据文件内容生成或复用 Blob，并将对应路径、模式和对象 ID 记录到 Index；Index 本身不是 Git 对象。 |
| `git write-tree` | 将 Index 当前描述的目录结构写成 Tree 对象。 |
| `git commit` | 根据暂存区构建 Tree，并创建 Commit 对象；Commit 指向根 Tree 和父 Commit。 |
| 分支更新 | 将当前分支引用移动到新 Commit；分支引用不是 Commit 对象。 |
| `git push` | 将远程尚未拥有的相关对象及引用更新传输到远程仓库；不是把工作区文件直接复制到远程。 |

日常执行 `git add` 和 `git commit` 时，Git 会自动完成上述对象写入和引用更新，不需要手动调用 `hash-object`、`write-tree` 或 `commit-tree`。这些底层命令主要用于理解对象模型和排查问题。

#### 3.8 Git 的快照思想：逻辑上保存完整状态，底层复用对象

Git 的快照思想需要区分两个层面：

1. **逻辑层面：每个 Commit 都对应一份完整快照。** Commit 指向一个根 Tree，从根 Tree 递归遍历所有子 Tree 和 Blob，就能得到该提交时刻完整的项目目录状态。它不是“只保存本次修改的文件清单”。
2. **存储层面：不同快照之间会复用未变化的对象。** Git 不会为了每个新 Commit 都复制一遍所有文件内容。没有变化的 Blob 可以继续使用原来的对象 ID；未变化的子目录 Tree 也可以被新旧根 Tree 同时引用。

举例：假设第一次提交包含 `README.md` 和 `src/Main.java`，第二次提交只修改 `README.md`：

- `README.md` 内容发生变化，因此产生新的 Blob；
- `src/Main.java` 内容没变，因此继续引用原来的 Blob；
- `src/` 目录内容没变，因此可以继续引用原来的 Tree；
- 根目录的目录项发生了变化，因此通常会生成新的根 Tree；
- 新 Commit 指向新的根 Tree，并通过 parent 指向上一个 Commit。

```mermaid
flowchart TD
    HEAD["HEAD"] --> MAIN["分支引用：main"]
    MAIN --> C2["Commit C2：第二次提交"]
    C2 -->|parent| C1["Commit C1：第一次提交"]
    C2 -->|tree| T2["Tree T2：第二次提交的完整根目录快照"]
    C1 -->|tree| T1["Tree T1：第一次提交的完整根目录快照"]
    T2 -->|README.md：已修改| B2["Blob B2：README 新内容"]
    T1 -->|README.md：旧版本| B0["Blob B0：README 旧内容"]
    T2 -->|src/：未修改，复用| TS["Tree S：src 目录"]
    T1 -->|src/：未修改，复用同一个 Tree| TS
    TS -->|Main.java| B1["Blob B1：Main.java 内容"]
```

##### 3.8.1 快照示意图逐项解读

| 图中节点或箭头 | 注释解读 |
| --- | --- |
| `HEAD → main` | 当前 HEAD 通常通过符号引用指向 `main` 分支；HEAD 本身不是 Commit 对象。 |
| `main → Commit C2` | 分支引用指向当前分支最新提交；`main` 只是引用，真正保存快照信息的是 C2 及其引用的对象。 |
| `Commit C2 → Commit C1`（parent） | C2 记录 C1 是它的父提交，用来描述提交历史的先后和分支关系；这条箭头不是目录内容关系。 |
| `Commit C2 → Tree T2`（tree） | C2 指向自己的根 Tree。T2 代表 C2 对应的完整项目目录状态，而不只是本次改动。 |
| `Commit C1 → Tree T1`（tree） | C1 指向当时的根 Tree。T1 和 T2 分别描述两个提交时刻的完整目录状态。 |
| `T1 / T2 → README Blob` | README 在两个提交中的内容不同，因此引用不同的 Blob：旧内容 B0、新内容 B2。 |
| `T1 / T2 → Tree S` | `src/` 目录没有变化，因此两个根 Tree 可以共同引用同一个子 Tree S。 |
| `Tree S → Blob B1` | `src/Main.java` 的内容也没有变化，所以继续引用同一个 Blob B1。 |

##### 3.8.2 为什么 Git 是快照模型，而不是简单的增量补丁模型

- **不是每次提交只保存一份差异补丁**：Commit 指向的是完整根 Tree；只要能从根 Tree 递归遍历，就能独立还原该提交的项目状态。
- **也不是每次提交复制一整份目录**：对象具有内容寻址特征，未变化的 Blob 和 Tree 可以跨提交共享。
- **差异是比较快照得到的**：执行 `git diff` 时，Git 比较两个 Tree 所代表的目录状态，计算出文件新增、删除和内容变化；差异展示不意味着 Commit 对象本身只保存补丁。
- **底层存储还会进一步压缩**：对象可以被 zlib 压缩，并在 pack 文件中打包；pack 还可能采用 delta 压缩减少相似对象的物理存储空间。这属于存储优化，不改变“Commit 指向完整快照”的逻辑模型。

> **一句话记忆**：Commit 记录“哪个时间点的项目状态”以及“从哪个提交演进而来”；Tree 记录“目录里有什么”；Blob 记录“文件内容是什么”；Tag（附注标签对象）记录“给哪个对象打了什么标签”。每个提交在逻辑上都是完整快照，物理存储上则通过对象复用和压缩避免重复。

### 4. 分支、HEAD 与提交图

#### 4.1 分支本质

分支（Branch）本质上是一个指向某个 Commit 的可移动指针（引用），保存在 `.git/refs/heads/` 下。

```text
A --- B --- C  main
           \
            D --- E  feature
```

* `main` 指向 C，`feature` 指向 E；
* 新建分支只是创建一个很小的引用（Loose Ref，通常记录目标 Commit ID）；引用也可能被打包进 `packed-refs`，对象格式为 SHA-256 的仓库中 ID 长度也不同，因此不应把分支固定理解为“40 字节文件”；
* 在当前分支提交后，当前分支指针自动前移到新 Commit。

#### 4.2 HEAD 指针

`HEAD` 表示当前检出位置。通常情况下，`HEAD` 指向当前分支，当前分支再指向一个 Commit：

```text
HEAD ──> main ──> Commit C
```

切换到 `feature` 后，`HEAD` 改为指向 `feature`。`git log` 默认遍历从 `HEAD` 可达的提交历史；遇到 Merge Commit 时会沿多个父提交继续遍历。若只想查看主线历史，可使用 `git log --first-parent`。

#### 4.3 分离 HEAD（Detached HEAD，游离态）

##### 4.3.1 什么是游离态

游离态（Detached HEAD）是指 `HEAD` 不再指向某个分支名称，而是直接指向一个具体的 Commit：

```text
HEAD ──> Commit C

main ──> Commit B
feature ──> Commit D
```

此时当前检出位置是 Commit C，但 `main`、`feature` 等分支指针都不会因为当前操作而自动移动。游离态是一种完全合法的 Git 状态，不代表仓库损坏，也不代表代码只读。

##### 4.3.2 如何进入游离态

```bash

# 检出某个历史提交

git switch --detach <commit>

# 检出远程跟踪分支对应的提交（只查看，不在远程分支上直接开发）

git switch --detach origin/main

# 检出标签对应的提交

git switch --detach v1.0.0

# 旧写法：检出提交、标签或远程跟踪分支

git checkout <commit>
```

常见用途：

* 临时查看或编译某个历史版本（如 `git checkout v1.6.6.1`）；
* 对比两个版本的行为；
* 复现某个历史提交中的 Bug；
* 在不移动现有分支指针的情况下进行临时验证。

##### 4.3.3 游离态下能否修改和提交

可以。游离态下可以正常编辑文件、暂存和提交，相当于在更新一个「匿名分支」：

```bash
git status
git add .
git commit -m "test on detached HEAD"
```

假设当前检出 C，并创建新提交 X：

```text
A --- B --- C --- X   (HEAD)
             \
              D       (main)
```

这里的 `main` 仍指向 B，`X` 没有自动归属到 `main` 或其他分支，此时 `HEAD` 直接指向 X。

**关键风险**：如果随后切换到其他分支（如 `git switch main`），`HEAD` 会离开 X。若没有任何分支或标签引用 X，它就成为不可达（悬空）提交，之后只能通过 Reflog 或 FSCK 找回，最终可能被垃圾回收清理。

##### 4.3.4 如何安全保留游离态提交

如果在游离态下已经做了修改且希望保留，最简单的做法是在当前位置创建分支：

```bash

# 创建分支并切换到该分支（推荐）

git switch -c rescue-branch

# 旧写法

git checkout -b rescue-branch

# 或只创建分支不切换（HEAD 仍保持游离态）

git branch rescue-branch

# 或将已存在的分支强制移动到当前提交（慎用，会改变原分支指向）

git branch -f master <commit-sha>
```

##### 4.3.5 已经从游离态切走，如何找回提交

优先查 `HEAD` 的操作记录：

```bash
git reflog
git reflog --all
```

找到游离态下创建的提交 SHA 后，立即创建分支引用：

```bash
git branch rescue-branch <commit-sha>
git switch rescue-branch
```

如果 Reflog 中已经找不到，再尝试搜索不可达对象：

```bash
git fsck --full --no-reflogs --unreachable
```

##### 4.3.6 游离态与普通分支的区别

| 对比项 | 普通分支状态 | Detached HEAD 游离态 |
| --- | --- | --- |
| HEAD 指向 | 分支引用 | 具体 Commit |
| 新提交后 | 当前分支指针前移 | HEAD 指向新 Commit，分支指针不动 |
| 是否可修改/提交 | 可以 | 可以 |
| 适合场景 | 持续开发、协作 | 临时查看、测试、复现历史版本 |
| 主要风险 | 分支误删或历史改写 | 切走后新提交没有分支引用，容易遗失 |
| 保留成果 | 正常提交到分支 | 创建分支或标签引用当前提交 |

**记忆要点**：游离态不是“不能提交”，而是“提交不会自动推进某个分支”。只要需要长期保留成果，就在当前提交上创建分支。

#### 4.4 分支指针与 HEAD 的移动对比

| 操作 | 主要影响 |
| --- | --- |
| `git commit` | 创建 Commit，并推进当前分支引用；Detached HEAD 下仅推进 HEAD |
| `git switch <branch>` | HEAD 切换为指向指定分支，并更新暂存区和工作区 |
| `git switch --detach <commit>` | HEAD 直接指向指定 Commit |
| `git branch -f <branch> <commit>` | 强制移动指定分支引用到目标 Commit（不改变 HEAD） |
| `git reset <commit>` | 移动当前分支引用（正常附着状态下）并按模式更新暂存区/工作区 |
| `git merge` | 将另一段历史合入当前分支，必要时创建 Merge Commit |
| `git rebase` | 将当前分支上的提交重新应用到新的基底，产生新的 Commit |

#### 4.5 HEAD^ 与 HEAD\~

两者都用于描述相对提交位置，但含义不同：

* `HEAD^`：选择当前 Commit 的第 1 个父提交（简写自 `HEAD^1`）；
* `HEAD^2`：选择当前 Merge Commit 的第 2 个父提交；
* `HEAD~`：沿第 1 个父提交方向移动 1 代（简写自 `HEAD~1`）；
* `HEAD~n`：沿第 1 个父提交方向连续向前移动 `n` 代。

对于普通非合并提交，`HEAD^` 与 `HEAD~1` 指向同一个父提交。对于 Merge Commit（有多个父提交）：

```text
       A --- B
      /       \
... ---         M --- N
      \       /
       C --- D
```

* `M^1`：M 的第 1 个父提交（主线侧 `B`）；
* `M^2`：M 的第 2 个父提交（被合并分支侧 `D`）；
* `M~1`：沿第 1 父提交方向到达 `B`；
* `M~2`：沿第 1 父提交方向再向前一代到达 `A`；
* `HEAD^2~`：先切换到第 2 个父提交，再沿该分支回退 1 代（到达 `C`）。

```bash
git show HEAD^
git show HEAD^2
git show HEAD~2
git checkout HEAD^~
git checkout HEAD^2~
```

> 记忆：`^` 用于在合并分叉处选择父提交编号（控制方向）；`~n` 用于沿第一父链连续回退步数。

### 5. Git 常见内部目录

普通仓库初始化后，项目根目录通常会出现 `.git` 目录；但在 **Git Worktree** 和 **Submodule** 等场景，工作目录下的 `.git` 可能是一个指向实际 Git 目录的文本文件。需要定位 Git 目录时，可使用 `git rev-parse --git-dir` 或 `git rev-parse --git-common-dir`，不要在脚本中硬编码 `.git/` 路径。

| 路径 | 主要用途 |
| --- | --- |
| `.git/HEAD` | 当前 HEAD 引用 |
| `.git/config` | 当前仓库配置 |
| `.git/description` | 仓库描述信息（主要供 GitWeb 等工具使用） |
| `.git/hooks/` | 客户端或服务端钩子脚本 |
| `.git/info/` | 包含 `.git/info/exclude`（本地忽略规则） |
| `.git/objects/` | Git 对象数据库（Blob / Tree / Commit / Tag） |
| `.git/refs/heads/` | 本地分支引用 |
| `.git/refs/remotes/` | 远程跟踪引用 |
| `.git/refs/tags/` | 标签引用 |
| `.git/index` | 暂存区索引文件 |
| `.git/logs/` | Reflog 记录 |

实际仓库还可能使用 `packed-refs`、pack 文件等优化存储形式，不能假设所有引用都一定以独立文本文件存在。多个 Worktree 共享对象库和部分引用数据，但每个 Worktree 有自己的 `HEAD`、Index 和工作目录。

---

## 第二部分：本地基础操作

### 6. 创建仓库与克隆项目

#### 6.1 初始化仓库

```bash

# 在当前目录新建一个 Git 代码库

git init

# 初始化时指定初始分支名（Git 2.28+）

git init -b main

# 设置以后新建仓库的默认初始分支名

git config --global init.defaultBranch main

# 新建一个目录，将其初始化为 Git 代码库

git init <project-name>

# 初始化裸仓库（没有工作区，常用于服务器端共享仓库）
git init --bare project.git
```

**普通仓库与裸仓库的区别**：普通仓库包含工作区和 Git 元数据，适合日常开发；裸仓库只保存 Git 元数据和对象，没有可直接编辑的工作区，常用作远程共享仓库。不要把服务器端裸仓库当作日常编辑目录。

#### 6.2 克隆远程仓库

```bash

# 下载一个项目和它的整个代码历史

git clone <url>

# 克隆并指定本地目录名

git clone <url> <directory>

# 克隆时自定义远程主机别名（默认为 origin）

git clone -o <remote-name> <url>
```

`git clone` 支持多种协议：

```bash
git clone https://example.com/path/to/repo.git
git clone ssh://user@example.com/path/to/repo.git
git clone git@example.com:path/to/repo.git
git clone git://example.com/path/to/repo.git
git clone /opt/git/project.git
git clone file:///opt/git/project.git
```

> **协议安全性**：SSH 适合使用密钥认证的协作场景；HTTPS 可使用托管平台支持的 Token、OAuth 或凭证管理器；`git://` 协议本身不提供加密和用户认证，不应在不可信网络中传输私有仓库数据。`ftp://`、`rsync://` 等并非现代 Git 日常协作的通用内置传输方式，若环境中能使用，通常依赖额外 remote helper，不建议作为通用示例。

### 7. Git 配置

#### 7.1 配置级别

| 级别 | 命令参数 | 配置文件位置 | 作用范围 |
| --- | --- | --- | --- |
| 系统级 | `--system` | 系统 Git 配置文件（Linux 常见 `/etc/gitconfig`；Windows 路径随安装方式而异） | 当前系统所有用户 |
| 全局级 | `--global` | 用户主目录 `~/.gitconfig` | 当前用户的所有仓库 |
| 仓库级 | `--local`（默认仓库内） | 当前仓库的 Git 配置文件；Worktree 仓库可能还存在 worktree 专属配置 | 当前仓库 |

#### 7.2 提交身份配置（重要）

`user.name` 和 `user.email` 用于写入 Commit 的 Author / Committer 元数据，**不是 GitHub / GitLab 的登录凭证，也不负责 SSH 或 HTTPS 认证**。平台可能依据已验证的提交邮箱将 Commit 关联到账号，但即使邮箱相同，也不能替代 SSH Key、Token 或 OAuth 认证。建议按个人、公司仓库分别配置：

```bash
git config --global user.name "Your Name"
git config --global user.email "you@example.com"

# 当前仓库单独配置（会覆盖全局配置）

git config user.name "Project Name"
git config user.email "project@example.com"
```

> **配置优先级**：通常为 system → global → local → worktree → command（命令行 `-c`）；后面的更具体配置可覆盖前面的值。Worktree 配置需启用 `extensions.worktreeConfig` 后才可使用。

### 7.3 查看和编辑配置

```bash

# 显示当前所有生效的 Git 配置

git config --list
git config -l

# 查看全局配置

git config --global -l

# 查看某个配置项及其来源文件

git config --show-origin --get user.name

# 查看所有层级的配置及其来源

git config --show-origin --list

# 编辑 Git 配置文件（全局或项目）

git config --global -e
git config -e
```

#### 7.4 代理配置

```bash

# 设置全局 HTTP / HTTPS 代理

git config --global http.proxy http://127.0.0.1:10808
git config --global https.proxy http://127.0.0.1:10808

# 取消全局代理

git config --global --unset http.proxy
git config --global --unset https.proxy
```

#### 7.5 换行符配置：core.autocrlf

不同操作系统的行尾符（Line Endings）：

| 类型 | 含义 | 表示 | 常见系统 |
| --- | --- | --- | --- |
| CRLF | Carriage-Return Line-Feed（回车换行） | `\r\n` | Windows |
| LF | Line Feed（换行） | `\n` | Linux、macOS (OS X) |
| CR | Carriage Return（回车） | `\r` | 早期 Mac 系统 |

`core.autocrlf` 控制 Git 对文本文件换行符的自动转换：

```bash

# Windows 推荐：提交时将 CRLF 转为 LF，检出时将 LF 转为 CRLF

git config --global core.autocrlf true

# macOS / Linux 推荐：提交时将 CRLF 转为 LF，检出时不转换（保持 LF）

git config --global core.autocrlf input

# 不做任何换行符转换，按原样提交与检出

git config --global core.autocrlf false
```

转换规则对照：

| 配置值 | 提交到仓库时 | 检出到工作区时 | 转换流向示意 |
| --- | --- | --- | --- |
| `true` | CRLF 转 LF | LF 转 CRLF | `x -> LF -> CRLF` |
| `input` | CRLF 转 LF | 不转换 | `x -> LF -> LF` |
| `false` | 不转换 | 不转换 | `x -> x -> x` |

> 提示：`input` 并非 Windows 上绝对不能使用，它表示提交时规范化 CRLF 为 LF、检出时不做反向转换；实际应根据编辑器、构建工具和团队约定选择。跨平台团队更推荐用仓库内 `.gitattributes` 明确指定文件类型和行尾规则，并在修改规则后评估是否需要执行 `git add --renormalize .`（Git 2.16+）。
> **规则优先级提醒：** 上表描述的是常见默认行为，不代表所有文件都必然按 `core.autocrlf` 转换。具体路径的 `.gitattributes`（例如 `text`、`eol`、`-text`）以及 clean/smudge filter 都可能改变实际结果；排查时应结合 `git check-attr -a -- <file>`、`git config --show-origin --get core.autocrlf` 和 `git ls-files --eol <file>` 一起判断。

当 `.gitattributes` 行尾规则发生变化，需要按新规则重新规范化已跟踪文件时，可先检查差异，再执行：

```bash
# 先检查规则变更可能造成的差异
git status
git diff --stat

# 按当前属性规则重新规范化已跟踪文件并更新暂存区
git add --renormalize .
```

执行后应检查 `git diff --cached`，确认没有把不相关文件或二进制文件误纳入提交。

#### 7.6 配置 Git 别名（Alias）

如果觉得 `status`、`checkout`、`commit` 等命令输入繁琐，可以配置命令别名：

```bash

# 配置常用别名

git config --global alias.st status
git config --global alias.co checkout
git config --global alias.br branch
git config --global alias.ci commit

# 配置带参数的日志别名

git config --global alias.lg "log --oneline --graph --decorate --all"

# 查看已配置的别名

git config -l | grep alias
```

> 注：如果终端使用 `oh-my-zsh`，启用其内置的 `git` 插件（[oh-my-zsh git plugin](https://github.com/ohmyzsh/ohmyzsh/tree/master/plugins/git)）即可直接使用大量开箱即用的快捷别名（如 `gst`、`ga`、`gcmsg`、`gp`、`gl` 等）。

#### 7.7 多账号与凭证管理（SSH Config / includeIf / Credential Helper）

在同一台电脑同时使用公司仓库（如 GitLab）与个人仓库（如 GitHub）时，建议同时隔离 **SSH 密钥**与 **Git 提交身份**：

1. **多 SSH 密钥隔离（`~/.ssh/config`）**：

   ```sshconfig

   # 个人 GitHub：使用独立别名

   Host github-personal
       HostName github.com
       User git
       IdentityFile ~/.ssh/id_ed25519_personal
       IdentitiesOnly yes

   # 公司 GitLab：Host 是本地别名，HostName 才是真实服务器地址

   Host gitlab-work
       HostName gitlab.company.com
       User git
       IdentityFile ~/.ssh/id_ed25519_work
       IdentitiesOnly yes
   ```

2. **按目录自动切换提交身份（`~/.gitconfig` 中使用 `includeIf`）**：

   ```ini
   [user]
       name = PersonalName
       email = personal@example.com

   # 只要仓库位于 ~/work/ 目录下，自动加载公司配置

   [includeIf "gitdir:~/work/"]
       path = ~/.gitconfig-work
   ```

   在 `~/.gitconfig-work` 中单独设置公司的 `name` 和 `email`，即可避免把个人邮箱提交进公司仓库。使用 SSH 别名时，远程 URL 的主机部分也要使用别名，例如 `git@github-personal:account/repo.git` 或 `git@gitlab-work:group/repo.git`；只配置 `IdentityFile` 而继续使用不匹配的 Host 名称，可能仍会选中其他密钥。

3. **HTTPS 凭证与 PAT（个人访问令牌）缓存**：

   HTTPS Git 认证不要默认使用网站登录密码：GitHub 不接受账号密码作为 Git HTTPS 凭证；GitLab、自建平台则取决于服务器版本与认证策略，常见方式包括 PAT、OAuth 或平台凭证管理器。优先使用 Git Credential Manager 等安全凭证助手，避免把 Token 明文写入脚本或配置文件：

   ```bash

   # Windows（Git Credential Manager）

   git config --global credential.helper manager
   
   # macOS（钥匙串）

   git config --global credential.helper osxkeychain
   
   # Linux（内存中缓存，默认 900 秒，可加 --timeout=3600）

   git config --global credential.helper cache
   ```

#### 7.8 `.gitattributes` 深度配置

相比本机私有的 `core.autocrlf`，仓库根目录的 `.gitattributes` 会随代码提交，能让团队所有成员保持一致的换行符、二进制识别与合并策略：

```gitattributes

# 自动识别文本文件，仓库内统一存 LF

* text=auto

# 显式指定脚本与配置使用 LF，Windows 批处理使用 CRLF

*.sh text eol=lf
*.yml text eol=lf
*.bat text eol=crlf

# 显式标记二进制文件（不做换行符转换，不尝试文本 diff/merge）

*.png binary
*.jpg binary
*.pdf binary
*.jar binary

# 禁用该文件的文本 diff 展示（不会自动设置合并策略）
package-lock.json -diff
```

### 8. `.gitignore` 规则与实战指南

> **核心一句话**：`.gitignore` 通过逐行匹配「路径 + 通配符 + 否定规则」，告诉 Git 哪些**未跟踪**的文件或目录不要纳入版本控制。GitHub 官方维护了各类语言的参考模板：[github/gitignore](https://github.com/github/gitignore)。

#### 8.1 语法速查表

| 符号 / 写法 | 核心含义 | 典型示例 | 匹配说明 |
| --- | --- | --- | --- |
| `#` | 注释 | `# 编译产物` | 行首 `#` 表示注释；空行用于分组，均不参与匹配 |
| `\` | 转义字符 | `\#file.txt` | 匹配包含 `#`、`!` 或末尾空格的特殊文件名 |
| `abc` | 名称匹配 | `target` | 匹配任意层级下名为 `abc` 的文件或目录 |
| `abc/` | 目录匹配 | `target/` | 结尾带 `/`，**仅匹配目录**，不匹配同名文件 |
| `/abc` | 根目录匹配 | `/target/` | 开头带 `/`，**仅匹配当前 `.gitignore` 所在层级**，不匹配深层子目录 |
| `abc/def` | 相对路径匹配 | `src/test/` | 包含中间 `/` 时，从 `.gitignore` 所在目录开始按路径结构匹配 |
| `*` | 任意字符 | `*.class` | 匹配 0 个或多个非 `/` 字符 |
| `?` | 单个字符 | `test?.java` | 匹配单个非 `/` 字符（如 `test1.java`，不匹配 `test12.java`） |
| `[]` | 字符集合 | `file[0-9].txt` | 匹配括号内的任意单个字符 |
| `**` | 跨目录通配 | `a/**/b` | 匹配任意层级的目录（如 `a/b`、`a/x/y/b`） |
| `!` | 取消忽略 | `!important.log` | 排除前面的忽略规则（后写的规则覆盖先写的规则） |

#### 8.2 核心机制与重点解析

1. **`/` 的位置决定匹配范围（最关键）**：
   * `target/`（推荐用于多项目仓库）：匹配仓库中**所有层级**的 `target` 目录（如 `target/`、`project-a/target/`）。
   * `/target/`（仅限根目录）：仅匹配**仓库根目录**下的 `target/`，`project-a/target/` 不会被忽略。
   * `**/target/`：语义上与 `target/` 效果一致；除非需要匹配 `a/**/b` 这种中间跨层路径，否则直接写 `target/` 即可。
2. **`*` 通配符的边界**：`*` **不会匹配路径分隔符 `/`**。
   * `*.class` 之所以能忽略子目录里的文件，是因为规则里没有任何 `/`，Git 会对所有层级的 basename 进行匹配。
   * 一旦规则中包含 `/`（例如 `logs/*.log`），`*` 就只匹配 `logs/` 这一层的文件，不会匹配 `logs/2026/app.log`（此时需用 `logs/**/*.log`）。
3. **`!` 取消忽略与覆盖原则**：
   * 同一文件中，后面的规则可以覆盖前面的规则：

```gitignore
     *.log           # 忽略所有日志
     !important.log  # 但保留 important.log
     
     ```

   * **父目录被忽略的限制**：如果某个父目录已经被整目录忽略（如 `build/`），Git 在扫描时会直接跳过该目录，导致内部写 `!build/keep.jar` **无法生效**。必须改写为仅忽略内部文件（如 `build/*` 再配合 `!build/keep.jar`）。
4. **规则作用域与优先级（从高到低）**：
   1. 命令行显式提供的排除规则（仅支持这些规则的命令）；
   2. 各级 `.gitignore`：同一层级中后出现的匹配规则优先；越靠近目标文件的子目录 `.gitignore`，可以覆盖父目录 `.gitignore` 的规则；
   3. `.git/info/exclude`（仅当前仓库生效，不提交）；
   4. 全局忽略文件（通过 `core.excludesFile` 配置，适合存放个人操作系统或 IDE 规则）。

   **注意**：已经被 Git 跟踪的文件不受 `.gitignore` 影响；如果某个父目录整体被排除，通常不能只靠对子文件写 `!` 规则重新纳入，因为 Git 不会继续遍历被排除的目录。

#### 8.3 多项目仓库实战模板（Java + 前端通用）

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

#### 8.4 常见踩坑、排查与记忆模型

1. **修改 `.gitignore` 后，已提交的文件依然被跟踪？**

   `.gitignore` **只对未跟踪（Untracked）的文件生效**。已被提交进历史的文件需手动停止追踪并提交：

```bash
   git rm --cached application.log
   git rm -r --cached target/
   git commit -m "chore: stop tracking ignored files"
   
   ```

2. **定位某文件为什么被忽略（或没被忽略）**：

```bash
   git check-ignore -v module-a/target/app.jar

   # 输出示例：.gitignore:5:target/    module-a/target/app.jar
   
   ```

3. **记忆思维模型**：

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

   **黄金法则**：80% 的场景只需掌握 `*`（通配）、目录末尾 `/`、`!`（例外），以及修改后记得清理已跟踪缓存（`git rm --cached`）。

### 9. 文件状态、暂存与提交

#### 9.1 查看状态

```bash

# 查看详细状态及下一步操作提示

git status

# 查看简写状态

git status -s
```

`git status -s` 的每条记录通常采用 `XY PATH` 格式：左侧 `X` 表示 Index（暂存区）相对 `HEAD` 的状态，右侧 `Y` 表示工作区相对 Index 的状态。出现冲突时，两个位置表示未合并状态，不应再简单按“暂存/工作区”理解。

| 标记 | 含义 |
| --- | --- |
| ` M` | 工作区修改，尚未暂存 |
| `M ` | 修改已暂存，工作区没有额外修改 |
| `MM` | 修改已暂存，之后工作区又有新修改 |
| `A ` | 新文件已暂存 |
| ` D` / `D ` | 工作区删除 / 删除已暂存 |
| `R ` / ` R` | Index 中检测到重命名 / 工作区相对 Index 检测到重命名；若已暂存重命名后工作区又修改该路径，可能显示为 `RM` |
| `T ` / ` T` | 文件类型变化（例如普通文件与符号链接之间变化） |
| `C ` / ` C` | 检测到复制；是否显示取决于复制检测配置 |
| `??` | 未跟踪文件 |
| `!!` | 被忽略的文件（需使用 `git status --ignored -s` 才显示） |
| `UU` | 双方均修改，处于未合并冲突状态 |

脚本解析状态时不要依赖面向人的短格式，建议使用稳定的 `git status --porcelain=v1` 或 `--porcelain=v2`；处理任意文件名时优先使用 `-z`，避免空格、换行等特殊字符导致解析错误。

#### 9.2 添加到暂存区

```bash

# 添加指定文件到暂存区

git add <file1> <file2>

# 添加指定目录（包括子目录）到暂存区

git add <dir>

# 添加当前目录所有变更

git add .

# 添加整个仓库所有变更（包含新增、修改、删除）

git add -A
git add --all

# 仅暂存已跟踪文件的修改和删除，不包含未跟踪文件

git add -u

# 交互式添加，可分次提交同一文件的不同部分（hunk）

git add -p
```

`git add` 的本质是：把文件当前内容写入或复用对象库中的 Blob，并更新 Index，使暂存区记录下一次提交要包含的文件版本。注意，`git add .` 以当前目录为路径范围；在子目录执行时，不应将它与从仓库根目录执行的全仓库 `git add -A` 混为一谈。

#### 9.3 提交

```bash

# 提交暂存区全部内容到仓库区

git commit -m "message"

# 直接提交指定路径的工作区内容（--only 语义）
# 注意：其他已暂存文件不会包含在这次提交中

git commit --only -m "message" -- <file1> <file2>

# 更直观、推荐的方式：先暂存，再提交暂存区

git add <file1> <file2>
git commit -m "message"

# 打开编辑器填写提交信息

git commit

# 提交时显示所有 diff 信息

git commit -v

# 跳过暂存区，直接提交工作区自上次 commit 后的变化（仅对已追踪文件有效，对 Untracked 无效）

git commit -a -m "message"

# 修改上一次提交：用新的 commit 替换上一次 commit（改变 commit 哈希）

git commit --amend -m "new message"

# 合并暂存区新修改并沿用上一次的提交信息

git commit --amend --no-edit

# 从上一次提交复制提交说明并复用作者信息（通常无需单独使用）

git commit --amend -C HEAD
```

> `--amend` 会使用与原提交相同的父节点创建一个新 Commit 替换当前分支的最新提交。适合修改尚未推送的本地提交；若已推送并被他人拉取，改写历史会引发协作冲突。

#### 9.4 删除、重命名与恢复

```bash

# 删除工作区文件，并将删除操作放入暂存区
# 若文件有尚未暂存的修改，Git 可能拒绝删除；确认丢弃时才考虑 -f

git rm <file>

# 停止追踪指定文件（从暂存区移除），但保留在工作区

git rm --cached <file>

# 重命名或移动文件，并将改名操作放入暂存区

git mv <old-path> <new-path>
```

`git mv old new` 会移动工作区文件并更新 Index。Git 的底层历史并不保存独立的“Rename 对象”；在比较不同 Tree 时，Git 根据内容相似度等启发式规则推断重命名。因此，文件改名能否显示为 Rename，可能受文件内容变化和相似度阈值影响。

`git mv old new` 在常见场景下等同于以下三条命令：

```bash
mv old new
git rm old
git add new
```

如果直接在磁盘手动删除了已纳入版本控制的文件：

* 若想确认删除并提交：运行 `git rm <file>` 或 `git add <file>`，再 `git commit`；
* 若属于误删、尚未暂存：运行 `git checkout -- <file>`（或 `git restore <file>`）即可从版本库/暂存区一键恢复；
* 若已经把删除操作暂存了：先 `git reset HEAD <file>`（或 `git restore --staged <file>`）取消暂存，再 `git checkout -- <file>` 恢复文件。
* 注意：**从未被添加到版本库就被删除的文件，无法通过 Git 恢复。**

#### 9.5 Commit 规范与提交签名

##### Conventional Commits（约定式提交）

推荐格式：`<type>(<scope>): <subject>`

| 常见 `type` | 适用场景 |
| --- | --- |
| `feat` | 新增功能 |
| `fix` | 修复 Bug |
| `docs` | 仅修改文档 |
| `style` | 代码格式调整（不影响逻辑运行） |
| `refactor` | 代码重构（既非新增功能也非修 Bug） |
| `perf` | 性能优化 |
| `test` | 增加或修改测试 |
| `chore` | 构建过程、依赖或辅助工具变动 |

##### 提交签名（GPG / SSH Sign）

企业合规或开源项目常要求验证提交者身份，可使用 `-S` 为提交签名：

```bash

# 使用 GPG 或 SSH 密钥进行提交签名

git commit -S -m "feat: add signed commit"

# 开启全局自动签名

git config --global commit.gpgsign true

# 若使用 SSH 密钥代替 GPG 签名（Git 2.34+）

git config --global gpg.format ssh
git config --global user.signingkey ~/.ssh/id_ed25519.pub

# 查看提交签名验证结果

git log --show-signature -1

# 验证指定提交的签名
git verify-commit HEAD
```

> SSH 提交签名的验证通常还需要配置 `gpg.ssh.allowedSignersFile`，用于把允许的签名公钥与身份对应起来。签名验证证明签名与密钥匹配，并不自动证明该密钥所属人员具有仓库写入或发布权限。

### 10. 查看差异与历史

#### 10.1 diff：比较不同区域

| 命令 | 比较内容 |
| --- | --- |
| `git diff` | 工作区 vs 暂存区（已暂存的修改此处看不到） |
| `git diff --cached` / `git diff --staged` | 暂存区 vs `HEAD`（上一次提交） |
| `git diff HEAD` | 工作区 + 暂存区总体变化 vs `HEAD` |
| `git diff <commit1> <commit2>` | 两次提交之间的差异 |
| `git diff <branch1>...<branch2>` | 比较两分支 Merge Base 到 `<branch2>` 的差异（即第二个分支从共同祖先之后引入的变化），不是对称差异 |

```bash

# 查看某文件在工作区未暂存的差异

git diff -- <file>

# 查看已暂存差异

git diff --cached

# 检查空白字符错误（如行尾多余空格、空白错误）

git diff --check

# 查看当前工作区相对于约一天前 HEAD 位置的净差异统计
# 结果依赖本地 Reflog；它不是精确的个人代码产出统计

git diff --shortstat "HEAD@{1 day ago}"
```

#### 10.2 log：查看提交历史

```bash

# 显示当前分支完整版本历史

git log

# 简洁显示（一行一个）

git log --pretty=oneline
git log --oneline

# 图形化显示分支合并历史

git log --oneline --graph --decorate --all

# 显示最近 n 次提交

git log -5

# 显示每次 commit 变更的文件增减行统计

git log --stat

# 显示每次 commit 的详细 diff（如最近 1 次）

git log -p -1

# 搜索指定字符串出现次数发生变化的提交（Pickaxe -S）

git log -S "keyword"

# 搜索补丁中新增或删除行匹配正则表达式的提交（Pickaxe -G）

git log -G "regex-pattern"

# 按提交信息（message）搜索

git log --grep="pattern"

# 查看某个文件的版本历史（包括文件改名）

git log --follow -- <file>

# 旧命令（类似）

git whatchanged <file>

# 查看指定文件相关的每一次 diff

git log -p -- <file>
```

**自定义格式输出（`--pretty=format`）**：

```bash
git log --graph --pretty=format:"%h - %an, %ar : %s"
```

常用格式占位符：

| 占位符 | 含义 |
| --- | --- |
| `%H` / `%h` | 完整提交哈希 / 简短提交哈希 |
| `%an` / `%ae` | 作者名字 / 作者邮箱 |
| `%cn` / `%ce` | 提交者名字 / 提交者邮箱 |
| `%ar` / `%ad` | 相对时间（如 2 days ago）/ 提交日期 |
| `%s` | 提交说明（Subject） |

#### 10.3 其他历史与元数据查看命令

```bash

# 显示某次提交的元数据和完整代码变动

git show <commit>

# 只显示提交信息元数据

git show -s --format=fuller <commit>

# 显示某次提交发生变化的文件列表

git show --name-only <commit>

# 显示某次提交时某个文件的内容

git show <commit>:<filename>

# 显示所有提交过的用户，按提交次数排序

git shortlog -sn

# 显示指定文件每一行是谁在哪个 commit 修改的

git blame <file>
```

---

## 第三部分：分支与提交历史管理

### 11. 分支管理命令

#### 11.1 查看分支

```bash

# 列出所有本地分支（星号 * 标出当前分支）

git branch

# 查看所有分支及各自最后一次提交

git branch -v

# 列出所有远程分支

git branch -r

# 列出所有本地和远程分支

git branch -a

# 查看分支与上游跟踪关系

git branch -vv

# 查看已经合入当前分支的所有分支

git branch --merged

# 查看尚未合入当前分支的分支

git branch --no-merged
```

#### 11.2 创建、切换、重命名和删除

```bash

# 新建一个分支（依然停留在当前分支）

git branch <branch-name>

# 基于指定 commit 新建一个分支

git branch <branch-name> <commit-hash>

# 新建并切换到该分支（推荐新命令）

git switch -c <branch-name>

# 旧写法

git checkout -b <branch-name>

# 切换到指定分支

git switch <branch-name>

# 旧写法

git checkout <branch-name>

# 切换到上一个分支

git switch -
git checkout -

# 重命名分支

git branch -m <new-name>
git branch -m <old-name> <new-name>

# 安全删除本地分支（仅允许删除已合并分支，需先切到其他分支）

git branch -d <branch-name>

# 强制删除本地分支（丢弃未合并分支时使用）

git branch -D <branch-name>

# 强制将指定分支指针指向某 commit（谨慎使用）

git branch -f <branch-name> <commit-hash>
```

删除分支只是删除指向该 commit 的指针，不会立刻删除提交对象本身，在日志或 Reflog 中仍可找到之前的 commit 记录。

#### 11.3 checkout 与 switch / restore 的职责划分

`checkout` 兼有切换分支、检出提交和恢复文件等功能。较新的 Git（2.23+）将其拆分为更清晰的命令：

| 旧命令 | 新命令 | 用途 |
| --- | --- | --- |
| `git checkout <branch>` | `git switch <branch>` | 切换分支 |
| `git checkout -b <branch>` | `git switch -c <branch>` | 创建并切换分支 |
| `git checkout -- <file>` | `git restore <file>` | 恢复工作区文件 |
| `git reset HEAD <file>` | `git restore --staged <file>` | 将文件从暂存区撤出 |
| `git checkout <commit>` | `git switch --detach <commit>` | 进入分离 HEAD 状态 |

**`checkout` 图解行为补充**：

* 指定文件名（如 `git checkout HEAD~ foo.c`）或 `-p` 选项时：从指定提交将文件同时复制到**暂存区和工作区**，当前分支不会发生变化；若不指定提交，则从暂存区复制到工作区。
* 指定本地分支名时：`HEAD` 移动到目标分支，暂存区和工作区同步为目标提交内容；仅存在于老提交的文件会被删除，未追踪文件保持不变。


#### 11.4 判断分支关系与共同祖先

在合并、变基、回滚或排查分叉前，先理解两个分支的共同祖先（Merge Base）：

```bash
# 查看两个分支的共同祖先
git merge-base main feature/order

# 查看 feature 相对 main 多出的提交
git log --oneline main..feature/order

# 查看 main 相对 feature 多出的提交
git log --oneline feature/order..main

# 查看两个分支之间的左右提交数量
git rev-list --left-right --count main...feature/order
```

`A..B` 表示“从 B 可达、但从 A 不可达”的提交集合；`A...B` 在 `git log` 中表示两侧对称差异，而在 `git diff A...B` 中表示从 Merge Base 到 B 的差异。相同的三个点在不同 Git 命令中含义不完全相同，使用前应区分命令上下文。

### 12. Merge：合并分支

#### 12.1 基本原理与三种情形

`git merge <branch>` 将指定分支的历史合并到当前分支（先切换到接收合并的目标分支）：

```bash
git switch main
git merge feature
```

`git merge` 的三种情况：

1. **无操作**：另一个分支是当前提交的祖先节点，合并什么也不做。
2. **Fast-forward（快进合并）**：当前提交是另一个分支的祖先节点，Git 只需直接向前移动分支指针，不生成新的合并提交。
3. **三方合并（Three-way Merge）**：两个分支各自有独立提交。Git 以共同祖先（Merge Base）和两个分支的最新提交作为三方输入，计算合并结果；成功后通常创建一个有两个父节点的新 Merge Commit。冲突不只发生在“同一文件同一行被不同修改”这一种情况，还可能包括双方新增同名文件、删除与修改冲突、重命名冲突、文件/目录冲突、二进制文件冲突和子模块指针冲突。

#### 12.2 常用参数

```bash

# 禁用 fast-forward，总是创建合并提交（能保留“曾经做过合并”的分支拓扑）

git merge --no-ff <branch-name>

# 完成合并计算后暂停在提交前，便于检查合并结果
# 注意：若可以 Fast-forward，--no-commit 本身无法阻止指针直接前移

git merge --no-ff --no-commit <branch-name>

# 将目标分支的所有变更压缩为一次提交准备（不产生合并父节点关系）

git merge --squash <branch-name>

# 解决冲突并 add 后继续完成合并

git merge --continue

# 放弃合并，恢复到合并前状态

git merge --abort
```

> **注意**：建议在工作区干净时开始 Merge。如果开始合并前已有未提交工作，`git merge --abort` 在某些情况下无法完整还原这些预存修改；重要工作应先提交或 Stash。

#### 12.3 冲突处理与图形化工具

当 Git 无法自动确定合并结果时，会标记冲突。文本内容冲突常在文件中显示如下标记；重命名、删除/修改、二进制文件和子模块冲突不一定会表现为这种文本标记：

```text
<<<<<<< HEAD
当前分支的内容
=======
被合并分支的内容
>>>>>>> feature
```

处理步骤：

1. 运行 `git status` 查看冲突文件；
2. 手动编辑冲突文件，决定保留当前分支、目标分支或组合两者内容，并删除 `<<<<<<<`、`=======`、`>>>>>>>` 标记；
3. 运行 `git add <file>` 标记冲突已解决；
4. 运行 `git commit` 或 `git merge --continue` 完成合并提交。

**使用图形化合并工具**：

```bash
git mergetool
```

在 macOS 下可根据提示使用 `opendiff` 启动 Xcode 自带的 FileMerge 工具，直观选择保留左边、右边或合并两边修改。


#### 12.4 冲突时的 Index 阶段与 ours / theirs

发生内容冲突时，Index 中可能为同一路径保留多个暂存阶段（stage）：

| 阶段 | 含义 | 常见角色（普通 Merge） |
| --- | --- | --- |
| Stage 1 | 共同祖先版本 | Merge Base |
| Stage 2 | 当前分支版本 | ours / `HEAD` |
| Stage 3 | 被合并分支版本 | theirs |

可使用以下命令检查未合并条目：

```bash
# 列出冲突文件及 Index 中的各阶段对象

git ls-files -u

# 查看冲突文件的共同祖先、ours、theirs 版本

git show :1:<file>
git show :2:<file>
git show :3:<file>
```

> **Rebase 的易混淆点**：Rebase 逐个重放当前分支提交时，冲突语境中的 `ours` 通常是正在 Rebase 到其上的目标基底（例如 `main`），`theirs` 通常是当前正在重放的功能分支提交。因此不要机械地认为 Rebase 时 `ours` 就是自己写的功能代码。执行 `git checkout --ours/--theirs` 或 `git restore --ours/--theirs` 前，先确认当前冲突操作和两侧实际内容。

解决冲突后应检查完整文件、运行测试，再执行 `git add <file>` 和对应操作的 `--continue`；不要仅因冲突标记消失就认为结果正确。

### 13. Rebase：变基

#### 13.1 基本原理

Rebase（衍合/变基）是合并代码的另一种方式。Merge 会整合两段历史：若当前提交是另一分支的祖先，可能只执行 Fast-forward；若双方已经分叉，通常会创建一个 Merge Commit。Rebase 则是把当前分支相对于共同祖先的提交，在目标分支的最新提交之上**按顺序重新重放（可理解为自动应用一组提交变更）**，生成一组新的 Commit（哈希值会改变），使普通线性分支历史保持线性。默认 Rebase 通常会跳过合并提交；若需要保留分支拓扑，应了解 `--rebase-merges`，但它也会重建相关合并历史，仍属于历史改写。

变基前：

```text
      C1 --- C2  feature
     /
A --- B --- M1  main
```

在 `feature` 上执行 `git rebase main` 后：

```text
A --- B --- M1 --- C1' --- C2'  feature
```

旧的 `C1`、`C2` 不再被分支引用，之后可再切回 `main` 执行 `git merge feature` 完成快进移动。

#### 13.2 基本命令与范围限定（`--onto`）

```bash

# 将当前分支的提交变基到目标分支之上

git switch feature
git rebase main

# 变基到指定 commit

git rebase <commit>

# 使用 --onto 限制重演范围：

# 将 <branch> 上从 <upstream> 之后开始的提交，重演到 <newbase> 上

# 例如：在 main 上重演当前 topic 分支自 169a6 以来的最近提交

git rebase --onto main 169a6 topic

# 解决冲突后继续

git rebase --continue

# 跳过当前产生冲突的提交

git rebase --skip

# 放弃整个 rebase，恢复到操作前状态

git rebase --abort
```

**交叉分支换基（向上游/下游移动 Base）**：

假设两个分支 `a` 和 `b` 在 `604ad92` 分叉：

* **向下游移动 Base**：当前在 `b` 分支，执行 `git rebase <a分支某提交>`，即可将 `b` 的提交重放到 `a` 分支的新位置上。
* **向上游移动 Base**：如果将基点移到更早的祖先提交，待重放列表中可能会包含原本不属于本分支的提交，此时可在交互式变基中将不需要的提交设为 `skip` 或 `drop`。

#### 13.3 交互式 Rebase（`git rebase -i`）

交互式变基用于丢弃、重排、修改或合并历史提交：

```bash

# 整理最近 4 个提交

git rebase -i HEAD~4

# 将当前分支变基到 master 并交互式调整提交

git rebase -i master
```

编辑器中常用的交互指令：

| 指令 | 缩写 | 作用 |
| --- | --- | --- |
| `pick` | `p` | 保留并应用该提交 |
| `reword` | `r` | 保留该提交，但修改其 commit message |
| `edit` | `e` | 保留该提交，但暂停以便修改文件内容或使用 `git commit --amend` 追加更改 |
| `squash` | `s` | 将该提交合并到前一个提交中，并编辑合并后的提交说明 |
| `fixup` | `f` | 将该提交合并到前一个提交中，但直接丢弃本次提交说明 |
| `exec` | `x` | 在此处执行指定的 shell 命令 |
| `drop` | `d` | 删除该提交（也可直接删除该行） |

**常见实战场景**：

1. **调整提交顺序 / 删改提交**：在 `git rebase -i HEAD~4` 打开的列表中上下移动行顺序（重排）、将某行改为 `reword`（改提交说明）、改为 `drop`（删除），保存退出即可；若某步冲突，只暂存已解决的文件（如 `git add <resolved-files>`），再执行 `git rebase --continue`；避免把无关文件或未完成工作一并暂存。
2. **合并多个提交（Squash）**：执行 `git rebase -i HEAD~2`，将第二个提交前的 `pick` 改为 `squash`，保存后会弹出编辑器合并两次的 commit message。
3. **修改历史中某个旧提交后再恢复顺序**：先 `git rebase -i master` 把目标提交调到最前或标为 `edit`，用 `git commit --amend` 修改后，再通过 `git rebase -i` 调整回原顺序。

#### 13.4 Rebase 冲突处理与黄金法则

Rebase 会逐个重放提交，因此多个提交都可能各自触发冲突。开始 Rebase 前应尽量保持工作区干净；每次遇到冲突时：

```bash

# 1. 手动解决冲突

# 2. 暂存修改（注意：不要执行 git commit，除非处于 edit 暂停态）

git add <resolved-files>

# 3. 继续重放下一个提交

git rebase --continue
```

**重要黄金法则（ProGit）**：**Do not rebase commits that exist outside your repository.**

不要对已经推送到公共远程仓库、且可能已有他人基于它开发的提交执行 Rebase 并强推。如果公共分支历史确需重写，必须由仓库管理员统一协调；协作者应根据新的远程基线重新克隆，或在确认本地独有提交后按团队指引重新应用，不能把 `git pull --rebase` 当成所有历史重写场景的自动修复方案。个人本地尚未共享的分支则非常适合用 Rebase 保持整洁。

#### 13.5 Git 协作规范：开发分支用 Rebase，主干与发布分支用 Merge

在团队协作和生产发布中，建议采用以下基本原则：

> **个人且尚未被他人依赖的开发提交可以使用 Rebase 整理历史；对已经共享的公共分支，不要擅自改写其历史。主干合入策略（Merge Commit、Squash Merge 或平台提供的 Rebase-and-merge）应由团队统一规定；若团队重视合并节点和分支审计，优先采用 Merge Commit。**

这里需要区分两种操作：

- **允许的场景**：在自己的 `feature/*` 分支上执行 `git rebase origin/main`，把自己尚未共享的提交重新应用到最新主干之上。变更的是自己的开发提交，公共主干本身不会被改写。
- **禁止的高风险场景**：对已经发布到公共主干或生产分支的提交执行 Rebase，并通过强制推送替换远程历史。这样会改变公共提交 ID，破坏其他协作者已有的提交关系。

##### 1. 为什么生产分支优先使用 Merge

| 考量 | Merge 的优势 | 实际价值 |
| --- | --- | --- |
| 可追溯与审计 | 可以保留分支汇入主干的合并记录；使用合并提交时，还能明确记录合并节点及其父提交 | 线上问题排查时，更容易识别某批功能变更何时进入主干 |
| 回滚与故障处理 | 合并提交为一组功能变更提供了明确的历史边界 | 需要整体撤回某次合入时，可以围绕对应合并记录分析和执行回退 |
| 公共历史稳定 | Merge 不需要重写已有公共提交的哈希 | 避免其他开发者、CI/CD、发布 Tag 和审计记录所依赖的提交关系发生变化 |
| 团队协作 | 合并操作在当前主干历史上追加结果，而不是替换已经共享的历史 | 减少强制推送后其他协作者需要重新同步、修复分叉的情况 |

> 注意：Merge 并不意味着每次合并都会产生一个 Merge Commit。Fast-forward 合并只移动分支指针；若需要明确保留合并节点，可使用 `git merge --no-ff` 或平台的 Create a merge commit。平台的 Squash Merge 会把功能分支的变更压缩为一个新提交；Rebase-and-merge 通常会在目标分支上创建重放后的新提交。后两者都不会保留原功能分支完整的提交拓扑。团队应明确选择一种默认策略，不能把“主干禁止改写历史”误解为“所有 PR 合并方式都必须产生 Merge Commit”。

##### 2. 什么时候可以使用 Rebase

| 场景 | 是否建议 | 原因 |
| --- | --- | --- |
| 个人本地 `feature/*` 分支同步最新主干 | 推荐 | 将自己的提交重新应用到最新主干之后，减少不必要的分叉 |
| 提交 PR / MR 前整理零碎提交 | 推荐，但应遵守团队约定 | 可以通过交互式 Rebase 合并试错提交、调整提交顺序或修改提交说明，便于 Code Review |
| 多人共同使用、他人已经基于其开发的分支 | 不建议改写历史 | 改写后其他成员仍基于旧提交，容易形成重复提交或历史分叉 |
| 已经推送且被他人依赖的 `main` / `master` / `release` 等公共或生产分支 | 不应由个人擅自改写历史；仅可按组织批准的迁移/修复流程操作 | 公共提交 ID 是协作、发布和自动化流程的共同依据 |

##### 3. 推荐的生产发布与合入规范

1. **保护公共分支**：在 GitHub / GitLab 等代码托管平台开启分支保护，禁止对 `main` / `master` / `release` 直接强制推送；要求通过 PR / MR 合入，并根据团队要求配置审批和状态检查。
2. **开发分支先同步，再提交评审**：个人开发分支可以先获取主干更新，再将自己的未共享提交 Rebase 到最新主干之上；解决冲突后运行测试，并推送开发分支发起 PR / MR。
3. **主干通过 Merge 合入**：评审通过且 CI 检查成功后，将 PR / MR 合入主干。需要保留分支汇入节点时，选择 Merge Commit / `--no-ff` 等策略；不要为了历史线性化而改写公共主干历史。
4. **发布前验证**：无论开发分支采用 Merge 还是 Rebase 同步，都应在合入生产分支前执行完整 CI、自动化测试及必要的人工验证。冲突解决本身可能引入逻辑错误，不能把“冲突已解决”视为“代码正确”。
5. **发布与回滚留痕**：发布时确认目标分支和提交，按团队规范创建版本 Tag 并记录发布信息。需要撤销已进入公共分支的变更时，优先考虑 `git revert`，避免通过 Reset + 强制推送改写公共历史。

##### 4. 一个典型的团队协作流程

```bash

# 1. 在个人功能分支开发

git switch feature/order

# 2. 获取远程主干最新状态

git fetch origin

# 3. 将个人功能分支的提交变基到最新主干之上

git rebase origin/main

# 4. 如有冲突，解决后继续

git add <resolved-files>
git rebase --continue

# 5. 运行测试并推送个人功能分支

git push -u origin feature/order

# 如果该功能分支之前已推送，且团队允许改写这个个人分支，
# 应先 fetch 并确认远端没有他人的新提交，再使用 --force-with-lease：
# git push --force-with-lease origin feature/order

# 6. 通过 PR / MR 进行评审；检查通过后由平台或维护者合并到 main
```

上述流程中的 Rebase 只整理个人功能分支，不改写 `origin/main` 的公共历史。若功能分支此前已推送，且 Rebase 改变了远端已有提交，只有在确认该分支确属个人独占、团队允许改写并核对远端期望 SHA 后，才考虑使用 `git push --force-with-lease`；多人共享分支应先协调，避免未经沟通改写他人依赖的提交。

**记忆原则：私有提交可以整理，公共历史不要随意改写；开发阶段可以 Rebase，主干合入与生产发布优先 Merge。**

### 14. Cherry-pick：挑选提交

#### 14.1 基本原理与用法

当只需要另一个分支中的部分提交（而不是合并整个分支）时，使用 `git cherry-pick`。它会将指定提交的变更在当前分支重新应用，并生成一个新的 Commit（哈希值不同，原分支提交保持不变）。

```bash

# 将单个提交应用到当前分支

git cherry-pick <commitHash>

# 将指定分支的最新一次提交应用到当前分支

git cherry-pick <branch-name>

# 一次应用多个不连续提交

git cherry-pick <HashA> <HashB> <HashC>

# 应用连续范围：A 之后（不含 A）到 B（含 B），要求 A 早于 B

git cherry-pick A..B

# 应用连续范围：包含 A 到 B

git cherry-pick A^..B
```

#### 14.2 常用配置项

| 参数 | 作用 |
| --- | --- |
| `-e`, `--edit` | 打开外部编辑器修改提交信息 |
| `-n`, `--no-commit` | 只更新工作区和暂存区，不自动生成新提交 |
| `-x` | 在提交信息末尾追加 `(cherry picked from commit ...)`，便于追溯来源 |
| `-s`, `--signoff` | 在提交信息末尾追加操作者签名 |
| `-m parent-number`, `--mainline parent-number` | 挑选 Merge Commit 时必须指定主线父分支编号（从 `1` 开始，通常 `1` 是接收合并的主分支，`2` 是被合并的来源分支） |

```bash
git cherry-pick -m 1 <mergeCommitHash>
```

#### 14.3 连续多提交冲突处理

如果一次挑选多个提交（如 `git cherry-pick 4f8e019 dbe9e8a 5c52520`），每个提交都有可能依次发生冲突：

```bash

# 1. 解决当前冲突文件

# 2. 标记为已解决

git add <resolved-files>

# 3. 继续处理下一个待 cherry-pick 的提交

git cherry-pick --continue

# 若想放弃整个 cherry-pick，恢复到操作前状态

git cherry-pick --abort

# 若想退出 cherry-pick，但保留当前已做的修改（不恢复到操作前）

git cherry-pick --quit
```

#### 14.4 跨代码库挑选提交

```bash

# 1. 添加另一个仓库作为远程源

git remote add target <https-or-ssh-repository-url>

# 2. 抓取远程代码到本地

git fetch target

# 3. 查看远程分支日志找到目标 commitHash

git log target/master --oneline

# 4. 挑选应用到当前分支

git cherry-pick <commitHash>
```

#### 14.5 Merge vs Rebase vs Cherry-pick 拓扑图解对比

```mermaid
gitGraph
    commit id: "A"
    commit id: "B"
    branch feature
    checkout feature
    commit id: "C1"
    commit id: "C2"
    checkout main
    commit id: "M1"
    merge feature id: "MergeCommit"
```

* **Merge**：保留完整分叉历史，生成双父节点的 `MergeCommit`（若允许 Fast-forward 则直接前移指针）。
* **Rebase**：将 `feature` 上的 `C1`、`C2` 在 `M1` 之后重放为新哈希 `C1'`、`C2'`，历史呈一条直线。
* **Cherry-pick**：只复制 `feature` 上的某个指定提交（如仅复制 `C2`）到 `main` 末尾生成 `C2'`，不合并整个分支。

### 15. Reset：重置指针与文件状态

#### 15.1 核心原理

`git reset [<模式>] [<提交ID>]` 用于将当前 `HEAD`（以及所附着的分支指针）移动到指定提交，并根据模式决定如何处理**索引（暂存区）**和**工作目录**。如果省略提交 ID，默认使用 `HEAD`（即分支指针不动，仅重置暂存区/工作区）。

#### 15.2 三种模式详细对比

| 模式 | 移动 HEAD 与分支指针? | 重置索引区 (暂存区)? | 重置工作目录? | 对未提交更改是否安全? | 典型使用场景 |
| --- | --- | --- | --- | --- | --- |
| `--soft` | ✅ 是 | ❌ 否 | ❌ 否 | ✅（内容保留） | 只移动分支指针，Index 和工作区完全不动；相对新 HEAD，原提交变更通常显示为已暂存，原有未暂存改动仍保留在工作区 |
| `--mixed`（默认） | ✅ 是 | ✅ 是 | ❌ 否 | ✅（内容保留） | 移动分支指针并重置 Index，工作区文件不主动回退；原提交变更通常变为未暂存修改 |
| `--hard` | ✅ 是 | ✅ 是 | ✅ 是 | ❌ **否（高风险）** | 让 Index 和已跟踪工作区文件与目标提交一致；会丢弃受影响的已跟踪修改，并可能删除/覆盖阻挡目标路径的未跟踪文件，但不等于清空所有未跟踪文件 |

```bash

# --soft：仅移动分支指针，暂存区和工作区不变

git reset --soft <commit-hash>

# --mixed（默认）：移动分支指针并重置暂存区，工作区不变

git reset <commit-hash>

# --hard：移动分支指针并重置暂存区和已跟踪工作区文件
# 可能覆盖阻挡目标路径的未跟踪文件；不会简单等同于删除所有未跟踪文件

git reset --hard <commit-hash>

# 特殊模式：在有本地修改时以不同保护规则重置 Index / 工作区
# 使用前应先阅读具体语义，不要把它们当成 --hard 的别名
git reset --merge <commit-hash>
git reset --keep <commit-hash>
```

#### 15.3 路径模式（仅取消暂存单个文件）

当传入文件名（或 `-p` 交互模式）时，`git reset` 不会移动分支指针，而是用 `HEAD`（或指定提交）中的文件版本覆盖暂存区：

```bash
git reset HEAD <file>

# 新版等价推荐命令

git restore --staged <file>
```

#### 15.4 Reset 后还能恢复吗？

`git reset` 移动当前分支指针后，被移出当前分支历史的 Commit 通常不会立即从对象库删除；在 Reflog 或其他引用仍能找到它、且对象尚未被 GC 清理时，可以先创建救援分支再恢复。执行前 Git 通常会把原分支尖端记录到 `ORIG_HEAD`，可用于短时间内的回退参考，但后续操作可能覆盖它，不能把它当作长期备份。

```bash
# 检查最近的引用移动记录
git reflog

# 若确认要保留旧提交，先建立救援引用
git branch rescue-before-reset <old-sha>
```

工作区中从未 `add` 的普通修改、未跟踪文件或被忽略文件，并不会因为出现在磁盘上就自动进入 Git 对象库；一旦被 `reset --hard` 覆盖或被 `git clean` 删除，Git 通常无法恢复，应依赖 IDE 本地历史、文件系统快照或备份。

### 16. Revert：反向提交

#### 16.1 基本原理

`git revert` 不会移动分支指针去删除旧提交，而是创建一个**新的反向提交**来抵消指定提交引入的变更。对于 Merge Commit，必须用 `-m <parent-number>` 指定主线父提交；选错主线可能撤销错误方向的变更。反向提交也可能冲突，需按常规方式解决并测试。执行前要求工作区没有未提交修改；若当前有工作，先 Commit 或 Stash，避免把无关修改与反向补丁混在一起。

```bash

# 撤销最近一次提交

git revert HEAD

# 撤销指定的某个提交

git revert <commit-hash>

# 撤销多个提交（按参数给定的顺序依次处理）
# 若要撤销一段连续历史，通常按“最新提交 → 较早提交”的逆序处理，避免依赖关系造成冲突

git revert <newest-commit> <older-commit>

# 撤销一个 Merge Commit 时，必须指定保留哪一个父提交作为主线
# -m 1 常见于“撤销合入当前主线的功能分支”，但必须先确认父提交编号

git revert -m 1 <merge-commit-sha>

# 不打开编辑器，使用默认提交信息

git revert --no-edit HEAD

# 只抵消暂存区和工作区变化，不自动创建新 commit

git revert --no-commit HEAD
```

#### 16.2 `git revert` vs `git reset` 对比

| 特性 | `git revert` | `git reset` |
| --- | --- | --- |
| 本质 | 创建一个反向操作的新提交 | 直接移动 `HEAD` 和分支指针 |
| 安全性 | 安全（不改写历史，不丢失记录） | 有风险（改写当前分支历史，`--hard` 会丢工作区数据） |
| 推荐用于 | **已 `push` 到远程的共享提交** | **本地未 `push` 的提交回退** |
| 远程协作表现 | 可直接正常 `git push` | 重写历史后 `push` 会被拒（non-fast-forward），强推会冲突 |

> 实战验证（Learning Git 关卡）：在本地分支 `reset` 后直接 `push` 会因分叉被拒绝；若执行 `git pull` 会将远程旧提交重新合并回来，导致 `reset` 失效；若执行 `git pull --rebase` 则会把本地新提交重放到远程旧提交上。而 `revert` 产生新提交，可以直接顺利 `push`。

```mermaid
flowchart TD
    CMD["撤销提交操作选择"] --> SOFT["git reset --soft<br/>仅移动 HEAD/分支指针<br/>暂存区保留 · 工作区保留"]
    CMD --> MIXED["git reset --mixed (默认)<br/>移动指针 + 重置暂存区<br/>工作区修改保留"]
    CMD --> HARD["git reset --hard (高危)<br/>移动指针 + 重置暂存区 + 覆盖工作区"]
    CMD --> REVERT["git revert (共享分支安全)<br/>指针前移，新增反向提交抵消变更"]
```

#### 16.3 Revert 冲突处理

如果目标提交之后又有新提交修改了同一文件同一位置，`revert` 也会触发冲突。例如三次提交依次把 `a.txt` 改为 `a`、`aa`、`aaa`，此时若 `git revert <aa的提交>`：

```text
<<<<<<< HEAD
aaa
=======
a
>>>>>>> parent of 69d6b2a... aa
```

解决冲突后执行：

```bash
git add a.txt
git revert --continue

# 若想放弃或退出

git revert --abort
git revert --quit
```

### 17. Stash：暂存工作现场

当手头工作尚未完成，但需要临时切换分支修复 Bug 或拉取代码时，可以用 `git stash` 保存工作区和暂存区的修改。Stash 是本地仓库中的引用记录，不会随普通 `git push` 自动共享，也不应当替代正式提交或备份：

```bash

# 保存当前工作现场并添加描述（推荐）

git stash push -m "wip: 修复订单页"

# 快速保存已跟踪文件的工作区和暂存区修改

git stash

# 同时保存未跟踪文件（Untracked）
git stash push -u -m "wip: include untracked"

# 同时保存未跟踪文件和被忽略文件（Ignored），谨慎使用，可能包含本地密钥/环境文件
git stash push -a -m "wip: include ignored"

# 查看 stash 列表

git stash list

# 查看某条 stash 的改动详情

git stash show --stat stash@{0}
git stash show -p stash@{0}

# 恢复最近一次 stash 的内容，并从列表移除（若恢复时冲突则保留记录）

git stash pop

# 恢复指定 stash 并从列表移除

git stash pop stash@{n}

# 恢复最近一次 stash 的内容，但保留在列表中

git stash apply
git stash apply stash@{n}

# 尝试同时恢复原来的暂存状态（Index）；冲突时需检查并处理
git stash apply --index stash@{n}

# 从指定 stash 创建分支并在该分支应用现场，适合原分支基底已变化或恢复冲突时

git stash branch recover-work stash@{n}

# 删除指定或最近一次 stash

git stash drop
git stash drop stash@{n}

# 清空所有 stash（谨慎）

git stash clear
```

| 命令 | 恢复修改 | 删除 stash 记录 |
| --- | --- | --- |
| `git stash apply` | 是 | 否 |
| `git stash pop` | 是 | 成功应用后删除 |
| `git stash drop` | 否 | 是 |

### 18. Tag：标签管理

标签用于给特定 Commit 打上稳定的里程碑标记（如发布版本号 `v1.0.0`）。

#### 18.1 轻量标签 vs 附注标签

| 类型 | 创建命令 | 特点 |
| --- | --- | --- |
| 轻量标签（Lightweight） | `git tag v1.0.0` | 只是一个指向特定 Commit 的引用 |
| 附注标签（Annotated） | `git tag -a v1.0.0 -m "说明"` | 存储在 Git 数据库中的完整对象，包含创建人、时间、说明等信息（推荐用于发版） |

#### 18.2 常用操作

```bash

# 列出所有标签

git tag

# 按模式筛选标签

git tag -l 'v0.6.*'

# 给过去的某个历史 commit 补打标签

git tag -a v1.0.1 -m "补打标签" <commit-hash>

# 查看标签详情及对应 commit

git show v1.1.1

# 删除本地标签

git tag -d v1.0.0

# 推送指定标签到远程仓库

git push origin v1.0.1

# 推送本地全部标签（不仅限于“尚未推送”的标签）

git push origin --tags

# 删除远程标签（建议先删本地标签）

git push origin --delete v1.0.0

# 旧语法

git push origin :refs/tags/v1.0.0

# 基于某个 tag 检出新分支

git switch -c release-fix v1.1.1

# 旧写法

git checkout -b release-fix v1.1.1
```

### 19. Reflog 与 FSCK：提交恢复

#### 19.1 Reflog

Reflog 记录本地引用（例如 HEAD）曾经指向过哪些位置，可用于找回误 Reset、误移动引用或误删分支后仍可访问的提交。

```bash

# 查看 HEAD 的操作历史

git reflog

# 查看所有引用的 Reflog

git reflog --all
```

典型输出：

```text
a1b2c3d HEAD@{0}: checkout: moving from dev to main
e4f5g6h HEAD@{1}: commit: 修复通信异常
i7j8k9l HEAD@{2}: commit: 优化协议解析
```

#### 19.2 误删分支恢复

如果误删了 `dev`，先查找删除前分支最后一次提交的 SHA：

```bash
git reflog --all
```

找到目标 SHA 后重新创建分支：

```bash

# 创建分支，不切换

git branch dev <commit-sha>

# 创建并切换

git switch -c dev <commit-sha>
```

验证：

```bash
git branch -v
git log --oneline --graph -10
```

#### 19.3 FSCK 查找不可达提交

如果 Reflog 中找不到，可以尝试：

```bash
git fsck --full --no-reflogs --unreachable
```

常见输出：

```text
unreachable commit a1b2c3d...
unreachable blob 123456...
```

只筛选不可达 Commit（Linux / Git Bash）：

```bash
git fsck --full --no-reflogs --unreachable 2>/dev/null \
| awk '$2 == "commit" {print $3}'
```

#### 19.4 查看不可达 Commit 的提交说明

```bash
git show -s --format="%H | %ci | %s" <commit-sha>
```

批量查看（Linux / Git Bash）：

```bash
git fsck --full --no-reflogs --unreachable 2>/dev/null \
| awk '$2 == "commit" {print $3}' \
| while read sha; do
    git show -s --format="%H | %ci | %s" "$sha"
done
```

#### 19.5 查看不可达提交的历史并恢复

```bash
git log --oneline --graph <commit-sha>

# 根据找到的 SHA 重建分支

git branch dev <commit-sha>
git switch dev
```

注意：

- FSCK 的职责是检查对象数据库和可达性，不负责直接展示完整提交说明；
- 不可达对象不一定都属于被删除的目标分支；
- 应结合提交说明、提交时间、父提交关系和代码内容确认目标；
- Git GC 可能清理长期不可达的对象。不要在恢复前主动执行会立即清理对象的操作，例如 `git gc --prune=now`；
- 误删分支后应尽早恢复，并创建新分支引用。


#### 19.6 Reflog 的适用范围与局限

- Reflog 是**本地仓库的引用移动日志**，不是远程服务器的审计日志，也不是跨设备备份；新克隆通常不会带来原仓库的 Reflog。
- `git reflog` 默认查看当前 `HEAD` 的记录；`git reflog --all` 会查看所有可用引用的 Reflog。
- Reflog 有过期策略，且对象最终可能被 GC 清理；不能承诺永久可恢复。
- Reflog 只能帮助找回已创建过的 Git 对象/引用位置，不能恢复从未 `git add` 的普通工作区文件。

找到目标 Commit 后，优先建立救援分支，而不是立即 Reset：

```bash
git branch rescue/<name> <commit-sha>
git show --stat --oneline rescue/<name>
```

### 20. Bisect：二分定位 Bug 引入提交

#### 20.1 原理

`git bisect` 通过二分法在「已知正常的旧提交」与「已知异常的新提交」之间不断取中点切换代码，快速定位首次引入 Bug 的那一次提交（例如 100 次提交只需约 7 次检查即可定位）。

#### 20.2 实战流程

假设已确认某个较早提交正常、当前版本存在 Bug。不要预设 Git 一定切换到某个固定序号，因为提交数量、合并拓扑和可跳过提交都会影响测试顺序。

```bash
# 1. 启动二分查找

git bisect start

# 2. 标记异常终点和正常起点

git bisect bad HEAD
git bisect good <known-good-commit>

# 3. Git 自动检出一个待测试提交
#    按实际测试结果标记 good 或 bad

git bisect good
# 或：git bisect bad

# 4. 重复测试，直到 Git 报告 first bad commit

# 5. 查看引入问题的提交，并回到开始 bisect 前的位置
git show <first-bad-commit>
git bisect reset
```

**处理无法测试的提交**：

```bash
# 当前提交无法构建或无法判断时，跳过该提交

git bisect skip

# 结束后查看二分过程记录

git bisect log
```

**自动化测试**：当有稳定的脚本可判断好坏时，可以运行：

```bash
git bisect start
git bisect bad HEAD
git bisect good <known-good-commit>
git bisect run ./test-bug.sh
git bisect reset
```

`git bisect run` 的脚本退出码约定：`0` 表示 good；`1` 到 `127`（除 `125` 外）表示 bad；`125` 表示当前提交无法测试、跳过。脚本应尽量可重复、无副作用，并且对“无法测试”明确返回 `125`。

---

## 第四部分：远程仓库与协作

### 21. 远程仓库基础概念

| 术语 | 含义 |
| --- | --- |
| Remote | 远程仓库的本地别名（默认克隆别名是 `origin`） |
| Remote-tracking branch | 本地记录的远程分支状态，如 `origin/main` |
| Upstream | 本地分支所跟踪的远程分支 |
| Fetch | 从远程下载对象和引用更新，不自动合并 |
| Pull | Fetch 后立即整合到当前分支 |
| Push | 将本地提交和引用推送到远程仓库 |

### 22. SSH Key 配置

1. 检查用户主目录 `~/.ssh/` 下是否已有 `id_rsa` / `id_rsa.pub` 或 `id_ed25519` / `id_ed25519.pub`；
2. 若没有，生成 SSH 密钥对：

```bash
   ssh-keygen -t ed25519 -C "you@example.com"

   # 或传统 RSA

   ssh-keygen -t rsa -b 3072 -C "you@example.com"
   
   ```

3. 将公钥（`.pub` 文件内容）添加到 GitHub / GitLab 账号的 SSH Keys 设置中；**切勿泄露或提交私钥**；
4. 测试连接：

```bash
   ssh -T git@github.com
   
   ```

   如需使用 ssh-agent 管理私钥，可执行：

   ```bash
   # 启动/连接 ssh-agent 后，将私钥加入 agent
   ssh-add ~/.ssh/id_ed25519_personal

   # 查看 agent 当前加载的公钥指纹
   ssh-add -l
   ```

5. **认证与提交署名分开验证**：`ssh -T git@github.com` 用于验证 SSH 身份认证；`git config user.name` / `user.email` 只影响 Commit 的作者/提交者元数据。若希望平台把 Commit 关联到账号，通常还需将提交邮箱添加并验证到平台账号，但这不是 SSH 登录成功的条件。

### 23. Remote：远程仓库管理

```bash

# 列出所有远程主机名

git remote

# 查看远程仓库详细地址（fetch 与 push）

git remote -v

# 查看指定远程仓库的分支与跟踪详情

git remote show origin

# 添加远程仓库

git remote add <shortname> <url>

# 修改远程仓库地址

git remote set-url origin <new-url>

# 删除远程仓库关联（不影响服务器上的仓库）

git remote remove <shortname>

# 旧写法

git remote rm <shortname>

# 重命名远程仓库别名

git remote rename <old-name> <new-name>
```

**实战案例：将 HTTPS 远程地址切换为 SSH 免密推送**：

```bash
git remote -v                                      # 查看当前远程地址

# 直接修改 origin 的 fetch/push 地址，不需要删除再重建远程名
git remote set-url origin git@github.com:user/repo.git

git remote -v                                      # 验证地址
ssh -T git@github.com                              # 单独验证 SSH 认证
```

### 24. Fetch：获取远程更新

```bash

# 取回远程主机的所有更新（不影响本地工作区和当前分支）

git fetch origin

# 显式只获取 master；目标 ref 可能由 remote.origin.fetch 映射到 origin/master，具体以配置为准

git fetch origin master

# 明确更新远程跟踪引用的写法

git fetch origin master:refs/remotes/origin/master

# 取回更新并清理本地已失效的远程跟踪分支（远程已删除的分支）

git fetch --prune origin
```

取回后在本地以 `origin/<branch>` 形式查看，可基于它新建分支或手动整合：

```bash

# 查看远程分支

git branch -r
git branch -a

# 基于远程分支创建并跟踪本地分支

git switch -c dev --track origin/dev

# 旧写法

git checkout -b dev origin/dev

# 手动合并或变基到当前分支

git merge origin/master

# 或

git rebase origin/master
```

### 25. Pull：获取并整合

`git pull` 的基本行为是：先执行 `git fetch` 获取远程对象和引用，再把选定的远程分支整合到**当前所在的本地分支**。它不是“把远程分支写入冒号右侧的本地分支”的通用复制命令；显式 refspec 的完整语义较复杂，日常使用建议先 `fetch`，再明确执行 `merge` 或 `rebase`。

```bash
# 从 origin 获取 next 分支并整合到当前分支
# 当前所在分支决定整合目标

git pull origin next

# 当前分支已配置 upstream 时

git pull

# 明确选择整合方式

git pull --ff-only       # 仅允许快进；本地与远端已分叉时会失败
git pull --no-rebase    # 使用 Merge 整合
git pull --rebase       # 使用 Rebase 重放本地未推送提交

# 获取时清理已删除的远程跟踪引用

git pull --prune
```

**建议先 fetch、后决定整合方式**：

```bash
git fetch --prune origin
git log --oneline --graph --decorate --all -20

# 在 main 上整合 origin/main

git switch main
git merge --ff-only origin/main

# 或在个人 feature 分支上重放自己的提交

git switch feature/order
git rebase origin/main
```

**pull 默认策略**：Git 版本、用户配置及仓库配置会影响分叉时的行为。可以显式指定每次 pull 的策略，或设置：

```bash
# 只允许快进（适合希望本地分叉时明确处理的团队）
git config --global pull.ff only

# 或配置 pull 默认使用 rebase / merge（二选一，按团队规范）
git config --global pull.rebase true
# git config --global pull.rebase false
```

不要同时配置相互矛盾的全局偏好；仓库级配置可以覆盖全局设置。遇到分叉提示时，先理解本地与远程提交关系，再选择 `--rebase` 或 `--no-rebase`，不要无脑重复 pull。

**手动建立追踪关系**：

```bash
git branch --set-upstream-to=origin/next master

# 首次推送时也可通过 -u 自动建立上游跟踪关系

git push -u origin master
```

### 26. Push：推送本地更新

完整格式为 `git push <远程主机名> <本地分支名>:<远程分支名>`（注意方向是「本地来源 : 远程目标」）：

```bash

# 推送本地分支到远程同名分支（远程不存在则新建）

git push origin master

# 首次推送并建立上游跟踪关系，此后可直接运行 git push

git push -u origin master

# 推送本地分支到远程不同名分支

git push origin local-branch:remote-branch

# 推送所有本地分支到远程

git push --all origin

# 推送本次推送分支可达、且远程尚无的附注标签

git push --follow-tags origin

# 推送标签（默认 git push 不会推送 tag）

git push origin <tag-name>
git push origin --tags

# 删除远程分支（等同于推送空分支到远程）

git push origin --delete <branch-name>

# 旧写法

git push origin :<branch-name>
```

#### 26.1 推送模式与强制推送

* **`push.default` 模式**：Git 2.0+ 默认为 `simple`（只推送当前分支到其跟踪的远程分支）；早期默认为 `matching`（推送所有有对应远程分支的本地分支）。可通过 `git config --global push.default simple` 修改。
* **强制推送**：普通 non-fast-forward 拒绝时，先 fetch 并检查远端提交，再决定 Merge / Rebase；不要把“先 pull”作为固定动作，因为 pull 可能引入不需要的合并。若确实需要改写自己独占的远程分支，优先考虑 `--force-with-lease`。默认形式依赖本地远程跟踪引用；若 IDE 或后台任务自动 Fetch，引用可能在你未检查时更新，从而削弱它对“是否已看过远端新提交”的保护。高风险操作可指定明确的远端期望 SHA。它仍然是强制更新，必须确认目标分支和协作约定。

```bash
# 常见形式：根据本地远程跟踪引用做租约检查
git push --force-with-lease origin <branch>

# 先查询远端当前分支 SHA，并将其记录为 <expected-remote-sha>
git ls-remote origin refs/heads/<branch>

# 更明确的形式：只有远端目标分支仍指向该 SHA 才允许更新
git push --force-with-lease=refs/heads/<branch>:<expected-remote-sha> origin HEAD:refs/heads/<branch>
```

#### 26.2 Push 的来源与目标

`git push` 的显式引用映射格式为：

```bash
git push <remote> <local-branch>:<remote-branch>
```

冒号左侧是**本地来源分支**，右侧是**远程目标分支**：

```bash

# 将本地 local-branch 推送到远程 remote-branch

git push origin local-branch:remote-branch

# 删除远程分支（使用 --delete 更直观）

git push origin --delete remote-branch
```

Pull 的 refspec 参数确实由远程来源描述，但 `git pull` 的整合目标始终是当前分支；不要把它简单理解为 `git push` 的反向 `local:remote` 映射。若要把远端 `remote-branch` 的内容整合到名为 `local-branch` 的本地分支，先明确切换目标分支，再执行 fetch 和 merge：

```bash
git fetch origin remote-branch
git switch local-branch
git merge FETCH_HEAD
```

> 实际使用中优先通过上游跟踪关系简化命令；跨分支名同步时，`fetch` + `switch` + `merge/rebase` 更易审查，也不容易误解当前整合目标。

---

## 第五部分：工程化能力与仓库治理

### 27. Git Hooks 与自动化校验

Git Hooks 是在特定 Git 动作触发时执行的脚本。默认模板通常位于 Git 目录下的 `hooks/`，但实际钩子目录可通过 `core.hooksPath` 改变；在 Worktree 场景下也不应硬编码 `.git/hooks/`。客户端钩子通常不随普通 `git clone` 自动安装，团队可借助 Husky、pre-commit 或初始化脚本管理。服务端钩子由远端仓库管理员控制，常见的有 `pre-receive`、`update`、`post-receive` 等。

| 常见钩子 | 触发时机 | 典型用途 |
| --- | --- | --- |
| `pre-commit` | 执行 `git commit` 生成提交前 | 代码格式化检查（ESLint / Prettier / Checkstyle）、单元测试、拦截敏感信息 |
| `commit-msg` | 编辑提交信息完成后 | 校验 Commit Message 是否符合 Conventional Commits 规范（如 `commitlint`） |
| `pre-push` | 执行 `git push` 推送到远程前 | 运行完整测试套件，防止破坏远程构建 |
| `pre-receive` | 服务端接收一组待更新引用前 | 在服务端统一拒绝不合规提交或检查策略 |
| `update` | 服务端更新每一个引用前 | 对单个分支/标签引用执行权限或策略检查 |
| `post-receive` | 服务端引用更新成功后 | 触发部署、通知或审计记录 |

> **团队共享配置**：前端项目常使用 **Husky + lint-staged**，Python/多语言项目常使用 **pre-commit** 框架，将钩子配置纳入仓库版本控制，并在初始化流程中安装。`--no-verify` 可以跳过部分客户端校验钩子，因此客户端钩子不能作为不可绕过的安全边界；关键规则应在 CI 或服务端钩子中再次校验。紧急情况下使用 `git commit --no-verify` 或 `git push --no-verify` 应留下原因并遵循团队审批流程。

### 28. Git Worktree：多工作树并行开发

当你正在 `feature/a` 改到一半，突然需要切到 `main` 修复线上问题或评审同事代码时，不必每次都 `git stash` + 切换分支 + 重新编译，可以直接为同一个仓库再挂载一个独立的工作目录：

```bash

# 基于 main 新建 hotfix 分支并检出到上级目录的 ../repo-hotfix 文件夹

git worktree add ../repo-hotfix -b hotfix/urgent main

# 查看当前仓库挂载的所有工作树

git worktree list

# 处理完并推送后，移除临时工作树

git worktree remove ../repo-hotfix

# 若手动删了目录，清理失效的工作树记录

git worktree prune
```

> 注意：正常情况下，同一个分支不能同时被多个 Worktree 检出；若确有特殊需求，需理解 `--detach` 或 `--force` 等选项的风险。Worktree 共享对象数据库和公共引用数据，但每个工作树有独立工作目录、Index 和 `HEAD`；因此修改某个工作树的文件或暂存区，不会直接改动另一个工作树的 Index。

### 29. 多仓库依赖、大文件与大仓库优化

#### 29.1 Submodule（子模块）

用于在一个 Git 仓库中嵌套引用另一个独立的 Git 仓库（常见于 C++/嵌入式公共库）：

```bash

# 添加子模块

git submodule add <repo-url> libs/common

# 克隆包含子模块的仓库时，一并拉取子模块代码

git clone --recurse-submodules <repo-url>

# 若普通 clone 后发现子模块目录为空，手动初始化并更新

git submodule update --init --recursive

# 按 .gitmodules / 配置中指定的远程分支获取并更新子模块工作目录
# 这会让子模块检出到新 Commit，但父仓库记录的 gitlink 不会自动替你提交

git submodule update --remote

# 检查父仓库中子模块指针变化；确认后再提交 gitlink 更新
git status
git add libs/common
git commit -m "chore: update common submodule"
```

#### 29.2 Git LFS（大文件存储）

Git 不适合直接存储视频、模型权重、安装包等大体积二进制文件。Git LFS 会将大文件替换为轻量的文本指针存入 Git 历史，实际大文件存放在专门的 LFS 服务器。仅执行 `git lfs track` 只会为后续提交设置追踪规则，不会自动把历史中已经提交的大文件迁移到 LFS；迁移已有历史需要使用 `git lfs migrate`，并按历史重写流程协调团队。迁移后还要确认 LFS 对象已经上传到远端，不能只推送改写后的 Git Commit：

```bash

# 初始化 LFS（每台机器执行一次）

git lfs install

# 追踪指定后缀的大文件（会写入 .gitattributes）

git lfs track "*.psd"
git lfs track "*.onnx"

# 查看当前 LFS 追踪规则与文件

git lfs ls-files

# 查看大文件迁移分析报告（已有普通 Git 历史文件时）
git lfs migrate info

# 将历史中指定类型的文件迁移到 LFS（会重写提交历史，需团队协调）
git lfs migrate import --include="*.psd,*.onnx" --everything

# 将所有引用可达的 LFS 对象上传到远程（先确认远程与权限）
git lfs push --all origin

# 历史已被改写，需要按团队方案同步分支和标签；这会覆盖远端引用
# git push --force --all origin
# git push --force --tags origin
```

#### 29.3 浅克隆与稀疏检出（大仓库提速）

```bash

# 浅克隆：只获取最近 1 层提交历史；默认通常只克隆远程默认分支

git clone --depth 1 <url>

# 若浅克隆时还要获取远程多个分支，可显式取消单分支限制
git clone --depth 1 --no-single-branch <url>

# 后续若需要补全完整历史

git fetch --unshallow

# 稀疏检出（Sparse Checkout）：超大 Monorepo 中只检出关心的子目录

git clone --filter=blob:none --sparse <url>
cd <repo>
git sparse-checkout set services/order-service
```

三种优化方式要区分：**浅克隆**减少提交历史深度，**部分克隆**（如 `--filter=blob:none`）按需获取对象，**稀疏检出**控制工作区展开哪些路径。部分克隆需要远端服务支持，缺失的 Blob 可能在后续访问时按需下载；稀疏检出本身不等于历史变浅。


#### 29.4 Submodule 的父仓库提交模型

父仓库并不会把子模块整个目录内容当成普通文件复制进自身历史，而是记录一个 **gitlink**，指向子模块仓库中的特定 Commit。克隆后执行 `git submodule update --init --recursive`，默认通常会让子模块检出到父仓库记录的固定 Commit，因此出现 Detached HEAD 是正常现象。

执行 `git submodule update --remote` 是主动跟随子模块配置的远程分支更新工作目录；若确认要让父仓库使用这个新 Commit，还需要在父仓库中暂存子模块路径并提交新的 gitlink。仅在子模块内部提交，不会自动改变父仓库记录的指针。

### 30. Git 仓库维护、瘦身与历史敏感信息清理

本节不仅讨论如何减小 Git 仓库体积，还讨论误提交密钥、Token、密码、证书、个人信息等敏感数据后的处理方式。

**核心原则：先控制凭证和资产风险，再决定是否重写 Git 历史，最后补齐防护机制。**

需要区分两个目标：

- **凭证止损**：吊销或轮换已经泄露的密钥、Token、密码，使旧凭证失效。这是防止凭证继续被滥用的首要动作。
- **历史清理**：从 Git 的分支、标签等引用历史中剥离敏感内容，尽可能减少后续检索和下载的暴露面。它不能收回已经被克隆、Fork、缓存或复制的数据。

> 注意：如果泄露的是可吊销、可轮换的凭证，完成轮换后，是否还需要重写历史应结合组织安全策略、数据性质和托管平台要求决定。对于无法通过轮换消除敏感性的个人信息、客户数据或知识产权，历史清理通常更有必要。不要为了“删干净”而忽略重写历史带来的协作和数据风险。

#### 30.1 仓库体积统计与常规对象维护

Git 仓库变大时，先判断空间主要来自松散对象、Pack 文件、历史中的大文件，还是 Git LFS 对象。**不要把删除工作区文件、压缩对象库和重写历史混为一谈**：它们影响的范围不同。

```bash
# 查看松散对象、Pack 文件数量和占用空间

git count-objects -vH

# 列出所有 refs 可达对象，并按未压缩对象大小从大到小查看（Linux / Git Bash）
git rev-list --objects --all \
  | git cat-file --batch-check='%(objecttype) %(objectname) %(objectsize) %(rest)' \
  | sort -k3nr \
  | head -20

# 执行常规对象整理和垃圾回收

git gc
```

说明：

- `git count-objects -vH` 可帮助判断松散对象和 Pack 文件占用；`git rev-list --objects --all` 只枚举当前 refs 可达的对象，未被引用的对象需通过 `git fsck` 另行检查。
- `git gc` 会根据仓库配置和保留策略打包对象、整理引用并清理符合条件的过期不可达对象；通常优先使用常规 `git gc`，不要把 `git gc --aggressive` 当作日常必做命令。
- 不要为了“立即变小”而随意执行 `git gc --prune=now`。在误删分支或恢复提交场景下，它可能清除本来还可以找回的不可达对象；必须先确认不再需要恢复并做好备份。
- 上述命令只处理当前本地对象库，不会自动清理远端仓库、其他克隆、Fork、CI 缓存或 Git LFS 服务器上的对象。
- 如果仓库使用 Worktree 或裸仓库，不要硬编码 `.git/objects` 路径；需要定位对象目录时使用 `git rev-parse --git-path objects`。

#### 30.2 为什么只删除当前文件不够

Git 的 Commit 指向 Tree，Tree 再引用 Blob。删除文件并提交，只会让新的 Tree 不再引用该文件；旧 Commit 仍可能引用原来的 Blob。

```bash

# 停止追踪当前文件，但保留工作区文件

git rm --cached secrets.env

# 增加忽略规则，避免文件再次进入后续提交

echo "secrets.env" >> .gitignore
git add .gitignore
git commit -m "stop tracking local secret file"

# 查看文件在历史中的提交记录

git log --all --full-history -- secrets.env
```

因此：

- `git rm`：删除工作区文件并暂存删除操作；
- `git rm --cached`：停止追踪文件，但保留工作区文件；
- `git revert`：新增一个反向提交抵消旧提交的效果；
- `git filter-repo`：重写历史，适用于需要从历史引用中剥离文件或敏感内容的场景。

前三种操作都不等于从既有历史中抹除敏感内容。尤其是 `git revert`，旧 Commit 仍然存在，敏感内容仍可能通过历史记录查看。

#### 30.3 敏感信息泄露后的紧急止损

一旦敏感信息被推送到公开仓库，或者进入不可信的远程仓库，应按“可能已经被复制”的前提处理，而不是假设删除提交后就没人看得到。

**第一优先级：吊销或轮换凭证。**

| 泄露内容 | 优先处理动作 |
| --- | --- |
| API Key / Access Token | 在签发平台立即 Revoke，重新生成并替换调用方配置 |
| 数据库账号密码 | 修改密码或禁用旧账号，检查数据库访问日志与账号权限 |
| SSH 私钥 / 部署私钥 | 从授权平台移除对应公钥或证书，生成新密钥并更新部署端 |
| 云平台密钥 | 禁用旧 Access Key，创建新密钥，检查云审计日志和权限范围 |
| Cookie / Session / Webhook Secret | 使旧会话或旧签名密钥失效，按平台机制重新签发 |
| 个人信息、客户数据或内部文件 | 按组织安全事件流程上报，评估数据影响范围和通知义务 |

建议的止损步骤：

1. **立即吊销或轮换**：不要先花时间清理 Git 历史。凭证未失效前，攻击者仍可能使用它访问系统。
2. **限制影响范围**：检查凭证权限，必要时临时禁用相关账号、服务或访问入口。
3. **审计访问记录**：检查凭证在泄露时间段之后是否出现异常调用、登录、下载或权限变更。
4. **通知相关人员**：涉及生产系统、客户数据、公司核心密钥时，按安全事件流程联系安全团队和系统负责人。
5. **避免二次泄露**：不要在 Issue、聊天、工单、截图或命令输出中再次粘贴真实密钥；记录凭证类型、所属系统和轮换状态即可。

#### 30.4 选择历史清理方式

先判断敏感内容是什么、出现在哪里、是否已经推送，以及它是否仍然可通过其他方式访问。

| 场景 | 建议处理方式 | 说明 |
| --- | --- | --- |
| 仅在工作区，尚未 add / commit | 删除文件或修改内容，检查 `git status` | 尚未进入 Git 历史 |
| 已 add，尚未 commit | `git restore --staged <file>`，再处理工作区文件 | 从暂存区撤出；还要检查工作区是否仍保留敏感内容 |
| 仅在最近一次本地提交，尚未 push | 修正文件后按需 `git commit --amend`，再检查历史 | 只适合未共享的本地提交；确认其他提交没有引用该内容 |
| 已提交或已 push 的可撤销凭证（密码、Token、API Key） | **先 Revoke / Rotate**，检查访问日志与权限；凭证失效后通常不必仅为“让历史看起来干净”而重写历史 | 是否进一步清理应结合组织政策、法规要求和剩余暴露风险判断 |
| 已提交或已 push 的不可撤销敏感信息（个人信息、客户数据、知识产权等） | 立即上报安全团队，评估使用 `git filter-repo` 并联系托管平台处理 | 需要处理所有相关 refs、克隆、Fork、PR 和缓存，不能只强推主分支 |
| 远程公开仓库、Fork 或 PR 已经可见 | 先判断信息是否可撤销；如需重写历史，协调冻结推送、清理副本并申请平台侧处理 | 强推不能收回第三方副本或所有平台缓存 |

**重要原则：**密钥、密码、Token 等可撤销凭证泄露时，首要措施是让旧凭证失效。GitHub 官方指南指出，凭证已吊销或轮换且无法再用于访问时，通常不需要仅为此重写仓库历史；历史重写更适用于无法撤销/轮换的数据，或组织政策、法规明确要求清除历史的情况。不要把 `git filter-repo` 当作每次密钥泄露后的默认第一步。

**选择工具时要区分两种情况：**

- 整个文件都不应出现在任何历史中：使用 `--path <file> --invert-paths`。
- 只是文件中的某个字符串需要替换，其他内容应保留：使用 `--replace-text`。

#### 30.5 使用 git-filter-repo 重写历史

`git filter-repo` 通常比早期的 `git filter-branch` 更适合做大范围历史重写。它不是 Git 内置命令，需单独安装。处理敏感数据时，建议使用至少支持 `--sensitive-data-removal` 的版本（当前 GitHub 指南要求 `git-filter-repo` 2.47 或更高版本）；该模式会抓取全部 refs，并记录首次变更提交、受影响的引用及可能孤立的 LFS 对象。注意：此抓取步骤可能覆盖清理副本中的本地独有引用，因此应使用全新克隆或确认没有任何未推送工作；`--no-fetch` 可避免抓取，但可能遗漏其他 refs 中的敏感内容。

历史重写会改变受影响提交及其后续提交的哈希，可能使 Commit / Tag 签名失效或被移除，也会影响依赖旧 SHA 的 PR Diff、构建和发布记录。开始前应评估这些副作用，冻结协作者推送，并确认确实有必要重写历史。参见 [git-filter-repo 官方文档](https://github.com/newren/git-filter-repo) 和 [GitHub 敏感数据清理指南](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/removing-sensitive-data-from-a-repository)。

**操作前准备：**

- 与仓库管理员确认操作范围，明确需要清理哪些分支、标签及其他引用；
- 通知协作者暂停 push，避免清理期间又产生新提交；
- 关闭或合并会受到历史重写影响的开放 Pull Request；
- 在受控位置保留备份。备份本身仍含敏感信息，必须限制访问，不能重新推送到公开仓库；
- 优先在新克隆的专用清理副本上操作，不要直接拿正在开发的工作目录做实验。

##### 方式一：从全部相关历史中删除整个文件

```bash

# 使用普通全新克隆；--sensitive-data-removal 会执行所需的 refs 获取

git clone <repository-url> repo-clean
cd repo-clean

# 从历史中删除指定文件（路径相对于仓库根目录）

git filter-repo --sensitive-data-removal --path secrets.env --invert-paths
```

如果文件曾经改过名字或移动过位置，需要把历史中出现过的路径都加入过滤条件：

```bash
git filter-repo --sensitive-data-removal \
   --path old/path/secrets.env \
   --path config/secrets.env \
   --invert-paths
```

##### 方式二：替换文件中的敏感字符串

如果只是源码或配置文件中包含某个敏感字符串，而文件其他内容需要保留，可以在仓库目录之外准备一个替换规则文件（例如 `../replacements.txt`），避免把规则文件意外提交进仓库：

```text
literal:REDACTED_OLD_SECRET==>***REMOVED***
```

上面使用的是示意占位值。实际使用时，左侧应匹配待清理的真实字符串；替换规则文件本身也包含敏感信息，应妥善保护，不要提交到仓库或公开分享。

```bash

# 在所有相关历史内容中替换匹配字符串

git filter-repo --sensitive-data-removal --replace-text ../replacements.txt
```

#### 30.6 检查清理结果

历史重写后，除检查文件路径和密钥扫描结果外，还要查看工具输出的 `First Changed Commit(s)`、`.git/filter-repo/changed-refs`，确认有哪些分支、标签或平台引用受到影响。若输出提示存在 orphaned LFS objects，还需要向 LFS 服务端管理员申请按平台流程清理这些对象。

```bash

# 查看历史中是否还存在指定文件路径

git log --all --full-history --name-status -- secrets.env

# 检查历史中是否仍存在应清理的内容时，优先使用密钥扫描器
# 不要把真实密钥直接写在命令行参数中，以免进入 Shell 历史、进程列表或审计日志

# 查看所有引用和提交图，确认重写后的历史符合预期

git log --all --oneline --decorate --graph

# 查看本次历史重写影响的引用清单（文件由 git-filter-repo 生成）

cat .git/filter-repo/changed-refs

# 对仓库执行密钥扫描，检查是否还有其他泄露内容
```

> `git filter-repo` 在执行历史重写后可能移除 `origin` 远程配置，以避免误把旧历史推回远端。推送前先执行 `git remote -v` 检查；如远程不存在，再按仓库地址重新添加。不要因为命令报错就直接使用 `--force` 绕过工具的安全检查。

```bash

# 检查远程配置

git remote -v

# 只有在 origin 已不存在时才重新添加

git remote add origin <repository-url>
```

#### 30.7 将清理后的历史同步到远程

历史重写会改变受影响提交及其后续提交的 Commit SHA。它不是普通的增量提交，而是一次需要协调的仓库历史变更。

建议执行顺序：

1. 确认清理副本中的分支、标签和其他引用均已检查；
2. 冻结其他人的推送，避免新的提交覆盖或重新引入旧历史；
3. 检查仓库分支保护规则，必要时由管理员在变更窗口临时调整；
4. 按托管平台支持的方式同步重写后的全部目标引用；
5. 重新开启保护规则，并确认远程历史已经更新。

常见推送命令：

```bash

# 强制更新所有本地分支（不是所有 Git 引用）

git push --force --all origin

# 强制更新标签

git push --force --tags origin

# 对单个分支使用更谨慎的租约检查，避免覆盖远端意外出现的新提交

git push --force-with-lease origin main

# 高风险：镜像同步全部可写引用，可能删除远端独有的引用

# 仅在确认镜像内容和托管平台流程后执行

git push --force --mirror origin
```

需要注意：

- `--force` 会覆盖远端引用，可能丢失他人的新提交；只有在冻结推送、确认目标和获得授权后才能使用。
- `--force-with-lease` 会检查远端引用是否仍处于预期状态，能降低误覆盖他人新提交的风险，但它不会自动清理所有分支、标签、Pull Request 引用或平台缓存；它仍属于强制更新机制。
- `--all` 更新的是本地分支，不代表覆盖所有远程引用；`--tags` 处理标签。`--mirror` 会镜像 `refs/` 下的全部引用，可能强制更新远端引用，也可能删除本地不存在的远端引用；它比 `--all` / `--tags` 影响范围大得多，只能在专用镜像副本、冻结推送、核对引用清单和平台限制后使用。
- 不同托管平台可能有只读引用、Pull Request 内部引用和分支保护限制，不能将普通分支推送成功等同于平台上的所有副本都已清理。

**重要：不要在不清楚远端变化的情况下盲目执行 `git push --force`。** 历史清理需要的是受控覆盖，而不是无条件覆盖。

#### 30.8 协作者、Reflog、GC 与远端残留

##### 协作者如何处理旧克隆

协作者本地如果仍保留旧历史，普通 `git pull` 后再 `git push` 可能把含敏感内容的旧提交重新带回远程仓库。

最稳妥的方式通常是：

```bash

# 将旧目录备份到安全位置后，重新克隆清理后的仓库

git clone <repository-url> <new-directory>
```

如果旧工作目录中存在尚未推送的有效工作，应先以安全方式保存补丁或提交，并在新历史上重新应用；不要把旧分支直接 Merge 回清理后的分支。确需保留旧分支上的工作时，应确认待迁移提交本身不含敏感内容，再以 Cherry-pick 等方式迁移。

##### Reflog 与本地垃圾回收

历史重写后，本地 Reflog、备份引用或不可达对象可能仍保留旧内容。确认清理结果并完成必要备份后，可以在专用清理副本中处理：

```bash

# 过期所有 Reflog 记录

git reflog expire --expire=now --all

# 清理不可达对象并执行垃圾回收

git gc --prune=now
```

说明：

- 这两条命令只处理当前本地仓库，不能清理其他开发者的克隆、Fork、CI 缓存或远程托管平台缓存；
- `--prune=now` 会立即清理符合条件的不可达对象，具有不可逆风险。应先确认不再需要从 Reflog 或不可达对象恢复历史，并保留受控备份；
- 不要为了清理远端缓存而误以为本地 `git gc` 能操作服务器对象库。

##### 远端缓存、Fork 与 Pull Request

强推更新远端分支之后，敏感内容仍可能存在于：

- 其他人的本地克隆和备份；
- 第三方 Fork；
- 托管平台根据旧 Commit SHA 提供的缓存页面；
- Pull Request / Merge Request 的 Diff 或内部引用；
- CI/CD 日志、构建产物、制品库、发布包和其他外部备份。

对于托管平台无法通过普通 Git 推送清除的缓存或内部引用，应联系平台支持团队，按照平台的敏感数据清理流程处理。平台是否能清理、清理范围及所需证据，以对应平台政策为准。

#### 30.9 事后加固：防止再次泄露

清理完成不代表事件闭环。应同时改进配置管理、提交前检查、服务端拦截和审计机制。

##### 1. 配置文件与密钥管理

- 将本地配置、私钥、Token、证书、环境变量文件等加入 `.gitignore`；
- 仓库只提交不含真实凭证的模板文件，例如 `application-example.yml`、`.env.example`；
- 运行时通过环境变量或专用 Secret Manager 注入密钥，不要把生产密钥硬编码到源码；
- 已经被 Git 追踪的文件，即使后来加入 `.gitignore` 也不会自动停止追踪，需要先处理索引。

示例：

```gitignore

# 本地环境配置

.env
.env.*
!.env.example

# 私钥与证书

*.pem
*.key
*.p12
*.pfx

# 本地敏感配置

application-local.yml
application-prod.yml
secrets.env
```

> `.gitignore` 是防误提交规则，不是安全边界。规则写错、使用 `git add -f` 强制添加文件或文件已经被追踪时，仍可能造成泄露；真实凭证应存放在 Secret Manager / 环境变量中，并由扫描和权限控制兜底。

##### 2. 本地提交前拦截

可在 `pre-commit` 或 `pre-push` 阶段接入密钥扫描，例如 Gitleaks、TruffleHog 或同类工具。钩子应纳入团队安装和维护流程，避免只在某一位开发者电脑上生效。

##### 3. CI/CD 与远端仓库防护

- 在 CI 流水线增加敏感信息扫描，对提交、分支和发布产物执行检查；
- 代码托管平台支持时，启用 Secret Scanning 和 Push Protection；
- 对关键分支限制强制推送，并通过审批控制例外操作；
- 定期审计密钥权限、有效期、访问日志和密钥轮换情况。

##### 4. 形成安全闭环

| 阶段 | 检查内容 | 结果 |
| --- | --- | --- |
| 事前预防 | `.gitignore`、配置模板、Secret Manager、提交前扫描 | 降低敏感信息进入仓库的概率 |
| 提交阶段 | `pre-commit`、`pre-push`、暂存区 Diff 审查 | 尽早拦截误提交 |
| 服务端阶段 | Secret Scanning、Push Protection、CI 扫描 | 阻止问题进入共享仓库或发布链路 |
| 事后响应 | 凭证轮换、历史清理、审计日志、协作者同步 | 控制影响并清除可处理的残留 |
| 持续改进 | 复盘根因、更新规则、权限最小化、定期演练 | 防止同类事件再次发生 |

#### 30.10 面试题：敏感信息已经 Push 到公开仓库，如何处理？

这道题考察的不仅是 Git 历史清理操作，更重要的是**安全止损意识、协作风险控制和工程规范闭环**。

##### 面试回答框架

按照以下顺序回答：

**第一步：紧急止损，凭证作废优先。**

立即到对应平台 Revoke 或 Rotate 已泄露的 API Key、Token、数据库密码、私钥等。原因是公开仓库可能已经被爬虫、扫描器或其他用户复制；删除 Git 历史不能让旧凭证自动失效。对于生产凭证，还要检查访问日志、权限和潜在异常操作，并按规范上报。

**第二步：评估并清理历史。**

先区分敏感信息是整个文件还是某个字符串：整个文件可使用 `git filter-repo --path <file> --invert-paths`；文件中只有部分字符串需要替换时，可使用 `git filter-repo --replace-text <replacements-file>`。**只有在评估后确定需要重写历史时**，才继续检查所有相关历史和引用，并按照托管平台要求强制更新远程分支、标签等目标引用。对于已吊销/轮换、无法继续使用的普通凭证，通常先完成止损和审计，不要仅因凭证曾进入历史就机械地重写整个仓库；但如果泄露内容不可撤销，或组织政策、法规要求从历史中清除，则应按完整历史清理流程处理。

强推前要冻结其他人的推送、协调分支保护和开放 PR，并提醒协作者重新克隆或按方案清理旧副本。否则旧克隆可能重新把敏感历史推回仓库。

**第三步：防护与复盘。**

补齐 `.gitignore` 和脱敏配置模板，将真实凭证迁移到环境变量或 Secret Manager；在 `pre-commit`、CI/CD 和代码托管平台中接入密钥扫描与 Push Protection；检查访问日志、Fork、缓存、CI 产物等残留，并复盘泄露原因。

##### 26 秒浓缩版口播

> 如果发生这种情况，我会按“先止损、再清史、后防漏”三步处理。
>
> 第一，立即吊销或轮换泄露的密钥和 Token，默认公开仓库中的信息已经被复制，先让旧凭证失效；同时检查访问日志和潜在影响。
>
> 第二，评估是否需要重写历史。若需要，就用 `git filter-repo` 从所有相关历史中删除文件或替换敏感字符串，检查清理结果后，在受控窗口强制更新远端引用，并通知协作者清理旧克隆，防止污染历史重新进入仓库。
>
> 第三，做工程防护闭环：补充 `.gitignore` 和脱敏配置模板，把凭证放到 Secret Manager，在提交前、CI/CD 和远端推送环节加入密钥扫描，必要时联系安全团队和托管平台处理缓存、Fork 等残留。

##### 面试官常见追问

**追问 1：为什么不能只用 `git revert`？**

`git revert` 生成一个新的反向提交，抵消某次提交对当前文件状态的影响，但旧 Commit 仍保留在历史中。敏感内容仍可能通过旧 Commit 查看，所以它适合撤销已共享的普通错误提交，不适合单独处理敏感信息泄露。

**追问 2：`git filter-repo` 和 `git filter-branch` 有什么区别？**

`git filter-branch` 是早期历史重写工具，执行较慢、使用复杂，也容易因备份引用和残留对象导致清理不彻底。`git filter-repo` 是更现代、通常更高效的历史重写工具，支持按路径、内容等条件过滤。无论使用哪种工具，都必须检查所有相关引用和副本，不能只看最新分支。

**追问 3：为什么清理完历史还要通知所有协作者？**

协作者的旧克隆仍保存原 Commit 和 Blob。如果直接在旧克隆上 Pull、Merge 或 Push，可能重新引入旧历史。最稳妥的方案通常是重新克隆；需要保留的未推送工作，应在确认不含敏感信息后迁移到新历史。

**追问 4：`git push --force` 和 `git push --force-with-lease` 有什么区别？**

`--force` 无条件覆盖目标远程引用，可能覆盖别人刚推送的提交；`--force-with-lease` 会检查远端引用是否仍符合本地预期，降低覆盖他人新提交的风险。但它不能替代操作窗口、团队协调和完整引用范围检查。

**追问 5：执行 `git gc --prune=now` 就能保证彻底删除吗？**

不能。它只处理当前本地仓库的不可达对象，不能清理其他克隆、Fork、远程缓存、Pull Request、CI 日志和制品。远端残留需要通过托管平台对应的清理流程处理。

**追问 6：删完历史之后就 100% 安全了吗？**

不能保证。第三方可能已经克隆、Fork、截图或缓存数据。对于密码、Token 和密钥，轮换或吊销才是让旧凭证失效的核心手段；历史清理只是降低后续暴露面。对于不可轮换的敏感数据，还需要评估平台缓存、Fork 和其他副本。

**追问 7：`.gitignore` 已经添加了密钥文件，为什么还是被提交了？**

`.gitignore` 主要影响尚未被 Git 追踪的文件。文件一旦已经被追踪，新增忽略规则不会自动取消追踪；需要检查索引，必要时执行 `git rm --cached <file>`，并确认文件内容不会继续通过其他路径进入提交。

#### 30.11 相关官方文档

- [GitHub Docs：Removing sensitive data from a repository](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/removing-sensitive-data-from-a-repository)
- [git-filter-repo 官方项目与文档](https://github.com/newren/git-filter-repo)
- [Git 官方文档：git-revert](https://git-scm.com/docs/git-revert)
- [Git 官方文档：git-push](https://git-scm.com/docs/git-push)

---

## 第六部分：常用开发工作流

### 31. 日常开发：修改、提交、推送

```bash
git status                    # 1. 查看当前状态
git diff                      # 2. 检查工作区代码差异
git add <file>                # 3. 暂存准备提交的修改（或 git add .）
git diff --cached             # 4. 提交前复核暂存区差异
git commit -m "feat: add xxx" # 5. 创建提交
git push                      # 6. 推送到远程
```

### 32. 从远程仓库开始协作

```bash
git clone <url> && cd <project>       # 1. 克隆仓库
git branch -a && git remote -v        # 2. 查看分支与远程配置
git fetch origin                      # 3. 同步远程最新引用
git switch -c feature/login           # 4. 创建功能分支
git add . && git commit -m "feat:..." # 5. 开发并提交
git push -u origin feature/login      # 6. 首次推送并绑定上游分支
```

### 33. 功能分支管理策略与团队协作

实际团队开发常见的分支管理策略：

* `master` / `main`：通常是仓库的主要集成分支；在 Git Flow 中常作为稳定发布分支，在 GitHub Flow / Trunk-Based 等模型中也可能持续接收经过评审和 CI 验证的小批量变更。是否允许直接提交、是否仅接受 PR / MR，应由团队保护规则决定；
* `dev`：在 Git Flow 等分支模型中常作为日常集成分支，团队成员各自在自己的分支开发后合并到 `dev`，版本稳定后再合并到 `main` 发布；并非所有团队都需要单独的 `dev` 分支；
* `feature/*`：新功能分支；
* `bugfix/*` / `hotfix/*`：普通 Bug 修复与紧急线上修复分支。

```bash

# 从 dev 创建功能分支

git switch dev && git pull
git switch -c feature/order

# 开发完成后切回 dev 合并（推荐 --no-ff 保留合并历史节点）

git switch dev && git pull
git merge --no-ff feature/order
git push

# 删除已合并的本地功能分支

git branch -d feature/order
```

#### 33.1 团队分支工作流拓扑图

```mermaid
gitGraph
    commit id: "v1.0.0" tag: "v1.0.0"
    branch dev
    checkout dev
    commit id: "dev-init"
    branch feature/order
    checkout feature/order
    commit id: "feat: order-1"
    commit id: "feat: order-2"
    checkout dev
    merge feature/order id: "merge-order"
    checkout main
    branch hotfix/login
    checkout hotfix/login
    commit id: "fix: login"
    checkout main
    merge hotfix/login id: "v1.0.1" tag: "v1.0.1"
    checkout dev
    merge hotfix/login id: "sync-hotfix"
```

#### 33.2 主流团队协作模型对比

| 协作模型 | 分支结构 | 适用场景 | 优缺点 |
| --- | --- | --- | --- |
| **Git Flow** | 常见为 `main` + `develop`（或 `dev`）+ `feature/*` + `release/*` + `hotfix/*` | 有明确版本号和发布周期、需维护多版本的产品 | 流程严谨；分支较多、集成与合并成本更高 |
| **GitHub Flow** | `main` + 短期功能/修复分支（通过 PR 合并并按策略发布） | 持续交付的 Web 服务、SaaS 应用 | 简单高效、强依赖自动化测试与 Code Review |
| **Trunk-Based（主干开发）** | 所有人高频向 `main` 提交小改动（配合特性开关 Feature Flag） | 敏捷迭代、CI/CD 高度成熟的团队 | 几乎无长周期合并冲突；对测试覆盖率要求极高 |

#### 33.3 Fork + Upstream 开源协作工作流

向没有直接写权限的开源仓库（`upstream`）贡献代码的标准流程：

```bash

# 1. 在平台 Fork 后，克隆自己名下的仓库

git clone git@github.com:your-name/project.git
cd project

# 2. 添加上游原始仓库为 upstream

git remote add upstream https://github.com/original-org/project.git

# 3. 同步上游最新主干，并基于它创建功能分支

git fetch upstream
git switch -c fix/typo upstream/main

# 4. 提交并推送到自己的远程 origin，随后在网页端发起 Pull Request (PR)

git commit -m "docs: fix typo"
git push -u origin fix/typo
```

### 34. 临时切换任务：Stash 工作现场

```bash
git stash push -m "wip: order page"  # 保存未完成工作
git switch hotfix/login              # 切去修复紧急 Bug

# ... 修复并提交 ...

git switch feature/order             # 切回原分支
git stash pop                        # 恢复现场并清理记录
```

### 35. Bug 修复与多分支同步（Cherry-pick）

当某个紧急 Bug 在 `main`（或 `master`）上修复后，需要将该修复同步到 `dev` 分支，但又不想把 `main` 的其他变更一起合并过来：

```bash
git log main --oneline -5      # 找到修复 Bug 的提交哈希
git switch dev                 # 切换到 dev
git cherry-pick <fix-sha>      # 仅把该修复提交复制到 dev
```

### 36. 同步远程更新（可控方式）

```bash
git fetch origin                                 # 先只拉取不合并
git log --oneline --graph --decorate --all -20   # 观察分叉情况
git merge origin/main                            # 方式 A：合并远程更新

# 或

git rebase origin/main                           # 方式 B：将本地未推送提交变基到远程之上
git push
```

### 37. 撤销与恢复场景速查

| 场景 | 推荐命令 | 说明 |
| --- | --- | --- |
| 工作区文件改乱，未暂存 | `git restore <file>` / `git checkout -- <file>` | 恢复为暂存区或上次提交版本（不可逆） |
| 已暂存，但还没提交 | `git restore --staged <file>` / `git reset HEAD <file>` | 取消暂存，保留工作区修改 |
| 停止追踪已提交的文件并忽略 | `git rm --cached <file>` + 写入 `.gitignore` | 保留本地文件，不再受版本控制 |
| 最近提交说明写错或漏加文件 | `git commit --amend` | 用新提交替换最近一次提交 |
| 本地提交未推送，撤回但保留已暂存修改 | `git reset --soft HEAD~1` | 修改保留在暂存区 |
| 本地提交未推送，撤回并取消暂存 | `git reset HEAD~1` | 默认 `--mixed`，修改保留在工作区 |
| 本地提交和工作区修改全部丢弃 | `git reset --hard HEAD~1` | 危险操作，丢失未提交修改 |
| 已推送的提交需要撤销 | `git revert <commit>` | 创建反向提交，不改写历史 |
| 提交放错了分支（尚未推送） | `git branch <new>` ➜ `git reset --hard <old-good>` ➜ `git switch <new>` | 把错误提交转移到新分支保留 |
| 误删本地分支 | `git reflog --all` ➜ `git branch <name> <sha>` | 找回删除前最后的提交 |
| Reflog 找不到被删提交 | `git fsck --full --no-reflogs --unreachable` | 扫描尚未被 GC 的不可达提交 |
| 不知哪个提交引入 Bug | `git bisect start <bad> <good>` | 二分查找定位问题提交 |

### 38. 发布版本工作流

发布前先明确发布策略：有的团队直接从受保护的 `main` 发布，有的团队会使用 `release/*` 分支；`dev` 分支是否存在取决于 Git Flow 等团队模型，并非 Git 强制要求。

```bash
# 1. 确认仓库、分支、工作区和待发布提交

git status
git branch --show-current
git log --oneline --decorate -10

# 2. 获取远端状态并确认本地提交关系
git fetch --prune origin
git log --oneline --graph --decorate --all -20

# 3. 通过团队规定的 PR/MR 和 CI 检查后，创建发布标签
git tag -a v1.0.0 -m "Release v1.0.0" <release-commit>

# 4. 推送团队批准的发布分支及标签
git push origin main
git push origin v1.0.0
```

发布标签应指向**实际经过测试和发布的 Commit**；如发现标签指错，不要静默移动已被外部系统使用的标签，应按版本管理规范发布新标签或协调更正。

> 交互式可视化练习推荐：[Learn Git Branching](https://learngitbranching.js.org/)，可在网页中直观练习 `merge`、`rebase`、`cherry-pick`、`reset`、`revert`、`HEAD^`/`HEAD~` 与交互式 `rebase -i`。

---

## 第七部分：命令速查与风险控制

### 39. 高频命令总表

| 分类 | 命令 | 用途 |
| --- | --- | --- |
| 仓库 | `git init` | 初始化仓库 |
| 仓库 | `git clone` | 克隆远程仓库 |
| 配置 | `git config` | 配置用户信息、代理、换行符、别名等 |
| 状态 | `git status` | 查看工作区和暂存区状态 |
| 差异 | `git diff` | 查看各区域或提交之间的文件差异 |
| 暂存 | `git add` | 将修改添加到暂存区 |
| 提交 | `git commit` | 将暂存区快照创建为提交 |
| 历史 | `git log` | 查看提交历史 |
| 历史 | `git show` | 查看提交、标签或对象详情 |
| 文件 | `git rm` | 删除文件并暂存删除操作（`--cached` 仅取消追踪） |
| 文件 | `git mv` | 移动或重命名文件 |
| 分支 | `git branch` | 查看、创建、重命名、删除和移动分支 |
| 分支 | `git switch` | 切换或创建分支 |
| 分支 | `git checkout` | 旧式多用途检出命令（切分支/检出提交/恢复文件） |
| 文件恢复 | `git restore` | 恢复工作区或取消暂存（新版推荐） |
| 合并 | `git merge` | 合并分支 |
| 变基 | `git rebase` | 将提交重放到新基底之上 |
| 挑选 | `git cherry-pick` | 复制指定提交的变更到当前分支 |
| 撤销 | `git reset` | 移动分支指针并按模式重置暂存区/工作区 |
| 撤销 | `git revert` | 创建反向提交以抵消历史提交 |
| 暂存现场 | `git stash` | 临时保存和恢复未完成的工作现场 |
| 标签 | `git tag` | 管理版本标签 |
| 远程 | `git remote` | 管理远程仓库别名与地址 |
| 远程 | `git fetch` | 获取远程更新（不合并） |
| 远程 | `git pull` | 获取并整合远程更新 |
| 远程 | `git push` | 推送本地分支和标签到远程 |
| 恢复 | `git reflog` | 查看引用移动历史 |
| 恢复 | `git fsck` | 检查对象数据库并查找不可达对象 |
| 排错 | `git bisect` | 二分定位引入 Bug 的提交 |
| 排错 | `git blame` | 查看文件每一行的最后修改者与提交 |
| 搜索 | `git grep` | 在受 Git 管理的文件中搜索文本 |
| 打包 | `git archive` | 导出可供发布的源码压缩包 |

### 40. 其他实用命令补充

#### 40.1 `git grep`：搜索代码

```bash

# 在工作区受 Git 追踪的文件中搜索匹配行

git grep "keyword"

# 在指定历史提交中搜索

git grep "keyword" <commit>
```

#### 40.2 `git archive`：导出发布归档

```bash

# 将当前 HEAD 导出为 zip 压缩包（不包含 .git 目录）

git archive --format=zip --output=project.zip HEAD
```

`git archive` 导出指定 Tree/Commit 的文件快照，不包含 `.git` 元数据；子模块目录通常只保留 gitlink 对应的占位条目，不会自动递归打包子模块仓库内容。可以在 `.gitattributes` 中使用 `export-ignore` 排除文件，或用 `export-subst` 在导出时替换部分占位信息。

#### 40.3 `git whatchanged`：旧式文件变更历史查看

```bash
git whatchanged <file>
```

该命令可查看指定文件相关的提交变更，属于较早期的历史查看方式。日常更推荐使用：

```bash
git log --follow -- <file>
```

`--follow` 能在单个文件路径上尽可能跟踪重命名前后的历史。

### 41. 高频概念对比

| 概念对照 | 核心区别 |
| --- | --- |
| 工作区 vs 暂存区 | 工作区是磁盘实际文件；暂存区是下一次提交的候选快照 |
| 暂存区 vs 本地仓库 | `add` 更新暂存区；`commit` 将暂存区内容永久写入提交历史 |
| 本地分支 vs 远程跟踪分支 | 本地分支用于本地开发；远程跟踪分支（如 `origin/main`）只记录最近 fetch 到的远程状态 |
| Fetch vs Pull | Fetch 只下载不合并；Pull 相当于 Fetch + Merge（或 Rebase） |
| Merge vs Rebase | Merge 保留完整分叉与合并节点；Rebase 重放提交形成线性历史并改写哈希 |
| Merge vs Cherry-pick | Merge 整合整个分支历史；Cherry-pick 只挑选部分指定提交 |
| Reset vs Revert | Reset 移动当前分支指针（改写本地历史）；Revert 新增反向提交（适合共享历史） |
| Apply vs Pop | Apply 恢复 stash 并保留记录；Pop 恢复成功后删除该 stash 记录 |
| Lightweight Tag vs Annotated Tag | 轻量标签仅是引用；附注标签是独立对象，带创建者、时间与说明 |
| `HEAD^` vs `HEAD~` | `^n` 选择第 n 个父提交（控制 merge 方向）；`~n` 沿第一父链回退 n 代 |
| `git rm` vs `git rm --cached` | 前者删除工作区文件并暂存删除；后者只从索引移除追踪、保留本地文件 |

### 42. 高风险操作提醒

#### 42.1 可能丢失未提交修改的命令

执行前务必先确认 `git status`：

```bash
git reset --hard
git restore .
git checkout -- .
git clean -fd
# -x 还会删除被忽略文件，风险更高；先预览
git clean -ndx
# 确认后才执行（会删除未跟踪和被忽略文件）
# git clean -fdx
git stash clear
```

#### 42.2 可能改写共享历史的命令

```bash
git commit --amend
git rebase
git reset
git push --force
```

对已经推送并被团队成员拉取的提交做历史改写，会导致他人拉取或推送冲突；公共分支应优先使用 `git revert`。

#### 42.3 删除分支与提交对象

```bash
git branch -d <branch>
git branch -D <branch>
```

两者都只是删除分支引用：

- `-d`：要求分支已合并，避免误删尚未合并的提交；
- `-D`：强制删除引用，不检查是否已合并。

删除分支引用不意味着 Commit 对象立即消失。误删后优先通过 `git reflog --all` 查找；必要时使用 `git fsck` 搜索不可达对象。找到目标提交后，应尽快创建新的分支引用，避免对象后续被垃圾回收清理。

本部分按“现象 → 判断 → 处理 → 注意事项”组织。遇到问题时，先执行 `git status`、`git branch -avv` 和 `git log --oneline --graph --decorate --all -n 20`，确认当前分支、工作区状态和提交关系，再执行会改变历史或删除文件的命令。

---

## 第八部分：常见问题与故障排查

### 43. 先做故障诊断：确认当前 Git 状态

```bash

# 当前分支、暂存区、工作区和未跟踪文件

git status

# 当前分支名称；Detached HEAD 时输出空行

git branch --show-current

# Detached HEAD 下可用下面命令确认当前提交

git rev-parse --short HEAD

# 本地分支、远程跟踪分支及上游关系

git branch -avv

# 查看提交图

git log --oneline --graph --decorate --all -n 30

# 查看远程地址和远程名称

git remote -v

# 查看当前 HEAD 指向

git rev-parse --short HEAD
```

排查原则：

1. 先确认修改是否还在工作区、暂存区或某个提交中；
2. 再确认当前是否处于普通分支、游离态、Merge/Rebase/Cherry-pick 等操作中；
3. 能通过新增提交修复的，优先不要改写已共享历史；
4. 执行 `reset --hard`、`clean`、强制推送等高风险操作前，先备份或创建救援分支。

### 44. 游离态（Detached HEAD）相关问题

#### 44.1 切换到历史提交后，提示 HEAD detached

**原因：** 检出了 Commit、Tag 或远程跟踪分支对应的提交，而不是本地分支。

```bash
git status
git switch --detach <commit>
```

如果只是查看历史代码，无需处理，直接查看即可。需要继续开发时：

```bash
git switch -c feature/from-old-commit
```

#### 44.2 游离态下提交后切换分支，提交看不到了

**原因：** 游离态提交没有自动推进某个分支引用。切走后，普通分支日志中自然看不到它。

**处理：**

```bash

# 找到刚才游离态下的提交

git reflog

# 根据 SHA 创建分支，固定住提交

git branch rescue-detached <commit-sha>
git switch rescue-detached
```

若 Reflog 无法找到，再参考第 19 章使用 `git fsck --full --no-reflogs --unreachable` 搜索不可达提交。

### 45. 工作区与暂存区问题

#### 45.1 修改了文件，但 git status 没有显示

按顺序排查：

```bash

# 文件是否被忽略

git check-ignore -v <file>

# 文件是否已被 Git 跟踪

git ls-files --error-unmatch <file>

# 查看仓库状态

git status --short
```

常见原因：

- 文件匹配 `.gitignore` 规则；
- 文件位于仓库目录之外；
- 文件内容实际上没有变化；
- 文件已被其他规则排除，或被设置为 `assume-unchanged` / `skip-worktree`。

`assume-unchanged` 是性能提示，告诉 Git 暂时少检查指定文件；`skip-worktree` 是 Index 标记，常用于稀疏检出等场景。二者都不是忽略规则，也不应用来长期隐藏本地配置差异。可检查并按需取消：

```bash
# 查看 Index 标记（输出前缀会体现相关状态）
git ls-files -v <file>

# 取消 assume-unchanged 标记
git update-index --no-assume-unchanged <file>

# 取消 skip-worktree 标记（稀疏检出仓库应谨慎操作）
git update-index --no-skip-worktree <file>
```

如果文件被忽略但确实需要强制加入：

```bash
git add -f <file>
```

如果文件已被跟踪，后来新增 `.gitignore` 规则，忽略规则不会自动取消跟踪，需要先从索引移除：

```bash
git rm --cached <file>
git commit -m "stop tracking generated file"
```

#### 45.2 git add 之后，发现暂存了不该提交的文件

```bash

# 取消某个文件的暂存，保留工作区修改

git restore --staged <file>

# 取消全部暂存，保留工作区修改

git restore --staged .
```

旧写法：`git reset HEAD <file>`。取消暂存不会删除文件内容。

#### 45.3 只想提交一个文件中的部分修改

```bash
git add -p <file>
```

按交互提示选择要暂存的代码块。之后检查：

```bash
git diff --cached
git diff
```

前者查看已暂存内容，后者查看尚未暂存的内容。必要时可以使用 `s` 拆分代码块、`e` 手动编辑补丁。

#### 45.4 想撤销工作区修改，但保留已经暂存的内容

```bash

# 撤销指定文件未暂存的修改

git restore <file>

# 撤销所有未暂存修改（危险，先检查）

git restore .
```

`git restore <file>` 默认用暂存区内容覆盖工作区文件。如果文件尚未暂存，通常相当于恢复到最近一次提交的版本；如果文件已经暂存，则恢复到暂存区版本。

#### 45.5 删除文件后，如何恢复

如果删除尚未提交：

```bash

# 文件已跟踪，且删除尚未暂存

git restore <file>

# 删除已经暂存

git restore --staged <file>
git restore <file>
```

如果删除已经提交，从某个提交恢复文件：

```bash
git restore --source=<commit> --worktree -- <file>
```

恢复后按需 `git add` 和 `git commit`。若文件是从未跟踪且从未提交的文件，Git 通常没有其内容可供恢复。

### 46. 提交与分支操作问题

#### 46.1 提交到了错误的分支

先确认错误提交是否已经 Push、是否还有后续提交，以及是否存在未提交修改。未共享的本地提交通常可以通过“先固定提交 → 在正确分支 Cherry-pick → 验证后再清理原分支”的方式处理；已进入公共分支的提交不要擅自 Reset 或强推，通常优先协调后使用 `git revert`。

完整操作步骤和边界条件见 **第 52.1 节**。执行 `reset --hard` 前必须确认目标提交、工作区状态和是否需要保留其他修改。

#### 46.2 分支切换失败，提示本地修改会被覆盖

**原因：** 当前工作区的修改与目标分支对应文件存在冲突，Git 为避免覆盖修改而拒绝切换。

处理方式按需求选择：

```bash

# 方案一：先提交当前工作

git add .
git commit -m "save current work"

# 方案二：临时保存现场

git stash push -u -m "before switching branch"
git switch <target-branch>

# 之后恢复现场

git stash pop
```

若确认修改不需要，才使用 `git restore` 丢弃对应文件的修改。`-u` 会把未跟踪文件也放入 stash；被忽略的文件默认仍不包含在内。

#### 46.3 删除分支时提示尚未合并

```bash

# 查看分支是否已合并到当前分支

git branch --merged

# 查看某分支相对当前分支独有的提交

git log --oneline <current>..<branch>
```

确认不再需要后才强制删除：

```bash
git branch -D <branch>
```

如果误删，优先通过 `git reflog --all` 找到该分支最后的提交，再执行 `git branch <branch> <commit-sha>` 恢复引用。

#### 46.4 分支名称大小写修改后，Windows/macOS 上未正确识别

大小写不敏感文件系统可能无法可靠识别仅大小写不同的重命名。可通过临时名称完成两步重命名：

```bash
git mv Readme.md temp-name.md
git mv temp-name.md README.md
git status
```

分支重命名可显式指定旧名和新名：

```bash
git branch -m old-name temp-name
git branch -m temp-name new-name
```

#### 46.5 Git 提示 `index.lock` 已存在

Git 使用锁文件保护索引写入。如果 IDE、终端或 Git 进程异常退出，可能遗留 `index.lock`，导致后续操作提示另一个 Git 进程正在运行。

```bash

# 查看锁文件实际路径（兼容普通仓库和 worktree）

git rev-parse --git-path index.lock
```

先确认没有 Git 命令或 IDE 后台任务仍在运行；确认无进程占用后，才删除上述路径对应的锁文件。不要在 Git 仍写入索引时删除锁文件。

### 47. Merge、Rebase 与 Cherry-pick 冲突

#### 47.1 合并冲突后，不知道 Git 处于什么状态

```bash
git status
```

状态信息会提示当前处于 Merge、Rebase 或 Cherry-pick，以及哪些文件尚未解决。不要在不清楚操作状态时连续执行多个整合命令。

Merge 冲突的一般流程：

```bash

# 查看冲突文件

git status

# 编辑文件，删除冲突标记并整理最终内容

git add <resolved-file>

# 完成合并

git merge --continue
```

如果要放弃本次合并：

```bash
git merge --abort
```

#### 47.2 Rebase 冲突后，误以为应该执行 git commit

Rebase 过程中通常不需要自行创建普通提交。解决当前冲突并暂存后：

```bash
git add <resolved-file>
git rebase --continue
```

其他常用选择：

```bash

# 跳过当前正在重放的提交（确认该提交变更确实不需要）

git rebase --skip

# 放弃整个变基，回到变基前状态

git rebase --abort
```

#### 47.3 Cherry-pick 冲突后如何处理

```bash

# 解决冲突并暂存

git add <resolved-file>

# 继续挑选

git cherry-pick --continue

# 放弃本次挑选

git cherry-pick --abort
```

#### 47.4 不知道当前整合操作是否还在进行

查看 `git status`。常见状态目录包括 `.git/MERGE_HEAD`、`.git/rebase-merge`、`.git/rebase-apply`、`.git/CHERRY_PICK_HEAD`，但通常应优先使用 `git status` 判断，不建议手动删除这些状态文件来“解除冲突”。

#### 47.5 合并时报错 `refusing to merge unrelated histories`

**原因：** 两个仓库各自独立初始化，提交历史没有共同祖先。例如本地先执行了 `git init` 并提交，随后又关联了一个已经存在提交历史的远程仓库。

先确认两边历史确实应该合并：

```bash
git log --oneline --graph --decorate --all
```

确定需要合并后，才显式允许无共同祖先的历史合并：

```bash
git fetch origin
git merge origin/main --allow-unrelated-histories
```

之后按普通 Merge 冲突流程解决并完成提交。不要把该参数作为常规合并选项，它可能把两个本不相关的项目历史合在一起。

#### 47.6 长期分支反复遇到相同冲突：启用 rerere

`rerere`（Reuse Recorded Resolution）可以记录本地曾经解决过的冲突，并在相似冲突再次出现时尝试复用解决结果：

```bash
git config --global rerere.enabled true
```

它适合长期功能分支反复同步主干的场景，但自动复用的结果仍需人工检查，不应未经验证直接提交。

### 48. 远程仓库与推送问题

#### 48.1 Push 被拒绝：non-fast-forward

**原因：** 远程分支已有本地没有的提交，直接推送会覆盖远程历史，因此 Git 拒绝。

推荐处理：

```bash
git fetch origin
git log --oneline --graph --decorate --all -n 30

# 选择合并方式之一

git pull --rebase

# 或者：git pull --no-rebase

# 解决冲突并完成整合后再推送

git push
```

不要一看到拒绝就使用 `git push --force`。如果确实需要改写自己独占的远程分支历史，优先使用 `--force-with-lease`，并先确认远程新提交不会被覆盖。

#### 48.2 提示没有 upstream / 当前分支没有跟踪信息

首次推送时建立上游关系：

```bash
git push -u origin <branch>
```

之后通常可直接使用 `git pull` 和 `git push`。查看跟踪关系：

```bash
git branch -vv
```

#### 48.3 本地看不到远程新分支

远程分支不会在所有场景下自动刷新。先获取远程引用：

```bash
git fetch origin
git branch -r
```

基于远程跟踪分支创建本地分支：

```bash
git switch -c feature/x --track origin/feature/x
```

#### 48.4 远程分支已经删除，本地仍然显示 origin/xxx

远程跟踪分支是本地上次 Fetch 得到的状态，不会在远程删除时自动立即消失：

```bash
git fetch --prune origin
```

也可以设置默认自动清理：

```bash
git config --global fetch.prune true
```

注意：清理的是本地过期的远程跟踪引用，不会删除远程仓库中的分支，也不会删除同名本地分支。

#### 48.5 远程地址配置错误或需要更换仓库

```bash

# 查看当前远程地址

git remote -v

# 修改 origin 地址

git remote set-url origin <new-url>

# 添加另一个远程仓库

git remote add upstream <url>
```

修改前确认 fetch 和 push 地址是否符合预期，避免把代码推送到错误仓库。

#### 48.6 SSH 权限或认证失败

```bash

# 检查 SSH 认证（以 GitHub 为例）

ssh -T git@github.com

# 检查远程 URL

git remote -v
```

常见原因包括：公钥未添加到代码托管平台、使用了错误的 SSH 私钥、SSH Agent 未加载密钥、远程 URL 使用了错误账号或协议。不要把私钥内容、访问令牌或密码提交到仓库或粘贴到日志中。

#### 48.7 同一台电脑配置多个账号，SSH 使用了错误身份

先查看远程地址，并通过 SSH 调试信息确认实际使用的密钥：

```bash
git remote -v
ssh -vT git@github.com
```

建议在 `~/.ssh/config` 中为不同账号配置不同的 Host 别名和 `IdentityFile`，远程 URL 的主机部分必须使用对应别名（例如 `git@github-personal:owner/repo.git`）；可配合 `IdentitiesOnly yes` 避免 SSH Agent 中其他密钥干扰。同时使用 Git `includeIf` 按仓库目录隔离 `user.name` 与 `user.email`。不要把公司邮箱或身份配置误带入个人开源仓库。

#### 48.8 HTTP 推送大文件失败

先确认失败是否由单文件大小限制、仓库体积、代理或网络中断引起：

```bash
git count-objects -vH
git status
```

大文件优先使用 Git LFS，或按团队要求改用 SSH 传输。`http.postBuffer` 只涉及部分 HTTP 传输场景，不能绕过代码托管平台的单文件大小限制；不要把盲目调大该参数当作通用解决办法。

### 49. Stash、恢复与撤销问题

#### 49.1 git stash pop 冲突了，stash 会不会丢

如果 `stash pop` 因冲突无法完整应用，Git 通常会保留该 stash 记录。先检查：

```bash
git status
git stash list
```

解决冲突并确认内容正确后，再决定是否删除对应 stash。重要现场建议先使用 `git stash apply`，确认恢复成功后再手动 `git stash drop`。

#### 49.2 忘记 stash 对应哪次工作

```bash
git stash list
git stash show --stat stash@{0}
git stash show -p stash@{0}
```

使用 `git stash push -m "说明"` 添加清晰描述，避免多个 stash 难以区分。

#### 49.3 已经 commit，但还没有 push，想撤回提交

按是否保留修改选择：

```bash

# 撤销提交，保留修改在暂存区

git reset --soft HEAD~1

# 撤销提交，保留修改在工作区（取消暂存）

git reset --mixed HEAD~1

# 撤销提交并丢弃修改（危险）

git reset --hard HEAD~1
```

#### 49.4 提交已经 push，想撤销

共享分支通常使用 `revert` 创建反向提交：

```bash
git revert <commit-sha>
git push
```

这样不会删除已有提交历史。只有在明确获得协作方同意、确认没有他人基于该历史继续工作时，才考虑重写远程历史。

#### 49.5 误执行 `reset --hard`，如何尝试恢复

立即停止可能覆盖对象或文件的后续操作，先检查 `git reflog`，找到重置前的提交后创建救援分支：

```bash
git reflog
git branch rescue-before-reset <commit-sha>
```

Reflog 只能帮助找回曾经存在过的引用位置，不能保证恢复从未 Add 或 Commit 的工作区修改。完整恢复边界和验证步骤见 **第 52.3 节**。

### 50. 文件、换行符与提交差异问题

#### 50.1 Windows 与 Linux 之间出现大量换行符变更

检查配置：

```bash
git config --show-origin --get core.autocrlf
git config --show-origin --get core.eol
```

团队项目建议明确统一策略，并通过 `.gitattributes` 固定关键文件的换行符规则，例如：

```gitattributes
* text=auto
*.sh text eol=lf
*.bat text eol=crlf
```

调整换行符策略后，重新规范化文件可能产生较大 diff，应单独提交并通知团队，避免与功能修改混在一起。

#### 50.2 git diff 看不到已经 add 的修改

这是正常行为：普通 `git diff` 比较工作区与暂存区；已暂存内容需要使用：

```bash
git diff --cached

# 等价常见写法

git diff --staged
```

#### 50.3 文件被标记为修改，但肉眼看不出差异

可能是换行符、文件权限、编码、空白字符或大小写变化：

```bash
git diff -- <file>
git diff --ignore-space-at-eol -- <file>
git diff --summary
```

不要在未确认原因前直接丢弃差异。对可执行文件权限的变化，也应判断是否符合项目预期。

#### 50.4 清理未跟踪文件前先预览

```bash

# 只预览将被删除的未跟踪文件和目录

git clean -nd

# 确认无误后，删除未跟踪文件和目录

git clean -fd

# -x 会连同被忽略的文件一起删除，风险更高

git clean -fdx
```

`git clean` 不会把文件放入回收站。尤其是 `-fdx`，可能删除构建产物、IDE 本地配置或其他被忽略但仍有价值的文件；执行前务必先预览并确认。

### 51. 常见问题处理决策表

| 遇到的问题 | 优先检查 | 常用处理 | 主要风险 |
| --- | --- | --- | --- |
| 提示 HEAD detached | `git status`、`git branch --show-current`（游离态时为空）、`git rev-parse --short HEAD` | 需要开发则 `git switch -c <branch>` | 切走后游离态提交没有分支引用 |
| 修改没有显示 | `git status`、`git check-ignore -v` | 检查忽略规则、路径和跟踪状态 | 强制 add 可能提交不应入库的文件 |
| add 错文件 | `git status` | `git restore --staged <file>` | 不要误用会覆盖工作区的命令 |
| 分支切换失败 | `git status` | 提交或 `git stash push -u` | 丢弃修改会造成数据损失 |
| Merge 冲突 | `git status` | 解决后 `git add`、`git merge --continue` | 不要混淆 Merge 与 Rebase 状态 |
| Rebase 冲突 | `git status` | 解决后 `git rebase --continue` | `--skip` 会跳过当前提交变更 |
| Push non-fast-forward | `git fetch`、提交图 | 先整合远程更新再 Push | 强推可能覆盖他人提交 |
| 没有 upstream | `git branch -vv` | `git push -u origin <branch>` | 远程分支名称可能不符合预期 |
| 远程分支残留 | `git branch -r` | `git fetch --prune` | 只清理本地跟踪引用 |
| 误删分支 | `git reflog --all` | `git branch <name> <sha>` | 尽快恢复，避免对象清理后难以找回 |
| 误 reset --hard | `git reflog` | 找到旧 Commit 后建救援分支 | 未提交工作区内容不保证可恢复 |
| stash pop 冲突 | `git status`、`git stash list` | 解决冲突，确认后再 drop | 不要误删仍需恢复的 stash |
| 锁文件 `index.lock` 残留 | 确认没有后台 Git 进程；检查 `git rev-parse --git-path index.lock` | 无进程占用后删除残留锁文件 | 有 Git 进程写索引时删除锁文件可能破坏操作 |
| `unrelated histories` | `git log --all --graph` | 确认确需合并后使用 `--allow-unrelated-histories` | 可能把两个不相关项目的历史合并 |
| 反复遇到同一冲突 | `git status`、冲突历史 | 开启 `rerere` 并复核自动复用结果 | 自动复用结果仍可能不符合当前语义 |
| 清理未跟踪文件 | `git clean -nd` | 预览后再执行 `git clean -fd` | `-fdx` 还会删除被忽略文件 |
| 误提交敏感密钥并已 push | 先吊销/轮换凭证，检查访问日志并按流程上报 | 评估后用 `git filter-repo` 清理相关历史，受控更新远端引用并协调协作者 | `revert` 不会删除旧 Commit；本地 GC 不能清理 Fork、缓存和其他克隆 |
| Submodule 目录为空 | `git submodule status` | `git submodule update --init --recursive` | 子模块有独立提交与远程地址，需要单独管理 |
| 多账号 SSH 权限失败 | `ssh -T`、`ssh -vT`、`git remote -v` | 配置 `~/.ssh/config` 与 `includeIf` | 可能使用错误密钥或提交身份 |
| HTTP 大文件推送失败 | 文件大小、仓库体积、平台限制 | 使用 Git LFS，排查代理与传输方式 | 调整 `http.postBuffer` 无法绕过平台文件限制 |
| 提交到了错误分支 | `git log --graph`、当前分支、提交是否已共享 | 本地未共享时备份提交并 Cherry-pick 到正确分支；共享后优先用 Revert 修正 | 不要直接重置团队共享分支 |
| `git clean -fdx` 误删文件 | 确认是否有文件系统/IDE/备份副本 | Git 通常无法恢复未追踪或被忽略文件，尝试外部备份或文件恢复 | `-x` 会删除被忽略文件，Git 不一定保存其内容 |
| 强推覆盖了他人提交 | 停止继续推送，检查本地分支和远程跟踪分支 Reflog | 找回旧 SHA、建立救援分支，协调后用明确租约恢复 | 恢复前要确认强推后是否又产生新提交 |
| 错误合并了分支 | 判断 Merge 是否仍在进行、是否已提交、是否已推送 | 进行中 `git merge --abort`；未共享可恢复合并前指针；已共享用 `git revert -m 1` | Merge Commit 的主线父提交必须选对 |
| 错误 Cherry-pick | `git status`、最近提交和操作状态 | 进行中 `git cherry-pick --abort`；未共享可撤回本地提交；已共享用 `git revert` | 不要把 `--skip` 当作撤销整个 Cherry-pick |
| Rebase 后发现提交消失 | `git reflog`、`git log --graph --all` | 找到 Rebase 前的 SHA，先建立救援分支再决定恢复方式 | Rebase 会重写提交 SHA；共享分支需协调 |
| 子模块目录显示 detached HEAD | 进入子模块查看 `git status` 和父仓库记录的 gitlink | 在子模块内创建分支开发、提交并推送，再回父仓库提交子模块指针 | 子模块检出指定提交时出现游离态通常是正常现象 |
| 发行 Tag 指向错误提交 | `git show <tag>`、`git show-ref --tags` | 优先发布新版本 Tag；若必须修正已发布 Tag，应先协调使用者 | 已发布 Tag 应尽量视为不可变标识 |

---

#### 51.1 撤销与故障救援决策树

```mermaid
flowchart TD
    Q{"需要撤销或恢复的内容处于哪个阶段？"}
    Q -->|"工作区（未 add）"| W1["单文件/全部修改：git restore &lt;file&gt;<br/>清理未追踪文件：git clean -nd 后 -fd"]
    Q -->|"暂存区（已 add 未 commit）"| S1["取消暂存：git restore --staged &lt;file&gt;<br/>停止追踪并忽略：git rm --cached &lt;file&gt;"]
    Q -->|"本地已 commit（未 push）"| L1{"是否只改最近一次？"}
    L1 -->|"是"| L2["补漏/改说明：git commit --amend"]
    L1 -->|"否（回退多次）"| L3["保留暂存：git reset --soft HEAD~n<br/>保留工作区：git reset HEAD~n<br/>彻底丢弃：git reset --hard HEAD~n"]
    Q -->|"已 push 到远程公共分支"| P1{"问题类型是什么？"}
    P1 -->|"普通错误提交"| P2["安全抵消：git revert &lt;commit&gt; &amp;&amp; git push"]
    P1 -->|"可撤销凭证泄露"| P3["先吊销/轮换凭证并审计；再评估是否有政策或其他清理要求"]
    P1 -->|"不可撤销敏感数据 / 需清理的大文件"| P4["评估后用 git filter-repo 清理相关历史；协调后受控更新远端 refs"]
    Q -->|"误删分支 / 误 reset --hard"| R1["先查 git reflog --all<br/>找到 SHA 后 git branch rescue &lt;sha&gt;<br/>找不到再查 git fsck --unreachable"]
```

本部分不以背诵命令为目标，而是训练在真实工作中判断 **当前状态、影响范围、是否共享、是否保留修改、恢复成本** 的能力。

面试回答和线上操作都可以遵循同一套思路：

1. **先确认状态**：当前分支、HEAD、工作区、暂存区、是否处于 Merge/Rebase/Cherry-pick 中间状态。
2. **再确认边界**：改动是否已经 Commit、是否 Push、是否被其他人拉取或基于它继续开发。
3. **先保护现场**：不确定时先复制仓库目录或创建救援分支；不要连续执行多个破坏性命令。
4. **选择最小影响的修复方式**：本地未共享的历史可以考虑 Reset/Rebase；共享历史优先使用 Revert 或新增修复提交。
5. **验证结果**：检查 `git status`、提交图、文件内容、远程跟踪关系和测试结果，再继续开发或推送。

---

## 第九部分：实战事故与面试

### 52. 实际误操作场景与恢复方案

> 本章的命令是处理思路，不是可以不经判断直接复制执行的脚本。涉及 `reset --hard`、`clean`、强制推送、删除 Tag 或历史重写时，先确认仓库状态并保护现场。

#### 52.1 提交到了错误分支

**场景**：本来应该在 `feature/login` 开发，却忘记切分支，把提交做到了 `main` 或 `dev`。

先确认提交是否已经推送，以及错误提交是否位于当前分支最新位置：

```bash
git status
git branch --show-current
git log --oneline --decorate --graph -8
```

如果提交尚未 Push，且是一个普通的单父提交，可以先固定提交，再 Cherry-pick 到正确分支：

```bash

# 在错误分支上给当前提交建立备份引用，避免后续操作找不到

 git branch backup/wrong-branch HEAD

# 切到正确分支，并把错误提交复制过去

 git switch feature/login
git cherry-pick <wrong-commit-sha>
```

确认正确分支上的代码和测试无误后，才考虑清理错误分支上的提交。若该提交是错误分支最新且唯一需要移除的本地提交，并且尚未共享：

```bash
git switch <wrong-branch>
git reset --hard <wrong-commit-sha>^
```

如果错误分支已经 Push、其他人可能基于它开发，通常不要擅自 Reset 共享分支；应先协调，必要时在错误分支 Revert，再把有效改动 Cherry-pick 到正确分支。

**注意**：上面的 `reset --hard <sha>^` 只适用于已确认要移除的是最新一个普通提交的简单场景。若错误提交后面还有其他提交、它是 Merge Commit，或有未提交修改，不要照搬。

#### 52.2 `git add .` 后发现把密钥或不该提交的文件暂存了

**场景**：执行 `git add .` 后，发现 `.env`、日志、构建产物或本地配置也进入了暂存区，但尚未 Commit。

先看暂存区具体包含什么：

```bash
git status --short
git diff --cached --name-status
git diff --cached -- .env
```

只撤销不该暂存的文件，保留工作区文件：

```bash
git restore --staged -- .env
```

再根据文件性质决定是否加入 `.gitignore`。若该文件此前已被 Git 追踪，仅新增忽略规则并不能取消追踪，需要单独处理索引：

```bash
git rm --cached -- config/local.yml
echo "config/local.yml" >> .gitignore
git add .gitignore
```

如果已经 Commit 但尚未 Push，按提交是否为最近一次、是否有后续提交决定 Amend 或 Reset；如果已 Push 且含真实凭证，立即按第 30 章流程轮换凭证，再评估历史清理。

#### 52.3 误执行 `git reset --hard`，本地提交或分支位置回退了

**场景**：误把 `HEAD` 重置到旧提交，原来已经 Commit 的内容似乎消失。

先暂停后续清理操作，不要立即运行 `git gc`。Reflog 通常能记录 HEAD 和分支引用的移动：

```bash
git reflog --date=local
```

找到误操作前的 SHA 后，先建立救援分支：

```bash
git show --stat <old-sha>
git branch rescue/before-reset <old-sha>
```

确认救援分支上的提交和文件都正确后，再决定是否让原分支回到该 SHA：

```bash

# 确认当前工作区可丢弃，且目标 SHA 正确后才执行

git reset --hard <old-sha>
```

**恢复边界**：Reflog 能帮助找回曾经被引用的 Commit，但不能保证恢复从未 Add 或 Commit 的工作区修改。未暂存、未追踪文件被覆盖或删除后，Git 通常没有可恢复副本；应继续检查 IDE Local History、系统备份或文件恢复工具。

#### 52.4 误执行 `git clean -fdx`，未追踪文件和本地配置被删除

**场景**：清理工作区时误执行 `git clean -fdx`，导致 `.env`、IDE 配置、测试数据或构建目录消失。

先理解参数差异：

| 命令 | 清理范围 |
| --- | --- |
| `git clean -nd` | 预览将删除的未追踪文件和目录 |
| `git clean -fd` | 删除未追踪文件和目录，不包含被忽略文件 |
| `git clean -fdX` | 只删除被忽略的文件和目录 |
| `git clean -fdx` | 删除未追踪文件，包括被忽略的文件 |

**如果已经执行删除**：Git 通常无法恢复从未加入对象库的未追踪/忽略文件。不要继续写入磁盘，优先检查 IDE 历史、系统备份、云同步历史、回收站或文件系统恢复能力。对重要本地配置，应保留独立备份或使用安全的配置管理方式，不应依赖 Git 恢复。

预防时先预览：

```bash
git clean -ndx
```

确认清理范围无误后再执行实际删除。不要把 `-n` 预览省略掉。

#### 52.5 误删本地分支，如何恢复

**场景**：执行 `git branch -D feature/payment`，后来发现该分支有尚未合并的提交。

分支删除的是引用，不一定立即删除 Commit 对象。尝试从 Reflog 找到分支最后指向的 SHA：

```bash
git reflog --all --date=local
git log --all --oneline --decorate --graph
```

确认提交后创建新分支：

```bash
git branch rescue/feature-payment <commit-sha>
git switch rescue/feature-payment
```

如果 Reflog 找不到，可再检查不可达 Commit：

```bash
git fsck --full --no-reflogs --unreachable
```

找到候选 Commit 后，用 `git show --stat <sha>` 和 `git log <sha>` 确认内容，不要随意把所有不可达对象都恢复为分支。

如果删除的是远程分支，还要依赖其他开发者克隆、远端保留机制、PR/MR 引用或平台备份；本地 Reflog 不保证保存远程服务器上的历史。

#### 52.6 强制推送覆盖了同事的提交

**场景**：执行 `git push --force` 后，远端 `main` 上同事刚刚推送的提交不见了。

第一原则是**停止继续推送**，先通知团队并冻结该分支写入。随后检查本地分支及远程跟踪分支的 Reflog，尝试找回强推前的远端 SHA：

```bash
git reflog show --date=local main
git reflog show --date=local origin/main
```

找到旧 SHA 后立即建立救援分支：

```bash
git branch rescue/remote-main-before-force <old-remote-sha>
```

再检查强推后远端是否又出现了新提交，以及旧历史和当前历史之间的差异：

```bash
git fetch origin
git log --oneline --graph --decorate --all
```

只有在冻结推送、确认恢复方案、明确当前远端 SHA，并得到团队授权后，才考虑用带显式期望值的 `--force-with-lease` 恢复远端引用：

```bash

# <current-remote-sha> 是检查后确认的远端当前值

# <old-remote-sha> 是要恢复的原提交

# 该操作会改变远端 main 的指向，必须先协调团队

git push --force-with-lease=refs/heads/main:<current-remote-sha> \
  origin <old-remote-sha>:refs/heads/main
```

如果找不到旧 SHA，可向拥有旧克隆的同事、CI 缓存或托管平台管理员寻求恢复。不要假设服务器一定有可供用户自行访问的 Reflog。

**面试重点**：`--force-with-lease` 能防止覆盖自上次获知以来发生的远端更新，但不能撤销已经发生的错误强推，也不能代替备份、冻结和团队协调。

#### 52.7 合并了错误分支，如何撤销

先判断 Merge 是否仍在进行：

```bash
git status
```

如果仍处于冲突处理阶段，且决定放弃此次合并：

```bash
git merge --abort
```

如果 Merge 已经完成，要区分是否共享：

- **仅本地、尚未 Push**：确认合并前的位置，检查 `ORIG_HEAD` 或 Reflog；若工作区可丢弃，可将当前分支恢复到合并前提交。
- **已经 Push 或其他人已基于该提交开发**：通常使用 `git revert` 撤销合并引入的改动，而不是重写公共历史。

撤销已共享的 Merge Commit 示例：

```bash

# -m 1 表示以第一个父提交作为主线，通常是执行 merge 时所在的接收分支

git revert -m 1 <merge-commit-sha>
git push
```

**特别注意**：`-m 1` 不是固定无脑参数。执行前用 `git show --no-patch --pretty=raw <merge-sha>` 查看父提交顺序，确定哪个父提交代表要保留的主线。Revert 一个 Merge Commit 并不会删除原 Merge Commit；后续重新合并同一分支时，Git 会考虑原有祖先关系，可能不会重新引入已经被 Revert 的旧改动。若要重新引入，需要理解原 Merge、Revert 和后续提交之间的关系，常见做法是 Revert 那次 Revert 或在新提交上重新实现改动。

#### 52.8 Rebase 过程中发生冲突，或者 Rebase 完成后发现历史不对

**场景 A：Rebase 仍在进行，冲突处理错了。**

```bash
git status

# 查看当前冲突文件

# 修复文件后：

git add <resolved-file>
git rebase --continue

# 如果决定放弃整个变基过程

git rebase --abort
```

`git rebase --skip` 是跳过当前正在重放的提交，不是解决冲突的通用快捷键；只有确认该提交的改动不再需要时才使用。

**场景 B：Rebase 已完成，发现提交顺序或内容错误。**

```bash
git reflog --date=local
```

找到 Rebase 前的分支位置后，先建立救援分支，再决定如何恢复。若分支已经被其他人使用或推送到共享仓库，不要擅自再次强推；先说明历史被重写的范围，与协作者统一新的基准和同步方式。

#### 52.9 Cherry-pick 选错提交

如果 Cherry-pick 仍处于冲突阶段：

```bash
git cherry-pick --abort
```

如果已经产生错误提交：

- 未 Push 且错误提交是当前分支最新的独立提交：在确认工作区可丢弃后，可恢复到其父提交；
- 已 Push 或属于共享分支：通常使用 `git revert <new-commit-sha>` 生成反向提交；
- 如果 Cherry-pick 的是 Merge Commit，需要额外确定主线父提交，不能把普通提交的处理方式直接套用。

```bash
git show --stat <new-commit-sha>
git revert <new-commit-sha>
```

排查重复应用的变更时，除了看 Commit SHA，还要看补丁内容；Cherry-pick 会创建新的 Commit SHA，即使代码差异与原提交相同。

#### 52.10 冲突解决时把 ours / theirs 选反

普通 Merge 中：

- `ours`：当前所在分支，即接收合并的一侧；
- `theirs`：被合入的分支一侧。

Rebase 时这个直觉容易出错：Rebase 把当前分支的提交重放到新基底上，冲突阶段的 `ours` 通常是新基底/上游一侧，`theirs` 通常是正在重放的提交一侧。不要仅凭“我正在开发的分支就是 ours”来判断。

先查看冲突状态和差异：

```bash
git status
git diff

# 查看冲突双方及共同祖先版本（文件处于未合并状态时）

git show :1:src/App.java
git show :2:src/App.java
git show :3:src/App.java
```

`:1:`、`:2:`、`:3:` 分别对应冲突文件的共同祖先版本、索引中的 stage 2 和 stage 3 内容；在 Merge 和 Rebase 中，应结合当前操作的语义解释两侧身份。除非明确知道整份文件应该保留哪一侧，否则不要直接对整个目录执行 `checkout --ours` 或 `checkout --theirs`，以免静默丢掉另一侧的有效修改。

#### 52.11 `git stash pop` 冲突，或者误删 Stash

`git stash pop` 如果应用时产生冲突，通常不会自动删除该 Stash。先检查：

```bash
git status
git stash list
```

解决冲突并验证代码后，再决定是否删除对应 Stash：

```bash
git stash show -p stash@{0}
git stash drop stash@{0}
```

如果误执行 `git stash drop` 或 `git stash clear`，不要立即运行 GC。可以尝试通过 Stash Reflog 或不可达对象查找底层提交：

```bash
git reflog show refs/stash
git fsck --full --no-reflogs --unreachable
```

找到候选 Commit 后先查看内容，再创建临时分支或恢复补丁。Stash 删除后的恢复没有保证，尤其在对象被 GC 清理后更难找回。

#### 52.12 推送到了错误的远程仓库或错误分支

**场景**：本来要推到个人 Fork，却推到了公司仓库；或者把功能分支推到了 `main`。

推送前先确认远程 URL、当前分支及上游：

```bash
git remote -v
git remote get-url --push origin
git branch -vv
git status
```

可在明确远程和目标分支后预演：

```bash
git push --dry-run <remote> HEAD:<target-branch>
```

如果已经推错：

1. 先确认目标仓库、目标分支、提交内容和是否有人已经拉取；
2. 如果包含密钥、密码或客户信息，按第 30 章作为泄露事件处理，先轮换/吊销；
3. 如果只是普通代码，联系仓库管理员和团队，评估是否删除错误分支或通过 Revert 修正；
4. 再向正确远程和分支推送，并核对分支保护、CI 和 PR 状态。

删除错误远程分支并不能保证收回已经被克隆、缓存或下载的提交；对共享主分支不要擅自执行删除或强推。

#### 52.13 Release Tag 指向错误提交，或误删远程 Tag

Tag 经常被用于发布、部署和制品追溯。已发布 Tag 应尽量视为不可变标识，不要在团队不知情的情况下移动同名 Tag。

```bash

# 查看标签当前指向的提交和对象信息

git show v1.2.0
git show-ref --tags

# 删除本地 Tag

git tag -d v1.2.0

# 删除远程 Tag（会影响依赖该 Tag 的使用者）

git push origin --delete v1.2.0
```

如果 Tag 已经被用于发布，通常优先创建新的修订版本，例如 `v1.2.1`，并在 Release Notes 中说明，而不是偷偷把 `v1.2.0` 指向另一个 Commit。若必须修复错误 Tag，应通知所有下游使用者，并明确本地克隆可能仍保留旧 Tag，需要手动同步。

#### 52.14 子模块（Submodule）目录为什么总是 Detached HEAD

子模块在父仓库中记录的是一个确定的 Commit（gitlink），不是“跟踪子模块某个分支的最新版本”。因此执行 `git submodule update` 后，子模块常常检出到指定 Commit，表现为 Detached HEAD，这是正常行为。

如果需要在子模块中开发：

```bash
cd libs/common
git switch -c feature/common-change

# 修改并提交子模块代码

git add <files>
git commit -m "update common module"
git push -u origin feature/common-change

# 回到父仓库，提交子模块指针变化

cd ../..
git status
git add libs/common
git commit -m "update common submodule"
```

父仓库提交记录的是子模块的新 Commit SHA。其他人更新父仓库后，还需要同步子模块：

```bash
git submodule update --init --recursive
```

#### 52.15 `.gitignore` 写了规则，文件仍然出现在提交中

常见原因：文件已经被追踪、规则路径/通配符写错、规则被后续规则反向包含，或者使用 `git add -f` 强制添加。

```bash

# 查看是哪条忽略规则匹配了路径

git check-ignore -v <file>

# 查看文件是否已经被 Git 追踪

git ls-files -- <file>

# 查看当前状态

git status --short
```

如果文件已经被追踪，需要停止追踪而不是只修改 `.gitignore`：

```bash
git rm --cached -- <file>
```

`.gitignore` 不会删除历史中的旧文件，也不能替代凭证管理和密钥扫描。

#### 52.16 Windows/macOS 上仅修改文件名大小写，Git 没有识别

在大小写不敏感的文件系统中，直接把 `Readme.md` 改成 `README.md`，Git 或 IDE 可能无法正确识别为重命名。

可通过临时名称分两步完成：

```bash
git mv Readme.md Readme.tmp
git mv Readme.tmp README.md
git status
```

提交前确认仓库中的最终路径和大小写符合团队规范。不要仅依赖本机文件系统的大小写行为判断远端检出的结果。

#### 52.17 大文件已经进入多个 Commit，后来才配置 Git LFS

**误区**：执行 `git lfs track "*.zip"` 后，历史中的旧大文件就会自动从 Git 对象库消失。

实际情况：`git lfs track` 主要更新 `.gitattributes`，让后续符合规则的文件使用 LFS；已经提交到普通 Git 历史中的大文件仍可能保留在旧 Commit 中。

处理时先判断：

- 仅未来提交需要走 LFS：配置追踪规则并重新 Add/Commit；
- 历史中的大文件也必须迁移：评估 `git lfs migrate import` 或历史重写方案，并协调强推、协作者重新克隆及托管平台 LFS 配额；
- 文件已被发布或下载：还要评估外部制品和副本，Git 历史清理不能撤回已经下载的文件。

历史迁移属于重写历史操作，执行前必须备份和协调，不要在共享仓库上直接试验。

#### 52.18 已 Push 的 Commit 执行了 `git commit --amend`，为什么 Push 被拒绝

`git commit --amend` 不是在原 Commit 上原地修改，而是创建一个新的 Commit 对象。即使只改了提交说明，Commit SHA 也会改变；原来的远程提交与新提交就不再是同一条简单的快进关系。

- **个人未共享分支**：确认远端只有自己的旧提交后，可用 `git push --force-with-lease` 更新远端；
- **团队共享分支**：通常保留原提交，再追加一个修正提交，避免无协调改写他人依赖的历史；
- **已经有人基于旧 Commit 开发**：先统一团队处理方式，再决定是否重写和如何迁移协作者分支。

修改最近提交的作者信息、提交说明或内容时，也要考虑这个共享边界。

#### 52.19 哪些误操作不能指望 Git 一定恢复

| 丢失内容 | Git 是否通常有恢复依据 | 说明 |
| --- | --- | --- |
| 已 Commit 的提交被 Reset 或分支删除 | 通常可以尝试 | Reflog、其他引用或 FSCK 可能找到对象；不保证永久存在 |
| 已 Add 但未 Commit 的文件内容 | 有时可以尝试 | Index 写入可能产生 Blob 对象，但文件名映射和对象保留不一定完整 |
| 未 Add、未 Commit 的工作区修改 | 通常不能 | Git 没有记录这部分内容 |
| 未追踪文件被 `git clean` 删除 | 通常不能 | 未进入 Git 对象库，应找 IDE/系统/备份 |
| 被 `git clean -fdx` 删除的忽略文件 | 通常不能 | 忽略不代表被 Git 备份 |
| 已经被他人克隆的敏感信息 | Git 无法收回 | 需要轮换凭证、通知相关方并处理可控副本 |
| 已被 GC 清理的不可达对象 | 通常很难 | 可能只能求助外部副本或备份 |

### 53. Git 高频面试题与回答思路

回答 Git 面试题时，建议用“**概念定义 → 底层原理 → 场景取舍 → 风险边界**”组织答案。只说命令而不说明为什么使用，通常无法体现工程经验。

#### 53.1 核心原理类

**问题 1：Git 为什么说分支创建非常轻量？**

分支本质上是指向某个 Commit 的引用。创建分支通常只需要创建或更新一个引用，不需要复制整个工作目录，也不需要复制整条提交历史。切换分支时，Git 再根据目标提交更新工作区和 Index。

**追问：分支和 HEAD 有什么区别？**

分支是可移动引用，HEAD 表示当前检出位置。正常情况下 HEAD 符号引用到分支，分支再指向 Commit；Detached HEAD 时，HEAD 直接指向 Commit。

**问题 2：Git 的 Blob、Tree、Commit 分别保存什么？**

- Blob：文件内容，不保存文件名；
- Tree：目录结构、文件名、权限和 Blob/子 Tree 引用；
- Commit：Tree 引用、父提交、作者、提交者、时间和说明。

因此，同一份文件内容可被不同 Tree 复用；文件重命名通常主要体现为 Tree 中路径关系变化，不意味着文件内容必须重新存储。

**问题 3：工作区、暂存区和本地仓库有什么区别？**

工作区是实际编辑的文件；暂存区（Index）是下一次 Commit 的候选快照；本地仓库保存 Git 对象和提交历史。`git add` 更新 Index，`git commit` 把 Index 形成 Commit。

**追问：为什么 `git diff` 看不到已经 Add 的修改？**

普通 `git diff` 比较工作区和 Index；已经暂存的内容需要使用 `git diff --cached` 或 `git diff --staged`。

**问题 4：Git 如何判断两个提交之间的关系？**

Commit 对象包含父提交引用。Git 沿父提交构成的有向无环图（DAG）判断祖先、共同祖先和可达关系。Merge 的三方合并依赖共同祖先；Fast-forward 则要求当前分支指向的提交是被合入提交的祖先。

**问题 5：`HEAD^` 和 `HEAD~3` 有什么区别？**

`^` 用于选择父提交编号，例如 `HEAD^2` 选择 Merge Commit 的第二个父提交；`~n` 沿第一父提交链连续回退 n 代。普通单父提交的 `HEAD^` 与 `HEAD~1` 等价。

**问题 6：Detached HEAD 是错误状态吗？**

不是。它表示 HEAD 直接指向某个 Commit，而不是分支引用。可以查看、修改和提交；风险在于提交不会自动推进分支。需要保留成果时，应立即创建分支或 Tag 固定该 Commit。

#### 53.2 命令与历史整合类

**问题 7：`git fetch` 和 `git pull` 有什么区别？**

`fetch` 获取远端对象并更新本地远程跟踪引用，不直接整合到当前分支；`pull` 通常是 `fetch` 后再按配置执行 Merge 或 Rebase。需要先审查远端变化时，优先 Fetch，再决定 Merge/Rebase。

**问题 8：`git reset`、`git restore` 和 `git revert` 有什么区别？**

| 命令 | 主要作用 | 是否改写已有提交历史 |
| --- | --- | --- |
| `git reset` | 移动当前分支/HEAD，按模式更新 Index 和工作区 | 可能改写当前分支可见历史 |
| `git restore` | 恢复工作区或暂存区中的文件内容 | 不创建新 Commit，也不移动分支 |
| `git revert` | 创建一个反向提交抵消已有提交 | 不删除原提交，适合共享历史 |

要结合 `--soft`、`--mixed`、`--hard` 具体分析 Reset 的影响范围，不能把三者笼统理解为“回退代码”。

**问题 9：Merge 和 Rebase 的区别是什么？**

Merge 将两条开发历史汇合，必要时创建 Merge Commit，保留真实分叉关系；Rebase 将当前分支的提交重新应用到新的基底，通常形成新的 Commit SHA，使历史更线性。

常见取舍：个人本地功能分支可在团队约定下 Rebase 整理；已经共享、被他人基于其开发的公共分支，通常优先 Merge 或 Revert，避免未经协调重写历史。

**问题 10：Fast-forward、`--no-ff` 和 `--ff-only` 分别是什么意思？**

- Fast-forward：当前分支是目标提交的祖先，直接移动分支指针即可；
- `--no-ff`：即使可以快进，也强制创建 Merge Commit，保留合并节点；
- `--ff-only`：只允许快进，如果需要真正的合并提交则拒绝操作。

**问题 11：为什么已经 Push 的提交不建议随意 Rebase 或 Reset？**

这些操作可能改变公共分支的提交 SHA 和引用关系。其他人的本地分支可能仍基于旧历史，后续 Pull、Merge 或 Push 会产生重复提交、冲突甚至重新引入旧历史。共享分支优先采用追加提交、Revert 和团队约定的整合方式。

**问题 12：如何撤销已经 Push 的错误提交？**

普通业务错误通常使用 `git revert <commit>` 并 Push 新的反向提交；如果是敏感凭证泄露，Revert 不够，必须先吊销/轮换凭证，再按需要重写历史。若是错误 Merge Commit，需要使用 `git revert -m <parent-number> <merge-commit>` 并确认主线父提交。

**问题 13：Cherry-pick 和 Merge 的区别是什么？**

Merge 合入一条分支的历史关系，通常保留其提交祖先关系；Cherry-pick 将指定提交的改动应用到当前分支，创建新的 Commit。Cherry-pick 适合挑选少量修复或跨维护分支迁移，但会产生不同 SHA，需要避免重复挑选和历史关系混乱。

**问题 14：Merge 冲突中的 ours/theirs 如何理解？Rebase 时一样吗？**

普通 Merge 中 ours 是当前分支，theirs 是被合入分支。Rebase 是把当前分支提交重放到新基底，冲突阶段 ours 通常是新基底一侧，theirs 是正在重放的提交一侧。应结合当前操作和冲突内容确认，不要凭分支名称猜。

#### 53.3 恢复与安全类

**问题 15：误删分支、误执行 Reset，如何找回提交？**

先看 `git reflog --all`，它记录本地引用和 HEAD 的历史移动。找到目标 SHA 后先创建救援分支，再检查提交内容。若 Reflog 没有记录，再尝试 `git fsck --full --no-reflogs --unreachable`。越早恢复越好，避免 GC 清理不可达对象。

**问题 16：Reflog 和 `git log` 有什么区别？**

`git log` 主要沿当前可达的提交历史展示 Commit；Reflog 记录本地引用（如 HEAD、分支）曾经指向哪里，可用于定位 Reset、切分支、Rebase 等操作前的提交。Reflog 是本地记录，不会随 Push 自动成为远程仓库的恢复记录，也不是永久备份。

**问题 17：`git push --force` 和 `--force-with-lease` 的区别？**

`--force` 无条件更新远端引用；`--force-with-lease` 会检查远端引用是否仍处于本地预期的值，降低覆盖他人新提交的风险。它仍然是强制更新，不代表操作无风险，也不能替代备份、分支保护和团队协调。

**问题 18：为什么 `.gitignore` 忽略不了已经提交的文件？**

`.gitignore` 主要决定未追踪文件是否应被忽略。已经被 Index 追踪的文件不会因为新增规则而自动停止追踪。需要使用 `git rm --cached <file>` 更新索引，再提交删除追踪的变更；旧历史中的内容仍然存在。

**问题 19：Git 能否恢复所有误删文件？**

不能。已经 Commit 的内容通常可借助 Reflog、其他引用或对象库尝试恢复；曾经 Add 的内容有时可从对象库尝试找回；从未 Add/Commit 的未追踪文件，或被 `git clean` 删除的忽略文件，通常没有 Git 对象可恢复，应依赖 IDE 历史、系统备份或文件恢复工具。

**问题 20：为什么不能用 `git gc` 作为日常清理手段？**

GC 会整理对象并清理符合条件的不可达对象。误操作后，Reflog 和不可达对象可能是最后的恢复线索；在确认恢复需求前运行立即过期 Reflog 或强制 Prune，可能减少甚至破坏恢复机会。GC 应当在理解对象可达性和备份策略后使用。

**问题 21：仓库密钥已经 Push 到公开平台，第一步是什么？**

第一步是吊销或轮换凭证，不是先改 Git 历史。之后检查访问日志和影响范围，再评估 `git filter-repo` 历史清理、远端引用同步、Fork/缓存处理、协作者重新克隆及 Secret Scanning。详细步骤见第 30 章。

#### 53.4 工程实践与高阶能力类

**问题 22：如何定位一个 Bug 是哪个提交引入的？**

可以使用 `git bisect` 做二分查找。给出已知正常和异常的提交，Git 自动切到中间提交验证，再根据结果继续缩小范围，直到找到引入问题的提交。验证步骤最好可重复或脚本化：

```bash
git bisect start
git bisect bad <bad-commit>
git bisect good <good-commit>

# 根据当前版本验证后执行 good 或 bad

git bisect good

# 或 git bisect bad

git bisect reset
```

**问题 23：`git rerere` 解决什么问题？**

`rerere`（reuse recorded resolution）会记录冲突解决方式，并在类似冲突再次出现时尝试复用。适合长期分支反复 Merge/Rebase 的团队；复用结果仍需人工检查，不能认为自动应用就一定符合当前业务语义。

**问题 24：Git Submodule、Worktree 和 LFS 分别解决什么问题？**

- Submodule：在一个仓库中引用另一个独立仓库的指定 Commit；
- Worktree：同一 Git 仓库同时检出多个工作目录，便于并行处理多个分支或紧急任务；
- LFS：把大文件内容放到 LFS 存储，Git 历史中保存轻量指针。

三者解决的问题不同，不能互相替代。

**问题 25：客户端 Hook 能否作为安全策略的唯一保障？**

不能。客户端 Hook 依赖开发者本地安装和执行，可能未安装或被绕过。重要规则应在 CI、服务端 Hook、代码平台 Push Protection 和权限策略中再次检查。客户端 Hook 更适合快速反馈，服务端检查更适合作为团队强制门禁。

**问题 26：浅克隆为什么可能无法执行某些历史分析命令？**

浅克隆只获取有限深度的历史，缺少更早的父提交和对象，因此 `git log`、`git blame`、`git bisect` 或基于完整祖先关系的操作可能受限。需要时可通过 `git fetch --unshallow` 补齐历史；CI 中应权衡下载速度和任务对历史完整性的要求。

**问题 27：为什么文件改名后 Git 仍能识别为 Rename？**

Git 并不把 Rename 作为必须独立存储的核心对象类型。比较两个 Tree 时，Git 根据内容相似度等启发式规则推断重命名。因此重命名识别可能受相似度阈值和文件内容变化影响。

**问题 28：Commit SHA 为什么会因修改提交说明而改变？**

Commit 对象不仅包含 Tree 和父提交，还包含作者、提交者、时间及提交说明。这些内容参与对象哈希计算。只要 Commit 对象内容变化，SHA 就会变化；因此 Amend、Rebase、Cherry-pick 通常会创建新的 Commit SHA。

#### 53.5 综合场景题：面试回答训练

| 场景题 | 回答应覆盖的重点 | 容易踩的坑 |
| --- | --- | --- |
| 公开仓库误提交生产密钥，怎么办？ | 先轮换凭证、查审计，再评估历史清理、协作者和平台副本，最后补扫描 | 先删文件、只用 Revert、认为强推后就安全 |
| 强推后同事提交消失，怎么办？ | 冻结推送、找旧 SHA、建立救援引用、比对新提交、协调恢复 | 立即再次 `--force`，没有检查是否有新提交 |
| 错误提交到 main，怎么办？ | 判断是否共享；本地未共享可安全迁移/重置，共享则 Revert 或协调修复 | 对公共 main 直接 `reset --hard` 再强推 |
| Rebase 冲突时如何处理？ | 解释重放过程、检查 ours/theirs、修复、Add、Continue；放弃则 Abort | 不理解语义就整文件选 ours/theirs，误用 Skip |
| 误执行 `git clean -fdx` 怎么办？ | 停止写入、找 IDE/系统/备份；承认 Git 无法保证恢复未追踪文件 | 继续运行 GC 或误以为 Reflog 能恢复普通文件 |
| 发布 Tag 指向错版本怎么办？ | 检查下游是否使用，优先发布新 Tag，必要时协调更正 | 静默移动已发布 Tag，破坏版本可追溯性 |
| Git 仓库越来越大怎么办？ | 分析大对象、历史、LFS、浅克隆/稀疏检出和 CI 获取策略 | 只删工作区大文件，认为历史对象会自动消失 |
| PR 出现整文件换行符变更怎么办？ | 检查 `core.autocrlf`、`.gitattributes`、规范化策略，单独提交格式调整 | 把格式变化与功能修改混在一起，直接丢弃差异 |
| 多个维护分支要同步一个 Bug 修复怎么办？ | 判断提交依赖关系，选择 Cherry-pick 或共同分支合并，记录迁移情况 | 多次 Cherry-pick 造成重复提交或遗漏依赖 |
| 团队经常重复解决相同冲突怎么办？ | 调整分支生命周期和集成频率，可评估 `rerere` | 只依赖自动复用，不复查最终代码 |

#### 53.6 面试中体现工程经验的回答模板

遇到“误操作怎么办”“怎么撤销”“怎么恢复”这类开放题，不要一上来就报命令。建议按以下顺序回答：

**第一，先确认影响面。** 当前操作是否仍在进行？修改是否已经 Commit？是否 Push？是否有其他人基于该历史继续开发？是否涉及敏感信息或生产资产？

**第二，先保护现场。** 记录 `git status`、当前分支和提交图；不确定时复制仓库或创建救援分支。避免立即 `reset --hard`、`clean`、GC 或强推。

**第三，选取最小破坏的恢复方式。** 未共享的本地提交可以考虑 Reset/Rebase；共享提交优先 Revert 或补充修复提交；敏感凭证先轮换；未追踪文件丢失则转向 IDE/系统备份。

**第四，验证与复盘。** 检查代码、测试、提交图、远程分支和协作者状态；复盘根因，补充 Hook、CI、分支保护、扫描、备份或团队操作规范。

**能够说明“为什么选择这个命令、它会改变哪些引用/对象、是否影响别人、失败后如何恢复”，比只记住命令参数更能体现 Git 工程能力。**

---
## 附录 A：学习主线与日常命令组合

```text
理解对象模型（Blob / Tree / Commit）与四区流向
        ↓
理解 HEAD、分支指针与游离态（Detached HEAD）
        ↓
掌握配置（user / .gitignore / autocrlf / alias）
        ↓
掌握基础操作（add / commit / diff / log / status）
        ↓
掌握分支与整合（branch / merge / rebase / cherry-pick）
        ↓
掌握撤销与现场保存（reset / revert / restore / stash）
        ↓
掌握远程协作（SSH / remote / fetch / pull / push）
        ↓
掌握进阶排错与恢复（tag / reflog / fsck / bisect）
```

### 常用命令组合

```bash

# 查看状态与差异

git status
git diff
git diff --cached

# 提交

git add .
git commit -m "message"

# 查看历史

git log --oneline --graph --decorate --all

# 更新远程

git fetch origin
git pull --rebase

# 创建功能分支

git switch -c feature/xxx

# 合并功能分支

git switch dev
git merge --no-ff feature/xxx

# 推送

git push -u origin feature/xxx

# 暂存工作现场

git stash push -m "wip"
git stash list
git stash pop

# 撤销已共享提交

git revert <commit>

# 撤回本地最近一次提交但保留修改

git reset --soft HEAD~1

# 找回误删分支

git reflog --all
git branch <branch-name> <commit-sha>

# Reflog 找不到时查找不可达 Commit

git fsck --full --no-reflogs --unreachable
```

---

## 附录 B：Java 调用 Git 命令示例

### GitExecutor：执行命令行工具类

> 以下示例演示通过 `ProcessBuilder` 调用 Git CLI，适合 Java 17 及以上环境。它比最简版多处理了输出流并发读取、输出大小上限、超时终止和线程中断，但仍不是完整的生产级 Git 服务封装。生产环境还需增加命令白名单、参数校验、仓库路径授权、Git 可执行文件定位、凭证与环境隔离、敏感参数脱敏、外部 Hook / Filter 策略、日志审计和并发限流。
>
> `ProcessBuilder` 使用参数数组而非 Shell 拼接，可以避免 Shell 字符串注入；但这不代表任意 Git 参数都安全。不要让不可信用户直接控制完整的 Git 子命令和参数。

```java
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

public class GitExecutor {

    // 分别限制 stdout / stderr 的最大捕获字节数；超出后仍继续读取，但不再保存。
    private static final int MAX_OUTPUT_BYTES = 16 * 1024 * 1024;
    private static final long READER_JOIN_MILLIS = 3000;

    private final File workDir;
    private final long timeoutSeconds;

    public GitExecutor(String repoPath, long timeoutSeconds) {
        this.workDir = new File(Objects.requireNonNull(repoPath, "repoPath")).getAbsoluteFile();
        if (timeoutSeconds <= 0) {
            throw new IllegalArgumentException("timeoutSeconds 必须大于 0");
        }
        this.timeoutSeconds = timeoutSeconds;
    }

    public static void main(String[] args) {
        GitExecutor git = new GitExecutor(".", 30);
        try {
            CommandResult status = git.execute("status", "-s");
            System.out.println("退出码: " + status.exitCode);
            System.out.println("状态输出:\n" + (status.stdout.isEmpty() ? "(无变更)" : status.stdout));
            if (!status.stderr.isEmpty()) {
                System.err.println("错误输出:\n" + status.stderr);
            }

            CommandResult log = git.execute("log", "-n", "3", "--oneline");
            if (log.isSuccess()) {
                System.out.println("\n最近提交:\n" + log.stdout);
            } else {
                System.err.println("\n获取日志失败:\n" + log.stderr);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public CommandResult execute(String... gitArgs) throws IOException, InterruptedException {
        if (!workDir.exists() || !workDir.isDirectory()) {
            throw new IllegalArgumentException("无效的工作目录: " + workDir.getAbsolutePath());
        }
        Objects.requireNonNull(gitArgs, "gitArgs");
        if (gitArgs.length == 0) {
            throw new IllegalArgumentException("必须指定 Git 子命令");
        }

        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(Arrays.asList(gitArgs));
        if (command.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("Git 参数不能为 null");
        }

        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(workDir);
        // 禁止终端交互式密码提示，并关闭分页器；这不能阻止所有 GUI 凭证弹窗或外部编辑器。
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        pb.environment().put("GIT_PAGER", "cat");

        Process process = pb.start();
        StreamCollector stdoutCollector = new StreamCollector(process.getInputStream());
        StreamCollector stderrCollector = new StreamCollector(process.getErrorStream());
        Thread stdoutThread = new Thread(stdoutCollector, "git-stdout-reader");
        Thread stderrThread = new Thread(stderrCollector, "git-stderr-reader");
        stdoutThread.setDaemon(true);
        stderrThread.setDaemon(true);
        stdoutThread.start();
        stderrThread.start();

        try {
            // Git 命令通常不需要从 stdin 读取内容；关闭输入端，避免子进程等待输入。
            process.getOutputStream().close();

            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                terminateProcessTree(process);
                joinReaders(stdoutThread, stderrThread);
                throw new IOException("Git 命令执行超时，超时时间：" + timeoutSeconds + " 秒");
            }

            joinReaders(stdoutThread, stderrThread);
            if (stdoutCollector.readError != null || stderrCollector.readError != null) {
                throw new IOException("读取 Git 输出流失败",
                        stdoutCollector.readError != null ? stdoutCollector.readError : stderrCollector.readError);
            }

            return new CommandResult(
                    process.exitValue(),
                    stdoutCollector.getText(),
                    stderrCollector.getText(),
                    stdoutCollector.truncated,
                    stderrCollector.truncated
            );
        } catch (InterruptedException e) {
            // 调用线程被中断时，终止 Git 及其子进程，避免后台命令继续运行。
            terminateProcessTree(process);
            Thread.currentThread().interrupt();
            throw e;
        } finally {
            if (process.isAlive()) {
                terminateProcessTree(process);
            }
            closeQuietly(process.getInputStream());
            closeQuietly(process.getErrorStream());
            closeQuietly(process.getOutputStream());
            stdoutThread.interrupt();
            stderrThread.interrupt();
        }
    }

    private static void joinReaders(Thread stdoutThread, Thread stderrThread)
            throws InterruptedException, IOException {
        stdoutThread.join(READER_JOIN_MILLIS);
        stderrThread.join(READER_JOIN_MILLIS);
        if (stdoutThread.isAlive() || stderrThread.isAlive()) {
            throw new IOException("Git 进程已结束，但输出流仍未关闭；可能存在未退出的子进程");
        }
    }

    private static void terminateProcessTree(Process process) {
        List<ProcessHandle> descendants = process.toHandle().descendants().toList();
        descendants.forEach(ProcessHandle::destroy);
        process.destroy();
        try {
            if (!process.waitFor(500, TimeUnit.MILLISECONDS)) {
                descendants.stream().filter(ProcessHandle::isAlive)
                        .forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                process.waitFor(2, TimeUnit.SECONDS);
            } else {
                descendants.stream().filter(ProcessHandle::isAlive)
                        .forEach(ProcessHandle::destroyForcibly);
            }
        } catch (InterruptedException e) {
            descendants.forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }

    private static void closeQuietly(AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception ignored) {
            // 清理阶段不覆盖原始异常。
        }
    }

    private static class StreamCollector implements Runnable {
        private final InputStream input;
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        private boolean truncated;
        private IOException readError;

        private StreamCollector(InputStream input) {
            this.input = input;
        }

        @Override
        public void run() {
            byte[] buffer = new byte[8192];
            try (InputStream in = input) {
                int length;
                while ((length = in.read(buffer)) != -1) {
                    int remaining = MAX_OUTPUT_BYTES - output.size();
                    int keep = Math.min(length, Math.max(remaining, 0));
                    if (keep > 0) {
                        output.write(buffer, 0, keep);
                    }
                    if (keep < length) {
                        truncated = true;
                    }
                    // 即使达到保存上限也继续读取，防止子进程因管道缓冲区写满而阻塞。
                }
            } catch (IOException e) {
                readError = e;
            }
        }

        private String getText() {
            String text = output.toString(StandardCharsets.UTF_8);
            return truncated ? text + System.lineSeparator() + "...[输出超过上限，后续内容已截断]" : text;
        }
    }

    public static class CommandResult {
        public final int exitCode;
        public final String stdout;
        public final String stderr;
        public final boolean stdoutTruncated;
        public final boolean stderrTruncated;

        public CommandResult(int exitCode, String stdout, String stderr,
                             boolean stdoutTruncated, boolean stderrTruncated) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
            this.stdoutTruncated = stdoutTruncated;
            this.stderrTruncated = stderrTruncated;
        }

        public boolean isSuccess() {
            return exitCode == 0;
        }

        public boolean isOutputTruncated() {
            return stdoutTruncated || stderrTruncated;
        }
    }
}
```

**实现边界说明：**

- `stdout` 和 `stderr` 必须并行消费，否则其中一个管道写满后可能导致 Git 子进程阻塞；
- 输出上限只限制内存保存量，读取线程仍会持续消费剩余字节；调用方必须检查 `isOutputTruncated()`，不能把截断输出当成完整结果；
- 超时和中断时会尝试终止子进程树，但在容器、权限隔离或特殊进程托管环境中，仍需结合操作系统进程管理机制验证；
- 该工具不应直接暴露给不可信调用方任意执行命令。对外服务应使用命令白名单和结构化参数，不要用字符串拼接 Shell 命令。

### GitAllCommitsFinder：提取所有提交信息（含不可达提交）

该工具只是在当前本地对象库中尽可能收集三类提交：引用可达提交、Reflog 记录的提交和仍然存在的不可达 Commit。它不能恢复已经被 GC 清理的对象，也不能保证找回其他克隆、远程服务端或未曾进入 Git 对象库的工作区文件。`fsck` 结果应视为尽力扫描，不应将其当作可靠备份。

```java
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class GitAllCommitsFinder {

    private final GitExecutor git;

    public GitAllCommitsFinder(GitExecutor git) {
        this.git = git;
    }

    public static void main(String[] args) {
        String repoPath = "."; // 替换为你的本地 Git 仓库路径
        GitExecutor executor = new GitExecutor(repoPath, 60);
        GitAllCommitsFinder finder = new GitAllCommitsFinder(executor);

        try {
            List<CommitInfo> commits = finder.findAllCommits();
            System.out.println("共找到提交数: " + commits.size());
            for (CommitInfo info : commits) {
                System.out.println("----------------------------------------");
                System.out.println("Hash   : " + info.hash);
                System.out.println("Date   : " + info.date);
                System.out.println("Subject: " + info.subject);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public List<CommitInfo> findAllCommits() throws IOException, InterruptedException {
        Set<String> commitHashes = new LinkedHashSet<>();

        // 1. 所有分支、标签、Stash 等可达提交
        GitExecutor.CommandResult revList = git.execute("rev-list", "--all");
        requireSuccess("rev-list --all", revList);
        collectLines(revList.stdout, commitHashes);

        // 2. 所有引用的 Reflog 中记录的提交哈希（不是只有当前 HEAD 的 Reflog）
        GitExecutor.CommandResult reflog = git.execute("reflog", "--all", "--format=%H");
        requireSuccess("reflog --all", reflog);
        collectLines(reflog.stdout, commitHashes);

        // 3. 悬空提交（不在任何引用和 reflog 中，但仍在对象库中）
        GitExecutor.CommandResult fsck = git.execute("fsck", "--full", "--unreachable", "--no-reflogs", "--no-progress");
        // fsck 的诊断和进度信息可能写入 stderr；合并两个输出流后再解析。
        if (!fsck.isSuccess() || fsck.isOutputTruncated()) {
            throw new IOException("git fsck 执行失败或输出不完整: exitCode=" + fsck.exitCode
                    + ", stdoutTruncated=" + fsck.stdoutTruncated
                    + ", stderrTruncated=" + fsck.stderrTruncated
                    + ", stderr=" + fsck.stderr);
        }
        String fsckOutput = fsck.stdout + System.lineSeparator() + fsck.stderr;
        for (String line : fsckOutput.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("unreachable commit ")) {
                String hash = trimmed.substring("unreachable commit ".length()).trim();
                if (!hash.isEmpty()) {
                    commitHashes.add(hash);
                }
            }
        }

        // 4. 分批查询每个提交的日期与提交主题（subject 行）
        List<CommitInfo> result = new ArrayList<>();
        if (commitHashes.isEmpty()) {
            return result;
        }

        List<String> hashList = new ArrayList<>(commitHashes);
        int batchSize = 200;
        String fieldSep = "\u001F"; // ASCII Unit Separator
        String recordSep = "\u001E"; // ASCII Record Separator

        for (int i = 0; i < hashList.size(); i += batchSize) {
            List<String> batch = hashList.subList(i, Math.min(i + batchSize, hashList.size()));
            List<String> args = new ArrayList<>();
            args.add("show");
            args.add("-s");
            args.add("--date=iso");
            args.add("--format=" + String.join("%x1f", "%H", "%ad", "%s") + "%x1e");
            args.addAll(batch);

            GitExecutor.CommandResult showRes = git.execute(args.toArray(new String[0]));
            requireSuccess("show commit metadata", showRes);
            if (!showRes.stdout.isEmpty()) {
                String[] records = showRes.stdout.split(recordSep);
                for (String rec : records) {
                    String cleanRec = rec.trim();
                    if (cleanRec.isEmpty()) {
                        continue;
                    }
                    String[] parts = cleanRec.split(fieldSep, 3);
                    String hash = parts.length > 0 ? parts[0].trim() : "";
                    String date = parts.length > 1 ? parts[1].trim() : "";
                    String subject = parts.length > 2 ? parts[2].trim() : "";
                    if (!hash.isEmpty()) {
                        result.add(new CommitInfo(hash, date, subject));
                    }
                }
            }
        }

        return result;
    }

    private void requireSuccess(String operation, GitExecutor.CommandResult result) throws IOException {
        if (!result.isSuccess() || result.isOutputTruncated()) {
            throw new IOException("Git 操作失败或输出不完整: " + operation + "，退出码=" + result.exitCode
                    + "，stdoutTruncated=" + result.stdoutTruncated
                    + "，stderr=" + result.stderr);
        }
    }

    private void collectLines(String output, Set<String> target) {
        if (output == null || output.isEmpty()) {
            return;
        }
        for (String line : output.split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                target.add(trimmed);
            }
        }
    }

    public static class CommitInfo {
        public final String hash;
        public final String date;
        public final String subject;

        public CommitInfo(String hash, String date, String subject) {
            this.hash = hash;
            this.date = date;
            this.subject = subject;
        }

        @Override
        public String toString() {
            return String.format("%s | %s | %s", hash, date, subject);
        }
    }
}
```

---

## 附录 C：校订参考与官方文档

以下资料用于核对命令的具体参数、边界行为和版本差异。实际使用时应以本机 `git --version` 对应版本的手册及托管平台策略为准。

### Git 官方手册

- [git-commit：提交内容与 pathspec](https://git-scm.com/docs/git-commit)
- [git-status：状态与 Porcelain 输出](https://git-scm.com/docs/git-status)
- [git-branch：分支与 `--show-current`](https://git-scm.com/docs/git-branch)
- [git-diff：双点/三点差异比较](https://git-scm.com/docs/git-diff)
- [git-merge：合并与 `--no-commit`](https://git-scm.com/docs/git-merge)
- [git-rebase：变基与冲突处理](https://git-scm.com/docs/git-rebase)
- [git-reset：重置模式与工作区风险](https://git-scm.com/docs/git-reset)
- [git-revert：反向提交与 Merge Commit 主线](https://git-scm.com/docs/git-revert)
- [git-pull：Fetch 后的整合策略](https://git-scm.com/docs/git-pull)
- [git-push：标签、强制推送与镜像推送](https://git-scm.com/docs/git-push)
- [git-fetch：远程获取、Refspec 与远程跟踪引用映射](https://git-scm.com/docs/git-fetch)
- [git-rev-list：遍历提交与对象列表](https://git-scm.com/docs/git-rev-list)
- [git-cat-file：读取对象类型、大小与内容](https://git-scm.com/docs/git-cat-file)
- [git-gc：对象库垃圾回收与整理](https://git-scm.com/docs/git-gc)
- [git-count-objects：统计对象库占用](https://git-scm.com/docs/git-count-objects)
- [gitignore：规则匹配与优先级](https://git-scm.com/docs/gitignore)
- [git-submodule：子模块更新行为](https://git-scm.com/docs/git-submodule)
- [git-reflog：引用移动日志](https://git-scm.com/docs/git-reflog)

### 敏感信息历史清理

- [git-filter-repo 官方项目与文档](https://github.com/newren/git-filter-repo)
- [GitHub Docs：从仓库中删除敏感数据](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/removing-sensitive-data-from-a-repository)

> 版本提示：Git 的默认行为、选项和平台保护策略可能随版本变化。涉及 `pull` 默认整合策略、SHA-256 仓库、Worktree 配置、SSH Commit 签名、Submodule、LFS 或历史重写时，先查看目标环境版本和组织规范，再执行生产操作。

