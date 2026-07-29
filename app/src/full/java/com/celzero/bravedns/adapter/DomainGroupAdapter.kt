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
package com.celzero.bravedns.adapter

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.celzero.bravedns.R
import com.celzero.bravedns.databinding.ListItemDomainGroupBinding
import com.celzero.bravedns.databinding.ListItemDomainGroupCategoryBinding
import com.celzero.bravedns.service.DomainGroupManager

class DomainGroupAdapter(
    private val onCategoryClick: (DomainGroupManager.Category) -> Unit,
    private val onCategoryToggle: (DomainGroupManager.Category, Boolean) -> Unit,
    private val onGroupToggle: (DomainGroupManager.Group, Boolean) -> Unit,
    private val onGroupClick: (DomainGroupManager.Group) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    sealed class Row {
        data class Header(
            val category: DomainGroupManager.Category,
            val expanded: Boolean,
            val enabledGroups: Int,
            val domainCount: Int,
            val state: DomainGroupManager.State
        ) : Row()

        data class Item(
            val group: DomainGroupManager.Group,
            val state: DomainGroupManager.State
        ) : Row()
    }

    private var rows: List<Row> = emptyList()

    @SuppressLint("NotifyDataSetChanged")
    fun submit(newRows: List<Row>) {
        rows = newRows
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemViewType(position: Int): Int =
        if (rows[position] is Row.Header) TYPE_HEADER else TYPE_ITEM

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderHolder(ListItemDomainGroupCategoryBinding.inflate(inflater, parent, false))
        } else {
            ItemHolder(ListItemDomainGroupBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Row.Header -> (holder as HeaderHolder).bind(row)
            is Row.Item -> (holder as ItemHolder).bind(row)
        }
    }

    inner class HeaderHolder(private val b: ListItemDomainGroupCategoryBinding) :
        RecyclerView.ViewHolder(b.root) {

        fun bind(row: Row.Header) {
            val ctx = b.root.context
            b.dgcName.text = row.category.name
            b.dgcStats.text =
                ctx.getString(
                    R.string.dg_category_stats,
                    row.enabledGroups,
                    row.category.groups.size,
                    row.domainCount
                )
            b.dgcExpand.rotation = if (row.expanded) 180f else 0f

            b.dgcSwitch.setOnCheckedChangeListener(null)
            b.dgcSwitch.isChecked = row.state == DomainGroupManager.State.ALL
            b.dgcSwitch.setOnCheckedChangeListener { _, checked ->
                onCategoryToggle(row.category, checked)
            }

            b.root.setOnClickListener { onCategoryClick(row.category) }
        }
    }

    inner class ItemHolder(private val b: ListItemDomainGroupBinding) :
        RecyclerView.ViewHolder(b.root) {

        fun bind(row: Row.Item) {
            val ctx = b.root.context
            val g = row.group
            b.dgiName.text = g.name

            val preview = g.domains.take(2).joinToString(", ")
            val summary = ctx.getString(R.string.dg_group_domains, g.domains.size, preview)
            b.dgiDomains.text =
                if (row.state == DomainGroupManager.State.PARTIAL) {
                    ctx.getString(R.string.dg_group_partial, summary)
                } else {
                    summary
                }

            b.dgiWarn.visibility = if (g.note.isNullOrBlank()) View.GONE else View.VISIBLE

            b.dgiSwitch.setOnCheckedChangeListener(null)
            b.dgiSwitch.isChecked = row.state != DomainGroupManager.State.NONE
            b.dgiSwitch.setOnCheckedChangeListener { _, checked -> onGroupToggle(g, checked) }

            b.root.setOnClickListener { onGroupClick(g) }
        }
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_ITEM = 1
    }
}
