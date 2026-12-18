/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.settingslib.utils;

import android.content.Context;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.View;

/**
 * Utility class for haptic feedback on Settings switches and sliders.
 *
 * <p>Feedback is performed only when:
 * <ul>
 *     <li>Settings preference vibration is enabled</li>
 *     <li>The system permits haptic feedback for the view</li>
 * </ul>
 */
public class HapticFeedbackUtils {

    /** Settings.System key used to gate haptic feedback for Settings controls. */
    public static final String PREFERENCE_VIBRATION_SETTING =
            "accessibility_preference_vibration_enabled";

    private static final VibrationAttributes TOUCH_ATTRIBUTES =
            new VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_TOUCH)
                    .build();

    private HapticFeedbackUtils() {
    }

    /**
     * Checks if vibration for settings preferences is enabled.
     */
    public static boolean isPreferenceVibrationEnabled(Context context) {
        return Settings.System.getInt(
                context.getContentResolver(),
                PREFERENCE_VIBRATION_SETTING,
                1) == 1;
    }

    public static void performToggleFeedback(View view) {
        performToggleFeedback(view, /* wasEnabled= */ false);
    }

    /** Performs toggle feedback for a Compose preference using its context. */
    public static void performToggleFeedback(Context context, boolean wasEnabled) {
        if (context == null) {
            return;
        }
        final boolean enabled = isPreferenceVibrationEnabled(context);
        if (wasEnabled || enabled) {
            performVibration(context, VibrationEffect.EFFECT_CLICK);
        }
    }

    /** Performs toggle feedback using the setting value from before the toggle, if supplied. */
    public static void performToggleFeedback(View view, boolean wasEnabled) {
        if (view == null) {
            return;
        }
        final boolean enabled = isPreferenceVibrationEnabled(view.getContext());
        if (wasEnabled || enabled) {
            performVibration(view.getContext(), VibrationEffect.EFFECT_CLICK);
        }
    }

    public static void performSliderFeedback(View view) {
        performFeedback(view, VibrationEffect.EFFECT_TICK);
    }

    public static void performSliderEdgeFeedback(View view) {
        performFeedback(view, VibrationEffect.EFFECT_TICK);
    }

    private static void performFeedback(View view, int effectId) {
        if (view != null && isPreferenceVibrationEnabled(view.getContext())) {
            performVibration(view.getContext(), effectId);
        }
    }

    private static void performVibration(Context context, int effectId) {
        final Vibrator vibrator = context.getSystemService(Vibrator.class);
        final boolean hasVibrator = vibrator != null && vibrator.hasVibrator();
        if (hasVibrator) {
            vibrator.vibrate(VibrationEffect.createPredefined(effectId), TOUCH_ATTRIBUTES);
        }
    }
}
