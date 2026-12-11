package com.lldroid.agent.debian

import android.os.Build

/**
 * Debian rootfs image and native runtime for one Android ABI.
 *
 * The rootfs is the official debuerreotype Debian 13 (trixie) slim image used
 * by the Debian container images. Every image is pinned by commit and SHA-256;
 * the download is verified before extraction.
 *
 * [qemuUser] marks ABIs for which a 16 KB aligned qemu-user binary is bundled:
 * only 64-bit ABIs are affected by 16 KB page-size Android devices.
 */
enum class DebianAbi(
    val androidAbi: String,
    val termuxAbi: String,
    val label: String,
    val commit: String,
    val bytes: Long,
    val sha256: String,
    val qemuUser: Boolean,
) {
    ARM64(
        androidAbi = "arm64-v8a",
        termuxAbi = "aarch64",
        label = "ARM64",
        commit = "cf1f4a45447842b45e9952e0f018ae734a7341c7",
        bytes = 30_200_282L,
        sha256 = "bbeda6b4abb749f743f4547ef5a28070a14de8caef211daa5afb78d5b5fa21ba",
        qemuUser = true,
    ),
    ARM(
        androidAbi = "armeabi-v7a",
        termuxAbi = "arm",
        label = "ARMv7",
        commit = "b0f3f8d58e227287884ef1a367c216e764de9de9",
        bytes = 26_262_460L,
        sha256 = "c720f3b38fb800619bf9fa0d867869c69ddd3a3f80e5316158c99a0cbe84f60f",
        qemuUser = false,
    ),
    X86(
        androidAbi = "x86",
        termuxAbi = "i686",
        label = "x86",
        commit = "5f9bbfae3e0dd9e478af5c146a5fab5ccf4b44dc",
        bytes = 31_357_919L,
        sha256 = "7fb9e5f471a439ab129e9fe258623bccb6c4da1d0313890202b55fd6b5839533",
        qemuUser = false,
    ),
    X86_64(
        androidAbi = "x86_64",
        termuxAbi = "x86_64",
        label = "x86_64",
        commit = "865e49bb5782df1fa4b4c4d8d474e3583b67bfda",
        bytes = 29_842_182L,
        sha256 = "40748add9f4f6f944f334cbfc286590d6e93f60fb06f6ee7ffa1b894080ad861",
        qemuUser = true,
    ),
    ;

    val url: String
        get() = "https://raw.githubusercontent.com/debuerreotype/docker-debian-artifacts/" +
            "$commit/trixie/slim/oci/blobs/rootfs.tar.gz"

    companion object {
        /** First supported ABI wins, so 64-bit devices prefer their 64-bit image. */
        fun forDevice(supportedAbis: Array<String> = Build.SUPPORTED_ABIS): DebianAbi? {
            for (abi in supportedAbis) {
                entries.firstOrNull { it.androidAbi == abi }?.let { return it }
            }
            return null
        }
    }
}
