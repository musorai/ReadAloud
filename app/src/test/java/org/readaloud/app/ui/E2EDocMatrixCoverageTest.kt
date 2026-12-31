// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui

import java.io.File
import java.lang.reflect.Modifier
import org.junit.Assert.assertTrue
import org.junit.Test

internal data class ProductionTagObject(
    val name: String,
    val constants: Map<String, String>,
)

private data class SourceTagObject(
    val className: String,
    val name: String,
    val declaredConstants: Set<String>,
)

private val packagePattern = Regex("(?m)^\\s*package\\s+([A-Za-z_]\\w*(?:\\.[A-Za-z_]\\w*)*)")
private val tagObjectPattern = Regex("(?m)^\\s*(?:data\\s+)?object\\s+([A-Za-z_]\\w*Tags)\\b")
private val constantPattern = Regex(
    "(?m)^\\s*(?:(public|internal|private|protected)\\s+)?const\\s+val\\s+([A-Za-z_]\\w*)\\b",
)

private fun sourceRoot(): File {
    val workingDirectory = File(System.getProperty("user.dir") ?: ".")
    return listOf(
        File(workingDirectory, "src/main/java"),
        File(workingDirectory, "app/src/main/java"),
    ).firstOrNull(File::isDirectory)
        ?: error("Cannot discover production Kotlin source from $workingDirectory")
}

private fun objectBody(source: String, declaration: MatchResult): String {
    val openingBrace = source.indexOf('{', declaration.range.last)
    check(openingBrace >= 0) { "Tag object has no body: ${declaration.value}" }
    var depth = 0
    for (index in openingBrace until source.length) {
        when (source[index]) {
            '{' -> depth++
            '}' -> {
                depth--
                if (depth == 0) return source.substring(openingBrace + 1, index)
            }
        }
    }
    error("Unclosed tag object: ${declaration.value}")
}

private fun sourceTagObjects(): List<SourceTagObject> = sourceRoot().walkTopDown()
    .filter { it.isFile && it.extension == "kt" }
    .flatMap { file ->
        val source = file.readText()
        val packageName = packagePattern.find(source)?.groupValues?.get(1)
            ?: error("No package declaration in ${file.path}")
        tagObjectPattern.findAll(source).map { declaration ->
            val name = declaration.groupValues[1]
            val declaredConstants = constantPattern.findAll(objectBody(source, declaration))
                .filter { it.groupValues[1].isEmpty() || it.groupValues[1] == "public" }
                .map { it.groupValues[2] }
                .toSet()
            SourceTagObject("$packageName.$name", name, declaredConstants)
        }
    }
    .toList()

internal fun discoverProductionTagObjects(): List<ProductionTagObject> = sourceTagObjects()
    .mapNotNull { sourceObject ->
        val type = try {
            Class.forName(sourceObject.className)
        } catch (failure: ReflectiveOperationException) {
            throw AssertionError("Cannot reflect declared tag object ${sourceObject.className}", failure)
        }
        sourceObject.declaredConstants.forEach { name ->
            try {
                type.getField(name)
            } catch (failure: NoSuchFieldException) {
                throw AssertionError("Missing reflected constant ${sourceObject.className}.$name", failure)
            }
        }
        val fields = type.fields.filter { field ->
            Modifier.isPublic(field.modifiers) &&
                Modifier.isStatic(field.modifiers) &&
                Modifier.isFinal(field.modifiers) &&
                field.type == String::class.java
        }
        val undeclaredFields = fields.map { it.name }.toSet() - sourceObject.declaredConstants
        check(undeclaredFields.isEmpty()) {
            "Reflected constants absent from source inventory for ${sourceObject.className}: $undeclaredFields"
        }
        if (fields.isEmpty()) return@mapNotNull null
        ProductionTagObject(
            name = sourceObject.name,
            constants = fields.associate { field -> field.name to field.get(null) as String },
        )
    }
    .sortedBy { it.name }

internal fun controlMatrixDocumentation(): String {
    val workingDirectory = File(System.getProperty("user.dir") ?: ".")
    val document = listOf(
        File(workingDirectory, "../docs/e2e-testing.md"),
        File(workingDirectory, "docs/e2e-testing.md"),
    ).firstOrNull(File::isFile)
        ?: error("Cannot resolve docs/e2e-testing.md from $workingDirectory")
    return document.readText()
}

class E2EDocMatrixCoverageTest {
    @Test
    fun everyProductionTagConstantAppearsInControlMatrix() {
        val documentation = controlMatrixDocumentation()
        val roster = documentation.substringAfter("## Production tag constant control matrix", "")
        assertTrue("Missing production tag constant control-matrix appendix", roster.isNotBlank())

        val objects = discoverProductionTagObjects()
        assertTrue("No production tag objects discovered", objects.isNotEmpty())
        objects.forEach { tagObject ->
            assertTrue("Missing ${tagObject.name} roster row", roster.contains("`${tagObject.name}`"))
            tagObject.constants.forEach { (field, value) ->
                assertTrue(
                    "Missing ${tagObject.name}.$field literal `$value` from docs/e2e-testing.md",
                    roster.contains("`$value`"),
                )
            }
        }
    }
}
