package com.phoshdroid.app.proot

import com.phoshdroid.app.launch.GpuMode
import com.phoshdroid.app.launch.GpuModeRule
import java.io.File

/** Rootfs location and login entry point for the proot guest. */
data class ProcessResult(val exitCode: Int, val output: String)

interface ProcessRunner {
    fun run(command: List<String>, environment: Map<String, String> = emptyMap()): ProcessResult
    fun start(command: List<String>, environment: Map<String, String> = emptyMap()): Process
}

class SystemProcessRunner : ProcessRunner {
    override fun run(command: List<String>, environment: Map<String, String>): ProcessResult {
        val pb = ProcessBuilder(command)
        pb.redirectErrorStream(true)
        environment.forEach { (k, v) -> pb.environment()[k] = v }
        val process = pb.start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()
        return ProcessResult(exitCode, output)
    }

    override fun start(command: List<String>, environment: Map<String, String>): Process {
        val pb = ProcessBuilder(command)
        pb.redirectErrorStream(true)
        environment.forEach { (k, v) -> pb.environment()[k] = v }
        return pb.start()
    }
}

class ProotDistroManager(
    private val commandBuilder: ProotCommandBuilder,
    private val installedRootfsDir: File,
    private val distroName: String,
    private val processRunner: ProcessRunner = SystemProcessRunner(),
) {
    private val distroDir = File(installedRootfsDir, distroName)

    fun isInstalled(): Boolean = distroDir.exists() && distroDir.isDirectory

    fun login(
        startupScript: String,
        bindSdcard: Boolean = false,
        width: Int,
        height: Int,
        scale: Int,
        refreshMhz: Int,
        gpu: GpuMode = GpuMode.KGSL,
        gpuSource: String = GpuModeRule.SOURCE_SETTING,
        androidSystemBars: Boolean = true,
        lowMemory: Boolean = false,
        textFocusEnabled: Boolean = true,
        directDisplaySize: String? = null,
    ): Process {
        return processRunner.start(
            commandBuilder.buildLoginCommand(startupScript, bindSdcard),
            commandBuilder.buildEnvironment(
                width,
                height,
                scale,
                refreshMhz,
                bindSdcard,
                gpu,
                gpuSource,
                androidSystemBars = androidSystemBars,
                lowMemory = lowMemory,
                textFocusEnabled = textFocusEnabled,
                directDisplaySize = directDisplaySize,
            ),
        )
    }

    fun loginHeadless(
        startupScript: String = ProotCommandBuilder.HEADLESS_AI_SCRIPT,
        bindSdcard: Boolean = false,
        gpu: GpuMode = GpuMode.KGSL,
        gpuSource: String = GpuModeRule.SOURCE_SETTING,
    ): Process {
        return processRunner.start(
            commandBuilder.buildHeadlessCommand(startupScript, bindSdcard),
            commandBuilder.buildHeadlessEnvironment(bindSdcard, gpu, gpuSource),
        )
    }
}
