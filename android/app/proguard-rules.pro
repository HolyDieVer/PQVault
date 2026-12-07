# Rust exports resolve this exact JVM class and its native method names.
-keep class org.pqvault.app.NativeBridge { *; }

# Preserve explicit byte-array wiping and request/lease invalidation. These small
# classes may be renamed, but their bodies must not be optimized or inlined.
# Keeping VaultViewModel also preserves the Application constructor used by the
# AndroidViewModel factory through reflection. Nested classes own save callbacks.
-keep,allowobfuscation class org.pqvault.app.NativeSessionLease { *; }
-keep,allowobfuscation class org.pqvault.app.VaultSessionSaver { *; }
-keep,allowobfuscation class org.pqvault.app.SecretBuffer { *; }
-keep,allowobfuscation class org.pqvault.app.PasswordClipboard { *; }
-keep,allowobfuscation class org.pqvault.app.VaultViewModel { *; }
-keep,allowobfuscation class org.pqvault.app.VaultViewModel$* { *; }
-keep,allowobfuscation class org.pqvault.app.BiometricUnlock { *; }
-keep,allowobfuscation class org.pqvault.app.BiometricUnlock$Request { *; }
