# 本仓库编译与构建约定

- 本仓库的编译与构建在 box 完成，不在本机运行 Gradle 编译或构建。
- 流程固定为：本机 commit 本次构建所需的代码 → push 到 GitHub 构建分支 → box 克隆该分支 → 在 box 使用工程自带的 Gradle wrapper 完成编译、检查和构建。
- 记录本次推送的提交 SHA，确认 box 检出的提交一致后再构建；构建任务由主代理统一顺序执行。
- 用于上述构建分支同步的 commit/push 以本约定为准，优先于旧迁移交接或 Trellis 文档中的“不 commit/push”限制。
- `.codex/` 中新增且未跟踪的文件通过 `.gitignore` 忽略，不加入后续提交或 push；已有跟踪文件保留跟踪状态。
- 调用 box 前说明本次使用原因和执行步骤；当前会话尚未授权时先取得用户许可，已有明确授权时不重复询问。

# 项目红线：测试与实现范围

- 只有用户明确允许，才能新增或保留测试源码、测试 fixture、测试专用依赖和构建任务；本约定优先于 Trellis、技能及历史迁移文档中的测试要求。
- 未获明确允许时，不得新增任何测试。临时测试代码、测试脚本和 fixture 必须在完成任务前删除，不得改名后留在生产源码或文档目录。
- 2026-12-12 用户明确要求现有测试归档到 GitHub 并从项目移除；不得自动恢复归档测试。
- 通过现有编译、API 签名比对和实际游戏操作验证功能，只保留验证结果、日志、截图及归档清单。
- 不得过度防御：只处理有证据的问题和本任务必要边界，不添加假设性校验、无依据的兜底、额外确认流程或无关重构。

<!-- TRELLIS:START -->
# Trellis Instructions

These instructions are for AI assistants working in this project.

This project is managed by Trellis. The working knowledge you need lives under `.trellis/`:

- `.trellis/workflow.md` — development phases, when to create tasks, skill routing
- `.trellis/spec/` — package- and layer-scoped coding guidelines (read before writing code in a given layer)
- `.trellis/workspace/` — per-developer journals and session traces
- `.trellis/tasks/` — active and archived tasks (PRDs, research, jsonl context)

If a Trellis command is available on your platform (e.g. `/trellis:finish-work`, `/trellis:continue`), prefer it over manual steps. Not every platform exposes every command.

If you're using Codex or another agent-capable tool, additional project-scoped helpers may live in:
- `.agents/skills/` — reusable Trellis skills
- `.codex/agents/` — optional custom subagents

Managed by Trellis. Edits outside this block are preserved; edits inside may be overwritten by a future `trellis update`.

<!-- TRELLIS:END -->
