package io.freemytv;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Home Settings > Landscape: the chosen landscape fills the screen, and a strip of small ones runs along the bottom
 * (Off first: the classic home screen). ← → look, OK keeps the one shown, Back leaves without changing it.
 * Every landscape is drawn off the UI thread (Landscape.render), the big one at half the screen's size.
 */
public class LandscapeActivity extends Activity {
    private SceneView view;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.init(this);
        view = new SceneView(this);
        setContentView(view);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (view.onKey(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override protected void onStop() {
        super.onStop();
        if (!isChangingConfigurations()) finish();
    }

    @Override protected void onDestroy() {
        view.release();
        super.onDestroy();
    }

    static final class SceneView extends View {
        /** Off, then each landscape. */
        private static final int ITEMS = Landscape.COUNT + 1;
        private static final float THUMB_W = 224, THUMB_H = 126, GAP = 22, STRIP_BOTTOM = 70;

        private final Activity activity;
        private final float k;
        private final Handler main = new Handler(Looper.getMainLooper());
        private final ExecutorService worker = Executors.newSingleThreadExecutor();
        private final Bitmap[] thumbs = new Bitmap[ITEMS];
        private final boolean[] asked = new boolean[ITEMS];
        private Bitmap big;
        private int bigFor = -2, bigAsked = -2;
        private int focus;
        private float scroll;
        private boolean released;
        private final Paint image = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shade = new Paint();
        private final Paint title, value, hint, off;
        private final RectF rect = new RectF();
        private String valueText = "";

        SceneView(Activity a) {
            super(a);
            activity = a;
            k = getResources().getDisplayMetrics().widthPixels / 1920f;
            setFocusable(true);
            title = Ui.text(Ui.serif, 76 * k, 0xFFFFFFFF);
            value = Ui.text(Ui.regular, 28 * k, 0xCCFFFFFF);
            hint = Ui.text(Ui.regular, 24 * k, 0xA6FFFFFF);
            hint.setTextAlign(Paint.Align.RIGHT);
            off = Ui.text(Ui.semibold, 24 * k, 0xE6FFFFFF);
            off.setTextAlign(Paint.Align.CENTER);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(4 * k);
            ring.setColor(0xFFFFFFFF);
            focus = Prefs.landscape() + 1;
            scroll = target();
            describe();
        }

        void release() {
            released = true;
            worker.shutdownNow();
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            shade.setShader(new LinearGradient(0, 0, 0, h, new int[] {0x8C000000, 0x00000000, 0x00000000, 0xB3000000},
                    new float[] {0, 0.3f, 0.55f, 1}, Shader.TileMode.CLAMP));
        }

        /** The strip's scroll that keeps the focused one in view, centred where it can be. */
        private float target() {
            float step = (THUMB_W + GAP) * k, w = getResources().getDisplayMetrics().widthPixels;
            float total = ITEMS * step - GAP * k + 2 * 110 * k;
            float at = 110 * k + focus * step + THUMB_W * k / 2 - w / 2;
            return Math.max(0, Math.min(Math.max(0, total - w), at));
        }

        private void describe() {
            valueText = focus == 0 ? Ui.tr("Off")
                    : Ui.trf("{n} of {count}", "n", focus, "count", Landscape.COUNT);
            setContentDescription(Ui.tr("Landscape") + ", " + valueText);
        }

        boolean onKey(KeyEvent e) {
            boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
            switch (e.getKeyCode()) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (down) move(e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    if (!down && !e.isCanceled()) keep();
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    return true;
                default:
                    return false;
            }
        }

        private void move(int dir) {
            int next = Math.max(0, Math.min(ITEMS - 1, focus + dir));
            if (next == focus) return;
            focus = next;
            describe();
            sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_FOCUSED);
            invalidate();
        }

        private void keep() {
            if (Prefs.landscape() != focus - 1) Prefs.setLandscape(focus - 1);   // the home screen starts over with it
            activity.finish();
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() != MotionEvent.ACTION_UP) return true;
            float step = (THUMB_W + GAP) * k, top = getHeight() - (STRIP_BOTTOM + THUMB_H) * k;
            if (e.getY() < top) {
                keep();
                return true;
            }
            int at = (int) ((e.getX() + scroll - 110 * k) / step);
            if (at >= 0 && at < ITEMS) {
                focus = at;
                describe();
                invalidate();
            }
            return true;
        }

        @Override public boolean onGenericMotionEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_SCROLL) {
                move(e.getAxisValue(MotionEvent.AXIS_VSCROLL) > 0 ? -1 : 1);
                return true;
            }
            return super.onGenericMotionEvent(e);
        }

        /** Draws landscape `item - 1` at w×h off the UI thread, then hands it over. */
        private void ask(int item, int w, int h, boolean isBig) {
            if (released) return;
            final Context c = getContext().getApplicationContext();
            try {
                worker.execute(() -> {
                    Bitmap b = Landscape.render(c, item - 1, w, h);
                    main.post(() -> {
                        if (released) {
                            if (b != null) b.recycle();
                            return;
                        }
                        if (isBig) {
                            if (item != focus && b != null) {   // passed already: not kept
                                b.recycle();
                                bigAsked = -2;
                            } else {
                                if (big != null) big.recycle();
                                big = b;
                                bigFor = item;
                            }
                        } else {
                            thumbs[item] = b;
                        }
                        invalidate();
                    });
                });
            } catch (java.util.concurrent.RejectedExecutionException ignored) {
                // closing
            }
        }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w == 0) return;
            float want = target();
            scroll += (want - scroll) * 0.25f;
            if (Math.abs(want - scroll) > 0.5f) postInvalidateOnAnimation();
            else scroll = want;

            // The big one: the focused landscape (its thumbnail stretched until it comes), or a plain dark field.
            if (focus > 0 && bigFor != focus && bigAsked != focus) {
                bigAsked = focus;
                int div = Ui.LEGACY ? 3 : 2;
                ask(focus, w / div, h / div, true);
            }
            rect.set(0, 0, w, h);
            Bitmap shown = focus == 0 ? null : bigFor == focus ? big : thumbs[focus];
            if (shown != null) {
                c.drawBitmap(shown, null, rect, image);
            } else {
                c.drawColor(0xFF15131A);
            }
            c.drawRect(rect, shade);

            c.drawText(Ui.tr("Landscape"), 110 * k, 150 * k, title);
            c.drawText(valueText, 112 * k, 202 * k, value);
            c.drawText(Ui.tr("OK to choose"), w - 110 * k, 150 * k, hint);

            // The strip.
            float step = (THUMB_W + GAP) * k, tw = THUMB_W * k, th = THUMB_H * k, top = h - STRIP_BOTTOM * k - th;
            float r = Ui.CORNER * k;
            for (int i = 0; i < ITEMS; i++) {
                float x = 110 * k + i * step - scroll;
                if (x + tw < 0 || x > w) continue;
                if (i > 0 && thumbs[i] == null && !asked[i]) {
                    asked[i] = true;
                    ask(i, Math.round(tw), Math.round(th), false);
                }
                rect.set(x, top, x + tw, top + th);
                c.save();
                c.clipRect(rect);   // square-ish clip is cheap; the ring draws the rounded edge on top
                if (i > 0 && thumbs[i] != null) {
                    c.drawBitmap(thumbs[i], null, rect, image);
                } else {
                    fill.setColor(i == 0 ? 0xFF2A2730 : 0xFF221F27);
                    c.drawRect(rect, fill);
                    if (i == 0) c.drawText(Ui.tr("Off"), rect.centerX(), rect.centerY() + 9 * k, off);
                }
                c.restore();
                if (i == focus) {
                    rect.inset(-6 * k, -6 * k);
                    c.drawRoundRect(rect, r + 6 * k, r + 6 * k, ring);
                }
            }
        }
    }
}
