package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ManagedLockedArmActionStoreTest {
    private static final LockedArmActionCompiler.ArmPose POSE =
            LockedArmActionCompiler.ArmPose.of(149, 120, 90, 120);
    private static final byte[] SOURCE =
            "pinned-system-action".getBytes(StandardCharsets.UTF_8);
    private static final byte[] COMPILED =
            "validated-compiled-ubx".getBytes(StandardCharsets.UTF_8);

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void deterministicIdAndValidCacheHitAvoidSecondCompilation() throws Exception {
        Fixture fixture = fixture();

        ManagedLockedArmActionStore.PreparedAction first =
                fixture.store.prepare(POSE);
        ManagedLockedArmActionStore.PreparedAction second =
                fixture.store.prepare(POSE);

        assertEquals("alpha_locked_forward_test_pose", first.actionId());
        assertEquals(first.actionId(), second.actionId());
        assertEquals(first.file(), second.file());
        assertEquals(first.sha256(), second.sha256());
        assertEquals(1, fixture.compiler.compileCalls);
        assertArrayEquals(COMPILED, Files.readAllBytes(first.file().toPath()));
    }

    @Test
    public void persistedManifestAllowsASecondStoreInstanceToReuseCache() throws Exception {
        Fixture fixture = fixture();
        ManagedLockedArmActionStore.PreparedAction first =
                fixture.store.prepare(POSE);
        FakeCompiler replacementCompiler = new FakeCompiler();
        ManagedLockedArmActionStore replacement =
                new ManagedLockedArmActionStore(
                        fixture.customRoot,
                        fixture.manifest,
                        fixture.source,
                        replacementCompiler);

        replacement.reconcile();
        ManagedLockedArmActionStore.PreparedAction second =
                replacement.prepare(POSE);

        assertEquals(first.actionId(), second.actionId());
        assertEquals(first.sha256(), second.sha256());
        assertEquals(0, replacementCompiler.compileCalls);
        assertTrue(replacementCompiler.validateCalls > 0);
    }

    @Test
    public void corruptCacheIsRemovedAndRebuiltFromPinnedSource() throws Exception {
        Fixture fixture = fixture();
        ManagedLockedArmActionStore.PreparedAction first =
                fixture.store.prepare(POSE);
        Files.write(
                first.file().toPath(),
                "corrupt".getBytes(StandardCharsets.UTF_8));

        ManagedLockedArmActionStore.PreparedAction rebuilt =
                fixture.store.prepare(POSE);

        assertEquals(first.actionId(), rebuilt.actionId());
        assertEquals(2, fixture.compiler.compileCalls);
        assertArrayEquals(COMPILED, Files.readAllBytes(rebuilt.file().toPath()));
        assertEquals(sha256(COMPILED), rebuilt.sha256());
    }

    @Test
    public void reconcileFinishesInterruptedCorruptReplacementBeforeRebuild()
            throws Exception {
        Fixture fixture = fixture();
        String actionId = "alpha_locked_forward_test_pose";
        File finalFile = new File(fixture.customRoot, actionId + ".ubx");
        byte[] corrupt = "corrupt".getBytes(StandardCharsets.UTF_8);
        Files.write(finalFile.toPath(), corrupt);
        Files.write(
                fixture.manifest.toPath(),
                ("REPLACING\t" + actionId + "\t149:120:90:120\t"
                        + sha256(corrupt) + "\t" + finalFile.getName() + "\t\n")
                        .getBytes(StandardCharsets.UTF_8));

        fixture.store.reconcile();

        assertFalse(finalFile.exists());
        assertEquals("", new String(
                Files.readAllBytes(fixture.manifest.toPath()),
                StandardCharsets.UTF_8));

        ManagedLockedArmActionStore.PreparedAction rebuilt =
                fixture.store.prepare(POSE);
        assertTrue(rebuilt.file().isFile());
        assertEquals(1, fixture.compiler.compileCalls);
        assertArrayEquals(COMPILED, Files.readAllBytes(rebuilt.file().toPath()));
    }

    @Test
    public void sameKeyPreparationIsSerializedAndPublishedOnce() throws Exception {
        Fixture fixture = fixture();
        fixture.compiler.blockCompile = true;
        AtomicReference<ManagedLockedArmActionStore.PreparedAction> first =
                new AtomicReference<>();
        AtomicReference<ManagedLockedArmActionStore.PreparedAction> second =
                new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        Thread one = prepareThread(fixture.store, first, failure, "prepare-one");
        Thread two = prepareThread(fixture.store, second, failure, "prepare-two");
        one.start();
        assertTrue(fixture.compiler.compileEntered.await(1, TimeUnit.SECONDS));
        two.start();
        Thread.sleep(100L);

        assertEquals(1, fixture.compiler.compileCalls);
        fixture.compiler.releaseCompile.countDown();
        one.join(2_000L);
        two.join(2_000L);

        assertEquals(null, failure.get());
        assertFalse(one.isAlive());
        assertFalse(two.isAlive());
        assertEquals(1, fixture.compiler.compileCalls);
        assertEquals(first.get().file(), second.get().file());
        assertEquals(first.get().sha256(), second.get().sha256());
    }

    @Test
    public void preparePublishesOnlyFinalFileAndCleansUniqueTemporaryFiles() throws Exception {
        Fixture fixture = fixture();

        ManagedLockedArmActionStore.PreparedAction prepared =
                fixture.store.prepare(POSE);

        assertTrue(prepared.file().isFile());
        assertTrue(fixture.manifest.isFile());
        assertTrue(prepared.file().getName().endsWith(".ubx"));
        assertEquals(0, managedTempCount(fixture.customRoot));
        assertArrayEquals(COMPILED, Files.readAllBytes(prepared.file().toPath()));
    }

    @Test
    public void reconcilePreservesFilesThatAreNotOwnedByManifest() throws Exception {
        Fixture fixture = fixture();
        ManagedLockedArmActionStore.PreparedAction prepared =
                fixture.store.prepare(POSE);
        File staleTemp = new File(
                fixture.customRoot,
                ".alpha_locked_forward_test_pose.deadbeef.tmp");
        File unownedManagedLookingFinal = new File(
                fixture.customRoot,
                "alpha_locked_forward_not_in_manifest.ubx");
        File unrelatedTemp = new File(fixture.customRoot, ".other-feature.tmp");
        Files.write(staleTemp.toPath(), new byte[]{1});
        Files.write(unownedManagedLookingFinal.toPath(), new byte[]{2});
        Files.write(unrelatedTemp.toPath(), new byte[]{3});

        fixture.store.reconcile();

        assertTrue(staleTemp.exists());
        assertTrue(prepared.file().isFile());
        assertTrue(unownedManagedLookingFinal.isFile());
        assertTrue(unrelatedTemp.isFile());
    }

    @Test
    public void sourceShaMismatchFailsClosedBeforeCompileOrFilesystemMutation()
            throws Exception {
        File root = temporary.newFolder("custom-mismatch");
        File manifest = new File(temporary.getRoot(), "manifest-mismatch.json");
        FakeSource source = new FakeSource();
        source.expectedSha256 = sha256(
                "different-source".getBytes(StandardCharsets.UTF_8));
        FakeCompiler compiler = new FakeCompiler();
        ManagedLockedArmActionStore store =
                new ManagedLockedArmActionStore(root, manifest, source, compiler);

        try {
            store.prepare(POSE);
            fail("Expected pinned source SHA mismatch to fail closed");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().toLowerCase().contains("sha"));
        }

        assertEquals(0, compiler.compileCalls);
        assertFalse(manifest.exists());
        assertEquals(0, root.listFiles().length);
    }

    private Fixture fixture() throws Exception {
        File root = temporary.newFolder("custom");
        File manifest = new File(temporary.getRoot(), "managed-actions.json");
        FakeSource source = new FakeSource();
        FakeCompiler compiler = new FakeCompiler();
        return new Fixture(
                root,
                manifest,
                source,
                compiler,
                new ManagedLockedArmActionStore(root, manifest, source, compiler));
    }

    private static Thread prepareThread(
            ManagedLockedArmActionStore store,
            AtomicReference<ManagedLockedArmActionStore.PreparedAction> result,
            AtomicReference<Throwable> failure,
            String name) {
        return new Thread(() -> {
            try {
                result.set(store.prepare(POSE));
            } catch (Throwable error) {
                failure.compareAndSet(null, error);
            }
        }, name);
    }

    private static int managedTempCount(File root) {
        File[] files = root.listFiles((directory, name) ->
                (name.startsWith(".alpha_locked_forward_")
                        || name.startsWith("alpha_locked_forward_"))
                        && name.endsWith(".tmp"));
        return files == null ? 0 : files.length;
    }

    private static String sha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder output = new StringBuilder(digest.length * 2);
        for (byte value : digest) {
            output.append(String.format("%02x", value & 0xff));
        }
        return output.toString();
    }

    private static final class Fixture {
        private final File customRoot;
        private final File manifest;
        private final FakeSource source;
        private final FakeCompiler compiler;
        private final ManagedLockedArmActionStore store;

        private Fixture(
                File customRoot,
                File manifest,
                FakeSource source,
                FakeCompiler compiler,
                ManagedLockedArmActionStore store) {
            this.customRoot = customRoot;
            this.manifest = manifest;
            this.source = source;
            this.compiler = compiler;
            this.store = store;
        }
    }

    private static final class FakeSource
            implements ManagedLockedArmActionStore.SourceProvider {
        private String expectedSha256;

        private FakeSource() throws Exception {
            expectedSha256 = sha256(SOURCE);
        }

        @Override
        public byte[] read() {
            return Arrays.copyOf(SOURCE, SOURCE.length);
        }

        @Override
        public String expectedSha256() {
            return expectedSha256;
        }
    }

    private static final class FakeCompiler
            implements ManagedLockedArmActionStore.ActionCompiler {
        private int compileCalls;
        private int validateCalls;
        private boolean blockCompile;
        private final CountDownLatch compileEntered = new CountDownLatch(1);
        private final CountDownLatch releaseCompile = new CountDownLatch(1);

        @Override
        public ManagedLockedArmActionStore.Candidate compile(
                byte[] source,
                LockedArmActionCompiler.ArmPose pose) {
            compileCalls++;
            assertArrayEquals(SOURCE, source);
            if (blockCompile) {
                compileEntered.countDown();
                try {
                    if (!releaseCompile.await(1, TimeUnit.SECONDS)) {
                        throw new AssertionError("Timed out waiting to release compile");
                    }
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
            }
            return new ManagedLockedArmActionStore.Candidate(
                    "alpha_locked_forward_test_pose",
                    Arrays.copyOf(COMPILED, COMPILED.length));
        }

        @Override
        public void validate(byte[] candidate) {
            validateCalls++;
            if (!Arrays.equals(COMPILED, candidate)) {
                throw new IllegalArgumentException("invalid compiled UBX");
            }
        }
    }
}
