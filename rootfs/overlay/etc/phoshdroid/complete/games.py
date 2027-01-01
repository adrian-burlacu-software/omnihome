#!/usr/bin/env python3
"""Omdroid Games. The library and every game run in the foreground Linux desktop."""

from pathlib import Path

import steam_library
import steam_arm64
import steam_proton

import gi
gi.require_version("Gtk", "4.0")
gi.require_version("Gdk", "4.0")
from gi.repository import Gdk, Gio, GLib, Gtk, Pango

STYLE = b"""
window { background: #0e1217; color: #eaf1fc; }
label { font-family: sans-serif; font-size: 16px; }
label.kicker { color: #6ce6ae; font: bold 14px monospace; letter-spacing: 2px; }
label.heading { font-weight: 800; font-size: 31px; }
label.title { font-weight: 750; font-size: 21px; }
label.caption { color: #b6c4d5; font-size: 15px; }
label.error { color: #ff967e; font-size: 15px; }
button { background: #1b2430; color: #f3f6fe; padding: 12px 16px; border: 2px solid transparent;
         border-radius: 12px; box-shadow: none; outline: none; }
button.feature { background: linear-gradient(115deg, #173042, #272250 70%, #483476); padding: 24px 18px; }
button:hover, button:focus-visible, button:focus { border-color: #6ce6ae; }
button:active { background: #125948; }
"""

def installed():
    # Respect Hidden, NoDisplay, TryExec and environment-specific entries. GIO handles
    # quoting, field codes, Path and D-Bus activation, never a shell-expanded Exec.
    return sorted(
        (app for app in Gio.AppInfo.get_all()
         if app.get_id() != "omdroid-games.desktop" and app.should_show()
         and ("Game" in (app.get_categories() or "").split(";")
              or steam_library.STEAM_LINK.search(app.get_commandline() or ""))),
        key=lambda app: app.get_display_name().casefold(),
    )


def label(text, style="", expand=False):
    item = Gtk.Label(label=text, xalign=0, hexpand=expand)
    item.set_ellipsize(Pango.EllipsizeMode.END)
    if style:
        item.add_css_class(style)
    return item


def activate(application):
    window = application.get_active_window()
    if window:
        window.present()
        return
    window = Gtk.ApplicationWindow(application=application, title="Omdroid Games")
    window.set_default_size(800, 560)
    window.set_decorated(False)
    css = Gtk.CssProvider()
    css.load_from_data(STYLE)
    Gtk.StyleContext.add_provider_for_display(window.get_display(), css, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
    edge = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=14)
    edge.set_margin_top(20)
    edge.set_margin_bottom(18)
    edge.set_margin_start(22)
    edge.set_margin_end(22)
    window.set_child(edge)
    header = Gtk.Box(spacing=12)
    edge.append(header)
    header.append(label("OMDROID   /   GAMES", "kicker", True))
    leave = Gtk.Button(label="Desktop")
    leave.connect("clicked", lambda *_: window.close())
    header.append(leave)
    scroll = Gtk.ScrolledWindow(vexpand=True)
    scroll.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)
    edge.append(scroll)
    body = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=12)
    scroll.set_child(body)
    status = label("↑ ↓   Select      Enter   Play      Esc   Exit", "caption")
    edge.append(status)
    choices = []

    def error(message):
        status.add_css_class("error")
        status.set_text(message)

    def launch(_button, app):
        try:
            if app:
                shortcut = steam_library.managed_shortcut(app.get_commandline())
                if shortcut:
                    return play_steam(_button, shortcut)
                if not app.launch([], window.get_display().get_app_launch_context()):
                    error("Could not open " + app.get_display_name())
                    return
            else:
                game = Path(__file__).with_name("VectorRun.qml")
                # A new window owns the game. Keep the library around until it exits.
                launcher = Gio.SubprocessLauncher.new(Gio.SubprocessFlags.NONE)
                launcher.setenv("QT_QPA_PLATFORM", "wayland", True)
                launcher.setenv("QT_QUICK_BACKEND", "software", False)
                child = launcher.spawnv(["/usr/bin/qml6", str(game)])
                window.set_visible(False)

                def returned(process, result):
                    window.present()
                    choices[0].grab_focus()
                    try:
                        process.wait_check_finish(result)
                    except GLib.Error:
                        error("Vector Run could not finish. Check the desktop log.")

                child.wait_check_async(None, returned)
                return
            window.close()
        except (GLib.Error, OSError) as exc:
            error(str(exc))

    def play_local(_button):
        try:
            runner = Path(__file__).with_name("steam_play.py")
            Gio.Subprocess.new(["/usr/bin/python3", str(runner), "auto"], Gio.SubprocessFlags.NONE)
            window.close()
        except GLib.Error as exc:
            error(str(exc))

    def open_client(_button):
        try:
            Gio.Subprocess.new(steam_arm64.desktop_command(), Gio.SubprocessFlags.NONE)
            window.close()
        except GLib.Error as exc:
            error(str(exc))

    def setup_proton(_button):
        try:
            setup = Path(__file__).with_name("steam_proton.py")
            Gio.Subprocess.new(["/usr/bin/foot", "--title=Omdroid GE-Proton",
                                "/usr/bin/python3", str(setup)], Gio.SubprocessFlags.NONE)
            window.close()
        except GLib.Error as exc:
            error(str(exc))

    def play_steam(_button, appid):
        try:
            Gio.Subprocess.new(steam_library.command(appid), Gio.SubprocessFlags.NONE)
            window.close()
        except (ValueError, GLib.Error) as exc:
            error(str(exc))

    def add(app=None, *, local=False, steam=None):
        button = Gtk.Button()
        row = Gtk.Box(spacing=14)
        button.set_child(row)
        if app and app.get_icon():
            icon = Gtk.Image.new_from_gicon(app.get_icon())
            icon.set_pixel_size(40)
            row.append(icon)
        info = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6, hexpand=True)
        row.append(info)
        if local:
            info.append(label("The Powder Toy", "title"))
            info.append(label("Steam build   ·   Auto   ·   22 MB first download", "caption"))
        elif steam:
            info.append(label(steam[1], "title"))
            info.append(label("Installed in Steam", "caption"))
        elif app:
            info.append(label(app.get_display_name(), "title"))
            info.append(label(app.get_description() or app.get_executable(), "caption"))
        else:
            button.add_css_class("feature")
            info.append(label("01    /    ARCADE", "kicker"))
            info.append(label("Vector Run", "heading"))
            info.append(label("Dodge barriers. Collect crystals.", "caption"))
        play = label("PLAY", "kicker")
        play.set_ellipsize(Pango.EllipsizeMode.NONE)
        row.append(play)
        if local:
            button.connect("clicked", play_local)
        elif steam:
            button.connect("clicked", play_steam, steam[0])
        else:
            button.connect("clicked", launch, app)
        body.append(button)
        choices.append(button)

    add()
    add(local=True)
    client = Gtk.Button(label="Open Steam Client  ·  ARM64  ·  ~600 MB first download")
    client.connect("clicked", open_client)
    body.append(client)
    choices.append(client)
    root = steam_arm64.destination()
    if steam_arm64.managed(root):
        tools = root / "compatibilitytools.d"
        if not tools.is_symlink() and steam_proton.ready(tools / steam_proton.TOOL):
            hint = Gtk.Label(label="Restart Steam, then select " + steam_proton.NAME
                             + " in the game’s Properties → Compatibility.", xalign=0, wrap=True)
            hint.add_css_class("caption")
            body.append(hint)
        else:
            proton = Gtk.Button(label="Install GE-Proton ARM64 for Windows games  ·  683 MB")
            proton.connect("clicked", setup_proton)
            body.append(proton)
            choices.append(proton)
    games = installed()
    shortcuts = {link[1] for app in games if (link := steam_library.STEAM_LINK.search(app.get_commandline() or ""))}
    steam = [game for game in steam_library.games() if game[0] not in shortcuts]
    body.append(label("LINUX LIBRARY    /    %02d" % (len(games) + len(steam)), "kicker"))
    for app in games:
        add(app)
    for game in steam:
        add(steam=game)
    if not games and not steam:
        hint = Gtk.Label(label="Install a Linux game with a Game desktop entry and reopen the library to see it here.",
                         xalign=0, wrap=True, max_width_chars=52)
        hint.add_css_class("caption")
        body.append(hint)
    choices.append(leave)

    def press(_controller, key, _code, state):
        if state & (Gdk.ModifierType.CONTROL_MASK | Gdk.ModifierType.ALT_MASK):
            return False
        focus = window.get_focus()
        pos = choices.index(focus) if focus in choices else 0
        if key == Gdk.KEY_Escape:
            window.close()
        elif key in (Gdk.KEY_Up, Gdk.KEY_Down, Gdk.KEY_Left, Gdk.KEY_Right):
            step = -1 if key in (Gdk.KEY_Up, Gdk.KEY_Left) else 1
            choices[(pos + step) % len(choices)].grab_focus()
        elif key in (Gdk.KEY_Return, Gdk.KEY_KP_Enter, Gdk.KEY_space):
            choices[pos].emit("clicked")
        else:
            return False
        return True

    keys = Gtk.EventControllerKey()
    keys.set_propagation_phase(Gtk.PropagationPhase.CAPTURE)
    keys.connect("key-pressed", press)
    window.add_controller(keys)
    window.fullscreen()
    window.present()
    choices[0].grab_focus()


if __name__ == "__main__":
    library = Gtk.Application(application_id="org.omdroid.Games")
    library.connect("activate", activate)
    raise SystemExit(library.run(None))
