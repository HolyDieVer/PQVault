package org.pqvault.app;

public final class NativeBridge {
    static { System.loadLibrary("pqvault_ffi"); }
    public static native long create(byte[] password);
    public static native long unlock(byte[] data, byte[] password);
    public static native String snapshot(long handle);
    public static native void upsert(long handle, String entryJson);
    public static native void remove(long handle, String entryId);
    public static native byte[] reveal(long handle, String entryId);
    public static native byte[] save(long handle);
    public static native void close(long handle);
    public static native byte[] share(long handle, byte[] recipientPublic, byte[] senderSeed, byte[] context);
    public static native long receiveShare(byte[] data, byte[] recipientSeed, byte[] trustedSenderPublic, byte[] context, byte[] newPassword);
}
