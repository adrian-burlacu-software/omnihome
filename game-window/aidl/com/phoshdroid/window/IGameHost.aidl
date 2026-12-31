package com.phoshdroid.window;

import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import com.phoshdroid.window.IGameScreen;

// Unique to one running game and one foreground presentation. No launch or file API.
interface IGameHost {
    boolean attach(IGameScreen screen, in Surface target, int width, int height, int gameMode);
    void detach();
    oneway void focus(boolean focused);
    oneway void key(in KeyEvent event);
    oneway void motion(in MotionEvent event, boolean touch);
}
