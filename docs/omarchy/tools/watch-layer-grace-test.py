#!/usr/bin/env python3
"""Run the real watcher loop through mobile layer transitions on a stable monitor."""
import importlib.util
import os
import re
import shutil
import tempfile
from pathlib import Path
import sys
import unittest

sys.dont_write_bytecode = True
HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location('watch_sim', HERE / 'watch-fast-refit-test.py')
sim = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sim)

ROOT = HERE.parents[2]
BAR_QML = ROOT / 'rootfs/overlay/etc/phoshdroid/omamobile/plugins/omamobile.bar/Bar.qml'


def bar_layer_namespace():
    """The layer namespace the mobile bar's own window declares in its QML."""
    names = re.findall(r'WlrLayershell\.namespace:\s*"([^"]+)"', BAR_QML.read_text())
    if len(names) != 1:
        raise AssertionError(f'expected exactly one bar window namespace, found {names}')
    return names[0]


def layer_levels(bar_ns, logical=(540, 1260), dock=True):
    """A mobile layer set: the background, an optional bar, and the dock."""
    lvl0 = [{'namespace': 'omarchy-background', 'w': logical[0], 'h': logical[1]}]
    lvl2 = []
    if bar_ns:
        lvl2.append({'namespace': bar_ns, 'w': logical[0], 'h': 44})
    if dock:
        lvl2.append({'namespace': 'omamobile-dock', 'w': logical[0], 'h': 96})
    return {'WL-1': {'levels': {'0': lvl0, '2': lvl2}}}


class LayerGraceTest(unittest.TestCase):
    def run_case(self, missing, duration=24):
        recovered = []
        def state(t):
            return {'root': (2800, 1752), 'monitors': sim.monitor(2800, 1752),
                    'layers': sim.layers(1400, 876, 1400, dock=bool(recovered) or not missing(t)),
                    # Omnihome: an empty workspace, where the dock belongs; with a window on
                    # screen a missing dock is skipped (omarchy-watch.window_here).
                    'clients': []}
        return sim.run_sim(sim.DEFAULT_WATCH, duration, state, act_hook=recovered.append)

    def test_single_missing_sample_after_long_steady_state_does_not_restart(self):
        result = self.run_case(lambda t: 1012 <= t < 1012.25)
        self.assertTrue(result['marker'])
        self.assertEqual([], result['acts'])

    def test_separate_transitions_do_not_accumulate_into_a_fault(self):
        result = self.run_case(lambda t: 1012 <= t < 1015 or 1016 <= t < 1019)
        self.assertEqual([], result['acts'])

    def test_persistently_missing_bottom_layer_still_recovers_after_full_grace(self):
        result = self.run_case(lambda t: t >= 1012)
        self.assertEqual(1, len(result['acts']))
        self.assertGreaterEqual(result['acts'][0], 1017)
        self.assertLessEqual(result['acts'][0], 1017.25)

    def test_restarts_that_never_bring_the_dock_back_stop_at_the_cap(self):
        # Omnihome: a restarted shell that comes back without its dock (S25 FE, 0.3.2) was judged
        # whole at once ("layers fit again 0.0 s"), which reset the budget: a restart every ~25 s
        # for good. Each one now counts, and the watcher gives up after RETRY_CAP.
        def state(t):
            return {'root': (2800, 1752), 'monitors': sim.monitor(2800, 1752),
                    'layers': sim.layers(1400, 876, 1400, dock=t < 1012), 'clients': []}
        result = sim.run_sim(sim.DEFAULT_WATCH, 300, state, act_hook=lambda t: None)
        self.assertGreaterEqual(len(result['acts']), 1)
        self.assertLessEqual(len(result['acts']), 3)

    def dock_case(self, launcher_pid, dock_at=None, duration=300):
        # A fresh shell (pid 42) on an empty workspace whose dock appears at dock_at (never if None).
        def state(t):
            st = {'root': (2800, 1752), 'monitors': sim.monitor(2800, 1752),
                  'layers': sim.layers(1400, 876, 1400, dock=dock_at is not None and t >= dock_at),
                  'clients': [], 'shell_pids': [42]}
            if launcher_pid is not None:
                st['launcher_pid'] = launcher_pid
            return st
        return sim.run_sim(sim.DEFAULT_WATCH, duration, state, act_hook=lambda t: None)

    def test_a_dock_that_takes_long_to_load_is_waited_for(self):
        # The S25 FE: the dock maps ~8 s after the shell's background; a slower load is waited
        # for while the launcher has not reported in, never restarted.
        result = self.dock_case(launcher_pid=None, dock_at=1060)
        self.assertEqual([], result['acts'])

    def test_a_launcher_that_never_loads_gets_the_capped_retries(self):
        result = self.dock_case(launcher_pid=None, dock_at=None)
        self.assertGreaterEqual(len(result['acts']), 1)
        self.assertLessEqual(len(result['acts']), 3)
        self.assertGreaterEqual(result['acts'][0], 1000 + 90)

    def test_a_loaded_launcher_without_its_dock_is_a_fault_at_once(self):
        result = self.dock_case(launcher_pid=42, dock_at=None)
        self.assertGreaterEqual(len(result['acts']), 1)
        self.assertLess(result['acts'][0], 1000 + 30)
        self.assertLessEqual(len(result['acts']), 3)

    def test_a_marker_from_an_older_shell_does_not_count(self):
        result = self.dock_case(launcher_pid=7, dock_at=1060)
        self.assertEqual([], result['acts'])


class BarRecognitionTest(unittest.TestCase):
    """Readiness must accept the bar the mobile UI actually draws."""

    def test_readiness_accepts_the_namespace_the_mobile_bar_sets(self):
        ns = bar_layer_namespace()
        w = sim.load_module('omarchy_watch_bar', sim.DEFAULT_WATCH)
        tmp = tempfile.mkdtemp(prefix='watch-bar-ns.')
        try:
            os.makedirs(os.path.join(tmp, 'hypr', 's1'), exist_ok=True)
            w.RUNTIME = tmp
            st = w.evaluate((1080, 2520), (sim.monitor(1080, 2520), layer_levels(ns)))
        finally:
            shutil.rmtree(tmp, ignore_errors=True)
        self.assertEqual((540, 1260), st['logical'])
        self.assertTrue(st['bg_ok'])
        self.assertTrue(st['bar_ok'], f'the watcher does not recognise {ns} as the bar')
        self.assertTrue(st['layers_ok'])

    def test_missing_bar_logs_the_layers_that_are_mapped(self):
        def state(t):
            return {'root': (1080, 2520), 'monitors': sim.monitor(1080, 2520),
                    'layers': layer_levels(None), 'clients': []}
        # Omnihome: with Android's bars on screen (the default) the mobile bar stands down on purpose,
        # so a missing bar is not a fault there; the upstream rule holds when the host turns them off.
        saved = os.environ.get('OMNIHOME_ANDROID_BARS')
        os.environ['OMNIHOME_ANDROID_BARS'] = '0'
        try:
            result = sim.run_sim(sim.DEFAULT_WATCH, 3, state)
        finally:
            if saved is None:
                os.environ.pop('OMNIHOME_ANDROID_BARS', None)
            else:
                os.environ['OMNIHOME_ANDROID_BARS'] = saved
        self.assertFalse(result['marker'])
        inventory = [line for line in result['logs'] if line.startswith('layers present:')]
        self.assertTrue(inventory, result['logs'][:5])
        self.assertIn('omamobile-dock', inventory[0])
        self.assertNotIn('omarchy-bar', inventory[0])

    def test_missing_bar_is_fine_with_androids_bars_on_screen(self):
        def state(t):
            return {'root': (1080, 2520), 'monitors': sim.monitor(1080, 2520),
                    'layers': layer_levels(None), 'clients': []}
        saved = os.environ.pop('OMNIHOME_ANDROID_BARS', None)
        try:
            result = sim.run_sim(sim.DEFAULT_WATCH, 3, state)
        finally:
            if saved is not None:
                os.environ['OMNIHOME_ANDROID_BARS'] = saved
        self.assertTrue(result['marker'], result['logs'][:8])

    def test_bar_layer_the_mobile_ui_sets_reaches_ready(self):
        ns = bar_layer_namespace()

        def state(t):
            return {'root': (1080, 2520), 'monitors': sim.monitor(1080, 2520),
                    'layers': layer_levels(ns), 'clients': []}
        result = sim.run_sim(sim.DEFAULT_WATCH, 3, state)
        self.assertTrue(result['marker'])


if __name__ == '__main__':
    unittest.main(verbosity=2)
