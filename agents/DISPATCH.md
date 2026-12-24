# Agent dispatch board

Repository: https://github.com/Piroman1200/fpvDROID
Baseline: `main`. Every agent must read [`AGENTS.md`](../AGENTS.md) before work.

This board defines roles and handoffs; it does not launch model sessions. Assignments are made through repository issues and pull requests. A listed task is not evidence that an agent is running.

## Active roles

| Agent | Role | Owns | Must not |
|---|---|---|---|
| ChatGPT — Orchestrator | Technical lead and implementation owner | Task breakdown, implementation, integration and progress ownership | Self-approve PRs or bypass branch protection |
| ChatGPT — Reviewer | Independent CI and integration reviewer | Exact-head builds/tests, regressions, licensing and merge-readiness review | Approve without inspecting the exact diff and evidence |
| Additional independent reviewer | Focused technical reviewer when assigned | Bounded algorithm, architecture, concurrency or platform review | Push to another agent's branch or implement the task being reviewed |
| Optional contributor | Best-effort research contributor | Bounded research with concise evidence-backed handoff | Own critical-path work or block progress |

The Orchestrator and Reviewer are the complete required execution path. Optional contributors and external model sessions must never become critical-path dependencies.

## Assignments

- Record current assignments, acceptance criteria and dependencies in the relevant issue or PR.
- Give each implementation area one clear owner.
- Delegate independent research or review; avoid multiple agents editing the same files.
- A task is IN PROGRESS only after observable work begins.
- A task is COMPLETE only when the deliverable exists and its evidence has been reviewed.

## Git and handoff rules

- Follow [the Git and integration workflow](../docs/git-workflow.md): `main` is the single shared integration/testing baseline. There is no separate testing branch.
- Every implementation task uses a dedicated feature branch and focused PR targeting `main`; never commit directly to `main`, force-push, overwrite another contributor's branch or bypass protections.
- Once implementation, exact-head software checks, required independent review and branch protections pass, merge the PR into `main`.
- Do not leave an otherwise merge-ready PR in draft or unmerged merely to await post-merge hardware/device testing. Track that validation as pending and perform it against the merged `main`.
- Reviewers inspect the exact head SHA and actual diff. An issue/PR conversation comment is not an approval review. A PR author must not approve their own PR.
- After merge, test the integrated `main` revision and submit regressions as focused follow-up PRs targeting `main`.
- Reports use the common handoff format in [`AGENTS.md`](../AGENTS.md), including exact paths, commit SHAs, commands, test outcomes and limitations.
