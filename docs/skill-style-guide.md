# Skill style guide (IDUPI)

A skill is a runtime instruction contract for an LLM, not human documentation.
It says when to activate, what is non-negotiable, how to decide and what to
return. Information comes first: length is a consequence of the content, never
a quota to fill or a target to hit.

## Hard rules

- `name` is hyphen-case, lowercase, at most 64 characters, and is the command
  identity (`/skill:<name>`); the folder name is not identity.
- `description` is ONE physical line, YAML-safe (quoted when it contains `:`),
  and leads with the trigger words an owner or agent would actually say.
  Aim for 160 characters or less.
- Third-party frontmatter extensions (`category`, `risk`, `tags`, `tools`,
  `source`, ...) live under `metadata`. IDUPI-owned skills use only `name`,
  `description`, `license`, `metadata`, `allowed-tools` and `compatibility`.
- References point to local files that exist. Never link to a path you did not
  ship with the skill.
- A skill never contains a TODO/FIXME/TBD block: incomplete instructions are
  worse than no skill.

## Frontmatter

```yaml
---
name: my-skill
description: "Trigger: words the owner says. What the skill does."
license: Apache-2.0
metadata:
  author: "author"
  version: "1.0"
---
```

## Body

This order is a useful default, not a mandate: use the sections the skill
needs, in the order a reader would need them.

1. Activation contract: the exact situations that load it.
2. Hard rules: constraints that must not be violated.
3. Decision gates: a small table for real branches only.
4. Execution steps: ordered, each with a checkable completion criterion.
5. Output contract: exactly what to return.
6. References: local files with one purpose each.

Write imperative instructions ("Load X", "Check Y", "Return Z"), not history,
motivation or tutorial prose. Move long explanations to `references/`, code
templates and schemas to `assets/`, and repeatable helpers to `scripts/`.

## Resources

```
skills/my-skill/
  SKILL.md          # required
  references/       # local docs for concepts and edge cases
  assets/           # templates, schemas, fixtures
  scripts/          # repeatable helpers with their own tests
```

## Registry and validation

- `gentle-ai skill-registry refresh --cwd <project>` indexes skills by name,
  trigger text, scope and path. The registry is an index; `SKILL.md` remains
  the source of truth.
- `node scripts/skill-lint.mjs --strict <own-dir> --advisory <global-dir>`
  validates frontmatter, local references, broken symlinks, duplicate names
  and TODO blocks. The strict profile is for skills IDUPI owns; the advisory
  profile reports third-party extensions without failing the run.
- Both profiles fail closed when no `SKILL.md` could be parsed: an empty run
  is not a clean run.

## Quality gates

- [ ] `name` is hyphen-case and unique across the roots.
- [ ] `description` is one quoted line with the trigger words first.
- [ ] Every reference resolves to a shipped local file.
- [ ] No TODO/FIXME/TBD block remains.
- [ ] The strict linter passes on the skill's folder.
