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

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import by.kirich1409.viewbindingdelegate.viewBinding
import com.celzero.bravedns.R
import com.celzero.bravedns.adapter.DomainGroupAdapter
import com.celzero.bravedns.databinding.ActivityDomainGroupsBinding
import com.celzero.bravedns.service.DomainGroupManager
import com.celzero.bravedns.service.PersistentState
import com.celzero.bravedns.ui.BaseActivity
import com.celzero.bravedns.util.Themes
import com.celzero.bravedns.util.UIUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject

/**
 * Lets the user switch the bundled domain groups on or off, per site or per whole category.
 *
 * The checked state is derived from the CustomDomain table on every refresh rather than from a
 * preference, so rules the user edited in the custom-rules screen stay reflected here.
 */
class DomainGroupsActivity : BaseActivity(R.layout.activity_domain_groups) {

    private val b by viewBinding(ActivityDomainGroupsBinding::bind)
    private val persistentState by inject<PersistentState>()

    private lateinit var adapter: DomainGroupAdapter

    private var manifest: DomainGroupManager.Manifest? = null
    private var blocked: Set<String> = emptySet()
    private val collapsed = mutableSetOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        theme.applyStyle(Themes.getCurrentTheme(isDarkThemeOn(), persistentState.theme), true)
        super.onCreate(savedInstanceState)

        adapter =
            DomainGroupAdapter(
                onCategoryClick = { c ->
                    if (!collapsed.remove(c.id)) collapsed.add(c.id)
                    render()
                },
                onCategoryToggle = { c, checked -> toggleCategory(c, checked) },
                onGroupToggle = { g, checked -> toggleGroup(g, checked) },
                onGroupClick = { g -> showDomains(g) }
            )
        b.dgRecycler.layoutManager = LinearLayoutManager(this)
        b.dgRecycler.adapter = adapter
        b.dgDiscover.setOnClickListener {
            startActivity(Intent(this, RelatedDomainsActivity::class.java))
        }

        refresh()
    }

    private fun isDarkThemeOn(): Boolean {
        return resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    /** Re-reads the rule table and redraws; every mutation funnels back through here. */
    private fun refresh() {
        lifecycleScope.launch(Dispatchers.IO) {
            val m = DomainGroupManager.load(this@DomainGroupsActivity)
            val current = DomainGroupManager.blockedUniversalDomains()
            withContext(Dispatchers.Main) {
                manifest = m
                blocked = current
                render()
            }
        }
    }

    private fun render() {
        val m = manifest
        if (m == null) {
            b.dgSummary.text = getString(R.string.dg_load_failed)
            return
        }

        val rows = mutableListOf<DomainGroupAdapter.Row>()
        var enabledTotal = 0
        var ruleTotal = 0

        m.categories.forEach { c ->
            val states = c.groups.map { DomainGroupManager.state(it, blocked) }
            val enabled = states.count { it == DomainGroupManager.State.ALL }
            val catState =
                when {
                    states.all { it == DomainGroupManager.State.ALL } ->
                        DomainGroupManager.State.ALL
                    states.all { it == DomainGroupManager.State.NONE } ->
                        DomainGroupManager.State.NONE
                    else -> DomainGroupManager.State.PARTIAL
                }
            enabledTotal += enabled
            ruleTotal += c.groups.sumOf { g -> g.domains.count { blocked.contains(it.lowercase()) } }

            rows.add(
                DomainGroupAdapter.Row.Header(
                    c,
                    !collapsed.contains(c.id),
                    enabled,
                    c.groups.sumOf { it.domains.size },
                    catState
                )
            )
            if (!collapsed.contains(c.id)) {
                c.groups.forEachIndexed { i, g ->
                    rows.add(DomainGroupAdapter.Row.Item(g, states[i]))
                }
            }
        }

        b.dgSummary.text =
            getString(R.string.dg_summary, enabledTotal, m.groups.size, ruleTotal, m.verifiedAt)
        adapter.submit(rows)
    }

    private fun toggleGroup(g: DomainGroupManager.Group, enable: Boolean) {
        lifecycleScope.launch(Dispatchers.IO) {
            if (enable) DomainGroupManager.enable(g) else DomainGroupManager.disable(g)
            val current = DomainGroupManager.blockedUniversalDomains()
            withContext(Dispatchers.Main) {
                blocked = current
                render()
            }
        }
    }

    private fun toggleCategory(c: DomainGroupManager.Category, enable: Boolean) {
        lifecycleScope.launch(Dispatchers.IO) {
            c.groups.forEach {
                if (enable) DomainGroupManager.enable(it) else DomainGroupManager.disable(it)
            }
            val current = DomainGroupManager.blockedUniversalDomains()
            withContext(Dispatchers.Main) {
                blocked = current
                render()
            }
        }
    }

    private fun showDomains(g: DomainGroupManager.Group) {
        val body = StringBuilder()
        if (!g.note.isNullOrBlank()) {
            body.append(getString(R.string.dg_note_prefix, g.note)).append("\n\n")
        }
        g.domains.forEach { body.append(it).append("\n") }

        MaterialAlertDialogBuilder(this, R.style.App_Dialog_NoDim)
            .setTitle(g.name)
            .setMessage(body.toString().trimEnd())
            .setPositiveButton(R.string.dg_copy) { _, _ ->
                UIUtils.clipboardCopy(
                    this,
                    g.domains.joinToString("\n"),
                    getString(R.string.copy_clipboard_label)
                )
            }
            .setNegativeButton(R.string.lbl_dismiss, null)
            .show()
    }
}
