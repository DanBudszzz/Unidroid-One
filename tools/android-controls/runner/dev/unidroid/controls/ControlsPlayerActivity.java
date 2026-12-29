package dev.unidroid.controls;

import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.widget.FrameLayout;
import com.unity3d.player.UnityPlayerActivity;
import java.io.File;

/** External ARM64 runner host. Unity's lifecycle, engine and native libraries are inherited unchanged. The menu and the editor belong to the app: here the handle only shows and hides the buttons. */
public final class ControlsPlayerActivity extends UnityPlayerActivity {
    private ControlOverlay controls;
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String game = getIntent().getStringExtra(ControlStore.EXTRA_GAME);
        String config = getIntent().getStringExtra("unidroid.runner");
        if (game == null && config != null) {
            File parent = new File(config).getParentFile(); if (parent != null) game = parent.getName();
        }
        // A direct app launch can reuse the last game without changing its layout.
        if (game == null) game = getPreferences(MODE_PRIVATE).getString("controls.game", null);
        if (game == null || !game.matches("[a-zA-Z0-9_-]{1,80}")) return;
        getPreferences(MODE_PRIVATE).edit().putString("controls.game", game).apply();
        boolean visible = getIntent().getBooleanExtra(ControlStore.EXTRA_VISIBLE, true);
        controls = new ControlOverlay(this, mUnityPlayer, mUnityPlayer::injectEvent,
            new ControlStore(ControlFiles.forGame(game)), visible, false);
        FrameLayout root = findViewById(android.R.id.content);
        root.addView(controls, new FrameLayout.LayoutParams(-1, -1));
        mUnityPlayer.requestFocus();
        Log.i("UnidroidControls", "Controls editor attached for " + game);
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        return (controls != null && controls.gameTouch(event)) || super.dispatchTouchEvent(event);
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        return super.dispatchKeyEvent(event);
    }
    @Override protected void onPause() { if (controls != null) controls.releaseInputs(); super.onPause(); }
    @Override protected void onDestroy() { if (controls != null) controls.releaseInputs(); super.onDestroy(); }
    @Override public void onWindowFocusChanged(boolean focus) {
        if (!focus && controls != null) controls.releaseInputs(); super.onWindowFocusChanged(focus);
    }
}
