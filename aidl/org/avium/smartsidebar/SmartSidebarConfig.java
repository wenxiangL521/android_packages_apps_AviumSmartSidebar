/*
 * Copyright (C) 2026 The AviumUI Project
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

package org.avium.smartsidebar;

import android.content.ContentResolver;
import android.os.SystemProperties;
import android.provider.Settings;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * Per-user configuration of the sidebar, stored in {@link Settings.System}.
 *
 * <p>Both the sidebar application and SystemUI read the values through this class so that the
 * clamps and the key names can never drift apart. Everything here is user scoped: pass the user
 * that is being shown, never {@code USER_ALL}.
 */
public final class SmartSidebarConfig {

    private SmartSidebarConfig() {
    }

    /** Written by the AviumSystemUIEX master switch. */
    public static final String SYS_PROP_ENABLED = "persist.avium.smart_sidebar";

    public static final String KEY_APPS = "smart_sidebar_apps";
    public static final String KEY_BLACKLIST = "smart_sidebar_blacklist";
    public static final String KEY_SIDE = "smart_sidebar_side";
    public static final String KEY_TRIGGER_DISTANCE_DP = "smart_sidebar_trigger_distance_dp";
    public static final String KEY_HOLD_DELAY_MS = "smart_sidebar_hold_delay_ms";
    public static final String KEY_WINDOW_WIDTH_PERMILLE = "smart_sidebar_window_width_permille";
    public static final String KEY_LANDSCAPE_ENABLED = "smart_sidebar_landscape_enabled";
    public static final String KEY_ANIMATIONS_ENABLED = "smart_sidebar_animations_enabled";
    public static final String KEY_GAME_MODE_ENABLED = "smart_sidebar_game_mode_enabled";
    public static final String KEY_LAUNCH_MODE = "smart_sidebar_launch_mode";

    /** Launch modes: mini window (system), bubble (WM Shell), fullscreen. */
    public static final int LAUNCH_MINI_WINDOW = 0;
    public static final int LAUNCH_BUBBLE = 1;
    public static final int LAUNCH_FULLSCREEN = 2;
    public static final int DEFAULT_LAUNCH_MODE = LAUNCH_MINI_WINDOW;

    /** Which edges can open the panel. */
    public static final int SIDE_LEFT = 0;
    public static final int SIDE_RIGHT = 1;
    public static final int SIDE_BOTH = 2;

    public static final int DEFAULT_SIDE = SIDE_BOTH;
    public static final int DEFAULT_TRIGGER_DISTANCE_DP = 32;
    public static final int DEFAULT_HOLD_DELAY_MS = 300;
    public static final int DEFAULT_WINDOW_WIDTH_PERMILLE = 650;

    public static final int MIN_TRIGGER_DISTANCE_DP = 24;
    public static final int MAX_TRIGGER_DISTANCE_DP = 120;
    public static final int MIN_HOLD_DELAY_MS = 150;
    public static final int MAX_HOLD_DELAY_MS = 800;
    public static final int MIN_WINDOW_WIDTH_PERMILLE = 400;
    public static final int MAX_WINDOW_WIDTH_PERMILLE = 900;

    /** Master switch, read from the system property written by AviumSystemUIEX. */
    public static boolean isEnabled() {
        return SystemProperties.getBoolean(SYS_PROP_ENABLED, false);
    }

    public static int getSide(ContentResolver cr, int userId) {
        final int value = Settings.System.getIntForUser(
                cr, KEY_SIDE, DEFAULT_SIDE, userId);
        return value >= SIDE_LEFT && value <= SIDE_BOTH ? value : DEFAULT_SIDE;
    }

    public static void setSide(ContentResolver cr, int userId, int side) {
        putInt(cr, KEY_SIDE, userId, clamp(side, SIDE_LEFT, SIDE_BOTH));
    }

    public static boolean allowsLeftEdge(ContentResolver cr, int userId) {
        final int side = getSide(cr, userId);
        return side == SIDE_LEFT || side == SIDE_BOTH;
    }

    public static boolean allowsRightEdge(ContentResolver cr, int userId) {
        final int side = getSide(cr, userId);
        return side == SIDE_RIGHT || side == SIDE_BOTH;
    }

    public static int getTriggerDistanceDp(ContentResolver cr, int userId) {
        return clamp(getInt(cr, KEY_TRIGGER_DISTANCE_DP, userId, DEFAULT_TRIGGER_DISTANCE_DP),
                MIN_TRIGGER_DISTANCE_DP, MAX_TRIGGER_DISTANCE_DP);
    }

    public static void setTriggerDistanceDp(ContentResolver cr, int userId, int dp) {
        putInt(cr, KEY_TRIGGER_DISTANCE_DP, userId,
                clamp(dp, MIN_TRIGGER_DISTANCE_DP, MAX_TRIGGER_DISTANCE_DP));
    }

    public static int getHoldDelayMs(ContentResolver cr, int userId) {
        return clamp(getInt(cr, KEY_HOLD_DELAY_MS, userId, DEFAULT_HOLD_DELAY_MS),
                MIN_HOLD_DELAY_MS, MAX_HOLD_DELAY_MS);
    }

    public static void setHoldDelayMs(ContentResolver cr, int userId, int ms) {
        putInt(cr, KEY_HOLD_DELAY_MS, userId, clamp(ms, MIN_HOLD_DELAY_MS, MAX_HOLD_DELAY_MS));
    }

    public static int getWindowWidthPermille(ContentResolver cr, int userId) {
        return clamp(getInt(cr, KEY_WINDOW_WIDTH_PERMILLE, userId, DEFAULT_WINDOW_WIDTH_PERMILLE),
                MIN_WINDOW_WIDTH_PERMILLE, MAX_WINDOW_WIDTH_PERMILLE);
    }

    public static void setWindowWidthPermille(ContentResolver cr, int userId, int permille) {
        putInt(cr, KEY_WINDOW_WIDTH_PERMILLE, userId,
                clamp(permille, MIN_WINDOW_WIDTH_PERMILLE, MAX_WINDOW_WIDTH_PERMILLE));
    }

    public static boolean isLandscapeEnabled(ContentResolver cr, int userId) {
        return getInt(cr, KEY_LANDSCAPE_ENABLED, userId, 1) != 0;
    }

    public static void setLandscapeEnabled(ContentResolver cr, int userId, boolean enabled) {
        putInt(cr, KEY_LANDSCAPE_ENABLED, userId, enabled ? 1 : 0);
    }

    public static boolean isAnimationsEnabled(ContentResolver cr, int userId) {
        return getInt(cr, KEY_ANIMATIONS_ENABLED, userId, 1) != 0;
    }

    public static void setAnimationsEnabled(ContentResolver cr, int userId, boolean enabled) {
        putInt(cr, KEY_ANIMATIONS_ENABLED, userId, enabled ? 1 : 0);
    }

    public static boolean isGameModeEnabled(ContentResolver cr, int userId) {
        return getInt(cr, KEY_GAME_MODE_ENABLED, userId, 1) != 0;
    }

    public static void setGameModeEnabled(ContentResolver cr, int userId, boolean enabled) {
        putInt(cr, KEY_GAME_MODE_ENABLED, userId, enabled ? 1 : 0);
    }

    /** Fixed application list, as {@code pkg/activity} entries. */
    public static List<String> getApps(ContentResolver cr, int userId) {
        return splitList(Settings.System.getStringForUser(cr, KEY_APPS, userId));
    }

    /**
     * An entry is {@code component/flattened#userId}. Entries written before multi profile support
     * have no suffix and belong to the current user.
     */
    public static String makeAppEntry(String flattenedComponent, int entryUserId) {
        return flattenedComponent + "#" + entryUserId;
    }

    /** User the entry belongs to, or -1 when the entry predates multi profile support. */
    public static int appEntryUserId(String entry) {
        final int index = entry.lastIndexOf('#');
        if (index < 0) {
            return -1;
        }
        try {
            return Integer.parseInt(entry.substring(index + 1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public static String appEntryComponent(String entry) {
        final int index = entry.lastIndexOf('#');
        return index < 0 ? entry : entry.substring(0, index);
    }

    public static void setApps(ContentResolver cr, int userId, List<String> entries) {
        Settings.System.putStringForUser(cr, KEY_APPS, TextUtils.join(";", entries), userId);
    }

    /** Packages that must never appear in the panel and must never be floated. */
    public static List<String> getBlacklist(ContentResolver cr, int userId) {
        return splitList(Settings.System.getStringForUser(cr, KEY_BLACKLIST, userId));
    }

    public static void setBlacklist(ContentResolver cr, int userId, List<String> packages) {
        Settings.System.putStringForUser(cr, KEY_BLACKLIST, TextUtils.join(";", packages), userId);
    }

    /** The switch owned by AviumSystemUIEX: "bubble" or "free window". */
    public static final String PROP_POPUP_VIEW_MODE = "persist.avium.popup_view";

    /**
     * The launch mode follows the Avium setting (persist.avium.popup_view) so that there is a
     * single switch on the device. The per-user setting is only a fallback for builds where the
     * property is not set.
     */
    public static int getLaunchMode(ContentResolver cr, int userId) {
        final String prop = android.os.SystemProperties.get(PROP_POPUP_VIEW_MODE, "");
        if ("bubble".equals(prop)) {
            return LAUNCH_BUBBLE;
        }
        if ("free window".equals(prop)) {
            return LAUNCH_MINI_WINDOW;
        }
        final int value = getInt(cr, KEY_LAUNCH_MODE, userId, DEFAULT_LAUNCH_MODE);
        return value >= LAUNCH_MINI_WINDOW && value <= LAUNCH_FULLSCREEN
                ? value : DEFAULT_LAUNCH_MODE;
    }

    public static void setLaunchMode(ContentResolver cr, int userId, int mode) {
        putInt(cr, KEY_LAUNCH_MODE, userId,
                clamp(mode, LAUNCH_MINI_WINDOW, LAUNCH_FULLSCREEN));
    }

    public static boolean isBlacklisted(ContentResolver cr, int userId, String packageName) {
        return packageName != null && getBlacklist(cr, userId).contains(packageName);
    }

    private static List<String> splitList(String raw) {
        final List<String> result = new ArrayList<>();
        if (TextUtils.isEmpty(raw)) {
            return result;
        }
        for (String part : raw.split(";")) {
            final String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }
        return result;
    }

    private static int getInt(ContentResolver cr, String key, int userId, int def) {
        return Settings.System.getIntForUser(cr, key, def, userId);
    }

    private static void putInt(ContentResolver cr, String key, int userId, int value) {
        Settings.System.putIntForUser(cr, key, value, userId);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
