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

import org.avium.smartsidebar.ISmartSidebarHost;

/**
 * Interface implemented by {@code org.avium.smartsidebar.SidebarService} and bound by
 * {@code com.android.systemui.smartsidebar.SmartSidebarManager}.
 *
 * <p>All calls are made from the SystemUI process. Implementations must not block the caller:
 * every method is expected to post to the main thread of the sidebar app and return quickly.
 *
 * <p>Security: the service is only bindable by holders of the signature permission
 * {@link SmartSidebarContract#PERMISSION_CONTROL_SIDEBAR}.
 */
interface ISmartSidebar {
    /**
     * Attaches the SystemUI side host. Must be the first call after binding.
     */
    void attachHost(in ISmartSidebarHost host);

    /**
     * Pushes the current environment: whether the sidebar is allowed right now, the
     * foreground package (so it can be filtered out of the panel) and the recent packages.
     */
    void updateEnvironment(boolean allowed, String foregroundPackage,
            in String[] recentPackages, int userId);

    /**
     * Opens the panel because the edge long swipe gesture completed.
     *
     * @param left true when the gesture started on the left edge
     * @param y    the Y coordinate of the release point, in display pixels
     */
    void openFromGesture(boolean left, float y);

    /**
     * Launches an application with the requested windowing mode.
     *
     * @param mode one of {@link SmartSidebarContract#MODE_FLOATING},
     *             {@link SmartSidebarContract#MODE_FULLSCREEN}
     */
    void launchApplication(in ComponentName component, in Rect bounds, int mode, int userId);

    /**
     * Hides the panel and releases the overlay window.
     */
    void collapse();

    /**
     * Called when the user changes or when the host goes away: drop all overlays.
     */
    void shutdown();
}
