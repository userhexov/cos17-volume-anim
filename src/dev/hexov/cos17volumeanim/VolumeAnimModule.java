package dev.hexov.cos17volumeanim;

import android.animation.ValueAnimator;
import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.Interpolator;
import android.view.animation.OvershootInterpolator;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Spring entrance animation for the ColorOS 17 volume slider.
 *
 * The vertical volume pill flows out of the screen edge, grows from its
 * bottom anchor with a spring, the fill level rises to the current volume
 * and the speaker icon pops in. A short amplitude-shaped haptic follows the
 * same curve.
 */
public final class VolumeAnimModule implements IXposedHookLoadPackage {

    private static final String TAG = "VolumeAnim";
    private static final String TARGET_PACKAGE = "com.android.systemui";
    private static final String DIALOG_VIEW_CLASS =
            "com.oplus.systemui.volume.view.OplusVolumeDialogView";
    private static final String ROW_CLASS = "com.oplus.systemui.volume.view.OplusVolumeRow";
    private static final String SEEKBAR_CLASS =
            "com.oplus.systemui.volume.OplusVolumeSeekBar";
    private static final String ICON_CLASS =
            "com.oplus.systemui.volume.OplusEffectiveAnimationView";
    private static final String ANIM_UTIL_CLASS =
            "com.oplus.systemui.volume.utils.VolumePropertyAnimationUtil";

    // Resource ids inside SystemUI (resolved at runtime by class as fallback).
    private static final int ID_ROW_SLIDER = 0x7f0a0c6f;
    private static final int ID_ROW_ICON = 0x7f0a1099;

    private static final long GROW_MS = 420L;
    private static final float SLIDE_DP = 48f;
    private static final long FILL_MS = 380L;
    private static final long FILL_QUICK_MS = 160L;
    private static final float GROW_FROM = 0.15f;
    private static final long ENTRANCE_GAP_MS = 900L;

    private static long sLastAnimAt;
    private static Interpolator sSpring;
    private static ClassLoader sHostLoader;

    // Spring-shaped haptic curve: amplitude follows the settle of the pill.
    private static final int[] HAPTIC_AMPS = {28, 48, 72, 96, 112, 88, 58, 34};
    private static final int[] HAPTIC_GAPS = {0, 18, 26, 16, 26, 18, 30, 22};


    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!TARGET_PACKAGE.equals(lpparam.packageName)) {
            return;
        }
        sHostLoader = lpparam.classLoader;
        try {
            Class<?> dialogView = XposedHelpers.findClass(DIALOG_VIEW_CLASS, lpparam.classLoader);
            Class<?> row = XposedHelpers.findClass(ROW_CLASS, lpparam.classLoader);
            XposedHelpers.findAndHookMethod(dialogView, "showSliderVolume", row,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object customDialog =
                                        XposedHelpers.getObjectField(param.thisObject, "volumeDialog");
                                Object window = XposedHelpers.callMethod(customDialog, "getWindow");
                                final View decor =
                                        (View) XposedHelpers.callMethod(window, "getDecorView");
                                decor.postDelayed(() -> {
                                    try {
                                        animate(decor);
                                    } catch (Throwable t) {
                                        Log.w(TAG, "animation failed", t);
                                    }
                                }, 120L);
                            } catch (Throwable t) {
                                Log.w(TAG, "hook failed", t);
                            }
                        }
                    });
            Log.i(TAG, "hooks installed");
        } catch (Throwable t) {
            XposedBridge.log("[VolumeAnim] hook failed: " + t);
        }
    }

    private static void animate(View decor) {
        long now = SystemClock.uptimeMillis();
        if (now - sLastAnimAt < 120L) {
            return;
        }
        View seekBar = findView(decor, ID_ROW_SLIDER, SEEKBAR_CLASS);
        if (seekBar == null) {
            Log.d(TAG, "seekbar not found");
            return;
        }
        boolean entrance = now - sLastAnimAt > ENTRANCE_GAP_MS;
        sLastAnimAt = now;
        Log.d(TAG, "animate entrance=" + entrance
                + " progress=" + XposedHelpers.callMethod(seekBar, "getProgress"));

        setAnimating(seekBar, true);
        int target = (Integer) XposedHelpers.callMethod(seekBar, "getProgress");

        if (entrance) {
            float slide = SLIDE_DP * seekBar.getResources().getDisplayMetrics().density;
            seekBar.setAlpha(0f);
            seekBar.setScaleY(GROW_FROM);
            seekBar.setPivotY(seekBar.getHeight());
            seekBar.setTranslationX(slide);
            seekBar.animate()
                    .alpha(1f)
                    .scaleY(1f)
                    .translationX(0f)
                    .setDuration(GROW_MS)
                    .setInterpolator(spring())
                    .start();
            XposedHelpers.callMethod(seekBar, "setProgress", 0);
            animateFill(seekBar, 0, target, FILL_MS);
            vibrateAlongCurve(seekBar);
        } else {
            animateFill(seekBar, (Integer) XposedHelpers.callMethod(seekBar, "getProgress"),
                    target, FILL_QUICK_MS);
        }

        View icon = findView(decor, ID_ROW_ICON, ICON_CLASS);
        if (icon != null && entrance) {
            icon.setAlpha(0f);
            icon.setScaleX(0.4f);
            icon.setScaleY(0.4f);
            icon.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setStartDelay(60L)
                    .setDuration(GROW_MS)
                    .setInterpolator(spring())
                    .start();
        }
    }

    private static void animateFill(View seekBar, int from, int to, long duration) {
        ValueAnimator animator = ValueAnimator.ofInt(from, to);
        animator.setDuration(duration);
        animator.setInterpolator(new OvershootInterpolator(0.6f));
        animator.addUpdateListener(a ->
                XposedHelpers.callMethod(seekBar, "setProgress", a.getAnimatedValue()));
        animator.addListener(new android.animation.AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override
            public void onAnimationCancel(android.animation.Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                if (!cancelled) {
                    XposedHelpers.callMethod(seekBar, "setProgress", to);
                }
                setAnimating(seekBar, false);
            }
        });
        animator.start();
    }

    private static void vibrateAlongCurve(View view) {
        try {
            Context context = view.getContext();
            Vibrator vibrator;
            if (Build.VERSION.SDK_INT >= 31) {
                VibratorManager manager = (VibratorManager)
                        context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                vibrator = manager.getDefaultVibrator();
            } else {
                vibrator = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
            }
            if (vibrator == null || !vibrator.hasVibrator()) {
                return;
            }
            boolean hapticsOn = android.provider.Settings.System.getInt(
                    context.getContentResolver(), "haptic_feedback_enabled", 1) == 1;
            if (!hapticsOn) {
                return;
            }
            if (!vibrator.hasAmplitudeControl()) {
                vibrator.vibrate(VibrationEffect.createOneShot(30, 80));
                return;
            }
            long[] timings = new long[HAPTIC_AMPS.length * 2];
            int[] amplitudes = new int[HAPTIC_AMPS.length * 2];
            for (int i = 0; i < HAPTIC_AMPS.length; i++) {
                timings[i * 2] = HAPTIC_GAPS[i];
                amplitudes[i * 2] = 0;
                timings[i * 2 + 1] = 12;
                amplitudes[i * 2 + 1] = HAPTIC_AMPS[i];
            }
            vibrator.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1));
        } catch (Throwable t) {
            Log.w(TAG, "haptic failed", t);
        }
    }

    private static void setAnimating(View seekBar, boolean value) {
        try {
            XposedHelpers.setBooleanField(seekBar, "mIsAnimating", value);
        } catch (Throwable t) {
            Log.w(TAG, "mIsAnimating unavailable", t);
        }
    }

    private static Interpolator spring() {
        if (sSpring != null) {
            return sSpring;
        }
        try {
            Class<?> util = Class.forName(ANIM_UTIL_CLASS, false, sHostLoader);
            Object instance = XposedHelpers.getStaticObjectField(util, "INSTANCE");
            Object interpolator =
                    XposedHelpers.callMethod(instance, "getVOLUME_PANEL_EXPAND_INTERPOLATOR");
            if (interpolator instanceof Interpolator) {
                sSpring = (Interpolator) interpolator;
                Log.d(TAG, "stock spring loaded");
                return sSpring;
            }
        } catch (Throwable t) {
            Log.d(TAG, "stock spring unavailable: " + t);
        }
        sSpring = new OvershootInterpolator(0.7f);
        return sSpring;
    }

    private static View findView(View root, int id, String className) {
        View byId = root.findViewById(id);
        if (byId != null) {
            return byId;
        }
        return findByClass(root, className);
    }

    private static View findByClass(View view, String className) {
        if (className.equals(view.getClass().getName())) {
            return view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findByClass(group.getChildAt(i), className);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }
}
