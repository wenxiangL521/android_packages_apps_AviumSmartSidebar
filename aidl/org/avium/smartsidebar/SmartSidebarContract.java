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

import android.content.ComponentName;

/**
 * Constants shared by SystemUI and the sidebar application. Keep this file free of behaviour so
 * that both processes agree on wire values.
 */
public final class SmartSidebarContract {

    private SmartSidebarContract() {
    }

    /** Signature permission guarding the sidebar service. */
    public static final String PERMISSION_CONTROL_SIDEBAR =
            "org.avium.smartsidebar.permission.CONTROL_SIDEBAR";

    /** Package of the sidebar application. */
    public static final String PACKAGE_SIDEBAR = "org.avium.smartsidebar";

    /** Exported bound service entry point. */
    public static final ComponentName SERVICE_SIDEBAR = new ComponentName(
            PACKAGE_SIDEBAR, "org.avium.smartsidebar.SidebarService");

    /**
     * Fallback trigger used by PhoneWindowManager when the injected long-swipe BACK key reaches
     * policy before SystemUI had a chance to open the panel. SystemUI de-duplicates this against
     * the primary EdgeBackGestureHandler path.
     */
    public static final String ACTION_OPEN_FROM_GESTURE =
            "com.android.systemui.action.SMART_SIDEBAR_OPEN";

    public static final String EXTRA_LEFT = "left";
    public static final String EXTRA_Y = "y";

    /** Launch modes for {@link ISmartSidebar#launchApplication}. */
    public static final int MODE_FLOATING = 0;
    public static final int MODE_SPLIT_LEFT = 1;
    public static final int MODE_SPLIT_RIGHT = 2;
    public static final int MODE_FULLSCREEN = 3;

    /** Split sides for {@link ISmartSidebarHost#onRequestSplit}. */
    public static final int SPLIT_SIDE_LEFT = 0;
    public static final int SPLIT_SIDE_RIGHT = 1;

    /** Error codes reported through {@link ISmartSidebarHost#onError}. */
    public static final int ERROR_NONE = 0;
    public static final int ERROR_APP_NOT_FOUND = 1;
    public static final int ERROR_LAUNCH_FAILED = 2;
    public static final int ERROR_SPLIT_UNSUPPORTED = 3;
    public static final int ERROR_SPLIT_FAILED = 4;
    public static final int ERROR_NOT_ALLOWED = 5;
}
