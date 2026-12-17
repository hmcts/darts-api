# DARTS skills

Use shared DARTS workflows alongside the API's own guidance. Codex reads [AGENTS.md](../AGENTS.md), and GitHub Copilot reads
[Copilot instructions](../.github/copilot-instructions.md), which also direct it to the API guidelines.

## Available workflows

| Workflow | Location | When to use it |
| --- | --- | --- |
| `create-ticket` | `darts-dev-agent-skills/skills/common/create-ticket` | Draft or refine tickets with implementation steps and testable acceptance criteria. |
| `handover-context` | `darts-dev-agent-skills/skills/common/handover-context` | Save or resume a safe technical handover for another developer or agent. |
| [Automated Task Generator](automated-task-generator/README.md) | `skills/automated-task-generator` in this repository | Create automated-task wiring, configuration, a runner and a domain service stub. |

Shared workflows are maintained in the [DARTS development skills repository](https://github.com/hmcts/darts-dev-agent-skills).
Each application selects the workflows relevant to it. API can select common and backend skills as they become available.

## Set up shared skills

These steps work on macOS and Linux. You need Git, access to the shared repository, and Codex or a GitHub Copilot client that supports Agent Skills.
For Copilot in IntelliJ, check that the installed plugin supports Agent Skills in agent mode; chat and code completion alone are not enough.

Keep the shared checkout beside `darts-api`. The parent directory name is your choice:

```text
project/git/
  darts-api/
  darts-dev-agent-skills/
```

From the `darts-api` root, clone the shared repository if you do not already have it:

```sh
git clone https://github.com/hmcts/darts-dev-agent-skills.git ../darts-dev-agent-skills
```

Run the following from the `darts-api` root to connect both shared skills for both agents. It checks each source, preserves existing destinations,
and keeps the links out of Git using local exclusions:

```sh
for skill_name in create-ticket handover-context; do
  shared_skill_dir="../darts-dev-agent-skills/skills/common/$skill_name"
  if [ ! -f "$shared_skill_dir/SKILL.md" ]; then
    printf 'No completed skill found at %s/SKILL.md\n' "$shared_skill_dir"
    continue
  fi
  for skills_dir in .agents/skills .github/skills; do
    skill_link="$skills_dir/$skill_name"
    if [ -e "$skill_link" ] || [ -L "$skill_link" ]; then
      printf 'Already present: %s. Check its target and local exclusion.\n' "$skill_link"
      continue
    fi
    mkdir -p "$skills_dir"
    exclude_file=$(git rev-parse --git-path info/exclude)
    if ! git check-ignore -q -- "$skill_link"; then
      printf '\n/%s\n' "$skill_link" >> "$exclude_file"
    fi
    ln -s "../../../darts-dev-agent-skills/skills/common/$skill_name" "$skill_link"
  done
done
```

The links use these discovery locations:

| Agent | Local link |
| --- | --- |
| Codex | `.agents/skills/<skill-name>` |
| GitHub Copilot | `.github/skills/<skill-name>` |

Each link is a shortcut to the same shared folder. Keep it untracked; application-specific skills can still be committed separately.
Each developer repeats this setup in their own checkout. A hosted agent needs its own setup because it cannot read a developer's local folders.

## Check the setup

From the `darts-api` root:

```sh
for skill_name in create-ticket handover-context; do
  for skills_dir in .agents/skills .github/skills; do
    skill_link="$skills_dir/$skill_name"
    ls -l "$skill_link"
    test -r "$skill_link/SKILL.md" && printf 'Skill is readable\n'
    git check-ignore -v -- "$skill_link"
  done
done
git status --short
```

All four links should resolve to the selected shared skills and have matching exclusions. They should not appear among changes to commit.

Open `darts-api` in a fresh agent session and check that `create-ticket` and `handover-context` appear in its skill list.
In the Codex CLI or IDE extension, use `/skills`.
In a supported IntelliJ Copilot plugin, open Copilot Chat settings, then **Customizations**, and inspect the workspace skills.

Select `create-ticket` using the client's skill controls and ask it:

```text
Draft one ticket for darts-api to document the existing unit-test command and its prerequisites in the README.
Scope: documentation only. Use the repository's existing commands. Return the draft here; do not change files or publish a ticket.
```

Check the activity for use of the selected skill and inspect the draft for implementation steps and numbered Given/When/Then acceptance criteria.
A readable file or correctly formatted answer alone does not establish native skill discovery. Restart the agent if the newly linked skill is missing.

The shared checkout's `docs/codex-setup.md` and `docs/copilot-setup.md` cover client requirements, discovery, troubleshooting and removing links.

## Continue a subject across sessions

Subject handovers live in `../darts-dev-agent-skills/context/subjects/<subject>.md`, with an index and content rules in that checkout's `context/README.md`.
They contain the goal, agreed decisions, verified progress, code references, checks and next steps. They can cover several repositories.
Keep only safe technical context; exclude secrets, personal data, real business data, payloads, logs and other sensitive information.

Before finishing work spanning sessions, ask the agent to save or refresh the subject using `handover-context`:

```text
Save a handover for CP SOAP to REST requests in the shared DARTS context.
Include the current scope, decisions, implementation references, checks and next steps, excluding sensitive information.
Tell me which changes still need sharing for another developer to resume.
```

Review and share the handover through the team's normal Git process, together with the application changes needed to continue.
The agent should state whether the handover and code are still local. Uncommitted or unpushed work is not transferred by a handover note.

The receiving developer refreshes the shared checkout and relevant application code while preserving their local work.
In a new API session, identify the subject:

```text
Use handover-context to resume CP SOAP to REST requests from the shared DARTS context.
Check the record against this checkout, then summarise the current position and next step before changing code.
```

The API's native startup instructions direct both agents to the shared index and only the matching record. The agent should ask if the subject is ambiguous,
verify stale or unavailable references, and use the current request and repository instructions to decide what to do.
If the shared context is unavailable, report that gap rather than inventing history or saving notes in this repository.
The CP SOAP to REST wording above is an invocation example; it does not establish that a handover for that subject already exists.
Agent chat history, private memory and caches are not stored or synchronised by this workflow.

## Keep shared skills up to date

Finish work using the current skill and review local changes before updating the shared checkout:

```sh
git -C ../darts-dev-agent-skills status --short
git -C ../darts-dev-agent-skills pull --ff-only
```

Run these commands from the API root. Updated files become available to all repositories linked to the relevant skill on your machine.
Other developers update their own checkouts. Local edits and branch changes in the shared checkout also affect linked skills.
Check the skill again after updating, starting a fresh agent session if needed. Newly selected skills need their own links and local exclusions.

## Use the automated-task generator

The existing [Automated Task Generator](automated-task-generator/README.md) remains in this repository. Open
`skills/automated-task-generator/automated-task-generator.md`, supply the requested inputs and ask the agent to follow it.
It is a manually invoked guide and does not require the shared links above.

Keep API-specific workflows under `skills/<skill-name>/`, with a README, the workflow guide and any focused examples together.
Workflows shared across DARTS repositories belong in `darts-dev-agent-skills`.
