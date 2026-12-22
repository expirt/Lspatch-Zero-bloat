package org.matrix.vector.nativebridge;

public class SigBypass {
    public static native void enableOpenatHook(String origApkPath, String cacheApkPath);

    /**
     * Level 3. Instruments inline {@code svc} syscalls in the app's own native libraries so a packer
     * that reads its apk with a raw syscall -- bypassing the libc {@code __openat} redirect that
     * {@link #enableOpenatHook} installs -- is still pointed at the stored original. Must be called
     * after {@link #enableOpenatHook}, which records the apk paths this reuses.
     */
    public static native void enableSvcRedirect();

    /**
     * Level 4 (Seccomp). Installs an arm64 Seccomp-BPF filter trapping {@code openat}/{@code openat2}
     * via {@code SIGSYS} and redirecting reads of {@code origApkPath} to {@code cacheApkPath}
     * through an executable raw-syscall trampoline page. Zero libc inline hooks and zero app
     * {@code .text} instruction rewriting. Returns {@code true} if armed successfully.
     */
    public static native boolean enableSeccompRedirect(String origApkPath, String cacheApkPath);

    /**
     * Level 5 (Stealth). Redirects {@code openat}/{@code open}/{@code fopen} inside app-owned
     * native libraries via GOT/PLT entry patching without modifying libc or app {@code .text}.
     * Returns {@code true} if armed successfully.
     */
    public static native boolean enableStealthRedirect(String origApkPath, String cacheApkPath);
}
