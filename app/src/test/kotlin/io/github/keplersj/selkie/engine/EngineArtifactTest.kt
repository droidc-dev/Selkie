package io.github.keplersj.selkie.engine

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.PosixFilePermission
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EngineArtifactTest {
    @get:Rule val tmp = TemporaryFolder()
    private val digest = "sha256:" + "a".repeat(64)
    private val ref get() = "registry.example/engine@$digest"
    private val env get() = EngineEnv(tmp.root, tmp.root, tmp.root, 1, 1)
    private val store get() = EngineStore(env.enginesDir)
    private val names = listOf("libdroidc.so", "libdroidc-guest.so", "libcgshim.so", "libifshim.so", "libusbshim.so")

    private fun annotations(
        value: kotlinx.serialization.json.JsonElement = JsonPrimitive("1"),
        minSelkie: kotlinx.serialization.json.JsonElement? = JsonPrimitive("0.1.0-mvp.1"),
    ) = JsonObject(buildMap {
        put("io.github.droidc.host-link.protocol", value)
        if (minSelkie != null) put("io.github.droidc.selkie.min-version", minSelkie)
    })

    private fun populate(args: List<String>, omit: String? = null) {
        val dest = File(args.last())
        assertFalse(dest.exists())
        assertTrue(dest.mkdirs())
        names.filterNot { it == omit }.forEach { File(dest, it).writeText(it) }
    }

    @Test fun onlyAcceptsDigestPinnedSafeReferences() {
        assertEquals(digest, EngineArtifact.digestOf(ref))
        for (r in listOf("registry.example/engine:latest", "registry.example/engine@sha256:ABC",
            "--dest@$digest", "registry.example/../engine@$digest", "registry.example/engine@$digest\n")) {
            assertNull(r, EngineArtifact.digestOf(r))
        }
    }

    @Test fun pullsIntoAbsentDestinationAndSealsWithoutActivating() = runBlocking {
        val artifact = EngineArtifact(env)
        val result = artifact.stage(ref) { args ->
            assertEquals(listOf("artifact", "pull", ref, "--dest"), args.dropLast(1))
            populate(args)
            DroidcOutcome.Success(annotations())
        }
        assertEquals(digest, result)
        assertNull(store.current())
        val guest = File(store.dirFor(digest), "libdroidc-guest.so")
        val guestMode = Files.getPosixFilePermissions(guest.toPath())
        assertTrue(guestMode.containsAll(setOf(PosixFilePermission.OWNER_EXECUTE,
            PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.OTHERS_EXECUTE)))
        for (f in listOf(store.dirFor(digest)) + names.map { File(store.dirFor(digest), it) }) {
            assertFalse(Files.getPosixFilePermissions(f.toPath()).any {
                it in setOf(PosixFilePermission.OWNER_WRITE, PosixFilePermission.GROUP_WRITE, PosixFilePermission.OTHERS_WRITE)
            })
        }
        store.prune(emptySet())
    }

    @Test fun publicationSeesASealedTreeAndDoesNotFollowSymlinks() = runBlocking {
        val outside = File(tmp.root, "outside").apply { writeText("keep") }
        val outsideMode = Files.getPosixFilePermissions(outside.toPath())
        var published = false
        val artifact = EngineArtifact(env, store) { staging, target ->
            assertFalse(Files.exists(target))
            for (file in listOf(staging.toFile(), File(staging.toFile(), "nested"),
                File(staging.toFile(), "nested/data")) + names.map { File(staging.toFile(), it) }) {
                assertFalse(Files.getPosixFilePermissions(file.toPath()).any {
                    it in setOf(PosixFilePermission.OWNER_WRITE, PosixFilePermission.GROUP_WRITE, PosixFilePermission.OTHERS_WRITE)
                })
            }
            assertEquals(outsideMode, Files.getPosixFilePermissions(outside.toPath()))
            Files.move(staging, target, ATOMIC_MOVE)
            published = true
        }
        artifact.stage(ref) { args ->
            populate(args)
            val dir = File(args.last())
            File(dir, "nested").mkdir()
            File(dir, "nested/data").writeText("data")
            Files.createSymbolicLink(File(dir, "link").toPath(), outside.toPath())
            DroidcOutcome.Success(annotations())
        }
        assertTrue(published)
        assertEquals(outsideMode, Files.getPosixFilePermissions(outside.toPath()))
        store.prune(emptySet())
        assertEquals("keep", outside.readText())
    }

    @Test fun failedPublicationLeavesNoTargetAndAllowsRetry() = runBlocking {
        val artifact = EngineArtifact(env, store) { staging, target ->
            assertFalse(Files.exists(target))
            assertFalse(Files.getPosixFilePermissions(staging).contains(PosixFilePermission.OWNER_WRITE))
            throw IOException("publication failed")
        }
        try {
            artifact.stage(ref) { args -> populate(args); DroidcOutcome.Success(annotations()) }
            fail("publication should fail")
        } catch (_: IOException) { }
        assertFalse(store.dirFor(digest).exists())
        assertTrue(env.enginesDir.listFiles().orEmpty().isEmpty())

        assertEquals(digest, EngineArtifact(env).stage(ref) { args ->
            populate(args)
            DroidcOutcome.Success(annotations())
        })
        store.prune(emptySet())
    }

    @Test fun rejectsBadResultsAndCleansUp() = runBlocking {
        val values = listOf(null, JsonPrimitive(1), JsonPrimitive("2"), JsonPrimitive("+1"), JsonPrimitive(" 1"), JsonPrimitive("1.0"))
        for (value in values) {
            try {
                EngineArtifact(env).stage(ref) { args ->
                    populate(args)
                    DroidcOutcome.Success(if (value == null) JsonObject(emptyMap()) else annotations(value))
                }
                fail("accepted $value")
            } catch (_: java.io.IOException) { }
            assertFalse(store.dirFor(digest).exists())
            assertTrue(env.enginesDir.listFiles().orEmpty().isEmpty())
        }
    }

    @Test fun missingFilesAndPullFailureAreNeverInstalled() = runBlocking {
        for (omit in names) {
            try {
                EngineArtifact(env).stage(ref) { args ->
                    populate(args, omit)
                    DroidcOutcome.Success(annotations())
                }
                fail("accepted missing $omit")
            } catch (_: java.io.IOException) { }
            assertFalse(store.dirFor(digest).exists())
        }
        try {
            EngineArtifact(env).stage(ref) { args ->
                populate(args)
                DroidcOutcome.Failure(DroidcError(message = "signature"), "")
            }
            fail("accepted failed pull")
        } catch (_: java.io.IOException) { }
        assertTrue(env.enginesDir.listFiles().orEmpty().isEmpty())
    }

    @Test fun badDigestNeverInvokesPull() = runBlocking {
        store.markBad(digest)
        try {
            EngineArtifact(env).stage(ref) { fail("unexpected pull"); DroidcOutcome.Success(null) }
            fail("accepted bad digest")
        } catch (_: java.io.IOException) { }
    }

    @Test fun existingDestinationIsNeverOverwritten() = runBlocking {
        val target = store.dirFor(digest).apply { mkdirs() }
        File(target, "sentinel").writeText("keep")
        try {
            EngineArtifact(env).stage(ref) { fail("unexpected pull"); DroidcOutcome.Success(null) }
            fail("accepted existing destination")
        } catch (_: java.io.IOException) { }
        assertEquals("keep", File(target, "sentinel").readText())
    }

    @Test fun requiredFilesCannotBeSymlinks() = runBlocking {
        val outside = File(tmp.root, "outside").apply { writeText("keep") }
        try {
            EngineArtifact(env).stage(ref) { args ->
                populate(args, "libdroidc-guest.so")
                Files.createSymbolicLink(File(args.last(), "libdroidc-guest.so").toPath(), outside.toPath())
                DroidcOutcome.Success(annotations())
            }
            fail("accepted symlink")
        } catch (_: java.io.IOException) { }
        assertEquals("keep", outside.readText())
        assertFalse(store.dirFor(digest).exists())
    }

    @Test fun minimumSelkieVersionComesFromTheVerifiedAnnotations() = runBlocking {
        val rejected = listOf(null, JsonPrimitive(1), JsonPrimitive(""), JsonPrimitive("v0.1.0"), JsonPrimitive("0.1"),
            JsonPrimitive("0.1.0-mvp.2"), JsonPrimitive("0.1.0"), JsonPrimitive("1.0.0"))
        for (min in rejected) {
            try {
                EngineArtifact(env, store, "0.1.0-mvp.1").stage(ref) { args ->
                    populate(args)
                    DroidcOutcome.Success(annotations(minSelkie = min))
                }
                fail("accepted min-version $min")
            } catch (_: IOException) { }
            assertFalse(store.dirFor(digest).exists())
            assertTrue(env.enginesDir.listFiles().orEmpty().isEmpty())
        }
        for (min in listOf("0.1.0-mvp.1", "0.1.0-alpha", "0.0.9")) {
            assertEquals(digest, EngineArtifact(env, store, "0.1.0-mvp.1+g455770d").stage(ref) { args ->
                populate(args)
                DroidcOutcome.Success(annotations(minSelkie = JsonPrimitive(min)))
            })
            store.prune(emptySet())
        }
    }

    @Test fun callerCheckSeesAnnotationsAndCanReject() = runBlocking {
        var seen: JsonObject? = null
        try {
            EngineArtifact(env).stage(ref, accept = { seen = it; throw IOException("not newer") }) { args ->
                populate(args)
                DroidcOutcome.Success(annotations())
            }
            fail("accepted a rejected engine")
        } catch (_: IOException) { }
        assertEquals(annotations(), seen)
        assertFalse(store.dirFor(digest).exists())
        assertTrue(env.enginesDir.listFiles().orEmpty().isEmpty())
    }
}
