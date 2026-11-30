# Coding agents in Omdroid

Omdroid uses the bundled Omarchy agents panel (`omarchy.agents`). The panel
discovers its normal usage records, refreshes on desktop startup and every
15 minutes by default, and refreshes limits when opened. Its original UI,
collectors, provider settings and configured refresh interval are retained.
No cloned widget or extra polling process is installed. Enabling the native
timer runs `omarchy-agent-usage-update` at startup and once per interval
(900 seconds by default), including while the panel is closed. Its collectors
can use CPU and network data on a phone.

## Use the desktop bar

The panel is a bar widget. Omdroid defaults to the `mobile` UI, whose
`omamobile.bar` hosts no widget panels; the agents panel cannot appear there.
Select the stock desktop bar inside the guest:

```sh
mkdir -p ~/.config/omdroid
printf 'desktop\n' > ~/.config/omdroid/ui
printf 'desktop\n' > ~/.config/omdroid/ui-pin
```

Save your work and start a new guest session to apply it. The pin keeps Android's
dock detection from selecting the mobile UI again. The desktop bar layout must
include `omarchy.agents`, as the bundled desktop layout does. Setting `ui-pin`
back to `auto` restores automatic selection. The terminal command below also
works in mobile mode without a panel.

The pinned Omarchy 4.6.0-rc1 payload includes its native agents panel and
Android adaptations for standalone Codex. Its Codex action invokes Omdroid's
consent-gated launcher directly. No runtime patch of the panel is needed.

For older desktops, the completeness hook retains the compatibility adapter
for the `omarchy-android` v0.1.1 image. It checks original file hashes and only
enables that panel after adapting the consent-gated launcher successfully.
Results go through the session hook's `complete:` logger into
`/tmp/omdroid-complete.log` and the session output.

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
refuses to execute Codex. An explicit command can also grant consent without
an interactive prompt:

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
This record is a human opt-in convention, not a security boundary: any process
running as the guest user can create or change it.
To revoke it for future launches (existing sessions must be exited separately):

```sh
omdroid-codex --disable-full-access
```

Setting `OMDROID_COMPLETE_AGENTS=0` in `~/.config/omdroid/session.env` removes
the `omdroid-codex` terminal shortcut on the next guest session. On older
desktops it also restores the original panel and launchers. On the pinned
4.6 desktop, the native panel remains available and its Codex action still
requires the same explicit consent. `OMDROID_COMPLETE=0` also disables the
shortcut. Neither switch deletes Codex, its sign-in, or the consent record;
use the revocation command above to disable execution through the launcher.

## Validation

```sh
python3 docs/omarchy/tools/test_agents.py
./gradlew :app:test :app:lintDebug
```

The guest files live under the existing `complete/` overlay tree, so both
fresh images and APK cold-start overlay updates receive them.
