// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.di

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.Call

/**
 * The singleton graph's transport seam for the D01.3 outbound-observation
 * slice (DISCOVERY_SINGLE_RELEASE_E2E register "Harness" row): static access
 * to the REAL production call factory that the catalogue and enrichment
 * Retrofit services (LibriVox, Internet Archive, Open Library) route every
 * call through, and to the production [Json] those services decode with.
 *
 * SOURCE SET (deliberate): this entry point lives in the app's DEBUG source
 * set, not `main`. Android instrumentation only ever runs against the debug
 * app variant, and Hilt weaves entry points into the generated component of
 * their OWN compilation - so the debug variant's generated component gains
 * these accessor methods, and the RELEASE variant's compilation (which never
 * sees this source set) contains no trace of them: no accessor, no
 * reference, nothing to keep. The debug and release generated components are
 * therefore NOT byte-identical to each other or to the foundation's - the
 * debug one carries exactly these test-access accessors. Every BINDING,
 * provider and runtime behavior is unchanged in both variants: this
 * interface only adds static accessors for the instrumentation route; no
 * app code calls it, and the earlier foundation entry point
 * ([InstrumentationGraph], in `main`) stays as the foundation shipped it.
 *
 * Test-only resolution is verified at build time: kapt's debug Hilt
 * aggregation resolves this entry point into the debug component (grep of
 * the debug generated sources names it), while the release aggregation
 * produces no reference (compile evidence recorded with the slice).
 *
 * Scope honesty (bounded first transport-evidence slice): this exposes the
 * API-qualified transport ONLY. Coil's image loader, the download/ABS
 * clients, the scrapers' cookie-jar clients and device-level outbound
 * reconciliation are separate D01.3 expansion slices and are NOT observed
 * through this seam.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface TransportObservationGraph {

    /**
     * The production call factory Retrofit builds the catalogue/enrichment
     * APIs on ([NetworkModule.provideApiCallFactory] - retry + ReadAloud
     * User-Agent + per-call timeout around the API-qualified client). The
     * same singleton instance the production services hold.
     */
    @ApiQualified
    fun apiCallFactory(): Call.Factory

    /** The production [Json] the catalogue converters are built from. */
    fun json(): Json
}
