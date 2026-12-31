// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.testing.discoverye2e

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Targeted JVM gate for the D01 inventory slice (register family D01.5).
 * Runs the offline checker against the shipped fixtures and proves every
 * required mutation fails — typed evidence, assertion-specific trusted
 * outcomes, caller-supplied frozen context and approved artifact, census
 * pins (assertions, parameter groundings, mock slots, locales, mustStayOpen),
 * shared-execution tuple identity and conservative JUnit 4 runnable
 * detection. No device or emulator is involved.
 */
class DiscoveryInventoryCheckerTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun fixtureRoot(): File = File("src/test/fixtures/discovery-e2e")

    private fun check(root: File = fixtureRoot(), moduleDir: File = File("."), androidTestRoot: File? = null, jvmTestRoot: File? = null, frozenContext: String? = null, approvedArtifact: String? = null): List<Finding> =
        DiscoveryInventoryChecker(
            inventoryRoot = root,
            moduleDir = moduleDir,
            androidTestRootOverride = androidTestRoot,
            jvmTestRootOverride = jvmTestRoot,
            frozenTreeDigest = frozenContext,
            approvedPredecessorArtifact = approvedArtifact,
        ).check()

    private fun assertClean(findings: List<Finding>) {
        assertTrue("expected no findings, got:\n" + findings.joinToString("\n"), findings.isEmpty())
    }

    private fun assertHas(findings: List<Finding>, code: String) {
        assertTrue("expected $code, got:\n" + findings.joinToString("\n"), findings.any { it.code == code })
    }

    private fun assertHasAt(findings: List<Finding>, code: String, location: String) {
        assertTrue(
            "expected $code at $location, got:\n" + findings.joinToString("\n"),
            findings.any { it.code == code && it.location == location },
        )
    }

    private fun codes(findings: List<Finding>): Set<String> = findings.map { it.code }.toSet()

    /** The assertion's declared whole trusted outcome, read from the shipped fixture. */
    private fun declaredAssertionOutcome(assertionId: String, parameterId: String? = null): String {
        val caseId = assertionId.substringBefore(".a")
        val familyId = caseId.substringBefore(".c")
        for (file in fixtureRoot().resolve("families").listFiles().orEmpty()) {
            val doc = Json.parseToJsonElement(file.readText()).jsonObject
            for (famEl in doc.getValue("families").jsonArray) {
                val fam = famEl.jsonObject
                if (fam.getValue("id").jsonPrimitive.content != familyId) continue
                for (caseEl in fam.getValue("cases").jsonArray) {
                    val case = caseEl.jsonObject
                    if (case.getValue("id").jsonPrimitive.content != caseId) continue
                    for (a in case.getValue("requiredAssertions").jsonArray) {
                        val obj = a.jsonObject
                        if (obj.getValue("id").jsonPrimitive.content != assertionId) continue
                        val byParameter = obj["expectedOutcomesByParameter"]?.jsonObject
                        if (byParameter != null && parameterId != null && byParameter.containsKey(parameterId)) {
                            return byParameter.getValue(parameterId).jsonPrimitive.content
                        }
                        return obj.getValue("expectedOutcome").jsonPrimitive.content
                    }
                }
            }
        }
        error("assertion $assertionId not found")
    }

    /** The pinned predecessor artifact digest, read from the fixture metadata. */
    private fun pinnedArtifactDigest(): String {
        val inv = Json.parseToJsonElement(fixtureRoot().resolve("inventory.json").readText()).jsonObject
        return inv.getValue("meta").jsonObject.getValue("predecessors").jsonArray.first()
            .jsonObject.getValue("apkSha256").jsonPrimitive.content
    }

    private fun copyFixture(): File {
        val root = File(temporaryFolder.newFolder(), "discovery-e2e")
        fixtureRoot().copyRecursively(root)
        return root
    }

    /** Sandbox module with [testSource] as the checker test file plus empty androidTest tree. */
    private fun sandboxWith(testSource: String): Pair<File, File> {
        val module = temporaryFolder.newFolder()
        File(module, "src/androidTest/java").apply { mkdirs() }
        val testJava = File(module, "src/test/java/org/readaloud/app/testing/discoverye2e").apply { mkdirs() }
        File(testJava, "DiscoveryInventoryCheckerTest.kt").writeText(testSource)
        return copyFixture() to module
    }

    /** AbsModuleTest sandbox for the JUnit-resolution negative controls. */
    private fun sandboxWithAbs(testSource: String): Pair<File, File> {
        val module = temporaryFolder.newFolder()
        val absDir = File(module, "src/androidTest/java/org/readaloud/app/data/remote/abs").apply { mkdirs() }
        File(module, "src/test/java").apply { mkdirs() }
        File(absDir, "AbsModuleTest.kt").writeText(testSource)
        val root = File(temporaryFolder.newFolder(), "discovery-e2e")
        fixtureRoot().copyRecursively(root)
        return root to module
    }

    private fun record(
        assertionId: String,
        locale: String,
        parameterId: String? = null,
        result: String = "pass",
        defect: String? = null,
        tree: String? = null,
        expected: String = "expected value",
        observed: String? = null,
        predecessorArtifact: String? = null,
        run: String = "run-1",
        device: String = "emulator-5554",
    ): JsonObject {
        val mutable = mutableMapOf<String, kotlinx.serialization.json.JsonElement>(
            "assertionId" to JsonPrimitive(assertionId),
            "locale" to JsonPrimitive(locale),
            "result" to JsonPrimitive(result),
            "expectedOutcome" to JsonPrimitive(expected),
            "observedOutcome" to JsonPrimitive(observed ?: expected),
            "nodeId" to JsonPrimitive("node"),
            "nodeState" to JsonPrimitive("state"),
            "run" to JsonPrimitive(run),
            "device" to JsonPrimitive(device),
            "capture" to JsonObject(mapOf("digest" to JsonPrimitive("capture-digest"), "type" to JsonPrimitive("screenshot"))),
        )
        if (parameterId != null) mutable["parameterId"] = JsonPrimitive(parameterId)
        if (defect != null) mutable["defect"] = JsonPrimitive(defect)
        if (tree != null) mutable["tree"] = JsonPrimitive(tree)
        if (predecessorArtifact != null) mutable["predecessorArtifact"] = JsonPrimitive(predecessorArtifact)
        return JsonObject(mutable)
    }

    private fun mutateFile(root: File, relative: String, transform: (JsonObject) -> JsonObject) {
        val path = File(root, relative)
        val doc = Json.parseToJsonElement(path.readText()).jsonObject
        path.writeText(transform(doc).toString())
    }

    private fun mutateFamily(root: File, relative: String, familyId: String, transform: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit) {
        mutateFile(root, "families/$relative") { doc ->
            val families = doc.getValue("families").jsonArray.map { famEl ->
                val fam = famEl.jsonObject
                if (fam.getValue("id").jsonPrimitive.content != familyId) {
                    famEl
                } else {
                    val mutable = fam.toMutableMap()
                    transform(mutable)
                    JsonObject(mutable)
                }
            }
            JsonObject(doc.toMutableMap().apply { put("families", JsonArray(families)) })
        }
    }

    private fun mutateFamilyElement(root: File, relative: String, familyId: String, elementId: String, transform: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit) {
        mutateFamily(root, relative, familyId) { mutable ->
            val elements = mutable.getValue("elements").jsonArray.map { el ->
                val obj = el.jsonObject
                if (obj.getValue("id").jsonPrimitive.content != elementId) el else {
                    val elementMutable = obj.toMutableMap()
                    transform(elementMutable)
                    JsonObject(elementMutable)
                }
            }
            mutable["elements"] = JsonArray(elements)
        }
    }

    private fun mutateFamilyCase(root: File, relative: String, familyId: String, caseId: String, transform: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit) {
        mutateFamily(root, relative, familyId) { mutable ->
            val cases = mutable.getValue("cases").jsonArray.map { el ->
                val obj = el.jsonObject
                if (obj.getValue("id").jsonPrimitive.content != caseId) el else {
                    val caseMutable = obj.toMutableMap()
                    transform(caseMutable)
                    JsonObject(caseMutable)
                }
            }
            mutable["cases"] = JsonArray(cases)
        }
    }

    private data class GroundedReference(val source: String, val className: String, val method: String)

    private fun groundedReferences(root: File): List<GroundedReference> {
        val references = mutableListOf<GroundedReference>()
        root.resolve("families").listFiles().orEmpty().forEach { file ->
            Json.parseToJsonElement(file.readText()).jsonObject.getValue("families").jsonArray.forEach { familyEl ->
                familyEl.jsonObject.getValue("cases").jsonArray.forEach { caseEl ->
                    val case = caseEl.jsonObject
                    (case["grounding"] as? JsonObject)?.let { references += it.reference() }
                    case["parameters"]?.jsonArray?.forEach { parameterEl ->
                        (parameterEl.jsonObject["grounding"] as? JsonObject)?.let { references += it.reference() }
                    }
                }
            }
        }
        return references
    }

    private fun JsonObject.reference() = GroundedReference(
        source = getValue("source").jsonPrimitive.content,
        className = getValue("class").jsonPrimitive.content,
        method = getValue("method").jsonPrimitive.content,
    )

    // ------------------------------------------------------------------
    // Positive controls
    // ------------------------------------------------------------------

    @Test
    fun inventoryLoadsAndPassesAllChecks() {
        assertClean(check())
    }

    @Test
    fun registerCoversAllSeventyEightFamilies() {
        val ids = mutableSetOf<String>()
        fixtureRoot().resolve("families").listFiles().orEmpty().forEach { file ->
            Json.parseToJsonElement(file.readText()).jsonObject.getValue("families").jsonArray.forEach {
                ids += it.jsonObject.getValue("id").jsonPrimitive.content
            }
        }
        assertEquals(78, ids.size)
        for (boundary in listOf("D01.1", "D01.5", "D02.1", "D02.9", "D04.5", "D06.8", "D07.5", "D09.4", "D10.6", "D11.7", "D12.5", "D15.3")) {
            assertTrue("family $boundary missing", boundary in ids)
        }
    }

    @Test
    fun groundedEntryPointsResolveAgainstTheAndroidTestTree() {
        val findings = check()
        for (code in listOf(FindingCodes.UNRESOLVED_GROUNDING, FindingCodes.STALE_GROUNDING, FindingCodes.SNAPSHOT_DRIFT)) {
            assertFalse("unexpected $code:\n" + findings.filter { it.code == code }, code in codes(findings))
        }
        val grounded = groundedReferences(fixtureRoot())
        assertTrue("inventory grounds no androidTest entry points", grounded.any { it.source == "androidTest" })
        assertTrue("inventory grounds fewer than 30 references (got ${grounded.size})", grounded.size >= 30)
    }

    @Test
    fun namedRegisterTestClassesExist() {
        val named = listOf(
            "DiscoveryHomeE2ETest", "HomeShelvesE2ETest", "DiscoverySearchE2ETest", "UnifiedSearchE2ETest",
            "DiscoveryBookE2ETest", "DiscoverySettingsE2ETest", "ExpandedDiscoveryE2ETest",
            "ContinueSeriesE2ETest", "SeriesAbsE2ETest", "KnigavuheSeriesE2ETest",
        )
        for (simple in named) {
            val file = File("src/androidTest/java/org/readaloud/app/ui/$simple.kt")
            assertTrue("$simple.kt missing from androidTest", file.isFile)
            assertTrue("$simple.kt does not declare the class", file.readText().contains(Regex("""class\s+$simple\b""")))
        }
    }

    @Test
    fun shippedInventoryClaimsNoExecution() {
        val executed = setOf("pass", "fail", "skipped", "ignored", "flaky")
        fixtureRoot().resolve("families").listFiles().orEmpty().forEach { file ->
            Json.parseToJsonElement(file.readText()).jsonObject.getValue("families").jsonArray.forEach { familyEl ->
                familyEl.jsonObject.getValue("cases").jsonArray.forEach { caseEl ->
                    val case = caseEl.jsonObject
                    val caseId = case.getValue("id").jsonPrimitive.content
                    val status = case.getValue("status").jsonPrimitive.content
                    val result = case.getValue("result").jsonPrimitive.content
                    assertTrue("$caseId carries executed result '$result'", result !in executed)
                    assertEquals("$caseId status/result disagree", if (status == "open") "open" else "grounded", result)
                    assertTrue("$caseId carries evidence without an executed run", case["evidence"]?.jsonArray?.isEmpty() != false)
                    case["parameters"]?.jsonArray?.forEach { parameterEl ->
                        val parameter = parameterEl.jsonObject
                        val id = parameter.getValue("id").jsonPrimitive.content
                        assertTrue("$caseId/$id claims execution", parameter.getValue("result").jsonPrimitive.content !in executed)
                    }
                }
            }
        }
    }

    @Test
    fun walkthroughManifestCarriesMandatoryVariantDimensions() {
        val manifest = Json.parseToJsonElement(fixtureRoot().resolve("walkthrough-manifest.json").readText()).jsonObject
        val mandatory = manifest.getValue("mandatoryDimensions").jsonObject
        val expected = mapOf(
            "templates" to 8, "importFormats" to 5, "amazonRegions" to 10, "publicProviders" to 4,
            "weightDimensions" to 8, "dataScenarios" to 9, "languages" to 2, "scoreStates" to 3,
        )
        for ((id, count) in expected) {
            assertEquals("dimension $id", count.toString(), mandatory.getValue(id).jsonPrimitive.content)
        }
        assertEquals(16, manifest.getValue("screens").jsonArray.size)
        val mockIds = manifest.getValue("mockActions").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
        for (required in listOf(
            "demo:library-following", "demo:library-saved-searches", "demo:library-updates", "demo:library-trash",
            "demo:mybooks-filter-source", "demo:mybooks-filter-format", "demo:mybooks-filter-status",
            "demo:mybooks-filter-stars", "demo:mybooks-filter-audio",
            "demo:book-play-library", "demo:book-play-free",
            "demo:book-listing-audible", "demo:book-listing-librofm",
            "demo:volume-listen", "demo:sample-play", "demo:sample-view-listing",
        )) {
            assertTrue("mock occurrence $required missing from the manifest", required in mockIds)
        }
        assertFalse("generic 'demo' must not be resolvable", "demo" in mockIds)
        val seeAll = manifest.getValue("variantDimensions").jsonArray
            .first { it.jsonObject.getValue("id").jsonPrimitive.content == "seeAllStates" }
            .jsonObject.getValue("values").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(
            "both independently required rows must have their own expand/collapse variants",
            listOf("listening-expanded", "listening-collapsed", "series-expanded", "series-collapsed"),
            seeAll,
        )
    }

    // ------------------------------------------------------------------
    // Required mutations
    // ------------------------------------------------------------------

    @Test
    fun mutationMissingMappingFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyElement(root, "d01.json", "D01.5", "D01.5.e1") { mutable -> mutable.remove("coveredBy") }
        assertHas(check(root), FindingCodes.UNMAPPED_ELEMENT)
    }

    @Test
    fun mutationMissingParameterResultFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c3") { mutable ->
            val parameters = mutable.getValue("parameters").jsonArray.mapIndexed { index, el ->
                if (index == 1) JsonObject(el.jsonObject.toMutableMap().apply { remove("result") }) else el
            }
            mutable["parameters"] = JsonArray(parameters)
        }
        assertHas(check(root), FindingCodes.MISSING_PARAMETER_RESULT)
    }

    @Test
    fun mutationGreenWithoutEvidenceFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyCase(root, "d01.json", "D01.5", "D01.5.c1") { mutable ->
            mutable["result"] = JsonPrimitive("pass")
        }
        assertHas(check(root), FindingCodes.UNEVIDENCED_GREEN)
    }

    @Test
    fun mutationMissingSingleEvidenceRecordFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c1") { mutable ->
            mutable["result"] = JsonPrimitive("pass")
            mutable["evidence"] = JsonArray(
                listOf(
                    record("D01.1.c1.a1", "EN", expected = declaredAssertionOutcome("D01.1.c1.a1"), tree = "t1"),
                    record("D01.1.c1.a2", "EN", expected = declaredAssertionOutcome("D01.1.c1.a2"), tree = "t1"),
                )
            )
        }
        assertClean(check(root, frozenContext = "t1"))
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c1") { mutable ->
            val records = mutable.getValue("evidence").jsonArray.filterNot {
                it.jsonObject.getValue("assertionId").jsonPrimitive.content == "D01.1.c1.a2"
            }
            mutable["evidence"] = JsonArray(records)
        }
        assertHas(check(root, frozenContext = "t1"), FindingCodes.UNEVIDENCED_GREEN)
    }

    @Test
    fun mutationFailedEvidenceRecordFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c1") { mutable ->
            mutable["result"] = JsonPrimitive("pass")
            mutable["evidence"] = JsonArray(
                listOf(
                    record("D01.1.c1.a1", "EN", expected = declaredAssertionOutcome("D01.1.c1.a1"), tree = "t1"),
                    record("D01.1.c1.a2", "EN", expected = declaredAssertionOutcome("D01.1.c1.a2"), tree = "t1"),
                )
            )
        }
        assertClean(check(root, frozenContext = "t1"))
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c1") { mutable ->
            val records = mutable.getValue("evidence").jsonArray.map { el ->
                val obj = el.jsonObject.toMutableMap()
                if (obj.getValue("assertionId").jsonPrimitive.content == "D01.1.c1.a2") {
                    obj["result"] = JsonPrimitive("fail")
                    obj["defect"] = JsonPrimitive("D01-1")
                }
                JsonObject(obj)
            }
            mutable["evidence"] = JsonArray(records)
        }
        assertHas(check(root, frozenContext = "t1"), FindingCodes.UNEVIDENCED_GREEN)
    }

    @Test
    fun mutationWrongVariantEvidenceFailsTheChecker() {
        val root = copyFixture()
        freezeTree(root, "t1")
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c3") { mutable ->
            mutable["result"] = JsonPrimitive("pass")
            val parameterIds = mutable.getValue("parameters").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
            mutable["parameters"] = JsonArray(
                mutable.getValue("parameters").jsonArray.map { el ->
                    JsonObject(el.jsonObject.toMutableMap().apply { put("result", JsonPrimitive("pass")) })
                }
            )
            mutable["evidence"] = JsonArray(
                parameterIds.map { id ->
                    record("D01.1.c3.a1", "EN", parameterId = id, expected = declaredAssertionOutcome("D01.1.c3.a1"), tree = "t1")
                }
            )
        }
        assertClean(check(root, frozenContext = "t1"))
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c3") { mutable ->
            val records = mutable.getValue("evidence").jsonArray +
                record("D01.1.c3.a1", "EN", parameterId = "bogus-parameter", expected = declaredAssertionOutcome("D01.1.c3.a1"), tree = "t1")
            mutable["evidence"] = JsonArray(records)
        }
        assertHas(check(root, frozenContext = "t1"), FindingCodes.INVALID_EVIDENCE)
    }

    @Test
    fun mutationMissingLocaleEvidenceFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyCase(root, "d01.json", "D01.3", "D01.3.c3") { mutable ->
            mutable["result"] = JsonPrimitive("pass")
            mutable["evidence"] = JsonArray(
                listOf(
                    record("D01.3.c3.a1", "EN", expected = declaredAssertionOutcome("D01.3.c3.a1"), tree = "t1"),
                    record("D01.3.c3.a1", "RU", expected = declaredAssertionOutcome("D01.3.c3.a1"), tree = "t1"),
                )
            )
        }
        assertClean(check(root, frozenContext = "t1"))
        mutateFamilyCase(root, "d01.json", "D01.3", "D01.3.c3") { mutable ->
            val records = mutable.getValue("evidence").jsonArray.filterNot {
                it.jsonObject.getValue("locale").jsonPrimitive.content == "RU"
            }
            mutable["evidence"] = JsonArray(records)
        }
        assertHas(check(root, frozenContext = "t1"), FindingCodes.UNEVIDENCED_GREEN)
    }

    @Test
    fun mutationOpenParameterBlocksGreenCase() {
        val root = copyFixture()
        freezeTree(root, "t1")
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c3") { mutable ->
            mutable["result"] = JsonPrimitive("pass")
            val parameterIds = mutable.getValue("parameters").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
            mutable["parameters"] = JsonArray(
                mutable.getValue("parameters").jsonArray.map { el ->
                    JsonObject(el.jsonObject.toMutableMap().apply { put("result", JsonPrimitive("pass")) })
                }
            )
            mutable["evidence"] = JsonArray(
                parameterIds.map { id ->
                    record("D01.1.c3.a1", "EN", parameterId = id, expected = declaredAssertionOutcome("D01.1.c3.a1"), tree = "t1")
                }
            )
        }
        assertClean(check(root, frozenContext = "t1"))
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c3") { mutable ->
            val parameters = mutable.getValue("parameters").jsonArray.mapIndexed { index, el ->
                if (index == 0) JsonObject(el.jsonObject.toMutableMap().apply { put("result", JsonPrimitive("grounded")) }) else el
            }
            mutable["parameters"] = JsonArray(parameters)
        }
        assertHas(check(root, frozenContext = "t1"), FindingCodes.UNEVIDENCED_GREEN)
    }

    @Test
    fun mutationGreenWithoutAssertionsFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyCase(root, "d01.json", "D01.4", "D01.4.c2") { mutable ->
            val parameters = mutable.getValue("parameters").jsonArray.map { el ->
                val obj = el.jsonObject.toMutableMap()
                if (obj.getValue("id").jsonPrimitive.content == "shared-artifact") {
                    obj["result"] = JsonPrimitive("pass")
                }
                JsonObject(obj)
            }
            mutable["parameters"] = JsonArray(parameters)
        }
        assertHas(check(root), FindingCodes.UNEVIDENCED_GREEN)
    }

    @Test
    fun mutationUnsupportedComparisonFailsTheChecker() {
        val root = copyFixture()
        freezeTree(root, "t1")
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c1") { mutable ->
            val unsupported = JsonObject(
                record("D01.1.c1.a1", "EN", tree = "t1").toMutableMap().apply {
                    put("observedOutcome", JsonPrimitive("a different observed value"))
                }
            )
            mutable["evidence"] = JsonArray(listOf(unsupported))
        }
        assertHas(check(root, frozenContext = "t1"), FindingCodes.INVALID_EVIDENCE)
    }

    @Test
    fun mutationBlankObservationFailsTheChecker() {
        val root = copyFixture()
        freezeTree(root, "t1")
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c1") { mutable ->
            mutable["result"] = JsonPrimitive("pass")
            val blank = JsonObject(
                record("D01.1.c1.a1", "EN", tree = "t1").toMutableMap().apply {
                    for (field in listOf("expectedOutcome", "observedOutcome", "nodeId", "nodeState", "run", "device")) {
                        put(field, JsonPrimitive("  "))
                    }
                    put("capture", JsonObject(mapOf("digest" to JsonPrimitive(""), "type" to JsonPrimitive("screenshot"))))
                }
            )
            mutable["evidence"] = JsonArray(listOf(blank))
        }
        val findings = check(root, frozenContext = "t1")
        assertTrue(
            "expected blank-observation findings, got:\n" + findings,
            findings.any { it.code == FindingCodes.INVALID_EVIDENCE && it.message.contains("expectedOutcome") },
        )
    }

    @Test
    fun mutationNullObservationFailsTheChecker() {
        val root = copyFixture()
        freezeTree(root, "t1")
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c1") { mutable ->
            mutable["result"] = JsonPrimitive("pass")
            val nulled = JsonObject(
                record("D01.1.c1.a1", "EN", tree = "t1").toMutableMap().apply {
                    for (field in listOf("expectedOutcome", "observedOutcome", "nodeId", "nodeState", "run", "device")) {
                        put(field, kotlinx.serialization.json.JsonNull)
                    }
                    put("capture", JsonObject(mapOf("digest" to kotlinx.serialization.json.JsonNull, "type" to JsonPrimitive("screenshot"))))
                }
            )
            mutable["evidence"] = JsonArray(listOf(nulled))
        }
        val findings = check(root, frozenContext = "t1")
        assertTrue(
            "expected null-observation findings, got:\n" + findings,
            findings.count { it.code == FindingCodes.INVALID_EVIDENCE } >= 6,
        )
    }

    @Test
    fun mutationMissingTreeFailsTheChecker() {
        val root = copyFixture()
        freezeTree(root, "t1")
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c1") { mutable ->
            mutable["result"] = JsonPrimitive("pass")
            mutable["evidence"] = JsonArray(
                listOf(record("D01.1.c1.a1", "EN", expected = declaredAssertionOutcome("D01.1.c1.a1"))), // no tree
            )
        }
        val findings = check(root, frozenContext = "t1")
        assertTrue(
            "expected tree-binding findings, got:\n" + findings,
            findings.any { it.code == FindingCodes.STALE_EVIDENCE || it.code == FindingCodes.INVALID_EVIDENCE },
        )
    }

    @Test
    fun mutationFragmentOutcomeFailsTheChecker() {
        val root = copyFixture()
        freezeTree(root, "t1")
        mutateFamilyCase(root, "d04.json", "D04.5", "D04.5.c3") { mutable ->
            mutable["status"] = JsonPrimitive("grounded")
            mutable["result"] = JsonPrimitive("pass")
            mutable["grounding"] = JsonObject(mapOf(
                "source" to JsonPrimitive("androidTest"),
                "class" to JsonPrimitive("org.readaloud.app.data.local.db.MigrationChainTest"),
                "method" to JsonPrimitive("migratedSchemaServesThePreservationSave"),
            ))
            val parameters = mutable.getValue("parameters").jsonArray
            val declaredOracles = mutableMapOf<String, String>()
            for (el in parameters) {
                val obj = el.jsonObject
                declaredOracles[obj.getValue("id").jsonPrimitive.content] =
                    obj.getValue("expected").jsonArray.first().jsonPrimitive.content
            }
            mutable["requiredAssertions"] = JsonArray(listOf(JsonObject(mapOf(
                "id" to JsonPrimitive("D04.5.c3.a1"),
                "expectedOutcomesByParameter" to JsonObject(declaredOracles.mapValues { JsonPrimitive(it.value) }),
            ))))
            mutable["parameters"] = JsonArray(
                parameters.map { el ->
                    JsonObject(el.jsonObject.toMutableMap().apply { put("result", JsonPrimitive("pass")) })
                }
            )
            mutable["evidence"] = JsonArray(
                parameters.map { el ->
                    val id = el.jsonObject.getValue("id").jsonPrimitive.content
                    val expected =
                        if (id == "unfiltered-run") "primary" else declaredOracles.getValue(id)
                    record("D04.5.c3.a1", "EN", parameterId = id, expected = expected, tree = "t1")
                }
            )
        }
        val findings = check(root, frozenContext = "t1")
        assertTrue(
            "expected fragment-outcome findings, got:\n" + findings,
            findings.any { it.code == FindingCodes.INVALID_EVIDENCE && it.message.contains("unfiltered-run") },
        )
    }

    @Test
    fun mutationUnboundOracleExpectedFailsTheChecker() {
        val root = copyFixture()
        freezeTree(root, "t1")
        val declaredOracles = mutableMapOf<String, String>()
        mutateFamilyCase(root, "d04.json", "D04.5", "D04.5.c3") { mutable ->
            val parameters = mutable.getValue("parameters").jsonArray
            for (el in parameters) {
                val obj = el.jsonObject
                declaredOracles[obj.getValue("id").jsonPrimitive.content] =
                    obj.getValue("expected").jsonArray.first().jsonPrimitive.content
            }
            mutable["status"] = JsonPrimitive("grounded")
            mutable["result"] = JsonPrimitive("pass")
            mutable["requiredAssertions"] = JsonArray(listOf(JsonObject(mapOf(
                "id" to JsonPrimitive("D04.5.c3.a1"),
                "expectedOutcomesByParameter" to JsonObject(declaredOracles.mapValues { JsonPrimitive(it.value) }),
            ))))
            mutable["parameters"] = JsonArray(
                parameters.map { el ->
                    JsonObject(el.jsonObject.toMutableMap().apply { put("result", JsonPrimitive("pass")) })
                }
            )
            val evidence = mutableListOf<kotlinx.serialization.json.JsonElement>()
            for (locale in listOf("EN", "RU")) {
                for (el in parameters) {
                    val id = el.jsonObject.getValue("id").jsonPrimitive.content
                    evidence.add(record("D04.5.c3.a1", locale, parameterId = id, expected = declaredOracles.getValue(id), tree = "t1"))
                }
            }
            mutable["evidence"] = JsonArray(evidence)
        }
        assertClean(check(root, frozenContext = "t1"))
        mutateFamilyCase(root, "d04.json", "D04.5", "D04.5.c3") { mutable ->
            val records = mutable.getValue("evidence").jsonArray.map { el ->
                val obj = el.jsonObject.toMutableMap()
                if (obj.getValue("parameterId").jsonPrimitive.content == "unfiltered-run") {
                    obj["expectedOutcome"] = JsonPrimitive("9h24 library offer stays primary")
                    obj["observedOutcome"] = JsonPrimitive("9h24 library offer stays primary")
                }
                JsonObject(obj)
            }
            mutable["evidence"] = JsonArray(records)
        }
        assertHas(check(root, frozenContext = "t1"), FindingCodes.INVALID_EVIDENCE)
    }

    @Test
    fun mutationSwapMappingsPreservingIdsFailsTheChecker() {
        val root = copyFixture()
        mutateFamily(root, "d01.json", "D01.2") { mutable ->
            val elements = mutable.getValue("elements").jsonArray.map { el ->
                val obj = el.jsonObject.toMutableMap()
                when (obj.getValue("id").jsonPrimitive.content) {
                    "D01.2.e1" -> obj["coveredBy"] = JsonArray(listOf(JsonPrimitive("D01.2.c2")))
                    "D01.2.e3" -> obj["coveredBy"] = JsonArray(listOf(JsonPrimitive("D01.2.c1")))
                }
                JsonObject(obj)
            }
            mutable["elements"] = JsonArray(elements)
            val cases = mutable.getValue("cases").jsonArray.map { el ->
                val obj = el.jsonObject.toMutableMap()
                when (obj.getValue("id").jsonPrimitive.content) {
                    "D01.2.c1" -> obj["elementIds"] = JsonArray(listOf(JsonPrimitive("D01.2.e2"), JsonPrimitive("D01.2.e3")))
                    "D01.2.c2" -> obj["elementIds"] = JsonArray(listOf(JsonPrimitive("D01.2.e1")))
                }
                JsonObject(obj)
            }
            mutable["cases"] = JsonArray(cases)
        }
        assertHas(check(root), FindingCodes.OBLIGATION_MAPPING)
    }

    @Test
    fun mutationQualifiedAndMultilineIgnoreFailsGrounding() {
        // Review finding 6: a fully qualified @org.junit.Ignore and a
        // multiline @Ignore(...) are both valid ignored tests and must stop
        // grounding.
        val source = File("src/test/java/org/readaloud/app/testing/discoverye2e/DiscoveryInventoryCheckerTest.kt")

        val qualified = source.readText().replace(
            "    @Test\n    fun mutationMissingMappingFailsTheChecker",
            "    @org.junit.Ignore(\"disabled\")\n    @Test\n    fun mutationMissingMappingFailsTheChecker",
        )
        assertTrue("qualified mutation did not apply", qualified != source.readText())
        val (qRoot, qModule) = sandboxWith(qualified)
        val qFindings = check(qRoot, moduleDir = qModule, androidTestRoot = File(qModule, "src/androidTest/java"), jvmTestRoot = File(qModule, "src/test/java"))
        assertHasAt(qFindings, FindingCodes.STALE_GROUNDING, "D01.5.c1")

        val multiline = source.readText().replace(
            "    @Test\n    fun mutationMissingMappingFailsTheChecker",
            "    @Ignore(\n        \"flaky on this device\"\n    )\n\n    // re-enable later\n    @Test\n    fun mutationMissingMappingFailsTheChecker",
        )
        assertTrue("multiline mutation did not apply", multiline != source.readText())
        val (mRoot, mModule) = sandboxWith(multiline)
        val mFindings = check(mRoot, moduleDir = mModule, androidTestRoot = File(mModule, "src/androidTest/java"), jvmTestRoot = File(mModule, "src/test/java"))
        assertHasAt(mFindings, FindingCodes.STALE_GROUNDING, "D01.5.c1")

        val (cleanRoot, cleanModule) = sandboxWith(source.readText())
        val cleanFindings = check(cleanRoot, moduleDir = cleanModule, androidTestRoot = File(cleanModule, "src/androidTest/java"), jvmTestRoot = File(cleanModule, "src/test/java"))
        assertTrue(
            "clean sandbox unexpectedly failed the D01.5.c1 grounding:\n" +
                cleanFindings.filter { it.location.startsWith("D01.5.c1") },
            cleanFindings.none {
                it.location.startsWith("D01.5.c1") &&
                    it.code in listOf(FindingCodes.STALE_GROUNDING, FindingCodes.UNRESOLVED_GROUNDING)
            },
        )
    }

    @Test
    fun mutationDuplicateIdFailsTheChecker() {
        val root = copyFixture()
        mutateFile(root, "families/d02.json") { doc ->
            val families = doc.getValue("families").jsonArray.map { famEl ->
                val fam = famEl.jsonObject
                if (fam.getValue("id").jsonPrimitive.content != "D02.1") famEl else {
                    val cases = fam.getValue("cases").jsonArray
                    val duplicate = JsonObject(cases.first().jsonObject.toMutableMap())
                    fam.toMutableMap().apply { put("cases", JsonArray(cases + duplicate)) }.let(::JsonObject)
                }
            }
            JsonObject(doc.toMutableMap().apply { put("families", JsonArray(families)) })
        }
        assertHas(check(root), FindingCodes.DUPLICATE_ID)
    }

    @Test
    fun mutationMissingVariantFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyCase(root, "d03.json", "D03.3", "D03.3.c1") { mutable ->
            val parameters = mutable.getValue("parameters").jsonArray.filterNot {
                it.jsonObject.getValue("id").jsonPrimitive.content == "cast"
            }
            mutable["parameters"] = JsonArray(parameters)
        }
        assertHas(check(root), FindingCodes.MISSING_VARIANT)
    }

    @Test
    fun mutationIgnoredOnlyResultFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c10") { mutable ->
            mutable["result"] = JsonPrimitive("skipped")
        }
        assertHas(check(root), FindingCodes.IGNORED_RESULT)
    }

    @Test
    fun mutationUnresolvedGroundingFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c1") { mutable ->
            val grounding = mutable.getValue("grounding").jsonObject.toMutableMap()
            grounding["method"] = JsonPrimitive("aMethodThatNeverExisted")
            mutable["grounding"] = JsonObject(grounding)
        }
        assertHas(check(root), FindingCodes.UNRESOLVED_GROUNDING)
    }

    @Test
    fun mutationIgnoredAnnotationFailsGrounding() {
        // Review finding 6: an ALIASED JUnit Ignore must fail grounding.
        val source = File("src/test/java/org/readaloud/app/testing/discoverye2e/DiscoveryInventoryCheckerTest.kt")
        val aliased = source.readText()
            .replace(
                "import org.junit.rules.TemporaryFolder",
                "import org.junit.Ignore as Disabled\nimport org.junit.rules.TemporaryFolder",
            )
            .replace(
                "    @Test\n    fun mutationMissingMappingFailsTheChecker",
                "    @Disabled(\"alias ignored\")\n    @Test\n    fun mutationMissingMappingFailsTheChecker",
            )
        assertTrue("alias mutation did not apply", aliased != source.readText())
        val (aRoot, aModule) = sandboxWith(aliased)
        val aFindings = check(aRoot, moduleDir = aModule, androidTestRoot = File(aModule, "src/androidTest/java"), jvmTestRoot = File(aModule, "src/test/java"))
        assertHasAt(aFindings, FindingCodes.STALE_GROUNDING, "D01.5.c1")

        val (cleanRoot, cleanModule) = sandboxWith(source.readText())
        val cleanFindings = check(cleanRoot, moduleDir = cleanModule, androidTestRoot = File(cleanModule, "src/androidTest/java"), jvmTestRoot = File(cleanModule, "src/test/java"))
        assertTrue(
            "clean sandbox unexpectedly failed the D01.5.c1 grounding:\n" +
                cleanFindings.filter { it.location.startsWith("D01.5.c1") },
            cleanFindings.none {
                it.location.startsWith("D01.5.c1") &&
                    it.code in listOf(FindingCodes.STALE_GROUNDING, FindingCodes.UNRESOLVED_GROUNDING)
            },
        )
    }

    @Test
    fun mutationIgnoreAboveTriviaFailsGrounding() {
        // Review finding 6: @Ignore separated from @Test by a blank line and
        // a comment is still valid Kotlin and must stop the grounding.
        val source = File("src/test/java/org/readaloud/app/testing/discoverye2e/DiscoveryInventoryCheckerTest.kt")
        val mutated = source.readText().replace(
            "    @Test\n    fun mutationMissingMappingFailsTheChecker",
            "    @Ignore(\"disabled\")\n\n    // re-enable later\n    @Test\n    fun mutationMissingMappingFailsTheChecker",
        )
        assertTrue("trivia mutation did not apply", mutated != source.readText())
        val (mRoot, mModule) = sandboxWith(mutated)
        val mFindings = check(mRoot, moduleDir = mModule, androidTestRoot = File(mModule, "src/androidTest/java"), jvmTestRoot = File(mModule, "src/test/java"))
        assertHasAt(mFindings, FindingCodes.STALE_GROUNDING, "D01.5.c1")

        val (cleanRoot, cleanModule) = sandboxWith(source.readText())
        val cleanFindings = check(cleanRoot, moduleDir = cleanModule, androidTestRoot = File(cleanModule, "src/androidTest/java"), jvmTestRoot = File(cleanModule, "src/test/java"))
        assertTrue(
            "clean sandbox unexpectedly failed the D01.5.c1 grounding:\n" +
                cleanFindings.filter { it.location.startsWith("D01.5.c1") },
            cleanFindings.none {
                it.location.startsWith("D01.5.c1") &&
                    it.code in listOf(FindingCodes.STALE_GROUNDING, FindingCodes.UNRESOLVED_GROUNDING)
            },
        )
    }

    @Test
    fun mutationCommentedAndAliasIgnoreFailsGrounding() {
        // Review finding 6: an ALIASED JUnit Ignore must fail grounding.
        val source = File("src/test/java/org/readaloud/app/testing/discoverye2e/DiscoveryInventoryCheckerTest.kt")
        val aliased = source.readText()
            .replace(
                "import org.junit.rules.TemporaryFolder",
                "import org.junit.Ignore as Disabled\nimport org.junit.rules.TemporaryFolder",
            )
            .replace(
                "    @Test\n    fun mutationMissingMappingFailsTheChecker",
                "    @Disabled(\"alias ignored\")\n    @Test\n    fun mutationMissingMappingFailsTheChecker",
            )
        assertTrue("alias mutation did not apply", aliased != source.readText())
        val (aRoot, aModule) = sandboxWith(aliased)
        val aFindings = check(aRoot, moduleDir = aModule, androidTestRoot = File(aModule, "src/androidTest/java"), jvmTestRoot = File(aModule, "src/test/java"))
        assertHasAt(aFindings, FindingCodes.STALE_GROUNDING, "D01.5.c1")

        val (cleanRoot, cleanModule) = sandboxWith(source.readText())
        val cleanFindings = check(cleanRoot, moduleDir = cleanModule, androidTestRoot = File(cleanModule, "src/androidTest/java"), jvmTestRoot = File(cleanModule, "src/test/java"))
        assertTrue(
            "clean sandbox unexpectedly failed the D01.5.c1 grounding:\n" +
                cleanFindings.filter { it.location.startsWith("D01.5.c1") },
            cleanFindings.none {
                it.location.startsWith("D01.5.c1") &&
                    it.code in listOf(FindingCodes.STALE_GROUNDING, FindingCodes.UNRESOLVED_GROUNDING)
            },
        )
    }

    @Test
    fun mutationStaleEvidenceFailsTheChecker() {
        val root = copyFixture()
        freezeTree(root, "t1")
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c1") { mutable ->
            mutable["evidence"] = JsonArray(
                listOf(record("D01.1.c1.a1", "EN", expected = declaredAssertionOutcome("D01.1.c1.a1"), tree = "t1")),
            )
        }
        assertClean(check(root, frozenContext = "t1"))
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c1") { mutable ->
            val records = mutable.getValue("evidence").jsonArray.map { el ->
                JsonObject(el.jsonObject.toMutableMap().apply { put("tree", JsonPrimitive("deadbeef")) })
            }
            mutable["evidence"] = JsonArray(records)
        }
        assertHas(check(root, frozenContext = "t1"), FindingCodes.STALE_EVIDENCE)
    }

    @Test
    fun mutationUnresolvedMockFailsTheChecker() {
        val root = copyFixture()
        mutateFile(root, "walkthrough-manifest.json") { doc ->
            val mocks = doc.getValue("mockActions").jsonArray +
                JsonObject(mapOf("id" to JsonPrimitive("unmappedPrototypeAction")))
            JsonObject(doc.toMutableMap().apply { put("mockActions", JsonArray(mocks)) })
        }
        assertHas(check(root), FindingCodes.UNRESOLVED_MOCK)
    }

    @Test
    fun mutationOrphanCaseFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyCase(root, "d02.json", "D02.1", "D02.1.c1") { mutable -> mutable.remove("elementIds") }
        assertHas(check(root), FindingCodes.ORPHAN_CASE)
    }

    @Test
    fun mutationReciprocalMappingFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyCase(root, "d01.json", "D01.5", "D01.5.c1") { mutable -> mutable.remove("elementIds") }
        assertHas(check(root), FindingCodes.RECIPROCAL_MAPPING)
    }

    @Test
    fun mutationDeleteElementAndSoleCaseFailsTheChecker() {
        val root = copyFixture()
        mutateFamily(root, "d01.json", "D01.2") { mutable ->
            mutable["elements"] = JsonArray(
                mutable.getValue("elements").jsonArray.filterNot {
                    it.jsonObject.getValue("id").jsonPrimitive.content == "D01.2.e3"
                }
            )
            mutable["cases"] = JsonArray(
                mutable.getValue("cases").jsonArray.filterNot {
                    it.jsonObject.getValue("id").jsonPrimitive.content == "D01.2.c2"
                }
            )
        }
        val findings = check(root)
        val found = codes(findings)
        assertTrue(
            "expected element+case obligation findings, got:\n" + findings,
            FindingCodes.OBLIGATION_ELEMENT in found && FindingCodes.OBLIGATION_CASE in found,
        )
    }

    @Test
    fun mutationDeleteCompleteMappingFailsTheChecker() {
        val root = copyFixture()
        mutateFamily(root, "d05.json", "D05.3") { mutable ->
            mutable.remove("expands")
            val cases = mutable.getValue("cases").jsonArray.map { el ->
                val obj = el.jsonObject
                if (obj.getValue("id").jsonPrimitive.content != "D05.3.c1") el else {
                    JsonObject(obj.toMutableMap().apply { put("parameters", JsonArray(emptyList())) })
                }
            }
            mutable["cases"] = JsonArray(cases)
        }
        val findings = check(root)
        val found = codes(findings)
        assertTrue(
            "expected obligation findings, got:\n" + findings,
            FindingCodes.OBLIGATION_MISMATCH in found && FindingCodes.OBLIGATION_CARTESIAN in found,
        )
    }

    @Test
    fun mutationDeleteRequiredParameterFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c3") { mutable ->
            val parameters = mutable.getValue("parameters").jsonArray.filterNot {
                it.jsonObject.getValue("id").jsonPrimitive.content == "fromVersion2"
            }
            mutable["parameters"] = JsonArray(parameters)
        }
        assertHas(check(root), FindingCodes.OBLIGATION_VARIANT)
    }

    @Test
    fun mutationTestReferenceSwapFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyCase(root, "d01.json", "D01.2", "D01.2.c1") { mutable ->
            val grounding = mutable.getValue("grounding").jsonObject.toMutableMap()
            grounding["method"] = JsonPrimitive("settingsOpensAndBackReturns")
            mutable["grounding"] = JsonObject(grounding)
        }
        mutateFamilyCase(root, "d01.json", "D01.2", "D01.2.c2") { mutable ->
            val grounding = mutable.getValue("grounding").jsonObject.toMutableMap()
            grounding["method"] = JsonPrimitive("bottomNavSwitchesToSearchAndLibrary")
            mutable["grounding"] = JsonObject(grounding)
        }
        assertHasAt(check(root), FindingCodes.OBLIGATION_MAPPING, "D01.2/D01.2.e3->D01.2.c2")
    }

    @Test
    fun mutationMappingOutcomeDriftFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyCase(root, "d01.json", "D01.2", "D01.2.c2") { mutable ->
            mutable["title"] = JsonPrimitive("Something else entirely")
        }
        val findings = check(root)
        assertTrue(
            "expected mapping drift findings, got:\n" + findings,
            findings.any { it.code == FindingCodes.OBLIGATION_MAPPING && it.message.contains("identity drift") },
        )
    }

    @Test
    fun mutationWrongAssertionOutcomeFailsTheChecker() {
        val root = copyFixture()
        assertClean(check(root, frozenContext = "t1"))
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c1") { mutable ->
            mutable["result"] = JsonPrimitive("pass")
            val a1 = declaredAssertionOutcome("D01.1.c1.a1")
            mutable["evidence"] = JsonArray(
                listOf(
                    record("D01.1.c1.a1", "EN", expected = a1, tree = "t1"),
                    record("D01.1.c1.a2", "EN", expected = a1, tree = "t1"), // wrong: borrows a1's outcome
                )
            )
        }
        val findings = check(root, frozenContext = "t1")
        assertTrue(
            "expected wrong-assertion findings, got:\n" + findings,
            findings.any { it.code == FindingCodes.INVALID_EVIDENCE && it.message.contains("D01.1.c1.a2") },
        )
    }

    @Test
    fun mutationFrozenContextSwapFailsTheChecker() {
        val root = copyFixture()
        // Review finding 1: tampering the INVENTORY digest and the evidence
        // tree together must not pass — the trusted context is the CALLER's.
        mutateFile(root, "inventory.json") { doc ->
            val meta = doc.getValue("meta").jsonObject.toMutableMap()
            val tree = meta.getValue("candidateTree").jsonObject.toMutableMap()
            tree["digest"] = JsonPrimitive("attacker-chosen")
            meta["candidateTree"] = JsonObject(tree)
            JsonObject(doc.toMutableMap().apply { put("meta", JsonObject(meta)) })
        }
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c1") { mutable ->
            mutable["result"] = JsonPrimitive("pass")
            mutable["evidence"] = JsonArray(
                listOf(
                    record("D01.1.c1.a1", "EN", expected = declaredAssertionOutcome("D01.1.c1.a1"), tree = "attacker-chosen"),
                    record("D01.1.c1.a2", "EN", expected = declaredAssertionOutcome("D01.1.c1.a2"), tree = "attacker-chosen"),
                )
            )
        }
        val findings = check(root, frozenContext = "real-frozen-digest")
        assertTrue(
            "expected stale-evidence findings against the real frozen context, got:\n" + findings,
            findings.all { it.code == FindingCodes.STALE_EVIDENCE && it.location.startsWith("D01.1.c1") },
        )
    }

    @Test
    fun mutationMockRemapFailsTheChecker() {
        val root = copyFixture()
        mutateFamily(root, "d04.json", "D04.3") { mutable ->
            val resolutions = mutable.getValue("mockResolutions").jsonArray.map { el ->
                val obj = el.jsonObject.toMutableMap()
                if (obj.getValue("mock").jsonPrimitive.content == "demo:book-listing-audible") {
                    obj["caseId"] = JsonPrimitive("D12.4.c1")
                    obj.remove("parameter")
                }
                JsonObject(obj)
            }
            mutable["mockResolutions"] = JsonArray(resolutions)
        }
        val findings = check(root)
        assertTrue(
            "expected mock slot mismatch, got:\n" + findings,
            findings.any { it.code == FindingCodes.MOCK_SLOT_MISMATCH && it.message.contains("demo:book-listing-audible") },
        )
    }

    @Test
    fun mutationAssertionDeletionFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c1") { mutable ->
            mutable["result"] = JsonPrimitive("pass")
            mutable["evidence"] = JsonArray(
                listOf(
                    record("D01.1.c1.a1", "EN", expected = declaredAssertionOutcome("D01.1.c1.a1"), tree = "t1"),
                    record("D01.1.c1.a2", "EN", expected = declaredAssertionOutcome("D01.1.c1.a2"), tree = "t1"),
                )
            )
        }
        assertClean(check(root, frozenContext = "t1"))
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c1") { mutable ->
            mutable["requiredAssertions"] = JsonArray(listOf(JsonObject(mapOf(
                "id" to JsonPrimitive("D01.1.c1.a1"),
                "expectedOutcome" to JsonPrimitive(declaredAssertionOutcome("D01.1.c1.a1")),
            ))))
            mutable["evidence"] = JsonArray(
                listOf(record("D01.1.c1.a1", "EN", expected = declaredAssertionOutcome("D01.1.c1.a1"), tree = "t1")),
            )
        }
        val findings = check(root, frozenContext = "t1")
        assertTrue(
            "expected assertion-pin findings, got:\n" + findings,
            findings.any { it.code == FindingCodes.OBLIGATION_ASSERTION && it.message.contains("D01.1.c1.a2") },
        )
    }

    @Test
    fun mutationSharedArtifactSubstituteFailsTheChecker() {
        val root = copyFixture()
        // Red: the inventory pin AND every evidence record are substituted
        // with the same fake digest — the CALLER-approved digest still
        // rejects the substitution.
        mutateFile(root, "inventory.json") { doc ->
            val meta = doc.getValue("meta").jsonObject.toMutableMap()
            val predecessors = meta.getValue("predecessors").jsonArray.map { el ->
                JsonObject(el.jsonObject.toMutableMap().apply {
                    put("apkSha256", JsonPrimitive("substitute-digest"))
                })
            }
            meta["predecessors"] = JsonArray(predecessors)
            JsonObject(doc.toMutableMap().apply { put("meta", JsonObject(meta)) })
        }
        makeSyntheticSharedExecutionGreen(root, evidenceArtifact = "substitute-digest")
        val findings = check(root, frozenContext = "t1", approvedArtifact = pinnedArtifactDigest())
        assertTrue(
            "expected substituted-artifact findings, got:\n" + findings,
            findings.any { it.code == FindingCodes.UNSHARED_EXECUTION },
        )
    }

    /**
     * D01.4.c2 must stay FULLY open until externally trusted signed
     * execution evidence exists (census mustStayOpen) — so the shared-run
     * execution-identity machinery is validated on a SYNTHETIC sandbox
     * binding (obligations.sharedRun re-bound to grounded D01.2.c1 inside
     * the sandbox copy only). The shipped D01.4.c2 binding is never
     * weakened: a separate test asserts it stays strictly open.
     */
    private fun makeSyntheticSharedExecutionGreen(
        root: File,
        evidenceArtifact: String? = pinnedArtifactDigest(),
        mutate: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit = {},
    ) {
        mutateFile(root, "obligations.json") { doc ->
            val families = doc.getValue("families").jsonObject.toMutableMap()
            val d12 = families.getValue("D01.2").jsonObject.toMutableMap()
            d12["sharedRun"] = JsonObject(mapOf(
                "D01.2.c1" to JsonArray(listOf(
                    JsonPrimitive("shared-artifact"), JsonPrimitive("label:0.8.3"), JsonPrimitive("label:current-build"),
                )),
            ))
            families["D01.2"] = JsonObject(d12)
            JsonObject(doc.toMutableMap().apply { put("families", JsonObject(families)) })
        }
        mutateFamilyCase(root, "d01.json", "D01.2", "D01.2.c1") { mutable ->
            val trusted = declaredAssertionOutcome("D01.2.c1.a1")
            val existing = mutable.getValue("parameters").jsonArray
            val slots = listOf("shared-artifact", "label:0.8.3", "label:current-build")
            mutable["parameters"] = JsonArray(existing + slots.map { id ->
                JsonObject(mapOf("id" to JsonPrimitive(id), "result" to JsonPrimitive("pass")))
            })
            val evidence = mutableListOf<kotlinx.serialization.json.JsonElement>()
            for (locale in listOf("EN")) {
                for (id in slots) {
                    evidence.add(
                        record("D01.2.c1.a1", locale, parameterId = id, expected = trusted, tree = "t1", run = "run-A", device = "device-X", predecessorArtifact = evidenceArtifact)
                    )
                }
            }
            mutable["evidence"] = JsonArray(evidence)
            mutate(mutable)
        }
    }

    @Test
    fun mutationSharedExecutionTupleCollisionFailsTheChecker() {
        val root = copyFixture()
        makeSyntheticSharedExecutionGreen(root)
        assertClean(check(root, frozenContext = "t1", approvedArtifact = pinnedArtifactDigest()))
        makeSyntheticSharedExecutionGreen(root) { mutable ->
            val records = mutable.getValue("evidence").jsonArray.map { el ->
                val obj = el.jsonObject.toMutableMap()
                when (obj.getValue("parameterId").jsonPrimitive.content) {
                    "shared-artifact" -> { obj["run"] = JsonPrimitive("r@other"); obj["device"] = JsonPrimitive("device-X") }
                    "label:0.8.3" -> { obj["run"] = JsonPrimitive("r"); obj["device"] = JsonPrimitive("other@device-X") }
                }
                JsonObject(obj)
            }
            mutable["evidence"] = JsonArray(records)
        }
        val findings = check(root, frozenContext = "t1", approvedArtifact = pinnedArtifactDigest())
        assertTrue(
            "expected tuple-collision findings, got:\n" + findings,
            findings.any { it.code == FindingCodes.UNSHARED_EXECUTION },
        )
    }

    @Test
    fun mutationSharedExecutionDeviceMismatchFailsTheChecker() {
        val root = copyFixture()
        makeSyntheticSharedExecutionGreen(root)
        assertClean(check(root, frozenContext = "t1", approvedArtifact = pinnedArtifactDigest()))
        makeSyntheticSharedExecutionGreen(root) { mutable ->
            val records = mutable.getValue("evidence").jsonArray.map { el ->
                val obj = el.jsonObject.toMutableMap()
                if (obj.getValue("parameterId").jsonPrimitive.content != "shared-artifact") {
                    obj["device"] = JsonPrimitive("device-Y")
                }
                JsonObject(obj)
            }
            mutable["evidence"] = JsonArray(records)
        }
        val findings = check(root, frozenContext = "t1", approvedArtifact = pinnedArtifactDigest())
        assertTrue(
            "expected unshared-execution findings, got:\n" + findings,
            findings.any { it.code == FindingCodes.UNSHARED_EXECUTION },
        )
    }

    @Test
    fun mutationSharedArtifactRunMismatchFailsTheChecker() {
        val root = copyFixture()
        makeSyntheticSharedExecutionGreen(root)
        assertClean(check(root, frozenContext = "t1", approvedArtifact = pinnedArtifactDigest()))
        makeSyntheticSharedExecutionGreen(root) { mutable ->
            val records = mutable.getValue("evidence").jsonArray.map { el ->
                val obj = el.jsonObject.toMutableMap()
                if (obj.getValue("parameterId").jsonPrimitive.content == "shared-artifact") {
                    obj["run"] = JsonPrimitive("run-C")
                }
                JsonObject(obj)
            }
            mutable["evidence"] = JsonArray(records)
        }
        val findings = check(root, frozenContext = "t1", approvedArtifact = pinnedArtifactDigest())
        assertTrue(
            "expected unshared-execution findings, got:\n" + findings,
            findings.any { it.code == FindingCodes.UNSHARED_EXECUTION },
        )
    }

    @Test
    fun mutationMockOccurrenceDeletionFailsTheChecker() {
        val root = copyFixture()
        // Red: deleting the generated volume-Listen occurrence from BOTH the
        // manifest and the resolutions must not orphan the census binding.
        mutateFile(root, "walkthrough-manifest.json") { doc ->
            val actions = doc.getValue("mockActions").jsonArray.filterNot {
                it.jsonObject.getValue("id").jsonPrimitive.content == "demo:volume-listen"
            }
            JsonObject(doc.toMutableMap().apply { put("mockActions", JsonArray(actions)) })
        }
        mutateFamily(root, "d04.json", "D04.3") { mutable ->
            mutable["mockResolutions"] = JsonArray(
                mutable.getValue("mockResolutions").jsonArray.filterNot {
                    it.jsonObject.getValue("mock").jsonPrimitive.content == "demo:volume-listen"
                }
            )
        }
        assertHasAt(check(root), FindingCodes.MISSING_MOCK_OCCURRENCE, "demo:volume-listen")
    }

    @Test
    fun mutationParameterGroundingSwapFailsTheChecker() {
        val root = copyFixture()
        // Red: swapping the two parameter groundings of D01.1.c7 exchanges
        // which runnable test proves which slot.
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c7") { mutable ->
            val parameters = mutable.getValue("parameters").jsonArray.map { el ->
                val obj = el.jsonObject.toMutableMap()
                val id = obj.getValue("id").jsonPrimitive.content
                if (id == "noClientCarriesAbsAuthExceptAbs") {
                    obj["grounding"] = JsonObject(mapOf(
                        "source" to JsonPrimitive("androidTest"),
                        "class" to JsonPrimitive("org.readaloud.app.data.remote.abs.AbsModuleTest"),
                        "method" to JsonPrimitive("downloadClientCarriesOnlyTheUserAgent"),
                    ))
                }
                if (id == "downloadClientCarriesOnlyTheUserAgent") {
                    obj["grounding"] = JsonObject(mapOf(
                        "source" to JsonPrimitive("androidTest"),
                        "class" to JsonPrimitive("org.readaloud.app.data.remote.abs.AbsModuleTest"),
                        "method" to JsonPrimitive("noClientCarriesAbsAuthExceptAbs"),
                    ))
                }
                JsonObject(obj)
            }
            mutable["parameters"] = JsonArray(parameters)
        }
        val findings = check(root)
        assertTrue(
            "expected parameter-grounding findings, got:\n" + findings,
            findings.count { it.code == FindingCodes.OBLIGATION_GROUNDING } >= 2,
        )
    }

    @Test
    fun mutationParameterOracleOverrideFailsTheChecker() {
        val root = copyFixture()
        // Review finding 1: the schema is CLOSED — a parameter map cannot be
        // bolted onto a scalar-pinned assertion to override its outcome.
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c7") { mutable ->
            val assertions = mutable.getValue("requiredAssertions").jsonArray.map { a ->
                val obj = a.jsonObject.toMutableMap()
                if (obj.getValue("id").jsonPrimitive.content == "D01.1.c7.a2") {
                    obj["expectedOutcomesByParameter"] = JsonObject(mapOf(
                        "downloadClientCarriesOnlyTheUserAgent" to
                            JsonPrimitive("session credentials never attach to another host's client")
                    ))
                }
                JsonObject(obj)
            }
            mutable["requiredAssertions"] = JsonArray(assertions)
            mutable["status"] = JsonPrimitive("grounded")
            mutable["result"] = JsonPrimitive("pass")
            val a1Outcome = declaredAssertionOutcome("D01.1.c7.a1")
            val evidence = mutableListOf<kotlinx.serialization.json.JsonElement>()
            for (a in mutable.getValue("requiredAssertions").jsonArray) {
                val assertionId = a.jsonObject.getValue("id").jsonPrimitive.content
                val parameterId = a.jsonObject.getValue("parameter").jsonPrimitive.content
                evidence.add(record(assertionId, "EN", parameterId = parameterId, expected = a1Outcome, tree = "t1"))
            }
            mutable["evidence"] = JsonArray(evidence)
        }
        val findings = check(root, frozenContext = "t1")
        assertTrue(
            "expected mutual-exclusivity findings, got:\n" + findings,
            findings.any { it.code == FindingCodes.INVALID_ASSERTION_ID && it.message.contains("mutually exclusive") },
        )
        assertHasAt(findings, FindingCodes.OBLIGATION_ASSERTION, "D01.1/D01.1.c7/D01.1.c7.a2")
    }

    @Test
    fun mutationParameterOutcomeReuseFailsTheChecker() {
        val root = copyFixture()
        // Red: the download-client slot "passes" on the credential-isolation
        // outcome, leaving the user-agent check unproved.
        mutateFamilyCase(root, "d01.json", "D01.1", "D01.1.c7") { mutable ->
            mutable["status"] = JsonPrimitive("grounded")
            mutable["result"] = JsonPrimitive("pass")
            val a1Outcome = declaredAssertionOutcome("D01.1.c7.a1")
            val evidence = mutableListOf<kotlinx.serialization.json.JsonElement>()
            for (a in mutable.getValue("requiredAssertions").jsonArray) {
                val assertionId = a.jsonObject.getValue("id").jsonPrimitive.content
                val parameterId = a.jsonObject.getValue("parameter").jsonPrimitive.content
                evidence.add(record(assertionId, "EN", parameterId = parameterId, expected = a1Outcome, tree = "t1"))
            }
            mutable["evidence"] = JsonArray(evidence)
        }
        val findings = check(root, frozenContext = "t1")
        assertTrue(
            "expected reused-outcome findings, got:\n" + findings,
            findings.any { it.code == FindingCodes.INVALID_EVIDENCE && it.message.contains("D01.1.c7.a2") },
        )
    }

    @Test
    fun mutationSameLineAndForeignClassIgnoreFailsGrounding() {
        // Review finding 5: a same-line `@Test @Ignore` and a method owned by
        // a foreign (ignored) class must both fail grounding.
        val source = File("src/test/java/org/readaloud/app/testing/discoverye2e/DiscoveryInventoryCheckerTest.kt")

        val sameLine = source.readText().replace(
            "    @Test\n    fun mutationMissingMappingFailsTheChecker",
            "    @Test @Ignore(\"same line\")\n    fun mutationMissingMappingFailsTheChecker",
        )
        assertTrue("same-line mutation did not apply", sameLine != source.readText())
        val (sRoot, sModule) = sandboxWith(sameLine)
        val sFindings = check(sRoot, moduleDir = sModule, androidTestRoot = File(sModule, "src/androidTest/java"), jvmTestRoot = File(sModule, "src/test/java"))
        assertHasAt(sFindings, FindingCodes.STALE_GROUNDING, "D01.5.c1")

        val foreign = source.readText().replace(
            "class DiscoveryInventoryCheckerTest {",
            "@org.junit.Ignore(\"ignored owner\")\n" +
                "class IgnoredOwner {\n" +
                "    @Test\n" +
                "    fun mutationMissingMappingFailsTheChecker() { }\n" +
                "}\n\n" +
                "class DiscoveryInventoryCheckerTest {",
        )
        assertTrue("foreign-class mutation did not apply", foreign != source.readText())
        val (fRoot, fModule) = sandboxWith(foreign)
        val fFindings = check(fRoot, moduleDir = fModule, androidTestRoot = File(fModule, "src/androidTest/java"), jvmTestRoot = File(fModule, "src/test/java"))
        assertHasAt(fFindings, FindingCodes.STALE_GROUNDING, "D01.5.c1")

        val (cleanRoot, cleanModule) = sandboxWith(source.readText())
        val cleanFindings = check(cleanRoot, moduleDir = cleanModule, androidTestRoot = File(cleanModule, "src/androidTest/java"), jvmTestRoot = File(cleanModule, "src/test/java"))
        assertTrue(
            "clean sandbox unexpectedly failed the D01.5.c1 grounding:\n" +
                cleanFindings.filter { it.location.startsWith("D01.5.c1") },
            cleanFindings.none {
                it.location.startsWith("D01.5.c1") &&
                    it.code in listOf(FindingCodes.STALE_GROUNDING, FindingCodes.UNRESOLVED_GROUNDING)
            },
        )
    }


    @Test
    fun mutationTopLevelAndTestOnlyFailsGrounding() {
        // Review finding 5: a top-level copy of the grounded method (outside
        // the class body) and a locally declared @TestOnly look-alike must
        // both fail grounding.
        val source = File("src/test/java/org/readaloud/app/testing/discoverye2e/DiscoveryInventoryCheckerTest.kt")

        val topLevel = source.readText().replace(
            "    @Test\n    fun mutationMissingMappingFailsTheChecker() {",
            "}\n\n    @Test\n    fun mutationMissingMappingFailsTheChecker() {",
        )
        assertTrue("top-level mutation did not apply", topLevel != source.readText())
        val (tRoot, tModule) = sandboxWith(topLevel)
        val tFindings = check(tRoot, moduleDir = tModule, androidTestRoot = File(tModule, "src/androidTest/java"), jvmTestRoot = File(tModule, "src/test/java"))
        assertHasAt(tFindings, FindingCodes.STALE_GROUNDING, "D01.5.c1")

        val testOnly = source.readText().replace(
            "    @Test\n    fun mutationMissingMappingFailsTheChecker",
            "    @TestOnly\n    fun mutationMissingMappingFailsTheChecker",
        )
        assertTrue("TestOnly mutation did not apply", testOnly != source.readText())
        val (oRoot, oModule) = sandboxWith(testOnly)
        val oFindings = check(oRoot, moduleDir = oModule, androidTestRoot = File(oModule, "src/androidTest/java"), jvmTestRoot = File(oModule, "src/test/java"))
        assertHasAt(oFindings, FindingCodes.STALE_GROUNDING, "D01.5.c1")

        val (cleanRoot, cleanModule) = sandboxWith(source.readText())
        val cleanFindings = check(cleanRoot, moduleDir = cleanModule, androidTestRoot = File(cleanModule, "src/androidTest/java"), jvmTestRoot = File(cleanModule, "src/test/java"))
        assertTrue(
            "clean sandbox unexpectedly failed the D01.5.c1 grounding:\n" +
                cleanFindings.filter { it.location.startsWith("D01.5.c1") },
            cleanFindings.none {
                it.location.startsWith("D01.5.c1") &&
                    it.code in listOf(FindingCodes.STALE_GROUNDING, FindingCodes.UNRESOLVED_GROUNDING)
            },
        )
    }

    @Test
    fun mutationLineageOnlyUpgradeFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyCase(root, "d01.json", "D01.4", "D01.4.c2") { mutable ->
            mutable["status"] = JsonPrimitive("grounded")
            mutable["result"] = JsonPrimitive("pass")
            mutable["grounding"] = JsonObject(mapOf(
                "source" to JsonPrimitive("androidTest"),
                "class" to JsonPrimitive("org.readaloud.app.data.local.db.MigrationChainTest"),
                "method" to JsonPrimitive("migratedSchemaServesThePreservationSave"),
            ))
            mutable["requiredAssertions"] = JsonArray(listOf(JsonObject(mapOf(
                "id" to JsonPrimitive("D01.4.c2.a1"),
                "expectedOutcome" to JsonPrimitive("matching package and signing lineage"),
            ))))
            val parameterIds = mutable.getValue("parameters").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
            mutable["parameters"] = JsonArray(
                mutable.getValue("parameters").jsonArray.map { el ->
                    JsonObject(el.jsonObject.toMutableMap().apply { put("result", JsonPrimitive("pass")) })
                }
            )
            val evidence = mutableListOf<kotlinx.serialization.json.JsonElement>()
            for (locale in listOf("EN", "RU")) {
                for (id in parameterIds) {
                    evidence.add(record("D01.4.c2.a1", locale, parameterId = id, tree = "t1", expected = "matching package and signing lineage"))
                }
            }
            mutable["evidence"] = JsonArray(evidence)
        }
        val unapproved = check(root)
        assertTrue(
            "expected stay-open findings, got:\n" + unapproved,
            unapproved.any { it.code == FindingCodes.CASE_MUST_STAY_OPEN && it.location == "D01.4.c2" },
        )
        val approved = check(root, approvedArtifact = pinnedArtifactDigest(), frozenContext = "t1")
        for (retention in listOf("D01.4.c2.a2", "D01.4.c2.a3", "D01.4.c2.a4")) {
            assertHasAt(approved, FindingCodes.OBLIGATION_ASSERTION, "D01.4/D01.4.c2/$retention")
        }
    }

    @Test
    fun mutationFakeTestAnnotationFailsGrounding() {
        // Review finding 3: a same-package fake `annotation class Test`
        // without the JUnit import must not resolve as runnable.
        val source = File("src/androidTest/java/org/readaloud/app/data/remote/abs/AbsModuleTest.kt")
        val mutated = source.readText()
            .replace("import org.junit.Test\n", "")
            .replace("class AbsModuleTest {", "annotation class Test\n\nclass AbsModuleTest {")
        assertTrue("fake-annotation mutation did not apply", mutated != source.readText())
        val (mRoot, mModule) = sandboxWithAbs(mutated)
        val findings = check(mRoot, moduleDir = mModule, androidTestRoot = File(mModule, "src/androidTest/java"), jvmTestRoot = File(mModule, "src/test/java"))
        assertHasAt(findings, FindingCodes.STALE_GROUNDING, "D01.1.c7")

        val (cRoot, cModule) = sandboxWithAbs(source.readText())
        val clean = check(cRoot, moduleDir = cModule, androidTestRoot = File(cModule, "src/androidTest/java"), jvmTestRoot = File(cModule, "src/test/java"))
        assertTrue(
            "clean AbsModuleTest sandbox unexpectedly failed:\n" + clean.filter { it.location.startsWith("D01.1.c7") },
            clean.none { it.location.startsWith("D01.1.c7") },
        )
    }

    @Test
    fun mutationNonZeroArgTestFailsGrounding() {
        // Review finding 3: a JUnit4 test method with a parameter is not
        // runnable — the offline scanner must reject it.
        val source = File("src/androidTest/java/org/readaloud/app/data/remote/abs/AbsModuleTest.kt")
        val mutated = source.readText().replace(
            "fun noClientCarriesAbsAuthExceptAbs()",
            "fun noClientCarriesAbsAuthExceptAbs(unused: String)",
        )
        assertTrue("nonzero-arg mutation did not apply", mutated != source.readText())
        val (mRoot, mModule) = sandboxWithAbs(mutated)
        val findings = check(mRoot, moduleDir = mModule, androidTestRoot = File(mModule, "src/androidTest/java"), jvmTestRoot = File(mModule, "src/test/java"))
        assertHasAt(findings, FindingCodes.STALE_GROUNDING, "D01.1.c7")

        val (cRoot, cModule) = sandboxWithAbs(source.readText())
        val clean = check(cRoot, moduleDir = cModule, androidTestRoot = File(cModule, "src/androidTest/java"), jvmTestRoot = File(cModule, "src/test/java"))
        assertTrue(
            "clean AbsModuleTest sandbox unexpectedly failed:\n" + clean.filter { it.location.startsWith("D01.1.c7") },
            clean.none { it.location.startsWith("D01.1.c7") },
        )
    }

    @Test
    fun mutationSignedUpgradeGroundingFailsTheChecker() {
        // Review finding (rev9): the approved artifact can NEVER allow
        // grounded/pass on the signed-upgrade case — it stays fully open
        // (status open, result open, no grounding, no execution evidence)
        // until externally trusted signed execution evidence exists.
        val root = copyFixture()
        mutateFamilyCase(root, "d01.json", "D01.4", "D01.4.c2") { mutable ->
            mutable["status"] = JsonPrimitive("grounded")
            mutable["result"] = JsonPrimitive("grounded")
            mutable["grounding"] = JsonObject(mapOf(
                "source" to JsonPrimitive("androidTest"),
                "class" to JsonPrimitive("org.readaloud.app.data.local.db.MigrationChainTest"),
                "method" to JsonPrimitive("migratedSchemaServesThePreservationSave"),
            ))
        }
        val findings = check(root, approvedArtifact = pinnedArtifactDigest(), frozenContext = "t1")
        assertTrue(
            "expected stay-open findings with the approved artifact, got:\n" + findings,
            findings.any { it.code == FindingCodes.CASE_MUST_STAY_OPEN && it.location == "D01.4.c2" && it.message.contains("grounding") },
        )
        // Shipped state: fully open and clean.
        val shipped = check(fixtureRoot(), approvedArtifact = pinnedArtifactDigest(), frozenContext = "t1")
        assertTrue(
            "shipped D01.4.c2 must be strictly open:\n" + shipped.filter { it.location.startsWith("D01.4.c2") },
            shipped.none { it.location.startsWith("D01.4.c2") && it.code == FindingCodes.CASE_MUST_STAY_OPEN },
        )
    }

    @Test
    fun mutationRequiredLocaleDeletionFailsTheChecker() {
        val root = copyFixture()
        // Review finding (rev9): the required locale list is independently
        // pinned — deleting RU from the case (and every RU record with it)
        // fails against the census.
        mutateFamilyCase(root, "d01.json", "D01.4", "D01.4.c2") { mutable ->
            mutable["locales"] = JsonArray(listOf(JsonPrimitive("EN")))
        }
        assertHasAt(check(root, approvedArtifact = pinnedArtifactDigest(), frozenContext = "t1"), FindingCodes.OBLIGATION_LOCALE, "D01.4.c2")
        // Shipped locale pin stays green.
        assertClean(check(fixtureRoot(), approvedArtifact = pinnedArtifactDigest(), frozenContext = "t1"))
    }

    @Test
    fun mutationRecursiveLockedOpenFailsTheChecker() {
        val root = copyFixture()
        // Review finding 2: the locked-open state is RECURSIVE — a full
        // synthetic pass attempt (every parameter passed, 24 evidence records
        // covering four assertions × two locales × three slots, one
        // run/device tuple, approved artifact) must fail even with the case
        // status/result left open and the approved context supplied.
        mutateFamilyCase(root, "d01.json", "D01.4", "D01.4.c2") { mutable ->
            val parameterIds = mutable.getValue("parameters").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
            mutable["parameters"] = JsonArray(
                mutable.getValue("parameters").jsonArray.map { el ->
                    JsonObject(el.jsonObject.toMutableMap().apply { put("result", JsonPrimitive("pass")) })
                }
            )
            val assertions = mutable.getValue("requiredAssertions").jsonArray.map { it.jsonObject }
            val evidence = mutableListOf<kotlinx.serialization.json.JsonElement>()
            for (locale in listOf("EN", "RU")) {
                for (a in assertions) {
                    val assertionId = a.getValue("id").jsonPrimitive.content
                    val trusted = if (a.containsKey("expectedOutcomesByParameter")) {
                        a.getValue("expectedOutcomesByParameter").jsonObject.getValue("unfiltered-run").jsonPrimitive.content
                    } else {
                        a.getValue("expectedOutcome").jsonPrimitive.content
                    }
                    for (id in parameterIds) {
                        evidence.add(record(assertionId, locale, parameterId = id, expected = trusted, tree = "t1", run = "run-A", device = "device-X", predecessorArtifact = pinnedArtifactDigest()))
                    }
                }
            }
            mutable["evidence"] = JsonArray(evidence)
        }
        val findings = check(root, approvedArtifact = pinnedArtifactDigest(), frozenContext = "t1")
        val locked = findings.filter { it.code == FindingCodes.CASE_MUST_STAY_OPEN && it.location.startsWith("D01.4.c2") }
        assertTrue(
            "expected recursive locked-open findings, got:\n" + findings,
            locked.size >= 2, // case-level (with folded parameter deviations) + per-evidence
        )
        assertTrue(
            "deviations must name the passed parameters:\n" + locked.joinToString("\n"),
            locked.any { it.message.contains("parameter '") && it.message.contains("result 'pass'") },
        )
        assertTrue(
            "the synthetic execution evidence must be named as forged:\n" + locked.joinToString("\n"),
            locked.any { it.location.startsWith("D01.4.c2/evidence") },
        )
    }

    @Test
    fun mutationCommentedImportAndShadowedTestFailsGrounding() {
        // Review finding 1: the JUnit-import check must run on the
        // comments-stripped source, and a same-package `Test` declaration
        // shadows the import — both mutations must fail, with the unmutated
        // file as the green control.
        val source = File("src/androidTest/java/org/readaloud/app/data/remote/abs/AbsModuleTest.kt")
        val mutated = source.readText()
            .replace("import org.junit.Test", "/*\nimport org.junit.Test\n*/")
            .replace("class AbsModuleTest {", "annotation class Test\n\nclass AbsModuleTest {")
        assertTrue("shadow mutation did not apply", mutated != source.readText())
        val (mRoot, mModule) = sandboxWithAbs(mutated)
        val mFindings = check(mRoot, moduleDir = mModule, androidTestRoot = File(mModule, "src/androidTest/java"), jvmTestRoot = File(mModule, "src/test/java"))
        assertHasAt(mFindings, FindingCodes.STALE_GROUNDING, "D01.1.c7")

        val (cRoot, cModule) = sandboxWithAbs(source.readText())
        val clean = check(cRoot, moduleDir = cModule, androidTestRoot = File(cModule, "src/androidTest/java"), jvmTestRoot = File(cModule, "src/test/java"))
        assertTrue(
            "clean AbsModuleTest sandbox unexpectedly failed:\n" + clean.filter { it.location.startsWith("D01.1.c7") },
            clean.none { it.location.startsWith("D01.1.c7") },
        )
    }

    @Test
    fun mutationNonUnitExpressionBodyFailsGrounding() {
        // Review finding 1: an expression-body test returning Int is not a
        // runnable JUnit4 test — the scanner must reject it, while an
        // explicit `: Unit` block-body form stays accepted.
        val source = File("src/androidTest/java/org/readaloud/app/data/remote/abs/AbsModuleTest.kt")
        val mutated = source.readText().replace(
            "fun noClientCarriesAbsAuthExceptAbs()",
            "fun noClientCarriesAbsAuthExceptAbs(): Int = 1",
        )
        assertTrue("expression-body mutation did not apply", mutated != source.readText())
        val (mRoot, mModule) = sandboxWithAbs(mutated)
        val mFindings = check(mRoot, moduleDir = mModule, androidTestRoot = File(mModule, "src/androidTest/java"), jvmTestRoot = File(mModule, "src/test/java"))
        assertHasAt(mFindings, FindingCodes.STALE_GROUNDING, "D01.1.c7")

        val explicitUnit = source.readText().replace(
            "fun noClientCarriesAbsAuthExceptAbs()",
            "fun noClientCarriesAbsAuthExceptAbs(): Unit",
        )
        val (uRoot, uModule) = sandboxWithAbs(explicitUnit)
        val uFindings = check(uRoot, moduleDir = uModule, androidTestRoot = File(uModule, "src/androidTest/java"), jvmTestRoot = File(uModule, "src/test/java"))
        assertTrue(
            "explicit-:Unit block body must stay accepted:\n" + uFindings.filter { it.location.startsWith("D01.1.c7") },
            uFindings.none { it.location.startsWith("D01.1.c7") },
        )
    }

    @Test
    fun mutationRecursiveSignedUpgradeGroundingFailsTheChecker() {
        val root = copyFixture()
        // Wrong-scope grounding on the locked-open case (approved artifact
        // present or not) must fail.
        mutateFamilyCase(root, "d01.json", "D01.4", "D01.4.c2") { mutable ->
            mutable["status"] = JsonPrimitive("grounded")
            mutable["result"] = JsonPrimitive("grounded")
            mutable["grounding"] = JsonObject(mapOf(
                "source" to JsonPrimitive("androidTest"),
                "class" to JsonPrimitive("org.readaloud.app.data.local.db.MigrationChainTest"),
                "method" to JsonPrimitive("migratedSchemaServesThePreservationSave"),
            ))
        }
        val findings = check(root, approvedArtifact = pinnedArtifactDigest(), frozenContext = "t1")
        assertTrue(
            "expected stay-open findings with the approved artifact, got:\n" + findings,
            findings.any { it.code == FindingCodes.CASE_MUST_STAY_OPEN && it.location == "D01.4.c2" && it.message.contains("grounding") },
        )
        // Shipped state: fully open and clean.
        val shipped = check(fixtureRoot(), approvedArtifact = pinnedArtifactDigest(), frozenContext = "t1")
        assertTrue(
            "shipped D01.4.c2 must be strictly open:\n" + shipped.filter { it.location.startsWith("D01.4.c2") },
            shipped.none { it.location.startsWith("D01.4.c2") && it.code == FindingCodes.CASE_MUST_STAY_OPEN },
        )
    }

    @Test
    fun mutationLockedOpenFailedRecordFailsTheChecker() {
        val root = copyFixture()
        // Review finding 1: a well-formed TYPED FAIL record (defect present,
        // valid frozen tree, matching assertion/locale/slot) is still forged
        // execution evidence on a locked-open case — rejected regardless of
        // record status or validity.
        mutateFamilyCase(root, "d01.json", "D01.4", "D01.4.c2") { mutable ->
            val parameterIds = mutable.getValue("parameters").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }
            mutable["requiredAssertions"] = JsonArray(mutable.getValue("requiredAssertions").jsonArray)
            val evidence = mutableListOf<kotlinx.serialization.json.JsonElement>()
            for (locale in listOf("EN", "RU")) {
                for (a in mutable.getValue("requiredAssertions").jsonArray) {
                    val assertionId = a.jsonObject.getValue("id").jsonPrimitive.content
                    val trusted = if (a.jsonObject.containsKey("expectedOutcomesByParameter")) {
                        a.jsonObject.getValue("expectedOutcomesByParameter").jsonObject.getValue("shared-artifact").jsonPrimitive.content
                    } else {
                        a.jsonObject.getValue("expectedOutcome").jsonPrimitive.content
                    }
                    for (id in parameterIds) {
                        evidence.add(
                            record(assertionId, locale, parameterId = id, result = "fail", defect = "D01-xxx", tree = "t1", expected = trusted)
                        )
                    }
                }
            }
            mutable["evidence"] = JsonArray(evidence)
        }
        val findings = check(root, approvedArtifact = pinnedArtifactDigest(), frozenContext = "t1")
        val lockedEvidence = findings.filter {
            it.code == FindingCodes.CASE_MUST_STAY_OPEN && it.location.startsWith("D01.4.c2/evidence")
        }
        assertTrue(
            "expected per-record locked-open findings for the typed fail evidence, got:\n" + findings,
            lockedEvidence.size >= 12, // 4 assertions × 2 locales × 3 slots
        )
        // Shipped state: fully open and clean.
        val shipped = check(fixtureRoot(), approvedArtifact = pinnedArtifactDigest(), frozenContext = "t1")
        assertTrue(
            "shipped D01.4.c2 must be strictly open:\n" + shipped.filter { it.location.startsWith("D01.4.c2") },
            shipped.none { it.location.startsWith("D01.4.c2") && it.code == FindingCodes.CASE_MUST_STAY_OPEN },
        )
    }

    @Test
    fun mutationNestedCommentAndPublicShadowedTestFailsGrounding() {
        // Review finding 2: an import placed after an inner `*/` while still
        // inside an outer block comment (nested Kotlin comments), plus a
        // `public`-modified fake shadow declaration, must both fail
        // grounding. The unmutated file is the green control.
        val source = File("src/androidTest/java/org/readaloud/app/data/remote/abs/AbsModuleTest.kt")
        val mutated = source.readText()
            .replace(
                "import org.junit.Test",
                "/* outer comment start /* inner */ */\nimport org.junit.Test\n/* outer comment end */",
            )
            .replace("class AbsModuleTest {", "public annotation class Test\n\nclass AbsModuleTest {")
        assertTrue("nested-comment mutation did not apply", mutated != source.readText())
        val (mRoot, mModule) = sandboxWithAbs(mutated)
        val mFindings = check(mRoot, moduleDir = mModule, androidTestRoot = File(mModule, "src/androidTest/java"), jvmTestRoot = File(mModule, "src/test/java"))
        assertHasAt(mFindings, FindingCodes.STALE_GROUNDING, "D01.1.c7")

        val (cRoot, cModule) = sandboxWithAbs(source.readText())
        val clean = check(cRoot, moduleDir = cModule, androidTestRoot = File(cModule, "src/androidTest/java"), jvmTestRoot = File(cModule, "src/test/java"))
        assertTrue(
            "clean AbsModuleTest sandbox unexpectedly failed:\n" + clean.filter { it.location.startsWith("D01.1.c7") },
            clean.none { it.location.startsWith("D01.1.c7") },
        )
    }

    @Test
    fun mutationLockedOpenParameterRecordFailsTheChecker() {
        val root = copyFixture()
        // Review finding 1: parameter-level evidence is read independently of
        // the case-level array — a well-formed typed FAIL record under
        // D01.4.c2.parameters[0].evidence (case and every slot still open)
        // is forged execution evidence and must fail.
        mutateFamilyCase(root, "d01.json", "D01.4", "D01.4.c2") { mutable ->
            val parameters = mutable.getValue("parameters").jsonArray.mapIndexed { index, el ->
                val obj = el.jsonObject.toMutableMap()
                if (index == 0) {
                    val assertionId = "D01.4.c2.a1"
                    val trusted = declaredAssertionOutcome("D01.4.c2.a1")
                    obj["evidence"] = JsonArray(listOf(
                        record(assertionId, "EN", parameterId = obj.getValue("id").jsonPrimitive.content, result = "fail", defect = "D01-xxx", tree = "t1", expected = trusted)
                    ))
                }
                JsonObject(obj)
            }
            mutable["parameters"] = JsonArray(parameters)
        }
        val findings = check(root, approvedArtifact = pinnedArtifactDigest(), frozenContext = "t1")
        assertTrue(
            "expected parameter-level locked-open findings, got:\n" + findings,
            findings.any {
                it.code == FindingCodes.CASE_MUST_STAY_OPEN &&
                    it.location.startsWith("D01.4.c2/") && it.location.endsWith("/evidence")
            },
        )
        // Green control: the shipped fully-open case stays clean.
        assertClean(check(fixtureRoot(), approvedArtifact = pinnedArtifactDigest(), frozenContext = "t1"))
    }

    @Test
    fun mutationHiddenImportViaNestedCommentsFailsGrounding() {
        // Review finding 3 — the ORIGINAL reproduction with NO shadow
        // declaration: the balanced multiline nested fixture
        // `/* outer /* inner */` / `import org.junit.Test` / `*/` hides the
        // import inside the outer comment. A flat (non-nesting) strip leaves
        // the import live — negative control below — while the nesting-aware
        // lexer rejects it.
        val source = File("src/androidTest/java/org/readaloud/app/data/remote/abs/AbsModuleTest.kt")
        val mutated = source.readText().replace(
            "import org.junit.Test",
            "/* outer /* inner */\nimport org.junit.Test\n*/",
        )
        assertTrue("hidden-import mutation did not apply", mutated != source.readText())

        // Negative control: the PRIOR flat (non-nesting) strip leaves the
        // import visible at a line start — i.e. the pre-fix branch would
        // accept the file as runnable.
        val priorFlatStrip = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL).replace(mutated, " ")
        assertTrue(
            "pre-fix flat strip unexpectedly removed the import",
            Regex("(?m)^import\\s+org\\.junit\\.Test$").containsMatchIn(priorFlatStrip),
        )

        val (mRoot, mModule) = sandboxWithAbs(mutated)
        val mFindings = check(mRoot, moduleDir = mModule, androidTestRoot = File(mModule, "src/androidTest/java"), jvmTestRoot = File(mModule, "src/test/java"))
        assertHasAt(mFindings, FindingCodes.STALE_GROUNDING, "D01.1.c7")

        val (cRoot, cModule) = sandboxWithAbs(source.readText())
        val clean = check(cRoot, moduleDir = cModule, androidTestRoot = File(cModule, "src/androidTest/java"), jvmTestRoot = File(cModule, "src/test/java"))
        assertTrue(
            "clean AbsModuleTest sandbox unexpectedly failed:\n" + clean.filter { it.location.startsWith("D01.1.c7") },
            clean.none { it.location.startsWith("D01.1.c7") },
        )
    }

    @Test
    fun mutationPublicShadowedTestFailsGrounding() {
        // Review finding 3 — the shadow declaration exercised independently:
        // `public annotation class Test` (modifier-prefixed) anywhere in the
        // file shadows the JUnit import.
        val source = File("src/androidTest/java/org/readaloud/app/data/remote/abs/AbsModuleTest.kt")
        val mutated = source.readText().replace(
            "class AbsModuleTest {",
            "public annotation class Test\n\nclass AbsModuleTest {",
        )
        assertTrue("public shadow mutation did not apply", mutated != source.readText())
        val (mRoot, mModule) = sandboxWithAbs(mutated)
        val mFindings = check(mRoot, moduleDir = mModule, androidTestRoot = File(mModule, "src/androidTest/java"), jvmTestRoot = File(mModule, "src/test/java"))
        assertHasAt(mFindings, FindingCodes.STALE_GROUNDING, "D01.1.c7")

        val (cRoot, cModule) = sandboxWithAbs(source.readText())
        val clean = check(cRoot, moduleDir = cModule, androidTestRoot = File(cModule, "src/androidTest/java"), jvmTestRoot = File(cModule, "src/test/java"))
        assertTrue(
            "clean AbsModuleTest sandbox unexpectedly failed:\n" + clean.filter { it.location.startsWith("D01.1.c7") },
            clean.none { it.location.startsWith("D01.1.c7") },
        )
    }

    @Test
    fun mutationInlineShadowedTestFailsGrounding() {
        // Review finding 2 — the fixture is the EXACT single-line form:
        // `@Retention(AnnotationRetention.RUNTIME) annotation class Test` on
        // ONE line, no break. The prior line-anchored shadow matcher missed
        // it (negative control below); the current unanchored branch rejects.
        val source = File("src/androidTest/java/org/readaloud/app/data/remote/abs/AbsModuleTest.kt")
        val mutated = source.readText().replace(
            "class AbsModuleTest {",
            "class AbsModuleTest {\n\n    @Retention(AnnotationRetention.RUNTIME) annotation class Test",
        )
        assertTrue("inline shadow mutation did not apply", mutated != source.readText())

        // Negative control: the PRIOR line-anchored matcher does not match
        // the single-line fixture — i.e. the pre-fix branch would accept it.
        val priorAnchoredShadow =
            Regex("(?m)^\\s*(?:annotation\\s+|fun\\s+interface\\s+|interface\\s+|typealias\\s+|class\\s+)Test\\b")
        assertFalse("pre-fix anchored matcher unexpectedly matched", priorAnchoredShadow.containsMatchIn(mutated))

        val (mRoot, mModule) = sandboxWithAbs(mutated)
        val mFindings = check(mRoot, moduleDir = mModule, androidTestRoot = File(mModule, "src/androidTest/java"), jvmTestRoot = File(mModule, "src/test/java"))
        assertHasAt(mFindings, FindingCodes.STALE_GROUNDING, "D01.1.c7")

        val (cRoot, cModule) = sandboxWithAbs(source.readText())
        val clean = check(cRoot, moduleDir = cModule, androidTestRoot = File(cModule, "src/androidTest/java"), jvmTestRoot = File(cModule, "src/test/java"))
        assertTrue(
            "clean AbsModuleTest sandbox unexpectedly failed:\n" + clean.filter { it.location.startsWith("D01.1.c7") },
            clean.none { it.location.startsWith("D01.1.c7") },
        )
    }

    @Test
    fun mutationMultiLineIgnoreAnnotationFailsGrounding() {
        // Review finding 2a: a multi-line `@org.junit.Ignore(...)` argument
        // list above the `@Test` cannot be lexically attributed offline —
        // the conservative global rule fails the whole file closed.
        val source = File("src/androidTest/java/org/readaloud/app/data/remote/abs/AbsModuleTest.kt")
        val mutated = source.readText().replace(
            "    @Test\n    fun noClientCarriesAbsAuthExceptAbs",
            "    @org.junit.Ignore(\n        value = \"disabled\",\n    )\n    @Test\n    fun noClientCarriesAbsAuthExceptAbs",
        )
        assertTrue("multi-line Ignore mutation did not apply", mutated != source.readText())
        val (mRoot, mModule) = sandboxWithAbs(mutated)
        val mFindings = check(mRoot, moduleDir = mModule, androidTestRoot = File(mModule, "src/androidTest/java"), jvmTestRoot = File(mModule, "src/test/java"))
        assertHasAt(mFindings, FindingCodes.STALE_GROUNDING, "D01.1.c7")

        val (cRoot, cModule) = sandboxWithAbs(source.readText())
        val clean = check(cRoot, moduleDir = cModule, androidTestRoot = File(cModule, "src/androidTest/java"), jvmTestRoot = File(cModule, "src/test/java"))
        assertTrue(
            "clean AbsModuleTest sandbox unexpectedly failed:\n" + clean.filter { it.location.startsWith("D01.1.c7") },
            clean.none { it.location.startsWith("D01.1.c7") },
        )
    }

    @Test
    fun mutationBacktickedIgnoreFailsGrounding() {
        // Review finding 1: the EXACT backticked form
        // `@org.junit.`Ignore`("disabled")` above `@Test`. The prior
        // non-backtick matcher missed it (negative control below); the
        // backtick-tolerant conservative rule fails the whole file closed.
        val source = File("src/androidTest/java/org/readaloud/app/data/remote/abs/AbsModuleTest.kt")
        val mutated = source.readText().replace(
            "    @Test\n    fun noClientCarriesAbsAuthExceptAbs",
            "    @org.junit.`Ignore`(\"disabled\")\n    @Test\n    fun noClientCarriesAbsAuthExceptAbs",
        )
        assertTrue("backticked Ignore mutation did not apply", mutated != source.readText())

        // Negative control: the PRIOR non-backtick matcher does not match
        // the backticked annotation line — i.e. the pre-fix branch would
        // accept the file as runnable.
        val annotationLine = mutated.split('\n').first { it.contains("`Ignore`(") }
        // Pre-fix negative control: the PRIOR non-backtick matcher does not
        // recognize the backticked annotation; the current backtick-tolerant
        // conservative rule does.
        val priorUnanchoredIgnore = Regex("@(?:[\\w.]+\\.)*Ignore\\b")
        val currentBacktickTolerant = Regex("""@(?:[\w.]+\.)*`?Ignore`?(?![\w`])""")
        assertFalse(
            "pre-fix non-backtick matcher unexpectedly matched the annotation line",
            priorUnanchoredIgnore.containsMatchIn(annotationLine),
        )
        assertTrue(
            "current backtick-tolerant matcher unexpectedly missed the annotation line",
            currentBacktickTolerant.containsMatchIn(annotationLine),
        )

        val (mRoot, mModule) = sandboxWithAbs(mutated)
        val mFindings = check(mRoot, moduleDir = mModule, androidTestRoot = File(mModule, "src/androidTest/java"), jvmTestRoot = File(mModule, "src/test/java"))
        assertHasAt(mFindings, FindingCodes.STALE_GROUNDING, "D01.1.c7")

        val (cRoot, cModule) = sandboxWithAbs(source.readText())
        val clean = check(cRoot, moduleDir = cModule, androidTestRoot = File(cModule, "src/androidTest/java"), jvmTestRoot = File(cModule, "src/test/java"))
        assertTrue(
            "clean AbsModuleTest sandbox unexpectedly failed:\n" + clean.filter { it.location.startsWith("D01.1.c7") },
            clean.none { it.location.startsWith("D01.1.c7") },
        )
    }

    @Test
    fun mutationWalkthroughObligationFailsTheChecker() {
        val root = copyFixture()
        mutateFamily(root, "d03.json", "D03.1") { mutable ->
            mutable["walkthrough"] = JsonObject(mapOf("applies" to JsonPrimitive(false), "reason" to JsonPrimitive("mutated away")))
        }
        assertHas(check(root), FindingCodes.WALKTHROUGH_OBLIGATION)
    }

    @Test
    fun mutationActivationMismatchFailsTheChecker() {
        val root = copyFixture()
        mutateFamilyCase(root, "d02.json", "D02.6", "D02.6.c1") { mutable ->
            val parameters = mutable.getValue("parameters").jsonArray.map { el ->
                val obj = el.jsonObject.toMutableMap()
                if (obj.getValue("id").jsonPrimitive.content == "saved-search") {
                    obj["firstRunnable"] = JsonPrimitive("D02")
                }
                JsonObject(obj)
            }
            mutable["parameters"] = JsonArray(parameters)
        }
        assertHasAt(check(root), FindingCodes.OBLIGATION_ACTIVATION, "D02.6/D02.6.c1/saved-search")
    }

    // ------------------------------------------------------------------
    // Helpers used by mutation fixtures
    // ------------------------------------------------------------------

    /** Freeze the candidate tree digest so evidence records can bind to it. */
    private fun freezeTree(root: File, digest: String) {
        mutateFile(root, "inventory.json") { doc ->
            val meta = doc.getValue("meta").jsonObject.toMutableMap()
            val tree = meta.getValue("candidateTree").jsonObject.toMutableMap()
            tree["digest"] = JsonPrimitive(digest)
            meta["candidateTree"] = JsonObject(tree)
            JsonObject(doc.toMutableMap().apply { put("meta", JsonObject(meta)) })
        }
    }
}
