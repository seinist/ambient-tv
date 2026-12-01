package com.ambient.tv.games

import java.io.File
import java.nio.file.Files
import org.junit.Test

class GameCoreSlotLookupTest {
    private val id = "fixture"
    private val name = "${id}_libretro_android.so"
    private enum class State { MISSING, FOREIGN, DAMAGED, VALID, SYMLINK }

    @Test fun lookupPreservesFallbackOrderAndEvaluatesEachCandidateAtMostOnce() {
        for (currentState in State.entries) for (legacyState in State.entries) {
            val root = Files.createTempDirectory("core-slot-lookup").toFile()
            try {
                val current = File(root, "current").apply { mkdir() }
                val legacy = File(root, "legacy").apply { mkdir() }
                val unrelated = File(root, "unrelated.so").apply { writeText("valid") }
                fun setup(dir: File, state: State) {
                    if (state == State.MISSING) return
                    val binary = File(dir, name)
                    if (state == State.SYMLINK) Files.createSymbolicLink(binary.toPath(), unrelated.toPath())
                    else binary.writeText(if (state == State.VALID) "valid" else "invalid")
                    File(dir, "$id.json").writeText(if (state == State.FOREIGN) "other" else "buildbot")
                }
                setup(current, currentState)
                setup(legacy, legacyState)
                val reads = mutableMapOf<File, Int>()
                val validations = mutableMapOf<File, Int>()
                var legacyCreated = 0
                fun lookup(dir: File) = CoreSlotLookup(dir, id, { metadata ->
                    reads[dir] = (reads[dir] ?: 0) + 1
                    metadata.takeIf { it.isFile }?.readText()
                }, { binary ->
                    validations[dir] = (validations[dir] ?: 0) + 1
                    binary.readText() == "valid"
                })
                val selected = selectBuildbotCoreSlot(lookup(current), { legacyCreated++; lookup(legacy) }) {
                    it.info == "buildbot"
                }
                val expected = when {
                    currentState == State.VALID -> current
                    legacyState == State.VALID -> legacy
                    currentState == State.DAMAGED -> current
                    legacyState == State.DAMAGED -> legacy
                    else -> current
                }
                check(selected.binary.parentFile == expected)
                repeat(5) {
                    if (selected.regular && selected.info == "buildbot") {
                        check(selected.compatible == ((if (expected == current) currentState else legacyState) == State.VALID))
                    }
                }
                check(reads.values.all { it == 1 })
                check(validations.values.all { it == 1 })
                if (currentState == State.VALID) {
                    check(legacyCreated == 0)
                    check(legacy !in reads && legacy !in validations)
                } else check(legacyCreated == 1)
                if (currentState == State.SYMLINK) check(current !in reads && current !in validations)
                if (legacyState == State.SYMLINK) check(legacy !in reads && legacy !in validations)
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun freshOperationObservesReplacedMetadataAndBinary() {
        val root = Files.createTempDirectory("core-slot-reopen").toFile()
        try {
            val file = File(root, name).apply { writeText("old") }
            val metadata = File(root, "$id.json").apply { writeText("buildbot") }
            fun lookup() = CoreSlotLookup(root, id, File::readText) { it.readText() == "old" }
            val first = lookup()
            check(first.regular && first.compatible && first.info == "buildbot")
            file.writeText("new")
            metadata.writeText("other")
            val next = lookup()
            check(next.regular && !next.compatible && next.info == "other")
            check(first.compatible && first.info == "buildbot")
        } finally { root.deleteRecursively() }
    }
}
