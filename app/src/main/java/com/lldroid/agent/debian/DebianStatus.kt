package com.lldroid.agent.debian

sealed interface DebianStatus {
    data object NotInstalled : DebianStatus

    data class Installing(
        val stage: DebianStage,
        val progress: Float?,
        val message: String,
    ) : DebianStatus

    data class Ready(
        val abi: DebianAbi,
        val debianVersion: String,
        val rootfsBytes: Long,
    ) : DebianStatus

    data class Failed(val message: String) : DebianStatus
}

enum class DebianStage {
    DOWNLOADING,
    VERIFYING,
    EXTRACTING,
    PROVISIONING,
}

data class DebianResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false,
    val backend: String = "debian",
) {
    val ok: Boolean get() = exitCode == 0 && !timedOut
}
