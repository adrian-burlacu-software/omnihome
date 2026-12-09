# Fonts shipped by the native panel

`app/src/main/res/font/jetbrains_mono_regular.ttf` and `jetbrains_mono_bold.ttf` are
**JetBrains Mono 2.304**, taken unchanged from the upstream release zip
`https://github.com/JetBrains/JetBrainsMono/releases/download/v2.304/JetBrainsMono-2.304.zip`
(`fonts/ttf/JetBrainsMono-Regular.ttf`, `fonts/ttf/JetBrainsMono-Bold.ttf`).

Licence: SIL Open Font License 1.1 — `OFL-JetBrainsMono.txt` in this directory is the licence from
the same archive. The font keeps its own name records; no modification is made.

The chat page in the WebView vendors the same release as two woff2 subsets
(`rootfs/overlay/etc/phoshdroid/ai/web/src/fonts/`), so native chrome and page share one typeface.
Weights: 400 and 700 only; nothing in the panel asks for another.
