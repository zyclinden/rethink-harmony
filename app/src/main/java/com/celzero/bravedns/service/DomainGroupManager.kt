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
package com.celzero.bravedns.service

import android.content.Context
import com.celzero.bravedns.database.CustomDomainRepository
import com.celzero.bravedns.util.Constants
import com.celzero.bravedns.util.Logger
import com.celzero.bravedns.util.Logger.LOG_TAG_DNS
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.Locale

/**
 * Curated blocklists shipped in assets/domain_groups.json, grouped by category and site so the
 * user can toggle whole sites on or off instead of typing domains one by one.
 *
 * Rules are written through [DomainRulesManager] against [Constants.UID_EVERYBODY], so the
 * CustomDomain table stays the single source of truth: a group is "on" only as far as its
 * domains actually carry a BLOCK rule right now.
 */
object DomainGroupManager : KoinComponent {

    private const val ASSET_NAME = "domain_groups.json"

    private val db by inject<CustomDomainRepository>()
    private val persistentState by inject<PersistentState>()

    data class Group(
        val id: String,
        val name: String,
        val defaultEnabled: Boolean,
        val domains: List<String>,
        /** Set when the group blocks more than its name suggests; surfaced as a UI warning. */
        val note: String?
    )

    data class Category(val id: String, val name: String, val groups: List<Group>)

    data class Manifest(
        val schemaVersion: Int,
        val source: String,
        val verifiedAt: String,
        val categories: List<Category>,
        val discoveryKeywords: List<String>
    ) {
        val groups: List<Group> by lazy { categories.flatMap { it.groups } }
        val domainCount: Int by lazy { groups.sumOf { it.domains.size } }
    }

    enum class State {
        /** No domain of the group currently carries a block rule. */
        NONE,
        /** Some but not all domains are blocked, e.g. the user deleted a few by hand. */
        PARTIAL,
        ALL
    }

    @Volatile private var manifest: Manifest? = null

    fun manifestOrNull(): Manifest? = manifest

    /** Parses the bundled asset once. Safe to call repeatedly; only the first call does work. */
    fun load(ctx: Context): Manifest? {
        manifest?.let { return it }
        synchronized(this) {
            manifest?.let { return it }
            val parsed = parse(ctx)
            manifest = parsed
            return parsed
        }
    }

    private fun parse(ctx: Context): Manifest? {
        return try {
            val json = ctx.assets.open(ASSET_NAME).bufferedReader().use { it.readText() }
            val dto = Gson().fromJson(json, ManifestDto::class.java)
            val categories =
                dto.categories.orEmpty().mapNotNull { c ->
                    val id = c.id ?: return@mapNotNull null
                    val groups =
                        c.groups.orEmpty().mapNotNull { g ->
                            val gid = g.id ?: return@mapNotNull null
                            val domains = g.domains.orEmpty().filter { it.isNotBlank() }
                            if (domains.isEmpty()) return@mapNotNull null
                            Group(gid, g.name ?: gid, g.defaultEnabled ?: false, domains, g.note)
                        }
                    if (groups.isEmpty()) null else Category(id, c.name ?: id, groups)
                }
            if (categories.isEmpty()) {
                Logger.w(LOG_TAG_DNS, "domain groups: $ASSET_NAME has no usable categories")
                return null
            }
            val m =
                Manifest(
                    dto.schemaVersion ?: 0,
                    dto.source.orEmpty(),
                    dto.verifiedAt.orEmpty(),
                    categories,
                    dto.discoveryKeywords.orEmpty()
                )
            Logger.i(
                LOG_TAG_DNS,
                "domain groups: loaded ${m.groups.size} groups, ${m.domainCount} domains, schema ${m.schemaVersion}"
            )
            m
        } catch (e: JsonSyntaxException) {
            Logger.e(LOG_TAG_DNS, "domain groups: malformed $ASSET_NAME", e)
            null
        } catch (e: Exception) {
            Logger.e(LOG_TAG_DNS, "domain groups: cannot read $ASSET_NAME", e)
            null
        }
    }

    /** Lowercased domains that currently carry a universal BLOCK rule. */
    suspend fun blockedUniversalDomains(): Set<String> {
        return db.getDomainsByUID(Constants.UID_EVERYBODY)
            .filter { it.status == DomainRulesManager.Status.BLOCK.id }
            .map { it.domain.lowercase(Locale.ROOT) }
            .toSet()
    }

    fun state(g: Group, blocked: Set<String>): State {
        val hits = g.domains.count { blocked.contains(it.lowercase(Locale.ROOT)) }
        return when (hits) {
            0 -> State.NONE
            g.domains.size -> State.ALL
            else -> State.PARTIAL
        }
    }

    /** Adds a universal block rule for every domain of the group that lacks one. */
    suspend fun enable(g: Group): Int {
        var added = 0
        g.domains.forEach { d ->
            if (DomainRulesManager.getObj(Constants.UID_EVERYBODY, d) == null) {
                DomainRulesManager.addDomainRule(
                    d,
                    DomainRulesManager.Status.BLOCK,
                    domainType(d),
                    Constants.UID_EVERYBODY
                )
                added++
            }
        }
        Logger.i(LOG_TAG_DNS, "domain groups: applied ${g.id}, added $added rules")
        return added
    }

    /**
     * Drops the group's universal rules. Domains the user re-purposed as TRUST are left alone so
     * that toggling a group off cannot silently undo a deliberate allow.
     */
    suspend fun disable(g: Group): Int {
        var removed = 0
        g.domains.forEach { d ->
            val cd = DomainRulesManager.getObj(Constants.UID_EVERYBODY, d) ?: return@forEach
            if (cd.status != DomainRulesManager.Status.BLOCK.id) return@forEach
            DomainRulesManager.deleteDomain(cd)
            removed++
        }
        Logger.i(LOG_TAG_DNS, "domain groups: removed ${g.id}, dropped $removed rules")
        return removed
    }

    /**
     * Writes the rules for every group marked defaultEnabled, once per schema version. Domains
     * that already carry any rule are skipped, so a schema bump never resurrects entries the user
     * deleted nor overwrites a TRUST they set.
     */
    suspend fun seedDefaults(ctx: Context): Int {
        val m = load(ctx) ?: return 0
        if (persistentState.domainGroupsSeededVersion >= m.schemaVersion) return 0

        val existing =
            db.getDomainsByUID(Constants.UID_EVERYBODY)
                .map { it.domain.lowercase(Locale.ROOT) }
                .toSet()

        var added = 0
        m.groups
            .filter { it.defaultEnabled }
            .forEach { g ->
                g.domains.forEach { d ->
                    if (!existing.contains(d.lowercase(Locale.ROOT))) {
                        DomainRulesManager.addDomainRule(
                            d,
                            DomainRulesManager.Status.BLOCK,
                            domainType(d),
                            Constants.UID_EVERYBODY
                        )
                        added++
                    }
                }
            }

        persistentState.domainGroupsSeededVersion = m.schemaVersion
        Logger.i(LOG_TAG_DNS, "domain groups: seeded $added rules at schema ${m.schemaVersion}")
        return added
    }

    /** Keywords used by related-domain discovery; they are not matchable as blocking rules. */
    fun discoveryKeywords(): List<String> = manifest?.discoveryKeywords.orEmpty()

    private fun domainType(d: String): DomainRulesManager.DomainType {
        return if (d.startsWith("*.")) DomainRulesManager.DomainType.WILDCARD
        else DomainRulesManager.DomainType.DOMAIN
    }

    private data class ManifestDto(
        val schemaVersion: Int?,
        val source: String?,
        val verifiedAt: String?,
        val categories: List<CategoryDto>?,
        val discoveryKeywords: List<String>?
    )

    private data class CategoryDto(val id: String?, val name: String?, val groups: List<GroupDto>?)

    private data class GroupDto(
        val id: String?,
        val name: String?,
        val defaultEnabled: Boolean?,
        val domains: List<String>?,
        val note: String?
    )
}
