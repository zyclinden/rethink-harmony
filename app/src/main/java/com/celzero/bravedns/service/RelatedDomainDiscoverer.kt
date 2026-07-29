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
import com.celzero.bravedns.database.DnsLog
import com.celzero.bravedns.database.DnsLogRepository
import com.celzero.bravedns.util.Constants
import com.celzero.bravedns.util.Logger
import com.celzero.bravedns.util.Logger.LOG_TAG_DNS
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Scans recent [DnsLog] rows for domains that look related to the curated domain groups, then
 * returns a scored candidate list for the user to confirm before any block rule is written.
 *
 * Scoring signals (additive):
 * - same registrable domain as an enabled group seed
 * - shared response IP with a seed query
 * - CNAME-like response / type pointing at a seed apex
 * - same-uid co-occurrence within a short time window of a seed query
 * - substring hit on [DomainGroupManager.discoveryKeywords]
 */
object RelatedDomainDiscoverer : KoinComponent {

    private val dnsLogs by inject<DnsLogRepository>()

    const val MIN_SCORE = 3
    private const val LOG_LIMIT = 4000
    private const val CO_OCCUR_WINDOW_MS = 30_000L
    private const val DEFAULT_LOOKBACK_HOURS = 24L

    private val MULTI_LABEL_SUFFIXES =
        setOf("com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn", "ac.cn", "com.hk", "com.tw", "co.jp", "co.uk")

    data class Candidate(
        val domain: String,
        val score: Int,
        val reasons: List<String>,
        val hitCount: Int
    )

    /**
     * @param ctx used to ensure [DomainGroupManager] assets are loaded
     * @param lookbackMs how far back in DnsLogs to scan
     */
    suspend fun discover(
        ctx: Context,
        lookbackMs: Long = TimeUnit.HOURS.toMillis(DEFAULT_LOOKBACK_HOURS)
    ): List<Candidate> {
        DomainGroupManager.load(ctx)
        val keywords = DomainGroupManager.discoveryKeywords().map { it.lowercase(Locale.ROOT) }
        val seeds = seedApexes()
        if (seeds.isEmpty() && keywords.isEmpty()) {
            Logger.i(LOG_TAG_DNS, "related-domain: no seeds or keywords, skip")
            return emptyList()
        }

        val alreadyBlocked =
            DomainGroupManager.blockedUniversalDomains().map { normalizeHost(it) }.toSet()
        val knownGroupHosts =
            DomainGroupManager.manifestOrNull()
                ?.groups
                ?.flatMap { it.domains }
                ?.map { normalizeHost(it) }
                ?.toSet()
                .orEmpty()

        val since = System.currentTimeMillis() - lookbackMs
        val logs = dnsLogs.getRecentDnsLogs(since, LOG_LIMIT)
        if (logs.isEmpty()) return emptyList()

        val seedIps = mutableSetOf<String>()
        val seedByUidTime = mutableListOf<Pair<Int, Long>>()
        logs.forEach { log ->
            val host = normalizeHost(log.queryStr)
            if (host.isEmpty()) return@forEach
            val apex = registrableDomain(host)
            if (apex in seeds || host in seeds) {
                seedIps.addAll(splitIps(log.responseIps))
                if (log.uid != Constants.INVALID_UID) {
                    seedByUidTime.add(log.uid to log.time)
                }
            }
        }

        val scores = linkedMapOf<String, Acc>()
        logs.forEach { log ->
            val host = normalizeHost(log.queryStr)
            if (host.isEmpty()) return@forEach
            if (host in alreadyBlocked || host in knownGroupHosts) return@forEach
            if (host in seeds || registrableDomain(host) in seeds) return@forEach
            if (!looksLikeDomain(host)) return@forEach

            val reasons = mutableListOf<String>()
            var score = 0

            val apex = registrableDomain(host)
            if (apex in seeds) {
                score += 4
                reasons.add("same_zone:$apex")
            }

            val ips = splitIps(log.responseIps)
            if (ips.any { it in seedIps }) {
                score += 3
                reasons.add("shared_ip")
            }

            if (isCnameLike(log) && pointsAtSeed(log.response, seeds)) {
                score += 3
                reasons.add("cname_seed")
            }

            if (log.uid != Constants.INVALID_UID) {
                val co =
                    seedByUidTime.any { (uid, t) ->
                        uid == log.uid && kotlin.math.abs(t - log.time) <= CO_OCCUR_WINDOW_MS
                    }
                if (co) {
                    score += 2
                    reasons.add("uid_cooccur")
                }
            }

            keywords.forEach { kw ->
                if (kw.isNotEmpty() && host.contains(kw)) {
                    score += 2
                    reasons.add("keyword:$kw")
                }
            }

            if (score < MIN_SCORE) return@forEach
            val acc = scores.getOrPut(host) { Acc() }
            acc.score = maxOf(acc.score, score)
            acc.hits++
            acc.reasons.addAll(reasons)
        }

        val out =
            scores
                .map { (domain, acc) ->
                    Candidate(domain, acc.score, acc.reasons.distinct().sorted(), acc.hits)
                }
                .sortedWith(compareByDescending<Candidate> { it.score }.thenByDescending { it.hitCount })
                .take(100)

        Logger.i(LOG_TAG_DNS, "related-domain: ${out.size} candidates from ${logs.size} logs")
        return out
    }

    /** Applies BLOCK rules for the domains the user confirmed. */
    suspend fun confirmBlock(domains: Collection<String>): Int {
        var n = 0
        domains.forEach { raw ->
            val d = normalizeHost(raw)
            if (d.isEmpty()) return@forEach
            // Wildcard so subdomains of the confirmed host are covered too.
            val rule = if (d.startsWith("*.")) d else "*.$d"
            if (DomainRulesManager.getObj(Constants.UID_EVERYBODY, rule) != null) return@forEach
            DomainRulesManager.addDomainRule(
                rule,
                DomainRulesManager.Status.BLOCK,
                DomainRulesManager.DomainType.WILDCARD,
                Constants.UID_EVERYBODY
            )
            n++
        }
        return n
    }

    /** Apex hosts from enabled (fully or partially blocked) groups, without leading `*.`. */
    private suspend fun seedApexes(): Set<String> {
        val blocked = DomainGroupManager.blockedUniversalDomains()
        val m = DomainGroupManager.manifestOrNull() ?: return emptySet()
        val out = mutableSetOf<String>()
        m.groups.forEach { g ->
            val state = DomainGroupManager.state(g, blocked)
            if (state == DomainGroupManager.State.NONE) return@forEach
            g.domains.forEach { d ->
                val host = normalizeHost(d)
                if (host.isNotEmpty()) {
                    out.add(host)
                    out.add(registrableDomain(host))
                }
            }
        }
        return out.filter { it.isNotEmpty() }.toSet()
    }

    internal fun normalizeHost(raw: String): String {
        var s = raw.trim().lowercase(Locale.ROOT)
        if (s.endsWith(".")) s = s.dropLast(1)
        if (s.startsWith("*.")) s = s.removePrefix("*.")
        return s
    }

    internal fun registrableDomain(host: String): String {
        val parts = host.split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return host
        val last2 = parts.takeLast(2).joinToString(".")
        if (last2 in MULTI_LABEL_SUFFIXES && parts.size >= 3) {
            return parts.takeLast(3).joinToString(".")
        }
        return last2
    }

    private fun splitIps(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return raw.split(',', ' ', ';').map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun isCnameLike(log: DnsLog): Boolean {
        val t = log.typeName.lowercase(Locale.ROOT)
        return t.contains("cname") || t == "5"
    }

    private fun pointsAtSeed(response: String, seeds: Set<String>): Boolean {
        val r = normalizeHost(response)
        if (r.isEmpty()) return false
        return r in seeds || registrableDomain(r) in seeds
    }

    private fun looksLikeDomain(host: String): Boolean {
        if (host.length < 3 || !host.contains('.')) return false
        if (host.all { it.isDigit() || it == '.' }) return false // bare IP
        return DomainRulesManager.isValidDomain(host) ||
            DomainRulesManager.isWildCardEntry("*.$host")
    }

    private class Acc {
        var score: Int = 0
        var hits: Int = 0
        val reasons: MutableSet<String> = linkedSetOf()
    }
}
