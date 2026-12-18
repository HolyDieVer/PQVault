package org.pqvault.app;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.nio.file.Files;
import java.nio.file.Path;

public final class NativeSmoke {
    private static final String MASTER = "jni-test-only-master";
    private static final String ID = "22222222-2222-4222-8222-222222222222";
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static byte[] password() { return MASTER.getBytes(StandardCharsets.UTF_8); }
    private static void cleared(byte[] secret, String message) {
        check(Arrays.equals(secret, new byte[secret.length]), message);
    }
    private static void fails(Runnable operation, String message) {
        try { operation.run(); throw new AssertionError(message); }
        catch (IllegalStateException | IllegalArgumentException expected) {
            check(!expected.getMessage().contains(MASTER), "sanitized error");
        }
    }
    private static long key(byte[] packageBytes) {
        byte[] secret = password();
        long handle = NativeBridge.pqcUnlockKeys(packageBytes, secret);
        check(handle > 0, "positive key handle");
        cleared(secret, "JNI clears package password");
        return handle;
    }
    public static void main(String[] args) throws Exception {
        byte[] secret = password();
        byte[] packageBytes = NativeBridge.pqcCreateKeys(secret);
        cleared(secret, "JNI clears creation password");
        check(packageBytes.length == 320, "fixed owner package length");
        check(Arrays.equals(Arrays.copyOfRange(packageBytes, 20, 32), new byte[] {0, 0, 1, 0, 3, 0, 0, 0, 1, 0, 0, 0}), "production KDF defaults");
        long owner = key(packageBytes);
        byte[] fingerprints = NativeBridge.pqcKeyFingerprints(owner);
        check(fingerprints.length == 64, "public fingerprint output");
        long handle = NativeBridge.create(owner);
        check(handle > 0 && handle != owner, "distinct positive session handle");
        fails(() -> NativeBridge.pqcKeyFingerprints(owner), "consumed key accepted");
        fails(() -> NativeBridge.create(owner), "reused key accepted");
        fails(() -> NativeBridge.create(handle), "vault handle accepted as key");
        NativeBridge.upsert(handle, "{\"id\":\"" + ID + "\",\"title\":\"Synthetic\",\"username\":\"test-user\",\"password\":\"jni-test-only\",\"url\":\"https://example.invalid\",\"notes\":\"\",\"category\":null,\"created_at\":1,\"modified_at\":1}");
        String category = NativeBridge.addCategory(handle, "Synthetic group");
        NativeBridge.upsertCategory(handle, "{\"id\":\"" + category + "\",\"name\":\"Updated synthetic group\",\"icon_id\":\"bank\"}");
        check(NativeBridge.snapshot(handle).contains("Updated synthetic group"), "category JNI roundtrip");
        byte[] generated = NativeBridge.generatePassword(24, 15);
        check(generated.length == 24, "native generator length");
        Arrays.fill(generated, (byte) 0);
        String snapshot = NativeBridge.snapshot(handle);
        check(snapshot.contains("Synthetic") && !snapshot.contains("jni-test-only"), "redacted snapshot");
        byte[] revealed = NativeBridge.reveal(handle, ID);
        check(new String(revealed, StandardCharsets.UTF_8).equals("jni-test-only"), "selected reveal");
        Arrays.fill(revealed, (byte) 0);
        Path fixtures = Path.of("target/jni-smoke-fixtures");
        byte[] recipientPublic = Files.readAllBytes(fixtures.resolve("kem-public.bin"));
        byte[] recipientSeed = Files.readAllBytes(fixtures.resolve("kem-seed.bin"));
        byte[] senderPublic = Files.readAllBytes(fixtures.resolve("signature-public.bin"));
        byte[] senderSeed = Files.readAllBytes(fixtures.resolve("signature-seed.bin"));
        byte[] context = new byte[32]; Arrays.fill(context, (byte) 19);
        byte[] shared = NativeBridge.share(handle, recipientPublic, senderSeed, context);
        cleared(senderSeed, "JNI clears sender seed");
        long destination = key(packageBytes);
        long receiver = NativeBridge.receiveShare(shared, recipientSeed, senderPublic, context, destination);
        cleared(recipientSeed, "JNI clears recipient seed");
        fails(() -> NativeBridge.pqcKeyFingerprints(destination), "received destination key retained");
        check(NativeBridge.snapshot(receiver).contains("Synthetic"), "authenticated PQC transfer");
        byte[] receivedFile = NativeBridge.save(receiver);
        check(receivedFile[8] == 2 && receivedFile[9] == 0, "received session saves v2");
        NativeBridge.close(receiver);
        byte[] encrypted = NativeBridge.save(handle);
        byte[] second = NativeBridge.save(handle);
        check(encrypted[8] == 2 && encrypted[9] == 0, "main session saves v2");
        check(!Arrays.equals(encrypted, second), "fresh save material");
        NativeBridge.close(handle);
        fails(() -> NativeBridge.snapshot(handle), "locked handle accepted");
        byte[] copiedFile = Arrays.copyOf(encrypted, encrypted.length);
        long copied = NativeBridge.unlock(copiedFile, key(packageBytes));
        check(NativeBridge.snapshot(copied).contains("Synthetic"), "same-key copied file reopen");
        NativeBridge.close(copied);
        byte[] legacy = Files.readAllBytes(Path.of("tests/fixtures/legacy-icons-0.3.pqv"));
        byte[] tampered = Arrays.copyOf(encrypted, encrypted.length);
        tampered[tampered.length - 1] ^= 1;
        for (byte[] rejected : new byte[][] {legacy, tampered}) {
            long attempt = key(packageBytes);
            fails(() -> NativeBridge.unlock(rejected, attempt), "legacy/tampered file accepted");
            fails(() -> NativeBridge.pqcKeyFingerprints(attempt), "rejected file retained keys");
        }
        byte[] wrong = {1, 2, 3};
        fails(() -> NativeBridge.pqcUnlockKeys(packageBytes, wrong), "wrong package password accepted");
        cleared(wrong, "wrong password wiped");
        long restored = key(packageBytes);
        check(Arrays.equals(fingerprints, NativeBridge.pqcKeyFingerprints(restored)), "same restored owner");
        long reopened = NativeBridge.unlock(encrypted, restored);
        check(NativeBridge.snapshot(reopened).contains("Synthetic"), "persisted reopen");
        NativeBridge.remove(reopened, ID);
        check(!NativeBridge.snapshot(reopened).contains("Synthetic"), "remove entry");
        fails(() -> NativeBridge.reveal(reopened, ID), "removed entry revealed");
        NativeBridge.close(reopened);
        long closed = key(packageBytes);
        NativeBridge.pqcCloseKeys(closed);
        fails(() -> NativeBridge.create(closed), "closed key accepted");
        for (byte[] invalid : new byte[][] {new byte[0], new byte[319], new byte[321], new byte[1048576]}) {
            byte[] inputPassword = password();
            fails(() -> NativeBridge.pqcUnlockKeys(invalid, inputPassword), "invalid package length accepted");
            cleared(inputPassword, "password wiped on invalid package");
        }
        byte[] oversizeSecret = new byte[1048576]; Arrays.fill(oversizeSecret, (byte) 42);
        fails(() -> NativeBridge.pqcUnlockKeys(new byte[0], oversizeSecret), "oversize password accepted");
        cleared(oversizeSecret, "oversize secret wiped in bounded chunks");
        byte[] publicFailurePassword = password();
        fails(() -> NativeBridge.pqcUnlockKeys(null, publicFailurePassword), "null package accepted");
        cleared(publicFailurePassword, "secret wiped before unrelated public failure");
        for (byte[] invalid : new byte[][] {new byte[0], new byte[16781866], null}) {
            long attempt = key(packageBytes);
            fails(() -> NativeBridge.unlock(invalid, attempt), "invalid file accepted");
            fails(() -> NativeBridge.pqcKeyFingerprints(attempt), "failed unlock retained keys");
        }
        byte[] otherPackage = NativeBridge.pqcCreateKeys(password());
        long wrongOwner = key(otherPackage);
        fails(() -> NativeBridge.unlock(encrypted, wrongOwner), "wrong owner accepted");
        fails(() -> NativeBridge.pqcKeyFingerprints(wrongOwner), "wrong owner retained");
        byte[] invalidSenderSeed = new byte[32]; Arrays.fill(invalidSenderSeed, (byte) 42);
        fails(() -> NativeBridge.share(0, new byte[0], invalidSenderSeed, context), "invalid share accepted");
        cleared(invalidSenderSeed, "sender seed wiped before unrelated public failure");
        byte[] invalidRecipientSeed = new byte[64]; Arrays.fill(invalidRecipientSeed, (byte) 42);
        long failedDestination = key(packageBytes);
        fails(() -> NativeBridge.receiveShare(new byte[0], invalidRecipientSeed, new byte[0], context, failedDestination), "invalid receive accepted");
        cleared(invalidRecipientSeed, "recipient seed wiped before unrelated public failure");
        fails(() -> NativeBridge.pqcKeyFingerprints(failedDestination), "failed receive retained keys");
        long[] owners = new long[8];
        for (int i = 0; i < owners.length; i++) owners[i] = key(packageBytes);
        byte[] limitPassword = password();
        fails(() -> NativeBridge.pqcUnlockKeys(packageBytes, limitPassword), "key limit exceeded");
        cleared(limitPassword, "password wiped on capacity failure");
        long[] sessions = new long[8];
        for (int i = 0; i < owners.length; i++) sessions[i] = NativeBridge.create(owners[i]);
        long creatingAtLimit = key(packageBytes);
        fails(() -> NativeBridge.create(creatingAtLimit), "session limit exceeded");
        fails(() -> NativeBridge.pqcKeyFingerprints(creatingAtLimit), "capacity failure retained keys");
        long openingAtLimit = key(packageBytes);
        fails(() -> NativeBridge.unlock(encrypted, openingAtLimit), "unlock session limit exceeded");
        fails(() -> NativeBridge.pqcKeyFingerprints(openingAtLimit), "unlock capacity failure retained keys");
        for (long session : sessions) NativeBridge.close(session);
        System.out.println("JNI smoke: owner packages, bounded consumed handles, CRUD, PQC v2 save/reopen, transfer and failure wiping PASS");
    }
}
