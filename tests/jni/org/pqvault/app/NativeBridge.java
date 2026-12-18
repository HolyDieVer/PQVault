package org.pqvault.app;

public final class NativeBridge {
    static { System.loadLibrary("pqvault_ffi"); }
    public static native byte[] pqcCreateKeys(byte[] password);
    public static native long pqcUnlockKeys(byte[] data, byte[] password);
    public static native byte[] pqcKeyFingerprints(long keyHandle);
    public static native void pqcCloseKeys(long keyHandle);
    public static native long create(long keyHandle);
    public static native long unlock(byte[] data, long keyHandle);
    public static native String snapshot(long handle);
    public static native void upsert(long handle, String entryJson);
    public static native void remove(long handle, String entryId);
    public static native byte[] reveal(long handle, String entryId);
    public static native byte[] generatePassword(int length, int types);
    public static native String addCategory(long handle, String name);
    public static native void upsertCategory(long handle, String categoryJson);
    public static native byte[] save(long handle);
    public static native void close(long handle);
    public static native byte[] share(long handle, byte[] recipientPublic, byte[] senderSeed, byte[] context);
    public static native long receiveShare(byte[] data, byte[] recipientSeed, byte[] trustedSenderPublic, byte[] context, long destinationKeyHandle);
}
