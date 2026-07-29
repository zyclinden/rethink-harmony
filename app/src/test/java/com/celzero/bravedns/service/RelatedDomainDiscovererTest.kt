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

import org.junit.Assert.assertEquals
import org.junit.Test

class RelatedDomainDiscovererTest {

    @Test
    fun normalizeHost_stripsWildcardDotAndCase() {
        assertEquals("hdslb.com", RelatedDomainDiscoverer.normalizeHost("*.HDSLB.COM."))
        assertEquals("bilibili.com", RelatedDomainDiscoverer.normalizeHost(" Bilibili.com "))
    }

    @Test
    fun registrableDomain_handlesMultiLabelSuffix() {
        assertEquals("bilibili.com", RelatedDomainDiscoverer.registrableDomain("www.bilibili.com"))
        assertEquals("example.com.cn", RelatedDomainDiscoverer.registrableDomain("a.b.example.com.cn"))
        assertEquals("foo.co.uk", RelatedDomainDiscoverer.registrableDomain("bar.foo.co.uk"))
        assertEquals("x.y", RelatedDomainDiscoverer.registrableDomain("x.y"))
    }
}
