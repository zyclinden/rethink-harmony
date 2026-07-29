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

package com.celzero.bravedns.scheduler

import com.celzero.bravedns.util.Logger
import com.celzero.bravedns.util.Logger.LOG_TAG_VPN
import android.content.Context
import android.net.VpnService
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.celzero.bravedns.service.VpnController
import org.koin.core.component.KoinComponent

/**
 * Periodic safety-net worker: if the vpn is supposed to be active (ie, the user hasn't
 * explicitly stopped it) but isn't actually running - e.g. the tunnel died, the process was
 * killed by the OS, or the OEM's battery manager tore it down silently - this restarts it.
 *
 * Runs every [WorkScheduler.VPN_GUARD_JOB_INTERVAL_MINS] minutes. No-ops when always-on vpn is
 * enabled (the OS already takes care of that) or when the vpn permission is no longer granted,
 * since a background worker cannot prompt for it.
 */
class VpnGuardWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params), KoinComponent {

    companion object {
        private const val TAG = "VpnGuardWorker"
    }

    override suspend fun doWork(): Result {
        if (!VpnController.state().activationRequested) {
            Logger.v(LOG_TAG_VPN, "$TAG vpn not requested to be active, skipping guard check")
            return Result.success()
        }

        if (VpnController.isAlwaysOn(applicationContext)) {
            Logger.v(LOG_TAG_VPN, "$TAG always-on vpn enabled, OS should take care")
            return Result.success()
        }

        if (VpnController.hasTunnel() || VpnController.hasStarted()) {
            Logger.v(LOG_TAG_VPN, "$TAG vpn already active, nothing to guard")
            return Result.success()
        }

        val prepareVpnIntent =
            try {
                VpnService.prepare(applicationContext)
            } catch (_: NullPointerException) {
                Logger.w(LOG_TAG_VPN, "$TAG device does not support system-wide VPN mode")
                return Result.success()
            }

        if (prepareVpnIntent != null) {
            // vpn permission revoked; a background worker cannot prompt for it
            Logger.w(LOG_TAG_VPN, "$TAG vpn not prepared, cannot silently restart")
            return Result.success()
        }

        Logger.i(LOG_TAG_VPN, "$TAG vpn should be active but isn't, restarting")
        VpnController.start(applicationContext, autoAttempt = true)
        return Result.success()
    }
}
