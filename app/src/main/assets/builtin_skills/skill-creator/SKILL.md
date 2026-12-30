---
name: skill-creator
description: >-
  Create new Agent Skills or update existing ones. Use when the user wants to make a skill,
  turn a workflow, prompt, or set of instructions into a reusable skill, or improve an existing skill.
---

# Skill Creator

A skill is a directory with a `SKILL.md` file (YAML frontmatter + Markdown instructions) and optional supporting files. Only the `name` and `description` of enabled skills are always in context; the body is loaded with the `use_skill` tool when a request matches, and supporting files are loaded only when needed.

## Where skills live

Only the local PRoot workspace mounts the app's skills. Never install a skill in a remote workspace, including SSH and cloud sandboxes. If several workspaces are available, select the local one for skill files.

- Agent Skills are stored on the user's device. Without a local PRoot workspace (including on SSH), use `use_skill` to read enabled skills and linked files, and `save_skill` to create or update user skills. The tool requests the user's approval for each write. Send `name` and `content` for SKILL.md first, then use `path` for each supporting text file.
- In a local PRoot workspace, user skills are mounted at `/skills/<name>/`. You can use `workspace_write_file` and `workspace_edit_file` there. Built-in skills are mounted read-only at `/builtin_skills/<name>/`.
- To customize a built-in skill, create a user skill with the same name. It will override the built-in version.
- A new skill shows up in the app's skill list automatically, but is disabled by default. Always tell the user to enable it for their assistant (Skills tab of the extensions panel in the chat input, or the assistant's extension settings).

## Workflow

1. **Understand the use cases.** Figure out what the skill should do, when it should trigger, and what good output looks like. If the conversation already shows the workflow (e.g. "turn what we just did into a skill"), extract it instead of asking. Ask only about what you cannot infer, and keep questions few.
2. **Plan the contents.** Decide what goes in `SKILL.md`, what belongs in reference files, and what repetitive or fragile work should be a script.
3. **Check for conflicts.** In local PRoot, list `/skills` and read an existing skill before overwriting it. Elsewhere, check the available skills and use `use_skill` to read an enabled skill of the same name. If the existing skill cannot be checked, confirm the name and intended changes with the user before submitting the write for approval.
4. **Write the files.**
5. **Validate** with the checklist below. Run every script at least once.
6. **Report** the files created, remind the user to enable the skill, and suggest a prompt to try it.

## SKILL.md format

```markdown
---
name: my-skill
description: What the skill does, and when to use it.
---

# My Skill

Instructions...
```

Frontmatter rules:

- The file must start with `---` on the first line, and the frontmatter must be closed with `---`.
- `name` (required): MUST be identical to the directory name. Use lowercase letters, digits and hyphens, at most 64 characters. Never use `/` or `\`, and never start with `.`.
- `description` (required): at most 1024 characters, longer text is truncated. This is the only part the model sees before loading the skill, so state both what the skill does and when to use it, including the keywords a user would likely say. Write it in third person.
- `compatibility` (optional): environment requirements, e.g. `Requires a workspace with python3`.
- All values must be plain strings. Quote a value, or use a `>-` folded block, if it contains `: ` or `#`, or starts with a special character such as `[`, `{`, `*`, `&`, `!`, `|`, `>`, `'`, `"`, `%` or `@`.

The body contains instructions for the model that will use the skill. Write in the imperative, and keep it focused. Keep it under about 500 lines and move details into reference files.

## Supporting files

Use this layout:

```
/skills/my-skill/
├── SKILL.md
├── references/   # detailed docs, loaded on demand
├── scripts/      # executable helpers
└── assets/       # templates and other files used in the output
```

- **References**: link each one from `SKILL.md` with a relative Markdown link, e.g. `[API reference](references/api.md)`. The `use_skill` tool only loads files whose paths appear in such links. Say when each file should be read. Keep references one level deep, and do not chain references to other references.
- **Scripts**: use them for deterministic or repetitive work where writing code each time would be wasteful or error-prone.
  - Scripts at `/skills/<name>/scripts/` can run in a local PRoot workspace. On SSH, skills are on the phone. If the user needs to run a script remotely, read its linked text with `use_skill` and place a working copy in the remote workspace.
  - In `SKILL.md`, refer to scripts by absolute path (e.g. `/skills/my-skill/scripts/convert.py`) so they work from any working directory, and document their arguments and output.
  - Start each script with a shebang and run `chmod +x` on it.
  - The workspace rootfs is chosen by the user, so do not assume any interpreter or package is installed. Check with `command -v python3` (or similar), and declare requirements in `compatibility`.
- **Assets**: `use_skill` can only read text files. Binary files can only be used from the local workspace.

Do not add README, CHANGELOG or other files that do not help the model do the task.

## Writing guidelines

- Be concise. The model is already capable, so only include knowledge it would not have: domain rules, conventions, exact formats, pitfalls and preferences.
- Prefer concrete examples over abstract rules. Show input/output pairs when the format matters.
- Match the level of detail to how fragile the task is. Give exact steps or a script for error-prone operations. Give guidance and let the model decide for open-ended tasks.
- Give output templates when the result must follow a fixed structure.
- For a multi-step process, use a numbered checklist the model can follow.

## If skill file tools are unavailable

If neither `save_skill` nor a writable local `/skills` mount is available, output the complete `SKILL.md` in one code block. Tell the user to add it from the Agent Skills page (tap **+**, choose **Add manually**, and paste the content). A skill with multiple files can be packed as a `.zip` and added with **Import from file**.

## Validation checklist

- [ ] The directory name equals the `name` field.
- [ ] The frontmatter parses as YAML: it starts on line 1, is closed with `---`, and special characters are quoted.
- [ ] `description` says what the skill does and when to use it, in at most 1024 characters.
- [ ] Every file linked from `SKILL.md` exists at that relative path.
- [ ] Every script is executable, has been run successfully, and its requirements are listed in `compatibility`.
- [ ] Check for a name conflict with an existing user or built-in skill.
