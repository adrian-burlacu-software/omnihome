# Coding agents in Omdroid

Omdroid uses the bundled Omarchy agents panel (`omarchy.agents`). The panel
discovers its normal usage records, refreshes on desktop startup and every
15 minutes by default, and refreshes limits when opened. Its original UI,
collectors, provider settings and configured refresh interval are retained.
No cloned widget or extra polling process is installed. The desktop must
already include `omarchy.agents` in its bar layout, as the default layout does.

The completeness hook removes the bundled panel's PRoot-only suppression
and adapts the existing agent launch/selection commands for standalone Codex.
This targets the currently bundled Omarchy scripts; an unrecognized file is
reported and left untouched. It does not update the bundled Omarchy version
or provide the newer desktop panel's account and local-model controls.

## Install and sign in to Codex

Install the official Linux ARM64 standalone CLI inside the guest, following
[OpenAI's CLI instructions](https://learn.chatgpt.com/docs/codex/cli):

```sh
curl -fsSL https://chatgpt.com/codex/install.sh | sh
~/.local/bin/codex login --device-auth
omarchy default agent codex
```

The default-agent command recognizes an existing standalone Codex installation
without requiring mise. It does not install Codex or sign in automatically.
Use the original panel's right-click action to launch the selected agent;
left-click opens usage and limits. From a project terminal, `omdroid-codex`
uses the same tablet launch mode. Sign-in remains in the normal Codex account
store; no credentials are copied into Omdroid configuration or the image.

## Local execution requires explicit consent

The verified CLI was Codex 0.172.0 on ARM64. Its normal Linux sandbox failed
with exit 182 on the test tablet. User namespaces and bubblewrap were also
blocked by Android. Signing in and querying usage worked independently of
the execution sandbox.

`omdroid-codex` explains the boundary and asks the user to type `enable` on
its first interactive launch. Without a terminal or existing consent it
refuses to execute Codex. An explicit command can also grant consent:

```sh
omdroid-codex --enable-full-access
omdroid-codex --status
```

The launcher uses `--no-daemon --sandbox danger-full-access`, with
`--ask-for-approval on-request` and the user approval reviewer. Android's app
permissions remain, but the project boundary is not enforced: Codex can
access files and services available to Omdroid, including shared storage if
granted. This does not root Android or bypass other apps' private storage.
On-request approval does not prompt for every command. Users requiring a
project sandbox should use a remote development host instead.

Consent is stored in `${XDG_CONFIG_HOME:-~/.config}/omdroid/codex-full-access`.
It only affects this launcher; global Codex permissions are not changed.
To revoke it for future launches (existing sessions must be exited separately):

```sh
omdroid-codex --disable-full-access
```

To restore the bundled panel and launchers, set `OMDROID_COMPLETE_AGENTS=0`
in `~/.config/omdroid/session.env` and start a new guest session. The normal
`OMDROID_COMPLETE=0` switch also disables this integration. Neither switch
deletes Codex, its sign-in, or the user's explicit consent record.

## Validation

```sh
python3 docs/omarchy/tools/test_agents.py
./gradlew :app:test :app:lintDebug
```

The guest files live under the existing `complete/` overlay tree, so both
fresh images and APK cold-start overlay updates receive them.
