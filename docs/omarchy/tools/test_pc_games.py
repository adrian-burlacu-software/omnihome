#!/usr/bin/env python3
"""Run under Python with GTK4 introspection. Requires no display or active desktop."""
import importlib.util
import os
from pathlib import Path
import sys
import tempfile
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[3] / 'rootfs/overlay/etc/phoshdroid'

sys.path.insert(0, str(ROOT / "complete"))


def load(path):
    spec = importlib.util.spec_from_file_location(path.stem, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def check(temp):
    os.environ.update(HOME=str(temp), XDG_DATA_HOME=str(temp), XDG_DATA_DIRS=str(temp),
                      XDG_RUNTIME_DIR=str(temp), XDG_CURRENT_DESKTOP='Hyprland',
                      OMARCHY_WATCH_LOG=str(temp / 'watch.log'))
    apps = temp / 'applications'
    apps.mkdir()
    for name, options in {
        'arcade': 'Categories=Game;ArcadeGame;',
        'hidden': 'Categories=Game;\nHidden=true',
        'background': 'Categories=Game;\nNoDisplay=true',
        'different': 'Categories=Game;\nOnlyShowIn=KDE;',
        'editor': 'Categories=Utility;',
        'mistag': 'Categories=GameTools;',
        'unavailable': 'Categories=Game;\nTryExec=omdroid-this-does-not-exist',
    }.items():
        (apps / (name + '.desktop')).write_text(
            f'[Desktop Entry]\nName={name}\nType=Application\nExec=/usr/bin/true\n{options}\n'
        )
    for name in ('omdroid-games.desktop', 'omdroid-workspace.desktop'):
        (apps / name).symlink_to(ROOT / 'complete' / name)
    games = load(ROOT / 'complete/games.py')
    assert [app.get_id() for app in games.installed()] == ['arcade.desktop']
    print('PASS library visibility, Game category, missing binary and self-exclusion')

    watch = load(ROOT / 'omarchy-watch.py')
    request = temp / 'open-games'
    with patch.object(watch, 'socket_eval', return_value='ok') as launch:
        watch.open_games('test')
        launch.assert_not_called()
        request.write_text('must never be executed')
        watch.open_games('test')
        watch.open_games('test')
        launch.assert_called_once_with('hl.exec_cmd("python3 /etc/phoshdroid/complete/games.py")', 'test')
        assert not request.exists()
    print('PASS one fixed desktop command per trigger')


if __name__ == '__main__':
    with tempfile.TemporaryDirectory() as work:
        check(Path(work))
