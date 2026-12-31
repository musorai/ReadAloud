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
import java.io.File

/** One checker finding. [code] values live in [FindingCodes]. */
data class Finding(val code: String, val location: String, val message: String) {
    override fun toString(): String = "$code at $location: $message"
}

/** Machine-readable finding codes emitted by [DiscoveryInventoryChecker]. */
object FindingCodes {
    const val MISSING_FILE = "MISSING_FILE"
    const val MALFORMED_JSON = "MALFORMED_JSON"
    const val MISSING_FAMILY = "MISSING_FAMILY"
    const val EXTRA_FAMILY = "EXTRA_FAMILY"
    const val DUPLICATE_FAMILY = "DUPLICATE_FAMILY"
    const val EMPTY_FAMILY = "EMPTY_FAMILY"
    const val UNMAPPED_REQUIREMENT = "UNMAPPED_REQUIREMENT"
    const val UNKNOWN_ANCHOR = "UNKNOWN_ANCHOR"
    const val UNKNOWN_WALKTHROUGH_REFERENCE = "UNKNOWN_WALKTHROUGH_REFERENCE"
    const val MISSING_WALKTHROUGH_REASON = "MISSING_WALKTHROUGH_REASON"
    const val WALKTHROUGH_OBLIGATION = "WALKTHROUGH_OBLIGATION"
    const val UNKNOWN_DIMENSION = "UNKNOWN_DIMENSION"
    const val MISSING_VARIANT = "MISSING_VARIANT"
    const val MANIFEST_VARIANT_GAP = "MANIFEST_VARIANT_GAP"
    const val INVALID_ID = "INVALID_ID"
    const val DUPLICATE_ID = "DUPLICATE_ID"
    const val UNMAPPED_ELEMENT = "UNMAPPED_ELEMENT"
    const val UNKNOWN_CASE_REFERENCE = "UNKNOWN_CASE_REFERENCE"
    const val RECIPROCAL_MAPPING = "RECIPROCAL_MAPPING"
    const val ORPHAN_CASE = "ORPHAN_CASE"
    const val INVALID_STATUS_RESULT = "INVALID_STATUS_RESULT"
    const val MISSING_FIRST_RUNNABLE = "MISSING_FIRST_RUNNABLE"
    const val INVALID_ACTIVATION = "INVALID_ACTIVATION"
    const val OBLIGATION_MISMATCH = "OBLIGATION_MISMATCH"
    const val OBLIGATION_VARIANT = "OBLIGATION_VARIANT"
    const val OBLIGATION_CARTESIAN = "OBLIGATION_CARTESIAN"
    const val OBLIGATION_ACTIVATION = "OBLIGATION_ACTIVATION"
    const val OBLIGATION_ELEMENT = "OBLIGATION_ELEMENT"
    const val OBLIGATION_CASE = "OBLIGATION_CASE"
    const val OBLIGATION_MAPPING = "OBLIGATION_MAPPING"
    const val UNSHARED_EXECUTION = "UNSHARED_EXECUTION"
    const val MOCK_SLOT_MISMATCH = "MOCK_SLOT_MISMATCH"
    const val MISSING_MOCK_BINDING = "MISSING_MOCK_BINDING"
    const val MISSING_MOCK_OCCURRENCE = "MISSING_MOCK_OCCURRENCE"
    const val CASE_MUST_STAY_OPEN = "CASE_MUST_STAY_OPEN"
    const val OBLIGATION_LOCALE = "OBLIGATION_LOCALE"
    const val OBLIGATION_ASSERTION = "OBLIGATION_ASSERTION"
    const val OBLIGATION_GROUNDING = "OBLIGATION_GROUNDING"
    const val MISSING_REQUIRED_ASSERTIONS = "MISSING_REQUIRED_ASSERTIONS"
    const val INVALID_ASSERTION_ID = "INVALID_ASSERTION_ID"
    const val UNRESOLVED_GROUNDING = "UNRESOLVED_GROUNDING"
    const val STALE_GROUNDING = "STALE_GROUNDING"
    const val SNAPSHOT_DRIFT = "SNAPSHOT_DRIFT"
    const val MISSING_PARAMETER_RESULT = "MISSING_PARAMETER_RESULT"
    const val UNEVIDENCED_GREEN = "UNEVIDENCED_GREEN"
    const val UNRECORDED_DEFECT = "UNRECORDED_DEFECT"
    const val IGNORED_RESULT = "IGNORED_RESULT"
    const val INVALID_EVIDENCE = "INVALID_EVIDENCE"
    const val STALE_EVIDENCE = "STALE_EVIDENCE"
    const val UNRESOLVED_MOCK = "UNRESOLVED_MOCK"
    const val UNKNOWN_MOCK = "UNKNOWN_MOCK"
}

/**
 * Offline coverage gate for the discovery single-release E2E inventory
 * (implementation plan, coverage enforcement rule 4). Pure JVM. Verifies
 * register completeness, reciprocal and census-pinned mappings, grounding
 * against the live test trees and the snapshot, a strict typed evidence
 * schema bound to assertion-specific trusted outcomes and the
 * CALLER-supplied frozen candidate identity, shared signed-upgrade
 * execution identity (run + device + pinned predecessor artifact) and
 * per-occurrence walkthrough mock bindings. The required mutations must
 * each produce a finding even when JUnit is green.
 */
class DiscoveryInventoryChecker(
    /** Directory containing inventory.json, obligations.json and families/. */
    private val inventoryRoot: File,
    /** App module directory; `src/androidTest/java` and `src/test/java` resolve from it. */
    private val moduleDir: File = File("."),
    /** Injectable source roots for sandboxed negative-control tests. */
    private val androidTestRootOverride: File? = null,
    private val jvmTestRootOverride: File? = null,
    /**
     * Independently frozen candidate identity, supplied by the CALLER (the
     * coordinator freezes the tree; the checker never reads the digest from
     * the inventory under validation). Green evidence must carry exactly
     * this digest. Null fails closed: any evidence record is stale because
     * nothing was frozen.
     */
    private val frozenTreeDigest: String? = null,
    /**
     * Independently approved predecessor artifact digest, supplied by the
     * CALLER. Shared-execution evidence must bind exactly this artifact.
     * Null fails closed: a green shared-run group cannot be validated.
     */
    private val approvedPredecessorArtifact: String? = null,
) {
    private val json = Json

    private val expectedFamilyIds: List<String> = buildList {
        val counts = mapOf(
            "01" to 5, "02" to 9, "03" to 4, "04" to 6, "05" to 7, "06" to 8, "07" to 6,
            "08" to 2, "09" to 4, "10" to 6, "11" to 7, "12" to 6, "13" to 2, "14" to 3, "15" to 3,
        )
        for ((pkg, count) in counts) for (i in 1..count) add("D$pkg.$i")
    }

    private val elementKinds = setOf("screen", "entry-path", "control", "non-text", "state", "design-rule", "outcome")
    private val caseStatuses = setOf("open", "grounded")
    private val results = setOf("open", "grounded", "pass", "fail", "skipped", "ignored", "flaky")
    private val ignoredResults = setOf("skipped", "ignored", "flaky")

    private var snapshot: JsonObject? = null
    private var methodOwnerHint: String = ""

    fun check(): List<Finding> {
        val findings = mutableListOf<Finding>()
        val inventory = load(inventoryRoot.resolve("inventory.json"), findings) ?: return findings

        val anchors = loadSet(inventoryRoot.resolve("design-anchors.json"), "anchors", "id", findings)
        val manifest = load(inventoryRoot.resolve("walkthrough-manifest.json"), findings) ?: return findings
        val screens = manifest["screens"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
        val allRenderers = (manifest["renderers"]?.jsonObject ?: JsonObject(emptyMap()))
            .values.flatMap { it.jsonArray }.map { it.jsonPrimitive.content }.toSet()
        val dimensionValues = (manifest["variantDimensions"]?.jsonArray ?: JsonArray(emptyList())).associate {
            val obj = it.jsonObject
            obj.getValue("id").jsonPrimitive.content to obj.getValue("values").jsonArray.map { v -> v.jsonPrimitive.content }
        }
        checkMandatoryDimensions(manifest["mandatoryDimensions"]?.jsonObject, dimensionValues, findings)
        val mockIds = manifest["mockActions"]?.jsonArray?.map { it.jsonObject.getValue("id").jsonPrimitive.content } ?: emptyList()

        val obligations = load(inventoryRoot.resolve("obligations.json"), findings) ?: return findings
        val walkthroughRequired = obligations.stringList("walkthroughRequired")
        val familyObligations = obligations["families"]?.jsonObject ?: JsonObject(emptyMap())
        val mockBindings = obligations["mockBindings"]?.jsonObject ?: JsonObject(emptyMap())
        val mustStayOpen = obligations["mustStayOpen"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content } ?: emptyMap()
        val requiredLocales = obligations["requiredLocales"]?.jsonObject
            ?.mapValues { it.value.jsonArray.map { v -> v.jsonPrimitive.content } } ?: emptyMap()

        snapshot = File(inventoryRoot, "android-test-entry-points.json").takeIf { it.isFile }
            ?.let { json.parseToJsonElement(it.readText()).jsonObject }

        val familyFiles = inventory["families"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
        val families = mutableListOf<JsonObject>()
        for (relative in familyFiles) {
            val loaded = load(inventoryRoot.resolve(relative), findings) ?: continue
            for (family in loaded["families"]?.jsonArray ?: JsonArray(emptyList())) families.add(family.jsonObject)
        }

        val globalCaseIds = families
            .flatMap { it["cases"]?.jsonArray ?: JsonArray(emptyList()) }
            .mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.content }
            .toMutableSet()

        val seenFamilyIds = mutableListOf<String>()
        val globalElementIds = mutableSetOf<String>()
        val resolvedMockIds = mutableSetOf<String>()

        for (family in families) {
            val familyId = family["id"]?.jsonPrimitive?.content ?: continue
            seenFamilyIds.add(familyId)

            val anchorIds = family.stringList("anchors")
            if (anchorIds.isEmpty()) {
                findings.add(Finding(FindingCodes.UNMAPPED_REQUIREMENT, familyId, "family has no design anchor"))
            }
            for (anchor in anchorIds) {
                if (anchor !in anchors) findings.add(Finding(FindingCodes.UNKNOWN_ANCHOR, familyId, "unknown anchor '$anchor'"))
            }

            val walkthrough = family["walkthrough"] as? JsonObject
            val walkthroughApplies = walkthrough?.get("applies")?.jsonPrimitive?.content == "true"
            if (walkthrough != null) {
                if (walkthroughApplies) {
                    val screen = walkthrough["screen"]?.jsonPrimitive?.content
                    if (screen == null || screen !in screens) {
                        findings.add(Finding(FindingCodes.UNKNOWN_WALKTHROUGH_REFERENCE, familyId, "unknown walkthrough screen '$screen'"))
                    }
                    for (extra in walkthrough.stringList("screens")) {
                        if (extra !in screens) {
                            findings.add(Finding(FindingCodes.UNKNOWN_WALKTHROUGH_REFERENCE, familyId, "unknown walkthrough screen '$extra'"))
                        }
                    }
                    for (renderer in walkthrough.stringList("renderers")) {
                        if (renderer !in allRenderers) {
                            findings.add(Finding(FindingCodes.UNKNOWN_WALKTHROUGH_REFERENCE, familyId, "renderer '$renderer' does not exist in the walkthrough"))
                        }
                    }
                } else if (walkthrough["reason"] == null) {
                    findings.add(Finding(FindingCodes.MISSING_WALKTHROUGH_REASON, familyId, "walkthrough.applies=false requires a reason"))
                }
            } else if (familyId in walkthroughRequired) {
                findings.add(Finding(FindingCodes.WALKTHROUGH_OBLIGATION, familyId, "obligation census requires a walkthrough mapping"))
            }
            if (familyId in walkthroughRequired && walkthrough != null && !walkthroughApplies) {
                findings.add(Finding(FindingCodes.WALKTHROUGH_OBLIGATION, familyId, "obligation census requires walkthrough.applies=true; found false with reason '${walkthrough["reason"]?.jsonPrimitive?.content}'"))
            }

            val cases = family["cases"]?.jsonArray?.map { it.jsonObject } ?: emptyList()
            val caseIdsInFamily = cases.mapNotNull { it["id"]?.jsonPrimitive?.content }.toSet()
            val parameterIdsByCase = cases.associate { case ->
                case.getValue("id").jsonPrimitive.content to
                    (case["parameters"]?.jsonArray?.map { it.jsonObject.getValue("id").jsonPrimitive.content } ?: emptyList())
            }
            val parameterIdsFlat = parameterIdsByCase.values.flatten()

            for (dimension in family.stringList("expands")) {
                val values = dimensionValues[dimension]
                if (values == null) {
                    findings.add(Finding(FindingCodes.UNKNOWN_DIMENSION, familyId, "unknown variant dimension '$dimension'"))
                    continue
                }
                val missing = values.filterNot { value -> parameterIdsFlat.any { it == value || it.startsWith("$value:") || it.endsWith(":$value") } }
                if (missing.isNotEmpty()) {
                    findings.add(
                        Finding(FindingCodes.MISSING_VARIANT, "$familyId/$dimension", "declared variants not covered by any case parameter: $missing")
                    )
                }
            }

            if (cases.isEmpty()) findings.add(Finding(FindingCodes.EMPTY_FAMILY, familyId, "family declares no cases"))

            val coveredByPairs = mutableListOf<Pair<String, String>>()
            for (element in family["elements"]?.jsonArray?.map { it.jsonObject } ?: emptyList()) {
                val elementId = element["id"]?.jsonPrimitive?.content ?: continue
                if (!elementId.matches(ELEMENT_ID)) findings.add(Finding(FindingCodes.INVALID_ID, elementId, "element ID must match <familyId>.e<n>"))
                if (!globalElementIds.add(elementId)) findings.add(Finding(FindingCodes.DUPLICATE_ID, elementId, "duplicate element ID"))
                val kind = element["kind"]?.jsonPrimitive?.content
                if (kind == null || kind !in elementKinds) findings.add(Finding(FindingCodes.INVALID_ID, elementId, "unknown element kind '$kind'"))
                val coveredBy = element.stringList("coveredBy")
                if (coveredBy.isEmpty()) findings.add(Finding(FindingCodes.UNMAPPED_ELEMENT, elementId, "element maps to no case"))
                for (caseId in coveredBy) {
                    coveredByPairs.add(elementId to caseId)
                    if (caseId !in caseIdsInFamily) {
                        findings.add(Finding(FindingCodes.UNKNOWN_CASE_REFERENCE, elementId, "coveredBy references '$caseId' outside the family"))
                    }
                }
            }

            val elementCoverageByCase = mutableMapOf<String, MutableSet<String>>()
            for (case in cases) {
                val caseId = case.getValue("id").jsonPrimitive.content
                elementCoverageByCase[caseId] = case.stringList("elementIds").toMutableSet()
                checkCase(case, familyId, globalElementIds, globalCaseIds, parameterIdsByCase[caseId] ?: emptyList(), mustStayOpen, requiredLocales, approvedPredecessorArtifact, findings)
            }

            for ((elementId, caseId) in coveredByPairs) {
                if (caseId !in caseIdsInFamily) continue
                if (elementCoverageByCase[caseId]?.contains(elementId) != true) {
                    findings.add(
                        Finding(FindingCodes.RECIPROCAL_MAPPING, elementId, "element covers '$caseId' but the case does not list the element")
                    )
                }
            }
            for ((caseId, elementIds) in elementCoverageByCase) {
                for (elementId in elementIds) {
                    if (elementId !in coveredByPairs.filter { it.second == caseId }.map { it.first }.toSet()) {
                        findings.add(
                            Finding(FindingCodes.RECIPROCAL_MAPPING, caseId, "case lists element '$elementId' but the element does not cover the case")
                        )
                    }
                }
            }

            checkObligations(familyId, family, cases, parameterIdsByCase, dimensionValues, familyObligations, findings)
            checkSharedRuns(familyId, cases, familyObligations[familyId]?.jsonObject, approvedPredecessorArtifact, findings)

            for (resolution in family["mockResolutions"]?.jsonArray?.map { it.jsonObject } ?: emptyList()) {
                val mock = resolution["mock"]?.jsonPrimitive?.content ?: continue
                if (mock !in mockIds) {
                    findings.add(Finding(FindingCodes.UNKNOWN_MOCK, familyId, "mock resolution references unknown walkthrough mock '$mock'"))
                    continue
                }
                resolvedMockIds.add(mock)
                val caseId = resolution["caseId"]?.jsonPrimitive?.content
                if (caseId == null || caseId !in globalCaseIds) {
                    findings.add(Finding(FindingCodes.UNKNOWN_CASE_REFERENCE, familyId, "mock '$mock' resolves to unknown case '$caseId'"))
                    continue
                }
                val binding = mockBindings[mock]?.jsonObject
                if (binding == null) {
                    findings.add(Finding(FindingCodes.MISSING_MOCK_BINDING, mock, "walkthrough mock occurrence has no census binding to an exact case and parameter"))
                    continue
                }
                val requiredCase = binding.getValue("case").jsonPrimitive.content
                val requiredParameter = binding["parameter"]?.jsonPrimitive?.content
                val actualParameter = resolution["parameter"]?.jsonPrimitive?.content
                if (caseId != requiredCase || actualParameter != requiredParameter) {
                    findings.add(
                        Finding(
                            FindingCodes.MOCK_SLOT_MISMATCH, "$familyId/$mock",
                            "occurrence '$mock' must resolve to case '$requiredCase' parameter '$requiredParameter'; found case '$caseId' parameter '$actualParameter'"
                        )
                    )
                }
            }
        }

        for (expected in expectedFamilyIds) {
            if (expected !in seenFamilyIds) findings.add(Finding(FindingCodes.MISSING_FAMILY, expected, "register family missing from the inventory"))
        }
        for (seen in seenFamilyIds.distinct()) {
            if (seen !in expectedFamilyIds) findings.add(Finding(FindingCodes.EXTRA_FAMILY, seen, "inventory family is not part of the 78-family register"))
        }
        for ((id, count) in seenFamilyIds.groupingBy { it }.eachCount()) {
            if (count > 1) findings.add(Finding(FindingCodes.DUPLICATE_FAMILY, id, "family declared $count times"))
        }

        for (mock in mockIds) {
            if (mock !in resolvedMockIds) findings.add(Finding(FindingCodes.UNRESOLVED_MOCK, mock, "walkthrough mock occurrence resolved by no family"))
            if (mock !in mockBindings) {
                findings.add(Finding(FindingCodes.MISSING_MOCK_BINDING, mock, "walkthrough mock occurrence has no census binding to an exact case and parameter"))
            }
        }
        // And conversely: every census-bound occurrence must still exist in
        // the manifest — deleting the occurrence AND its resolution together
        // fails here.
        for (boundMock in mockBindings) {
            if (boundMock.key !in mockIds) {
                findings.add(Finding(FindingCodes.MISSING_MOCK_OCCURRENCE, boundMock.key, "census requires this walkthrough occurrence but the manifest no longer declares it"))
            }
        }

        return findings
    }

    private fun checkMandatoryDimensions(mandatory: JsonObject?, values: Map<String, List<String>>, findings: MutableList<Finding>) {
        for ((id, required) in mandatory ?: JsonObject(emptyMap())) {
            val actual = values[id]?.size ?: 0
            if (actual != required.jsonPrimitive.content.toInt()) {
                findings.add(Finding(FindingCodes.MANIFEST_VARIANT_GAP, id, "manifest dimension '$id' carries $actual values, ${required.jsonPrimitive.content} required"))
            }
        }
    }

    private fun checkObligations(
        familyId: String,
        family: JsonObject,
        cases: List<JsonObject>,
        parameterIdsByCase: Map<String, List<String>>,
        dimensionValues: Map<String, List<String>>,
        familyObligations: JsonObject,
        findings: MutableList<Finding>,
    ) {
        val obligation = familyObligations[familyId]?.jsonObject ?: return
        val expands = family.stringList("expands")
        val requiredDims = obligation.stringList("requiredDimensions")
        for (dimension in requiredDims) {
            if (dimension !in expands) {
                findings.add(Finding(FindingCodes.OBLIGATION_MISMATCH, familyId, "obligation requires variant dimension '$dimension' which the family does not expand"))
            }
        }
        for (dimension in expands) {
            if (dimension !in requiredDims) {
                findings.add(Finding(FindingCodes.OBLIGATION_MISMATCH, familyId, "family expands '$dimension' but the obligation census does not require it"))
            }
        }
        val casesById = cases.associateBy { it.getValue("id").jsonPrimitive.content }
        val elementIds = family["elements"]?.jsonArray?.map { it.jsonObject.getValue("id").jsonPrimitive.content }?.toSet() ?: emptySet()

        for (elementId in obligation.stringList("requiredElements")) {
            if (elementId !in elementIds) {
                findings.add(Finding(FindingCodes.OBLIGATION_ELEMENT, familyId, "census requires element '$elementId' which the family no longer declares"))
            }
        }
        for (caseId in obligation.stringList("requiredCases")) {
            if (caseId !in casesById) {
                findings.add(Finding(FindingCodes.OBLIGATION_CASE, familyId, "census requires case '$caseId' which the family no longer declares"))
            }
        }

        for ((caseId, requiredParamsEl) in obligation["requiredParameters"]?.jsonObject ?: JsonObject(emptyMap())) {
            val requiredParams = requiredParamsEl.jsonArray.map { it.jsonPrimitive.content }
            val case = casesById[caseId]
            if (case == null) {
                findings.add(Finding(FindingCodes.OBLIGATION_VARIANT, "$familyId/$caseId", "obligation cites a case that does not exist"))
                continue
            }
            val actual = parameterIdsByCase[caseId] ?: emptyList()
            val missing = requiredParams.filterNot { it in actual }
            if (missing.isNotEmpty()) {
                findings.add(Finding(FindingCodes.OBLIGATION_VARIANT, "$familyId/$caseId", "required parameter variants missing: $missing"))
            }
        }

        for ((caseId, oracleParamsEl) in obligation["requiredOracles"]?.jsonObject ?: JsonObject(emptyMap())) {
            val case = casesById[caseId] ?: continue
            val params = case["parameters"]?.jsonArray?.map { it.jsonObject } ?: emptyList()
            for (oracleId in oracleParamsEl.jsonArray.map { it.jsonPrimitive.content }) {
                val parameter = params.firstOrNull { it.getValue("id").jsonPrimitive.content == oracleId }
                val hasExpected = parameter?.stringList("expected")?.isNotEmpty() == true
                val hasForbidden = parameter?.stringList("forbidden")?.isNotEmpty() == true
                if (parameter == null || !hasExpected || !hasForbidden) {
                    findings.add(
                        Finding(
                            FindingCodes.OBLIGATION_VARIANT, "$familyId/$caseId/$oracleId",
                            "parameter requires its own offer oracle (nonempty expected and forbidden), found " +
                                "expected=${parameter?.stringList("expected")} forbidden=${parameter?.stringList("forbidden")}"
                        )
                    )
                }
            }
        }

        for (entry in obligation["cartesian"]?.jsonArray ?: JsonArray(emptyList())) {
            val obj = entry.jsonObject
            val caseId = obj.getValue("caseId").jsonPrimitive.content
            val axes = obj.stringList("axes")
            if (axes.isEmpty()) continue
            val axisValues = axes.map { axis ->
                dimensionValues[axis] ?: run {
                    findings.add(Finding(FindingCodes.UNKNOWN_DIMENSION, "$familyId/$caseId", "cartesian axis '$axis' is not a manifest dimension"))
                    return
                }
            }
            val product = axisValues.reduce { acc, values -> acc.flatMap { a -> values.map { b -> "$a:$b" } } }
            val actual = parameterIdsByCase[caseId] ?: emptyList()
            val missing = product.filterNot { it in actual }
            if (missing.isNotEmpty()) {
                findings.add(Finding(FindingCodes.OBLIGATION_CARTESIAN, "$familyId/$caseId", "Cartesian parameter instances missing (${missing.size} of ${product.size}): ${missing.take(8)}${if (missing.size > 8) "…" else ""}"))
            }
        }

        for ((caseId, activationEl) in obligation["activation"]?.jsonObject ?: JsonObject(emptyMap())) {
            val case = casesById[caseId]
            if (case == null) {
                findings.add(Finding(FindingCodes.OBLIGATION_ACTIVATION, "$familyId/$caseId", "activation obligation cites a case that does not exist"))
                continue
            }
            val params = case["parameters"]?.jsonArray?.map { it.jsonObject } ?: emptyList()
            for ((parameterId, packageEl) in activationEl.jsonObject) {
                val requiredPackage = packageEl.jsonPrimitive.content
                val parameter = params.firstOrNull { it.getValue("id").jsonPrimitive.content == parameterId }
                val actualPackage = parameter?.get("firstRunnable")?.jsonPrimitive?.content
                if (actualPackage != requiredPackage) {
                    findings.add(
                        Finding(FindingCodes.OBLIGATION_ACTIVATION, "$familyId/$caseId/$parameterId", "activation schedule requires $requiredPackage, found ${actualPackage ?: "no per-variant activation"}")
                    )
                }
            }
        }

        for ((caseId, packageEl) in obligation["caseActivation"]?.jsonObject ?: JsonObject(emptyMap())) {
            val case = casesById[caseId]
            val requiredPackage = packageEl.jsonPrimitive.content
            val actualPackage = case?.get("firstRunnable")?.jsonPrimitive?.content
            if (actualPackage != requiredPackage) {
                findings.add(Finding(FindingCodes.OBLIGATION_ACTIVATION, "$familyId/$caseId", "activation schedule requires case firstRunnable=$requiredPackage, found ${actualPackage ?: "none"}"))
            }
        }

        // Census assertion pins: deleting a required assertion, changing its
        // trusted outcome, or dropping its parameter scope fails.
        for (pin in obligation["requiredAssertions"]?.jsonArray ?: JsonArray(emptyList())) {
            val obj = pin.jsonObject
            val caseId = obj.getValue("case").jsonPrimitive.content
            val case = casesById[caseId] ?: continue
            val pinId = obj.getValue("id").jsonPrimitive.content
            val actual = case["requiredAssertions"]?.jsonArray
                ?.firstOrNull { it.jsonObject.getValue("id").jsonPrimitive.content == pinId }
                ?.jsonObject
            if (actual == null) {
                findings.add(Finding(FindingCodes.OBLIGATION_ASSERTION, "$familyId/$caseId/$pinId", "census requires assertion '$pinId' which the case no longer declares"))
                continue
            }
            val pinOutcome = obj["expectedOutcome"]?.jsonPrimitive?.content
            val actualOutcome = actual["expectedOutcome"]?.jsonPrimitive?.content
            val pinByParameter = obj["expectedOutcomesByParameter"]?.jsonObject
            val actualByParameter = actual["expectedOutcomesByParameter"]?.jsonObject
            val pinScope = obj["parameter"]?.jsonPrimitive?.content
            val actualScope = actual["parameter"]?.jsonPrimitive?.content
            // EXACT shape equality: scalar vs map is mutually exclusive on
            // BOTH sides, and an absent/null entry on one side never matches
            // a present entry on the other.
            val shapeMatches = (pinOutcome != null) == (actualOutcome != null) &&
                (pinByParameter != null) == (actualByParameter != null)
            val outcomeMatches = shapeMatches &&
                (pinOutcome == null || pinOutcome == actualOutcome) &&
                (pinByParameter == null || pinByParameter == actualByParameter)
            val scopeMatches = pinScope == actualScope
            if (!outcomeMatches || !scopeMatches) {
                findings.add(
                    Finding(
                        FindingCodes.OBLIGATION_ASSERTION, "$familyId/$caseId/$pinId",
                        "assertion pin drift: census outcome=${pinOutcome ?: pinByParameter} scope=$pinScope, " +
                            "actual outcome=$actualOutcome scope=$actualScope"
                    )
                )
            }
        }

        // Census parameter grounding pins: each parameter's exact runnable
        // grounding; swapping methods between parameters fails.
        for (pin in obligation["requiredParameterGroundings"]?.jsonArray ?: JsonArray(emptyList())) {
            val obj = pin.jsonObject
            val caseId = obj.getValue("case").jsonPrimitive.content
            val case = casesById[caseId] ?: continue
            val parameterId = obj.getValue("parameter").jsonPrimitive.content
            val required = obj.getValue("grounding").jsonObject
            val actual = case["parameters"]?.jsonArray
                ?.firstOrNull { it.jsonObject.getValue("id").jsonPrimitive.content == parameterId }
                ?.jsonObject?.get("grounding")?.jsonObject
            val sameClass = actual?.get("class")?.jsonPrimitive?.content == required.getValue("class").jsonPrimitive.content
            val sameMethod = actual?.get("method")?.jsonPrimitive?.content == required.getValue("method").jsonPrimitive.content
            if (!sameClass || !sameMethod) {
                findings.add(
                    Finding(
                        FindingCodes.OBLIGATION_GROUNDING, "$familyId/$caseId/$parameterId",
                        "parameter grounding identity mismatch: census requires " +
                            "${required.getValue("class").jsonPrimitive.content}.${required.getValue("method").jsonPrimitive.content}, found " +
                            "${actual?.get("class")?.jsonPrimitive?.content}.${actual?.get("method")?.jsonPrimitive?.content}"
                    )
                )
            }
        }

        // Source-traceable mapping edges with source, outcome and grounding
        // identity. Drift on any side fails even when IDs and reciprocity
        // hold; so does swapping only the runnable test references.
        for (edge in obligation["requiredMappings"]?.jsonArray ?: JsonArray(emptyList())) {
            val obj = edge.jsonObject
            val elementId = obj.getValue("element").jsonPrimitive.content
            val caseId = obj.getValue("case").jsonPrimitive.content
            val element = family["elements"]?.jsonArray
                ?.firstOrNull { it.jsonObject.getValue("id").jsonPrimitive.content == elementId }
                ?.jsonObject
            val elementCovers = element?.stringList("coveredBy")?.contains(caseId) == true
            val caseLists = casesById[caseId]?.stringList("elementIds")?.contains(elementId) == true
            if (!elementCovers || !caseLists) {
                findings.add(
                    Finding(
                        FindingCodes.OBLIGATION_MAPPING, "$familyId/$elementId->$caseId",
                        "census requires the mapping edge element '$elementId' -> case '$caseId' " +
                            "(element covers: $elementCovers, case lists: $caseLists)"
                    )
                )
                continue
            }
            val sourceDrift = obj.getValue("source").jsonPrimitive.content != (element?.getValue("name")?.jsonPrimitive?.content ?: "")
            val outcomeDrift = obj.getValue("outcome").jsonPrimitive.content != (casesById[caseId]?.getValue("title")?.jsonPrimitive?.content ?: "")
            if (sourceDrift || outcomeDrift) {
                findings.add(
                    Finding(
                        FindingCodes.OBLIGATION_MAPPING, "$familyId/$elementId->$caseId",
                        "mapping edge identity drift: census source '${obj.getValue("source").jsonPrimitive.content}' vs element '${element?.getValue("name")?.jsonPrimitive?.content}', " +
                            "census outcome '${obj.getValue("outcome").jsonPrimitive.content}' vs case title '${casesById[caseId]?.getValue("title")?.jsonPrimitive?.content}'"
                    )
                )
            }
            val requiredGrounding = obj["grounding"]?.jsonObject
            if (requiredGrounding != null) {
                val case = casesById[caseId] ?: continue
                if (case.getValue("status").jsonPrimitive.content == "grounded") {
                    val actual = case["grounding"]?.jsonObject
                    val sameClass = actual?.get("class")?.jsonPrimitive?.content == requiredGrounding.getValue("class").jsonPrimitive.content
                    val sameMethod = actual?.get("method")?.jsonPrimitive?.content == requiredGrounding.getValue("method").jsonPrimitive.content
                    if (!sameClass || !sameMethod) {
                        findings.add(
                            Finding(
                                FindingCodes.OBLIGATION_MAPPING, "$familyId/$elementId->$caseId",
                                "mapping edge grounding identity mismatch: census requires " +
                                    "${requiredGrounding.getValue("class").jsonPrimitive.content}." +
                                    "${requiredGrounding.getValue("method").jsonPrimitive.content}, found " +
                                    "${actual?.get("class")?.jsonPrimitive?.content}.${actual?.get("method")?.jsonPrimitive?.content}"
                            )
                        )
                    }
                }
            }
        }
    }

    /**
     * Census sharedRun groups: once ANY listed slot is green, every member
     * must carry green evidence bound to ONE execution identity — compared
     * as a TYPED (run, device) tuple, never a joined string — and every
     * member must bind the CALLER-approved predecessor artifact digest.
     * Without an approved context this fails closed.
     */
    private fun checkSharedRuns(familyId: String, cases: List<JsonObject>, obligation: JsonObject?, approvedArtifact: String?, findings: MutableList<Finding>) {
        val shared = obligation?.get("sharedRun")?.jsonObject ?: return
        val casesById = cases.associateBy { it.getValue("id").jsonPrimitive.content }
        for ((caseId, membersEl) in shared) {
            val memberIds = membersEl.jsonArray.map { it.jsonPrimitive.content }
            val case = casesById[caseId] ?: continue
            val evidence = case["evidence"]?.jsonArray?.map { it.jsonObject } ?: emptyList()
            data class Exec(val run: String?, val device: String?, val artifact: String?)
            val execsByParam = memberIds.associateWith { memberId ->
                evidence.filter {
                    it["parameterId"]?.jsonPrimitive?.content == memberId &&
                        it["result"]?.jsonPrimitive?.content == "pass"
                }.map {
                    Exec(
                        it["run"]?.jsonPrimitive?.content,
                        it["device"]?.jsonPrimitive?.content,
                        it["predecessorArtifact"]?.jsonPrimitive?.content,
                    )
                }
            }
            if (execsByParam.values.all { it.isEmpty() }) continue
            if (approvedArtifact == null) {
                findings.add(
                    Finding(FindingCodes.UNSHARED_EXECUTION, "$familyId/$caseId", "no independently approved predecessor artifact was supplied by the caller, so a shared execution cannot be validated")
                )
            }
            for (memberId in memberIds) {
                val execs = execsByParam[memberId].orEmpty()
                if (execs.isEmpty()) {
                    findings.add(
                        Finding(FindingCodes.UNSHARED_EXECUTION, "$familyId/$caseId/$memberId", "shared-execution sibling is green but this slot has no bound evidence")
                    )
                    continue
                }
                if (approvedArtifact != null && execs.any { it.artifact != approvedArtifact }) {
                    findings.add(
                        Finding(FindingCodes.UNSHARED_EXECUTION, "$familyId/$caseId/$memberId", "slot does not bind the independently approved predecessor artifact")
                    )
                }
                val distinct = execs.map { it.run to it.device }.toSet()
                if (distinct.size > 1) {
                    findings.add(
                        Finding(FindingCodes.UNSHARED_EXECUTION, "$familyId/$caseId/$memberId", "slot spans multiple execution tuples: $distinct")
                    )
                }
            }
            val identities = execsByParam.values.filter { it.isNotEmpty() }.map { execs -> execs.map { it.run to it.device }.toSet() }
            val first = identities.firstOrNull()?.firstOrNull()
            if (first != null && identities.any { it != setOf(first) }) {
                findings.add(
                    Finding(FindingCodes.UNSHARED_EXECUTION, "$familyId/$caseId", "shared-execution members bind different execution tuples: $identities")
                )
            }
        }
    }

    private data class AssertionSpec(
        val id: String,
        val expectedOutcome: String?,
        val byParameter: Map<String, String>,
        val parameter: String?,
    )

    private fun checkCase(
        case: JsonObject,
        familyId: String,
        globalElementIds: Set<String>,
        globalCaseIds: MutableSet<String>,
        parameterIds: List<String>,
        mustStayOpen: Map<String, String>,
        requiredLocales: Map<String, List<String>>,
        approvedPredecessorArtifact: String?,
        findings: MutableList<Finding>,
    ) {
        val caseId = case["id"]?.jsonPrimitive?.content ?: return
        val location = caseId
        if (!caseId.matches(CASE_ID) || !caseId.startsWith("$familyId.c")) {
            findings.add(Finding(FindingCodes.INVALID_ID, caseId, "case ID must match <familyId>.c<n> under '$familyId'"))
        }
        if (!globalCaseIds.add("$familyId|$caseId")) findings.add(Finding(FindingCodes.DUPLICATE_ID, caseId, "duplicate case ID"))

        val status = case["status"]?.jsonPrimitive?.content
        val result = case["result"]?.jsonPrimitive?.content
        val locales = case.stringList("locales")
        if (status == null || status !in caseStatuses) findings.add(Finding(FindingCodes.INVALID_STATUS_RESULT, location, "unknown case status '$status'"))
        if (result == null || result !in results) findings.add(Finding(FindingCodes.INVALID_STATUS_RESULT, location, "unknown case result '$result'"))
        if (status == "open" && result != "open") {
            findings.add(Finding(FindingCodes.INVALID_STATUS_RESULT, location, "open case must keep result=open until grounded (found '$result')"))
        }
        if (locales.isEmpty()) findings.add(Finding(FindingCodes.INVALID_STATUS_RESULT, location, "case declares no locales"))
        // Census-pinned required locales: the locale list is NOT taken from
        // the case under validation — reducing coverage (e.g. dropping RU)
        // fails against the independently pinned requirement.
        requiredLocales[caseId]?.let { pinned ->
            if (locales != pinned) {
                findings.add(
                    Finding(FindingCodes.OBLIGATION_LOCALE, location,
                        "census requires locales $pinned; the case declares $locales")
                )
            }
        }

        val caseFirstRunnable = case["firstRunnable"]?.jsonPrimitive?.content
        if (caseFirstRunnable == null) {
            findings.add(Finding(FindingCodes.MISSING_FIRST_RUNNABLE, location, "case has no firstRunnable activation entry"))
        } else if (!caseFirstRunnable.matches(PACKAGE_ID)) {
            findings.add(Finding(FindingCodes.INVALID_ACTIVATION, location, "firstRunnable '$caseFirstRunnable' is not a package ID (D\\d\\d)"))
        }

        val elementIds = case.stringList("elementIds")
        if (elementIds.isEmpty()) findings.add(Finding(FindingCodes.ORPHAN_CASE, location, "case maps to no element"))
        for (elementId in elementIds) {
            if (!elementId.startsWith("$familyId.e") || elementId !in globalElementIds) {
                findings.add(Finding(FindingCodes.UNKNOWN_CASE_REFERENCE, location, "elementIds reference unknown element '$elementId'"))
            }
        }

        // Structured assertions: each required assertion carries ITS OWN
        // whole trusted outcome (or one per parameter). Unstructured string
        // assertions fail closed.
        val assertionSpecs = (case["requiredAssertions"]?.jsonArray ?: JsonArray(emptyList())).mapNotNull { el ->
            when (el) {
                is JsonObject -> {
                    val id = el.getValue("id").jsonPrimitive.content
                    val outcome = el["expectedOutcome"]?.jsonPrimitive?.content
                    val byParameterEl = el["expectedOutcomesByParameter"]?.jsonObject
                    val byParameter = byParameterEl?.mapValues { it.value.jsonPrimitive.content } ?: emptyMap()
                    val scopedParameter = el["parameter"]?.jsonPrimitive?.content
                    // CLOSED schema: scalar and map are MUTUALLY EXCLUSIVE.
                    // A map must be nonempty; a scalar must be nonblank.
                    if (outcome != null && byParameterEl != null) {
                        findings.add(
                            Finding(FindingCodes.INVALID_ASSERTION_ID, location,
                                "assertion '$id' declares both expectedOutcome and expectedOutcomesByParameter: the schema is closed and mutually exclusive")
                        )
                        return@mapNotNull null
                    }
                    if (outcome == null && byParameterEl == null) {
                        findings.add(
                            Finding(FindingCodes.INVALID_ASSERTION_ID, location,
                                "assertion '$id' declares no trusted expected outcome")
                        )
                        return@mapNotNull null
                    }
                    if (byParameterEl != null && byParameter.isEmpty()) {
                        findings.add(
                            Finding(FindingCodes.INVALID_ASSERTION_ID, location,
                                "assertion '$id' declares an empty expectedOutcomesByParameter map")
                        )
                        return@mapNotNull null
                    }
                    AssertionSpec(id, outcome, byParameter, scopedParameter)
                }
                else -> {
                    findings.add(
                        Finding(FindingCodes.INVALID_ASSERTION_ID, location, "assertion '$el' is unstructured: it declares no trusted expected outcome")
                    )
                    null
                }
            }
        }
        val assertionSet = assertionSpecs.map { it.id }.toSet()
        if (status == "grounded" && assertionSet.isEmpty()) {
            findings.add(Finding(FindingCodes.MISSING_REQUIRED_ASSERTIONS, location, "grounded case declares no required assertions"))
        }
        for (spec in assertionSpecs) {
            if (!spec.id.matches(ASSERTION_ID) || !spec.id.startsWith("$caseId.a")) {
                findings.add(Finding(FindingCodes.INVALID_ASSERTION_ID, location, "assertion '${spec.id}' violates <caseId>.a<n> for $caseId"))
            }
            if (spec.expectedOutcome == null && spec.byParameter.isEmpty()) {
                findings.add(Finding(FindingCodes.INVALID_ASSERTION_ID, location, "assertion '${spec.id}' declares no trusted expected outcome"))
            }
        }
        if (assertionSpecs.size != assertionSet.size) {
            findings.add(Finding(FindingCodes.INVALID_ASSERTION_ID, location, "duplicate required assertion IDs"))
        }

        val grounding = case["grounding"] as? JsonObject
        if (grounding != null) checkGrounding(location, grounding, findings)


        val evidence = case["evidence"]?.jsonArray?.map { it.jsonObject } ?: emptyList()
        val hasParameters = parameterIds.isNotEmpty()
        val lockedOpen = caseId in mustStayOpen
        // Stay-open (fail closed, RECURSIVE): a production-evidence case
        // stays fully OPEN — status open, result open, no grounding, every
        // parameter open and ungrounded, and NO evidence records anywhere on
        // the case — until EXTERNALLY TRUSTED signed execution evidence is
        // independently supplied. The approved artifact context validates
        // execution identity elsewhere; it can NEVER allow grounded/pass or
        // partial execution evidence here, and any grounding is by
        // definition wrong-scope until a real signed-run test exists.
        if (lockedOpen) {
            val deviations = mutableListOf<String>()
            if (status != "open") deviations += "status '$status'"
            if (result != "open") deviations += "result '$result'"
            if (grounding != null) deviations += "grounding ${grounding["class"]?.jsonPrimitive?.content}.${grounding["method"]?.jsonPrimitive?.content}"
            for (parameter in case["parameters"]?.jsonArray?.map { it.jsonObject } ?: emptyList()) {
                val parameterId = parameter.getValue("id").jsonPrimitive.content
                val parameterResult = parameter["result"]?.jsonPrimitive?.content
                if (parameterResult != "open") deviations += "parameter '$parameterId' result '$parameterResult'"
                if (parameter["grounding"] != null) deviations += "parameter '$parameterId' carries grounding"
                // Parameter-level evidence is forged execution evidence too:
                // the checker reads it independently of the case-level array.
                if ((parameter["evidence"]?.jsonArray?.size ?: 0) > 0) {
                    findings.add(
                        Finding(FindingCodes.CASE_MUST_STAY_OPEN, "$location/$parameterId/evidence",
                            "locked-open case carries parameter-level execution evidence (${parameter["evidence"]?.jsonArray?.size} record(s)): " +
                                "the signed-run requirement is not yet externally supplied")
                    )
                }
            }
            if (deviations.isNotEmpty()) {
                findings.add(
                    Finding(FindingCodes.CASE_MUST_STAY_OPEN, location,
                        "case must stay open with no JVM grounding and no execution evidence until externally trusted signed " +
                            "execution evidence is supplied (${mustStayOpen[caseId]}); deviations: ${deviations.joinToString()}")
                )
            }
        }

        for (parameter in case["parameters"]?.jsonArray?.map { it.jsonObject } ?: emptyList()) {
            val parameterId = parameter.getValue("id").jsonPrimitive.content
            val parameterLocation = "$location/$parameterId"
            val parameterResult = parameter["result"]?.jsonPrimitive?.content
            if (parameterResult == null) {
                findings.add(Finding(FindingCodes.MISSING_PARAMETER_RESULT, parameterLocation, "parameter instance carries no result"))
                continue
            }
            if (parameterResult !in results) {
                findings.add(Finding(FindingCodes.INVALID_STATUS_RESULT, parameterLocation, "unknown parameter result '$parameterResult'"))
            }
            if (parameterResult in ignoredResults) findings.add(Finding(FindingCodes.IGNORED_RESULT, parameterLocation, "ignored/skipped results cannot close a case"))
            if (parameterResult == "pass" && assertionSet.isEmpty()) {
                findings.add(
                    Finding(FindingCodes.UNEVIDENCED_GREEN, parameterLocation, "green parameter has an empty required assertion set on its case: no assertion is proven")
                )
            }
            val parameterFirstRunnable = parameter["firstRunnable"]?.jsonPrimitive?.content
            if (parameterFirstRunnable != null) {
                if (!parameterFirstRunnable.matches(PACKAGE_ID)) {
                    findings.add(Finding(FindingCodes.INVALID_ACTIVATION, parameterLocation, "per-variant firstRunnable '$parameterFirstRunnable' is not a package ID"))
                } else if (caseFirstRunnable != null &&
                    parameterFirstRunnable.drop(1).toInt() < caseFirstRunnable.drop(1).toInt()
                ) {
                    findings.add(
                        Finding(FindingCodes.INVALID_ACTIVATION, parameterLocation, "per-variant activation $parameterFirstRunnable precedes the case activation $caseFirstRunnable")
                    )
                }
            }
            if (parameterResult == "pass") {
                val missing = missingCoverage(evidence, assertionSpecs, locales, parameterId)
                if (missing.isNotEmpty()) {
                    findings.add(Finding(FindingCodes.UNEVIDENCED_GREEN, parameterLocation, "green parameter result lacks passing evidence for $missing"))
                }
            }
            if (parameterResult == "fail" && parameter["defect"] == null) {
                findings.add(Finding(FindingCodes.UNRECORDED_DEFECT, parameterLocation, "failed parameter without a defect record"))
            }
            (parameter["grounding"] as? JsonObject)?.let { checkGrounding(parameterLocation, it, findings) }
        }

        if (result in ignoredResults) findings.add(Finding(FindingCodes.IGNORED_RESULT, location, "ignored/skipped results cannot close a case"))
        if (result == "pass" && assertionSet.isEmpty()) {
            findings.add(Finding(FindingCodes.UNEVIDENCED_GREEN, location, "green case has an empty required assertion set: no assertion is proven"))
        }
        if (result == "pass") {
            val missing = mutableListOf<String>()
            for (spec in assertionSpecs) {
                // A parameter-scoped assertion covers exactly its own slot;
                // a generic assertion covers every parameter.
                val effectiveScopes = if (hasParameters) (spec.parameter?.let { listOf(it) } ?: parameterIds) else listOf<String?>(null)
                for (locale in locales) {
                    for (scope in effectiveScopes) {
                        val covered = evidence.any { record ->
                            record["assertionId"]?.jsonPrimitive?.content == spec.id &&
                                record["result"]?.jsonPrimitive?.content == "pass" &&
                                record["locale"]?.jsonPrimitive?.content == locale &&
                                (scope == null || record["parameterId"]?.jsonPrimitive?.content == scope)
                        }
                        if (!covered) missing += "${spec.id}/$locale/${scope ?: "case"}"
                    }
                }
            }
            if (evidence.isEmpty() || missing.isNotEmpty()) {
                findings.add(Finding(FindingCodes.UNEVIDENCED_GREEN, location, "green case result lacks passing evidence for $missing"))
            }
            for (parameterId in parameterIds) {
                val unresolved = case["parameters"]?.jsonArray?.any {
                    it.jsonObject.getValue("id").jsonPrimitive.content == parameterId &&
                        it.jsonObject.getValue("result").jsonPrimitive.content != "pass"
                } == true
                if (unresolved) {
                    findings.add(Finding(FindingCodes.UNEVIDENCED_GREEN, "$location/$parameterId", "green case still carries a non-pass parameter instance"))
                }
            }
        }
        if (result == "fail" && case["defect"] == null) {
            findings.add(Finding(FindingCodes.UNRECORDED_DEFECT, location, "failed case without a defect record"))
        }

        for (record in evidence) checkEvidence(caseId, assertionSpecs, assertionSet, locales, hasParameters, parameterIds, record, frozenTreeDigest, lockedOpen, findings)
    }

    /**
     * Required assertion × locale pairs with no passing record bound to
     * [parameterId]. Parameter-scoped assertions are only required for (and
     * only satisfiable by) their own slot.
     */
    private fun missingCoverage(evidence: List<JsonObject>, assertionSpecs: List<AssertionSpec>, locales: List<String>, parameterId: String): List<String> {
        val missing = mutableListOf<String>()
        for (spec in assertionSpecs) {
            if (spec.parameter != null && spec.parameter != parameterId) continue
            for (locale in locales) {
                val covered = evidence.any { record ->
                    record["assertionId"]?.jsonPrimitive?.content == spec.id &&
                        record["result"]?.jsonPrimitive?.content == "pass" &&
                        record["locale"]?.jsonPrimitive?.content == locale &&
                        record["parameterId"]?.jsonPrimitive?.content == parameterId
                }
                if (!covered) missing += "${spec.id}/$locale"
            }
        }
        return missing
    }

    private fun checkEvidence(
        caseId: String,
        assertionSpecs: List<AssertionSpec>,
        assertionSet: Set<String>,
        locales: List<String>,
        hasParameters: Boolean,
        parameterIds: List<String>,
        record: JsonObject,
        frozenTreeDigest: String?,
        lockedOpen: Boolean,
        findings: MutableList<Finding>,
    ) {
        // Strict typed read: the field must be a JSON string, not null, not
        // blank. Numbers, booleans and JSON null are invalid observations.
        fun typedString(field: String): String? {
            val element = record[field] ?: return null
            if (element !is JsonPrimitive || element.isString == false) return null
            val value = element.content
            return if (value.isBlank()) null else value
        }
        val location = "$caseId/evidence"
        val assertionId = typedString("assertionId")
        if (assertionId == null || assertionId !in assertionSet) {
            findings.add(Finding(FindingCodes.INVALID_EVIDENCE, location, "evidence binds unknown assertion '$assertionId'"))
        }
        val recordResult = record["result"]?.jsonPrimitive?.content
        if (recordResult !in setOf("pass", "fail")) {
            findings.add(Finding(FindingCodes.INVALID_EVIDENCE, location, "evidence result must be pass or fail"))
        }
        val expectedOutcome = typedString("expectedOutcome")
        val observedOutcome = typedString("observedOutcome")
        val locale = typedString("locale")
        if (locale == null || locale !in locales) {
            findings.add(Finding(FindingCodes.INVALID_EVIDENCE, location, "evidence locale is missing, not a string, or not one of the case locales $locales"))
        }
        for (field in listOf("expectedOutcome", "observedOutcome", "nodeId", "nodeState", "run", "device")) {
            if (typedString(field) == null) {
                findings.add(Finding(FindingCodes.INVALID_EVIDENCE, location, "evidence field '$field' is missing, not a string, or blank"))
            }
        }
        val capture = record["capture"]?.jsonObject
        val captureDigest = capture?.get("digest")
        if (capture == null || captureDigest == null || captureDigest !is JsonPrimitive ||
            captureDigest.isString == false || captureDigest.content.isBlank()
        ) {
            findings.add(Finding(FindingCodes.INVALID_EVIDENCE, location, "evidence capture digest is missing, not a string, or blank"))
        }
        var boundParameterId: String? = null
        if (hasParameters) {
            val parameterId = typedString("parameterId")
            if (parameterId == null || parameterId !in parameterIds) {
                findings.add(
                    Finding(FindingCodes.INVALID_EVIDENCE, location, "evidence attached to parameter '$parameterId' which the case does not declare (wrong-variant evidence)")
                )
            } else {
                boundParameterId = parameterId
            }
            // Parameter-scoped assertions bind only to their own slot.
            val spec = assertionSpecs.firstOrNull { it.id == assertionId }
            if (spec != null && spec.parameter != null && spec.parameter != parameterId) {
                findings.add(
                    Finding(
                        FindingCodes.INVALID_EVIDENCE, location,
                        "assertion '$assertionId' is scoped to parameter '${spec.parameter}' but the evidence binds parameter '$parameterId'"
                    )
                )
            }
        }
        if (recordResult == "pass") {
            if (expectedOutcome != null && observedOutcome != null && expectedOutcome != observedOutcome) {
                findings.add(
                    Finding(FindingCodes.INVALID_EVIDENCE, location, "pass record without a supported comparison (expected '$expectedOutcome' vs observed '$observedOutcome')")
                )
            }
            // The expected outcome must be the SPECIFIC trusted outcome bound
            // to this assertion (and this parameter when parameterized). No
            // inference from unordered outcome lists.
            val spec = assertionSpecs.firstOrNull { it.id == assertionId }
            val trusted = when {
                spec == null -> null
                spec.byParameter.isNotEmpty() -> spec.byParameter[boundParameterId]
                else -> spec.expectedOutcome
            }
            val bound = expectedOutcome != null && trusted != null && expectedOutcome == trusted
            if (!bound) {
                val boundParameter = typedString("parameterId")
                findings.add(
                    Finding(
                        FindingCodes.INVALID_EVIDENCE, location,
                        "green record binds assertion '$assertionId' for parameter '$boundParameter' with expectedOutcome '$expectedOutcome' " +
                            "but its specific trusted outcome is '$trusted'"
                    )
                )
            }
        }
        // Exact frozen tree binding against the CALLER-supplied context. A
        // missing context fails closed.
        val tree = typedString("tree")
        if (tree == null || frozenTreeDigest == null || tree != frozenTreeDigest) {
            findings.add(Finding(FindingCodes.STALE_EVIDENCE, location, "evidence tree digest is missing or does not match the independently frozen candidate identity"))
        }
        if (recordResult == "fail" && record["defect"] == null) {
            findings.add(Finding(FindingCodes.UNRECORDED_DEFECT, location, "failed evidence record without a defect reference"))
        }
        // A locked-open case carries NO execution evidence — regardless of
        // the record's status, validity, defect reference or tree binding.
        // Signed execution evidence arrives only through the externally
        // trusted channel, which flips the census gate itself.
        if (lockedOpen) {
            findings.add(
                Finding(FindingCodes.CASE_MUST_STAY_OPEN, location,
                    "locked-open case carries execution evidence (status '$recordResult'): the signed-run requirement is not yet externally supplied")
            )
        }
    }

    private fun checkGrounding(location: String, grounding: JsonObject, findings: MutableList<Finding>) {
        val source = grounding["source"]?.jsonPrimitive?.content
        val className = grounding["class"]?.jsonPrimitive?.content
        val method = grounding["method"]?.jsonPrimitive?.content
        if (source !in setOf("androidTest", "jvm") || className.isNullOrBlank() || method.isNullOrBlank()) {
            findings.add(Finding(FindingCodes.UNRESOLVED_GROUNDING, location, "malformed grounding (source/class/method required)"))
            return
        }
        val root = when (source) {
            "androidTest" -> androidTestRootOverride ?: File(moduleDir, "src/androidTest/java")
            else -> jvmTestRootOverride ?: File(moduleDir, "src/test/java")
        }
        val file = root.resolve(className.replace('.', '/') + ".kt")
        val text = if (file.isFile) file.readText() else null
        val simple = className.substringAfterLast('.')
        methodOwnerHint = simple
        // Lexical strip is fail closed: unsupported or uncertain source forms
        // make the grounding non-runnable offline; Android runner discovery
        // owns authoritative qualification.
        val clean = text?.let { stripKotlinLexical(it) }
        val inTree = clean != null &&
            clean.contains(Regex("""class\s+${Regex.escape(simple)}\b""")) &&
            isRunnableTestMethod(clean, method)
        val inSnapshot = snapshotContains(className, method)

        when {
            !inTree && !inSnapshot -> findings.add(Finding(FindingCodes.UNRESOLVED_GROUNDING, location, "$className.$method not found as a runnable test in the $source tree"))
            !inTree && inSnapshot -> findings.add(Finding(FindingCodes.STALE_GROUNDING, location, "$className.$method is in the snapshot but no longer a runnable test in the $source tree"))
            inTree && !inSnapshot -> findings.add(Finding(FindingCodes.SNAPSHOT_DRIFT, location, "$className.$method exists in the tree but is missing from android-test-entry-points.json"))
        }
    }

    /**
     * True when [method] is declared as a runnable JUnit test owned by the
     * grounded class: the NEAREST preceding anchored class declaration must
     * be the grounded class itself, its annotation block (walking over
     * trivia and multiline annotation bodies) must carry `@Test` with no
     * `@Ignore` in any form (qualified, aliased, same line), and the method
     * must not live inside a comment. Anything uncertain is rejected
     * offline; runner reconciliation remains the later gate.
     */
    private fun isRunnableTestMethod(text: String, method: String): Boolean {
        // String-literal aware (JSON fixture braces must not close a class
        // body early), then comment-aware. Strings first: stripping comments
        // first would dangle quotes on `//` inside string literals.
        val clean = stripComments(stripStringLiterals(text))
        val lines = clean.lines()
        val ignoreAliases = Regex("""import\s+org\.junit\.Ignore\s+as\s+(\w+)""")
            .findAll(clean).map { it.groupValues[1] }.toSet()
        // STRICT JUnit 4 resolution, conservatively bounded: the exact import
        // must exist UNshadowed in the fully stripped source (any
        // class/interface/annotation/typealias named `Test` in the file
        // shadows the import — rejected), the annotation must be the BARE
        // unqualified `@Test`, and the method must be a non-suspend
        // block-body returning Unit (or explicitly `: Unit`), zero-arg.
        // Qualified forms, wildcards, same-package fakes, suspend functions,
        // expression bodies and non-Unit returns are rejected — fail closed
        // on unsupported source; runner discovery owns authoritative
        // qualification.
        if (clean.contains(Regex("""(?m)^import\s+org\.junit\.Test$""")) == false) return false
        if (clean.contains(Regex(
            "(?m)^\\s*(?:(?:public|private|protected|internal|open|final|abstract|sealed|annotation|value|enum|data|fun|infix|inline|operator|tailrec|external|expect|actual)\\s+)*(?:class|interface|typealias)\\s+`?Test`?\\b"
        ))) return false
        // Inline shadow: an annotated declaration (`@Retention(...) annotation
        // class Test`) nested inside another class escapes line anchoring —
        // the keyword alternatives are searched UNANCHORED.
        if (clean.contains(Regex("(?:annotation\\s+class|fun\\s+interface|interface|typealias)\\s+`?Test`?\\b"))) return false
        // Known-runnable forms only: a `{` block body, an explicit `: Unit`
        // block body, or the project's canonical coroutine wrappers
        // `= runTest {` / `= runBlocking {` (kotlinx-coroutines entry points
        // keep the method a zero-arg JUnit4 test). Everything else —
        // expression bodies with other results (`: Int = 1`, `= 1`),
        // `suspend`, parameters, qualified annotations — remains uncertified
        // and rejected.
        val funRegex = Regex("""^\s*(?:override\s+)?fun\s+${Regex.escape(method)}\s*\(\s*\)(?:\s*:\s*Unit)?\s*(?:\{\s*$|=\s*runTest\s*\{\s*$|=\s*runBlocking\s*\{\s*$)""")
        val funIndex = lines.indexOfFirst { it.contains(funRegex) }
        if (funIndex < 0) return false
        val annotations = annotationBlock(lines, funIndex)
        // Exact JUnit annotation: the BARE unqualified `@Test` only (a
        // qualified `@org.junit.Test` or `@Owner.Test` cannot be proven to
        // resolve to JUnit offline — rejected; runner discovery owns
        // authoritative qualification). `@TestOnly` or any look-alike is not
        // @Test.
        if (annotations.none { line -> Regex("""^@Test\b""").containsMatchIn(line) }) return false
        // CONSERVATIVE GLOBAL Ignore rejection: a JUnit `Ignore` annotation
        // in ANY form (bare, qualified, aliased, multi-line arguments,
        // same-line) anywhere in the stripped source makes this file's
        // runnable status uncertain offline — fail closed for the grounding.
        // Android runner discovery owns authoritative qualification.
        if (clean.contains(IGNORE_ANNOTATION_UNANCHORED)) return false
        if (ignoreAliases.any { alias -> clean.contains(Regex("""@`?${Regex.escape(alias)}`?(?![\w`])""")) }) return false
        // Ownership: the method belongs to the NEAREST preceding anchored
        // class declaration, that class must be the grounded class itself,
        // and the method must sit INSIDE the class's braces — a top-level
        // copy after the class body is not a member.
        val anchoredClass = Regex("""^\s*(?:internal\s+|open\s+|abstract\s+|data\s+|sealed\s+)*class\s+\w+""")
        var ownerIndex: Int? = null
        for (i in funIndex - 1 downTo 0) {
            if (lines[i].contains(anchoredClass)) { ownerIndex = i; break }
        }
        val owner = ownerIndex ?: return false
        val ownerName = anchoredClass.find(lines[owner])?.value
            ?.substringAfter("class ")?.substringBefore('{')?.trim()
        if (ownerName.isNullOrBlank() || ownerName != methodOwnerHint) return false
        // Brace scope: find the class body's opening brace, then its match.
        var depth = 0
        var opened = false
        var classClose: Int? = null
        for (i in owner until lines.size) {
            for (ch in lines[i]) {
                if (ch == '{') { depth++; opened = true }
                if (ch == '}') { depth--; if (opened && depth == 0) classClose = i }
            }
            if (classClose != null) break
        }
        val close = classClose ?: return false // no class body → not a runnable member
        if (funIndex > close) return false    // declared after the class body ended
        val classAnnotations = annotationBlock(lines, owner)
        if (classAnnotations.any { isIgnoreAnnotation(it, ignoreAliases) }) return false
        return true
    }

    /**
     * Strips Kotlin lexical constructs we do not scan — comments (including
     * NESTED block comments), regular strings (with escapes), raw strings —
     * while preserving newlines so line-anchored checks stay valid, and
     * braces inside literals so class-body scope counting stays balanced.
     * Returns null on any lexical form this conservative scanner does not
     * support (unterminated string, stray comment closer); the caller fails
     * closed and actual runner discovery owns authoritative qualification.
     */
    private fun stripKotlinLexical(text: String): String? {
        val out = StringBuilder(text.length)
        var i = 0
        var blockDepth = 0
        var inLineComment = false
        var inBlockComment = false
        var inString = false
        var inRawString = false
        while (i < text.length) {
            val c = text[i]
            val next = if (i + 1 < text.length) text[i + 1] else ' '
            when {
                inLineComment -> {
                    if (c == '\n') { inLineComment = false; out.append('\n') }
                    i += 1
                }
                inBlockComment -> {
                    if (c == '/' && next == '*') { blockDepth += 1; out.append("  "); i += 2 }
                    else if (c == '*' && next == '/') {
                        blockDepth -= 1
                        out.append("  ")
                        i += 2
                        if (blockDepth == 0) inBlockComment = false
                    } else {
                        if (c == '\n') out.append('\n') else out.append(' ')
                        i += 1
                    }
                }
                inString -> {
                    when {
                        c == '\n' -> return null // unsupported: regular strings are single-line
                        c == '\\' -> { i += 2; out.append("  ") }
                        c == '"' -> { inString = false; out.append(' '); i += 1 }
                        else -> { i += 1; out.append(' ') }
                    }
                }
                inRawString -> {
                    if (text.startsWith("\"\"\"", i)) { inRawString = false; out.append("   "); i += 3 }
                    else {
                        if (c == '\n') out.append('\n') else out.append(' ')
                        i += 1
                    }
                }
                text.startsWith("\"\"\"", i) -> { inRawString = true; out.append("   "); i += 3 }
                c == '"' -> { inString = true; out.append(' '); i += 1 }
                c == '\'' -> {
                    // char literal: keep as spaces if well-formed, else fail closed
                    if (i + 2 < text.length && text[i + 2] == '\'') { out.append("   "); i += 3 }
                    else if (i + 3 < text.length && text[i + 1] == '\\' && text[i + 3] == '\'') { out.append("    "); i += 4 }
                    else return null
                }
                c == '/' && next == '/' -> { inLineComment = true; out.append("  "); i += 2 }
                c == '/' && next == '*' -> { blockDepth = 1; inBlockComment = true; out.append("  "); i += 2 }
                c == '*' && next == '/' -> return null // stray comment closer: unsupported
                c == '\n' -> { out.append('\n'); i += 1 }
                else -> { out.append(c); i += 1 }
            }
        }
        if (inString || inRawString || inBlockComment || inLineComment || blockDepth != 0) return null
        return out.toString()
    }

    private fun stripComments(text: String): String = stripKotlinLexical(text) ?: error("unsupported lexical form")

    private fun stripStringLiterals(text: String): String = stripKotlinLexical(text) ?: error("unsupported lexical form")

    /**
     * Conservative: an Ignore ANYWHERE in the annotation line — including a
     * same-line `@Test @Ignore("x")` — disqualifies. Alias forms come from
     * `import org.junit.Ignore as <Alias>`.
     */
    private fun isIgnoreAnnotation(line: String, ignoreAliases: Set<String>): Boolean {
        if (!line.startsWith("@")) return false
        if (IGNORE_ANNOTATION_UNANCHORED.containsMatchIn(line)) return true
        return ignoreAliases.any { alias -> line.contains(Regex("""@`?${Regex.escape(alias)}`?(?![\w`])""")) }
    }

    private fun annotationBlock(lines: List<String>, declarationIndex: Int): List<String> {
        val annotations = mutableListOf<String>()
        var i = declarationIndex - 1
        while (i >= 0) {
            val trimmed = lines[i].trim()
            when {
                trimmed.startsWith("@") -> annotations += trimmed
                trimmed.isEmpty() || trimmed.startsWith("//") ||
                    trimmed.startsWith("/*") || trimmed.startsWith("*") ||
                    trimmed.startsWith("\"") || trimmed == ")" -> Unit
                else -> break
            }
            i--
        }
        return annotations
    }

    private fun snapshotContains(className: String, method: String): Boolean {
        for (entry in snapshot?.get("entries")?.jsonArray ?: return false) {
            val obj = entry.jsonObject
            if (obj["class"]?.jsonPrimitive?.content == className) {
                for (candidate in obj["methods"]?.jsonArray ?: JsonArray(emptyList())) {
                    if (candidate.jsonPrimitive.content == method) return true
                }
            }
        }
        return false
    }

    private fun load(file: File, findings: MutableList<Finding>): JsonObject? {
        if (!file.isFile) {
            findings.add(Finding(FindingCodes.MISSING_FILE, file.path, "inventory file missing"))
            return null
        }
        return try {
            json.parseToJsonElement(file.readText()).jsonObject
        } catch (error: IllegalArgumentException) {
            findings.add(Finding(FindingCodes.MALFORMED_JSON, file.path, error.message ?: "unreadable JSON"))
            null
        }
    }

    private fun loadSet(file: File, arrayField: String, idField: String, findings: MutableList<Finding>): Set<String> {
        val root = load(file, findings) ?: return emptySet()
        return root[arrayField]?.jsonArray
            ?.mapNotNull { it.jsonObject[idField]?.jsonPrimitive?.content }
            ?.toSet()
            ?: emptySet()
    }

    private fun JsonObject.stringList(field: String): List<String> =
        (this[field] as? JsonArray)?.map { it.jsonPrimitive.content } ?: emptyList()

    companion object {
        private val ELEMENT_ID = Regex("""^D\d\d\.\d+\.e\d+$""")
        private val CASE_ID = Regex("""^D\d\d\.\d+\.c\d+$""")
        private val ASSERTION_ID = Regex("""^D\d\d\.\d+\.c\d+\.a\d+$""")
        private val PACKAGE_ID = Regex("""^D\d\d$""")
        // Backtick-tolerant: `@Ignore`, `@org.junit.`Ignore``, aliases — any
        // form is conservatively rejected offline.
        private val IGNORE_ANNOTATION_UNANCHORED = Regex("""@(?:[\w.]+\.)*`?Ignore`?(?![\w`]])""")
    }
}
