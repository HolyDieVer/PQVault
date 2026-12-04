package org.pqvault.app;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class NativeSmoke {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        byte[] password = "jni-test-only-master".getBytes(StandardCharsets.UTF_8);
        long handle = NativeBridge.create(password);
        check(handle > 0, "positive session handle");
        check(Arrays.equals(password, new byte[password.length]), "JNI clears caller password");
        NativeBridge.upsert(handle, "{\"id\":\"22222222-2222-4222-8222-222222222222\",\"title\":\"Synthetic\",\"username\":\"test-user\",\"password\":\"jni-test-only\",\"url\":\"https://example.invalid\",\"notes\":\"\",\"category\":null,\"created_at\":1,\"modified_at\":1}");
        String snapshot = NativeBridge.snapshot(handle);
        check(snapshot.contains("Synthetic") && !snapshot.contains("jni-test-only"), "redacted snapshot");
        byte[] revealed = NativeBridge.reveal(handle, "22222222-2222-4222-8222-222222222222");
        check(new String(revealed, StandardCharsets.UTF_8).equals("jni-test-only"), "selected reveal");
        Arrays.fill(revealed, (byte) 0);
        byte[] encrypted = NativeBridge.save(handle);
        NativeBridge.close(handle);
        try { NativeBridge.snapshot(handle); throw new AssertionError("locked handle accepted"); }
        catch (IllegalStateException expected) { check(!expected.getMessage().contains("master"), "sanitized error"); }
        try { NativeBridge.unlock(encrypted, new byte[] {1, 2, 3}); throw new AssertionError("wrong password accepted"); }
        catch (IllegalStateException expected) { }
        long reopened = NativeBridge.unlock(encrypted, "jni-test-only-master".getBytes(StandardCharsets.UTF_8));
        check(NativeBridge.snapshot(reopened).contains("Synthetic"), "persisted reopen");
        NativeBridge.close(reopened);
        System.out.println("JNI smoke: create, redaction, reveal, save, lock, wrong password, reopen PASS");
    }
}
