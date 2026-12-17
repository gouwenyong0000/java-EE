# Git 学习笔记｜原理、实操命令与团队工作流

**日常开发与故障排查手册**　[按命令查](#ch39) · [按报错查](#ch51) · [撤销改动](#ch37) · [抢救数据](#ch52) · [面试自测](#ch53)

<a id="tasks"></a>

## 按场景查找

| 主题 | 常见任务 | 操作与验证 |
| --- | --- | --- |
| [#对象模型](#ch3) | 暂存后又改了文件，想确认会提交哪一版 | [三版本实验](#s2-4) · [沿对象 ID 读取文件](#s3-7) |
| [#提交](#ch9) | 只提交部分改动，或补上遗漏文件 | [分块暂存](#s45-3) · [修正最近一次提交](#s9-3) |
| [#分支](#ch11) | 同步主干，选择合并、变基或挑选提交 | [对照提交图](#s14-5) · [同步主干](#ch36) |
| [#冲突](#ch47) | 判断 ours 和 theirs 分别是哪一版 | [核对索引阶段](#s12-4) · [选错版本后恢复](#s52-10) |
| [#远程协作](#ch21) | 推送被拒绝，判断是否出现分叉 | [查看两侧提交](#s48-1) · [检查推送租约](#s26-1) |
| [#回归排查](#ch20) | 找到引入故障的提交 | [按代码查历史](#s10-2) · [二分测试](#s20-2) |
| [#发布](#ch38) | 移植修复、核对发布版本 | [同步单个修复](#ch35) · [标签指错提交](#s52-13) |
| [#数据恢复](#ch52) | 提交、分支或文件消失 | [先判断恢复可能性](#s52-19) · [找回提交](#ch19) |
| [#敏感信息](#ch30) | 凭证进入仓库 | [仅暂存](#s52-2) · [已泄露，立即止损](#s30-3) |

> 示例使用 Git Bash。`<参数>` 需替换为实际值。备选命令分别使用。涉及覆盖或删除时，先核对分支、索引和工作区，未提交文件单独备份。

## 阅读导航

| 内容 | 章节 | 重点 |
| --- | --- | --- |
| [核心原理与仓库模型](#part-1) | 1–5 | 快照、对象复用、HEAD 与父提交 |
| [本地基础操作](#part-2) | 6–10 | 配置、忽略规则、分块提交、历史检索 |
| [分支与历史管理](#part-3) | 11–20 | 合并、变基、回退、恢复、二分定位 |
| [远程协作](#part-4) | 21–26 | 认证、上游分支、同步与推送 |
| [仓库治理](#part-5) | 27–30 | 钩子、多工作树、依赖、大文件与敏感数据 |
| [开发工作流](#part-6) | 31–38 | 从创建功能分支到发布 |
| [命令速查与风险](#part-7) | 39–42 | 选命令、查参数、确认影响范围 |
| [故障排查](#part-8) | 43–51 | 按报错或异常现象定位原因 |
| [事故恢复](#part-9) | 52 | 按丢失内容和共享范围选择恢复方式 |
| [面试题库](#part-10) | 53 | 原理问答与场景推演 |
| [附录](#part-11) | A–C | 检查清单、故障模板、Java 示例与手册 |

**相关笔记**　[常用 Git 命令清单](./★Git常用命令-阮一峰.md) 适合按命令查参数。[Git 命令与动图案例](./git命令+案例%5B动图%5D.md) 从克隆和查看状态开始，适合对照操作前后的变化。

---

<a id="part-1"></a>

## 第一部分：核心原理与仓库模型

[返回场景索引](#tasks) · [命令速查](#ch39) · [故障排查](#ch51)

**版本控制（Version Control）** 是记录和管理文件变更历史的机制。它让开发者能够比较版本差异、追溯修改来源、恢复历史版本，并在多人协作时整合各自的改动。

按版本库的组织方式，版本控制系统通常分为三类。

- **本地式（LVCS）**：版本历史保存在本机，适合个人管理文件，如 RCS。
- **集中式（CVCS）**：团队共享一个中央版本库，成员向中央库提交修改，如 SVN。
- **分布式（DVCS）**：每位开发者拥有独立的本地版本库，可在本地提交，再与其他仓库同步，如 Git。

<a id="ch1"></a>

### 1. 版本控制与 Git 的快照模型

<a id="s1-1"></a>

#### 1.1 集中式（CVCS）vs 分布式（DVCS）

**集中式（以 SVN 为例）**：开发者在本地修改文件，直接向中央版本库提交。

- **优点**：提交后团队即可获取新版本，管理员也便于统一管理访问权限。
- **缺点**：离线时可以编辑和查看本地改动，但无法向中央库提交或获取更新。中央库停机会影响整个团队。

**分布式（以 Git 为例）**：开发者先在本地版本库提交，再通过推送与团队共享。

- **优点**：离线也能提交、建分支和查看本地历史，可以先独立完成多次修改，再集中推送。
- **缺点**：完整克隆通常需要更多磁盘空间。本地与远端各自有新提交时，还需整合两边的改动，必要时解决冲突。

<a id="s1-2"></a>

#### 1.2 Git 如何记录版本

Git 是分布式版本控制系统。以 `OrderService.java` 为例，你可以一直用同一个文件名开发，每完成一项修改就提交一次。打开提交历史，就能看到这个文件是怎样一步步演变的。

```text
提交 A              提交 B              提交 C
计算订单总价 ──────→ 支持优惠券 ──────→ 修复折扣计算错误
```

在 C 版本中，你仍可以查看 A 版本的源码，也可以比较 B 和 C，找出修复折扣错误时改了哪几行。

每次普通的 `git commit` 都会根据暂存区记录一份**项目快照**。图中的 C 记录 B 为父提交，B 记录 A 为父提交。沿着这些关系，Git 就能从当前版本追溯到更早的版本。

| 要解决的问题 | Git 的做法 | 对应章节 |
| --- | --- | --- |
| 这次提交包含什么？ | 索引记录准备提交的项目状态，可以只暂存文件中的部分改动 | [第 2 章](#ch2) |
| 提交后如何还原文件？ | 从提交找到根目录树，再按路径找到文件内容。内容相同的对象可以复用 | [第 3 章](#ch3) |
| 怎样找到之前的版本？ | 分支名定位提交，提交中的父节点记录连接成历史 | [第 4 章](#ch4) |
| 数据保存在何处？ | Git 目录保存对象、引用、索引和配置等数据 | [第 5 章](#ch5) |

<a id="ch2"></a>

### 2. Git 的三个本地区域与远程仓库

工作区保存正在编辑的文件，暂存区（索引）记录准备提交的内容，本地仓库保存对象与历史。远程仓库是另一个用于共享提交的仓库。**提交发生在本地，推送才会更新远端。**

```text
工作区 ── add ──→ 暂存区（索引）── commit ──→ 本地仓库 ── push ──→ 远程仓库
```

<a id="s2-1"></a>

#### 2.1 提交范围

| 命令 | 提交内容 |
| --- | --- |
| `git commit` | 当前索引中的快照，保留未暂存的修改 |
| `git commit -a` | 已暂存内容，加上已跟踪文件的修改和删除，不自动加入未跟踪文件 |
| `git commit -- <path>` | 指定已跟踪路径的工作区版本，其他路径的暂存内容留待下次提交 |

用 `git add -p` 选好部分改动后，直接执行 `git commit`。追加 `-a` 或指定文件路径，可能把刻意排除的修改也提交进去。

<a id="s2-2"></a>

#### 2.2 差异与恢复

对已有提交、无冲突的文件，`git status --short` 第一列对应已暂存变化，第二列对应未暂存变化。

| 比较范围 | 查看差异 | 恢复到左侧版本 |
| --- | --- | --- |
| HEAD → 索引 | `git diff --cached` | `git restore --staged -- <file>`，保留工作区 |
| 索引 → 工作区 | `git diff` | `git restore -- <file>`，丢弃未暂存修改 |
| HEAD → 工作区 | `git diff HEAD` | `git restore --source=HEAD --staged --worktree -- <file>`，覆盖索引和工作区 |

**`git diff HEAD` 只显示净差异。** 如果工作区已改回 HEAD 版本，索引仍可能保留另一版。覆盖前分别检查前两行。

<a id="s2-3"></a>

#### 2.3 远程同步

`main` 是本地分支，`origin/main` 是本地记录的远端分支位置。`git fetch origin` 更新远程跟踪引用，通常不改变当前分支和工作区。

```bash
# 当前位于 main
git fetch origin
git rev-list --left-right --count HEAD...origin/main
```

输出依次为本地、远端各自独有的提交数。`0 3` 表示可用 `git merge --ff-only origin/main` 快进，`2 0` 表示本地领先两次提交，两列均非零表示已经分叉。合并与变基策略见[第 25 章](#ch25)。

<a id="s2-4"></a>

#### 2.4 三版本实验：提交的是哪一版？

在新的 `diff-lab` 仓库中，依次提交 A、暂存 B、编辑为 C。

```bash
git init -b main diff-lab && cd diff-lab
printf 'A\n' > note.txt
git add note.txt && git commit -m "记录 A"
printf 'B\n' > note.txt
git add note.txt
printf 'C\n' > note.txt
git status --short  # MM note.txt
```

以下操作均从同一状态出发，分别看 `note.txt` 的内容。

| 单独执行 | HEAD | 索引 | 工作区 |
| --- | --- | --- | --- |
| 初始状态 | A | B | C |
| `git commit -m "记录 B"` | B | B | C |
| `git restore --staged -- note.txt` | A | A | C |
| `git restore -- note.txt` | A | B | B |
| `git add note.txt` | A | C | C |

分别用 `git show HEAD:note.txt`、`git show :note.txt` 和 `cat note.txt` 核对三列。

<a id="ch3"></a>

### 3. Git 对象模型

**Git 对象模型**是 Git 在版本库中组织项目快照和提交历史的方式。Git 把不同类型的数据分别保存为对象，每个对象都有一个根据其类型和内容计算出的 **对象 ID**。对象之间通过这些 ID 建立联系。

<a id="s3-1"></a>

#### 3.1 对象模型总览

##### 3.1.1 四种核心对象及其关系

- **[Blob（文件内容）](#s3-2)**：保存文件的内容，不包含文件名和路径。
- **[Tree（目录）](#s3-3)**：记录目录中的文件和子目录，将名称与对应的对象关联起来。
- **[Commit（提交）](#s3-4)**：记录一次提交对应的项目快照、父提交、作者和提交说明等信息。
- **[Tag（附注标签）](#s3-5)**：为已有对象添加标签说明，通常用于标记某次发布。

以一个带附注标签的提交为例，箭头表示对象之间的引用关系。

```text
Tag 对象 → Commit
           ├── tree   → 根 Tree
           │            ├── README.md → Blob
           │            └── src/      → 子 Tree → Main.java → Blob
           └── parent → 父 Commit
```

**查文件**时，从 Commit 沿 `tree` 进入根目录，再按路径逐级找到 Blob。**查历史**时，沿 `parent` 回溯父提交。根提交没有父提交，合并提交有多个父提交。

Tag 是可选的。轻量标签直接引用目标对象，不会额外创建 Tag 对象。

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

对象头中的长度按**字节**计算。运行 `git rev-parse --show-object-format` 可以查看仓库的对象格式。SHA-1 和 SHA-256 的完整 ID 分别为 40 和 64 个十六进制字符。对象 ID 取决于压缩前的类型、长度和内容，打包不会改变 ID。

##### 3.1.3 哪些重要概念不是这四种对象

理解对象模型时，还要把对象与引用、暂存区区分开：

| 概念 | 是否属于四种核心对象 | 作用 |
| --- | --- | --- |
| **Index（暂存区索引）** | 否 | 记录下一次提交准备纳入的文件路径、模式和对象 ID；`git add` 会更新 Index。 |
| **HEAD** | 否 | 表示当前检出位置；通常是指向当前分支的符号引用，Detached HEAD 时直接指向某个 Commit。 |
| **Branch（分支引用）** | 否 | 指向某个 Commit 的可移动引用，例如 `refs/heads/main`。 |
| **Tag 引用** | 否 | 标签名对应的引用；轻量标签通常直接指向目标对象，附注标签引用则指向 Tag 对象。 |

记忆时可以这样区分：**对象负责保存数据，Index 负责准备下一次提交，引用负责找到对象。**

<a id="s3-2"></a>

#### 3.2 Blob：保存文件内容

Blob 保存文件内容。行尾转换和 clean 过滤器可能在暂存时改变字节，因此 Blob 与磁盘上的原文件不一定逐字节相同。

**设计原因：让相同内容跨路径复用。** 如果文件名也参与 Blob 的哈希计算，改名就会改变内容对象的 ID。Git 把名称放在 Tree 中，因此把 `a.txt` 改名为 `b.txt` 时，只要入库字节不变，新目录项就能引用原来的 Blob。相应地，仅凭 Blob ID 无法判断文件是改名还是复制。

用 `git show :note.txt` 查看索引所指的内容，用 `git ls-files --stage -- note.txt` 查看对应的模式和对象 ID。

**实验准备**。在一个没有 `object-lab` 子目录的位置开始，先按[第 7 章](#ch7)配置提交身份。第 3.2、3.3、3.4 节共用同一个 Git Bash 会话和同一个仓库，依次执行，保留变量。这里的 `hello world` 末尾带一个 LF，共 12 字节。

```bash
git init -b main object-lab && cd object-lab
: > test.txt
git hash-object -w test.txt
printf 'hello world\n' > test.txt
blob=$(git hash-object -w test.txt)
git cat-file -t "$blob"
git cat-file -s "$blob"
git cat-file -p "$blob"
```

**核对结果**。上面三条 `cat-file` 命令应依次显示 `blob`、`12` 和 `hello world`。此时 `git ls-files --stage` 仍无输出，因为 `hash-object -w` 只写对象，尚未把文件路径加入索引。

<a id="s3-3"></a>

#### 3.3 Tree：保存目录结构

> Git 不会跟踪空目录。需要保留目录结构时，可放置一个有意义的占位文件（常见命名为 `.gitkeep`，它只是社区约定，并非 Git 特性）。

Tree（目录树对象）描述一个目录下有哪些条目。每个 Tree 条目主要记录三类信息：

- **文件模式（mode）**：描述条目的类型和权限，例如 `100644` 普通非可执行文件、`040000` 子目录、`100755` 可执行文件、`120000` 符号链接、`160000` 子模块 gitlink；
- **对象 ID**：指向文件内容 Blob、子目录 Tree，或子模块所记录的 Commit；
- **名称**：文件名或子目录名。

用 `git ls-tree HEAD` 查看根目录时，可以看到四列。下例用短 ID 示意。

```text
模式    类型  对象 ID  名称
100644  blob  a1b2c3d  README.md
040000  tree  e4f5a6b  src
```

输出中的 `blob`、`tree` 等类型可由模式判断。Tree 条目实际编码的是**模式、名称和对象 ID**，无需另存一份类型字符串。普通文件的模式只区分是否可执行，不记录完整的 Unix 权限；符号链接的 Blob 保存目标路径。

**设计原因：让目录按层级复用。** 如果整个项目只用一张清单，修改一个文件也会改变整张清单。按目录分层后，修改 `src/app/Main.java` 的内容，只需沿 `app/ → src/ → 根目录` 更新对应的 Tree，未变化的 `docs/` 等子树可以直接复用。比较两个快照时，遇到相同的子树 ID 就能跳过整个目录。

`git update-index` 可以将文件路径、文件模式及 Blob 对象 ID 写入暂存区 Index；`git write-tree` 则把当前 Index 所描述的目录结构写成 Tree 对象。下面的 `--cacheinfo` 是底层演示用法，格式为 `mode,object-id,path`；日常开发通常使用 `git add`，不需要手动维护 Index。

```bash
# 依次提供文件模式、对象 ID 和路径
git update-index --add --cacheinfo "100644,$blob,test.txt"
git ls-files --stage
tree=$(git write-tree)
git cat-file -p "$tree"
```

两条查看命令应都列出 `test.txt`，且 Blob ID 一致。索引输出还包含阶段编号 `0`。若换成有多个文件和子目录的项目，目录树可能如下。

```text
root Tree
 ├── README.md  ──> Blob（文件内容）
 ├── src/       ──> Tree（子目录）
 │    └── Main.java ──> Blob（文件内容）
 └── pom.xml    ──> Blob（文件内容）
```

**理解重点：**Tree 可以理解为一个目录清单。它通过“名称 + 文件模式 + 对象 ID”描述目录中的内容，而不是把文件内容复制到 Tree 中。多个 Tree 可以引用同一个 Blob，也可以复用相同的子 Tree。

<a id="s3-4"></a>

#### 3.4 Commit：保存提交快照并连接提交历史

Commit（提交对象）是一次提交的入口。它不直接保存项目中的所有文件正文，而是记录本次提交对应的根 Tree，以及它与父提交之间的关系。

**设计原因：把项目状态与提交历史分开。** 根 Tree 记录这一版有哪些文件，父提交记录这一版从哪里演进而来。例如，撤销一次修改后，项目内容可能与更早的版本完全相同。此时可以复用早先的根 Tree，同时用新的 Commit 保留这次撤销的历史。多个父提交还能记录一次合并连接了哪些历史。

| 字段 | 保存内容 | 作用 |
| --- | --- | --- |
| `tree` | 根 Tree 的对象 ID | 指向本次提交的完整目录快照入口。 |
| `parent` | 父 Commit 的对象 ID，可有多个 | 连接提交历史；普通提交通常有一个父提交，合并提交通常有两个或更多父提交，首次提交没有父提交。 |
| `author` | 作者姓名、邮箱和作者时间 | 记录该变更的作者身份及作者时间；在 Cherry-pick、邮件补丁或 Amend 等场景中，作者与创建当前 Commit 的提交者可以不同。 |
| `committer` | 提交者姓名、邮箱和提交时间 | 记录创建该 Commit 对象的人及提交时间。 |
| 提交说明 | Commit Message | 描述本次提交的目的或变更。 |

```bash
# 先按第 7 章配置提交身份。首个提交没有父节点
first=$(git commit-tree "$tree" -m "first commit")
git cat-file -p "$first"

# 制作第二份快照，指定父节点
printf 'second line\n' >> test.txt
git add test.txt
next_tree=$(git write-tree)
second=$(git commit-tree "$next_tree" -p "$first" -m "second commit")

# commit-tree 只写对象。空的旧值要求 main 尚不存在，避免覆盖已有分支
git update-ref refs/heads/main "$second" ""
git log --oneline --parents
git status --short
```

**核对结果**。`git log --oneline --parents` 应显示两次提交，第二次提交旁列出第一次提交的短 ID。`git status --short` 应无输出。两个提交的 ID 会随身份和时间变化，重点检查它们的父子关系。

<a id="s3-5"></a>

#### 3.5 Tag：给对象添加标签

Git 中有两种常见标签：轻量标签（Lightweight Tag）和附注标签（Annotated Tag）。二者都能为版本起一个便于识别的名字，但底层结构不同。

**设计原因：让发布信息独立于提交。** 发布时，维护者可以给已经测试过的提交补充版本说明和签名，而无需修改该提交或改变其 ID。轻量标签只提供名称，附注标签则把发布信息保存在独立的 Tag 对象中。标签签名验证的是这份标记及其指向的对象 ID，提交本身是否签名需另行检查。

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

# 查看引用直接指向的对象类型。若要剥离附注标签，可用 git cat-file -t "v1.0.0-annotated^{}"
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

<a id="s3-6"></a>

#### 3.6 四种对象之间的关系

从 `HEAD` 沿 `main` 找到当前提交 C2。沿 `parent` 可以回到上一次提交 C1。比较两棵根树 T2 和 T1，注意 `README.md` 指向不同的 Blob，而两条 `src/` 连线汇合到同一个子树 TS。

```mermaid
flowchart TD
    H["HEAD"] --> M["main"] --> C2["Commit C2"]
    L["轻量标签"] --> C2
    A["附注标签引用"] --> T["Tag 对象"] --> C2
    C2 -->|parent| C1["Commit C1"]
    C2 -->|tree| T2["根 Tree T2"]
    C1 -->|tree| T1["根 Tree T1"]
    T2 -->|README.md| B2["Blob B2 · 新版"]
    T2 -->|src/| TS["子树 TS · 共享"]
    T1 -->|src/| TS
    T1 -->|README.md| B0["Blob B0 · 旧版"]
    TS -->|Main.java| B1["Blob B1"]
    style TS fill:#dcfce7,stroke:#15803d,color:#14532d
```

**读图要点**。沿 `parent` 查历史，沿 `tree` 查快照。分支和标签名是引用，附注标签另有独立的 Tag 对象。

<a id="s3-7"></a>

#### 3.7 查看对象与验证内容复用

**为什么暂存 B 后又写入 C，提交的仍是 B？** 回到[第 2.4 节](#s2-4)的 `note.txt`，`git add` 已将 B 对应的 Blob ID 写入索引。继续编辑只改变工作区，普通提交根据索引生成的 Tree 仍引用 B。

```text
git show HEAD:note.txt    Commit → 根 Tree → note.txt → Blob B
cat note.txt              工作区 → note.txt → C
```

`git cat-file -t <hash>` 查看对象类型（`blob`、`tree`、`commit` 或 `tag`），`git cat-file -p <hash>` 按类型展示内容。也可以直接传入 `HEAD`、树或文件的版本表达式。

**从提交读到文件**。在[第 3.4 节](#s3-4)的 `object-lab` 中执行以下只读命令。

```bash
git cat-file -t HEAD             # commit
git cat-file -p HEAD             # tree、parent、author、committer 和提交说明
git cat-file -t 'HEAD^{tree}'    # tree
git cat-file -p 'HEAD^{tree}'    # 根目录中的 test.txt 条目
git cat-file -t HEAD:test.txt    # blob
git cat-file -p HEAD:test.txt    # 当前版本有两行
git show HEAD^:test.txt          # 父提交中的版本只有第一行
git diff HEAD^ HEAD -- test.txt  # 仅新增 second line
```

**改名不改内容**。假设两次提交之间只把根目录的 `a.txt` 改为 `b.txt`，且入库字节保持不变。

```text
改名前    C1 → T1 → a.txt → B1
改名后    C2 → T2 → b.txt → B1
```

文件名属于 Tree，改名后目录条目改变，根 Tree 的 ID 随之改变。新提交 C2 指向 T2，父提交是 C1。两条路径仍指向同一个 Blob B1，因为 Blob 不包含文件名、路径或权限。

在符合上述条件的仓库中，用以下命令核对前后两个版本。前两行输出的 Blob ID 相同，后两行输出的根 Tree ID 不同。

```bash
git rev-parse HEAD^:a.txt HEAD:b.txt
git rev-parse 'HEAD~1^{tree}' 'HEAD^{tree}'
```

**日常命令与底层操作**

| 日常操作 | 底层发生的变化 | 实验中的对应命令 |
| --- | --- | --- |
| 暂存普通文件 | 写入或复用 Blob，再更新索引条目 | `hash-object -w`、`update-index` |
| 从索引构建快照 | 写入或复用各级 Tree，得到根 Tree ID | `write-tree` |
| 创建提交 | 记录根 Tree、父提交、身份、时间和说明 | `commit-tree` |
| 让分支指向新提交 | 更新分支引用，后续可通过分支名找到该提交 | `update-ref` |

普通的 `git commit` 会完成后三步。实验中先构造了两次提交，最后才一次性创建分支引用。

<a id="s3-8"></a>

#### 3.8 快照复用与增量压缩

[第 3.6 节](#s3-6)中，第二次提交只修改了 `README.md`。新的根 Tree 引用新版 README 的 Blob，同时继续引用原来的 `src/` 子树。两个版本各有完整的目录入口，未变的内容只需保存一份。

两个提交的差异可以通过比较它们的根 Tree 得到。子树 ID 相同就表示该目录的已记录内容一致。子模块条目只记录目标提交的 ID，Git LFS 文件通常只在 Git 中存放指针，实际内容需要从相应的仓库或服务获取。
打包时，Git 可以将相似对象中的一个表示为相对于另一个对象的差量（delta）。读取时会还原出原对象。这个存储优化不改变提交的快照语义。

用下面的命令检查已有的包文件。输出中带深度和基对象 ID 的行表示增量存储。压缩基对象与提交的父节点属于不同关系，新仓库可能还没有包文件。

```bash
for idx in "$(git rev-parse --git-path objects/pack)"/*.idx; do
    [ -f "$idx" ] || continue
    git verify-pack -v "$idx" | head -n 12
done
```

<a id="ch4"></a>

### 4. 分支、HEAD 与提交图

**提交图记录历史，分支给某个提交起名，HEAD 标明当前检出的位置。** 分支名可以移动，已经写入的提交及其父子关系保持不变。读图时先定位 HEAD，再沿父节点回溯。

<a id="s4-1"></a>

#### 4.1 分支本质

提交通过 `parent` 指向更早的提交，组成**有向无环图（DAG）**。分支名只记录某个提交的位置。从分支末端沿父节点回溯，能访问到的提交构成这条分支的历史。

```text
A ── B ── C      main
      \
       D ── E    feature
```

图中从左向右表示演进顺序。`main` 指向 C，`feature` 指向 E，两者共享 A 和 B。执行 `git log main..feature` 可查看仅从 feature 可达的 D、E。创建分支只需增加引用，切换分支则可能更新大量文件。

<a id="s4-2"></a>

#### 4.2 HEAD 指针

`HEAD` 表示当前检出位置。通常情况下，`HEAD` 指向当前分支，当前分支再指向一个 Commit：

```text
HEAD ──> main ──> Commit C
```

切换到 `feature` 后，`HEAD` 改为指向 `feature`，两个分支本身仍分别指向 C 和 E。执行 `git log` 默认从 HEAD 开始遍历，遇到合并提交会沿多个父节点继续。`git log --first-parent` 只沿第一父链查看。

**初始状态**。刚运行 `git init -b main` 时，HEAD 已指向 `refs/heads/main`，但该分支尚无提交。此时 `git symbolic-ref --short HEAD` 可以显示 `main`，而 `git log` 还没有历史可读。

<a id="s4-3"></a>

#### 4.3 分离 HEAD（Detached HEAD，游离态）

##### 4.3.1 什么是游离态

游离态（Detached HEAD）是指 `HEAD` 不再指向某个分支名称，而是直接指向一个具体的 Commit：

沿用[第 4.1 节](#s4-1)的图，从 main 执行 `git switch --detach B`（将 B 替换为实际提交 ID）后，HEAD 直接指向 B，main 仍指向 C，feature 仍指向 E。

##### 4.3.2 如何进入游离态

以下写法任选其一。切换前先检查 `git status`，妥善保存未提交的修改。

```bash
git switch --detach <commit>     # 复现历史问题
git switch --detach origin/main  # 测试最近一次抓取到的远端版本
git switch --detach v1.0.0       # 检查发布版本
```

若只想查看文件内容，可直接用 `git show <commit>:<path>`，无需切换工作区。

##### 4.3.3 游离态下能否修改和提交

可以。假设从 B 进入游离态，编辑并暂存文件后创建了新提交 X。

```text
A ── B ── C      main
     ├── D ── E  feature
     └── X       HEAD（直接指向 X）
```

X 的父提交是 B，main 和 feature 都没有移动。若此时切回 main，且没有其他引用能到达 X，就无法再通过这两个分支找到它。只要对象仍在，就可以凭记录下来的 ID 或本地 Reflog 找回。过期和垃圾回收可能使恢复失效。

##### 4.3.4 如何安全保留游离态提交

还停留在 X 时，用 `git switch -c rescue-branch` 创建并切换到新分支。此时 `HEAD → rescue-branch → X`，原有分支不受影响。

若要继续保持游离态，用 `git branch rescue-branch` 即可。两种方式任选其一。分支只能保住已经提交的内容，工作区里尚未提交的修改仍需另行保存。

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

**判断当前位置**。`git branch --show-current` 输出分支名时，新提交通常推进该分支。游离态下输出为空，新提交只推进 HEAD。切走前用 `git switch -c <name>` 保留成果。

<a id="s4-4"></a>

#### 4.4 分支指针与 HEAD 的移动对比

| 操作 | 主要影响 |
| --- | --- |
| `git commit` | 创建 Commit，并推进当前分支引用；Detached HEAD 下仅推进 HEAD |
| `git switch <branch>` | 让 HEAD 指向目标分支，按需更新索引和工作区。可兼容的本地修改可能保留，存在覆盖风险时通常拒绝切换 |
| `git switch --detach <commit>` | HEAD 直接指向指定 Commit |
| `git branch -f <branch> <commit>` | 强制更新指定分支，通常不能移动已在任一工作树中检出的分支 |
| `git reset <commit>` | 移动当前分支引用（正常附着状态下）并按模式更新暂存区/工作区 |
| `git merge` | 将另一段历史合入当前分支，必要时创建 Merge Commit |
| `git rebase` | 将需要重放的提交应用到新基底。若分支已经基于目标历史，可能无需重写 |

<a id="s4-5"></a>

#### 4.5 用 `^` 选择父提交，用 `~` 沿第一父链回溯

沿用[第 4.1 节](#s4-1)的分叉历史。假设在 main 上合并 feature，生成合并提交 M，当前 `HEAD` 就在 M。M 的第一父提交是合并前 main 的 C，第二父提交是合入的 E。

```text
A ── B ── C ───── M    main ← HEAD
      \          /
       D ────── E      feature
```

| 表达式 | 查找路径 | 结果 |
| --- | --- | --- |
| `HEAD^`、`HEAD^1`、`HEAD~`、`HEAD~1` | M → 第一个父提交 | C |
| `HEAD^2` | M → 第二个父提交 | E |
| `HEAD~2` | M → C → B | B |
| `HEAD^2~1` | M → E → D | D |

**先看父节点，再写表达式**。数字紧跟 `^` 时选择第几个父节点，紧跟 `~` 时表示沿第一父链走几步。若 HEAD 是只有一个父节点的普通提交，`HEAD^2` 就无法解析。以下命令只读历史，不会移动 HEAD。

```bash
git show -s --format="%h %p %s" HEAD
git log --graph --oneline --decorate -n 10
# 仅在具有上图父子关系的合并提交上核对
git rev-parse --short 'HEAD^2'
git rev-parse --short 'HEAD~2'
git rev-parse --short 'HEAD^2~1'
```

<a id="ch5"></a>

### 5. Git 常见内部目录

按用途看，仓库数据分为三组。`objects` 保存对象，`refs` 和 `HEAD` 帮助定位对象，`index` 与配置文件记录工作状态和规则。第 5.3 节用只读命令将三者与实际仓库对应起来。

<a id="s5-1"></a>

#### 5.1 先定位实际的 Git 目录

普通仓库的 `.git` 通常是目录，关联工作树和子模块中的 `.git` 也可能是指向实际目录的文本文件。在[第 3 章](#ch3)的 `object-lab` 中运行以下命令即可核对。

```bash
git rev-parse --show-toplevel   # 工作区根目录
git rev-parse --git-dir         # 当前工作树使用的 Git 目录
git rev-parse --git-common-dir  # 多个工作树共享的 Git 目录
git rev-parse --git-path index  # 当前索引的路径
git rev-parse --git-path objects
```

普通单工作树仓库中，两个 Git 目录通常相同。关联工作树各有自己的 HEAD、索引和工作目录，共享对象库和大部分引用。

<a id="s5-2"></a>

#### 5.2 按用途查找数据

下表以常规文件存储布局为例。某些文件会在首次使用后才出现。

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

引用可能集中在 `packed-refs` 中，或使用其他存储后端。不要仅根据某个文件是否存在来判断分支是否存在。优先通过 Git 命令查看数据。

<a id="s5-3"></a>

#### 5.3 从分支名查到文件内容

在 `object-lab` 中依次执行以下命令，把本篇的概念串起来。

```bash
git symbolic-ref --short HEAD  # main
git rev-parse main             # 分支指向的提交 ID
git rev-parse 'main^{tree}'    # 该提交的根 Tree ID
git ls-tree main -- test.txt   # 文件模式、对象类型、Blob ID 和文件名
git show main:test.txt         # 读取该 Blob 的内容
```

最后应读到 `hello world` 和 `second line` 两行。即使继续编辑工作区的 `test.txt`，只要 main 仍指向这次提交，这条读取命令的结果就不会变化。

---

<a id="part-2"></a>

## 第二部分：本地基础操作

[返回场景索引](#tasks) · [命令速查](#ch39) · [故障排查](#ch51)

本地开发通常从获取仓库开始，再确定提交身份和跟踪范围。提交前看差异，提交后查历史。已有项目可直接从[文件状态](#ch9)开始。

<a id="ch6"></a>

### 6. 创建仓库与克隆项目

**先看项目是否已有版本库。** 手头只有源文件，用 `init` 建立历史；需要接续已有项目的提交、分支和标签，用 `clone`。两种方式选其一。

<a id="s6-1"></a>

#### 6.1 初始化仓库

已有项目在根目录执行 `git init -b main`。其他场景按需选择。

- `git init` 使用默认初始分支名，`git init <project-name>` 同时创建目录。
- `git config --global init.defaultBranch main` 设置以后新建仓库的默认分支，不会重命名已有分支。
- `git init --bare project.git` 创建没有工作区的裸仓库，适合作为共享端点。

<a id="s6-2"></a>

#### 6.2 克隆远程仓库

`git clone <url> [<directory>]` 下载可访问的历史并检出初始分支。`-o <name>` 可替换默认远程名 `origin`。已有远程项目时直接克隆即可。

```bash
# 同一项目的不同地址写法，任选一种
git clone https://example.com/team/repo.git
git clone git`example.com:team/repo.git
git clone ssh://git`example.com/team/repo.git
git clone /opt/git/project.git
```

本地路径也可写成 `file:///opt/git/project.git`。浅克隆、部分克隆和稀疏检出的区别见[第 29.3 节](#s29-3)。

> **协议安全性**：SSH 适合使用密钥认证的协作场景；HTTPS 可使用托管平台支持的 Token、OAuth 或凭证管理器；`git://` 协议本身不提供加密和用户认证，不应在不可信网络中传输私有仓库数据。`ftp://`、`rsync://` 等并非现代 Git 日常协作的通用内置传输方式，若环境中能使用，通常依赖额外 remote helper，不建议作为通用示例。

<a id="ch7"></a>

### 7. Git 配置

Git 从多个位置读取配置。先确定设置应影响所有项目、单个仓库还是一次调用，再选择写入范围。遇到配置不生效时，先查实际值和来源。

<a id="s7-1"></a>

#### 7.1 配置级别

| 级别 | 命令参数 | 配置文件位置 | 作用范围 |
| --- | --- | --- | --- |
| 系统级 | `--system` | 系统 Git 配置文件（Linux 常见 `/etc/gitconfig`；Windows 路径随安装方式而异） | 当前系统所有用户 |
| 全局级 | `--global` | 用户主目录 `~/.gitconfig` | 当前用户的所有仓库 |
| 仓库级 | `--local`（默认仓库内） | 当前仓库的 Git 配置文件；Worktree 仓库可能还存在 worktree 专属配置 | 当前仓库 |
| 工作树级 | `--worktree` | 启用 `extensions.worktreeConfig` 后使用各工作树的 `config.worktree` | 未启用时等同于 `--local` |
| 命令级 | `git -c key=value …` | 无需改写配置文件 | 本次调用 |

对常见单值选项，后读取的值覆盖先读取的值，表中从上到下优先级递增。多值项可用 `git config --show-scope --show-origin --get-all <key>` 查看。

<a id="s7-2"></a>

#### 7.2 提交身份与仓库级覆盖

`user.name` 和 `user.email` 决定默认提交署名。访问远端使用 SSH 密钥或 HTTPS 凭证。多个项目身份不同时，可将常用身份设为全局值，再在例外仓库覆盖。

```bash
git config --global user.name "Your Name"
git config --global user.email "you@example.com"

# 当前仓库单独配置（会覆盖全局配置）
git config user.name "Project Name"
git config user.email "project@example.com"
```

> **配置优先级**：通常为 system → global → local → worktree → command（命令行 `-c`）；后面的更具体配置可覆盖前面的值。Worktree 配置需启用 `extensions.worktreeConfig` 后才可使用。

<a id="s7-3"></a>

#### 7.3 查看和编辑配置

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

<a id="s7-4"></a>

#### 7.4 代理配置

```bash
# Git 的 http.proxy 同时用于 HTTP 和 HTTPS。下方设置与取消按需选用
git config --global http.proxy http://127.0.0.1:10808

# 取消全局代理
git config --global --unset http.proxy
```

<a id="s7-5"></a>

#### 7.5 换行符与跨平台协作

Windows 常用 CRLF（`\r\n`），Linux 和 macOS 常用 LF（`\n`）。团队在 `.gitattributes` 中明确文本类型和检出行尾，个人再按需设置 `core.autocrlf`。

对没有显式属性覆盖、适用自动转换的文本文件，`git config --global core.autocrlf <值>` 有三种选择。

- `true`：暂存时将 CRLF 规范化为 LF，检出时转换为 CRLF。
- `input`：暂存时规范化为 LF，检出时不做反向转换。
- `false`：关闭该配置项的自动转换。路径自身的属性仍可能触发转换。

整份文件都显示改动时，先检查 `git ls-files --eol -- <file>` 和 `git check-attr -a -- <file>`。已有文件可能需要单独规范化。

当 `.gitattributes` 行尾规则发生变化，需要按新规则重新规范化已跟踪文件时，可先检查差异，再执行：

```bash
# 记录当前已有改动。真正的规范化差异要在重新暂存之后检查
git status
git diff --stat

# 按当前属性规则重新规范化已跟踪文件并更新暂存区
git add --renormalize .
```

执行后应检查 `git diff --cached`，确认没有把不相关文件或二进制文件误纳入提交。

<a id="s7-6"></a>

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

<a id="s7-7"></a>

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

在 `~/.gitconfig-work` 设置公司姓名和邮箱。`includeIf` 控制提交署名，SSH 别名控制认证。远程 URL 也要使用对应别名，例如 `git@gitlab-work:group/repo.git`。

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

<a id="s7-8"></a>

#### 7.8 用 `.gitattributes` 统一仓库规则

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

<a id="ch8"></a>

### 8. 忽略规则与已跟踪文件

`.gitignore` 决定未跟踪路径是否默认出现在状态列表和暂存候选中。排查时先确认路径是否已被跟踪，再判断哪条规则匹配。已跟踪的文件按[第 8.4 节](#s8-4)处理。

<a id="s8-1"></a>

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

<a id="s8-2"></a>

#### 8.2 匹配范围与规则优先级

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
     # 忽略所有日志
     *.log
     # 但保留 important.log
     !important.log
     ```

   * **父目录被忽略的限制**：如果某个父目录已经被整目录忽略（如 `build/`），Git 在扫描时会直接跳过该目录，导致内部写 `!build/keep.jar` **无法生效**。必须改写为仅忽略内部文件（如 `build/*` 再配合 `!build/keep.jar`）。
4. **规则作用域与优先级（从高到低）**：
   1. 命令行显式提供的排除规则（仅支持这些规则的命令）；
   2. 各级 `.gitignore`：同一层级中后出现的匹配规则优先；越靠近目标文件的子目录 `.gitignore`，可以覆盖父目录 `.gitignore` 的规则；
   3. `.git/info/exclude`（仅当前仓库生效，不提交）；
   4. 全局忽略文件（通过 `core.excludesFile` 配置，适合存放个人操作系统或 IDE 规则）。

   **注意**：已经被 Git 跟踪的文件不受 `.gitignore` 影响；如果某个父目录整体被排除，通常不能只靠对子文件写 `!` 规则重新纳入，因为 Git 不会继续遍历被排除的目录。

<a id="s8-3"></a>

#### 8.3 多项目仓库实战模板（Java + 前端通用）

```gitignore
# Java / Maven / Gradle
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

# 前端 (Node / Vite / Webpack)
node_modules/
dist/
.next/
.nuxt/
*.local

# IDE 与编辑器
.idea/
*.iml
*.iws
*.ipr
.vscode/
.classpath
.project
.settings/

# 日志、环境变量与系统文件
*.log
*.tmp
*.bak
*.swp
.env
!.env.example
.DS_Store
Thumbs.db
```

<a id="s8-4"></a>

#### 8.4 忽略规则未生效

先区分文件已被跟踪，还是规则没有匹配。

```bash
git ls-files -- application.log
git check-ignore -v --no-index -- application.log
```

第一条有输出说明路径在索引中。第二条忽略索引状态，显示匹配的规则及来源；以 `!` 开头的规则表示例外。

若决定停止跟踪，先把规则写入 `.gitignore`，再执行以下操作。目录可用 `git rm -r --cached -- target/`。

```bash
git rm --cached -- application.log
git add .gitignore
git diff --cached --stat
git commit -m "chore: stop tracking application log"
```

本机工作区保留文件，提交会从新快照中删除该路径。其他协作者更新时可能失去原来受跟踪的文件，重要配置先备份。

<a id="ch9"></a>

### 9. 文件状态、暂存与提交

一次提交可以只包含某个文件的一部分。先看状态，再选择要暂存的改动，最后检查将要提交的差异。

```text
status → diff → add -p → diff --cached → commit
```

<a id="s9-1"></a>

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

<a id="s9-2"></a>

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

<a id="s9-3"></a>

#### 9.3 提交

普通提交使用整个索引。已分块暂存时，先复核 `git diff --cached`，再执行 `git commit` 或 `git commit -m "<message>"`。

| 意图 | 命令 | 影响 |
| --- | --- | --- |
| 写说明时查看暂存差异 | `git commit -v` | 在编辑器中附上差异供参考 |
| 只提交指定文件 | `git commit --only -m "<message>" -- <file>` | 使用工作区版本，其他暂存项保留 |
| 一并提交已跟踪文件的修改和删除 | `git commit -am "<message>"` | 可能包含原本没打算提交的编辑 |
| 更正上次说明 | `git commit --amend -m "<message>"` | 已暂存内容也会进入替代提交 |
| 补交漏改文件 | `git add -- <file>` 后执行 `git commit --amend --no-edit` | 沿用原说明，合并当前暂存内容 |

`--amend` 替换分支末端的提交，保留原父节点。`-C HEAD` 可复用原说明和作者信息。若他人已依赖原提交，优先另建修正提交。

<a id="s9-4"></a>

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

<a id="s9-5"></a>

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

<a id="ch10"></a>

### 10. 从差异定位到历史提交

排查行为变化时，先用 `diff` 确认具体改动，再用 `log -S` 找字符串出现次数变化的提交，或用 `log -G` 找补丁行匹配正则的提交。最后用 `show` 核对完整上下文。

<a id="s10-1"></a>

#### 10.1 diff：比较不同区域

| 命令 | 比较内容 |
| --- | --- |
| `git diff` | 工作区 vs 暂存区（已暂存的修改此处看不到） |
| `git diff --cached` / `git diff --staged` | 暂存区 vs `HEAD`（上一次提交） |
| `git diff HEAD` | HEAD 到工作区的净变化，通常不显示未跟踪文件。中间暂存的变化可能被后续编辑抵消 |
| `git diff A B` 或 `git diff A..B` | 从 A 的快照到 B 的快照；`git log A..B` 则列出 B 可达而 A 不可达的提交 |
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

<a id="s10-2"></a>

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
| `%ar` / `%ad` | 作者相对时间 / 作者日期。提交者日期用 `%cd` |
| `%s` | 提交说明（Subject） |

<a id="s10-3"></a>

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

# 只查第 10 至 30 行，忽略空白差异，并尝试追溯跨文件复制的代码
git blame -w -C -L 10,30 -- src/OrderService.java

# 显示指定文件每一行是谁在哪个 commit 修改的
git blame <file>
```

---

<a id="part-3"></a>

## 第三部分：分支与提交历史管理

[返回场景索引](#tasks) · [命令速查](#ch39) · [故障排查](#ch51)

**先确定要改变什么。** 分支操作改变检出位置或引用；历史整合决定哪些改动进入当前分支；撤销与恢复则取决于是否要保留现有提交。

- 保留两侧历史用 [Merge](#ch12)，重放个人提交用 [Rebase](#ch13)，只移植指定改动用 [Cherry-pick](#ch14)。
- 调整本地提交位置看 [Reset](#ch15)，抵消共享提交看 [Revert](#ch16)，暂时搁置未提交修改看 [Stash](#ch17)。
- 给版本命名用 [Tag](#ch18)，找回旧位置看 [Reflog](#ch19)，定位回归提交用 [Bisect](#ch20)。

<a id="ch11"></a>

### 11. 分支与上游关系

本地分支指向一条开发线的末端提交。上游是为该分支配置的默认比较和整合对象，常见形式为 `origin/main`。两者可以指向不同提交，也可以不设置上游。

<a id="s11-1"></a>

#### 11.1 查看分支

```bash
# 列出所有本地分支（星号 * 标出当前分支）
git branch

# 查看所有分支及各自最后一次提交
git branch -v

# 列出本地的远程跟踪分支。直接查询服务器可用 git ls-remote --heads origin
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

<a id="s11-2"></a>

#### 11.2 创建、切换、重命名和删除

假设 main 停在 C，尚无 feature 分支。对照每一行的 HEAD 和分支位置，就能看出哪条命令移动了哪个引用。

| 操作 | HEAD 指向 | main | feature |
| --- | --- | --- | --- |
| 初始状态 | main | C | 尚未创建 |
| `git branch feature` | main | C | C |
| `git switch feature` | feature | C | C |
| 编辑、暂存并提交 D | feature | C | D |
| `git switch main` | main | C | D |

D 的父提交是 C。最后切回 main 后，D 仍由 feature 引用。前两步也可合写为 `git switch -c feature`。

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

# -d 要求分支已合入其上游，未设上游时检查 HEAD。先确认目标主干包含所需提交
git branch -d <branch-name>

# 强制删除本地分支（丢弃未合并分支时使用）
git branch -D <branch-name>

# 强制将指定分支指针指向某 commit（谨慎使用）
git branch -f <branch-name> <commit-hash>
```

删除分支只是删除指向该 commit 的指针，不会立刻删除提交对象本身，在日志或 Reflog 中仍可找到之前的 commit 记录。

<a id="s11-3"></a>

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

<a id="s11-4"></a>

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

<a id="ch12"></a>

### 12. Merge：合并分支

<a id="s12-1"></a>

#### 12.1 基本原理与三种情形

合并把来源分支的历史整合到**当前分支**。先看双方的祖先关系，再决定是否需要创建提交。

- **已包含**。当前提交沿父节点可以到达来源提交，无需更新。
- **可快进**。当前提交是来源提交的祖先，通常只需移动当前分支。若需要显式记录合入节点，可用 `--no-ff`。
- **已分叉**。两侧各有新提交。常规三方合并基于共同祖先和两侧快照计算结果，成功后产生合并提交；`--ff-only` 会拒绝这种合并。

例如将 feature 合入 main，先切到接收改动的 main。比较结果中左列数 main 独有提交，右列数 feature 独有提交。

```bash
git switch main
git rev-list --left-right --count main...feature
# 确认来源和目标后合并
git merge feature
```

<a id="s12-2"></a>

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

<a id="s12-3"></a>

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

<a id="s12-4"></a>

#### 12.4 冲突时的 Index 阶段与 ours / theirs

发生内容冲突时，Index 中可能为同一路径保留多个暂存阶段（stage）：

| 阶段 | 含义 | 常见角色（普通 Merge） |
| --- | --- | --- |
| Stage 1 | 共同祖先版本 | Merge Base |
| Stage 2 | 当前分支版本 | ours / `HEAD` |
| Stage 3 | 被合并分支版本 | theirs |

并非每个冲突都有三个阶段。例如双方新增同一路径时通常没有阶段 1，一方删除时可能缺少阶段 2 或 3。先查实际存在的条目，再读取对应内容。

```bash
# 列出冲突文件及 Index 中的各阶段对象
git ls-files -u

# 查看冲突文件的共同祖先、ours、theirs 版本
git show :1:<file>
git show :2:<file>
git show :3:<file>
```

> 变基时，`ours` 指新基底及已成功重放的提交，`theirs` 指正在重放的提交。先看阶段 2 和 3 的实际内容，再决定保留哪一侧。

解决冲突后应检查完整文件、运行测试，再执行 `git add <file>` 和对应操作的 `--continue`；不要仅因冲突标记消失就认为结果正确。

<a id="ch13"></a>

### 13. Rebase：变基

<a id="s13-1"></a>

#### 13.1 基本原理

变基把当前分支需要保留的提交依次重放到新基底。父提交改变后，重放得到的提交 ID 也会改变。若已是最新状态，Git 可能无需重写。默认不会复原原有合并结构，需重建分支拓扑时可评估 `--rebase-merges`。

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

<a id="s13-2"></a>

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

<a id="s13-3"></a>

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

<a id="s13-4"></a>

#### 13.4 逐个解决变基冲突

Rebase 会逐个重放提交，因此多个提交都可能各自触发冲突。开始 Rebase 前应尽量保持工作区干净；每次遇到冲突时：

```bash
# 1. 手动解决冲突
# 2. 暂存修改（注意：不要执行 git commit，除非处于 edit 暂停态）
git add <resolved-files>

# 3. 继续重放下一个提交
git rebase --continue
```

`git rebase --skip` 会跳过当前提交的全部变更。只有确认这些变更不再需要时才使用。若要取消整次变基，执行 `git rebase --abort`。

<a id="s13-5"></a>

#### 13.5 个人历史与共享历史

**先判断谁依赖这些提交。** 在个人分支上执行 `git rebase origin/main`，改变的是当前分支的历史。若其他人已基于旧提交开发，重写后他们仍持有原来的提交 ID，后续整合可能出现重复变更。

- **尚未共享**。可在评审前变基、合并零碎提交并重新测试。
- **团队共用**。保留已发布的历史，用新提交修正。确需迁移时先协调所有使用者。
- **受保护的主干与发布分支**。按平台规则走评审和 CI。需要保留合入节点时选 Merge Commit；希望每项功能只留一条记录时选 Squash；希望逐条保留变更且主线线性时可选 Rebase and merge。后两种通常不会保留原提交拓扑。

**示例：首次推送个人功能分支**

```bash
# 1. 在个人功能分支开发
git switch feature/order

# 2. 获取远程主干最新状态
git fetch origin

# 3. 将个人功能分支的提交变基到最新主干之上
git rebase origin/main

# 若暂停在冲突处，按第 13.4 节处理，待变基结束后再推送

# 5. 运行测试并推送个人功能分支
git push -u origin feature/order

```

若分支已经推送且变基替换了远端历史，先核对差异和协作权限，再按[第 26.1 节](#s26-1)判断能否使用显式租约。

<a id="ch14"></a>

### 14. Cherry-pick：挑选提交

<a id="s14-1"></a>

#### 14.1 基本原理与用法

`cherry-pick` 提取指定提交相对于父提交的变化，在当前分支应用，默认创建新提交。来源分支保持原位。

例如维护分支只需要修复 C，选择 C 只会带来它相对 B 的改动。如果修复依赖 B 新增的接口，还要补齐依赖并测试。

```text
main      A ── B ── C
release   A ── D ── C′
```

```bash
# 将单个提交应用到当前分支
git cherry-pick <commitHash>

# 将指定分支的最新一次提交应用到当前分支
git cherry-pick <branch-name>

# 一次应用多个不连续提交
git cherry-pick <HashA> <HashB> <HashC>

# 应用连续范围：A 之后（不含 A）到 B（含 B），要求 A 早于 B
git cherry-pick A..B

# 在线性历史中包含 A 到 B，要求 A 有父提交。存在合并时范围还可能包含侧支提交
git cherry-pick A^..B
```

<a id="s14-2"></a>

#### 14.2 挑选提交时的常用参数

| 参数 | 作用 |
| --- | --- |
| `-e`, `--edit` | 打开外部编辑器修改提交信息 |
| `-n`, `--no-commit` | 只更新工作区和暂存区，不自动生成新提交 |
| `-x` | 无冲突移植时追加来源提交 ID，例如 `git cherry-pick -x <sha>` |
| `-s`, `--signoff` | 添加 Signed-off-by 署名行。使用密钥签名需用 `-S` |
| `-m parent-number`, `--mainline parent-number` | 挑选 Merge Commit 时必须指定主线父分支编号（从 `1` 开始，通常 `1` 是接收合并的主分支，`2` 是被合并的来源分支） |

```bash
git cherry-pick -m 1 <mergeCommitHash>
```

<a id="s14-3"></a>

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

<a id="s14-4"></a>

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

<a id="s14-5"></a>

#### 14.5 Merge vs Rebase vs Cherry-pick 拓扑图解对比

以下三种方案均从同一个分叉点出发，线条从旧提交延伸到新提交。带撇号的是重放后产生的新提交。

```text
初始       A──B──M1          main
               └──C1──C2     feature

合并       A──B──M1────M     main，M 有两个父提交
               └──C1──C2┘    feature

变基       A──B──M1──C1'──C2'   feature，main 仍在 M1

挑选       A──B──M1──C2'     main
               └──C1──C2     feature
```

* **Merge** 在 main 执行 `git merge feature`。图中双方均有新提交，无法快进。
* **Rebase**：将 `feature` 上的 `C1`、`C2` 在 `M1` 之后重放为新哈希 `C1'`、`C2'`，历史呈一条直线。
* **Cherry-pick** 在 main 执行 `git cherry-pick C2`，只应用 C2 相对 C1 的改动。若依赖 C1 的代码，须处理冲突或补齐依赖并测试。

<a id="ch15"></a>

### 15. Reset：重置指针与文件状态

<a id="s15-1"></a>

#### 15.1 核心原理

`reset` 有两种用法。**指定提交**时移动当前分支，游离态下直接移动 HEAD；**指定路径**时只更新索引，不移动分支。选择前先区分是撤回一次提交，还是取消某个文件的暂存。

<a id="s15-2"></a>

#### 15.2 三种重置模式

| 模式 | 索引 | 工作区 | 适用场景 |
| --- | --- | --- | --- |
| `--soft` | 保留 | 保留 | 重组尚未共享的提交，继续使用原暂存内容 |
| `--mixed`（默认） | 重置到目标 | 保留 | 重新划分暂存范围。只存在索引里的版本可能丢失 |
| `--hard` | 重置到目标 | 已跟踪内容恢复到目标 | 确认放弃修改。阻碍检出的未跟踪路径也可能被覆盖或删除 |

**例子**。假设最近一次普通提交尚未共享，索引和工作区都干净。现在要把这次提交拆成两次，保留工作区、重新选择暂存内容即可。

```bash
git status --short
git log -2 --oneline
# 确认分支和提交后执行
git reset --mixed HEAD~1
git add -p
git diff --cached
```

新文件可能变回未跟踪状态，可单独执行 `git add -- <file>`。提交第一组改动后，再暂存并提交剩余部分。

其他模式中，`--merge` 和 `--keep` 都会检查部分本地修改，触发条件不同。涉及未提交数据时先备份；要退出正在进行的合并，优先使用 `git merge --abort`。

<a id="s15-3"></a>

#### 15.3 路径模式：只重置指定索引条目

当传入文件名（或 `-p` 交互模式）时，`git reset` 不会移动分支指针，而是用 `HEAD`（或指定提交）中的文件版本覆盖暂存区：

```bash
git reset HEAD <file>

# 新版等价推荐命令
git restore --staged <file>
```

<a id="s15-4"></a>

#### 15.4 Reset 后还能恢复吗？

`git reset` 移动当前分支指针后，被移出当前分支历史的 Commit 通常不会立即从对象库删除；在 Reflog 或其他引用仍能找到它、且对象尚未被 GC 清理时，可以先创建救援分支再恢复。执行前 Git 通常会把原分支尖端记录到 `ORIG_HEAD`，可用于短时间内的回退参考，但后续操作可能覆盖它，不能把它当作长期备份。

```bash
# 检查最近的引用移动记录
git reflog

# 若确认要保留旧提交，先建立救援引用
git branch rescue-before-reset <old-sha>
```

工作区中从未 `add` 的普通修改、未跟踪文件或被忽略文件，并不会因为出现在磁盘上就自动进入 Git 对象库；一旦被 `reset --hard` 覆盖或被 `git clean` 删除，Git 通常无法恢复，应依赖 IDE 本地历史、文件系统快照或备份。

<a id="ch16"></a>

### 16. Revert：反向提交

<a id="s16-1"></a>

#### 16.1 基本原理

`revert` 用一次新提交抵消已有提交引入的变化。原来的提交仍在历史中，后续提交也会保留，因此适合共享分支。

```text
原历史     A ── B ── C
撤销 B 后  A ── B ── C ── R（抵消 B 的变化）
```

如果 C 又修改了 B 涉及的代码，生成 R 时可能需要解决冲突。撤销合并提交还需选择主线父节点，见[第 52.7 节](#s52-7)。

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

<a id="s16-2"></a>

#### 16.2 `git revert` vs `git reset` 对比

| 特性 | `git revert` | `git reset` |
| --- | --- | --- |
| 本质 | 默认新增抵消指定变更的提交 | 提交模式移动当前分支或游离 HEAD，路径模式仅更新索引 |
| 工作区影响 | 可能冲突，需要验证抵消后的行为 | 由模式决定，详见[第 15 章](#ch15) |
| 推荐用途 | 撤销已共享的错误变更 | 整理本地提交或取消暂存 |
| 推送条件 | 仍须通过快进检查和分支保护 | 若远端分支尖端已不在本地新历史中，普通推送通常被拒绝 |

例如远端已有 A → B，本地退回 A 后再快进拉取会重新得到 B。要让团队保留 B 的记录并撤销其效果，可从 B 创建修复分支，执行 `git revert B`（将 B 换成提交 ID），测试后走评审流程。撤销方案对照表见[第 51.1 节](#s51-1)。

<a id="s16-3"></a>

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

<a id="ch17"></a>

### 17. Stash：暂存工作现场

Stash 将尚未提交的修改保存为本地记录，便于临时切换任务。默认保存已跟踪文件的工作区和索引变化。`-u` 还包含未跟踪文件，`-a` 进一步包含忽略文件，可能把本地密钥一起写入对象库。

**先选恢复方式**

- `apply` 应用修改并保留记录，适合需要核对结果的场景。加 `--index` 可尝试恢复原来的暂存状态。
- `pop` 应用成功后删除记录，发生冲突时通常保留记录。
- `branch` 从保存现场时的基底创建分支，再应用修改，适合原分支已经大幅变化的情况。

**实践：先恢复，再确认是否删除**

```bash
git stash push -u -m "wip: 订单页"
git stash list
# 完成其他任务并切回后，重新确认记录编号
git stash list
git stash show -p 'stash@{0}'
git stash apply --index 'stash@{0}'
git status
```

`stash@{0}` 表示最近一条记录，新增或删除记录会改变编号。确认恢复完整后再用 `git stash drop 'stash@{0}'` 删除对应记录。`git stash clear` 会移除所有记录。

若基底变化导致冲突，可在干净的工作区改用 `git stash branch recover-work 'stash@{0}'`。成功应用指定的 stash 引用后，该记录会被删除。

<a id="ch18"></a>

### 18. Tag：标签管理

标签为某个对象提供稳定名称，通常指向一次提交。分支会随新提交前移，标签不会自动移动。仅需名称可用轻量标签；需要发布说明、标签者或签名时用附注标签。

<a id="s18-1"></a>

#### 18.1 轻量标签 vs 附注标签

| 类型 | 创建命令 | 特点 |
| --- | --- | --- |
| 轻量标签（Lightweight） | `git tag v1.0.0` | 只是一个指向特定 Commit 的引用 |
| 附注标签（Annotated） | `git tag -a v1.0.0 -m "说明"` | 存储在 Git 数据库中的完整对象，包含创建人、时间、说明等信息（推荐用于发版） |

<a id="s18-2"></a>

#### 18.2 核对、发布与维护标签

发布标签分为本地创建和远端共享两步。先确认版本对应的提交 ID，再推送指定标签。

```bash
git tag -l 'v1.*'
git tag -a v1.0.1 -m "修复登录超时" <commit-hash>
git show v1.0.1
git rev-parse 'v1.0.1^{}'
# 确认与获批提交一致后推送
git push origin refs/tags/v1.0.1
```

- 基于该版本修复问题，用 `git switch -c release-fix v1.0.1`。旧写法为 `git checkout -b release-fix v1.0.1`。
- `git push origin --tags` 会尝试推送所有本地标签。仅发布一个版本时明确指定标签名。
- `git tag -d <tag>` 只删除本地引用。删除远端标签需单独执行 `git push origin --delete refs/tags/<tag>`。已发布的版本先按[第 52.13 节](#s52-13)评估影响。

<a id="ch19"></a>

### 19. 从引用日志和对象库找回提交

先查 `reflog` 找旧位置，再用 `git show` 核对内容，确认后立即创建救援分支。日志没有线索时才扫描不可达对象。恢复期间避免主动清理对象。

<a id="s19-1"></a>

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

<a id="s19-2"></a>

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

<a id="s19-3"></a>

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
LC_ALL=C git fsck --full --no-reflogs --unreachable \
| awk '$2 == "commit" {print $3}'
```

<a id="s19-4"></a>

#### 19.4 查看不可达 Commit 的提交说明

```bash
git show -s --format="%H | %ci | %s" <commit-sha>
```

批量查看（Linux / Git Bash）：

```bash
LC_ALL=C git fsck --full --no-reflogs --unreachable \
| awk '$2 == "commit" {print $3}' \
| while read sha; do
    git show -s --format="%H | %ci | %s" "$sha"
done
```

<a id="s19-5"></a>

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

<a id="s19-6"></a>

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

<a id="ch20"></a>

### 20. Bisect：二分定位 Bug 引入提交

<a id="s20-1"></a>

#### 20.1 原理

`git bisect` 在已知正常与异常的提交之间选取测试点，逐步缩小范围。测试应稳定复现同一个问题。若故障反复出现又消失，要先缩小到一次明确的回归区间。

<a id="s20-2"></a>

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

# 在 git bisect reset 之前查看或导出本次二分记录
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

<a id="part-4"></a>

## 第四部分：远程仓库与协作

[返回场景索引](#tasks) · [命令速查](#ch39) · [故障排查](#ch51)

**远程协作有三个方向。** 获取更新后，可以先检查再整合。推送则由本地向远端提出更新请求。

```text
远端 main ── fetch ──→ 本地 origin/main ── merge 或 rebase ──→ 当前分支
本地 main ── push ──→ 远端 main
```

[Pull](#ch25) 将获取和整合连在一起。遇到分叉时，先用 [Fetch](#ch24) 看清两边独有的提交。

<a id="ch21"></a>

### 21. 远程名、跟踪引用与上游

以本地 `feature/order` 跟踪 `origin/feature/order` 为例。

```text
origin                   远程名，关联获取和推送地址
origin/feature/order     本地记录的远端位置
feature/order            当前开发分支
```

上游是分支配置的默认比较与整合对象，也可以是本地分支。`git branch -vv` 显示跟踪关系和本地已知的领先、落后数。要了解服务器的当前状态，先执行 `git fetch origin`。

<a id="ch22"></a>

### 22. SSH 身份认证

公钥登记在托管平台，私钥留在本机。SSH 身份决定能否访问仓库，提交的作者姓名和邮箱由 Git 配置决定。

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

<a id="ch23"></a>

### 23. 管理远程名称与地址

远程名是本地配置的别名，关联获取和推送地址。换协议只需修改地址，增加第二个协作仓库才需要新增别名。移除本地关联不会删除服务器上的仓库。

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

**示例：将 origin 从 HTTPS 切换到 SSH**。先确认对应账号已配置 SSH 公钥。

```bash
git remote -v                                      # 查看当前远程地址

# 修改 origin 的默认地址。若单独配置了 pushurl，另用 set-url --push 修改并用 remote -v 核对
git remote set-url origin git@github.com:user/repo.git
git remote -v                                      # 验证地址
ssh -T git@github.com                              # 单独验证 SSH 认证
```

<a id="ch24"></a>

### 24. Fetch：更新本地的远程跟踪引用

常规抓取只更新对象和相关引用，便于在整合前审查变更。`git branch -r` 查看本地记录，`git ls-remote --heads origin` 直接查询服务器。

```bash
# 按 origin 的 fetch 映射获取更新。通常更新远程跟踪引用，保留当前分支和工作区
git fetch origin

# 显式只获取 master；目标 ref 可能由 remote.origin.fetch 映射到 origin/master，具体以配置为准
git fetch origin master

# 明确更新远程跟踪引用的写法
git fetch origin master:refs/remotes/origin/master

# 取回更新并清理本地已失效的远程跟踪分支（远程已删除的分支）
git fetch --prune origin
```

**抓取后先看差异**。假设当前分支需要整合 `origin/main`，用 `git log --left-right --oneline HEAD...origin/main` 查看两侧独有的提交。只有远端领先时可执行 `git merge --ff-only origin/main`，分叉后按[第 36 章](#ch36)选择策略。

**首次参与另一条开发线**。用 `git branch -r` 查看远程跟踪分支。若本地还没有 dev，可用 `git switch -c dev --track origin/dev` 创建并切换，旧写法为 `git checkout -b dev origin/dev`。

<a id="ch25"></a>

### 25. Pull：获取并整合

`git pull` 先获取更新，再把选定的历史整合到**当前分支**。例如在 `feature/order` 上执行 `git pull origin main`，整合目标仍是 `feature/order`。只想更新本地的远端记录时用 `fetch`。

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
# git config --global pull.rebase true
# git config --global pull.rebase false
```

按团队约定选择一种策略。若拉取行为与预期不同，用 `git config --show-origin --get-regexp "^pull[.]"` 查明配置来源，再检查本地和上游各自独有的提交。

**手动建立追踪关系**：

```bash
git branch --set-upstream-to=origin/next master

# 首次推送时也可通过 -u 自动建立上游跟踪关系
git push -u origin master
```

<a id="ch26"></a>

### 26. Push：推送本地更新

推送会发送远端缺少的对象，并请求更新指定引用。先确认三个要素：推到哪个仓库、从哪个本地版本出发、更新远端哪个分支。

```text
git push origin feature/order:review/order
         远程名   本地来源     : 远端目标
```

同名分支可省略冒号和目标名。下列写法按需选择，删除分支与发布标签是独立操作。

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

<a id="s26-1"></a>

#### 26.1 推送模式与强制推送

未指定推送映射时，Git 会考虑远程配置和 `push.default`。常见默认值 `simple` 在集中协作场景会检查上游与本地分支是否同名。目标不明确时显式写出 `git push origin HEAD:refs/heads/<branch>`。

**普通推送被拒绝时先查分叉**。若双方都有应保留的提交，先整合。只有确认可以替换远端历史时才考虑租约推送。

- 隐式租约通常依据本地远程跟踪引用。后台抓取可能在你审查前刷新该值。
- 显式租约指定已核对的远端提交 ID。如果远端发生变化，推送会被拒绝。此时重新检查新增提交，避免直接用最新 ID 重试。

```bash
# 常见形式：根据本地远程跟踪引用做租约检查
git push --force-with-lease origin <branch>

# 先查询远端当前分支 SHA，并将其记录为 <expected-remote-sha>
git ls-remote origin refs/heads/<branch>

# 更明确的形式：只有远端目标分支仍指向该 SHA 才允许更新
git push --force-with-lease=refs/heads/<branch>:<expected-remote-sha> origin HEAD:refs/heads/<branch>
```

<a id="s26-2"></a>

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

<a id="part-5"></a>

## 第五部分：工程化能力与仓库治理

[返回场景索引](#tasks) · [命令速查](#ch39) · [故障排查](#ch51)

工程实践按问题选择工具。提交前反馈用 [Hooks](#ch27)，并行任务用 [Worktree](#ch28)，依赖和体积问题看[第 29 章](#ch29)。发生凭证泄露时直接跳到[紧急止损](#s30-3)。

<a id="ch27"></a>

### 27. Git Hooks 与自动化校验

Git 在特定操作前后调用钩子脚本。默认目录可用 `git rev-parse --git-path hooks` 定位；若配置了 `core.hooksPath`，以配置路径为准。客户端钩子通常需要在克隆后另行安装。

| 常见钩子 | 触发时机 | 典型用途 |
| --- | --- | --- |
| `pre-commit` | 执行 `git commit` 生成提交前 | 代码格式化检查（ESLint / Prettier / Checkstyle）、单元测试、拦截敏感信息 |
| `commit-msg` | 编辑提交信息完成后 | 校验 Commit Message 是否符合 Conventional Commits 规范（如 `commitlint`） |
| `pre-push` | 执行 `git push` 推送到远程前 | 运行完整测试套件，防止破坏远程构建 |
| `pre-receive` | 服务端接收一组待更新引用前 | 在服务端统一拒绝不合规提交或检查策略 |
| `update` | 服务端更新每一个引用前 | 对单个分支/标签引用执行权限或策略检查 |
| `post-receive` | 服务端引用更新成功后 | 触发部署、通知或审计记录 |

> 本地可用 Husky、lint-staged 或 pre-commit 统一安装检查。部分钩子能被 `--no-verify` 跳过。需要强制执行的规则放到服务端或受保护分支要求通过的 CI 中。

<a id="ch28"></a>

### 28. Git Worktree：多工作树并行开发

Worktree 让同一仓库拥有多个工作目录。它们共享对象库，各自维护 HEAD、索引和工作区。因此可以保留当前目录的编辑状态，同时在另一个目录中修复线上问题。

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

<a id="ch29"></a>

### 29. 子模块、大文件与大仓库

依赖另一个仓库的固定版本用子模块，频繁变化的大型二进制文件可用 LFS。克隆过慢时，先区分是历史太深、对象太多，还是工作区文件过多。

<a id="s29-1"></a>

#### 29.1 Submodule（子模块）

子模块让父仓库依赖另一个仓库的指定版本。`.gitmodules` 记录路径、地址等信息，父仓库的目录条目记录具体提交 ID。团队通常按这个 ID 还原环境，升级依赖时才选择新版本。

**使用已有依赖**。首次克隆时用 `git clone --recurse-submodules <repo-url>`。已经克隆的项目在父仓库运行以下命令。

```bash
git submodule update --init --recursive
git submodule status
```

**添加或升级依赖**。首次引入用 `git submodule add <repo-url> libs/common`，检查并提交 `.gitmodules` 和子模块路径。已有子模块需要升级时，先查看指针变化再提交。

```bash
git submodule update --remote -- libs/common
git diff --submodule=log -- libs/common
# 测试通过后记录新版本
git add -- libs/common
git commit -m "chore: update common submodule"
```

<a id="s29-2"></a>

#### 29.2 Git LFS（大文件存储）

Git LFS 在 Git 历史里保存指针文件，实际内容由 LFS 服务存储。适合视频、模型权重等大文件。协作者和 CI 都需要具备相应工具和下载权限。

```bash
# 初始化 LFS（每台机器执行一次）
git lfs install

# 追踪指定后缀的大文件（会写入 .gitattributes）
git lfs track "*.psd"
git lfs track "*.onnx"
git add .gitattributes
# 将规则和对应文件一并提交。仅设置 track 不会迁移已有提交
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

<a id="s29-3"></a>

#### 29.3 浅克隆、部分克隆与稀疏检出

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

<a id="s29-4"></a>

#### 29.4 修改子模块源码后，为什么要分别提交两个仓库

```text
父仓库提交 → gitlink（模式 160000）→ 子模块提交 ID
```

子模块有独立历史。先在子模块提交并推送，再回父仓库暂存子模块路径并提交新的引用。顺序颠倒时，协作者可能拿到父仓库记录的 ID，却下载不到对应提交。

`git submodule update --init --recursive` 按父仓库记录还原依赖；`git submodule update --remote` 跟随配置的远端分支，只有确认升级依赖时才使用。

<a id="ch30"></a>

### 30. Git 仓库维护、瘦身与历史敏感信息清理

**发现凭证泄露时，先吊销或轮换，再查访问记录和影响范围。** 直接看[第 30.3 节](#s30-3)。删除文件或改写历史都不能让旧凭证失效，也无法收回已经复制的数据。

- **仓库瘦身**。先按[第 30.1 节](#s30-1)定位大对象，确认是否需要迁移历史。
- **敏感内容清理**。根据数据能否撤销、组织要求和平台限制决定是否重写。需要清理时，按第 30.4–30.8 节核对涉及的路径、引用、协作者和远端副本。

<a id="s30-1"></a>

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

<a id="s30-2"></a>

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

<a id="s30-3"></a>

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

<a id="s30-4"></a>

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

<a id="s30-5"></a>

#### 30.5 使用 git-filter-repo 重写历史

`git filter-repo` 通常比早期的 `git filter-branch` 更适合做大范围历史重写。它不是 Git 内置命令，需单独安装。处理敏感数据时，建议使用至少支持 `--sensitive-data-removal` 的版本（当前 GitHub 指南要求 `git-filter-repo` 2.47 或更高版本）；该模式会抓取全部 refs，并记录首次变更提交、受影响的引用及可能孤立的 LFS 对象。注意：此抓取步骤可能覆盖清理副本中的本地独有引用，因此应使用全新克隆或确认没有任何未推送工作；`--no-fetch` 可避免抓取，但可能遗漏其他 refs 中的敏感内容。

**影响范围**。受影响的提交和后续提交会更换 ID，签名可能失效或被移除。重写前记录受影响的分支、标签、评审、构建和发布依赖。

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

<a id="s30-6"></a>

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

<a id="s30-7"></a>

#### 30.7 将清理后的历史同步到远程

历史重写会改变受影响提交及其后续提交的 Commit SHA。它不是普通的增量提交，而是一次需要协调的仓库历史变更。

建议执行顺序：

1. 确认清理副本中的分支、标签和其他引用均已检查；
2. 冻结其他人的推送，避免新的提交覆盖或重新引入旧历史；
3. 检查仓库分支保护规则，必要时由管理员在变更窗口临时调整；
4. 按托管平台支持的方式同步重写后的全部目标引用；
5. 重新开启保护规则，并确认远程历史已经更新。

先保存并核对远端引用清单，下面列出不同范围的操作供选择。

```bash
# 与重写前保存并审核过的远端 ID 对照。远端发生变化时先停止并调查
git ls-remote origin refs/heads/main
# 仅示范已获批准的单分支替换。下列命令默认注释，按方案选择，切勿依次运行
# git push --force-with-lease=refs/heads/main:<approved-old-id> origin refs/heads/main:refs/heads/main
# 以下为范围更大的替代操作，仅供核对团队迁移方案
# git push --force --all origin
# git push --force --tags origin
# git push --mirror origin
```

需要注意：

- `--force` 会覆盖远端引用，可能丢失他人的新提交；只有在冻结推送、确认目标和获得授权后才能使用。
- `--force-with-lease` 会检查远端引用是否仍处于预期状态，能降低误覆盖他人新提交的风险，但它不会自动清理所有分支、标签、Pull Request 引用或平台缓存；它仍属于强制更新机制。
- `--all` 更新的是本地分支，不代表覆盖所有远程引用；`--tags` 处理标签。`--mirror` 会镜像 `refs/` 下的全部引用，可能强制更新远端引用，也可能删除本地不存在的远端引用；它比 `--all` / `--tags` 影响范围大得多，只能在专用镜像副本、冻结推送、核对引用清单和平台限制后使用。
- 不同托管平台可能有只读引用、Pull Request 内部引用和分支保护限制，不能将普通分支推送成功等同于平台上的所有副本都已清理。

**重要：不要在不清楚远端变化的情况下盲目执行 `git push --force`。** 历史清理需要的是受控覆盖，而不是无条件覆盖。

<a id="s30-8"></a>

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

<a id="s30-9"></a>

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

<a id="s30-10"></a>

#### 30.10 相关官方文档

- [GitHub Docs：Removing sensitive data from a repository](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/removing-sensitive-data-from-a-repository)
- [git-filter-repo 官方项目与文档](https://github.com/newren/git-filter-repo)
- [Git 官方文档：git-revert](https://git-scm.com/docs/git-revert)
- [Git 官方文档：git-push](https://git-scm.com/docs/git-push)

---

<a id="part-6"></a>

## 第六部分：常用开发工作流

[返回场景索引](#tasks) · [命令速查](#ch39) · [故障排查](#ch51)

以订单功能为例，首次加入项目先看[第 32 章](#ch32)，已有本地分支从[第 31 章](#ch31)开始。

```text
建立功能分支 → 分批提交 → 同步主干 → 推送评审 → 合入 → 标记发布版本
```

下文分别展示以 main 为主干和以 dev 为集成分支的做法。按团队分支模型选择对应示例。

<a id="ch31"></a>

### 31. 日常开发：修改、提交、推送

适用于已配置上游的个人分支。提交前确认暂存范围，测试通过后再推送。

```bash
git status -sb
git diff
git add -p -- <file>
git diff --cached
git diff --cached --check
git commit -m "fix: correct discount calculation"
git push
```

新文件先用 `git add -- <file>` 加入索引。`--check` 只检查差异中的空白错误和冲突标记，业务行为仍需测试。

<a id="ch32"></a>

### 32. 首次参与远程项目

下面从 `origin/main` 创建订单分支，首次推送时再把上游设为同名功能分支。

```bash
git clone <url> order-service
cd order-service
git switch --no-track -c feature/order origin/main
# 完成修改、暂存、提交和测试后再推送
git push -u origin feature/order
git branch -vv
```

<a id="ch33"></a>

### 33. 功能分支管理策略与团队协作

`main` 通常承担集成或发布职责。使用独立集成分支的团队可将功能先合入 `dev`。`feature/*`、`bugfix/*` 和 `hotfix/*` 分别标识功能、普通修复和紧急修复。

下图以 dev 为集成分支。先看功能开发和紧急修复分别从哪里分出、合回哪里，再选择适合团队的协作方式。

<a id="s33-1"></a>

#### 33.1 功能开发与紧急修复

**功能开发**。从 dev 的 B 创建订单分支，两次提交后合回 dev，得到 M。

```text
dev             B ───────────── M
                 ╲             ╱
feature/order     F1 ─────── F2
```

**紧急修复**。从 main 的发布点 A 创建 `hotfix/login`。同一个修复 H 要进入两个分支，既修复线上版本，也让下一版保留修复。

```mermaid
flowchart LR
    A["main · A · v1.0.0"] --> R["main · R · v1.0.1"]
    A -->|创建修复分支| H["hotfix/login · H"]
    H -->|合入 main| R
    H -->|同步到 dev| S["dev · S"]
    M["dev · M"] --> S
```

箭头从旧提交指向新提交。R 的父提交是 A 和 H，S 的父提交是 M 和 H。

<a id="s33-2"></a>

#### 33.2 主流团队协作模型对比

| 协作模型 | 分支结构 | 适用场景 | 优缺点 |
| --- | --- | --- | --- |
| **Git Flow** | 常见为 `main` + `develop`（或 `dev`）+ `feature/*` + `release/*` + `hotfix/*` | 有明确版本号和发布周期、需维护多版本的产品 | 流程严谨；分支较多、集成与合并成本更高 |
| **GitHub Flow** | `main` + 短期功能/修复分支（通过 PR 合并并按策略发布） | 持续交付的 Web 服务、SaaS 应用 | 简单高效、强依赖自动化测试与 Code Review |
| **Trunk-Based（主干开发）** | 所有人高频向 `main` 提交小改动（配合特性开关 Feature Flag） | 敏捷迭代、CI/CD 高度成熟的团队 | 几乎无长周期合并冲突；对测试覆盖率要求极高 |

**实践：从 dev 开发并合回**。以下假设 dev 已跟踪远端同名分支，维护者可以直接合入。受保护分支通过 PR 或 MR 走评审流程。

```bash
git switch dev && git pull --ff-only
git switch -c feature/order
# 完成开发、提交和测试后，切回集成分支
git switch dev && git pull --ff-only
git merge --no-ff feature/order
# 确认集成测试通过后发布更新
git push origin dev
```

确认推送成功且功能分支已合入后，可用 `git branch -d feature/order` 删除本地分支。

<a id="s33-3"></a>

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

<a id="ch34"></a>

### 34. 临时切换任务：Stash 工作现场

短暂切换可用 `stash`，需要两个目录同时开发时用[第 28 章](#ch28)的 `worktree`。以下假设两个分支都已存在，且没有其他未处理的 stash 操作。

```bash
git stash push -u -m "wip: order page"
git stash list
# 确认新增记录后再切换
git switch hotfix/login
# 修复、提交并确认工作区干净后切回
git switch feature/order
git stash apply --index 'stash@{0}'
git status
```

核实修改与暂存状态均已恢复后，再删除对应记录。若中途另存过现场，先用 `git stash list` 重新确认编号。

<a id="ch35"></a>

### 35. 将单个修复同步到维护分支

只需移植一个修复时，先核对它是否依赖前序提交。`-x` 便于在维护分支追溯原提交。

```bash
git log -5 --oneline main
git show <fix-sha>
git switch dev
git cherry-pick -x <fix-sha>
```

即使没有冲突，也要在目标分支运行原问题的回归测试。

<a id="ch36"></a>

### 36. 同步主干更新

先区分**更新本地 main**和**让当前功能分支跟上 main**。前者通常只需快进，后者要根据历史是否共享选择合并或变基。下面的命令只获取并比较，不会整合。

```bash
git fetch origin
git log --left-right --graph --oneline HEAD...origin/main
```

- **本地 main 只落后**。使用 `git merge --ff-only origin/main`。
- **个人分支有未共享提交**。可用 `git rebase origin/main` 重放，保留线性历史。
- **多人共用的分支**。需要保留两侧提交时用 `git merge origin/main`，测试后按团队流程推送。

<a id="ch37"></a>

### 37. 撤销操作：先确定要保留什么

先运行 `git status --short`、`git diff` 和 `git diff --cached`。若操作已经造成数据丢失，直接看[恢复范围](#s52-19)。若合并或变基尚未结束，先看[冲突处理](#ch47)。

**文件尚未提交**

- 取消暂存，保留编辑。用 `git restore --staged -- <file>` 将索引恢复到 HEAD 版本。首次提交前没有 HEAD，新增文件可用 `git rm --cached -- <file>` 移出索引。
- 保留暂存内容，丢弃之后的编辑。用 `git restore -- <file>` 从索引覆盖工作区，未暂存的修改会丢失。
- 保留本机文件，以后停止跟踪。按[忽略规则排查](#s8-4)更新索引和 `.gitignore`，并提交这次变化。

**已经产生提交**

| 希望保留的内容 | 选择 | 边界 |
| --- | --- | --- |
| 保留父提交，只修正最近一次本地提交 | [`git commit --amend`](#s9-3) | 已暂存的内容也会进入替代提交 |
| 撤回最后一次本地提交，保留索引和工作区 | [`git reset --soft HEAD~1`](#s15-2) | 需有父提交，索引仍可能含其他暂存改动 |
| 保留工作区，重新安排暂存范围 | [`git reset --mixed HEAD~1`](#s15-2) | 仅在索引中的版本可能丢失 |
| 保留共享历史，抵消错误变更 | [`git revert <sha>`](#ch16) | 合并提交须[先确认父节点](#s52-7) |

**提交到了错误分支**。先给正确的提交建立引用，再决定是否调整原分支。已有目标分支和新建目标分支的处理不同，见[第 52.1 节](#s52-1)。确认要同时覆盖索引和工作区时，先查[高风险操作](#s42-1)。

<a id="ch38"></a>

### 38. 发布版本工作流

先从发布记录确认已通过评审与测试的提交 ID。下例假设该提交已在远端发布分支上，只需创建并推送标签。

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

# 4. 将标签指向的提交与获批 ID 比对，确认一致后再推送
git rev-parse "v1.0.0^{}"
git push origin v1.0.0
```

发布标签应指向**实际经过测试和发布的 Commit**；如发现标签指错，不要静默移动已被外部系统使用的标签，应按版本管理规范发布新标签或协调更正。

> 交互式可视化练习推荐：[Learn Git Branching](https://learngitbranching.js.org/)，可在网页中直观练习 `merge`、`rebase`、`cherry-pick`、`reset`、`revert`、`HEAD^`/`HEAD~` 与交互式 `rebase -i`。

---

<a id="part-7"></a>

## 第七部分：命令速查与风险控制

[返回场景索引](#tasks) · [命令速查](#ch39) · [故障排查](#ch51)

查具体参数用[命令总表](#ch39)，分辨相似写法看[概念对照](#ch41)。操作可能覆盖文件或改写共享历史时，先查[风险清单](#ch42)。

<a id="ch39"></a>

### 39. 高频命令总表

点击命令名查看参数和示例。撤销前先区分工作区、索引和已提交历史，选择依据见[第 37 章](#ch37)。

| 分类 | 命令 | 用途 |
| --- | --- | --- |
| 仓库 | [`git init`](#s6-1) | 初始化仓库 |
| 仓库 | [`git clone`](#s6-2) | 克隆远程仓库 |
| 配置 | [`git config`](#ch7) | 配置用户信息、代理、换行符、别名等 |
| 状态 | [`git status`](#s9-1) | 查看工作区和暂存区状态 |
| 差异 | [`git diff`](#s10-1) | 查看各区域或提交之间的文件差异 |
| 暂存 | [`git add`](#s9-2) | 将修改添加到暂存区 |
| 提交 | [`git commit`](#s9-3) | 将暂存区快照创建为提交 |
| 历史 | [`git log`](#s10-2) | 查看提交历史 |
| 历史 | [`git show`](#s10-3) | 查看提交、标签或对象详情 |
| 文件 | [`git rm`](#s9-4) | 删除文件并暂存删除操作（`--cached` 仅取消追踪） |
| 文件 | [`git mv`](#s9-4) | 移动或重命名文件 |
| 分支 | [`git branch`](#ch11) | 查看、创建、重命名、删除和移动分支 |
| 分支 | [`git switch`](#s11-2) | 切换或创建分支 |
| 分支 | [`git checkout`](#s11-3) | 旧式多用途检出命令（切分支/检出提交/恢复文件） |
| 文件恢复 | [`git restore`](#s2-2) | 恢复工作区或取消暂存（新版推荐） |
| 合并 | [`git merge`](#ch12) | 合并分支 |
| 变基 | [`git rebase`](#ch13) | 将提交重放到新基底之上 |
| 挑选 | [`git cherry-pick`](#ch14) | 复制指定提交的变更到当前分支 |
| 撤销 | [`git reset`](#ch15) | 重置分支位置或指定路径的索引条目 |
| 撤销 | [`git revert`](#ch16) | 创建反向提交以抵消历史提交 |
| 暂存现场 | [`git stash`](#ch17) | 临时保存和恢复未完成的工作现场 |
| 标签 | [`git tag`](#ch18) | 管理版本标签 |
| 远程 | [`git remote`](#ch23) | 管理远程仓库别名与地址 |
| 远程 | [`git fetch`](#ch24) | 获取远程更新（不合并） |
| 远程 | [`git pull`](#ch25) | 获取并整合远程更新 |
| 远程 | [`git push`](#ch26) | 推送本地分支和标签到远程 |
| 恢复 | [`git reflog`](#s19-1) | 查看引用移动历史 |
| 恢复 | [`git fsck`](#s19-3) | 检查对象数据库并查找不可达对象 |
| 排错 | [`git bisect`](#ch20) | 二分定位引入 Bug 的提交 |
| 排错 | [`git blame`](#s10-3) | 查看文件每一行的最后修改者与提交 |
| 搜索 | [`git grep`](#s40-1) | 在受 Git 管理的文件中搜索文本 |
| 打包 | [`git archive`](#s40-2) | 导出可供发布的源码压缩包 |

<a id="ch40"></a>

### 40. 搜索内容、导出快照与查找文件历史

查某个版本里有哪些代码用 `git grep`，导出该版本的文件用 `git archive`，追溯文件如何演进用 `git log -- <file>`。

<a id="s40-1"></a>

#### 40.1 `git grep`：搜索代码

```bash
# 在工作区受 Git 追踪的文件中搜索匹配行
git grep "keyword"

# 在指定历史提交中搜索
git grep "keyword" <commit>
```

<a id="s40-2"></a>

#### 40.2 `git archive`：导出发布归档

```bash
# 将当前 HEAD 导出为 zip 压缩包（不包含 .git 目录）
git archive --format=zip --output=project.zip HEAD
```

`git archive` 导出指定 Tree/Commit 的文件快照，不包含 `.git` 元数据；子模块目录通常只保留 gitlink 对应的占位条目，不会自动递归打包子模块仓库内容。可以在 `.gitattributes` 中使用 `export-ignore` 排除文件，或用 `export-subst` 在导出时替换部分占位信息。

<a id="s40-3"></a>

#### 40.3 `git whatchanged`：旧式文件变更历史查看

```bash
git whatchanged <file>
```

该命令可查看指定文件相关的提交变更，属于较早期的历史查看方式。日常更推荐使用：

```bash
git log --follow -- <file>
```

`--follow` 能在单个文件路径上尽可能跟踪重命名前后的历史。

<a id="ch41"></a>

### 41. 容易混淆的命令与概念

**文件与提交**

- [索引和 HEAD](#s2-2)。`add` 更新下次提交的候选内容，普通 `commit` 根据索引生成快照。`git diff` 为空时，仍可能有已暂存的变化。
- [删除与停止跟踪](#s9-4)。`git rm` 同时删除工作区文件，`git rm --cached` 只移除索引条目。两者都需要提交才能影响后续历史。
- [恢复现场](#ch17)。`stash apply` 保留记录，`stash pop` 成功后删除记录。若发生冲突，先检查现场再决定是否重试。
- [轻量标签与附注标签](#s3-5)。仅需名称可用轻量标签；要记录发布说明、标签者或签名，使用附注标签。

**历史与协作**

- [`HEAD^2` 与 `HEAD~2`](#s4-5)。前者选择第二父提交，后者沿第一父链走两步。普通单父提交没有第二父节点。
- [`main` 与 `origin/main`](#s2-3)。前者是本地开发分支，后者是本地记录的远端位置。`fetch` 更新记录，`pull` 还会尝试整合到当前分支。
- [合并、变基与挑选](#s14-5)。保留两侧祖先关系选合并，能快进时未必新增节点。重放个人提交选变基，只移植某个改动选挑选提交。
- [`reset` 与 `revert`](#ch37)。提交模式的 `reset` 改变当前位置，路径模式只更新索引。`revert` 默认新增抵消变更的提交。

<a id="ch42"></a>

### 42. 高风险操作提醒

<a id="s42-1"></a>

#### 42.1 可能丢失未提交修改的命令

先查看 `git status --short`、`git diff` 和 `git diff --cached`。救援分支只能保护提交，未提交文件应另存。

| 操作 | 可能丢失的内容 | 执行前核对 |
| --- | --- | --- |
| `git restore .` 或 `git checkout -- .` | 当前目录下已跟踪文件的未暂存修改 | `git diff -- .` |
| `git reset --hard <commit>` | 索引、已跟踪修改及阻挡检出的未跟踪路径 | 目标提交、两组差异和本地备份 |
| `git clean -fd` | 未跟踪文件和目录 | `git clean -nd` 预览 |
| `git clean -fdx` | 还包括忽略文件，如本地配置 | `git clean -ndx` 预览，备份必要文件 |
| `git stash clear` | 全部暂存现场记录 | `git stash list`，优先逐条处理 |

<a id="s42-2"></a>

#### 42.2 可能改写共享历史的命令

`commit --amend`、`rebase` 和提交模式的 `reset` 首先改变本地历史。覆盖远端分支才会替换团队看到的历史。撤销已共享变更优先选 `revert`。租约检查的边界见[第 26.1 节](#s26-1)。

<a id="s42-3"></a>

#### 42.3 删除分支与提交对象

`git branch -d <branch>` 检查该分支是否已合入其上游，未设置上游时检查 HEAD。若关心的是主干，先执行 `git log main..<branch>`，确认哪些提交尚未进入 main。

`-D` 跳过合并检查。删除分支同时会删除该分支自身的引用日志，提交对象可能暂时仍在。误删后先从 HEAD 或其他引用日志找回旧 ID，见[第 52.5 节](#s52-5)。

---

<a id="part-8"></a>

## 第八部分：常见问题与故障排查

[返回场景索引](#tasks) · [命令速查](#ch39) · [故障排查](#ch51)

<a id="ch43"></a>

### 43. 排障前先确认状态

先定位三件事：当前分支和提交、尚未提交的内容、是否有未结束的整合操作。下面四条命令只读状态。已知报错时也可直接查[症状索引](#ch51)。

```bash
git status                              # 工作区、索引、进行中的操作
git branch -avv                         # 分支和上游关系
git log --oneline --graph --decorate --all -n 30
git remote -v                           # 获取和推送地址
```

`git branch --show-current` 为空时，用 `git rev-parse --short HEAD` 确认检出的提交。若正在合并、变基或挑选提交，先处理当前操作，避免叠加新的整合命令。

- 文件状态异常看第 45、50 章；分支异常看第 44、46 章。
- 冲突和推送失败看第 47、48 章。
- 提交或文件已丢失，先停止清理对象，按[第 52 章](#ch52)判断可恢复范围。

<a id="ch44"></a>

### 44. 游离态下保留提交

<a id="s44-1"></a>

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

<a id="s44-2"></a>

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

若 Reflog 无法找到，再参考[第 19 章](#ch19)使用 `git fsck --full --no-reflogs --unreachable` 搜索不可达提交。

<a id="ch45"></a>

### 45. 工作区与暂存区异常

先确认路径是否受跟踪，再分别检查工作区和索引。已跟踪文件的修改不受新增忽略规则影响；已暂存修改则要用 `git diff --cached` 查看。

<a id="s45-1"></a>

#### 45.1 文件已修改，`git status` 无变化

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

<a id="s45-2"></a>

#### 45.2 误暂存文件

```bash
# 取消某个文件的暂存，保留工作区修改
git restore --staged <file>

# 取消全部暂存，保留工作区修改
git restore --staged .
```

旧写法：`git reset HEAD <file>`。取消暂存不会删除文件内容。

<a id="s45-3"></a>

#### 45.3 只提交文件中的部分改动

```bash
git add -p <file>
```

按交互提示选择要暂存的代码块。之后检查：

```bash
git diff --cached
git diff
```

前者查看已暂存内容，后者查看尚未暂存的内容。必要时可以使用 `s` 拆分代码块、`e` 手动编辑补丁。

<a id="s45-4"></a>

#### 45.4 丢弃未暂存修改，保留索引

```bash
# 撤销指定文件未暂存的修改
git restore <file>

# 撤销所有未暂存修改（危险，先检查）
git restore .
```

`git restore <file>` 默认用暂存区内容覆盖工作区文件。如果文件尚未暂存，通常相当于恢复到最近一次提交的版本；如果文件已经暂存，则恢复到暂存区版本。

<a id="s45-5"></a>

#### 45.5 恢复已删除文件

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

<a id="ch46"></a>

### 46. 分支操作与索引锁

<a id="s46-1"></a>

#### 46.1 提交到了错误分支

先确认错误提交是否已经 Push、是否还有后续提交，以及是否存在未提交修改。未共享的本地提交通常可以通过“先固定提交 → 在正确分支 Cherry-pick → 验证后再清理原分支”的方式处理；已进入公共分支的提交不要擅自 Reset 或强推，通常优先协调后使用 `git revert`。

完整操作步骤和边界条件见 **[第 52.1 节](#s52-1)**。执行 `reset --hard` 前必须确认目标提交、工作区状态和是否需要保留其他修改。

<a id="s46-2"></a>

#### 46.2 切换分支会覆盖本地修改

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

<a id="s46-3"></a>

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

<a id="s46-4"></a>

#### 46.4 仅改变文件名或分支名大小写时未生效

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

<a id="s46-5"></a>

#### 46.5 Git 提示 `index.lock` 已存在

Git 使用锁文件保护索引写入。如果 IDE、终端或 Git 进程异常退出，可能遗留 `index.lock`，导致后续操作提示另一个 Git 进程正在运行。

```bash
# 查看锁文件实际路径（兼容普通仓库和 worktree）
git rev-parse --git-path index.lock
```

先确认没有 Git 命令或 IDE 后台任务仍在运行；确认无进程占用后，才删除上述路径对应的锁文件。不要在 Git 仍写入索引时删除锁文件。

<a id="ch47"></a>

### 47. 合并、变基与挑选提交时的冲突

三种操作都需要先解决文件冲突，再标记处理结果。最后一步取决于触发冲突的操作。

| 当前操作 | 继续 | 放弃 |
| --- | --- | --- |
| 合并 | `git merge --continue` | `git merge --abort` |
| 变基 | `git rebase --continue` | `git rebase --abort` |
| 挑选提交 | `git cherry-pick --continue` | `git cherry-pick --abort` |

<a id="s47-1"></a>

#### 47.1 合并冲突的处理顺序

`git status` 确认当前操作，`git diff --name-only --diff-filter=U` 列出未解决路径。文本冲突的标记和索引阶段见第 12.3–12.4 节。

```bash
# 编辑并核对内容后，暂存保留的文件。若决定删除，用 git rm
git add -- <resolved-file>
git diff --cached --check
git status
# 确认所有冲突均已解决并完成测试
git merge --continue
```

决定取消本次合并时用 `git merge --abort`。若开始合并前已有未提交改动，不能保证完整还原这些修改。

<a id="s47-2"></a>

#### 47.2 变基冲突解决后如何继续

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

<a id="s47-3"></a>

#### 47.3 处理 Cherry-pick 冲突

```bash
# 解决冲突并暂存
git add <resolved-file>

# 继续挑选
git cherry-pick --continue

# 放弃本次挑选
git cherry-pick --abort
```

<a id="s47-4"></a>

#### 47.4 确认当前整合操作

查看 `git status`。常见状态目录包括 `.git/MERGE_HEAD`、`.git/rebase-merge`、`.git/rebase-apply`、`.git/CHERRY_PICK_HEAD`，但通常应优先使用 `git status` 判断，不建议手动删除这些状态文件来“解除冲突”。

<a id="s47-5"></a>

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

<a id="s47-6"></a>

#### 47.6 长期分支反复遇到相同冲突：启用 rerere

`rerere`（Reuse Recorded Resolution）可以记录本地曾经解决过的冲突，并在相似冲突再次出现时尝试复用解决结果：

```bash
git config --global rerere.enabled true
```

它适合长期功能分支反复同步主干的场景，但自动复用的结果仍需人工检查，不应未经验证直接提交。

<a id="ch48"></a>

### 48. 远程连接与推送失败

先按失败环节分类。连接失败检查远程地址和认证，找不到分支检查引用与上游，推送被拒绝再看历史是否分叉或分支是否受保护。

<a id="s48-1"></a>

#### 48.1 推送被拒绝：non-fast-forward

远端尖端无法从待推送提交到达。先确认推送目标。以下假设当前分支的上游就是推送目标，远程名为 `origin`。

```bash
git fetch origin
git log --left-right --oneline HEAD...'@{u}'
```

左侧是本地独有提交，右侧是远端独有提交。只有右侧时可以快进；两边都有时按[第 36 章](#ch36)整合，测试后再推送。刚做过变基或 amend 时，先确认远端是否有人追加提交，避免覆盖他人的工作。

<a id="s48-2"></a>

#### 48.2 当前分支未设置上游

首次推送时建立上游关系：

```bash
git push -u origin <branch>
```

之后通常可直接使用 `git pull` 和 `git push`。查看跟踪关系：

```bash
git branch -vv
```

<a id="s48-3"></a>

#### 48.3 本地看不到远端新分支

远程分支不会在所有场景下自动刷新。先获取远程引用：

```bash
git fetch origin
git branch -r
```

基于远程跟踪分支创建本地分支：

```bash
git switch -c feature/x --track origin/feature/x
```

<a id="s48-4"></a>

#### 48.4 远端分支删除后本地仍有记录

远程跟踪分支是本地上次 Fetch 得到的状态，不会在远程删除时自动立即消失：

```bash
git fetch --prune origin
```

也可以设置默认自动清理：

```bash
git config --global fetch.prune true
```

注意：清理的是本地过期的远程跟踪引用，不会删除远程仓库中的分支，也不会删除同名本地分支。

<a id="s48-5"></a>

#### 48.5 更换远程地址

```bash
# 查看当前远程地址
git remote -v

# 修改 origin 地址
git remote set-url origin <new-url>

# 添加另一个远程仓库
git remote add upstream <url>
```

修改前确认 fetch 和 push 地址是否符合预期，避免把代码推送到错误仓库。

<a id="s48-6"></a>

#### 48.6 SSH 权限或认证失败

```bash
# 检查 SSH 认证（以 GitHub 为例）
ssh -T git@github.com

# 检查远程 URL
git remote -v
```

常见原因包括：公钥未添加到代码托管平台、使用了错误的 SSH 私钥、SSH Agent 未加载密钥、远程 URL 使用了错误账号或协议。不要把私钥内容、访问令牌或密码提交到仓库或粘贴到日志中。

<a id="s48-7"></a>

#### 48.7 多账号环境下 SSH 身份不符

先查看远程地址，并通过 SSH 调试信息确认实际使用的密钥：

```bash
git remote -v
ssh -vT git@github.com
```

按[第 7.7 节](#s7-7)为每个账号配置独立的 SSH 主机别名、`IdentityFile` 和 `IdentitiesOnly yes`。用 `ssh -T git@<别名>` 测试身份，再检查 `git remote -v` 中的主机名是否使用该别名。

<a id="s48-8"></a>

#### 48.8 HTTP 推送大文件失败

先确认失败是否由单文件大小限制、仓库体积、代理或网络中断引起：

```bash
git count-objects -vH
git status
```

大文件优先使用 Git LFS，或按团队要求改用 SSH 传输。`http.postBuffer` 只涉及部分 HTTP 传输场景，不能绕过代码托管平台的单文件大小限制；不要把盲目调大该参数当作通用解决办法。

<a id="ch49"></a>

### 49. 暂存现场与撤销提交

未提交的现场从 `stash list` 查起，已经提交的工作从 `log` 或 `reflog` 查起。决定如何撤销之前，先确认其他人是否依赖原提交。

<a id="s49-1"></a>

#### 49.1 `git stash pop` 发生冲突

如果 `stash pop` 因冲突无法完整应用，Git 通常会保留该 stash 记录。先检查：

```bash
git status
git stash list
```

解决冲突并确认内容正确后，再决定是否删除对应 stash。重要现场建议先使用 `git stash apply`，确认恢复成功后再手动 `git stash drop`。

<a id="s49-2"></a>

#### 49.2 定位指定的 stash 记录

```bash
git stash list
git stash show --stat stash@{0}
git stash show -p stash@{0}
```

使用 `git stash push -m "说明"` 添加清晰描述，避免多个 stash 难以区分。

<a id="s49-3"></a>

#### 49.3 撤回尚未共享的最近一次提交

先检查 `git show --stat HEAD`。以下适用于有父节点的普通提交，三种方式任选其一。

- 保留索引和工作区，用 `git reset --soft HEAD~1`。
- 保留工作区并重置索引，用 `git reset --mixed HEAD~1`。
- 确认可以丢弃修改后才考虑 `git reset --hard HEAD~1`。若有只存在于索引的版本，先另存。

<a id="s49-4"></a>

#### 49.4 撤销已推送的提交

共享分支通常使用 `revert` 创建反向提交：

```bash
git revert <commit-sha>
git push
```

这样不会删除已有提交历史。只有在明确获得协作方同意、确认没有他人基于该历史继续工作时，才考虑重写远程历史。

<a id="s49-5"></a>

#### 49.5 误用 `reset --hard` 后查找旧提交

立即停止可能覆盖对象或文件的后续操作，先检查 `git reflog`，找到重置前的提交后创建救援分支：

```bash
git reflog
git branch rescue-before-reset <commit-sha>
```

Reflog 只能帮助找回曾经存在过的引用位置，不能保证恢复从未 Add 或 Commit 的工作区修改。完整恢复边界和验证步骤见 **[第 52.3 节](#s52-3)**。

<a id="ch50"></a>

### 50. 文件差异与换行符

先判断差异来自文件内容、行尾还是模式。`git diff --stat` 看影响范围，`git diff --summary` 看模式和路径变化，`git ls-files --eol` 对比索引与工作区行尾。

<a id="s50-1"></a>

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

<a id="s50-2"></a>

#### 50.2 `git diff` 看不到暂存内容

这是正常行为：普通 `git diff` 比较工作区与暂存区；已暂存内容需要使用：

```bash
git diff --cached

# 等价常见写法
git diff --staged
```

<a id="s50-3"></a>

#### 50.3 文件被标记为修改，但肉眼看不出差异

可能是换行符、文件权限、编码、空白字符或大小写变化：

```bash
git diff -- <file>
git diff --ignore-space-at-eol -- <file>
git diff --summary
```

不要在未确认原因前直接丢弃差异。对可执行文件权限的变化，也应判断是否符合项目预期。

<a id="s50-4"></a>

#### 50.4 预览未跟踪文件清理范围

```bash
# 只预览将被删除的未跟踪文件和目录
git clean -nd

# 确认无误后，删除未跟踪文件和目录
git clean -fd

# -x 会连同被忽略的文件一起删除，风险更高
git clean -fdx
```

`git clean` 不会把文件放入回收站。尤其是 `-fdx`，可能删除构建产物、IDE 本地配置或其他被忽略但仍有价值的文件；执行前务必先预览并确认。

<a id="ch51"></a>

### 51. 按症状查找处理方法

按终端提示或现象查找。先执行检查列里的命令，确认原因后再进入处理步骤。

| 报错或现象 | 优先检查 | 处理步骤 |
| --- | --- | --- |
| `HEAD detached` | `git branch --show-current` | [仍在原位置](#s44-1) · [切走后找回](#s44-2) |
| 修改未显示、忽略规则无效 | `git status --ignored -s` | [检查索引标记](#s45-1) · [检查跟踪状态](#s8-4) |
| 整个文件都显示修改 | `git ls-files --eol -- <file>` | [换行符](#s50-1) · [权限与空白差异](#s50-3) |
| 切换分支会覆盖本地修改 | `git status` | [保留当前修改](#s46-2) · [另开工作树](#ch28) |
| `index.lock` 已存在 | `git rev-parse --git-path index.lock` | [确认占用进程](#s46-5) |
| 合并、变基或挑选提交暂停 | `git status` | [Merge](#s47-1) · [Rebase](#s47-2) · [Cherry-pick](#s47-3) |
| `refusing to merge unrelated histories` | `git remote -v`，确认仓库与来源 | [检查历史关系](#s47-5) |
| 反复出现相同冲突 | 核对双方实际变更 | [复用解决记录](#s47-6) |
| `non-fast-forward` | `git branch -vv` | [检查分叉](#s48-1) · [amend 后推送失败](#s52-18) |
| `no upstream branch` | `git branch -vv` | [建立跟踪关系](#s48-2) |
| 远端分支列表不一致 | `git ls-remote --heads origin` | [缺少分支](#s48-3) · [残留分支](#s48-4) |
| `Permission denied (publickey)` | `git remote -v` | [认证失败](#s48-6) · [多账号串用](#s48-7) |
| 大文件推送失败 | 核对平台限制和文件是否已进入历史 | [HTTP 推送](#s48-8) · [历史迁移](#s52-17) |
| 子模块目录为空或处于游离态 | `git submodule status` | [初始化依赖](#s29-1) · [固定依赖版本](#s52-14) |

<a id="s51-1"></a>

#### 51.1 撤销与恢复速查

- **准备撤销**。先按[第 37 章](#ch37)选择保留范围。清理未跟踪文件前先[预览](#s50-4)。
- **提交位置错误**。[提交错分支](#s52-1) · [推错仓库](#s52-12) · [强推覆盖他人提交](#s52-6)。
- **整合结果错误**。[合并](#s52-7) · [变基](#s52-8) · [挑选提交](#s52-9) · [冲突选错一侧](#s52-10)。
- **数据丢失**。[误重置](#s52-3) · [误清理文件](#s52-4) · [误删分支](#s52-5) · [Stash 冲突或误删](#s52-11)。
- **敏感文件**。[仅暂存](#s52-2) · [凭证已经泄露](#s30-3)。

---

<a id="part-9"></a>

## 第九部分：实战事故与恢复

[返回场景索引](#tasks) · [命令速查](#ch39) · [故障排查](#ch51)

<a id="ch52"></a>

### 52. 事故恢复与验证

[按症状定位](#s51-1) · [判断哪些数据能恢复](#s52-19) · [故障记录模板](#incident-note)

**先确认丢失的内容是否进入过 Git。** 已提交的版本可从引用、日志或对象库找回。只在工作区编辑过的内容优先查 IDE 本地历史、文件快照和备份。

- **引用移动或分支消失**。记录当前和原来的提交 ID。找到旧提交后，先建救援分支，再决定是否移动原分支。
- **覆盖远端或发错仓库**。暂停相关推送，保留两侧提交，和协作者核对最新状态。涉及凭证泄露时优先按[第 30.3 节](#s30-3)止损。
- **恢复后验证**。检查工作区、提交图和远端引用，对关键路径执行测试。

<a id="s52-1"></a>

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
git cherry-pick backup/wrong-branch
```

确认正确分支上的代码和测试无误后，才考虑清理错误分支上的提交。若该提交是错误分支最新且唯一需要移除的本地提交，并且尚未共享：

```bash
git switch <wrong-branch>
git reset --hard <wrong-commit-sha>^
```

如果错误分支已经 Push、其他人可能基于它开发，通常不要擅自 Reset 共享分支；应先协调，必要时在错误分支 Revert，再把有效改动 Cherry-pick 到正确分支。

**注意**：上面的 `reset --hard <sha>^` 只适用于已确认要移除的是最新一个普通提交的简单场景。若错误提交后面还有其他提交、它是 Merge Commit，或有未提交修改，不要照搬。

<a id="s52-2"></a>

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

如果已经 Commit 但尚未 Push，按提交是否为最近一次、是否有后续提交决定 Amend 或 Reset；如果已 Push 且含真实凭证，立即按[第 30 章](#ch30)流程轮换凭证，再评估历史清理。

<a id="s52-3"></a>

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

<a id="s52-4"></a>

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

<a id="s52-5"></a>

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

<a id="s52-6"></a>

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

**租约边界**：只有远端当前值与租约预期一致时，租约检查才通过。后台抓取可能更新隐式预期值。租约无法恢复已覆盖的历史。

<a id="s52-7"></a>

#### 52.7 合并了错误分支，如何撤销

用 `git status` 确认是否仍在合并。正在处理冲突时可用 `git merge --abort`。已完成的合并按结果处理。

- **仅本地**。从 Reflog 或 `ORIG_HEAD` 核对合并前位置，先备份当前提交和未提交文件，再按[第 15 章](#ch15)选重置模式。
- **已共享且产生合并提交**。先检查父节点顺序。若第一父提交确为需要保留的主线，在修复分支执行以下命令。
- **快进或压缩合并**。没有对应的双父提交，按实际引入的普通提交选择撤销范围。

```bash
git show -s --format="%h %p %s" <merge-sha>
git diff <merge-sha>^1 <merge-sha>
git revert -m 1 <merge-sha>
```

核对反向差异并运行测试。撤销合并不会抹去祖先关系，重新合并原分支通常不会自动带回已抵消的旧变更。

<a id="s52-8"></a>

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

<a id="s52-9"></a>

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

<a id="s52-10"></a>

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

<a id="s52-11"></a>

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

<a id="s52-12"></a>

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
2. 如果包含密钥、密码或客户信息，按[第 30 章](#ch30)作为泄露事件处理，先轮换/吊销；
3. 如果只是普通代码，联系仓库管理员和团队，评估是否删除错误分支或通过 Revert 修正；
4. 再向正确远程和分支推送，并核对分支保护、CI 和 PR 状态。

删除错误远程分支并不能保证收回已经被克隆、缓存或下载的提交；对共享主分支不要擅自执行删除或强推。

<a id="s52-13"></a>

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

<a id="s52-14"></a>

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

<a id="s52-15"></a>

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

<a id="s52-16"></a>

#### 52.16 Windows/macOS 上仅修改文件名大小写，Git 没有识别

在大小写不敏感的文件系统中，直接把 `Readme.md` 改成 `README.md`，Git 或 IDE 可能无法正确识别为重命名。

可通过临时名称分两步完成：

```bash
git mv Readme.md Readme.tmp
git mv Readme.tmp README.md
git status
```

提交前确认仓库中的最终路径和大小写符合团队规范。不要仅依赖本机文件系统的大小写行为判断远端检出的结果。

<a id="s52-17"></a>

#### 52.17 大文件已经进入多个 Commit，后来才配置 Git LFS

**误区**：执行 `git lfs track "*.zip"` 后，历史中的旧大文件就会自动从 Git 对象库消失。

实际情况：`git lfs track` 主要更新 `.gitattributes`，让后续符合规则的文件使用 LFS；已经提交到普通 Git 历史中的大文件仍可能保留在旧 Commit 中。

处理时先判断：

- 仅未来提交需要走 LFS：配置追踪规则并重新 Add/Commit；
- 历史中的大文件也必须迁移：评估 `git lfs migrate import` 或历史重写方案，并协调强推、协作者重新克隆及托管平台 LFS 配额；
- 文件已被发布或下载：还要评估外部制品和副本，Git 历史清理不能撤回已经下载的文件。

历史迁移属于重写历史操作，执行前必须备份和协调，不要在共享仓库上直接试验。

<a id="s52-18"></a>

#### 52.18 已 Push 的 Commit 执行了 `git commit --amend`，为什么 Push 被拒绝

`--amend` 替换本地末端提交。若远端仍指向旧提交，普通推送可能被拒绝。

- **独占分支**。核对远端提交和团队规则，按[第 26.1 节](#s26-1)使用显式租约。
- **共享分支**。从远端原历史新建修复分支，只补上需要的差异。先保存本地替代提交，避免在同步时丢失改动。

<a id="s52-19"></a>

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

<a id="part-10"></a>

## 第十部分：面试题库

[返回场景索引](#tasks) · [命令速查](#ch39) · [故障排查](#ch51)

<a id="ch53"></a>

### 53. Git 高频面试题与回答思路

[对象与分支](#s53-1) · [命令与历史](#s53-2) · [恢复与安全](#s53-3) · [工程实践](#s53-4) · [场景自测](#s53-5) · [凭证泄露追问](#s53-7)

先给出结论，再用一个提交图或命令解释原因。涉及恢复时，补充前提、风险和验证方式。

<a id="s53-1"></a>

#### 53.1 核心原理类

**问题 1：为什么创建分支很快，切换分支却可能很慢？**

创建分支通常只需写入指向已有提交的引用。切换分支还要比较快照，更新索引和工作区。修改文件越多、过滤器处理越重，切换可能越慢。

**追问：分支和 HEAD 有什么区别？**

分支是可移动引用，HEAD 表示当前检出位置。正常情况下 HEAD 符号引用到分支，分支再指向 Commit；Detached HEAD 时，HEAD 直接指向 Commit。

**问题 2：Git 的 Blob、Tree、Commit 分别保存什么？**

- Blob：文件内容，不保存文件名；
- Tree：目录结构、文件名、权限和 Blob/子 Tree 引用；
- Commit：Tree 引用、父提交、作者、提交者、时间和说明。

因此，同一份文件内容可被不同 Tree 复用；文件重命名通常主要体现为 Tree 中路径关系变化，不意味着文件内容必须重新存储。

**追问：改一行代码就保存一次快照，仓库会复制整套项目吗？**

新提交指向完整的根 Tree。内容发生变化的文件通常产生新 Blob，沿路径的目录项也会更新。未变化的文件和子目录可以复用已有对象。打包时还可能对相似对象进行增量压缩。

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

<a id="s53-2"></a>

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

<a id="s53-3"></a>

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

**问题 20：常规 GC 与事故恢复时的立即清理有什么区别？**

常规 `git gc` 是正常维护操作。GC 会整理对象并清理符合条件的不可达对象。误操作后，Reflog 和不可达对象可能是最后的恢复线索；在确认恢复需求前运行立即过期 Reflog 或强制 Prune，可能减少甚至破坏恢复机会。GC 应当在理解对象可达性和备份策略后使用。

**问题 21：仓库密钥已经 Push 到公开平台，第一步是什么？**

第一步是吊销或轮换凭证，不是先改 Git 历史。之后检查访问日志和影响范围，再评估 `git filter-repo` 历史清理、远端引用同步、Fork/缓存处理、协作者重新克隆及 Secret Scanning。详细步骤见[第 30 章](#ch30)。 完整模拟回答与七个追问见[第 53.7 节](#s53-7)。

<a id="s53-4"></a>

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

<a id="s53-5"></a>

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

<a id="s53-6"></a>

#### 53.6 事故题的回答顺序

1. **状态**。数据在工作区、索引、本地提交还是共享分支？操作是否仍在进行？
2. **保护**。先保存哪些文件或提交？是否需要暂停推送或吊销凭证？
3. **处理**。说明选择该命令的理由、它会改动什么，以及失败后如何退出。
4. **验证**。检查目标文件、分支位置、提交图、远端状态与测试结果。

<a id="s53-7"></a>

#### 53.7 专项面试题：公开仓库泄露凭证

**参考回答**

我会先吊销或轮换泄露的凭证，让旧凭证失效，核查访问记录、权限范围和异常使用情况，并通知相关负责人。只删掉文件，旧凭证仍可能被使用。

接下来判断历史中还剩下什么。若含有无法轮换的敏感信息，或组织要求清除历史，就协调暂停写入，核对涉及的路径、分支和标签，在独立副本中清理并验证。更新远端后，还要处理旧克隆、缓存、Fork 和构建产物。具体步骤见[第 30 章](#ch30)。

最后把凭证移到受控的密钥管理系统，仓库中只留配置模板，并在提交和推送阶段加入扫描。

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

---

<a id="part-11"></a>

## 附录 A：学习主线与复用模板

[返回场景索引](#tasks) · [命令速查](#ch39) · [故障排查](#ch51)

| 学习主题 | 关键概念与命令 |
| --- | --- |
| 仓库模型 | 工作区、索引、对象库、远程仓库、HEAD、分支与游离态 |
| 环境配置 | `user`、`.gitignore`、`core.autocrlf`、`alias` |
| 本地操作 | `status`、`add`、`diff`、`commit`、`log` |
| 分支整合 | `branch`、`switch`、`merge`、`rebase`、`cherry-pick` |
| 撤销与保存现场 | `restore`、`reset`、`revert`、`stash` |
| 远程协作 | SSH、`remote`、`fetch`、`pull`、`push` |
| 版本与排障 | `tag`、`reflog`、`fsck`、`bisect` |

### 提交前检查清单

适用于个人功能分支。每次提交前复用这组只读检查。

```bash
git status -sb
git diff --cached --stat
git diff --cached --check
git diff --cached
git diff
```

- [ ] 分支和目标任务一致，暂存区只包含本次变更。
- [ ] 已检查新增文件、删除、权限变化和意外的大范围格式调整。
- [ ] 没有提交凭证、本地配置或调试输出。空白检查不能代替敏感信息扫描。
- [ ] 已记录测试命令和结果。若工作区还有未暂存的编辑，确认测试没有依赖这些编辑。

**复用入口**　[开发与首次推送](#ch31) · [同步主干](#ch36) · [发布版本](#ch38) · [撤销与恢复](#ch37)

<a id="incident-note"></a>

### 故障记录模板

复盘时记录实际的提交 ID 和检查结果，便于下次区分相似症状。对外分享前移除令牌、内部地址和个人信息。

```text
现象与原始报错：
触发命令与所在分支：
操作前的 HEAD / 上游位置：
未提交内容及备份位置：
影响范围（本机、共享分支、发布版本）：
原因与判断依据：
处理步骤与可回退位置：
验证结果（提交图、文件差异、测试）：
预防措施和相关章节：
```

例如推送被拒绝时，记录抓取后两侧各自独有的提交数。若结果是 `0 3`，本地仅落后 3 个提交，快进后重新核对为 `0 0` 即可。若两侧均有独有提交，则按[分叉处理](#s48-1)选择整合方式。

---

## 附录 B：Java 调用 Git 命令示例

[返回场景索引](#tasks) · [命令速查](#ch39) · [故障排查](#ch51)

两个示例分工明确。`GitExecutor` 负责启动 Git 并收集输出，`GitAllCommitsFinder` 调用它汇总本地可见的提交。先编译两个类，再在需要检查的仓库中运行查询。

两个类分别保存为 `GitExecutor.java` 和 `GitAllCommitsFinder.java`，使用 JDK 17。在可信仓库中运行，只传入经过校验的命令和参数。

```bash
javac -encoding UTF-8 GitExecutor.java GitAllCommitsFinder.java
java GitAllCommitsFinder
```

示例扫描当前目录所属仓库。本地未下载或已被清理的对象无法通过扫描恢复。

### GitExecutor：执行 Git 命令

`ProcessBuilder` 直接传递参数。示例并发读取两个输出流，限制输出大小并处理超时和中断。部署为服务前还需限制可执行文件路径、工作目录、参数、凭证和外部钩子，并对日志脱敏。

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
        pb.environment().put("LC_ALL", "C"); // 固定 fsck 的诊断语言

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

### GitAllCommitsFinder：查找本地可见的提交

合并引用可达提交、引用日志和不可达对象三组结果，按对象 ID 去重。扫描大型仓库时注意超时和输出截断。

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

        // 3. 忽略 reflog 作为可达性根，结果可能与前两步重叠，由 Set 去重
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

[返回场景索引](#tasks) · [命令速查](#ch39) · [故障排查](#ch51)

先运行 `git --version` 核对版本。命令参数可用 `git help <command>` 查看，托管平台的分支保护和历史清理流程以平台说明为准。

### Git 官方手册

- [git-restore 工作区与索引](https://git-scm.com/docs/git-restore)
- [git-commit-tree 创建提交对象](https://git-scm.com/docs/git-commit-tree)
- [git-update-ref 引用更新条件](https://git-scm.com/docs/git-update-ref)
- [git-bisect 测试与日志](https://git-scm.com/docs/git-bisect)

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

### 敏感数据与历史清理

- [git-filter-repo 官方项目与文档](https://github.com/newren/git-filter-repo)
- [GitHub Docs：从仓库中删除敏感数据](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/removing-sensitive-data-from-a-repository)

> 版本提示：Git 的默认行为、选项和平台保护策略可能随版本变化。涉及 `pull` 默认整合策略、SHA-256 仓库、Worktree 配置、SSH Commit 签名、Submodule、LFS 或历史重写时，先查看目标环境版本和组织规范，再执行生产操作。
