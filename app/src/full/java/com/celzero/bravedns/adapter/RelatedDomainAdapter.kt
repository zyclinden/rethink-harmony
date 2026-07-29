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
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.celzero.bravedns.R
import com.celzero.bravedns.databinding.ListItemRelatedDomainBinding
import com.celzero.bravedns.service.RelatedDomainDiscoverer

class RelatedDomainAdapter(
    private val onCheckedChange: () -> Unit
) : RecyclerView.Adapter<RelatedDomainAdapter.Holder>() {

    data class Row(
        val candidate: RelatedDomainDiscoverer.Candidate,
        var checked: Boolean = false
    )

    private var rows: List<Row> = emptyList()

    @SuppressLint("NotifyDataSetChanged")
    fun submit(candidates: List<RelatedDomainDiscoverer.Candidate>) {
        rows = candidates.map { Row(it) }
        notifyDataSetChanged()
        onCheckedChange()
    }

    fun selectedDomains(): List<String> = rows.filter { it.checked }.map { it.candidate.domain }

    fun selectedCount(): Int = rows.count { it.checked }

    @SuppressLint("NotifyDataSetChanged")
    fun setAllChecked(checked: Boolean) {
        rows.forEach { it.checked = checked }
        notifyDataSetChanged()
        onCheckedChange()
    }

    override fun getItemCount(): Int = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val b = ListItemRelatedDomainBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(b)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(rows[position])
    }

    inner class Holder(private val b: ListItemRelatedDomainBinding) :
        RecyclerView.ViewHolder(b.root) {

        fun bind(row: Row) {
            val ctx = b.root.context
            val c = row.candidate
            b.rdItemDomain.text = c.domain
            b.rdItemMeta.text =
                ctx.getString(
                    R.string.rd_item_meta,
                    c.score,
                    c.hitCount,
                    c.reasons.joinToString(", ")
                )
            b.rdItemCheck.setOnCheckedChangeListener(null)
            b.rdItemCheck.isChecked = row.checked
            b.rdItemCheck.setOnCheckedChangeListener { _, checked ->
                row.checked = checked
                onCheckedChange()
            }
            b.root.setOnClickListener {
                b.rdItemCheck.isChecked = !b.rdItemCheck.isChecked
            }
        }
    }
}
