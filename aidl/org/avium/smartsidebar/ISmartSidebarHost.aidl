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
import android.graphics.Rect;

/**
 * Callbacks from the sidebar app back to SystemUI.
 *
 * <p>Anything that needs to leave the sidebar app process (starting a mini window, entering
 * split screen) goes through here, because only SystemUI has the privileges / WM Shell
 * handles required for those operations.
 */
interface ISmartSidebarHost {
    /** The panel became visible. */
    void onPanelShown(boolean left);

    /** The panel was dismissed. */
    void onPanelHidden();

    /**
     * Requests a mini window ({@code WINDOWING_MODE_MINI_WINDOW_EXT}) launch.
     *
     * @param bounds requested launch bounds in screen coordinates, may be null
     */
    void onRequestMiniWindow(in ComponentName component, in Rect bounds, int userId);

    /**
     * Requests split screen with the given application.
     *
     * @param side {@link SmartSidebarContract#SPLIT_SIDE_LEFT} or
     *             {@link SmartSidebarContract#SPLIT_SIDE_RIGHT}
     */
    void onRequestSplit(in ComponentName component, int side);

    /** Reports an error to SystemUI for logging / debugging. */
    void onError(int code, String message);
}
