# Rust exports resolve this exact JVM class and its native method names.
-keep class org.pqvault.app.NativeBridge { *; }

# Preserve explicit byte-array wiping and request/lease invalidation. These small
# classes may be renamed, but their bodies must not be optimized or inlined.
# Keeping VaultViewModel also preserves the Application constructor used by the
# AndroidViewModel factory through reflection. Nested classes own save callbacks.
# Its preparePqcKeys(byte[]), verifyPqcKeys(byte[]) and unlock(byte[]) entry points
# and asynchronous bodies retain lease/finishPassword wiping and key cleanup.
-keep,allowobfuscation class org.pqvault.app.NativeSessionLease { *; }
-keep,allowobfuscation class org.pqvault.app.VaultSessionSaver { *; }
-keep,allowobfuscation class org.pqvault.app.SecretBuffer { *; }
-keep,allowobfuscation class org.pqvault.app.PasswordClipboard { *; }
-keep,allowobfuscation class org.pqvault.app.VaultViewModel { *; }
-keep,allowobfuscation class org.pqvault.app.VaultViewModel$* { *; }
# Main v2 has no biometric unlock. Unused biometric classes may be removed;
# all live package-password paths and their asynchronous lease cleanup stay above.
