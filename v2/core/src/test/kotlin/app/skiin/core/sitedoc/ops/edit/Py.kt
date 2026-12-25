package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.sitedoc.ops.Fixtures
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

/** The project's Python (data-sources/pyenv, else python on PATH), or null when there is none. */
object Py {
    val exe: String? by lazy {
        val cands = listOfNotNull(
            Fixtures.file("data-sources/pyenv/Scripts/python.exe")?.absolutePath,
            Fixtures.file("data-sources/pyenv/bin/python")?.absolutePath,
            "python", "python3",
        )
        cands.firstOrNull { works(it) }
    }

    private fun works(p: String): Boolean = try {
        val pr = ProcessBuilder(p, "-I", "-c", "import json, sys; sys.exit(0)").redirectErrorStream(true).start()
        pr.inputStream.readBytes()
        pr.waitFor(20, TimeUnit.SECONDS) && pr.exitValue() == 0
    } catch (_: Exception) {
        false
    }

    /** Runs a tools script from the repo root; (exit code, stdout, stderr). */
    fun run(vararg args: String): Triple<Int, String, String> {
        val out = File.createTempFile("pyrun", ".out")
        val err = File.createTempFile("pyrun", ".err")
        try {
            val pr = ProcessBuilder(listOf(exe!!, "-I", "-X", "utf8") + args).directory(Fixtures.root)
                .redirectOutput(out).redirectError(err).start()
            if (!pr.waitFor(120, TimeUnit.SECONDS)) { pr.destroyForcibly(); throw AssertionError("python timed out: ${args.toList()}") }
            return Triple(pr.exitValue(), out.readText(Charsets.UTF_8), err.readText(Charsets.UTF_8))
        } finally {
            out.delete()
            err.delete()
        }
    }

    fun freePort(): Int = ServerSocket(0).use { it.localPort }
}
