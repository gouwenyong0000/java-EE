# Git 学习笔记｜原理、实操命令与团队工作流

**日常开发与故障排查手册**　[按命令查](#ch39) · [按报错查](#ch51) · [撤销改动](#ch37) · [抢救数据](#ch52) · [面试自测](#ch53)

<a id="tasks"></a>

## 按场景查找

| 主题 | 常见任务 | 操作与验证 |
| --- | --- | --- |
| [#对象模型](#ch3) | 暂存后再编辑，提交的是哪一版 | [三区示例](#ch2) · [三版本实验](#s10-4) · [对象哈希碰撞](#hash-collision) |
| [#生产配置](#production-config) | 配置公司账号、行尾、忽略规则与同步策略 | [多账号](#cfg-id) · [跨平台](#cfg-eol) · [忽略规则](#cfg-ignore) · [拉取与推送](#cfg-sync) |
| [#提交](#ch9) | 只提交部分改动，或补上遗漏文件 | [分块暂存](#s45-3) · [修正最近一次提交](#s9-3) |
| [#历史查询](#s10-2) | 查代码演进，或找回切换前的位置 | [log 与 reflog 对比](#s10-2) · [按代码查提交](#log-query) · [按操作查位置](#reflog-query) |
| [#分支](#ch11) | 同步主干，选择合并、变基或挑选提交 | [对照提交图](#s14-5) · [同步主干](#ch36) |
| [#冲突](#ch47) | 判断 ours 和 theirs 分别是哪一版 | [核对索引阶段](#s12-4) · [选错版本后恢复](#s52-10) |
| [#远程协作](#ch21) | 推送被拒绝，判断是否出现分叉 | [查看两侧提交](#s48-1) · [检查推送租约](#s26-1) |
| [#回归排查](#ch20) | 找到引入故障的提交 | [按代码查历史](#log-query) · [二分测试](#s20-2) |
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
| [仓库治理](#part-5) | 专题、27–30 | [生产环境配置](#production-config)、Hooks、Worktree、大文件与敏感数据 |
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

**Git 用快照记录每个版本，用父提交关系串起历史。** 例如，项目里有 100 个文件，这次只改了一个。普通的 `git commit` 仍会记录暂存区中完整的项目状态，其余 99 个文件可以直接复用原来的内容。

以 `OrderService.java` 为例，提交 A 实现订单总价计算，B 增加优惠券支持，C 修复折扣计算错误。假设当前检出的是 `main` 分支，最新提交为 C。

```text
提交历史    A ←────── B ←────── C ←── main ←── HEAD
            │         │         │
            ↓         ↓         ↓
根 Tree     T1        T2        T3
```

- **横向看历史**。C 的 `parent` 指向 B，B 的 `parent` 指向 A。根提交没有父提交，普通非根提交有一个父提交，合并提交有两个或更多父提交。
- **纵向看快照**。每个提交的 `tree` 字段指向对应的根 Tree。沿 T2 和 T3 中的文件路径找到两个版本的 `OrderService.java`，就能比较修复折扣错误时改了哪些代码。

| 要解决的问题 | Git 的做法 | 对应章节 |
| --- | --- | --- |
| 这次提交包含什么？ | 索引记录准备提交的项目状态，可以只暂存文件中的部分改动 | [第 2 章](#ch2) |
| 提交后如何还原文件？ | 从提交找到根目录树，再按路径找到文件内容。内容相同的对象可以复用 | [第 3 章](#ch3) |
| 怎样找到之前的版本？ | 分支名定位提交，提交中的父节点记录连接成历史 | [第 4 章](#ch4) |
| 数据保存在何处？ | Git 目录保存对象、引用、索引和配置等数据 | [第 5 章](#ch5) |

<a id="ch2"></a>

### 2. Git 的三个本地区域与远程仓库

- **工作区（Working Tree）**：磁盘上正在编辑的文件。
- **暂存区（Index）**：记录下一次普通提交要保存的内容。
- **本地仓库（Local Repository）**：保存对象和提交历史。当前检出的版本由 `HEAD` 定位。
- **远程仓库（Remote Repository）**：与本地仓库交换提交、供团队共享版本的另一个仓库，常用别名为 `origin`。

#### 2.1 数据流转图

沿 **工作区 → 暂存区 → 本地仓库 → 远程仓库** 看一次提交如何共享。虚线表示跨区操作，Stash 用于临时保存现场。图中省略 `git` 前缀和路径参数。

```mermaid
%%{init: {"flowchart":{"curve":"basis","nodeSpacing":80,"rankSpacing":62,"padding":14,"wrappingWidth":240},"themeVariables":{"fontSize":"15px"}}}%%
flowchart TB
    W("工作区")
    I("暂存区")
    L("本地仓库")
    R("远程仓库")
    S("本地临时记录<br/>Stash")

    W -->|"add / add -p<br/>rm / mv"| I
    I -->|"commit /<br/>commit --amend"| L
    L -->|"push"| R
    R -->|"fetch / pull<br/>首次获取：clone"| L
    L -->|"restore --staged<br/>reset HEAD -- 文件"| I
    I -->|"restore"| W
    W -.->|"commit -a<br/>（自动暂存）"| L
    L -.->|"restore --source=HEAD<br/>switch / reset --hard"| W
    W -->|"stash push"| S
    S -->|"stash apply / pop"| W

    style W fill:#EAF2FF,stroke:#6091CE,color:#183D72,stroke-width:1.5px
    style I fill:#FFF4D9,stroke:#D3A242,color:#734B0B,stroke-width:1.5px
    style L fill:#E2F5EA,stroke:#55A87D,color:#185C3B,stroke-width:1.5px
    style R fill:#F0EAFF,stroke:#9276D4,color:#4D3385,stroke-width:1.5px
    style S fill:#FCEAF1,stroke:#D482A4,color:#843859,stroke-width:1.5px
    linkStyle 0,1,2 stroke:#386CA7,stroke-width:2px
    linkStyle 3,4,5 stroke:#61738B,stroke-width:1.5px
    linkStyle 6,7 stroke:#657E94,stroke-width:1.5px,stroke-dasharray:5 4
    linkStyle 8,9 stroke:#B66386,stroke-width:1.5px
```

**虚线简化了跨区操作。** 箭头只标出起点和终点，暂存区是否更新取决于具体命令。

- **工作区 → 本地仓库**：`commit -a` 先自动暂存已跟踪文件的修改和删除，再连同已有暂存内容一起提交。未跟踪的新文件不会自动加入。
- **本地仓库 → 工作区**：`restore --source=HEAD -- <file>` 默认只还原指定的工作区文件，保留索引。`switch` 按需更新索引和工作区，`reset --hard` 则将两者重置到目标版本，可能丢失未提交的修改。

**反向操作各自独立。** `fetch` 更新本地的远程跟踪引用，通常不改变当前分支。`restore --staged` 默认从 HEAD 还原索引，保留工作区修改。`restore` 默认从索引还原工作区，会覆盖未暂存的编辑。

| 其他操作 | 影响范围 |
| --- | --- |
| 分块暂存与文件操作 | `add -p` 选择部分改动；`rm`、`mv` 同时修改工作区和索引。 |
| 调整提交 | `commit -a` 自动暂存已跟踪文件的修改和删除后提交；`commit --amend` 替换最近一次提交。 |
| 取消暂存与还原 | `reset HEAD -- <file>` 只重置该路径的索引条目；`restore --source=HEAD -- <file>` 默认只覆盖工作区文件。 |
| 切换与重置 | `switch` 按需更新索引和工作区；`reset --hard` 会重置两者，可能丢失未提交的修改。 |
| 远程协作 | `clone` 创建本地仓库并通常检出初始版本；`pull` 获取更新后再整合到当前分支。 |
| 临时保存 | `stash push` 保存现场；`stash apply` 恢复并保留记录，`stash pop` 恢复成功后删除记录。加 `--index` 可尝试恢复原暂存状态。 |

**例子：订单折扣从 9 折改为 8 折，暂存后又改为 7 折。** 假设本地和远端最初都是 9 折，期间没有其他人推送。

| 操作完成后 | 工作区 | 暂存区 | 本地 main | 远端 main |
| --- | --- | --- | --- | --- |
| 改为 8 折并暂存 | 8 折 | 8 折 | 9 折 | 9 折 |
| 再改为 7 折，未暂存 | 7 折 | 8 折 | 9 折 | 9 折 |
| 普通提交 | 7 折 | 8 折 | 8 折 | 9 折 |
| 推送成功 | 7 折 | 8 折 | 8 折 | 8 折 |

团队从远端获取的是 **8 折**，未暂存的 **7 折**仍留在你的工作区。

#### 2.2 差异比较简图

以上表第二行为例，当前提交是 9 折，暂存区是 8 折，工作区是 7 折。箭头从比较基准指向目标版本，三条命令都只查看差异。

```text
git diff --cached    HEAD（9 折） ──→ 暂存区（8 折）
git diff             暂存区（8 折）──→ 工作区（7 折）
git diff HEAD        HEAD（9 折） ──→ 工作区（7 折）
```

提交前用 `git diff --cached` 核对将要提交的改动，用 `git diff` 检查哪些修改会留在工作区。`git diff HEAD` 只显示首尾的净差异，不能单独判断暂存区里有什么。

[选择提交范围](#s9-3) · [比较与恢复](#s10-1) · [验证三个版本](#s10-4) · [远程同步](#ch24)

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
| **内容寻址** | 对象 ID 由类型、内容长度和对象内容决定。文件名属于 Tree 条目，不参与普通文件 Blob 的计算。 |
| **对象不可变** | 修改文件并重新暂存时，Git 让索引指向新内容对应的 Blob，原 Blob 保持不变。 |
| **相同对象可复用** | 类型和内容相同的对象会得到相同对象 ID，因此多个 Tree 或 Commit 可以引用同一个对象。 |
| **存储形式可优化** | 对象可以作为松散对象存放在 `.git/objects/`，也可以被打包到 `.git/objects/pack/` 中；压缩和打包不改变对象之间的逻辑关系。 |

**对象 ID 如何计算？**

Git 先给内容加上对象头，再对两者一起计算哈希。对象头标明类型和内容长度。

```text
对象类型 + 空格 + 内容长度 + NUL 分隔符 + 对象内容
```

例如，`hello world` 不带末尾换行时占 11 字节。作为 Blob 保存时，参与哈希计算的字节如下。

```text
blob 11\0hello world
```

其中 `\0` 表示一个 NUL 字节，不是两个普通字符。对象内容或对象类型发生变化，计算出的对象 ID 通常也会变化。

用 `git rev-parse --show-object-format` 查看当前仓库的哈希算法。SHA-1 和 SHA-256 的完整 ID 分别有 40 位和 64 位十六进制数字。Git 在压缩前计算 ID，因此重新打包不会改变对象 ID。

<a id="hash-collision"></a>

##### 3.1.3 哈希相同，Git 怎么处理？

**哈希碰撞（Hash Collision，也称哈希冲突）指两个不同的 Git 对象在同一哈希算法下得到相同的完整 ID。** Blob、Tree、Commit 和 Tag 都可能发生碰撞。Git 在接收对象包时一旦检测到碰撞，就会中止处理该包，保留本地已有对象。

**例子：本地已有 A，又收到同 ID 的 B。** 假设 A 和 B 都是 100 字节的 Blob，完整对象 ID 都是 H，但第 50 个字节不同。以已有仓库中的 `git index-pack` 为例，检查过程如下。

```text
收到 B，按完整 ID H 查询本地对象库
├─ 未找到 H → 继续常规校验
└─ 找到 A   → 比较对象类型和字节长度
              ├─ 不同 → 报错，中止处理该包
              └─ 相同 → 比较还原后的内容字节
                         ├─ 完全一致 → 同一个对象，继续处理
                         └─ 存在差异 → 报错，中止处理该包
```

本例中，类型和长度检查都通过了，最后比较内容时才发现差异。`index-pack` 会报告 `SHA1 COLLISION FOUND WITH <H> !` 并退出。**A 不会被覆盖，B 也不会作为第二个 H 被接纳。** 如果这一步发生在 `git fetch` 期间，本次抓取会失败。

**为什么不能把 B 另存为 H-1？** 例如，某个 Tree 里的 `a.txt` 指向 H。如果 A 和 B 共用 H，检出时就无法确定该写入哪份内容。即使磁盘上另起文件名，Tree 仍然只引用 H。Git 因此拒绝发生碰撞的对象，也不会为它临时切换哈希算法。

**两种容易混淆的情况**

- **短 ID 重名**：只有前几位相同，完整 ID 不同。用 `git rev-parse --disambiguate=a1b2c3d` 列出候选对象，再补足能唯一定位对象的前缀。
- **相同内容复用**：两个文件入库后的字节完全相同，可以共用一个 Blob。文件名由 Tree 记录，不影响 Blob ID。

**检测边界**。上图描述的是 `index-pack` 对本地已存在的同 ID 对象进行核对的路径。不能据此推断每次 `git add` 都会逐字节比较。使用带碰撞检测的 SHA-1 实现时，Git 还可在计算哈希时识别部分已知攻击模式。

**如何降低碰撞风险？**

SHA-1 的输出为 160 位，SHA-256 为 256 位，后者的抗碰撞能力更强。新项目可以先用一个测试仓库验证工具链是否支持 SHA-256。

```bash
git init --object-format=sha256 sha256-lab
git -C sha256-lab rev-parse --show-object-format  # 预期输出 sha256
```

**已有仓库需要单独规划迁移。** 重新执行 `git init` 或手改 `extensions.objectFormat` 都不能转换已有对象。Git 提供了 `extensions.compatObjectFormat` 等兼容机制，但 SHA-1 和 SHA-256 仓库目前仍不能直接互相推送和拉取。

迁移前，先用测试仓库验证团队能否克隆、推送并运行 CI。迁移后对象 ID 会变化，构建脚本里写死的提交 ID 也要更新。

**仓库防护与异常排查**

- **接收对象时**，客户端可设置 `fetch.fsckObjects=true` 检查抓取的对象。自建 Git 服务端可设置 `receive.fsckObjects=true` 检查推送进来的对象。这些检查用于发现格式或完整性问题，不能保证识别所有碰撞。
- **收到碰撞报错时**，先保留原仓库和完整报错，记录涉及的对象 ID，再联系来源方核对可信副本。运行 `git fsck --full` 可检查本地对象是否有效、引用的对象是否缺失。如果新对象已被拒收，本地可能只剩对象 A，因此检查通过也无法排除刚才发生的碰撞。

**如何区分哈希碰撞和合并冲突？**

哈希碰撞涉及不同对象共用同一个完整 ID。合并冲突（Merge Conflict）则表示 Git 无法自动整合两边的修改，例如双方改了同一行，或一方删除了另一方修改的文件。

如果 `merge` 或 `rebase` 因冲突暂停，先用 `git status` 找出冲突文件。手动解决后，用 `git add -- <file>` 暂存结果，决定删除文件时用 `git rm -- <file>`。全部解决后，根据当前操作执行 `git merge --continue` 或 `git rebase --continue`。

参考 [Git 对象格式与互操作限制](https://git-scm.com/docs/git-init)、[哈希算法迁移说明](https://git-scm.com/docs/hash-function-transition)、[对象检查配置](https://git-scm.com/docs/git-config)、[git fsck](https://git-scm.com/docs/git-fsck) 和 [index-pack 对同 ID 对象的检查](https://github.com/git/git/blob/master/builtin/index-pack.c)。

##### 3.1.4 对象、引用和索引的区别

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

**Blob 保存的是文件经过 Git 入库处理后的内容。** 执行 `git add` 时，Git 可能会转换行尾，因此 Blob 中的字节与工作区文件的字节可能不同。

> 例如，`.gitattributes` 中的 `*.java text eol=lf` 把 Java 文件标记为文本，并指定检出时使用 LF。假设工作区的 `Main.java` 使用 CRLF（`\r\n`），执行 `git add Main.java` 后，Blob 中的行尾会统一为 LF（`\n`），工作区文件仍保留 CRLF。
>
> 行尾转换规则可通过 `.gitattributes` 的 `text`、`eol` 属性和 Git 的 `core.autocrlf`、`core.eol` 配置控制，详见[跨平台行尾规则](#cfg-eol)。如果文件启用了自定义过滤器，`filter.<name>.clean` 也可能在暂存时改写入库内容。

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

**一棵 Tree 对应一级目录。** 要读取 `src/Main.java`，Git 先在根 Tree 中找到 `src` 指向的子 Tree，再从子 Tree 中找到 `Main.java` 指向的 Blob。每一级都只记录当前目录下的名称。

用 `git ls-tree HEAD` 查看根目录时，可以看到四列。下例用短 ID 示意。

```text
模式    类型  对象 ID  名称
100644  blob  a1b2c3d  README.md
040000  tree  e4f5a6b  src
```

Tree 实际保存**模式、名称和对象 ID**。上面的 `100644` 表示普通文件，`040000` 表示子目录。Git 可以根据模式推断类型，所以 `git ls-tree` 能多显示一列。

普通文件只区分可执行（`100755`）和不可执行（`100644`）。符号链接（`120000`）指向保存目标路径的 Blob，子模块（`160000`）记录另一个仓库中的提交 ID。

**设计原因：让目录按层级复用。** 如果整个项目只用一张清单，修改一个文件也会改变整张清单。按目录分层后，修改 `src/app/Main.java` 的内容，只需沿 `app/ → src/ → 根目录` 更新对应的 Tree，未变化的 `docs/` 等子树可以直接复用。比较两个快照时，遇到相同的子树 ID 就能跳过整个目录。

**实验中先建索引，再生成 Tree。** 上一节只写入了文件内容。下面用 `git update-index --cacheinfo` 把模式、Blob ID 和路径写入索引，再用 `git write-tree` 将索引中的目录结构保存为 Tree。日常使用 `git add` 即可建立文件对应的索引条目。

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

普通的 `git add` 只暂存文件。若项目需要保留空目录，可以在其中放入占位文件，例如 `.gitkeep`。这个名称只是约定。

<a id="s3-4"></a>

#### 3.4 Commit：保存提交快照并连接提交历史

Commit（提交对象）是一次提交的入口。它不直接保存项目中的所有文件正文，而是记录本次提交对应的根 Tree，以及它与父提交之间的关系。

**为什么要分开记录快照和历史？** 假设提交 B 修改了 A 中的一个文件，提交 C 又完全撤销了这次修改。A 和 C 的项目内容相同，可以共用一棵根 Tree。C 的父提交仍是 B，因此历史中能看到修改和撤销这两个步骤。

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

**发布信息可以独立于提交保存。** 例如，团队测试通过后给提交 C 补上版本说明和签名，C 的 ID 仍然不变。验证附注标签的签名可以确认标签内容及其指向的对象 ID。要判断 C 本身是否签名，还需单独验证提交。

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

**为什么提交后工作区仍有修改？** 在[三版本实验](#s10-4)中，`git add` 把内容 B 的 Blob ID 记入索引。随后写入 C 只改变工作区，因此普通提交生成的 Tree 仍引用 B。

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

切换到 `feature` 后，`HEAD` 改为指向 `feature`。两个分支的位置都没变，`main` 仍指向 C，`feature` 仍指向 E。

此时 `git log` 从 E 开始回溯。遇到合并提交时，默认沿各条父链查找。只想看当前分支的主线时，用 `git log --first-parent`。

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

切回 `main` 后，`git log` 默认从 `main` 出发，因此看不到 X。用 [`git reflog` 查切换前的位置](#reflog-query)，再按[第 44.2 节](#s44-2)给 X 建立分支。若找不到记录，转到[不可达提交排查](#s19-3)。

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

已有远程项目时，直接运行 `git clone <url> [<directory>]`。Git 会创建本地仓库，获取历史并通常检出远端默认分支。远程名默认为 `origin`，可用 `-o <name>` 指定其他名称。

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

### 7. Git 基础配置

日常开发先配置提交身份，再核对生效范围。服务器认证、团队协作策略和跨平台规则见[生产环境配置专题](#production-config)。

<a id="s7-1"></a>

#### 7.1 配置范围

- `--global` 对当前用户生效，适合个人默认值。
- `--local` 只对当前仓库生效，适合项目例外。在仓库中写入配置时默认使用该范围。
- `git -c <key>=<value> <command>` 只对本次调用生效。

<a id="s7-2"></a>

#### 7.2 设置提交身份

`user.name` 和 `user.email` 是提交署名。远程访问权限另由 SSH 或 HTTPS 凭证决定。

```bash
git config --global user.name "Your Name"
git config --global user.email "you@example.com"

# 仅在需要单独署名的项目中执行
git config --local user.email "you@company.example"
```

<a id="s7-3"></a>

#### 7.3 核对配置来源

```bash
git config --show-scope --show-origin --get user.email
git var GIT_AUTHOR_IDENT
```

第一条查看邮箱的配置范围和来源，第二条核对下一次提交默认使用的作者身份。需要直接编辑配置时，`git config --global -e` 打开个人配置，`git config --local -e` 打开仓库配置。

<a id="ch8"></a>

### 8. 忽略文件：.gitignore

`.gitignore` 告诉 Git 哪些未跟踪文件通常无需纳入版本控制。例如 Java 项目常用 `target/` 忽略 Maven 构建目录，用 `*.log` 忽略日志。

**已跟踪文件不会自动停止跟踪。** 详细的[匹配规则](#s8-1)、[项目模板](#s8-3)和[排查方法](#s8-4)集中在生产配置专题。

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

先看 `git status -s` 输出的前两列。对于普通的已跟踪文件，**左列看已暂存的改动，右列看未暂存的改动**。例如 `MM Main.java` 表示你暂存了修改，随后又编辑了同一个文件。遇到 `UU` 等冲突标记时，两列合起来描述冲突类型。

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

**暂存的是执行命令时选中的内容。** 例如，暂存 `Main.java` 后又改了一行，这一行会留在工作区。想把它也放进下一次普通提交，需要再次暂存。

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

**注意命令的作用范围。** 在 `src/` 下运行 `git add .` 只暂存该目录及其子目录的变更。运行不带路径的 `git add -A` 则会同时暂存仓库根目录下 `README.md` 等文件的变更。底层过程见 [Blob 与索引](#s3-2)。

<a id="s9-3"></a>

<a id="s2-1"></a>

#### 9.3 提交

普通提交使用整个索引。已分块暂存时，先复核 `git diff --cached`，再执行 `git commit` 或 `git commit -m "<message>"`。

用 `git add -p` 选好部分改动后，不要再追加 `-a` 或指定提交路径，否则原本留在工作区的编辑也可能被提交。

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

`git mv old new` 会移动文件并更新索引。提交保存的是改名前后的两份目录快照。比较快照时，Git 根据内容相似度推断重命名。如果改名时还重写了大部分内容，差异中可能显示为删除旧文件并新增文件。

`git mv old new` 在常见场景下等同于以下三条命令：

```bash
mv old new
git rm old
git add new
```

**手动删除已跟踪文件后，先用 `git status -s` 确认删除是否已暂存。**

- 要保留这次删除，执行 `git add -- <file>`，检查暂存差异后提交。
- 误删且尚未暂存时，用 `git restore -- <file>` 从索引恢复文件。如果删除前有未暂存的编辑，这些编辑不会随之恢复。
- 删除已暂存且要恢复到上次提交时，用 `git restore --source=HEAD --staged --worktree -- <file>` 同时恢复索引和工作区。执行前确认该路径没有需要保留的新内容。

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

### 10. 查看差异、提交历史与引用日志

看两个版本差在哪里，用 [`git diff`](#s10-1)。查某行代码何时改动，用 [`git log`](#log-query)。想知道切换分支或重置前自己在哪个提交，用 [`git reflog`](#reflog-query)。找到提交后，用 [`git show`](#s10-3) 核对内容。

<a id="s10-1"></a>

<a id="s2-2"></a>

#### 10.1 diff：比较不同区域

沿用[第 2.2 节](#ch2)的折扣示例。当前提交是 9 折，改成 8 折后暂存，又在工作区改成 7 折。**箭头从比较基准指向待比较的版本**，三条命令都只查看差异。

```text
    当前提交（HEAD）          暂存区（Index）          工作区（Working Tree）
          9 折                    8 折                     7 折
           │                       │                        │
           ├── git diff --cached ─→│                        │  已暂存：9 折改为 8 折
           │                       ├────── git diff ───────→│  未暂存：8 折改为 7 折
           │                       │                        │
           └──────────────── git diff HEAD ────────────────→│  净变化：9 折改为 7 折
```

**提交前看哪条？** 用 `git diff --cached`（等同于 `git diff --staged`）核对本次提交的内容，再用 `git diff` 查看哪些修改会留在工作区。

**如果把工作区改回 9 折呢？** 此时 `git diff HEAD` 没有输出，但暂存区仍是 8 折。直接执行 `git commit` 会记录 8 折。可在[三版本实验](#s10-4)中验证。需要撤销修改时，见[第 37 章](#ch37)。

**比较两个提交**

- `git diff A B` 与 `git diff A..B` 等价，直接比较 A 和 B 的快照。
- `git diff A...B` 比较 A、B 的合并基准与 B 的快照。例如，`git diff main...feature` 用于审查功能分支自分叉以来的改动。
- 要看 B 独有的提交，用 [`git log A..B`](#log-query)。

**限定文件和检查差异**

```bash
git diff -- <file>          # 只看这个文件尚未暂存的修改
git diff --cached -- <file> # 只看这个文件已暂存的修改
git diff --check            # 检查未暂存改动中新引入的空白错误和冲突标记
git diff --cached --check   # 提交前检查已暂存的改动

# 与本地 Reflog 中约一天前的 HEAD 比较，统计净变化，不能用来衡量个人产出
git diff --shortstat "HEAD@{1 day ago}"
```

<a id="s10-2"></a>

#### 10.2 git log 与 git reflog：查提交历史，还是查引用移动？

**查代码是怎么演变的，用 `git log`。查自己之前在哪个提交，用 `git reflog`。** 两者都能显示提交 ID，但查找顺序不同。

[同一例子看区别](#log-example) · [按分支、文件或代码查提交](#log-query) · [按操作查旧位置](#reflog-query) · [找回提交](#ch19)

<a id="log-example"></a>

##### 10.2.1 同一次切换，两种历史

假设在 `main` 上依次提交 A、B，从 B 创建并切换到 `dev`，提交 C 后又切回 `main`。此时项目有三个提交，最后一次操作是切换分支。

```text
提交关系    A──B──C
               ↑  ↑
             main dev

HEAD 记录    A → B → B → C → B
                    ↑       ↑
                切到 dev   切回 main
```

执行 `git log --oneline`，Git 从当前的 B 沿父提交向前查。C 在 `dev` 上，从 B 回溯到不了 C。

```text
a99526b B
bd97aa6 A
```

执行 `git reflog -4`，Git 按时间从新到旧列出最近四条 HEAD 记录。每行左侧的 ID 表示**这次操作完成后**的位置。

```text
a99526b HEAD@{0}: checkout: moving from dev to main
f067974 HEAD@{1}: commit: C
a99526b HEAD@{2}: checkout: moving from main to dev
a99526b HEAD@{3}: commit: B
```

切换分支没有创建新提交，却留下了一条 HEAD 记录。B 出现多次，是因为不同操作都让 HEAD 落在了 B。

| 想查看的版本 | 表达式 | 本例结果 |
| --- | --- | --- |
| 当前提交的第一父提交 | `HEAD~1` | A |
| HEAD 上一条记录指向的提交 | `HEAD@{1}` | C |
| 本地 main 分支上一次指向的提交 | `main@{1}` | A，切换分支没有移动 main |

因此，要看 C 的内容可以用 `git show 'HEAD@{1}'`。若已知它仍在 `dev` 上，直接用 `git log --oneline dev` 就能看到 C、B、A。

<a id="log-query"></a>

##### 10.2.2 git log：按分支、文件或代码查提交

**先确定查哪段历史。** `git log` 默认从 HEAD 出发，也可以指定分支名、标签或提交 ID。下面各行都是独立查询。

| 查询目的 | 命令 | 如何读结果 |
| --- | --- | --- |
| 快速浏览 | `git log -5 --oneline` | 最近五条，每条显示短 ID 和标题 |
| 查看分支图 | `git log --graph --oneline --decorate --all` | 从本地各引用和 HEAD 出发，标出分支、标签和合并关系 |
| 只看主线 | `git log --first-parent --oneline main` | 遇到合并时只沿第一父提交回溯 |
| 查看 dev 尚未合入 main 的提交 | `git log --oneline main..dev` | 从 dev 可达、从 main 不可达，本例只有 C |
| 比较双方独有的提交 | `git log --left-right --oneline main...dev` | `<` 属于 main 一侧，`>` 属于 dev 一侧 |

**再按线索筛选。** 例如排查订单折扣错误，知道提交说明就用 `--grep`，知道代码片段就用 `-S` 或 `-G`。

```bash
git log --oneline --grep="折扣"       # 搜索提交说明
git log -S "discountRate" -p         # 查字符串出现次数改变的提交
git log -G "discountRate.*=" -p      # 查增删行匹配正则表达式的提交
git log --follow -- <file>           # 沿单个文件尽量追溯改名前的历史
git log --name-status -- <file>      # 看文件是新增、修改还是删除
git log -p -- <file>                 # 逐次查看文件补丁
```

例如把 `discountRate = 0.9` 改为 `discountRate = 0.8`，变量名仍出现一次。`-S "discountRate"` 可能找不到这次修改，`-G "discountRate.*="` 能匹配改动行。

**按需调整输出。** `--stat` 显示文件和行数统计，`-p -1` 查看最近一次提交的补丁。`--pretty=oneline` 默认显示完整 ID，`--oneline` 使用短 ID。

```bash
git log --graph --pretty=format:"%h - %an, %ar : %s"
```

| 占位符 | 含义 |
| --- | --- |
| `%H` / `%h` | 完整提交 ID / 短 ID |
| `%an` / `%ae` | 作者姓名 / 邮箱 |
| `%cn` / `%ce` | 提交者姓名 / 邮箱 |
| `%ar` / `%ad` / `%cd` | 作者相对时间 / 作者日期 / 提交者日期 |
| `%s` | 提交标题 |

<a id="reflog-query"></a>

##### 10.2.3 git reflog：按操作查旧位置

**先确定移动的是哪个引用。** 切换分支主要看 HEAD，想知道某个分支重置前指向哪里，就直接查该分支。

| 查询目的 | 命令 |
| --- | --- |
| 查看当前工作树的 HEAD 最近指向过哪里 | `git reflog` |
| 查看本地 main 分支的移动记录 | `git reflog show main` |
| 按本地时间核对操作 | `git reflog --date=local` |
| 记不清分支名，扩大到本地可用的引用日志 | `git reflog --all` |
| 核对本地记录的远端分支曾指向哪里 | `git reflog show origin/main` |

**找到记录后，先核对，再记下提交 ID。** 例如 `git show --stat 'HEAD@{1}'` 可查看上一条记录对应的提交，`git rev-parse 'HEAD@{1}'` 可取出完整 ID。新的切换或提交会改变编号，稍后恢复时应使用已核对的 ID。

**为什么 `git log --all` 仍可能漏掉旧提交？** 它从现有引用和 HEAD 沿父链查找。如果一次重置让某个提交脱离了这些历史，本地引用日志仍可能记着旧位置。反过来，新克隆可以看到项目历史，却不会带来同事电脑上的操作记录。

引用日志会过期，失去引用的对象也可能被清理。它不能还原仅存在于工作区、从未保存过的编辑。需要保留旧提交时，按[第 19 章](#ch19)创建救援分支。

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

<a id="s2-4"></a>
<a id="s10-4"></a>

#### 10.4 实验：同一个文件的三个版本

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

先用 `git diff --cached`、`git diff`、`git diff HEAD` 验证 A → B、B → C、A → C。下表各行均从同一状态出发，分别看 `note.txt` 的内容。

| 单独执行 | HEAD | 索引 | 工作区 |
| --- | --- | --- | --- |
| 初始状态 | A | B | C |
| `git commit -m "记录 B"` | B | B | C |
| `git restore --staged -- note.txt` | A | A | C |
| `git restore -- note.txt` | A | B | B |
| `git add note.txt` | A | C | C |

分别用 `git show HEAD:note.txt`、`git show :note.txt` 和 `cat note.txt` 核对三列。

---

<a id="part-3"></a>

## 第三部分：分支与提交历史管理

[返回场景索引](#tasks) · [命令速查](#ch39) · [故障排查](#ch51)

**先确定要改变什么。** 分支操作改变检出位置或引用；历史整合决定哪些改动进入当前分支；撤销与恢复则取决于是否要保留现有提交。

- 保留两侧历史用 [Merge](#ch12)，重放个人提交用 [Rebase](#ch13)，只移植指定改动用 [Cherry-pick](#ch14)。
- 调整本地提交位置看 [Reset](#ch15)，抵消共享提交看 [Revert](#ch16)，暂时搁置未提交修改看 [Stash](#ch17)。
- 给版本命名用 [Tag](#ch18)，找回旧位置看 [引用日志](#reflog-query)，保留旧提交看[恢复步骤](#ch19)，定位回归提交用 [Bisect](#ch20)。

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

删除本地分支会删除该引用及其自身的引用日志。提交对象通常仍在，其他分支或 HEAD 的记录可能提供线索，见[误删分支恢复](#s19-2)。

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

**读旧脚本时，先看 `checkout` 的参数。**

- `git checkout -- foo.c` 从索引恢复工作区文件。加上版本，如 `git checkout HEAD~1 -- foo.c`，会同时覆盖该路径的索引和工作区，当前分支不动。加 `-p` 可以逐块选择要还原的差异。
- `git checkout feature` 切换到功能分支。与目标版本兼容的本地编辑可以保留。若切换会覆盖本地修改，Git 通常会中止并提示处理。

<a id="s11-4"></a>

#### 11.4 判断分支关系与共同祖先

在合并、变基、回滚或排查分叉前，先理解两个分支的共同祖先（Merge Base）：

```bash
# 查看两个分支的共同祖先
git merge-base main feature/order

# 统计双方独有的提交。左列对应 main，右列对应 feature/order
# 若需要逐条查看，用 git log --left-right --oneline main...feature/order
git rev-list --left-right --count main...feature/order
```

想列出双方各自的提交，见[第 10.2 节的范围查询](#log-query)。想审查功能分支从分叉点以来改了哪些代码，用 [`git diff main...feature/order`](#s10-1)。

<a id="ch12"></a>

### 12. Merge：合并分支

<a id="s12-1"></a>

#### 12.1 基本原理与三种情形

**在 `main` 上执行 `git merge feature`，接收改动的是 `main`，`feature` 仍指向原提交。** 是否需要创建合并提交，取决于两个分支的历史关系和合并参数。

下面按默认允许快进的方式合并。时间从左向右，字母代表提交，括号里的分支名标明分支指向哪个提交。`HEAD` 始终指向 `main`。

```text
                  合并前                         合并成功后

1. 已包含         A──B──C (main)                 A──B──C (main)
                     ↑                              ↑
                  feature                        feature

2. 可快进         A──B──C──D (feature)           A──B──C──D (main, feature)
                     ↑
                    main

3. 已分叉         A──B──C (main)                 A──B──C─────M (main)
                     └──D──E (feature)              └──D──E──┘
                                                          ↑
                                                       feature
```

- **1. 已包含（Already up to date）**。`feature` 指向的 B 已在 `main` 的历史中，两个分支都不动。两者指向同一提交时也一样。
- **2. 快进（Fast-forward）**。`main` 从 B 直接移到 D。C 和 D 已经存在，无需创建新提交。
- **3. 三方合并（Three-way merge）**。Git 以共同祖先 B 为基准，分别比较 B → C 和 B → E 的改动。合并成功后，`main` 指向新提交 M。M 的第一父提交是 C，第二父提交是 E。如果发生冲突，先按[第 12.3 节](#s12-3)处理，完成合并后才会生成 M。

**合并前如何判断属于哪种情况？** 切到接收分支，查看两侧各自独有的提交数。

```bash
git switch main
git rev-list --left-right --count main...feature
```

左列是 `main` 独有的提交数，右列是 `feature` 独有的提交数。图中三种情况依次输出 `1 0`、`0 2`、`1 2`。确认分支和工作区状态后，执行 `git merge feature`。

<a id="s12-2"></a>

#### 12.2 常用参数

沿用第 2 种情况，假设 `main` 在 B，`feature` 在 D。下面三种方式从同一起点出发，**区别在于 `main` 的历史里能否看到 C、D，以及是否新增提交**。

```text
git merge --ff-only feature      A──B──C──D (main, feature)

git merge --no-ff feature        A──B───────M (main)
                                    └──C──D─┘
                                          ↑
                                       feature

git merge --squash feature       A──B───────S (main)
git commit                          └──C──D (feature)
```

- **只允许快进**。`--ff-only` 将 `main` 移到 D。若双方像第 3 种情况那样已分叉，Git 会拒绝合并。
- **保留合并节点**。`--no-ff` 创建合并提交 M，它的两个父提交是 B 和 D。沿 M 的第二条父链仍能找到 C、D。
- **把改动合成一次普通提交**。`--squash` 先把合并结果放入工作区和暂存区，`main` 仍停在 B。检查后执行 `git commit` 才生成 S。S 只有一个父提交 B，因此从 S 沿历史找不到 C、D。

**需要在提交前检查合并结果**时，可执行 `git merge --no-ff --no-commit feature`，再用 `git diff --cached` 核对。单独使用 `--no-commit` 无法阻止快进，因为快进无需创建提交。

普通合并暂停后，解决冲突并暂存结果，再用 `git merge --continue` 完成合并。若决定放弃，改用 `git merge --abort`。开始合并前先提交或临时保存重要修改，避免中止时无法完整恢复原有编辑。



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

1. 用 `git status` 确认哪些路径存在冲突。
2. 逐个决定文件应保留的内容。文本冲突还要移除冲突标记。
3. 保留文件时用 `git add -- <file>` 暂存解决结果，确认删除时用 `git rm -- <file>`。
4. 再次检查 `git status` 和 `git diff --cached`。测试通过后执行 `git merge --continue`。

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

#### 12.5 使用场景：什么时候选 Merge？

- **多人共用功能分支，需要同步主干**。在 `feature/order` 上执行 `git fetch origin`，再执行 `git merge origin/main`。合并保留双方已有提交的 ID，同事可以沿原来的提交继续开发。
- **功能准备上线，希望出问题时能整体回滚**。如果还要保留每次提交的细节，可在合入主干时选择 `--no-ff`。即使可以快进，也会留下一个可单独撤销的合并提交。若主干只需保留一条功能记录，可选择 `--squash` 后提交。
- **本地主干只落后于远端**。在 `main` 上执行 `git fetch origin` 和 `git merge --ff-only origin/main`。可以快进时只移动指针，意外分叉时停下来检查。

**为什么合并提交方便整项回滚？** 假设订单功能由 C、D 两次提交完成，合入主干形成 M。之后团队又提交了与订单无关的修复 N。

```text
A──B───────M──N──R  main
   └──C──D─┘
```

上线后发现订单功能有问题。先核对 M 的父提交顺序，确认第一父提交 B 是合入前的主干，再在包含 N 的修复分支上撤销 M。下面用 M 代表实际的合并提交 ID。

```bash
git show -s --format="%h %p %s" M  # 核对父提交，顺序应为 B、D
git diff M^1 M                     # 查看这次合并给主干带来的全部改动
git revert -m 1 M                  # 以第一父提交为基准，生成反向提交 R
```

R 抵消 B → M 的净改动，保留 N 的独立修复。若 N 依赖订单功能，还需处理冲突或调整代码并测试。撤销后 M 仍在历史中，再次合并原分支不会自动恢复已撤销的改动，详见[第 52.7 节](#s52-7)。

对照上面的参数图，Squash 产生的普通提交 S 可直接用 `git revert S` 撤销。快进合并没有单独的合并节点，若功能跨多个提交，就要先确定哪些提交属于该功能。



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

**为什么说变基会改写历史？** 图中 C1 的父提交从 B 换成了 M1。父提交 ID 参与提交 ID 的计算，所以 Git 创建了 C1′。接着，C2 的父提交也换成了 C1′，于是又产生了 C2′。即使两次修改的代码完全一样，重放后的提交 ID 也变了。

变基结束后，`feature` 指向 C2′，`main` 仍指向 M1。原来的 C1、C2 没有被原地修改，其他分支仍可能引用它们。若主干没有继续前进，可切回 `main`，用 `git merge --ff-only feature` 快进到 C2′。

<a id="s13-2"></a>

#### 13.2 基本命令与范围限定（`--onto`）

**把整个功能分支移到最新主干上**，在 `feature` 上执行 `git rebase main`。也可以用具体提交 ID 代替 `main`，指定新的起点。

**只迁移部分提交**时，用 `git rebase --onto <newbase> <upstream> <branch>`。先确定要重放哪些提交，再确定它们接到哪里。

假设 `topic` 从一个尚未合入主干的分支上切出。提交 B（短 ID 为 `169a6`）属于原分支，只有 C 和 D 需要移到 `main` 上。

```text
变基前    A──M          main
           └─B──C──D    topic

变基后    A──M          main
              └─C′──D′  topic
```

```bash
git log --reverse --oneline 169a6..topic  # 本例应只列出 C、D
git rebase --onto main 169a6 topic
```

这里 `169a6` 是排除边界，`main` 是新起点，`topic` 是要移动的分支。如果 C 或 D 依赖 B 的代码，重放时可能冲突，即使没有冲突也要重新测试。中途暂停时见[第 13.4 节](#s13-4)。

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

**以最近四个尚未共享的普通提交为例**，运行 `git rebase -i HEAD~4` 后，列表按从旧到新的顺序排列。根据目的选择一种操作。

- **改说明或顺序**。将相应行改为 `reword`，或移动整行来调整顺序。要删除某次提交，用 `drop`。
- **合并最近两次提交**。将最后一行的 `pick` 改为 `squash`，保存后编辑合并说明。也可以从 `git rebase -i HEAD~2` 开始。
- **补改旧提交**。把目标行改为 `edit`，保留原顺序。Git 暂停后修改文件，执行 `git add -- <file>`、`git commit --amend`，再用 `git rebase --continue` 重放后续提交。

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

#### 13.5 使用场景：什么时候选 Rebase？

**先确认有没有人基于这些提交继续开发。** 变基适合整理自己尚未共享的提交。其他人已经依赖旧历史时，优先保留原提交。

- **个人分支跟进主干**。订单功能开发到一半，主干更新了计价接口。在 `feature/order` 上抓取更新后执行 `git rebase origin/main`，就能在新接口上逐条重放并验证自己的修改，避免每次同步都增加一个合并节点。
- **评审前整理提交**。开发时留下了“实现折扣”“修复拼写”“补测试”三次提交。用 `git rebase -i HEAD~3` 将拼写修正通过 `fixup` 并入实现提交，保留独立的测试提交。评审者可以分开查看实现和测试。
- **多人共用分支**。假设同事从 C2 创建了自己的分支并提交 X。你变基后，X 的父提交仍是旧的 C2。同事若要接到 C2′ 上，需要重新整合自己的工作。直接把两段历史合在一起，还可能出现内容相似、ID 不同的重复提交。这种场景通常用 [Merge](#s12-2) 同步主干。

**同步主干和最终合入是两次选择。** 可以先在个人分支上变基整理提交，再通过 PR/MR 选择 Merge Commit 保留整项回滚的入口。若团队要求主干线性，可用 Squash 保留一条功能记录，或用 Rebase and merge 逐条保留改动。受保护分支按平台规则完成评审和 CI。

**示例：首次推送个人功能分支**

```bash
# 1. 在个人功能分支开发
git switch feature/order

# 2. 获取远程主干最新状态
git fetch origin

# 3. 将个人功能分支的提交变基到最新主干之上
git rebase origin/main

# 4. 若暂停在冲突处，按第 13.4 节处理，待变基结束后再推送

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
| `-m <n>`、`--mainline <n>` | 挑选合并提交时，以第 n 个父提交为基准计算要移植的改动。编号从 1 开始。 |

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
```

如果决定停止，`git cherry-pick --abort` 会回到本轮挑选前的状态。要保留已经完成的提交和当前修改，只结束挑选流程，用 `git cherry-pick --quit`。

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

**先找回原来的提交，再决定是否移动分支。** 刚执行 `git reset` 后，可以用 `git show --stat ORIG_HEAD` 核对原来的末端提交。后续操作可能覆盖 `ORIG_HEAD`，也可[按操作查旧位置](#reflog-query)，再按[第 19.1 节](#s19-1)建立救援分支。

**恢复提交和恢复未保存的编辑是两件事。** 假如文件提交后又改了三行，这三行从未暂存或保存到 Stash，找回旧提交也无法还原它们。可继续检查 IDE 本地历史、文件系统快照或备份。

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

`revert` 需要把旧改动反向应用到当前版本。假设 `a.txt` 的同一行先后写成 `a`、`aa`、`aaa`。撤销第二次提交意味着把 `aa` 改回 `a`，但当前内容已经是 `aaa`。Git 无法自动决定保留哪个结果时，会显示类似的冲突标记。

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
```

若不再继续，`git revert --abort` 会恢复到本轮撤销前的状态。`git revert --quit` 则结束流程，保留当前修改和已经完成的提交。

<a id="ch17"></a>

### 17. Stash：暂存工作现场

**临时切换任务时，用 Stash 在本地保存未提交的工作。** 默认会保存已跟踪文件的暂存和未暂存修改。新建但还没暂存的文件需要加 `-u`。`-a` 连被忽略的文件也会保存，使用前要确认其中没有本地密钥。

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

先在[第 10.2 节](#s10-2)判断该查哪种日志。本章按恢复顺序操作。找到候选提交后先建立分支，避免继续移动原分支。恢复期间不要主动清理对象。

<a id="s19-1"></a>

#### 19.1 重置后找回分支原来的末端

假设 `main` 从 C 回退到 B。先查 `main` 自己的移动记录，避免把切换分支的记录误当成重置。

```bash
git reflog show main
```

```text
a99526b main@{0}: reset: moving to HEAD~1
c83af29 main@{1}: commit: C
```

重置这一行显示的是操作完成后的 B。紧接着的旧记录才是重置前的 C。下面的 ID 仅对应本例，实际操作时请替换为核对过的提交 ID。

```bash
git show --stat c83af29
git branch rescue-before-reset c83af29
git log --oneline main..rescue-before-reset
```

此时 `main` 仍在 B，新分支保留了 C，工作区不变。若重置后又做过其他操作，先按时间和说明定位目标记录，不要直接套用 `main@{1}`。

<a id="s19-2"></a>

#### 19.2 误删分支恢复

误删本地 `dev` 后，该分支自己的引用日志也会被删除。若此前在 `dev` 上提交过，先查 HEAD 的记录。再扩大范围，检查其他引用能否找到该提交。

```bash
git reflog --all --date=local
git log --all --oneline --decorate --graph
```

用 `git show --stat <commit-sha>` 核对提交。只恢复分支名时用 `git branch dev <commit-sha>`。如果还要立即切换到该分支，则改用 `git switch -c dev <commit-sha>`。两种方式任选一种。

无论当前在哪个分支，都可以直接检查恢复后的 `dev`。

```bash
git branch -v
git log --oneline --graph -10 dev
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

<a id="s19-6"></a>

#### 19.6 验证找回的提交

先核对找到的是目标分支的末端，避免遗漏后续提交，或把其他分支上的改动一起带回来。以下以恢复出的 `dev` 为例。

```bash
git show --stat dev               # 最后一次提交是否符合预期
git log --oneline main..dev       # 哪些提交尚未进入主干
git diff --stat main...dev        # 与主干分叉后涉及哪些文件
```

确认内容并运行相关测试后，再决定是否合并或推送。若本地已找不到目标对象，继续检查其他克隆、远端分支和备份，见[误删分支事故处理](#s52-5)。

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

脚本用退出码告诉 Git 下一步往哪边查。测试通过返回 `0`，复现问题返回 `1`，当前版本无法测试返回 `125`。例如旧版本缺少构建依赖时，应跳过该版本，否则 Git 可能把构建失败误判为目标 Bug。

`git bisect run` 会把 `1` 到 `127` 中除 `125` 外的退出码都当作失败。运行前先在已知正常和异常的版本上验证脚本。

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
2. 若没有可用的密钥对，从下面两条命令中任选一条。

   ```bash
   # -t 指定密钥类型，-C 添加便于识别密钥的备注，可填邮箱或设备名
   # 优先选 Ed25519，密钥长度固定，无需指定 -b
   ssh-keygen -t ed25519 -C "you@example.com"

   # 如果目标服务不支持 Ed25519，可选 RSA
   # -b 3072 指定 RSA 密钥长度为 3072 位
   ssh-keygen -t rsa -b 3072 -C "you@example.com"
   ```

   `-C` 中的邮箱只用作备注，不会修改 Git 提交邮箱。若保存路径已有密钥，请换一个文件名，避免覆盖原私钥。

3. 将公钥（`.pub` 文件内容）添加到 GitHub / GitLab 账号的 SSH Keys 设置中；**切勿泄露或提交私钥**；
4. 测试连接：

   ```bash
   ssh -T git@github.com
   ```

   如需使用 ssh-agent 管理私钥，可执行：

   ```bash
   # 启动 ssh-agent 后，按实际保存路径添加私钥。这里使用 Ed25519 的默认路径
   ssh-add ~/.ssh/id_ed25519

   # 查看 agent 当前加载的公钥指纹
   ssh-add -l
   ```

5. **分别核对登录账号和提交署名**。`ssh -T git@github.com` 显示平台识别出的账号。若登录正确但提交显示了错误的作者，检查 `git config user.name` 和 `git config user.email`，再确认提交邮箱是否已关联到目标平台账号。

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

<a id="s2-3"></a>

**判断与远端的差距**

`main` 是本地分支，`origin/main` 是本地记录的远端分支位置。`git fetch origin` 更新远程跟踪引用，通常不改变当前分支和工作区。

```bash
# 当前位于 main
git fetch origin
git rev-list --left-right --count HEAD...origin/main
```

左列统计本地独有的提交，右列统计 `origin/main` 独有的提交。

- `0 3` 表示本地落后 3 个提交，可用 `git merge --ff-only origin/main` 快进。
- `2 0` 表示本地领先 2 个提交，推送前先核对这两次提交。
- `0 0` 表示两端指向同一提交。两列都大于零时，双方已分叉，见[第 25 章](#ch25)。

**其他抓取方式**

```bash
# 按 origin 的 fetch 映射获取更新。通常更新远程跟踪引用，保留当前分支和工作区

git fetch origin master

# 明确更新远程跟踪引用的写法
git fetch origin master:refs/remotes/origin/master

# 取回更新并清理本地已失效的远程跟踪分支（远程已删除的分支）
git fetch --prune origin
```

要看具体是哪些提交，用 `git log --left-right --oneline HEAD...origin/main`。行首的 `<` 表示本地独有，`>` 表示 `origin/main` 独有。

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
git pull --rebase       # 在获取的上游版本上重放当前分支独有的提交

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
# 方案一，使用本地远程跟踪引用作为预期值
git push --force-with-lease origin <branch>

# 方案二，先查询并审查远端提交，再把核对过的 ID 填入 <expected-remote-sha>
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

**拉取时由当前分支接收改动。** 例如，要把远端的 `remote-branch` 合入本地的 `local-branch`，先切到接收方，再抓取并检查来源提交。

```bash
git switch local-branch
git fetch origin remote-branch
git log --oneline HEAD..FETCH_HEAD
git merge FETCH_HEAD
```

`FETCH_HEAD` 在这个例子中指向刚抓取的提交。后续抓取可能改写它，因此检查与合并之间不要再执行其他抓取操作。

---

<a id="part-5"></a>

## 第五部分：工程化能力与仓库治理

[返回场景索引](#tasks) · [命令速查](#ch39) · [故障排查](#ch51)

团队规则与本机配置见下方专题。自动检查用 [Hooks](#ch27)，并行任务用 [Worktree](#ch28)，依赖和体积问题看[第 29 章](#ch29)。发生凭证泄露时直接跳到[紧急止损](#s30-3)。

<a id="production-config"></a>

### 专题：Git 生产环境配置与案例

**先确定谁需要这条规则。** 项目规则随仓库提交，个人身份和网络设置保存在本机，必须执行的检查交给服务端或 CI。以下案例相互独立，按场景选择。

| 场景 | 配置位置 | 如何确认 |
| --- | --- | --- |
| [公司与个人账号切换](#cfg-id) | `~/.gitconfig`、`~/.ssh/config` | 检查实际署名和认证账号 |
| [Windows 开发、Linux 构建](#cfg-eol) | 仓库根目录的 `.gitattributes` | 对照索引与工作区行尾 |
| [构建产物和本地配置](#cfg-ignore) | `.gitignore` 或本机排除规则 | 找出命中规则及跟踪状态 |
| [共享主干与个人分支](#cfg-sync) | 当前仓库的 `.git/config` | 检查分叉和实际推送目标 |
| [公司代理与 HTTPS 凭证](#cfg-net) | URL 专属配置、凭证助手 | 查询生效范围并测试只读访问 |
| [CI 拉取请求检查](#cfg-ci) | 单次命令的 `-c` 选项 | 按退出码判断新增的空白错误 |

对常见单值配置，后读取的值通常覆盖前面的值。

```text
system → global → local → worktree → command
系统     当前用户   当前仓库   当前工作树   单次命令
```

例如，全局设置了个人邮箱，而公司项目在 `--local` 中设置了工作邮箱。在该项目提交时，Git 优先使用工作邮箱。这个设置只保存在当前克隆中，其他成员不会随代码收到它。

启用 `extensions.worktreeConfig` 后，`--worktree` 才能为单个工作树保存独立配置。遇到允许多个值的配置，用 `git config --show-scope --show-origin --get-all <key>` 逐项核对来源。

<a id="s7-7"></a>
<a id="cfg-id"></a>

#### 多账号：按目录选署名，按主机选密钥

例如个人项目放在 `~/personal/`，公司项目放在 `~/work/`。提交邮箱由 Git 配置决定，访问仓库时使用哪个账号由 SSH 或 HTTPS 认证决定，二者分别核对。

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

公司身份文件 `~/.gitconfig-work` 的内容示例：

```ini
[user]
    name = Work Name
    email = dev@company.example
```

进入公司仓库后检查以下三项。

```bash
git config --show-origin --get user.email
git var GIT_AUTHOR_IDENT
ssh -T git@gitlab-work
```

如果公司项目仍使用个人邮箱，先检查当前仓库是否单独设置了 `user.email`，再核对 `includeIf` 的目录匹配规则。Windows 上需要忽略路径大小写时可用 `gitdir/i:`。

若希望未匹配目录时停止提交，可移除通用署名，分别为两个目录设置身份，并启用 `user.useConfigOnly=true`。它能阻止 Git 猜测身份，但无法识别填错的邮箱。

<a id="s7-5"></a>
<a id="cfg-eol"></a>

#### 跨平台构建：让 Linux 脚本和 Windows 批处理使用正确行尾

**为什么同一份代码在 Windows 上能编辑，在 Linux CI 中却提示 `/bin/sh^M`？** 脚本第一行末尾多出的回车符可能被当成解释器路径的一部分。排查时要分清 Git 暂存了什么，以及检出时又写回了什么。

```text
工作区 → 索引    text 控制文本规范化，入库通常使用 LF
索引 → 工作区    eol=lf 或 eol=crlf 指定检出行尾
```

<a id="s7-8"></a>

**团队规则写入仓库根目录的 `.gitattributes`。** 例如，`gradlew` 和 `build.cmd` 都按 LF 入库。检出时，前者使用 LF，后者使用 CRLF。其他文件可用 `text=auto` 自动识别文本，图片等二进制文件用 `binary` 关闭文本转换、文本差异和文本合并。

```gitattributes
# 自动识别文本文件，仓库内统一存 LF
* text=auto

# 显式指定脚本与配置使用 LF，Windows 批处理使用 CRLF
*.java text eol=lf
*.sh text eol=lf
gradlew text eol=lf
*.yml text eol=lf
*.bat text eol=crlf
*.cmd text eol=crlf

# 显式标记二进制文件（不做换行符转换，不尝试文本 diff/merge）
*.png binary
*.jpg binary
*.pdf binary
*.jar binary

# 可选：仅在团队不需要文本差异时使用 -diff
# package-lock.json -diff
```

**本机默认值**。当路径没有明确的属性规则时，再看 Git 配置。

- `core.autocrlf=true`：对自动识别并适用转换的文本，入库时将 CRLF 规范化为 LF，检出为 CRLF。
- `core.autocrlf=input`：入库时规范化，检出时不做反向转换。
- `core.autocrlf=false`：关闭该选项的自动转换，路径上的 `text` 和 `eol` 仍生效。
- `core.eol=lf|crlf|native`：为启用文本转换且没有显式 `eol` 的路径指定默认检出行尾。`core.autocrlf` 为 `true` 或 `input` 时会覆盖此默认值。

**验证与迁移**。先用项目内真实路径检查。`i/lf w/crlf` 表示索引是 LF，工作区是 CRLF，对 Windows 批处理可能正是预期结果。

```bash
git check-attr text eol -- gradlew build.cmd
git ls-files --eol -- gradlew build.cmd
git config --show-origin --get core.autocrlf
git config --show-origin --get core.eol
```

已有仓库首次统一规则时，从干净工作区新建分支，编辑 `.gitattributes` 后在仓库根目录执行。`--renormalize` 会重新暂存已跟踪文件，不会立即重写所有工作区文件。

```bash
git add .gitattributes
git add --renormalize .
git diff --cached --stat
git diff --cached --ignore-cr-at-eol
```

核对剩余差异后单独提交规则和规范化变更。用新的检出目录验证实际行尾，再运行两种环境的构建。

<a id="cfg-ignore"></a>

#### 忽略规则：区分团队约定和个人习惯

团队共享的构建目录写入 `.gitignore`；仅本仓库个人使用的调试文件写入 `.git/info/exclude`；跨仓库的系统临时文件可用 `core.excludesFile`。忽略规则无法清除历史中的密钥，已泄露时见[紧急止损](#s30-3)。

<a id="s8-1"></a>

##### 匹配语法

| 符号 / 写法 | 核心含义 | 典型示例 | 匹配说明 |
| --- | --- | --- | --- |
| `#` | 注释 | `# 编译产物` | 行首 `#` 表示注释；空行用于分组，均不参与匹配 |
| `\` | 转义字符 | `\#file.txt` | 匹配包含 `#`、`!` 或末尾空格的特殊文件名 |
| `abc` | 名称匹配 | `target` | 匹配任意层级下名为 `target` 的文件或目录 |
| `abc/` | 目录匹配 | `target/` | 结尾带 `/`，**仅匹配目录**，不匹配同名文件 |
| `/abc` | 根目录匹配 | `/target/` | 开头带 `/`，**仅匹配当前 `.gitignore` 所在层级**，不匹配深层子目录 |
| `abc/def` | 相对路径匹配 | `src/test/` | 包含中间 `/` 时，从 `.gitignore` 所在目录开始按路径结构匹配 |
| `*` | 任意字符 | `*.class` | 匹配 0 个或多个非 `/` 字符 |
| `?` | 单个字符 | `test?.java` | 匹配单个非 `/` 字符（如 `test1.java`，不匹配 `test12.java`） |
| `[]` | 字符集合 | `file[0-9].txt` | 匹配括号内的任意单个字符 |
| `**` | 跨目录通配 | `a/**/b` | 匹配任意层级的目录（如 `a/b`、`a/x/y/b`） |
| `!` | 取消忽略 | `!important.log` | 排除前面的忽略规则（后写的规则覆盖先写的规则） |

<a id="s8-2"></a>

##### 匹配范围与优先级

以下示例假设规则写在仓库根目录的 `.gitignore` 中。写在子目录时，匹配起点随之移到该目录。

1. **目录位置**。`target/` 匹配任意层级的同名目录，与 `**/target/` 等效。`/target/` 只匹配根目录下的 `target/`，不会忽略 `project-a/target/`。
2. **通配范围**。`*` 不跨越目录分隔符。`*.class` 可以在各级目录匹配文件名，`logs/*.log` 却只能匹配 `logs/` 的直接子项。若还要匹配 `logs/2026/app.log`，用 `logs/**/*.log`。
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

<a id="s8-3"></a>

##### Java 与前端混合仓库示例

按项目选用。如果团队共享编辑器设置或需要提交特定 JAR，先为这些路径设置例外。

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
.env.*
!.env.example
.DS_Store
Thumbs.db
```

<a id="s8-4"></a>

##### 排查：添加规则后文件仍被跟踪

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

<a id="cfg-sync"></a>

#### 共享主干：避免意外合并和推错分支

**场景**。团队要求以快进方式更新主干，功能分支走评审。以下配置作用于当前克隆的所有分支。先查看已有值，按需选用。

```bash
git config --local pull.ff only
git config --local push.default simple
git config --local fetch.prune true
```

- `pull.ff=only`：普通 pull 遇到分叉时停止。主动变基时使用 `git fetch` 后再执行 `git rebase`，见[同步主干](#ch36)。
- `push.default=simple`：常规集中协作中，默认推送会检查本地分支与上游名称。显式指定目标依然可以推到不同名分支。
- `fetch.prune=true`：按抓取映射清理失效的远程跟踪引用。自定义映射包含标签时，先检查 `remote.origin.fetch` 的范围。

**验证**。假设 `feature/order` 已跟踪同名远端分支，下列命令可以检查默认推送目标。`--dry-run` 会连接远端，但不更新远端引用。

```bash
git branch -vv
git config --show-origin --get-regexp '^(pull\.ff|push\.default|fetch\.prune)$'
git push --dry-run
```

如需阻止直接推送主干，仍要在托管平台配置分支保护、评审和必需的 CI 检查。

<a id="s7-4"></a>
<a id="cfg-net"></a>

#### 网络隔离：只为公司 Git 服务启用代理

**场景**。内网 GitLab 要求走指定代理，其他项目直连。将下例地址换成实际服务和代理，在公司项目的本地配置中限定 URL。

```bash
git config --local 'http.https://gitlab.company.com/.proxy' http://127.0.0.1:10808
git config --get-urlmatch http.proxy https://gitlab.company.com/group/repo.git
git ls-remote --heads origin
```

`http.proxy` 也适用于 HTTPS 远程，不控制 SSH。若这条规则是新加的，取消时执行 `git config --local --unset 'http.https://gitlab.company.com/.proxy'`。如果原有配置被替换，应恢复先前记录的值。

**凭证助手**。通过 `git config --show-origin --get-all credential.helper` 检查已有助手。按平台选择已安装的 Git Credential Manager（`manager`）、macOS 钥匙串（`osxkeychain`）或临时内存缓存（`cache`）。避免将令牌写入远程 URL、脚本或仓库文件。

<a id="cfg-ci"></a>

#### CI：只检查本次变更新增的空白错误

**场景**。老项目历史文件存在大量行尾空格，团队只阻止新补丁引入相同问题。假设 CI 已取得目标分支 `origin/main` 和足够的提交历史。

```bash
git merge-base origin/main HEAD
git -c core.whitespace=trailing-space,space-before-tab diff --check origin/main...HEAD
```

第一条应输出共同祖先 ID。若浅克隆找不到共同祖先，先补齐历史。第二条比较分叉点到当前提交的补丁，检查新增的空白错误和冲突标记。CI 应保留命令退出码，失败时根据输出区分补丁问题与引用缺失。`-c` 仅对本次命令生效。

<a id="s7-6"></a>

#### 个人效率：为高频检查配置别名

```bash
git config --global alias.st 'status -sb'
git config --global alias.lg 'log --oneline --graph --decorate --all'
git config --get-regexp '^alias\.'
```

执行 `git st` 快速检查分支与改动，执行 `git lg` 查看提交图。个人别名不随仓库分发，团队脚本应使用完整命令。

参考 [git-config](https://git-scm.com/docs/git-config)、[gitattributes](https://git-scm.com/docs/gitattributes) 和 [gitignore](https://git-scm.com/docs/gitignore)。

---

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

> 同一分支通常只能在一个工作树中检出。如果只想对照旧版本，可用 `git worktree add --detach ../repo-review <commit>`。移除临时工作树不会删除对应的本地分支。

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
git add -- <file.psd> <file.onnx>
git lfs ls-files
git diff --cached --stat
```

确认列表中有目标文件后，将规则和文件一起提交。此后检出这些版本时，Git LFS 会根据指针获取实际内容。

**旧提交里的大文件不会自动迁移。** 如果只希望后续提交使用 LFS，到这里就可以结束。若还要缩小已有历史，先评估影响范围。

```bash

# 查看大文件迁移分析报告（已有普通 Git 历史文件时）
git lfs migrate info
```

下面的迁移会改写历史。先备份、协调暂停推送，确认服务端配额和权限，再在专用副本中执行。

```bash
git lfs migrate import --include="*.psd,*.onnx" --everything

# 将所有引用可达的 LFS 对象上传到远程（先确认远程与权限）
git lfs push --all origin

```

`git lfs push --all origin` 上传的是 LFS 对象。团队还需按迁移计划核对并更新受影响的分支和标签，再从新克隆验证文件能否下载。详见[大文件历史迁移](#s52-17)。

<a id="s29-3"></a>

#### 29.3 浅克隆、部分克隆与稀疏检出

先判断瓶颈在哪里。历史太长用**浅克隆**，不想一次下载所有文件内容用**部分克隆**，只想在工作区展开部分目录用**稀疏检出**。

**场景一：CI 只构建最新版本。** 两种克隆方式任选一种。浅克隆可能影响依赖完整历史的版本计算和排障命令。

```bash
git clone --depth 1 <url>                     # 默认只取一条分支的最近一层历史
git clone --depth 1 --no-single-branch <url>  # 获取多条分支的最近一层历史
```

如果上游有完整历史，进入浅克隆目录后可用 `git fetch --unshallow` 补齐历史。它不会自动扩大原有的分支跟踪范围。

**场景二：只开发订单服务。** 在支持部分克隆的服务端，可以把按需下载与稀疏检出结合起来。

```bash
git clone --filter=blob:none --sparse <url> repo
cd repo
git sparse-checkout set services/order-service
```

`--filter=blob:none` 让 Git 在需要时再下载文件内容。稀疏检出控制工作区显示哪些路径，默认锥形模式下还会保留根目录及沿途父目录中的文件。两者都不会限制提交历史的深度。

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

**凭证失效后，再判断是否需要清理历史。** 根据 [GitHub 的敏感数据清理指南](https://docs.github.com/en/authentication/keeping-your-account-and-data-secure/removing-sensitive-data-from-a-repository)，如果泄露的令牌已无法使用，通常无需仅为它重写历史。涉及无法轮换的数据，或组织有明确清除要求时，再评估历史清理范围。

**选择工具时要区分两种情况：**

- 整个文件都不应出现在任何历史中：使用 `--path <file> --invert-paths`。
- 只是文件中的某个字符串需要替换，其他内容应保留：使用 `--replace-text`。

<a id="s30-5"></a>

#### 30.5 使用 git-filter-repo 重写历史

`git filter-repo` 可以批量改写历史中的文件路径或内容，需要单独安装。下面的敏感数据清理示例使用 `--sensitive-data-removal`，要求 `git-filter-repo` 2.47 或更高版本。

**为什么要用全新克隆？** 工具默认会抓取其他引用以扩大检查范围，可能覆盖清理副本中尚未推送的工作。`--no-fetch` 可以跳过抓取，但也可能遗漏其他分支或标签中的敏感信息。清理后保留工具报告，按下一节核对受影响的引用、最早改动的提交和孤立的 LFS 对象。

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

**推送前分别核对两个问题。**

- **远端有没有新提交？** 显式的 `--force-with-lease` 要求远端引用仍指向审核过的 ID。如果检查失败，先核对新增提交。直接改用 `--force` 可能覆盖他人的工作。
- **哪些引用会受影响？** `--all` 推送所有本地分支，`--tags` 推送标签。`--mirror` 会镜像 `refs/` 下的引用，还可能删除本地没有的远端引用。仅在专用镜像副本中，冻结推送并审核引用清单、权限与平台限制后，才考虑使用它。

普通分支推送成功后，平台只读引用、拉取请求和缓存中仍可能保留旧内容，需另行检查。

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

以下示例适用于已设置上游的个人分支。假设同一个文件里既有折扣修复，也有日志调整，这次只提交修复。运行 `git add -p` 时选中修复相关的改动，再核对暂存差异。

```bash
git status -sb
git diff
git add -p -- <file>
git diff --cached
git diff --cached --check
git commit -m "fix: correct discount calculation"
# 运行项目测试，确认通过后再推送
git push
```

`git diff --cached` 应只显示折扣修复，`git diff` 仍能看到日志调整。`--check` 用来检查空白错误和冲突标记。若修复还包含新文件，先用 `git add -- <file>` 暂存，再检查完整的提交范围。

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

**紧急修复**。从 `v1.0.0` 创建修复分支，将修复 H 分别合入 `main` 和 `dev`。这样 `v1.0.1` 只发布登录修复，下一版也会保留这次修复。

```mermaid
flowchart LR
    A["main · A · v1.0.0"] --> R["main · R · v1.0.1<br/>git tag -a"]
    A -->|git switch -c| H["hotfix/login · H<br/>git commit"]
    H -->|git merge --no-ff| R
    H -->|git merge --no-ff| S["dev · S"]
    M["dev · M"] --> S
```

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

**先确认当前分支。** 在 `main` 上同步主干会更新本地 `main`。在 `feature/order` 上整合 `origin/main`，变化的是功能分支，本地 `main` 保持原位。下面先查看分支和差异，再选择整合方式。

```bash
git status -sb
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
| 配置 | [`git config`](#ch7) | 配置署名、核对来源，团队策略见[生产配置](#production-config) |
| 状态 | [`git status`](#s9-1) | 查看工作区和暂存区状态 |
| 差异 | [`git diff`](#s10-1) | 查看各区域或提交之间的文件差异 |
| 暂存 | [`git add`](#s9-2) | 将修改添加到暂存区 |
| 提交 | [`git commit`](#s9-3) | 将暂存区快照创建为提交 |
| 历史 | [`git log`](#log-query) | 沿父提交查代码历史 |
| 历史 | [`git reflog`](#reflog-query) | 查 HEAD 或分支曾经指向哪里 |
| 历史 | [`git show`](#s10-3) | 查看提交、标签或对象详情 |
| 文件 | [`git rm`](#s9-4) | 删除文件并暂存删除操作（`--cached` 仅取消追踪） |
| 文件 | [`git mv`](#s9-4) | 移动或重命名文件 |
| 分支 | [`git branch`](#ch11) | 查看、创建、重命名、删除和移动分支 |
| 分支 | [`git switch`](#s11-2) | 切换或创建分支 |
| 分支 | [`git checkout`](#s11-3) | 旧式多用途检出命令（切分支/检出提交/恢复文件） |
| 文件恢复 | [`git restore`](#s10-1) | 恢复工作区或取消暂存（新版推荐） |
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

解压后可以看到 HEAD 对应的项目文件，其中不包含 `.git`，也不会自动打包子模块仓库中的文件。如果发布包不需要测试目录，可在 `.gitattributes` 中设置 `tests export-ignore`。要在导出时替换版本占位符，可对相应文件设置 `export-subst`。

<a id="s40-3"></a>

#### 40.3 `git whatchanged`：旧式文件变更历史查看

旧脚本中的 `git whatchanged` 用于查看提交及文件变化。[Git 已弃用这条命令](https://git-scm.com/docs/git-whatchanged)。日常查询可以根据需要选择以下写法。

```bash
git log --raw --no-merges -- <file>  # 查看与旧命令相近的原始变更记录
git log --follow -- <file>           # 沿单个文件尽量追溯改名前的历史
```

<a id="ch41"></a>

### 41. 容易混淆的命令与概念

**文件与提交**

- [索引和 HEAD](#s10-1)。`add` 更新下次提交的候选内容，普通 `commit` 根据索引生成快照。`git diff` 为空时，仍可能有已暂存的变化。
- [删除与停止跟踪](#s9-4)。`git rm` 同时删除工作区文件，`git rm --cached` 只移除索引条目。两者都需要提交才能影响后续历史。
- [恢复现场](#ch17)。`stash apply` 保留记录，`stash pop` 成功后删除记录。若发生冲突，先检查现场再决定是否重试。
- [轻量标签与附注标签](#s3-5)。仅需名称可用轻量标签；要记录发布说明、标签者或签名，使用附注标签。

**历史与协作**

- [`git log` 与 `git reflog`](#s10-2)。前者沿父提交查历史，后者查本地引用的移动记录。
- [`HEAD^2` 与 `HEAD~2`](#s4-5)。前者选择第二父提交，后者沿第一父链走两步。普通单父提交没有第二父节点。
- [`main` 与 `origin/main`](#ch24)。前者是本地开发分支，后者是本地记录的远端位置。`fetch` 更新记录，`pull` 还会尝试整合到当前分支。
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

**先确认文件是否已被跟踪。** 在仓库内用实际文件路径执行下面两条命令。

```bash
git ls-files --error-unmatch -- <file>
git status --short --untracked-files=all -- <file>
```

- **索引里没有这个路径**。检查文件是否位于当前仓库内，再用 `git check-ignore -v -- <file>` 查找命中的忽略规则。输出会给出规则来源和行号。
- **索引里已有这个路径**。新增的忽略规则不会隐藏它的修改。先确认编辑器已经保存文件，再检查[行尾转换](#s50-1)。例如，只有 CRLF 与 LF 的差异时，规范化后的内容可能完全相同。

若仍无法解释，用 `git ls-files -v` 检查索引标记。小写前缀表示设置了 `assume-unchanged`，Git 可能省略文件检查。`S` 或 `s` 表示设置了 `skip-worktree`，常用于稀疏检出。先核对标记用途，只取消误设的那一项。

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

如果实际目标是让 Git 停止跟踪生成文件，先把路径写进 `.gitignore`，再从索引移除并提交。下面的操作会保留本机文件，但提交后其他成员同步时可能删除他们的对应文件。需要保留的配置应先备份。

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

**先保住提交，再处理错误分支。** 如果正确分支还没创建，可以直接在当前提交上建分支。若正确分支已有自己的历史，切到该分支后再挑选目标提交。确认修改已经保留，再根据原分支是否共享、是否还有后续提交选择撤销方式。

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

发生冲突时，`git status` 会列出未解决的路径。编辑并检查结果后，暂存要保留的文件，再继续挑选。

```bash
git add -- <resolved-file>
git cherry-pick --continue
```

如果决定放弃整轮挑选，在冲突处理期间改用 `git cherry-pick --abort`。

<a id="s47-4"></a>

#### 47.4 确认当前整合操作

运行 `git status`，根据提示判断正在合并、变基还是挑选提交。只使用当前操作对应的 `--continue` 或 `--abort`。例如，变基时即使提示合并冲突，解决后也应执行 `git rebase --continue`。手动删除 `MERGE_HEAD` 等状态文件可能丢失继续操作所需的信息。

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

按[多账号配置案例](#cfg-id)为每个账号配置独立的 SSH 主机别名、`IdentityFile` 和 `IdentitiesOnly yes`。用 `ssh -T git@<别名>` 测试身份，再检查 `git remote -v` 中的主机名是否使用该别名。

<a id="s48-8"></a>

#### 48.8 HTTP 推送大文件失败

**先看远端拒绝推送的具体原因。** `git count-objects -vH` 能显示本地对象库的总体积，无法据此判断某个文件是否超过平台限制。

- **提示单个文件超限**。按[第 30.1 节](#s30-1)查找大对象。即使最新提交已删除文件，较早的待推送提交里仍可能包含它。根据[第 52.17 节](#s52-17)判断是否需要迁移到 LFS。
- **提示超时、代理错误或连接中断**。先核对[代理配置](#cfg-net)，再检查网络和服务端日志。在团队允许时可测试 SSH 连接。

改用 SSH 或调大 `http.postBuffer` 都无法绕过托管平台的单文件大小限制。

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

先暂停清理操作。按[第 19.1 节](#s19-1)找到重置前的提交并创建救援分支。若丢失的是未提交的编辑，先核对[第 52.3 节的恢复边界](#s52-3)。

<a id="ch50"></a>

### 50. 文件差异与换行符

先判断差异来自文件内容、行尾还是模式。`git diff --stat` 看影响范围，`git diff --summary` 看模式和路径变化，`git ls-files --eol` 对比索引与工作区行尾。

<a id="s50-1"></a>

#### 50.1 Windows 与 Linux 之间出现大量换行符变更

**先检查一个出现异常的文件。** 以 `build.bat` 为例，先看索引和工作区分别使用什么行尾，再查该路径的属性。

```bash
git ls-files --eol -- build.bat
git check-attr text eol -- build.bat
```

若输出包含 `i/lf w/crlf`，表示索引中是 LF，工作区中是 CRLF。对配置了 `text eol=crlf` 的批处理文件，这正是预期结果。路径规则没有明确指定时，再用 `git config --show-origin --get core.autocrlf` 和 `git config --show-origin --get core.eol` 核对本机配置。

例如，团队希望 Shell 脚本检出为 LF、Windows 批处理检出为 CRLF，可以在 `.gitattributes` 中写入以下规则。

```gitattributes
* text=auto
*.sh text eol=lf
*.bat text eol=crlf
```

如果已有文件需要重新规范化，按[跨平台构建案例](#cfg-eol)核对暂存差异并单独提交，避免行尾变更淹没业务改动。

<a id="s50-2"></a>

#### 50.2 `git diff` 看不到暂存内容

`git diff` 只显示还没暂存的修改。刚执行 `git add` 后，如果没有继续编辑文件，这条命令就没有输出。要查看下一次普通提交会包含哪些改动，任选下面一种写法。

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
- 若原来挑选的是合并提交，`-m` 用于挑选时确定比较基准。挑选产生的新提交通常只有一个父提交，撤销时按新提交的实际父节点数判断。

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

**变基时，先确认正在重放哪次提交。** 例如，在 `feature` 上执行 `git rebase main`，重放第二次提交时遇到冲突。此时 `ours` 包含 `main` 和已重放的第一次提交，`theirs` 对应正在重放的第二次提交。

先查看冲突状态和差异：

```bash
git status
git diff

# 查看冲突双方及共同祖先版本（文件处于未合并状态时）
git show :1:src/App.java
git show :2:src/App.java
git show :3:src/App.java
```

`:1:` 是合并基准，`:2:` 是 `ours`，`:3:` 是 `theirs`。如果一侧删除了文件，对应阶段可能不存在，用 `git ls-files -u` 确认。选错一侧且还没暂存时，可以重新对照这些版本编辑。直接选取整份文件会覆盖手工修改，也可能丢掉另一侧的有效代码。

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
```

**标签指错了提交**。如果 `v1.2.0` 已用于发布，优先用新标签 `v1.2.1` 标记正确的提交，并在发布说明中告知下游。若团队决定撤销旧标签，`git tag -d v1.2.0` 只删除本地标签，`git push origin --delete refs/tags/v1.2.0` 只删除远端标签。其他克隆仍可能保留旧标签。

**误删了远端标签**。先从可信克隆找到原标签。核对 `git rev-parse refs/tags/v1.2.0` 输出的标签引用目标，以及 `git rev-parse "v1.2.0^{}"` 输出的发布提交。确认与发布记录一致、远端标签仍缺失且允许恢复后，执行 `git push origin refs/tags/v1.2.0`。复用原附注标签可以保留说明和签名。

<a id="s52-14"></a>

#### 52.14 子模块（Submodule）目录为什么总是 Detached HEAD

父仓库用一个称为 `gitlink` 的目录条目记录子模块的提交 ID。默认执行 `git submodule update` 时，Git 检出这个指定提交，因此子模块通常处于游离态。只使用依赖时可以保持原样。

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

- Blob 保存入库后的文件内容，不保存文件名。
- Tree 记录当前目录各条目的名称、模式和对象 ID，普通文件指向 Blob，子目录指向子 Tree。
- Commit 记录根 Tree、父提交、作者、提交者、时间和说明。

例如，`a.txt` 改名为 `b.txt` 后，Tree 中的名称变了。只要入库内容不变，新旧 Tree 就可以指向同一个 Blob。

**追问：改一行代码就保存一次快照，仓库会复制整套项目吗？**

新提交指向完整的根 Tree。内容发生变化的文件通常产生新 Blob，沿路径的目录项也会更新。未变化的文件和子目录可以复用已有对象。打包时还可能对相似对象进行增量压缩。

**问题 3：工作区、暂存区和本地仓库有什么区别？**

工作区保存正在编辑的文件，暂存区记录下一次普通提交选用的版本，本地仓库保存对象和历史。比如文件暂存后又改了一行，直接执行 `git commit` 时，这一行仍留在工作区。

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
| `git reset` | 按提交重置时移动分支或 HEAD，按路径重置时只更新索引 | 提交模式可能改变分支可见的历史，路径模式不会 |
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

普通合并时，`ours` 是接收合并的一侧，`theirs` 是被合入的一侧。变基时，`ours` 包含新基底和已重放的提交，`theirs` 是正在重放的提交。示例见[第 52.10 节](#s52-10)。

<a id="s53-3"></a>

#### 53.3 恢复与安全类

**问题 15：误删分支、误执行 Reset，如何找回提交？**

先看 `git reflog --all`，它记录本地引用和 HEAD 的历史移动。找到目标 SHA 后先创建救援分支，再检查提交内容。若 Reflog 没有记录，再尝试 `git fsck --full --no-reflogs --unreachable`。越早恢复越好，避免 GC 清理不可达对象。

**问题 16：Reflog 和 `git log` 有什么区别？**

`git log` 沿父提交回溯项目历史，`git reflog` 记录本地引用的移动。比如从 `dev` 切回 `main`，没有产生新提交，但 HEAD 会多一条切换记录。详见[同一次切换，两种历史](#log-example)。

**问题 17：`git push --force` 和 `--force-with-lease` 的区别？**

`--force` 允许非快进推送，可能覆盖同事刚推送的提交。`--force-with-lease` 还会核对远端引用是否符合预期。两者都受服务端权限和分支保护限制。显式指定预期 ID 的例子见[第 26.1 节](#s26-1)。

**问题 18：为什么 `.gitignore` 忽略不了已经提交的文件？**

`.gitignore` 主要决定未追踪文件是否应被忽略。已经被 Index 追踪的文件不会因为新增规则而自动停止追踪。需要使用 `git rm --cached <file>` 更新索引，再提交删除追踪的变更；旧历史中的内容仍然存在。

**问题 19：Git 能否恢复所有误删文件？**

不能。已经 Commit 的内容通常可借助 Reflog、其他引用或对象库尝试恢复；曾经 Add 的内容有时可从对象库尝试找回；从未 Add/Commit 的未追踪文件，或被 `git clean` 删除的忽略文件，通常没有 Git 对象可恢复，应依赖 IDE 历史、系统备份或文件恢复工具。

**问题 20：常规 GC 与事故恢复时的立即清理有什么区别？**

常规 `git gc` 是正常维护操作。GC 会整理对象并清理符合条件的不可达对象。误操作后，Reflog 和不可达对象可能是最后的恢复线索；在确认恢复需求前运行立即过期 Reflog 或强制 Prune，可能减少甚至破坏恢复机会。GC 应当在理解对象可达性和备份策略后使用。

**问题 21：仓库密钥已经 Push 到公开平台，第一步是什么？**

第一步是吊销或轮换凭证，不是先改 Git 历史。之后检查访问日志和影响范围，再评估 `git filter-repo` 历史清理、远端引用同步、Fork/缓存处理、协作者重新克隆及 Secret Scanning。详细步骤见[第 30 章](#ch30)。完整模拟回答与七个追问见[第 53.7 节](#s53-7)。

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

Git 比较两棵 Tree 时，会根据消失和新增的文件内容推断改名。如果改名时还重写了大部分代码，同一次修改就可能显示为删除旧文件并新增文件。

**问题 28：Commit SHA 为什么会因修改提交说明而改变？**

提交说明也是计算 Commit ID 的输入。即使根 Tree 和父提交都没变，只改说明也会改变哈希输入，通常会得到新的提交 ID。后续提交若要改为引用这个新 ID，也需要重新创建。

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

`--force` 允许用本地历史替换远端历史，服务端仍可能拒绝。显式租约会额外检查远端是否仍指向已审核的提交。即使检查通过，也只能说明该引用符合预期，其他分支、标签和平台缓存仍需逐项核对。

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

`GitAllCommitsFinder` 汇总三类线索，按对象 ID 去重。先从分支和标签等引用查找可达提交，再从 Reflog 查找曾经指向的提交，最后用 `git fsck` 补查对象库中仍存在的不可达提交。

**结果只覆盖本地能读到的对象。** 例如，远端分支从未抓取到本地，程序就无法列出该分支独有的提交。扫描大型仓库时还要检查超时和输出截断，避免把不完整的结果当成全部历史。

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
