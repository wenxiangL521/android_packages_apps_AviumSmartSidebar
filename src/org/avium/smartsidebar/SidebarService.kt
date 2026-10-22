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

package org.avium.smartsidebar

import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.graphics.Rect
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.io.FileDescriptor
import java.io.PrintWriter
import org.avium.smartsidebar.ui.SidebarController

/**
 * Bound service entry point of the sidebar.
 *
 * <p>SystemUI keeps this service bound for the whole lifetime of the user. Every incoming binder
 * call is immediately posted to the main thread; the binder thread never touches the view
 * hierarchy or the package manager.
 */
class SidebarService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var controller: SidebarController

    private val binder = object : ISmartSidebar.Stub() {
        override fun attachHost(host: ISmartSidebarHost?) {
            mainHandler.post { controller.attachHost(host) }
        }

        override fun updateEnvironment(
            allowed: Boolean,
            foregroundPackage: String?,
            recentPackages: Array<out String>?,
            userId: Int
        ) {
            mainHandler.post {
                controller.updateEnvironment(
                    allowed,
                    foregroundPackage,
                    recentPackages?.toList() ?: emptyList(),
                    userId
                )
            }
        }

        override fun openFromGesture(left: Boolean, y: Float) {
            mainHandler.post { controller.openFromGesture(left, y) }
        }

        override fun launchApplication(
            component: ComponentName?,
            bounds: Rect?,
            mode: Int,
            userId: Int
        ) {
            mainHandler.post { controller.launchApplication(component, bounds, mode, userId) }
        }

        override fun collapse() {
            mainHandler.post { controller.collapse() }
        }

        override fun shutdown() {
            mainHandler.post { controller.shutdown() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        controller = SidebarController(this)
        sController = controller
    }

    override fun onBind(intent: Intent?): IBinder {
        return binder
    }

    override fun onDestroy() {
        controller.shutdown()
        sController = null
        super.onDestroy()
    }

    override fun dump(fd: FileDescriptor?, writer: PrintWriter?, args: Array<out String>?) {
        super.dump(fd, writer, args)
        val out = writer ?: return
        controller.dump(out)
    }

    companion object {
        @Volatile
        private var sController: SidebarController? = null

        /** Used by [DebugReceiver] and by the dumpsys plumbing. */
        fun getController(): SidebarController? = sController
    }
}
