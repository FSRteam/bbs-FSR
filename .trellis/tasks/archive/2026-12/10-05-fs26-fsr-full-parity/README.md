# 固定 FS 迁移：完成复核与归档

本任务的固定源码迁移与构建验证于 2026-12-06 完成；复核资料于 2026-12-09 归档到独立分支 `codex/fs26-review-archive-20261209`。该分支基于远程 master，只追加归档文档与凭据。迁移代码另见 [PR #35](https://github.com/FSRteam/bbs-FSR/pull/35)，PR 尚未合并。

## 范围与完成状态

| 范围 | 原始提交数 | 原始记录数 | 未闭合记录 |
| --- | ---: | ---: | ---: |
| FS 2.5 `8d99d77fe` → FS 2.6 `ff123da7a` | 426 | 14,826 | 0 |
| FS 2.6 → 固定 FS 2.7 终点 `da84e5f8f` | 250 | 12,045 | 0 |
| 固定迁移总范围 | 676 | 26,871 | 0 |

2.5→2.6 的 426 个提交按真实 Git 祖先集合核验。完整审计使用拓扑顺序；2.6 节点在审计顺序中是第 430 项，不能直接把清单前 426 行当成这个版本区间。

所有 26,871 个唯一原始 ID 均属于最终 closed 集合，open、holds 和 inherited debit 为 0。替代、撤回、平台差异与 FSR 保留项按原始审计的处置理由闭合，closed 不表示逐行照搬上游源码。

生产源码为 `dabdc2730220b570d195fddfaa35ed8e27fb2ee9`，完整 Git tree 为 `62030818fea096347b9ce633a6586817f7e8ea25`。PR 初始集成提交 `7bf3573af889d7ed452b24331b24f6c377c0bafa` 与该快照的文件树完全相同；本归档提交仅追加文档和复核凭据。

## 验证

Gate195 在 InstaBox 核对提交 SHA 后，以工程 wrapper 执行：

```sh
./gradlew -Pneogradle.subsystems.decompiler.maxMemory=3072m check build apiCheck jar --continue --no-daemon --no-parallel --max-workers=1 --console=plain
```

exit 0，29 项既有执行测试任务通过，236 项受保护输入未变。构建日志、交付状态、API 签名和 jar 哈希已重新核验。产物仍为 `BBS_FSR_beta_v0.0.11.jar`，SHA-256 为 `7f82e942c03aa013f8886d54911035b8c7e0572e41a8d0bb143c9c1969eb5db4`。

PR 初始提交的 GitHub CI 已通过：[运行 47976857560](https://github.com/FSRteam/bbs-FSR/actions/runs/47976857560)。这项结果属于上述初始提交；后续归档提交以对应的新 CI 结果为准。

真实客户端 GUI/GL、Iris 和设备运行验收尚未执行。固定终点之后到 `d697ac7db` 的 7 个上游提交也不在本任务完成声明内；因此不宣称完整目标 FS 2.7 已交付。FSR 自身版本仍为 `0.0.11`。

## 复核资料入口

- `commit-review.csv`：676 个提交的 SHA、版本区间、原始记录数、闭合数与原始捕获哈希。
- `completion.json`：本次复核的范围、数量和归档摘要。
- `evidence/current/`：未经改写的最终账本、完整性凭据、结算凭据、v132 批次报告、Gate195 日志与状态。
- `evidence/task-research-*.tar.gz`：本任务全部原始 research 文件，包括 676 份原始 JSON 捕获及 diff、历史审计和复核资料。
- `evidence/recovery-*.tar.gz`：接管恢复目录中的 JSON、Markdown、文本、patch 和 Python 复核凭据；完整处置理由、源码绑定与独立复核记录保留在这些原始文件中。
- `evidence/files.csv`：每个归档成员的 SHA-256、字节数、原绝对路径和所在压缩包，用于恢复凭据中的原路径引用。
- `evidence/archives.json`、`evidence/SHA256SUMS`：压缩包索引与校验和。

压缩包均小于 GitHub 单文件限制。构建 jar、构建交付 tar、Git 对象库、会话导出和缓存保留在本机或既有构建交付中；复核包通过提交 SHA、构建状态与产物哈希关联它们。

可在 `evidence` 目录校验压缩包：

```sh
sha256sum -c SHA256SUMS
```

历史凭据仍保留原始绝对路径和字节哈希；任务从活动目录移动到了本归档目录。`files.csv` 提供原路径到压缩包成员的对应关系。`task.json` 中的历史 checkpoint 属于恢复过程；最终完成状态以 `completion.json` 和 `evidence/current/` 为准。
