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
package com.celzero.bravedns.ui.activity

import com.celzero.bravedns.util.Logger
import com.celzero.bravedns.util.Logger.LOG_TAG_UI
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Configuration.UI_MODE_NIGHT_YES
import android.os.Bundle
import android.view.View
import androidx.core.view.WindowInsetsControllerCompat
import by.kirich1409.viewbindingdelegate.viewBinding
import com.celzero.bravedns.R
import com.celzero.bravedns.databinding.ActivityAppLockSetupBinding
import com.celzero.bravedns.service.AppLockManager
import com.celzero.bravedns.service.PersistentState
import com.celzero.bravedns.ui.BaseActivity
import com.celzero.bravedns.ui.HomeScreenActivity
import com.celzero.bravedns.ui.LauncherSwitcher
import com.celzero.bravedns.ui.activity.AppLockActivity.Companion.APP_LOCK_ALIAS
import com.celzero.bravedns.ui.activity.AppLockActivity.Companion.HOME_ALIAS
import com.celzero.bravedns.util.Themes
import com.celzero.bravedns.util.Themes.Companion.getCurrentTheme
import com.celzero.bravedns.util.Utilities.isAtleastQ
import com.celzero.bravedns.util.handleFrostEffectIfNeeded
import org.koin.android.ext.android.inject

/** First-run screen that forces the user to set an app-lock PIN before reaching Home. */
class AppLockSetupActivity : BaseActivity(R.layout.activity_app_lock_setup) {

    private val b by viewBinding(ActivityAppLockSetupBinding::bind)
    private val persistentState by inject<PersistentState>()
    private val appLockManager by inject<AppLockManager>()

    companion object {
        private const val TAG = "AppLockSetup"
        private const val MIN_PIN_LENGTH = 4
    }

    private fun Configuration.isDarkThemeOn(): Boolean =
        uiMode and Configuration.UI_MODE_NIGHT_MASK == UI_MODE_NIGHT_YES

    override fun onCreate(savedInstanceState: Bundle?) {
        theme.applyStyle(getCurrentTheme(resources.configuration.isDarkThemeOn(), persistentState.theme), true)
        super.onCreate(savedInstanceState)

        handleFrostEffectIfNeeded(persistentState.theme)

        if (isAtleastQ()) {
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            controller.isAppearanceLightNavigationBars =
                Themes.isActivityLightTheme(resources.configuration.isDarkThemeOn(), persistentState.theme)
            window.isNavigationBarContrastEnforced = false
        }

        b.appLockSetupSaveBtn.setOnClickListener { handleSave() }
    }

    private fun handleSave() {
        val pin = b.appLockSetupPinEdit.text?.toString().orEmpty()
        val confirm = b.appLockSetupPinConfirmEdit.text?.toString().orEmpty()

        if (pin.length < MIN_PIN_LENGTH) {
            showError(getString(R.string.app_lock_setup_err_length, MIN_PIN_LENGTH))
            return
        }

        if (pin != confirm) {
            showError(getString(R.string.app_lock_setup_err_mismatch))
            return
        }

        if (!appLockManager.setPassword(pin)) {
            showError(getString(R.string.app_lock_setup_err_generic))
            return
        }

        persistentState.appLockEnabled = true
        Logger.i(LOG_TAG_UI, "$TAG app lock password set, switching launcher alias")
        LauncherSwitcher.switchLauncherAlias(applicationContext, APP_LOCK_ALIAS, HOME_ALIAS)

        startHomeActivity()
    }

    private fun showError(msg: String) {
        b.appLockSetupError.text = msg
        b.appLockSetupError.visibility = View.VISIBLE
    }

    private fun startHomeActivity() {
        val intent = Intent(this, HomeScreenActivity::class.java)
        intent.setPackage(this.packageName)
        startActivity(intent)
        finish()
    }
}
