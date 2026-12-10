/*
 * Copyright (C) 2014 The Android Open Source Project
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

package com.android.systemui.qs.tiles;

import static android.app.usage.NetworkStats.Bucket.STATE_ALL;
import static android.app.usage.NetworkStats.Bucket.TAG_NONE;
import static com.android.systemui.util.PluralMessageFormaterKt.icuMessageFormat;

import android.app.usage.NetworkStats;
import android.app.usage.NetworkStats.Bucket;
import android.app.usage.NetworkStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
// QTI_BEGIN: 2020-04-22: WLAN: wifi: refactor Wi-Fi generation UI enhancements
import android.net.wifi.ScanResult;
// QTI_END: 2020-04-22: WLAN: wifi: refactor Wi-Fi generation UI enhancements
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.UserManager;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.util.Log;
import android.widget.Switch;

import java.text.NumberFormat;
import java.util.Locale;

import androidx.annotation.Nullable;

import com.android.internal.logging.MetricsLogger;
import com.android.internal.logging.nano.MetricsProto.MetricsEvent;
import com.android.settingslib.wifi.WifiEnterpriseRestrictionUtils;
import com.android.systemui.animation.Expandable;
import com.android.systemui.dagger.qualifiers.Background;
import com.android.systemui.dagger.qualifiers.Main;
import com.android.systemui.plugins.ActivityStarter;
import com.android.systemui.plugins.FalsingManager;
import com.android.systemui.plugins.qs.QSTile.BooleanState;
import com.android.systemui.plugins.statusbar.StatusBarStateController;
import com.android.systemui.qs.QSHost;
import com.android.systemui.qs.QsEventLogger;
import com.android.systemui.qs.logging.QSLogger;
import com.android.systemui.qs.tileimpl.QSTileImpl;
import com.android.systemui.res.R;
import com.android.systemui.statusbar.policy.DataSaverController;
import com.android.systemui.statusbar.policy.HotspotController;

import javax.inject.Inject;

/** Quick settings tile: Hotspot **/
public class HotspotTile extends QSTileImpl<BooleanState> {

    private final Icon mWifi4EnabledStatic = ResourceIcon.get(R.drawable.ic_wifi_4_hotspot);
    private final Icon mWifi5EnabledStatic = ResourceIcon.get(R.drawable.ic_wifi_5_hotspot);
    private final Icon mWifi6EnabledStatic = ResourceIcon.get(R.drawable.ic_wifi_6_hotspot);

    public static final String TILE_SPEC = "hotspot";
    private final HotspotController mHotspotController;
    private final DataSaverController mDataSaverController;
    private final UserManager mUserManager;

    private final HotspotAndDataSaverCallbacks mCallbacks = new HotspotAndDataSaverCallbacks();
    private boolean mListening;
    private WifiManager mWifiManager;
    private final Handler mUsageHandler;
    private long mSessionUsageBytes = -1;
    private NetworkStatsManager mNetworkStatsManager;

    private static final String SESSION_USAGE_PREFERENCES = "hotspot_session_usage";
    private static final String SESSION_ACTIVE = "session_active";
    private static final String SESSION_BASELINE_BYTES = "baseline_bytes";
    private static final long SESSION_USAGE_REFRESH_INTERVAL_MS = 10_000;
    private static final int[] UPSTREAM_NETWORK_TYPES = new int[] {
            ConnectivityManager.TYPE_MOBILE,
            ConnectivityManager.TYPE_WIFI,
    };

    private final Runnable mSessionUsagePoll = new Runnable() {
        @Override
        public void run() {
            if (!mListening) return;
            updateSessionUsage();
            refreshState();
            mUsageHandler.postDelayed(this, SESSION_USAGE_REFRESH_INTERVAL_MS);
        }
    };

    @Inject
    public HotspotTile(
            QSHost host,
            QsEventLogger uiEventLogger,
            @Background Looper backgroundLooper,
            @Main Handler mainHandler,
            FalsingManager falsingManager,
            MetricsLogger metricsLogger,
            StatusBarStateController statusBarStateController,
            ActivityStarter activityStarter,
            QSLogger qsLogger,
            HotspotController hotspotController,
            DataSaverController dataSaverController,
            UserManager userManager
    ) {
        super(host, uiEventLogger, backgroundLooper, mainHandler, falsingManager, metricsLogger,
                statusBarStateController, activityStarter, qsLogger);
        mUsageHandler = new Handler(backgroundLooper);
        mHotspotController = hotspotController;
        mDataSaverController = dataSaverController;
        mUserManager = userManager;
        mHotspotController.observe(this, mCallbacks);
        mDataSaverController.observe(this, mCallbacks);
        mWifiManager = (WifiManager) mContext.getSystemService(Context.WIFI_SERVICE);
        mNetworkStatsManager = mContext.getSystemService(NetworkStatsManager.class);
    }

    @Override
    public boolean isAvailable() {
        return mHotspotController.isHotspotSupported();
    }

    @Override
    protected void handleDestroy() {
        super.handleDestroy();
    }

    @Override
    public void handleSetListening(boolean listening) {
        super.handleSetListening(listening);
        if (mListening == listening) return;
        mListening = listening;
        if (listening) {
            refreshState();
            mUsageHandler.removeCallbacks(mSessionUsagePoll);
            mUsageHandler.post(mSessionUsagePoll);
        } else {
            mUsageHandler.removeCallbacks(mSessionUsagePoll);
        }
    }

    @Override
    public Intent getLongClickIntent() {
        return new Intent(Settings.ACTION_WIFI_TETHER_SETTING);
    }

    @Override
    public BooleanState newTileState() {
        return new BooleanState();
    }

    @Override
    protected void handleClick(@Nullable Expandable expandable) {
        final boolean isEnabled = mState.value;
        if (!isEnabled && mDataSaverController.isDataSaverEnabled()) {
            return;
        }
        if (!isEnabled && !mUserManager.isUserUnlockingOrUnlocked(getCurrentTileUser())) {
            mActivityStarter.postQSRunnableDismissingKeyguard(() -> {
                if (mDataSaverController.isDataSaverEnabled()) {
                    return;
                }
                refreshState(ARG_SHOW_TRANSIENT_ENABLING);
                mHotspotController.setHotspotEnabled(true);
            });
            return;
        }
        // Immediately enter transient enabling state when turning hotspot on.
        refreshState(isEnabled ? null : ARG_SHOW_TRANSIENT_ENABLING);
        mHotspotController.setHotspotEnabled(!isEnabled);
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.quick_settings_hotspot_label);
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        final boolean transientEnabling = arg == ARG_SHOW_TRANSIENT_ENABLING;

        final int numConnectedDevices;
        final boolean isTransient = transientEnabling || mHotspotController.isHotspotTransient();
        final boolean isDataSaverEnabled;

        checkIfRestrictionEnforcedByAdminOnly(state, UserManager.DISALLOW_CONFIG_TETHERING);

        if (arg instanceof CallbackInfo) {
            final CallbackInfo info = (CallbackInfo) arg;
            state.value = transientEnabling || info.isHotspotEnabled;
            numConnectedDevices = info.numConnectedDevices;
            isDataSaverEnabled = info.isDataSaverEnabled;
        } else {
            state.value = transientEnabling || mHotspotController.isHotspotEnabled();
            numConnectedDevices = mHotspotController.getNumConnectedDevices();
            isDataSaverEnabled = mDataSaverController.isDataSaverEnabled();
        }

        state.label = mContext.getString(R.string.quick_settings_hotspot_label);
        state.isTransient = isTransient;
        if (state.isTransient) {
            state.icon = maybeLoadResourceIcon(
                    R.drawable.qs_hotspot_icon_search);
        } else {
            state.icon = maybeLoadResourceIcon(state.value
                    ? R.drawable.qs_hotspot_icon_on : R.drawable.qs_hotspot_icon_off);
        }
        state.expandedAccessibilityClassName = Switch.class.getName();
        state.contentDescription = state.label;

        final boolean isWifiTetheringAllowed =
                WifiEnterpriseRestrictionUtils.isWifiTetheringAllowed(mHost.getUserContext());
        final boolean isTileUnavailable = isDataSaverEnabled || !isWifiTetheringAllowed;
        final boolean isTileActive = (state.value || state.isTransient);

        if (isTileUnavailable) {
            state.state = Tile.STATE_UNAVAILABLE;
        } else {
            state.state = isTileActive ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE;
        }

        state.secondaryLabel = getSecondaryLabel(isTileActive, isTransient, isDataSaverEnabled,
                numConnectedDevices, isWifiTetheringAllowed, mSessionUsageBytes);
        state.stateDescription = state.secondaryLabel;
    }

    @Nullable
    private String getSecondaryLabel(boolean isActive, boolean isTransient,
            boolean isDataSaverEnabled, int numConnectedDevices, boolean isWifiTetheringAllowed,
            long sessionUsageBytes) {
        if (!isWifiTetheringAllowed) {
            return mContext.getString(
                    com.android.wifitrackerlib.R.string.wifitrackerlib_admin_restricted_network);
        } else if (isTransient) {
            return mContext.getString(R.string.quick_settings_hotspot_secondary_label_transient);
        } else if (isDataSaverEnabled) {
            return mContext.getString(
                    R.string.quick_settings_hotspot_secondary_label_data_saver_enabled);
        } else if (isActive && sessionUsageBytes >= 0) {
            final String usage = formatSessionUsage(sessionUsageBytes);
            if (numConnectedDevices <= 0) {
                return mContext.getString(
                        R.string.quick_settings_hotspot_secondary_label_usage, usage);
            }
            final String connectedDevices = icuMessageFormat(mContext.getResources(),
                    R.string.quick_settings_hotspot_secondary_label_num_devices,
                    numConnectedDevices);
            return mContext.getString(
                    R.string.quick_settings_hotspot_secondary_label_usage_and_devices,
                    connectedDevices, usage);
        } else if (numConnectedDevices > 0 && isActive) {
            return icuMessageFormat(mContext.getResources(),
                    R.string.quick_settings_hotspot_secondary_label_num_devices,
                    numConnectedDevices);
        }

        return null;
    }

    private void updateSessionUsage() {
        updateSessionUsage(mHotspotController.isHotspotEnabled());
    }

    private void updateSessionUsage(boolean hotspotEnabled) {
        if (!hotspotEnabled) {
            mSessionUsageBytes = -1;
            mContext.getSharedPreferences(SESSION_USAGE_PREFERENCES, Context.MODE_PRIVATE)
                    .edit().clear().apply();
            return;
        }
        try {
            final long totalBytes = readTotalTetheredBytes();
            final SharedPreferences preferences = mContext.getSharedPreferences(
                    SESSION_USAGE_PREFERENCES, Context.MODE_PRIVATE);
            if (!preferences.getBoolean(SESSION_ACTIVE, false)
                    || !preferences.contains(SESSION_BASELINE_BYTES)) {
                preferences.edit()
                        .putBoolean(SESSION_ACTIVE, true)
                        .putLong(SESSION_BASELINE_BYTES, totalBytes)
                        .apply();
                mSessionUsageBytes = 0;
            } else {
                mSessionUsageBytes = Math.max(0,
                        totalBytes - preferences.getLong(SESSION_BASELINE_BYTES, totalBytes));
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to read hotspot session usage", e);
            mSessionUsageBytes = -1;
        }
    }

    private long readTotalTetheredBytes() {
        if (mNetworkStatsManager == null) {
            throw new IllegalStateException("NetworkStatsManager unavailable");
        }
        long totalBytes = 0;
        for (int networkType : UPSTREAM_NETWORK_TYPES) {
            try (NetworkStats stats = mNetworkStatsManager.queryDetailsForUidTagState(
                    networkType, null, Long.MIN_VALUE, Long.MAX_VALUE,
                    NetworkStats.Bucket.UID_TETHERING, TAG_NONE, STATE_ALL)) {
                final Bucket bucket = new Bucket();
                while (stats.getNextBucket(bucket)) {
                    totalBytes += bucket.getRxBytes() + bucket.getTxBytes();
                }
            }
        }
        return totalBytes;
    }

    private String formatSessionUsage(long bytes) {
        final double kb = 1024.0;
        final double mb = kb * 1024;
        final double gb = mb * 1024;
        final NumberFormat format = NumberFormat.getNumberInstance(Locale.getDefault());
        format.setGroupingUsed(false);
        format.setMaximumFractionDigits(2);
        if (bytes < mb) {
            return format.format(bytes / kb) + " KB";
        } else if (bytes < gb) {
            return format.format(bytes / mb) + " MB";
        }
        format.setMinimumFractionDigits(2);
        return format.format(bytes / gb) + " GB";
    }

    @Override
    public int getMetricsCategory() {
        return MetricsEvent.QS_HOTSPOT;
    }

    /**
     * Listens to changes made to hotspot and data saver states (to toggle tile availability).
     */
    private final class HotspotAndDataSaverCallbacks implements HotspotController.Callback,
            DataSaverController.Listener {
        CallbackInfo mCallbackInfo = new CallbackInfo();

        @Override
        public void onDataSaverChanged(boolean isDataSaving) {
            mCallbackInfo.isDataSaverEnabled = isDataSaving;
            refreshState(mCallbackInfo);
        }

        @Override
        public void onHotspotChanged(boolean enabled, int numDevices) {
            mCallbackInfo.isHotspotEnabled = enabled;
            mCallbackInfo.numConnectedDevices = numDevices;
            refreshState(mCallbackInfo);
            mUsageHandler.post(() -> {
                updateSessionUsage(enabled);
                refreshState();
            });
            if (mListening) {
                mUsageHandler.removeCallbacks(mSessionUsagePoll);
                mUsageHandler.post(mSessionUsagePoll);
            }
        }

        @Override
        public void onHotspotAvailabilityChanged(boolean available) {
            if (!available) {
                Log.d(TAG, "Tile removed. Hotspot no longer available");
                mHost.removeTile(getTileSpec());
            }
        }
    }

    /**
     * Holder for any hotspot state info that needs to passed from the callback to
     * {@link #handleUpdateState(State, Object)}.
     */
    protected static final class CallbackInfo {
        boolean isHotspotEnabled;
        int numConnectedDevices;
        boolean isDataSaverEnabled;

        @Override
        public String toString() {
            return new StringBuilder("CallbackInfo[")
                    .append("isHotspotEnabled=").append(isHotspotEnabled)
                    .append(",numConnectedDevices=").append(numConnectedDevices)
                    .append(",isDataSaverEnabled=").append(isDataSaverEnabled)
                    .append(']').toString();
        }
    }
}
