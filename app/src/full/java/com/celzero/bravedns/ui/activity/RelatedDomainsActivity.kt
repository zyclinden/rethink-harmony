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

import android.content.res.Configuration
import android.os.Bundle
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import by.kirich1409.viewbindingdelegate.viewBinding
import com.celzero.bravedns.R
import com.celzero.bravedns.adapter.RelatedDomainAdapter
import com.celzero.bravedns.databinding.ActivityRelatedDomainsBinding
import com.celzero.bravedns.service.PersistentState
import com.celzero.bravedns.service.RelatedDomainDiscoverer
import com.celzero.bravedns.ui.BaseActivity
import com.celzero.bravedns.util.Themes
import com.celzero.bravedns.util.Utilities.showToastUiCentered
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject

/**
 * Shows scored related-domain candidates from DNS logs. Nothing is blocked until the user
 * selects rows and taps confirm.
 */
class RelatedDomainsActivity : BaseActivity(R.layout.activity_related_domains) {

    private val b by viewBinding(ActivityRelatedDomainsBinding::bind)
    private val persistentState by inject<PersistentState>()

    private lateinit var adapter: RelatedDomainAdapter
    private var allSelected = false

    override fun onCreate(savedInstanceState: Bundle?) {
        theme.applyStyle(Themes.getCurrentTheme(isDarkThemeOn(), persistentState.theme), true)
        super.onCreate(savedInstanceState)

        adapter = RelatedDomainAdapter { updateBlockButton() }
        b.rdRecycler.layoutManager = LinearLayoutManager(this)
        b.rdRecycler.adapter = adapter

        b.rdRefresh.setOnClickListener { scan() }
        b.rdSelectAll.setOnClickListener {
            allSelected = !allSelected
            adapter.setAllChecked(allSelected)
            b.rdSelectAll.setText(
                if (allSelected) R.string.rd_deselect_all else R.string.rd_select_all
            )
        }
        b.rdBlock.setOnClickListener { blockSelected() }

        scan()
    }

    private fun isDarkThemeOn(): Boolean {
        return resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
    }

    private fun updateBlockButton() {
        val n = adapter.selectedCount()
        b.rdBlock.isEnabled = n > 0
        b.rdBlock.text =
            if (n > 0) getString(R.string.rd_block_selected_n, n)
            else getString(R.string.rd_block_selected)
    }

    private fun scan() {
        b.rdStatus.text = getString(R.string.rd_scanning)
        b.rdBlock.isEnabled = false
        lifecycleScope.launch(Dispatchers.IO) {
            val found =
                try {
                    RelatedDomainDiscoverer.discover(this@RelatedDomainsActivity)
                } catch (e: Exception) {
                    emptyList()
                }
            withContext(Dispatchers.Main) {
                adapter.submit(found)
                allSelected = false
                b.rdSelectAll.setText(R.string.rd_select_all)
                b.rdStatus.text =
                    if (found.isEmpty()) getString(R.string.rd_empty)
                    else getString(R.string.rd_found, found.size)
                updateBlockButton()
            }
        }
    }

    private fun blockSelected() {
        val domains = adapter.selectedDomains()
        if (domains.isEmpty()) return
        b.rdBlock.isEnabled = false
        lifecycleScope.launch(Dispatchers.IO) {
            val n = RelatedDomainDiscoverer.confirmBlock(domains)
            withContext(Dispatchers.Main) {
                showToastUiCentered(
                    this@RelatedDomainsActivity,
                    getString(R.string.rd_blocked_toast, n),
                    Toast.LENGTH_SHORT
                )
                scan()
            }
        }
    }
}
