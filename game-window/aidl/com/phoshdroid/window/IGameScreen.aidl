package com.phoshdroid.window;

// Home never waits on the screen process while servicing a synchronous surface change.
oneway interface IGameScreen {
    void dismiss();
    void setLoading(boolean loading);
}
