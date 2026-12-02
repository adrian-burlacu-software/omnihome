# Root-capable tool calls: policy, approval and the UI card

Branch `feat/agent-root-ui`, worktree `proot-post-root-ui`. Scope: the AI proxy, `ai/web` and the
host harness. Kotlin, `rootfs/package-omarchy-rootfs.sh` and the guest scripts were left to the
guest-side agent.

Commits:

| sha | what |
|---|---|
| `dcb5e3f` | proxy: `root` in the strict parser, policy split, sudo-client execution, events, persistence |
| `31bc85a` | harness: cases 33-38 (new `docs/omarchy/tools/ai-root-cases.py`) |
| `742bd3f` | `ai/web`: root card, root chip, rebuilt bundle |
| `5e8cab8` | `ai/web/verify`: stub root script + check A13 through the UI state machine |

The Gradle gates ran on `742bd3f` (see Gates); the commits after it touch only `ai/web/verify` and
this report.

## Parser (`_parse_json_tool_call` / `parse_agent_reply`)

Keys must stay within `{"tool", "command", "why", "root"}`, `tool` must be `shell`, `command` a
non-empty string. `root` is optional and must be a JSON boolean.

| input | result |
|---|---|
| `{"tool":"shell","command":"id","root":true}` | accepted, `root: true` |
| `{"tool":"shell","command":"id","root":false}` | accepted, `root: false` |
| `{"tool":"shell","command":"id"}` | accepted, `root: false` |
| `{"tool":"shell","command":"id","root":"yes"}` | rejected (`invalid_root`), no tool call |
| `{"tool":"shell","command":"id","root":1}` | rejected (`invalid_root`) |
| `{"tool":"shell","command":"id","root":null}` | rejected (`invalid_root`) |
| `{"tool":"shell","command":"id","root":true,"extra":1}` | rejected (`invalid_keys`) |
| lone ```` ```sh ```` fence | accepted, `protocol: sh_fence`, `root: false` |

Every `parse_agent_reply` result now carries `root` (false when absent), so the agent loop can use
one field for both protocols.

## Policy as implemented

`validate_agent_command(command, root=False)`:

- empty command → denied (unchanged);
- `root: true` → allowed (empty is the only denial). The command is executed through the guest's
  sudo client, so `sudo` and `/etc/phoshdroid` are no longer hard-denied for that call;
- without `root`: a command containing `sudo` or touching `/etc/phoshdroid` is denied with
  `approval: "policy"`, and the message now names the root request as the way to ask.

Approval flow (`_stream_agent_loop`):

- a root call is never auto-run: `if auto_run and not root` keeps it on the approval path even in a
  chat with auto-run enabled, and `createToolCardFromRequest` also refuses to start a root card in
  `running`;
- a decision of `auto` on a root card (only reachable by calling the API directly; the UI no longer
  offers the button) approves that one command and does not set the chat's `auto_run`;
- execution: `sudo -n /bin/bash -lc <command>` through the sudo client, or the command as written
  when it already begins with `sudo` (so the client keeps its own option parsing). Root commands
  keep the agent's `$HOME` cwd and the 60 s command timeout.
- broker availability is probed first with `sudo -n /bin/true` (5 s cap). Missing client, stopped
  broker and silent broker each return `status: "error"`, `exit_code: null` and one output line
  (`Root command was not run: …`) instead of a hang. The path is configurable on the handler
  (`agent_sudo_path`) and defaults to the first executable `sudo` on `PATH`, which in the guest is
  the `/usr/local/bin/sudo` link to `/etc/phoshdroid/sudo`.

Events and storage:

- `command_request` and `command_result` carry `root: true` for a root call (absent otherwise, so
  non-root frames are byte-compatible with before);
- the persisted `type: "tool"` message carries `root: true`; `_normalize_message` preserves it on
  reload and old chats without the key are unchanged;
- `_build_upstream_messages` replays the tool call with `root: true` and the tool result tells the
  model the command ran as root.

The system prompt documents the optional `root` field, tells the model never to write `sudo` inside
`command`, and that a root command always asks and can never be auto-run.

## Frontend (`rootfs/overlay/etc/phoshdroid/ai/web`)

- `ToolCard`: a root request gets an amber `root` chip in the header, a banner ("Wants to run as
  root — via the guest sudo helper", or "Root command" once finished), a left accent bar and the
  command in monospace. Only Approve and Deny are offered; the auto-run button is replaced by
  "Root commands always ask; auto-run is not available."
- The root flag is normalised from `command_request`/`command_result` and from persisted tool
  messages, so a reloaded root card keeps the chip.
- Bundle rebuilt (`npm run build`): `assets/index-Co3g_JOV.js` 853,575 B raw / 255,495 B gzip-9,
  `assets/index-C_HnlXkD.css` → `index-ClEpSDuD.css` 26,317 B / 5,362 B, `index.html` 470 B / 305 B,
  gzip total 261,162 B. The previous bundle was 852,671 B JS and 25,336 B CSS, so the README's
  "about 255 KB gzipped" still holds. `dangerouslySetInnerHTML` 0 in sources / 13 in the bundle and
  "password" 2, both identical to the previous bundle (React internals); no auth, login or
  telemetry strings were added.

## Harness

`docs/omarchy/tools/ai-mode-test.sh` keeps 1-32 unchanged and adds 33-38, which call the new
`docs/omarchy/tools/ai-root-cases.py` (one case per row; the guest sudo client is a stub that
records argv and executes the wrapped command).

```
PASS 1. … (unchanged, 1-32 all PASS)
PASS 33. root: true parses (root defaults false) and its command_request and command_result carry root: true
PASS 34. root: true is never auto-run even with auto-run enabled for the chat
PASS 35. sudo and /etc/phoshdroid without root: true are denied with approval=policy
PASS 36. root call with a stopped broker or no sudo client yields tool_result status=error with a named reason, no hang
PASS 37. root must be a boolean: "root": "yes", 1 and null are all parse rejections
PASS 38. the persisted tool message carries root: true and plain tool messages stay root-free
VERDICT: PASS
```

`npm run typecheck` passes. `npm run verify` (real proxy against `verify/stub-engine.py`) passes
27/27, including the new A13:

```
A13  root card: root request carries the flag, waits for approval and keeps it on … PASS  root=true error · Root command was not run: sudo: a password is required
```

(A13 accepts either outcome: a host whose sudo is passwordless runs `echo root-verify-ok`; this host
has no broker, so the card shows the one-line failure.)

## Gates

Fresh worktree `/home/phil/.hermes/cache/scratch/omdroid-ime/gates-root-ui` at `742bd3f`, submodules
initialised, `local.properties` from `../proot-post-rename`, and `rootfs.bin`, `rootfs-agent.bin`,
`bootstrap.bin`, `desktop.bin`, `desktop.properties` hard-linked from `../proot-post-agent-img`
(the rename worktree has no `rootfs-agent.bin`). Environment:
`GRADLE_USER_HOME=~/.hermes/cache/scratch/omarchy/r7/gradle-home`,
`ANDROID_USER_HOME=/home/phil/.config/.android`, `-Dorg.gradle.jvmargs='-Xmx4g -XX:MaxMetaspaceSize=1g -Dfile.encoding=UTF-8'`,
under `flock -w 7200 ~/.hermes/cache/scratch/omarchy/r10/gradle.lock`.

| gate | result |
|---|---|
| `:app:test` | PASS — 1884 tests, 0 failures, 0 errors, 4 skipped (omdroid/tensorfold × debug/release; 220 XML suite files) |
| `:app:lintDebug` | PASS (`abortOnError = false`) — omdroidDebug 0 errors / 41 warnings; tensorfoldDebug 4 errors / 43 warnings, all four `ForegroundServiceType` on `ModelDownloadService.kt` and `ProotService.kt` (Kotlin, untouched; pre-existing, which is why the task does not abort) |
| `:app:assembleTensorfoldDebug` | PASS — `app-tensorfold-debug.apk`, 348,754,649 B, sha256 `ddf778bb3a98badb188b650f9387b547e87825f2a9d2137dc63b87f38aec7450` |

The APK carries the change: `assets/guest-overlay/etc/phoshdroid/ai/qwen-demo-server.py` contains
`agent_sudo_path`/`ROOT_HELPER_HINT`, and `ai/web/assets/index-Co3g_JOV.js` contains
`tool-card--root`.

`BUILD SUCCESSFUL in 3m 19s`, 418 tasks, `ALLDONE 0`.

## Not verified without the device

- The broker actually answering a root command inside a live AI session. That half is the guest-side
  agent's: the Kotlin service starts the second proot, and the `/etc/phoshdroid/sudo` client talks to
  `/tmp/omdroid-root/sock`. I exercised the proxy against stubs only; the real client, the real
  socket and the peer-uid check were not run here.
- Whether the guest's `/usr/local/bin/sudo` symlink resolves for the proxy's environment (it is
  created by `start.sh`; the proxy only uses `PATH`).
- The APK was assembled, not installed or booted.
