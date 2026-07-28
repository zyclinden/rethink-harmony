/*
 * Copyright 2026 RethinkDNS and its authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.celzero.bravedns.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.celzero.bravedns.util.Logger.LOG_TAG_UI

/**
 * Helpers to detect HarmonyOS / Huawei-Honor devices and to route users to the
 * vendor-specific "autostart" / "app launch management" settings screen, since these OEMs
 * aggressively kill background apps (including always-on VPN services) unless the app is
 * explicitly allow-listed there. Standard Android battery-optimization exemptions are
 * insufficient on these ROMs.
 */
object HarmonyUtils {

    // common huawei/honor autostart & protected-apps activities across EMUI/Magic UI/HarmonyOS
    // versions; not all exist on every device/ROM version, so each is tried in order.
    private val AUTOSTART_INTENTS =
        listOf(
            Pair(
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
            ),
            Pair(
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.optimize.process.ProtectActivity"
            ),
            Pair(
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"
            ),
            Pair(
                "com.huawei.systemmanager",
                "com.huawei.systemmanager.power.ui.HwPowerManagerActivity"
            )
        )

    private fun getSystemProperty(key: String): String? {
        return try {
            val cls = Class.forName("android.os.SystemProperties")
            val method = cls.getMethod("get", String::class.java)
            method.invoke(null, key) as? String
        } catch (_: Exception) {
            null
        }
    }

    /** true if the device is running HarmonyOS/EMUI or is manufactured by Huawei/Honor. */
    fun isHarmonyOrHuawei(): Boolean {
        val harmonyVersion = getSystemProperty("ro.build.version.harmonyos")
        if (!harmonyVersion.isNullOrEmpty()) return true

        val emuiVersion = getSystemProperty("ro.build.version.emui")
        if (!emuiVersion.isNullOrEmpty()) return true

        val manufacturer = Build.MANUFACTURER.lowercase()
        return manufacturer.contains("huawei") || manufacturer.contains("honor")
    }

    /**
     * Opens the vendor's autostart / app-launch-management (or battery) settings screen so the
     * user can allow-list this app. Falls back to the generic app-details settings page if none
     * of the known vendor screens are available.
     */
    fun openAutostartSettings(context: Context) {
        for ((pkg, cls) in AUTOSTART_INTENTS) {
            try {
                val intent =
                    Intent().apply {
                        component = android.content.ComponentName(pkg, cls)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                context.startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
                // try the next known activity
            } catch (_: Exception) {
                Logger.i(LOG_TAG_UI, "HarmonyUtils: failed to open $pkg/$cls, trying next")
            }
        }

        openAppDetailsSettings(context)
    }

    private fun openAppDetailsSettings(context: Context) {
        try {
            val intent =
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", context.packageName, null)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            context.startActivity(intent)
        } catch (e: Exception) {
            Logger.i(LOG_TAG_UI, "HarmonyUtils: failed to open app details settings: ${e.message}")
        }
    }
}
