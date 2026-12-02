# Git 学习笔记：原理、命令与常用工作流

> 整理来源：  
> - 《★Git常用命令-阮一峰.md》  
> - 《git_廖雪峰_学习文档.md》  
>
> 本笔记将两份资料按“原理 → 实操 → 命令详情 → 常用工作流”重新组织。重复的基础命令合并保留，原资料中的对象模型、指针模型、分支合并、Rebase、Reset/Revert、Cherry-pick、远程操作、Bisect、换行符配置等专题内容均纳入。
>
> 命令中的 `[参数]`、`<参数>` 表示需要替换的占位内容；示例分支名 `main`、`master`、`dev` 仅用于说明，实际以仓库为准。

---

# 第一部分：Git 核心原理

## 1. Git 是什么

Git 是分布式版本控制系统。它通过记录项目在不同时间点的内容快照，保存项目的演进历史，使开发者能够：

- 追踪文件的新增、修改、删除和重命名；
- 查看任意提交的内容及其差异；
- 回退、撤销或重新组织提交；
- 通过分支并行开发，再合并不同开发历史；
- 与远程仓库交换提交和引用。

Git 的核心不是简单地保存一份份完整目录副本，而是通过对象数据库保存内容对象，并用 Tree、Commit 和引用组织这些对象。

## 2. Git 的四个基本区域

日常操作可以从四个概念理解：

| 概念 | 英文 | 作用 |
|---|---|---|
| 工作区 | Working Directory / Workspace | 实际编辑项目文件的目录 |
| 暂存区 | Index / Staging Area | 记录下一次提交准备包含的文件快照 |
| 本地仓库 | Local Repository | 保存 Git 对象和提交历史，通常位于 `.git` |
| 远程仓库 | Remote Repository | 位于服务器上的仓库，如 GitHub、GitLab |

典型提交过程：

```text
工作区（编辑文件）
    │
    │ git add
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

从远程获取更新的方向通常是：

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

`git pull` 通常可以理解为 `git fetch` 后接 `git merge`（也可以配置为 Rebase）。

## 3. Git 对象模型

Git 主要通过对象保存项目内容。常见对象包括：

| 对象 | 含义 | 保存内容 |
|---|---|---|
| Blob | 文件内容对象 | 文件内容，不负责保存文件名和目录关系 |
| Tree | 目录树对象 | 目录结构、文件名、权限以及对应对象的引用 |
| Commit | 提交对象 | Tree 引用、父提交、作者、提交者、时间和提交说明 |
| Tag | 标签对象 | 附注标签可保存目标对象、标签名、标签者、时间和说明 |

### 3.1 Blob：保存文件内容

同一个文件内容经过 Git 对象存储后会得到一个对象 ID。内容变化，对应的 Blob ID 通常也会变化。

```bash
# 将文件内容写入 Git 对象库，并输出对象 SHA
git hash-object -w test.txt

# 根据对象 SHA 查看对象内容
git cat-file -p <blob-sha>
```

对象通常保存在 `.git/objects` 中。传统 SHA-1 仓库的对象 ID 为 40 位十六进制字符串；对象目录通常将 SHA 前两位作为目录名，后 38 位作为文件名。

> 理解重点：Blob 保存文件内容本身，不保存文件名。文件名和目录层级由 Tree 对象记录。

### 3.2 Tree：保存目录结构

Tree 将目录结构组织起来，记录目录中的文件名、文件模式以及对应 Blob 或子 Tree 的对象 ID。

```bash
# 将当前暂存区内容写成 Tree 对象
git write-tree

# 查看 Tree 对象
git cat-file -p <tree-sha>
```

示意：

```text
tree
 ├── README.md  ──> blob
 ├── src/       ──> tree
 │    └── Main.java ──> blob
 └── pom.xml    ──> blob
```

### 3.3 Commit：保存一次提交快照

Commit 对象通常包含：

- 本次提交对应的 Tree；
- 一个或多个父 Commit；
- 作者（Author）；
- 提交者（Committer）；
- 时间信息；
- Commit Message。

```bash
# 根据 Tree 创建 Commit（底层演示命令）
echo "first commit" | git commit-tree <tree-sha>

# 指定父提交
echo "second commit" | git commit-tree <tree-sha> -p <parent-commit-sha>

# 查看 Commit 对象原始信息
git cat-file -p <commit-sha>
```

正常开发一般不直接使用 `git commit-tree`，而是使用：

```bash
git add .
git commit -m "提交说明"
```

### 3.4 Git 的快照思想

Commit 表示某个时间点项目目录状态的快照。多个 Commit 通过父提交关系形成历史链。

Git 会复用未变化的对象，因此不需要为每次提交都重新保存所有文件内容。实际对象存储还会使用压缩和 pack 等机制。

## 4. 分支、HEAD 与提交图

### 4.1 分支本质

分支（Branch）本质上是一个指向 Commit 的可移动引用。

```text
A --- B --- C  main
           \
            D --- E  feature
```

- `main` 指向 C；
- `feature` 指向 E；
- 新建分支通常只是创建一个新的引用，成本很低；
- 在当前分支提交后，当前分支引用自动前移。

### 4.2 HEAD 指针

`HEAD` 表示当前检出位置。通常情况下，HEAD 指向当前分支，当前分支再指向一个 Commit：

```text
HEAD
 │
 ▼
main
 │
 ▼
Commit C
```

切换到 `feature` 后，HEAD 改为指向 `feature`。

### 4.3 分离 HEAD（Detached HEAD，游离态）

#### 4.3.1 什么是游离态

正常情况下，`HEAD` 指向一个本地分支，分支再指向当前 Commit：

```text
HEAD -> main -> C
```

游离态（Detached HEAD）是指 `HEAD` 不再指向某个分支名称，而是直接指向一个具体的 Commit：

```text
HEAD -> C

main -> B
feature -> D
```

此时当前检出位置是 Commit C，但 `main`、`feature` 等分支指针都不会因为当前操作而自动移动。游离态是一种合法的 Git 状态，不代表仓库损坏，也不代表代码只读。

#### 4.3.2 如何进入游离态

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

- 临时查看某个历史版本的代码；
- 对比两个版本的行为；
- 复现某个历史提交中的 Bug；
- 检查某个 Tag 对应的实际代码；
- 在不切换或移动现有分支的情况下进行临时验证。

#### 4.3.3 游离态下能否修改和提交

可以。游离态下照常编辑文件、暂存和提交：

```bash
git status
git add .
git commit -m "test on detached HEAD"
```

假设当前检出 C，并创建新提交 X：

```text
A --- B --- C --- X   HEAD
             D              main
```

这里的 `main` 仍指向 B，`X` 没有自动归属到 `main` 或其他分支。此时 `HEAD` 直接指向 X。

**关键风险：** 如果随后切换到其他分支，HEAD 会离开 X。若没有任何分支或标签引用 X，它就成为不可达提交（或最终变成不可达对象链），之后可能需要通过 Reflog 或 FSCK 才能找回。Git 通常不会因为刚切走就立即删除它，但不能把这种临时可恢复性当作长期保存手段。

#### 4.3.4 如何安全保留游离态提交

如果在游离态下已经做了修改，且希望保留当前提交，最简单的做法是在当前位置创建分支：

```bash
# 创建分支并留在当前提交位置
 git switch -c rescue-branch

# 等价做法：只创建分支，不切换；HEAD 仍然处于游离态
 git branch rescue-branch
```

创建分支后，提交 X 就有了分支引用：

```text
A --- B --- C --- X   rescue-branch
             D              main
```

如果尚未提交，只是工作区有修改，创建分支通常也能保留当前工作区状态；但切换前仍应先检查 `git status`，避免目标分支的文件状态与当前修改发生覆盖或冲突。

#### 4.3.5 已经从游离态切走，如何找回提交

优先查 HEAD 的操作记录：

```bash
# 查看最近的 HEAD 移动记录
git reflog

# 或查看所有引用的 Reflog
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

找到候选 Commit 后查看内容和父提交，确认无误再创建分支：

```bash
git show --stat --oneline <commit-sha>
git log --oneline --decorate <commit-sha> -n 10
git branch rescue-branch <commit-sha>
```

关于 Reflog、FSCK 和误删分支恢复，详见“Reflog 与 FSCK：提交恢复”章节。

#### 4.3.6 游离态与普通分支的区别

| 对比项 | 普通分支状态 | Detached HEAD 游离态 |
|---|---|---|
| HEAD 指向 | 分支引用 | 具体 Commit |
| 新提交后 | 当前分支指针前移 | HEAD 指向新 Commit，分支指针不动 |
| 是否可以修改代码 | 可以 | 可以 |
| 是否可以提交 | 可以 | 可以 |
| 适合场景 | 持续开发、协作 | 临时查看、测试、复现历史版本 |
| 主要风险 | 分支误删或历史改写 | 切走后新提交没有分支引用，容易遗失定位线索 |
| 保留成果 | 正常提交到分支 | 创建分支或标签引用当前提交 |

**记忆要点：游离态不是“不能提交”，而是“提交不会自动推进某个分支”。只要需要长期保留成果，就在当前提交上创建分支。**

### 4.4 分支指针与 HEAD 的移动

| 操作 | 主要影响 |
|---|---|
| `git commit` | 创建 Commit，并推进当前分支引用；Detached HEAD 下则不推进分支 |
| `git switch <branch>` | HEAD 切换为指向指定分支 |
| `git switch --detach <commit>` | HEAD 直接指向指定 Commit |
| `git branch -f <branch> <commit>` | 强制移动指定分支引用 |
| `git reset <commit>` | 移动当前分支引用（正常附着状态下）并按模式更新暂存区/工作区 |
| `git merge` | 将另一段历史合入当前分支，必要时创建 Merge Commit |
| `git rebase` | 将当前分支上的提交重新应用到新的基底，产生新的 Commit |

### 4.5 HEAD^ 与 HEAD~

两者都用于描述相对提交位置，但含义不同：

- `HEAD^`：选择当前 Commit 的第一个父提交；
- `HEAD^2`：选择当前 Merge Commit 的第二个父提交；
- `HEAD~`：沿第一个父提交方向移动一代；
- `HEAD~2`：沿第一个父提交方向移动两代；
- `HEAD~3`：沿第一个父提交方向移动三代。

对于普通非合并提交，`HEAD^` 与 `HEAD~1` 通常指向同一个父提交。

对于 Merge Commit，父提交可能不止一个：

```text
       A --- B
      /       \
... ---         M --- N
      \       /
       C --- D
```

- `M^1`：M 的第一个父提交；
- `M^2`：M 的第二个父提交；
- `M~1`：沿第一个父提交方向到达 `M^1`；
- `M~2`：沿第一个父提交方向再向前一代。

示例：

```bash
git show HEAD^
git show HEAD^2
git show HEAD~2
git switch --detach HEAD~1
```

> 记忆：`^` 用于选择父提交编号；`~n` 用于沿第一父链连续向前移动 n 代。原资料中“HEAD^ 控制 merge 回退方向、HEAD~ 控制步数”的理解可以作为记忆入口，但要以这个精确定义为准。

## 5. Git 常见内部目录

初始化仓库后，项目根目录会出现 `.git`：

| 路径 | 主要用途 |
|---|---|
| `.git/HEAD` | 当前 HEAD 引用 |
| `.git/config` | 当前仓库配置 |
| `.git/objects/` | Git 对象数据库 |
| `.git/refs/heads/` | 本地分支引用（松散引用形式） |
| `.git/refs/remotes/` | 远程跟踪引用（松散引用形式） |
| `.git/refs/tags/` | 标签引用 |
| `.git/index` | 暂存区索引文件 |
| `.git/logs/` | Reflog 记录（启用并保留时） |

实际仓库还可能使用 packed-refs、pack 文件等存储形式，不能假设所有引用都一定以独立文本文件存在。

---

# 第二部分：基础实操

## 6. 创建仓库与克隆项目

### 6.1 初始化仓库

```bash
# 在当前目录初始化 Git 仓库
git init

# 创建目录并初始化仓库
git init <project-name>
```

### 6.2 克隆远程仓库

```bash
# 克隆仓库
git clone <url>

# 克隆并指定本地目录名
git clone <url> <directory>

# 克隆时指定远程主机名
git clone -o <remote-name> <url>
```

常见地址形式：

```bash
git clone https://example.com/group/project.git
git clone git@example.com:group/project.git
git clone ssh://user@example.com/group/project.git
git clone /path/to/repository
```

## 7. Git 配置

### 7.1 配置级别

Git 配置可以存在不同级别，常见有：

| 级别 | 命令参数 | 作用范围 |
|---|---|---|
| 系统级 | `--system` | 当前系统所有用户 |
| 全局级 | `--global` | 当前用户的所有仓库 |
| 仓库级 | `--local`（默认仓库内） | 当前仓库 |

常见文件：

- 用户全局配置：`~/.gitconfig`；
- 仓库配置：`.git/config`；
- 系统配置：由 Git 安装环境决定。

### 7.2 用户身份配置

```bash
git config --global user.name "Your Name"
git config --global user.email "you@example.com"

# 当前仓库单独配置
git config user.name "Project Name"
git config user.email "project@example.com"
```

### 7.3 查看和编辑配置

```bash
# 查看配置
git config --list

# 查看全局配置
git config --global --list

# 查看某个配置项
git config user.name
git config user.email

# 编辑全局配置文件
git config --global -e

# 编辑当前仓库配置文件
git config -e
```

### 7.4 代理配置

```bash
# 设置全局 HTTP / HTTPS 代理
git config --global http.proxy http://127.0.0.1:10808
git config --global https.proxy http://127.0.0.1:10808

# 取消代理
git config --global --unset http.proxy
git config --global --unset https.proxy
```

代理地址和端口按本机实际代理软件配置填写。

### 7.5 换行符配置：core.autocrlf

不同系统的换行符：

| 类型 | 表示 | 常见系统 |
|---|---|---|
| CRLF | `\r\n` | Windows |
| LF | `\n` | Linux、现代 macOS |
| CR | `\r` | 早期 Mac 系统 |

`core.autocrlf` 控制 Git 对文本文件换行符的转换：

```bash
# Windows 常见配置：提交时 CRLF 转 LF，检出时 LF 转 CRLF
git config --global core.autocrlf true

# 提交时转换 CRLF 为 LF，检出时不转换
git config --global core.autocrlf input

# 不进行自动转换
git config --global core.autocrlf false
```

| 配置 | 提交到仓库时 | 检出到工作区时 |
|---|---|---|
| `true` | CRLF 转 LF | LF 转 CRLF |
| `input` | CRLF 转 LF | 不转换 |
| `false` | 不转换 | 不转换 |

团队项目应统一换行符策略，避免文件出现大量无意义的整文件差异。也可以通过 `.gitattributes` 对仓库内文件类型制定更明确的规则。

## 8. 文件状态、暂存与提交

### 8.1 查看状态

```bash
git status
git status -s
```

常见状态：

- Untracked：未被 Git 追踪；
- Modified：已追踪文件被修改；
- Staged：变更已进入暂存区；
- Deleted：文件被删除；
- Renamed：文件被重命名（Git 根据内容相似度识别）。

### 8.2 添加到暂存区

```bash
# 添加指定文件
git add <file>

# 添加多个文件
git add <file1> <file2>

# 添加目录及其内容
git add <directory>

# 添加当前目录下所有变更
git add .

# 添加所有变更（包含删除等）
git add -A
git add --all

# 交互式暂存，可选择同一文件中的部分修改
git add -p
```

`git add` 的本质是：将文件当前内容写入对象库，并更新 Index，使暂存区记录下一次提交要包含的快照。

### 8.3 提交

```bash
# 提交暂存区全部内容
git commit -m "message"

# 打开编辑器填写提交信息
git commit

# 显示提交时的 diff
git commit -v

# 将已追踪文件的修改直接暂存并提交（不包含未追踪文件）
git commit -a -m "message"

# 修改最近一次提交
git commit --amend

# 修改最近一次提交说明
git commit --amend -m "new message"

# 将当前暂存区修改并入最近一次提交，沿用原提交说明
git commit --amend --no-edit
```

`--amend` 会创建一个新的 Commit 来替换当前分支原来的最新 Commit。它适合修改尚未共享的最近一次提交；如果原提交已经推送并被他人基于它开发，改写历史会带来协作风险。

### 8.4 删除、重命名和取消追踪

```bash
# 删除工作区文件，并将删除操作加入暂存区
git rm <file>

# 从 Git 索引中移除，但保留工作区文件
git rm --cached <file>

# 重命名或移动文件，并更新索引
git mv <old-path> <new-path>
```

`.gitignore` 主要忽略尚未被 Git 追踪的文件。如果文件已经被追踪，仅添加忽略规则不会停止追踪，通常需要：

```bash
git rm --cached config.js
echo "config.js" >> .gitignore
git commit -m "Stop tracking local config"
```

恢复追踪：

```bash
git add config.js
```

## 9. 查看差异与历史

### 9.1 diff：比较不同区域

| 命令 | 比较内容 |
|---|---|
| `git diff` | 工作区 vs 暂存区 |
| `git diff --cached` | 暂存区 vs HEAD |
| `git diff --staged` | 同上 |
| `git diff HEAD` | 工作区 + 暂存区的总体变化 vs HEAD |
| `git diff <commit1> <commit2>` | 两个提交之间的差异 |
| `git diff <branch1>...<branch2>` | 两分支共同祖先到第二分支的差异 |

```bash
# 查看某个文件在工作区中的未暂存差异
git diff -- <file>

# 查看已暂存差异
git diff --cached

# 查看两个提交之间的差异
git diff <commit1> <commit2>

# 查看分支差异
git diff main...feature

# 查看简要统计
git diff --shortstat
```

### 9.2 log：查看提交历史

```bash
# 完整提交历史
git log

# 一行显示
git log --oneline

# 图形化显示分支关系
git log --oneline --graph --decorate --all

# 显示最近 n 次提交
git log -5

# 显示提交变更统计
git log --stat

# 显示提交的完整 diff
git log -p

# 搜索提交信息
git log --grep="关键字"

# 搜索代码内容变化（查找某字符串何时增加或删除）
git log -S "keyword"

# 查看某文件历史，尽可能跟踪重命名
git log --follow -- <file>

# 查看某文件每次变更的 patch
git log -p -- <file>
```

### 9.3 其他历史查看命令

```bash
# 查看某次提交的元数据和代码变化
git show <commit>

# 只显示提交信息
git show -s --format=fuller <commit>

# 显示某次提交修改的文件名
git show --name-only <commit>

# 查看某次提交时指定文件的内容
git show <commit>:<filename>

# 按提交次数统计作者
git shortlog -sn

# 查看文件每一行的最后修改信息
git blame <file>
```

---

# 第三部分：命令详情与专题

## 10. 分支管理命令

### 10.1 查看分支

```bash
# 本地分支
git branch

# 本地分支及最新提交
git branch -v

# 远程跟踪分支
git branch -r

# 所有本地和远程跟踪分支
git branch -a

# 查看分支与上游跟踪关系
git branch -vv
```

### 10.2 创建、切换、重命名和删除

```bash
# 创建分支，不切换
git branch <branch-name>

# 基于指定提交创建分支
git branch <branch-name> <commit>

# 创建并切换（推荐新命令）
git switch -c <branch-name>

# 旧写法
git checkout -b <branch-name>

# 切换分支
git switch <branch-name>

# 旧写法
git checkout <branch-name>

# 切换到上一个分支
git switch -
git checkout -

# 重命名当前分支
git branch -m <new-name>

# 重命名指定分支
git branch -m <old-name> <new-name>

# 安全删除已合并分支
git branch -d <branch-name>

# 强制删除分支（即使未合并）
git branch -D <branch-name>

# 强制移动分支指针
git branch -f <branch-name> <commit>
```

删除分支只是删除引用，不等于立即删除提交对象。但如果提交没有其他引用，之后可能因垃圾回收而无法恢复。

### 10.3 checkout 与 switch / restore

`checkout` 兼有切换分支、检出提交和恢复文件等功能。较新的 Git 将常见用途拆分为更明确的命令：

| 旧命令 | 新命令 | 用途 |
|---|---|---|
| `git checkout <branch>` | `git switch <branch>` | 切换分支 |
| `git checkout -b <branch>` | `git switch -c <branch>` | 创建并切换分支 |
| `git checkout -- <file>` | `git restore <file>` | 恢复工作区文件 |
| `git reset HEAD <file>` | `git restore --staged <file>` | 将文件从暂存区撤出 |
| `git checkout <commit>` | `git switch --detach <commit>` | 进入分离 HEAD 状态 |

## 11. Merge：合并分支

### 11.1 基本概念

`git merge <branch>` 将指定分支的历史合并到当前分支。注意：合并目标是当前分支，执行前应先切换到接收合并的分支。

```bash
# 将 feature 合并到当前分支
git merge feature
```

常见情况：

1. Fast-forward：当前分支是目标分支的祖先，Git 只需向前移动当前分支指针，不需要创建 Merge Commit。
2. 三方合并：两个分支各自有新提交，Git 根据共同祖先和两边变化进行合并；成功时通常创建 Merge Commit。
3. 冲突：Git 无法自动决定如何合并，需要人工解决。

### 11.2 常用参数

```bash
# 禁止 fast-forward，强制生成合并提交
git merge --no-ff feature

# 只进行合并结果准备，不自动提交
git merge --no-commit feature

# 合并冲突时继续（解决冲突并暂存后）
git merge --continue

# 放弃当前合并过程
git merge --abort
```

`--no-ff` 可以保留“曾经合并过某个功能分支”的历史节点，使分支历史更容易辨认。

### 11.3 冲突处理流程

冲突文件中可能出现：

```text
<<<<<<< HEAD
当前分支的内容
=======
被合并分支的内容
>>>>>>> feature
```

含义：

- `<<<<<<< HEAD` 到 `=======`：当前分支一侧的内容；
- `=======` 到 `>>>>>>> feature`：被合并分支一侧的内容。

处理步骤：

```bash
# 1. 查看冲突状态
git status

# 2. 手动编辑冲突文件，选择或组合正确内容
# 3. 将解决后的文件标记为已解决
git add <conflicted-file>

# 4. 完成合并
git commit
# 或在 Git 提示时执行
git merge --continue
```

如果不想继续：

```bash
git merge --abort
```

> 冲突标记只是提示，不应直接保留在最终代码中。解决冲突后要检查实际业务逻辑，而不只是删除标记行。

## 12. Rebase：变基

### 12.1 基本原理

Rebase 将当前分支相对于共同基底的提交，按顺序重新应用到指定的新基底上。

变基前：

```text
      C1 --- C2  feature
     /
A --- B --- M1  main
```

在 `feature` 上执行：

```bash
git switch feature
git rebase main
```

概念上会将 feature 的提交重新应用到 main 最新位置：

```text
A --- B --- M1 --- C1' --- C2'  feature
```

注意：`C1'`、`C2'` 是新提交，Commit SHA 会改变。

### 12.2 常见用途

- 将本地未推送的功能分支提交整理到最新主分支之上；
- 将分叉历史整理成较直观的线性历史；
- 在合并前整理提交顺序或内容。

### 12.3 基本操作

```bash
# 在 feature 分支上，将基底变为 main
git switch feature
git rebase main

# 变基到指定提交
git rebase <commit>

# 交互式变基，整理最近 3 个提交
git rebase -i HEAD~3

# 变基冲突解决后继续
git rebase --continue

# 跳过当前提交
git rebase --skip

# 放弃整个变基，恢复到变基前
git rebase --abort
```

交互式 Rebase 常见动作包括：

| 动作 | 作用 |
|---|---|
| `pick` | 保留提交 |
| `reword` | 修改提交说明 |
| `edit` | 暂停并允许修改提交 |
| `squash` | 将提交合并到前一个提交，并整理提交说明 |
| `fixup` | 将提交合并到前一个提交，通常丢弃本次提交说明 |
| `drop` | 删除该提交 |

### 12.4 Rebase 冲突

```bash
# 解决冲突并暂存
git add <file>

# 继续
git rebase --continue

# 放弃
git rebase --abort
```

### 12.5 Rebase 注意事项

- 不要随意对已经被他人依赖的公共提交历史做 Rebase；
- Rebase 会重写提交，提交 SHA 会变化；
- 个人本地、尚未共享的提交适合整理；
- 已共享分支通常优先考虑 Merge，或先与团队确认历史改写方案。

原资料中的“向下游/向上游移动 base”图示案例，本质上都是选择新的基底，并将当前分支相对原基底的提交重新应用。理解共同祖先、待重放提交集合和新基底，比记住图形步骤更重要。

## 13. Cherry-pick：挑选提交

### 13.1 基本原理

当只需要另一个分支中的部分提交，而不是整个分支的全部历史时，可以使用 Cherry-pick。

```bash
# 将指定提交应用到当前分支
git cherry-pick <commit>

# 多个提交
git cherry-pick <commitA> <commitB>
```

Cherry-pick 会把提交所引入的变更应用到当前分支，并通常创建新的 Commit，因此新提交的 SHA 与来源提交不同。

### 13.2 提交范围

```bash
# A 之后（不包含 A）到 B（包含 B）
git cherry-pick A..B

# 包含 A 到 B
git cherry-pick A^..B
```

### 13.3 常用参数

```bash
# 编辑新提交说明
git cherry-pick --edit <commit>

# 只应用变更到工作区和暂存区，不自动提交
git cherry-pick --no-commit <commit>

# 在提交说明中追加来源提交信息
git cherry-pick -x <commit>

# 追加 signoff
git cherry-pick -s <commit>

# 挑选 Merge Commit 时指定主线父提交编号
git cherry-pick -m 1 <merge-commit>
```

对于 Merge Commit，必须明确要以哪个父提交为主线，Git 才能计算应应用的差异。

### 13.4 冲突处理

```bash
# 解决冲突后
git add <file>

# 继续
git cherry-pick --continue

# 放弃本次 cherry-pick
git cherry-pick --abort

# 退出操作状态，但保留当前工作区状态
git cherry-pick --quit
```

### 13.5 从另一个远程仓库挑选提交

```bash
# 添加另一个仓库
git remote add target <repository-url>

# 获取远程对象和引用
git fetch target

# 查看远程分支提交历史
git log target/main --oneline

# 将指定提交应用到当前分支
git cherry-pick <commit-sha>
```

## 14. Reset：重置指针与文件状态

### 14.1 核心原理

`git reset` 的核心作用是移动当前分支（正常附着 HEAD 时）的指针到指定提交，并根据模式决定是否重置暂存区和工作区。

Git 的三个主要区域：

1. 提交历史 / HEAD；
2. 暂存区（Index）；
3. 工作区（Working Directory）。

### 14.2 三种模式对比

| 模式 | 移动 HEAD/当前分支 | 重置暂存区 | 重置工作区 | 主要结果 |
|---|---|---|---|---|
| `--soft` | 是 | 否 | 否 | 提交被撤回，改动仍保持暂存 |
| `--mixed`（默认） | 是 | 是 | 否 | 提交被撤回，改动保留在工作区但取消暂存 |
| `--hard` | 是 | 是 | 是 | 提交、暂存区和工作区都回到目标提交状态 |

### 14.3 命令与使用场景

```bash
# 默认 mixed：移动分支，重置暂存区，保留工作区文件
git reset <commit>

# soft：保留暂存区和工作区
git reset --soft <commit>

# mixed：保留工作区，取消暂存
git reset --mixed <commit>

# hard：重置暂存区和工作区，危险
git reset --hard <commit>
```

典型用途：

- `--soft`：撤销最近几个提交，将修改保留为已暂存状态，重新组合提交；
- `--mixed`：撤销提交并取消暂存，重新选择要提交的文件；
- `--hard`：彻底回到目标提交的文件状态，放弃之后未另行保存的修改。

### 14.4 只重置某个文件的暂存状态

```bash
# 旧写法
git reset HEAD -- <file>

# 新写法
git restore --staged <file>
```

这类路径模式操作不会像重置整个分支那样移动当前分支指针。

### 14.5 Reset 后还能恢复吗？

`git reset` 移动引用后，原提交通常不会立即从对象数据库消失。可以尝试通过 Reflog 找回：

```bash
git reflog
git reset --hard <old-commit-sha>
```

但 Reflog 和不可达对象并非永久备份；对象可能在后续垃圾回收时被清理。重要仓库应及时恢复并创建分支引用。

## 15. Revert：反向提交

### 15.1 基本原理

`git revert` 不移动历史指针去抹除原提交，而是根据指定提交生成一个反向变更，并创建新的 Commit。

```bash
# 撤销当前最新提交
git revert HEAD

# 撤销指定提交
git revert <commit>

# 不打开编辑器，采用默认提交说明
git revert --no-edit <commit>

# 只应用反向变更，不自动创建提交
git revert --no-commit <commit>
```

示意：

```text
A --- B --- C --- D
              \
               撤销 C 的反向提交 R
```

原提交仍在历史中，Revert 提交记录了抵消该变更的操作。

### 15.2 Reset 与 Revert 对比

| 维度 | Reset | Revert |
|---|---|---|
| 本质 | 移动当前分支指针 | 创建反向提交 |
| 是否改写当前分支历史 | 是 | 否，保留原提交并增加新提交 |
| 常见用途 | 本地未推送提交整理或回退 | 撤销已共享或已推送的提交 |
| 协作风险 | 已推送后改写历史风险较高 | 通常更适合共享历史 |
| 典型命令 | `git reset --hard <sha>` | `git revert <sha>` |

> 重要：Reset 并不等于立即删除对象。它使目标之后的提交不再属于当前分支历史；这些对象在被垃圾回收前，仍可能通过 Reflog 或其他引用找回。

### 15.3 Revert 多个提交

```bash
git revert <commit1> <commit2>
```

撤销多个提交时要注意提交之间的依赖关系和应用顺序；若出现冲突，需按提示解决。

### 15.4 Revert 冲突处理

```bash
# 查看状态
git status

# 编辑冲突文件并解决
git add <file>

# 继续
git revert --continue

# 放弃
git revert --abort

# 退出当前操作状态
git revert --quit
```

Revert 的反向变更也需要与当前代码状态合并。如果目标提交之后的代码又修改了相同位置，可能产生冲突，需要人工判断最终应保留的业务内容。

## 16. Stash：暂存工作现场

### 16.1 用途

当当前工作尚未完成，但需要切换分支、处理 Bug 或更新代码时，可以先将工作区和暂存区的修改保存起来。

### 16.2 常用命令

```bash
# 保存当前现场
git stash

# 保存并添加说明
git stash push -m "描述"

# 查看 stash 列表
git stash list

# 恢复最近一次 stash，恢复后删除该记录
git stash pop

# 恢复最近一次 stash，但保留记录
git stash apply

# 恢复指定 stash
git stash apply stash@{0}
git stash pop stash@{0}

# 删除指定 stash
git stash drop stash@{0}

# 清空所有 stash
git stash clear
```

### 16.3 apply 与 pop 对比

| 命令 | 恢复修改 | 删除 stash 记录 |
|---|---|---|
| `git stash apply` | 是 | 否 |
| `git stash pop` | 是 | 成功应用后删除 |
| `git stash drop` | 否 | 是 |

如果恢复时发生冲突，先解决冲突并检查状态。不要误以为 stash 是长期备份；重要修改应尽快形成正式提交。

## 17. Tag：标签管理

### 17.1 标签的作用

标签用于给某个提交添加相对稳定的名称，常用于版本发布、里程碑和交付标记。

### 17.2 轻量标签与附注标签

```bash
# 轻量标签
git tag v1.0.0

# 附注标签（包含标签说明等元信息，发布版本常用）
git tag -a v1.0.0 -m "Release v1.0.0"

# 给指定提交打标签
git tag -a v1.0.0 <commit> -m "Release v1.0.0"
```

| 类型 | 特点 |
|---|---|
| Lightweight Tag | 类似一个指向 Commit 的引用 |
| Annotated Tag | 独立标签对象，包含标签者、时间、说明等信息 |

### 17.3 查看、推送和删除

```bash
# 查看所有标签
git tag

# 查看标签详情
git show v1.0.0

# 删除本地标签
git tag -d v1.0.0

# 推送指定标签
git push origin v1.0.0

# 推送所有标签
git push origin --tags

# 删除远程标签
git push origin --delete v1.0.0
```

### 17.4 从标签创建分支

```bash
git switch -c release-fix v1.0.0
# 旧写法
git checkout -b release-fix v1.0.0
```

## 18. Reflog 与 FSCK：提交恢复

### 18.1 Reflog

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

### 18.2 误删分支恢复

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

### 18.3 FSCK 查找不可达提交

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

### 18.4 查看不可达 Commit 的提交说明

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

### 18.5 查看不可达提交的历史并恢复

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

## 19. Bisect：二分定位 Bug 引入提交

### 19.1 原理

`git bisect` 使用二分查找，在已知“某个旧版本正常”和“某个新版本异常”的提交范围内，不断选择中间提交进行验证，缩小问题范围。

### 19.2 基本流程

```bash
# 启动二分查找
git bisect start

# 标记当前版本有问题
git bisect bad

# 标记某个旧版本正常
git bisect good <known-good-commit>
```

Git 会自动切换到中间提交。测试当前代码后：

```bash
# 当前版本正常
git bisect good

# 当前版本异常
git bisect bad
```

重复判断，直到找到第一个引入问题的提交。

```bash
# 结束 bisect，回到开始前的位置
git bisect reset
```

也可以指定范围启动：

```bash
git bisect start <bad-commit> <good-commit>
```

适合提交数量较多、Bug 引入时间不明确、能够在每个历史版本上复现或自动化测试的问题。

---

# 第四部分：远程仓库与协作

## 20. 远程仓库基础概念

| 名称 | 含义 |
|---|---|
| Remote | 远程仓库的本地别名 |
| `origin` | 克隆仓库时默认的远程别名 |
| Remote-tracking branch | 本地记录的远程分支状态，如 `origin/main` |
| Upstream | 本地分支所跟踪的远程分支 |
| Fetch | 获取远程对象和引用更新 |
| Pull | Fetch 后整合到当前分支 |
| Push | 将本地提交和引用更新发送到远程 |

## 21. SSH Key 配置

### 21.1 生成 SSH Key

先检查用户主目录下是否已有 `.ssh` 目录，以及 `id_rsa`、`id_rsa.pub` 等密钥文件。

如果没有，再生成：

```bash
ssh-keygen -t rsa -C "you@example.com"
```

- 私钥（例如 `id_rsa`）：保存在本机，不能泄露；
- 公钥（例如 `id_rsa.pub`）：添加到 GitHub、GitLab 等平台的 SSH Key 设置中。

现代环境也常使用 Ed25519：

```bash
ssh-keygen -t ed25519 -C "you@example.com"
```

### 21.2 测试 SSH 连接

```bash
ssh -T git@github.com
```

具体主机名按远程平台调整。不要将私钥上传到代码托管平台，也不要将私钥提交到仓库。

## 22. Remote：远程仓库管理

```bash
# 查看远程仓库名称
git remote

# 查看远程仓库地址（fetch / push）
git remote -v

# 查看指定远程仓库详情
git remote show origin

# 添加远程仓库
git remote add origin <url>

# 删除远程仓库关联（不会删除服务器上的仓库）
git remote remove origin
# 旧写法
git remote rm origin

# 修改远程仓库名称
git remote rename old-name new-name

# 修改远程仓库地址
git remote set-url origin <new-url>
```

## 23. Fetch：获取远程更新

### 23.1 基本用法

```bash
# 获取 origin 的更新
git fetch origin

# 只获取指定远程分支
git fetch origin main

# 获取并清理已被远程删除的远程跟踪引用
git fetch --prune origin
```

`fetch` 会下载远程新增对象并更新远程跟踪引用，但不会自动把远程分支合并到当前本地分支。

### 23.2 查看远程分支

```bash
git branch -r
git branch -a
```

远程跟踪分支例如：

```text
origin/main
origin/dev
```

### 23.3 基于远程分支创建本地分支

```bash
git switch -c dev --track origin/dev

# 也可以使用旧写法
git checkout -b dev origin/dev
```

### 23.4 手动整合远程更新

```bash
# 将远程跟踪分支合并到当前分支
git merge origin/main

# 或将当前分支变基到远程跟踪分支
git rebase origin/main
```

## 24. Pull：获取并整合

```bash
# 拉取当前分支对应的上游更新
git pull

# 指定远程和分支
git pull origin main

# 拉取时使用 Rebase 整合
git pull --rebase origin main

# 拉取并清理远程已删除分支的跟踪引用
git pull --prune
```

基本关系：

```bash
git pull
```

通常相当于：

```bash
git fetch
git merge <对应的远程跟踪分支>
```

若使用 `--rebase`，则相当于 Fetch 后执行 Rebase。

### 24.1 设置上游跟踪分支

```bash
# 设置本地 main 跟踪 origin/main
git branch --set-upstream-to=origin/main main

# 首次推送并建立上游关系
git push -u origin main
```

建立跟踪关系后，后续通常可以直接执行 `git pull` 和 `git push`。

## 25. Push：推送本地更新

```bash
# 推送本地 main 到远程 main
git push origin main

# 推送并设置上游跟踪关系
git push -u origin main

# 推送本地分支到远程不同名称的分支
git push origin local-branch:remote-branch

# 推送所有本地分支
git push --all origin

# 推送标签
git push origin <tag>
git push origin --tags

# 删除远程分支
git push origin --delete <branch>

# 删除远程标签
git push origin --delete <tag>
```

### 25.1 强制推送

```bash
git push --force origin <branch>
```

强制推送可能覆盖远程分支上其他人的提交，必须谨慎使用。若确实需要推送经过确认的历史改写，通常优先考虑：

```bash
git push --force-with-lease
```

它会检查远程引用是否仍处于本地预期的位置，降低意外覆盖他人更新的风险，但仍然属于改写远程历史的操作。

### 25.2 Push 的来源与目标

```bash
git push origin local-branch:remote-branch
```

格式是：

```text
本地来源分支 : 远程目标分支
```

Pull 的显式映射格式则是：

```bash
git pull origin remote-branch:local-branch
```

即远程来源分支到本地目标分支。

---

# 第五部分：常用工作流

## 26. 日常开发：修改、提交、推送

```bash
# 1. 查看当前状态
git status

# 2. 查看代码差异
git diff

# 3. 暂存本次准备提交的修改
git add <file>
# 或
git add .

# 4. 检查暂存区差异
git diff --cached

# 5. 提交
git commit -m "feat: add xxx"

# 6. 推送
git push
```

建议：提交前先看 `git status` 和 `git diff --cached`，确认本次提交范围和内容。

## 27. 从远程仓库开始协作

```bash
# 1. 克隆
git clone <url>
cd <project>

# 2. 查看分支与远程地址
git branch -a
git remote -v

# 3. 更新远程信息
git fetch origin

# 4. 创建功能分支
git switch -c feature/login

# 5. 修改、暂存、提交
git add .
git commit -m "feat: implement login"

# 6. 首次推送并设置 upstream
git push -u origin feature/login
```

## 28. 功能分支开发与合并

一种常见的分支策略：

- `main` / `master`：保持稳定，用于发布；
- `dev`：日常集成开发分支；
- `feature/*`：功能开发分支；
- `bugfix/*`：普通 Bug 修复分支；
- `hotfix/*`：紧急线上修复分支。

示例：

```bash
# 从 dev 创建功能分支
git switch dev
git pull
git switch -c feature/order

# 开发并提交
git add .
git commit -m "feat: implement order"

# 切回 dev 并更新
git switch dev
git pull

# 合并功能分支
git merge --no-ff feature/order

# 推送集成结果
git push

# 删除已合并的本地功能分支
git branch -d feature/order
```

也可以采用 Pull Request / Merge Request 方式进行代码评审，再合并到目标分支。

## 29. 临时切换任务：Stash 工作现场

```bash
# 保存未完成工作
git stash push -m "wip: order page"

# 切换到其他分支处理任务
git switch hotfix/login

# 处理完成后切回原分支
git switch feature/order

# 恢复现场
git stash pop
```

如果需要多次尝试恢复，使用 `git stash apply`，确认不再需要后再 `git stash drop`。

## 30. Bug 修复与回迁

### 30.1 从稳定分支创建 Bug 分支

```bash
git switch main
git switch -c bugfix/payment
```

修复并提交后，合并回目标分支：

```bash
git switch main
git merge --no-ff bugfix/payment
```

### 30.2 将某个修复提交复制到其他分支

例如 Bug 在 `main` 上修复，需要同步到 `dev`：

```bash
# 找到修复提交 SHA
git log main --oneline

# 切换到 dev
git switch dev

# 只复制这个修复提交
git cherry-pick <fix-commit-sha>
```

如果目标分支需要整个功能分支的所有提交，应考虑 Merge，而不是逐个 Cherry-pick。

## 31. 同步远程更新

更可控的方式：

```bash
# 先获取远程变化
git fetch origin

# 查看本地与远程分支关系
git log --oneline --graph --decorate --all

# 合并远程更新
git merge origin/main

# 或者整理本地提交到远程更新之后
git rebase origin/main

# 确认后推送
git push
```

若团队约定使用 Rebase：

```bash
git pull --rebase
```

## 32. 撤销与恢复场景速查

| 场景 | 推荐命令 | 说明 |
|---|---|---|
| 工作区文件改乱，未暂存 | `git restore <file>` | 恢复到暂存区版本；没有暂存版本时通常恢复到 HEAD |
| 已暂存，但还没提交 | `git restore --staged <file>` | 取消暂存，不丢弃工作区修改 |
| 已暂存且要丢弃文件修改 | 先 `git restore --staged <file>`，再 `git restore <file>` | 两步操作，注意会丢弃工作区修改 |
| 最近提交说明写错 | `git commit --amend` | 改写最近提交 |
| 本地提交还没推送，想撤回但保留修改 | `git reset --soft HEAD~1` | 修改保留在暂存区 |
| 本地提交还没推送，撤回并取消暂存 | `git reset HEAD~1` | 默认 mixed |
| 本地提交和文件修改都要丢弃 | `git reset --hard HEAD~1` | 危险操作 |
| 已推送提交需要撤销 | `git revert <commit>` | 创建反向提交 |
| 临时保存工作 | `git stash` | 保存工作现场 |
| 错误提交放错分支 | 创建新分支保存，再 Reset 原分支 | 避免丢失提交 |
| 误删本地分支 | `git reflog` 后 `git branch <name> <sha>` | 找到原分支最后提交 |
| Reflog 找不到提交 | `git fsck --unreachable` | 查找尚未清理的不可达对象 |
| 只需要另一个分支的部分提交 | `git cherry-pick <sha>` | 将指定提交应用到当前分支 |
| 不知道哪个提交引入 Bug | `git bisect` | 二分定位问题提交 |

### 32.1 错误提交放错分支

原资料中的处理思路：先用新分支保存当前提交，再把原分支重置回正确位置。

```bash
# 当前分支处于错误提交位置，先创建分支保存
git branch feature

# 将原分支重置到正确的提交
git reset --hard <last-good-commit>

# 切换到新分支，继续保留错误提交上的工作
git switch feature
```

执行 `reset --hard` 前必须确认工作区和暂存区没有需要保留的额外修改。

## 33. 发布版本工作流

```bash
# 1. 确认发布分支处于正确提交
git status
git log --oneline --decorate -10

# 2. 创建附注标签
git tag -a v1.0.0 -m "Release v1.0.0"

# 3. 推送发布分支
git push origin main

# 4. 推送发布标签
git push origin v1.0.0
```

如果标签需要指向某个历史提交：

```bash
git tag -a v1.0.0 <commit-sha> -m "Release v1.0.0"
```

---

# 第六部分：命令索引

## 34. 高频命令总表

| 分类 | 命令 | 用途 |
|---|---|---|
| 仓库 | `git init` | 初始化仓库 |
| 仓库 | `git clone` | 克隆远程仓库 |
| 配置 | `git config` | 配置 Git |
| 状态 | `git status` | 查看文件状态 |
| 差异 | `git diff` | 查看文件差异 |
| 暂存 | `git add` | 添加到暂存区 |
| 提交 | `git commit` | 创建提交 |
| 历史 | `git log` | 查看提交历史 |
| 历史 | `git show` | 查看提交或对象 |
| 文件 | `git rm` | 删除并暂存删除操作 |
| 文件 | `git mv` | 移动或重命名 |
| 分支 | `git branch` | 查看、创建、删除和移动分支 |
| 分支 | `git switch` | 切换分支 |
| 分支 | `git checkout` | 旧式多用途检出命令 |
| 合并 | `git merge` | 合并分支 |
| 变基 | `git rebase` | 重新应用提交到新基底 |
| 挑选 | `git cherry-pick` | 复制指定提交变更 |
| 撤销 | `git reset` | 移动分支指针并重置区域 |
| 撤销 | `git revert` | 创建反向提交 |
| 暂存现场 | `git stash` | 临时保存工作现场 |
| 标签 | `git tag` | 管理版本标签 |
| 远程 | `git remote` | 管理远程仓库 |
| 远程 | `git fetch` | 获取远程更新 |
| 远程 | `git pull` | 获取并整合远程更新 |
| 远程 | `git push` | 推送本地更新 |
| 恢复 | `git reflog` | 查看引用操作历史 |
| 恢复 | `git fsck` | 检查对象并查找不可达对象 |
| 排错 | `git bisect` | 二分定位引入 Bug 的提交 |
| 排错 | `git blame` | 查看行级修改来源 |
| 搜索 | `git grep` | 在受 Git 管理的内容中搜索 |
| 打包 | `git archive` | 导出指定版本的文件归档 |

## 35. 原资料中的其他常见命令

### 35.1 grep：搜索代码

```bash
# 在工作区搜索匹配内容
git grep "keyword"

# 搜索指定提交中的内容
git grep "keyword" <commit>
```

### 35.2 archive：导出归档

```bash
# 导出当前版本归档（格式和输出路径可按需指定）
git archive --format=zip --output=project.zip HEAD
```

### 35.3 whatchanged

```bash
git whatchanged <file>
```

原资料将其列为查看文件历史的旧命令。日常更推荐使用：

```bash
git log --follow -- <file>
```

---

# 第七部分：关键概念对照与注意事项

## 36. 高频概念对比

| 概念 | 核心区别 |
|---|---|
| 工作区 vs 暂存区 | 工作区是实际文件；暂存区是下一次提交的候选快照 |
| 暂存区 vs 本地仓库 | `add` 更新暂存区；`commit` 将暂存区内容形成提交 |
| 本地分支 vs 远程跟踪分支 | 本地分支用于本地开发；远程跟踪分支记录最近获取到的远程状态 |
| Fetch vs Pull | Fetch 只获取更新；Pull 还会整合到当前分支 |
| Merge vs Rebase | Merge 保留分叉合并关系；Rebase 重放提交并改写提交 ID |
| Merge vs Cherry-pick | Merge 整合分支历史；Cherry-pick 只应用指定提交 |
| Reset vs Revert | Reset 移动当前分支指针；Revert 创建反向提交 |
| Apply vs Pop | Apply 恢复 stash 但保留记录；Pop 成功恢复后删除记录 |
| Lightweight Tag vs Annotated Tag | 轻量标签是引用；附注标签是带元信息的标签对象 |
| `HEAD^` vs `HEAD~` | `^n` 选择父提交；`~n` 沿第一父链移动 n 代 |
| `git rm` vs `git rm --cached` | 前者删除工作区文件并暂存删除；后者只从索引移除、保留本地文件 |

## 37. 操作风险

### 37.1 可能丢失未提交修改的命令

执行前先检查：

```bash
git status
```

特别谨慎使用：

```bash
git reset --hard
git restore .
git checkout -- .
git clean -fd
git stash clear
```

这些命令可能丢弃未提交内容或删除未追踪文件。

### 37.2 可能改写共享历史的命令

```bash
git commit --amend
git rebase
git reset
git push --force
```

对已经推送并被他人依赖的提交进行历史改写，可能影响团队成员的本地分支。共享历史需要优先考虑协作安全。

### 37.3 删除分支与提交对象

```bash
git branch -d <branch>
git branch -D <branch>
```

两者都删除分支引用：

- `-d`：要求分支已合并，避免误删尚未合并的提交；
- `-D`：强制删除引用，不检查是否已合并。

删除引用不意味着 Commit 对象立即消失。误删后优先通过 Reflog 查找；必要时使用 FSCK 查找不可达对象。恢复后应尽快创建新的分支引用。

---


# 第八部分：实际使用中的常见问题与处理

本部分按“现象 → 判断 → 处理 → 注意事项”组织。遇到问题时，先执行 `git status`、`git branch -avv` 和 `git log --oneline --graph --decorate --all -n 20`，确认当前分支、工作区状态和提交关系，再执行会改变历史或删除文件的命令。

## 38. 先做故障诊断：确认当前 Git 状态

```bash
# 当前分支、暂存区、工作区和未跟踪文件
git status

# 当前分支名称；游离态时通常输出 HEAD
git branch --show-current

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

## 39. 游离态（Detached HEAD）相关问题

### 39.1 切换到历史提交后，提示 HEAD detached

**原因：** 检出了 Commit、Tag 或远程跟踪分支对应的提交，而不是本地分支。

```bash
git status
git switch --detach <commit>
```

如果只是查看历史代码，无需处理，直接查看即可。需要继续开发时：

```bash
git switch -c feature/from-old-commit
```

### 39.2 游离态下提交后切换分支，提交看不到了

**原因：** 游离态提交没有自动推进某个分支引用。切走后，普通分支日志中自然看不到它。

**处理：**

```bash
# 找到刚才游离态下的提交
git reflog

# 根据 SHA 创建分支，固定住提交
git branch rescue-detached <commit-sha>
git switch rescue-detached
```

若 Reflog 无法找到，再参考第 18 章使用 `git fsck --full --no-reflogs --unreachable` 搜索不可达提交。

## 40. 工作区与暂存区问题

### 40.1 修改了文件，但 git status 没有显示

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
- 文件已被其他规则排除，或被设置为 assume-unchanged / skip-worktree。

如果文件被忽略但确实需要强制加入：

```bash
git add -f <file>
```

如果文件已被跟踪，后来新增 `.gitignore` 规则，忽略规则不会自动取消跟踪，需要先从索引移除：

```bash
git rm --cached <file>
git commit -m "stop tracking generated file"
```

### 40.2 git add 之后，发现暂存了不该提交的文件

```bash
# 取消某个文件的暂存，保留工作区修改
git restore --staged <file>

# 取消全部暂存，保留工作区修改
git restore --staged .
```

旧写法：`git reset HEAD <file>`。取消暂存不会删除文件内容。

### 40.3 只想提交一个文件中的部分修改

```bash
git add -p <file>
```

按交互提示选择要暂存的代码块。之后检查：

```bash
git diff --cached
git diff
```

前者查看已暂存内容，后者查看尚未暂存的内容。必要时可以使用 `s` 拆分代码块、`e` 手动编辑补丁。

### 40.4 想撤销工作区修改，但保留已经暂存的内容

```bash
# 撤销指定文件未暂存的修改
git restore <file>

# 撤销所有未暂存修改（危险，先检查）
git restore .
```

`git restore <file>` 默认用暂存区内容覆盖工作区文件。如果文件尚未暂存，通常相当于恢复到最近一次提交的版本；如果文件已经暂存，则恢复到暂存区版本。

### 40.5 删除文件后，如何恢复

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

## 41. 提交与分支操作问题

### 41.1 提交到了错误的分支

如果提交尚未推送，先在当前提交上创建正确分支，再将原分支移回原位置：

```bash
# 当前错误分支上，先保存包含错误提交的状态
git branch feature/correct

# 切回原分支，将其重置到错误提交之前的正确位置
git switch <original-branch>
git reset --hard <correct-base>
```

注意：`reset --hard` 会重置当前分支、暂存区和工作区。执行前确认工作区没有需要保留的修改，并确认 `<correct-base>` 正确。如果错误提交已经推送并被他人使用，通常优先考虑 `git revert`，不要擅自重写共享历史。

### 41.2 分支切换失败，提示本地修改会被覆盖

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

### 41.3 删除分支时提示尚未合并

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

### 41.4 分支名称大小写修改后，Windows/macOS 上未正确识别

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

## 42. Merge、Rebase 与 Cherry-pick 冲突

### 42.1 合并冲突后，不知道 Git 处于什么状态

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

### 42.2 Rebase 冲突后，误以为应该执行 git commit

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

### 42.3 Cherry-pick 冲突后如何处理

```bash
# 解决冲突并暂存
git add <resolved-file>

# 继续挑选
git cherry-pick --continue

# 放弃本次挑选
git cherry-pick --abort
```

### 42.4 不知道当前整合操作是否还在进行

查看 `git status`。常见状态目录包括 `.git/MERGE_HEAD`、`.git/rebase-merge`、`.git/rebase-apply`、`.git/CHERRY_PICK_HEAD`，但通常应优先使用 `git status` 判断，不建议手动删除这些状态文件来“解除冲突”。

## 43. 远程仓库与推送问题

### 43.1 Push 被拒绝：non-fast-forward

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

### 43.2 提示没有 upstream / 当前分支没有跟踪信息

首次推送时建立上游关系：

```bash
git push -u origin <branch>
```

之后通常可直接使用 `git pull` 和 `git push`。查看跟踪关系：

```bash
git branch -vv
```

### 43.3 本地看不到远程新分支

远程分支不会在所有场景下自动刷新。先获取远程引用：

```bash
git fetch origin
git branch -r
```

基于远程跟踪分支创建本地分支：

```bash
git switch -c feature/x --track origin/feature/x
```

### 43.4 远程分支已经删除，本地仍然显示 origin/xxx

远程跟踪分支是本地上次 Fetch 得到的状态，不会在远程删除时自动立即消失：

```bash
git fetch --prune origin
```

也可以设置默认自动清理：

```bash
git config --global fetch.prune true
```

注意：清理的是本地过期的远程跟踪引用，不会删除远程仓库中的分支，也不会删除同名本地分支。

### 43.5 远程地址配置错误或需要更换仓库

```bash
# 查看当前远程地址
git remote -v

# 修改 origin 地址
git remote set-url origin <new-url>

# 添加另一个远程仓库
git remote add upstream <url>
```

修改前确认 fetch 和 push 地址是否符合预期，避免把代码推送到错误仓库。

### 43.6 SSH 权限或认证失败

```bash
# 检查 SSH 认证（以 GitHub 为例）
ssh -T git@github.com

# 检查远程 URL
git remote -v
```

常见原因包括：公钥未添加到代码托管平台、使用了错误的 SSH 私钥、SSH Agent 未加载密钥、远程 URL 使用了错误账号或协议。不要把私钥内容、访问令牌或密码提交到仓库或粘贴到日志中。

## 44. Stash、恢复与撤销问题

### 44.1 git stash pop 冲突了，stash 会不会丢

如果 `stash pop` 因冲突无法完整应用，Git 通常会保留该 stash 记录。先检查：

```bash
git status
git stash list
```

解决冲突并确认内容正确后，再决定是否删除对应 stash。重要现场建议先使用 `git stash apply`，确认恢复成功后再手动 `git stash drop`。

### 44.2 忘记 stash 对应哪次工作

```bash
git stash list
git stash show --stat stash@{0}
git stash show -p stash@{0}
```

使用 `git stash push -m "说明"` 添加清晰描述，避免多个 stash 难以区分。

### 44.3 已经 commit，但还没有 push，想撤回提交

按是否保留修改选择：

```bash
# 撤销提交，保留修改在暂存区
git reset --soft HEAD~1

# 撤销提交，保留修改在工作区（取消暂存）
git reset --mixed HEAD~1

# 撤销提交并丢弃修改（危险）
git reset --hard HEAD~1
```

### 44.4 提交已经 push，想撤销

共享分支通常使用 `revert` 创建反向提交：

```bash
git revert <commit-sha>
git push
```

这样不会删除已有提交历史。只有在明确获得协作方同意、确认没有他人基于该历史继续工作时，才考虑重写远程历史。

### 44.5 误执行 reset --hard，如何尝试恢复

先不要继续大量提交、清理对象或执行 GC。检查：

```bash
git reflog
```

找到 reset 前的提交后，先创建救援分支：

```bash
git branch rescue-before-reset <commit-sha>
```

如果丢失的是尚未提交、也未暂存的工作区修改，Git 通常没有保存这些内容，Reflog 也无法保证恢复。可尝试 IDE 本地历史、文件系统备份或其他副本。

## 45. 文件、换行符与提交差异问题

### 45.1 Windows 与 Linux 之间出现大量换行符变更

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

### 45.2 git diff 看不到已经 add 的修改

这是正常行为：普通 `git diff` 比较工作区与暂存区；已暂存内容需要使用：

```bash
git diff --cached
# 等价常见写法
git diff --staged
```

### 45.3 文件被标记为修改，但肉眼看不出差异

可能是换行符、文件权限、编码、空白字符或大小写变化：

```bash
git diff -- <file>
git diff --ignore-space-at-eol -- <file>
git diff --summary
```

不要在未确认原因前直接丢弃差异。对可执行文件权限的变化，也应判断是否符合项目预期。

## 46. 常见问题处理决策表

| 遇到的问题 | 优先检查 | 常用处理 | 主要风险 |
|---|---|---|---|
| 提示 HEAD detached | `git status`、`git branch --show-current` | 需要开发则 `git switch -c <branch>` | 切走后游离态提交没有分支引用 |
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

---

# 附录：推荐的日常命令组合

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

**学习主线：**

```text
理解对象模型（Blob / Tree / Commit）
        ↓
理解工作区、暂存区和本地仓库
        ↓
理解 HEAD、分支指针和提交图
        ↓
掌握 add / commit / diff / log
        ↓
掌握 branch / merge / rebase / cherry-pick
        ↓
掌握 reset / revert / restore / stash
        ↓
掌握 remote / fetch / pull / push
        ↓
掌握 tag / reflog / fsck / bisect
        ↓
形成日常开发、协作、发布和故障恢复工作流
```

# 附录：java 调用Git命令

## GitExecutor： 执行命令行工具类

```java
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

public class GitExecutor {

    private final File workDir;
    private final long timeoutSeconds;

    public GitExecutor(String repoPath, long timeoutSeconds) {
        this.workDir = new File(repoPath);
        this.timeoutSeconds = timeoutSeconds;
    }

    public static void main(String[] args) {
        String repoPath = "."; // 替换为你的本地 Git 仓库路径
        GitExecutor git = new GitExecutor(repoPath, 30);

        try {
            // 1. 查看仓库状态
            CommandResult status = git.execute("status", "-s");
            System.out.println("退出码: " + status.exitCode);
            System.out.println("状态输出:\n" + (status.stdout.isEmpty() ? "(无变更)" : status.stdout));
            if (!status.stderr.isEmpty()) {
                System.err.println("错误输出:\n" + status.stderr);
            }

            // 2. 查看最近 3 条提交记录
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
            throw new IllegalArgumentException("无效的仓库目录: " + workDir.getAbsolutePath());
        }

        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(Arrays.asList(gitArgs));

        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(workDir);
        // 如果需要避免交互式弹窗卡死（例如输入账号密码）
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");

        Process process = pb.start();

        StringBuilder stdout = new StringBuilder();
        StringBuilder stderr = new StringBuilder();

        // 异步读取 stdout 和 stderr，防止缓冲区满导致进程阻塞
        Thread outReader = new Thread(() -> readStream(process.getInputStream(), stdout));
        Thread errReader = new Thread(() -> readStream(process.getErrorStream(), stderr));
        outReader.start();
        errReader.start();

        boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            outReader.join(1000);
            errReader.join(1000);
            throw new RuntimeException("Git 命令执行超时: " + String.join(" ", command));
        }

        outReader.join();
        errReader.join();

        return new CommandResult(
                process.exitValue(),
                stdout.toString().trim(),
                stderr.toString().trim()
        );
    }

    private void readStream(java.io.InputStream inputStream, StringBuilder target) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                target.append(line).append(System.lineSeparator());
            }
        } catch (IOException e) {
            target.append("读取输出流失败: ").append(e.getMessage());
        }
    }

    public static class CommandResult {
        public final int exitCode;
        public final String stdout;
        public final String stderr;

        public CommandResult(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }

        public boolean isSuccess() {
            return exitCode == 0;
        }
    }
}
```

## GitAllCommitsFinder：提取所有提交信息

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
                System.out.println("Message:\n" + info.message);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public List<CommitInfo> findAllCommits() throws IOException, InterruptedException {
        Set<String> commitHashes = new LinkedHashSet<>();

        // 1. 所有分支、标签、Stash 等可达提交（只取 commit，避免混入 blob/tree 对象哈希）
        GitExecutor.CommandResult revList = git.execute("rev-list", "--all");
        collectLines(revList.stdout, commitHashes);

        // 2. reflog 中记录的所有提交哈希
        GitExecutor.CommandResult reflog = git.execute("reflog", "--format=%H");
        collectLines(reflog.stdout, commitHashes);

        // 3. 悬空提交（不在任何引用和 reflog 中，但仍在对象库中）
        GitExecutor.CommandResult fsck = git.execute("fsck", "--unreachable", "--no-reflogs", "--no-progress");
        for (String line : fsck.stdout.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("unreachable commit ")) {
                String hash = trimmed.substring("unreachable commit ".length()).trim();
                if (!hash.isEmpty()) {
                    commitHashes.add(hash);
                }
            }
        }

        // 4. 分批查询每个提交的日期与提交信息（使用分隔符避免多行提交信息破坏解析）
        List<CommitInfo> result = new ArrayList<>();
        if (commitHashes.isEmpty()) {
            return result;
        }

        List<String> hashList = new ArrayList<>(commitHashes);
        int batchSize = 200; // 避免单次参数过长触发系统命令行长度限制
        String fieldSep = "\u001F"; // ASCII Unit Separator
        String recordSep = "\u001E"; // ASCII Record Separator

        for (int i = 0; i < hashList.size(); i += batchSize) {
            List<String> batch = hashList.subList(i, Math.min(i + batchSize, hashList.size()));
            List<String> args = new ArrayList<>();
            args.add("show");
            args.add("-s");
            args.add("--date=iso");
            args.add("--format=" + String.join("%x1f", "%H", "%ad", "%B") + "%x1e");
            args.addAll(batch);

            GitExecutor.CommandResult showRes = git.execute(args.toArray(new String[0]));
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
                    String msg = parts.length > 2 ? parts[2].trim() : "";
                    if (!hash.isEmpty()) {
                        result.add(new CommitInfo(hash, date, msg));
                    }
                }
            }
        }

        return result;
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
        public final String message;

        public CommitInfo(String hash, String date, String message) {
            this.hash = hash;
            this.date = date;
            this.message = message;
        }

        @Override
        public String toString() {
            return String.format("%s | %s | %s", hash, date, message);
        }
    }
}
```

