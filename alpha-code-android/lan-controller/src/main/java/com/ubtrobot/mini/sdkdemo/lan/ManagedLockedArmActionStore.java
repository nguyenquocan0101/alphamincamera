package com.ubtrobot.mini.sdkdemo.lan;

import android.system.Os;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Atomic, manifest-owned cache for compiled locked-forward UBX files. */
public final class ManagedLockedArmActionStore {
    static final String MANAGED_PREFIX = "alpha_locked_forward_";
    static final String SOURCE_SHA256 =
            "82420750B70B2D46D421CF872E885B2CF9C034DA427AF23B452A16D7FC7E5B5E";
    private static final String READY = "READY";
    private static final String PENDING = "PENDING";
    private static final String REPLACING = "REPLACING";

    public interface SourceProvider {
        byte[] read();

        String expectedSha256();
    }

    public interface ActionCompiler {
        Candidate compile(byte[] source, LockedArmActionCompiler.ArmPose pose);

        void validate(byte[] bytes);

        default String actionId(
                byte[] source,
                LockedArmActionCompiler.ArmPose pose) {
            return compile(source, pose).actionId();
        }
    }

    public static final class Candidate {
        private final String actionId;
        private final byte[] bytes;

        public Candidate(String actionId, byte[] bytes) {
            if (!isManagedId(actionId) || bytes == null || bytes.length == 0) {
                throw new IllegalArgumentException("valid managed action candidate is required");
            }
            this.actionId = actionId;
            this.bytes = bytes.clone();
        }

        public String actionId() {
            return actionId;
        }

        public byte[] bytes() {
            return bytes.clone();
        }
    }

    public static final class PreparedAction {
        private final String actionId;
        private final File file;
        private final String sha256;

        private PreparedAction(String actionId, File file, String sha256) {
            this.actionId = actionId;
            this.file = file;
            this.sha256 = sha256;
        }

        public String actionId() {
            return actionId;
        }

        public File file() {
            return file;
        }

        public String sha256() {
            return sha256;
        }
    }

    private final File customRoot;
    private final File manifestFile;
    private final SourceProvider sourceProvider;
    private final ActionCompiler compiler;
    private final Map<String, Candidate> candidatesByPose = new HashMap<>();

    public ManagedLockedArmActionStore(
            File customRoot,
            File manifestFile,
            SourceProvider sourceProvider,
            ActionCompiler compiler) {
        if (customRoot == null || manifestFile == null
                || sourceProvider == null || compiler == null) {
            throw new IllegalArgumentException("managed store dependencies are required");
        }
        this.customRoot = canonical(customRoot);
        this.manifestFile = canonical(manifestFile);
        this.sourceProvider = sourceProvider;
        this.compiler = compiler;
    }

    public static ManagedLockedArmActionStore forRobot(
            File sourceAction,
            File customRoot,
            File manifestFile) {
        if (sourceAction == null) {
            throw new IllegalArgumentException("source action is required");
        }
        File canonicalSource = canonical(sourceAction);
        return new ManagedLockedArmActionStore(
                customRoot,
                manifestFile,
                new SourceProvider() {
                    @Override
                    public byte[] read() {
                        return readAll(canonicalSource);
                    }

                    @Override
                    public String expectedSha256() {
                        return SOURCE_SHA256;
                    }
                },
                new ActionCompiler() {
                    @Override
                    public Candidate compile(
                            byte[] source,
                            LockedArmActionCompiler.ArmPose pose) {
                        if (!SOURCE_SHA256.equalsIgnoreCase(sha256(source))) {
                            throw new IllegalStateException(
                                    "move_forward_avatar source SHA-256 is not pinned");
                        }
                        LockedArmActionCompiler.Result result =
                                LockedArmActionCompiler.compile(source, pose, 13);
                        return new Candidate(
                                "alpha_" + result.getActionName(),
                                result.getBytes());
                    }

                    @Override
                    public String actionId(
                            byte[] source,
                            LockedArmActionCompiler.ArmPose pose) {
                        if (!SOURCE_SHA256.equalsIgnoreCase(sha256(source))) {
                            throw new IllegalStateException(
                                    "move_forward_avatar source SHA-256 is not pinned");
                        }
                        return "alpha_"
                                + LockedArmActionCompiler.actionName(source, pose, 13);
                    }

                    @Override
                    public void validate(byte[] bytes) {
                        UbxMiniCodec.parse(bytes);
                    }
                });
    }

    public synchronized String actionId(LockedArmActionCompiler.ArmPose pose) {
        if (pose == null) {
            throw new IllegalArgumentException("arm pose is required");
        }
        byte[] source = readPinnedSource();
        String actionId = compiler.actionId(source.clone(), pose);
        if (!isManagedId(actionId)) {
            throw new IllegalStateException("compiler returned an unmanaged action id");
        }
        return actionId;
    }

    public synchronized PreparedAction prepare(LockedArmActionCompiler.ArmPose pose) {
        ensureDirectory(customRoot);
        reconcile();
        Candidate candidate = candidateFor(pose);
        byte[] expectedBytes = candidate.bytes();
        compiler.validate(expectedBytes);
        String expectedHash = sha256(expectedBytes);
        File finalFile = managedFile(candidate.actionId(), ".ubx");
        Map<String, ManifestEntry> manifest = readManifest();
        ManifestEntry existing = manifest.get(candidate.actionId());

        if (existing != null && READY.equals(existing.state)
                && finalFile.isFile()
                && expectedHash.equals(sha256(readAll(finalFile)))) {
            byte[] cached = readAll(finalFile);
            compiler.validate(cached);
            return new PreparedAction(candidate.actionId(), finalFile, expectedHash);
        }

        if (finalFile.exists()) {
            if (existing == null || !READY.equals(existing.state)) {
                throw new IllegalStateException(
                        "refusing to replace an unowned managed action file");
            }
            String observedHash = sha256(readAll(finalFile));
            ManifestEntry replacement = new ManifestEntry(
                    REPLACING,
                    candidate.actionId(),
                    poseKey(pose),
                    observedHash,
                    finalFile.getName(),
                    "");
            manifest.put(candidate.actionId(), replacement);
            writeManifest(manifest);
            deleteOwnedFile(finalFile, candidate.actionId(), observedHash);
            candidate = compileFresh(pose);
            expectedBytes = candidate.bytes();
            compiler.validate(expectedBytes);
            expectedHash = sha256(expectedBytes);
            finalFile = managedFile(candidate.actionId(), ".ubx");
        }

        String tempName = candidate.actionId() + "." + UUID.randomUUID() + ".tmp";
        File tempFile = managedFile(tempName, "");
        manifest.put(candidate.actionId(), new ManifestEntry(
                PENDING,
                candidate.actionId(),
                poseKey(pose),
                expectedHash,
                finalFile.getName(),
                tempFile.getName()));
        writeManifest(manifest);
        writeAndSync(tempFile, expectedBytes);
        byte[] written = readAll(tempFile);
        compiler.validate(written);
        if (!expectedHash.equals(sha256(written))) {
            throw new IllegalStateException("managed action temp hash mismatch");
        }

        atomicRename(tempFile, finalFile);
        syncDirectoryBestEffort(customRoot);
        byte[] published = readAll(finalFile);
        compiler.validate(published);
        if (!expectedHash.equals(sha256(published))) {
            throw new IllegalStateException("managed action publish hash mismatch");
        }
        manifest.put(candidate.actionId(), new ManifestEntry(
                READY,
                candidate.actionId(),
                poseKey(pose),
                expectedHash,
                finalFile.getName(),
                ""));
        writeManifest(manifest);
        return new PreparedAction(candidate.actionId(), finalFile, expectedHash);
    }

    public synchronized void reconcile() {
        ensureDirectory(customRoot);
        Map<String, ManifestEntry> manifest = readManifest();
        boolean changed = false;
        for (ManifestEntry entry : new ArrayList<>(manifest.values())) {
            if (!isManagedId(entry.actionId)) {
                throw new IllegalStateException("manifest contains unmanaged action id");
            }
            File finalFile = managedFile(entry.fileName, "");
            if (REPLACING.equals(entry.state)) {
                if (finalFile.exists()) {
                    deleteOwnedFile(finalFile, entry.actionId, entry.sha256);
                }
                manifest.remove(entry.actionId);
                changed = true;
            } else if (PENDING.equals(entry.state)) {
                if (!entry.tempName.isEmpty()) {
                    File temp = managedFile(entry.tempName, "");
                    if (temp.isFile() && entry.sha256.equals(sha256(readAll(temp)))) {
                        deleteOwnedFile(temp, entry.actionId, entry.sha256);
                    }
                }
                if (finalFile.isFile()
                        && entry.sha256.equals(sha256(readAll(finalFile)))) {
                    compiler.validate(readAll(finalFile));
                    manifest.put(entry.actionId, new ManifestEntry(
                            READY,
                            entry.actionId,
                            entry.poseKey,
                            entry.sha256,
                            entry.fileName,
                            ""));
                } else {
                    manifest.remove(entry.actionId);
                }
                changed = true;
            } else if (!READY.equals(entry.state)) {
                throw new IllegalStateException("manifest contains unsupported state");
            }
        }
        if (changed) {
            writeManifest(manifest);
        }
    }

    private Candidate candidateFor(LockedArmActionCompiler.ArmPose pose) {
        if (pose == null) {
            throw new IllegalArgumentException("arm pose is required");
        }
        String key = poseKey(pose);
        Candidate cached = candidatesByPose.get(key);
        if (cached != null) {
            return cached;
        }
        byte[] source = readPinnedSource();
        for (ManifestEntry entry : readManifest().values()) {
            if (READY.equals(entry.state) && key.equals(entry.poseKey)) {
                File file = managedFile(entry.fileName, "");
                if (file.isFile() && entry.sha256.equals(sha256(readAll(file)))) {
                    byte[] bytes = readAll(file);
                    compiler.validate(bytes);
                    Candidate restored = new Candidate(entry.actionId, bytes);
                    candidatesByPose.put(key, restored);
                    return restored;
                }
            }
        }
        return compileFresh(pose, source, key);
    }

    private Candidate compileFresh(LockedArmActionCompiler.ArmPose pose) {
        byte[] source = readPinnedSource();
        return compileFresh(pose, source, poseKey(pose));
    }

    private byte[] readPinnedSource() {
        byte[] source = sourceProvider.read();
        if (source == null || source.length == 0) {
            throw new IllegalStateException("source action is unavailable");
        }
        String expectedSourceHash = sourceProvider.expectedSha256();
        if (expectedSourceHash == null
                || !expectedSourceHash.equalsIgnoreCase(sha256(source))) {
            throw new IllegalStateException("source action SHA-256 is not pinned");
        }
        return source;
    }

    private Candidate compileFresh(
            LockedArmActionCompiler.ArmPose pose,
            byte[] source,
            String key) {
        Candidate compiled = compiler.compile(source.clone(), pose);
        compiler.validate(compiled.bytes());
        candidatesByPose.put(key, compiled);
        return compiled;
    }

    private Map<String, ManifestEntry> readManifest() {
        if (!manifestFile.exists()) {
            return new LinkedHashMap<>();
        }
        LinkedHashMap<String, ManifestEntry> entries = new LinkedHashMap<>();
        String text = new String(readAll(manifestFile), StandardCharsets.UTF_8);
        if (text.isEmpty()) {
            return entries;
        }
        for (String line : text.split("\\n")) {
            if (line.isEmpty()) {
                continue;
            }
            String[] columns = line.split("\\t", -1);
            if (columns.length != 6) {
                throw new IllegalStateException("managed manifest is malformed");
            }
            ManifestEntry entry = new ManifestEntry(
                    columns[0], columns[1], columns[2],
                    columns[3], columns[4], columns[5]);
            if (!isManagedId(entry.actionId)
                    || !isSafeManagedName(entry.fileName)
                    || (!entry.tempName.isEmpty() && !isSafeManagedName(entry.tempName))) {
                throw new IllegalStateException("managed manifest path is invalid");
            }
            entries.put(entry.actionId, entry);
        }
        return entries;
    }

    private void writeManifest(Map<String, ManifestEntry> entries) {
        File parent = manifestFile.getParentFile();
        if (parent != null) {
            ensureDirectory(parent);
        }
        List<String> ids = new ArrayList<>(entries.keySet());
        Collections.sort(ids);
        StringBuilder text = new StringBuilder();
        for (String id : ids) {
            ManifestEntry entry = entries.get(id);
            text.append(entry.state).append('\t')
                    .append(entry.actionId).append('\t')
                    .append(entry.poseKey).append('\t')
                    .append(entry.sha256).append('\t')
                    .append(entry.fileName).append('\t')
                    .append(entry.tempName).append('\n');
        }
        File temp = new File(manifestFile.getPath() + ".tmp");
        writeAndSync(temp, text.toString().getBytes(StandardCharsets.UTF_8));
        atomicRename(temp, manifestFile);
        if (parent != null) {
            syncDirectoryBestEffort(parent);
        }
    }

    private File managedFile(String name, String suffix) {
        String fileName = name + suffix;
        if (!isSafeManagedName(fileName)) {
            throw new IllegalStateException("managed action file name is invalid");
        }
        File file = canonical(new File(customRoot, fileName));
        String rootPrefix = customRoot.getPath() + File.separator;
        if (!file.getPath().startsWith(rootPrefix)) {
            throw new IllegalStateException("managed action escaped custom root");
        }
        return file;
    }

    private void deleteOwnedFile(File file, String actionId, String expectedHash) {
        if (!isManagedId(actionId)
                || !isSafeManagedName(file.getName())
                || !file.isFile()
                || !expectedHash.equals(sha256(readAll(file)))) {
            throw new IllegalStateException("refusing to delete unverified managed file");
        }
        if (!file.delete()) {
            throw new IllegalStateException("unable to delete verified managed file");
        }
    }

    private static void atomicRename(File source, File target) {
        try {
            Os.rename(source.getPath(), target.getPath());
            return;
        } catch (Throwable error) {
            if (isAndroidRuntime()) {
                throw new IllegalStateException("atomic managed rename failed", error);
            }
            // Host unit tests have no Android Os implementation.
        }
        if (target.exists() && !target.delete()) {
            throw new IllegalStateException("unable to replace managed target");
        }
        if (!source.renameTo(target)) {
            throw new IllegalStateException("atomic managed rename failed");
        }
    }

    private static boolean isAndroidRuntime() {
        String runtimeName = System.getProperty("java.runtime.name", "");
        String virtualMachine = System.getProperty("java.vm.name", "");
        return runtimeName.toLowerCase().contains("android")
                || virtualMachine.toLowerCase().contains("dalvik")
                || virtualMachine.toLowerCase().contains("art");
    }

    private static void syncDirectoryBestEffort(File directory) {
        FileDescriptor descriptor = null;
        try {
            descriptor = Os.open(
                    directory.getPath(),
                    android.system.OsConstants.O_RDONLY,
                    0);
            Os.fsync(descriptor);
        } catch (Throwable ignored) {
            // Some host/runtime filesystems do not expose directory fsync.
        } finally {
            if (descriptor != null) {
                try {
                    Os.close(descriptor);
                } catch (Throwable ignored) {
                    // Best-effort durability only.
                }
            }
        }
    }

    private static void writeAndSync(File file, byte[] bytes) {
        try (FileOutputStream output = new FileOutputStream(file, false)) {
            output.write(bytes);
            output.flush();
            output.getFD().sync();
        } catch (IOException error) {
            throw new IllegalStateException("unable to write managed action", error);
        }
    }

    private static byte[] readAll(File file) {
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8_192];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) {
                    output.write(buffer, 0, read);
                }
            }
            return output.toByteArray();
        } catch (IOException error) {
            throw new IllegalStateException("unable to read managed action", error);
        }
    }

    static String sha256(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(bytes);
            StringBuilder encoded = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                encoded.append(String.format("%02x", value & 0xff));
            }
            return encoded.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static boolean isManagedId(String value) {
        return value != null
                && value.startsWith(MANAGED_PREFIX)
                && value.length() > MANAGED_PREFIX.length()
                && value.matches("[a-z0-9_]+");
    }

    private static boolean isSafeManagedName(String value) {
        return value != null
                && value.startsWith(MANAGED_PREFIX)
                && !value.contains("/")
                && !value.contains("\\")
                && !value.contains("..")
                && value.matches("[a-z0-9_.-]+");
    }

    private static void ensureDirectory(File directory) {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IllegalStateException("managed action directory is unavailable");
        }
    }

    private static File canonical(File file) {
        try {
            return file.getCanonicalFile();
        } catch (IOException error) {
            throw new IllegalArgumentException("unable to resolve managed path", error);
        }
    }

    private static final class ManifestEntry {
        private final String state;
        private final String actionId;
        private final String poseKey;
        private final String sha256;
        private final String fileName;
        private final String tempName;

        private ManifestEntry(
                String state,
                String actionId,
                String poseKey,
                String sha256,
                String fileName,
                String tempName) {
            this.state = state;
            this.actionId = actionId;
            this.poseKey = poseKey;
            this.sha256 = sha256;
            this.fileName = fileName;
            this.tempName = tempName;
        }
    }

    private static String poseKey(LockedArmActionCompiler.ArmPose pose) {
        return pose.angleForMotor(1) + ":"
                + pose.angleForMotor(2) + ":"
                + pose.angleForMotor(3) + ":"
                + pose.angleForMotor(4);
    }
}
