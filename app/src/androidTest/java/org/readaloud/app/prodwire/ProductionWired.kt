// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.prodwire

/**
 * Marks the production-wired instrumentation cases (D01.3,
 * DISCOVERY_SINGLE_RELEASE_E2E "Harness" row - see docs/e2e-testing.md,
 * "Production-wired suite").
 *
 * The marker drives the STRUCTURAL suite selection between the two
 * instrumented routes of the same androidTest sources:
 *
 *  - the DEFAULT (fake-Hilt) APK's runner args exclude this marker, so
 *    `connectedDebugAndroidTest` never enumerates the production-wired
 *    classes - they are absent from that suite, not skipped in it;
 *  - the `-Pprodwired` APK's runner args carry a POSITIVE `package` filter
 *    for `org.readaloud.app.prodwire`, so the explicit `am instrument`
 *    production route enumerates ONLY these classes - never a fake suite
 *    and never any other androidTest class under the real application.
 *
 * The exclusion values are baked into each APK at build time
 * (app/build.gradle.kts, the -Pprodwired switch). Runtime retention is
 * required: androidx.test reads the annotation reflectively.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class ProductionWired
