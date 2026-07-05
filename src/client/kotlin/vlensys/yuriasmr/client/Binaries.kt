package vlensys.yuriasmr.client

import java.io.BufferedInputStream
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

object Binaries {
	private val os = System.getProperty("os.name").lowercase()
	private val arch = System.getProperty("os.arch").lowercase()
	private val windows = os.contains("win")
	private val mac = os.contains("mac") || os.contains("darwin")
	private val linux = os.contains("linux") || os.contains("nix")
	private val linuxArm64 = linux && arch == "aarch64"
	private val linuxArm32 = linux && arch == "arm"

	private const val YTDLP_WIN = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp.exe"
	private const val YTDLP_WIN_ARM64 = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_arm64.exe"
	private const val YTDLP_MAC = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_macos"
	private const val YTDLP_LINUX = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux"
	private const val YTDLP_LINUX_ARM64 = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux_aarch64"
	private const val YTDLP_LINUX_ARMV7L = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux_armv7l"
	private const val FFMPEG_WIN = "https://github.com/BtbN/FFmpeg-Builds/releases/latest/download/ffmpeg-master-latest-win64-gpl.zip"
	private const val FFMPEG_WIN_ARM64 = "https://github.com/BtbN/FFmpeg-Builds/releases/latest/download/ffmpeg-master-latest-winarm64-gpl.zip"
	private const val FFMPEG_LINUX_X86_64 = "https://github.com/BtbN/FFmpeg-Builds/releases/latest/download/ffmpeg-master-latest-linux64-gpl.tar.xz"
	private const val FFMPEG_LINUX_ARM64 = "https://github.com/BtbN/FFmpeg-Builds/releases/latest/download/ffmpeg-master-latest-linuxarm64-gpl.tar.xz"

	private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()

	private val binDir: Path get() = AsmrConfig.dir.resolve("bin")
	private val ytDlpFile: Path get() = binDir.resolve(when {
		windows && arch == "aarch64" -> "yt-dlp_arm64.exe"
		windows -> "yt-dlp.exe"
		else -> "yt-dlp"
	})
	private val ffmpegFile: Path get() = binDir.resolve(when {
		windows && arch == "aarch64" -> "ffmpeg_arm64.exe"
		windows -> "ffmpeg.exe"
		else -> "ffmpeg"
	})

	fun ytDlp(): String =
		AsmrConfig.ytDlpPath.ifBlank { if (Files.exists(ytDlpFile)) ytDlpFile.toString() else "yt-dlp" }

	fun ffmpeg(): String =
		AsmrConfig.ffmpegPath.ifBlank { if (Files.exists(ffmpegFile)) ffmpegFile.toString() else "ffmpeg" }

	fun installed(): Boolean =
		(AsmrConfig.ytDlpPath.isNotBlank() || Files.exists(ytDlpFile)) &&
			(AsmrConfig.ffmpegPath.isNotBlank() || Files.exists(ffmpegFile))

	fun ytDlpInstalled(): Boolean = AsmrConfig.ytDlpPath.isNotBlank() || Files.exists(ytDlpFile)

	fun ffmpegInstalled(): Boolean = AsmrConfig.ffmpegPath.isNotBlank() || Files.exists(ffmpegFile)

	fun uninstallYtDlp(): Boolean {
		repeat(5) {
			runCatching { Files.deleteIfExists(ytDlpFile) }
			if (!Files.exists(ytDlpFile)) return true
			runCatching { Thread.sleep(150) }
		}
		return !Files.exists(ytDlpFile)
	}

	fun updateYtDlp(): Boolean = runCatching {
		val proc = ProcessBuilder(ytDlp(), "-U")
			.redirectOutput(ProcessBuilder.Redirect.DISCARD)
			.redirectError(ProcessBuilder.Redirect.DISCARD)
			.start()
		proc.waitFor(120, TimeUnit.SECONDS) && proc.exitValue() == 0
	}.getOrDefault(false)

	fun install(log: (String) -> Unit): Boolean {
		Files.createDirectories(binDir)
		if (ytDlpInstalled()) {
			log("yt-dlp already here")
		} else {
			// Try to find yt-dlp on system first
			val foundYtDlp = findCommand("yt-dlp")
			if (foundYtDlp != null) {
				AsmrConfig.ytDlpPath = foundYtDlp
				log("yt-dlp found on system")
			} else {
				log("installing yt-dlp")
				download(ytDlpUrl(), ytDlpFile)
				if (!windows) makeExecutable(ytDlpFile)
				log("yt-dlp installed")
			}
		}
		if (ffmpegInstalled()) {
			log("ffmpeg already here")
		} else {
			log("installing ffmpeg")
			val ffOk = when {
				windows && arch == "aarch64" -> { installFfmpegWindowsArm64(); true }
				windows -> { installFfmpegWindows(); true }
				linuxArm64 -> { installFfmpegLinuxArm64(); true }
				linux -> { installFfmpegLinux(); true }
				mac -> { installFfmpegMacos(); true }
				else -> {
					val foundFfmpeg = findCommand("ffmpeg")
					if (foundFfmpeg != null) {
						AsmrConfig.ffmpegPath = foundFfmpeg
						true
					} else {
						false
					}
				}
			}
			log(if (ffOk) "ffmpeg installed" else "couldnt grab ffmpeg, install it urself (apt/brew install ffmpeg)")
		}
		AsmrConfig.save()
		log("done")
		return installed()
	}

	private fun ytDlpUrl(): String = when {
		windows && arch == "aarch64" -> YTDLP_WIN_ARM64
		windows -> YTDLP_WIN
		mac -> YTDLP_MAC
		linuxArm64 -> YTDLP_LINUX_ARM64
		linuxArm32 -> YTDLP_LINUX_ARMV7L
		else -> YTDLP_LINUX
	}

	private fun installFfmpegWindows() {
		val tmp = Files.createTempFile("ffmpeg", ".zip")
		try {
			download(FFMPEG_WIN, tmp)
			ZipInputStream(BufferedInputStream(Files.newInputStream(tmp))).use { zis ->
				var entry = zis.nextEntry
				while (entry != null) {
					if (!entry.isDirectory && entry.name.replace('\\', '/').endsWith("bin/ffmpeg.exe")) {
						Files.copy(zis, ffmpegFile, StandardCopyOption.REPLACE_EXISTING)
						return
					}
					entry = zis.nextEntry
				}
			}
		} finally {
			Files.deleteIfExists(tmp)
		}
	}

	private fun installFfmpegWindowsArm64() {
		val tmp = Files.createTempFile("ffmpeg", ".zip")
		try {
			download(FFMPEG_WIN_ARM64, tmp)
			ZipInputStream(BufferedInputStream(Files.newInputStream(tmp))).use { zis ->
				var entry = zis.nextEntry
				while (entry != null) {
					if (!entry.isDirectory && entry.name.replace('\\', '/').endsWith("bin/ffmpeg.exe")) {
						Files.copy(zis, ffmpegFile, StandardCopyOption.REPLACE_EXISTING)
						return
					}
					entry = zis.nextEntry
				}
			}
		} finally {
			Files.deleteIfExists(tmp)
		}
	}

	private fun installFfmpegLinux() {
		val tmp = Files.createTempFile("ffmpeg", ".tar.xz")
		try {
			download(FFMPEG_LINUX_X86_64, tmp)
			extractFromTarXz(tmp, "ffmpeg-master-latest-linux64-gpl/bin/ffmpeg")
		} finally {
			Files.deleteIfExists(tmp)
		}
	}

	private fun installFfmpegLinuxArm64() {
		val tmp = Files.createTempFile("ffmpeg", ".tar.xz")
		try {
			download(FFMPEG_LINUX_ARM64, tmp)
			extractFromTarXz(tmp, "ffmpeg-master-latest-linuxarm64-gpl/bin/ffmpeg")
		} finally {
			Files.deleteIfExists(tmp)
		}
	}

	private fun installFfmpegMacos() {
		// For macOS, try to use homebrew or provide clear instructions
		// As a fallback, we could add a macOS binary URL, but they're large and change often
		// For now, just set the path if brew has it
		if (onPath("ffmpeg")) {
			AsmrConfig.ffmpegPath = "ffmpeg"
		} else {
			// Try to find it via brew
			val brewPath = runCatching {
				val p = ProcessBuilder("brew", "--prefix", "ffmpeg")
					.redirectOutput(ProcessBuilder.Redirect.PIPE)
					.redirectError(ProcessBuilder.Redirect.DISCARD)
					.start()
				p.waitFor(10, TimeUnit.SECONDS)
				if (p.exitValue() == 0) {
					val prefix = p.inputStream.bufferedReader().readText().trim()
					"$prefix/bin/ffmpeg"
				} else null
			}.getOrNull()
			if (brewPath != null && Files.exists(Path.of(brewPath))) {
				AsmrConfig.ffmpegPath = brewPath
			}
		}
	}

	private fun download(url: String, target: Path) {
		val req = HttpRequest.newBuilder(URI.create(url)).header("User-Agent", "yuri-asmr").GET().build()
		val res = http.send(req, HttpResponse.BodyHandlers.ofInputStream())
		if (res.statusCode() != 200) throw IOException("http ${res.statusCode()} for $url")
		res.body().use { Files.copy(it, target, StandardCopyOption.REPLACE_EXISTING) }
	}

	private fun makeExecutable(p: Path) {
		runCatching {
			val perms = Files.getPosixFilePermissions(p).toMutableSet()
			perms.add(PosixFilePermission.OWNER_EXECUTE)
			perms.add(PosixFilePermission.GROUP_EXECUTE)
			perms.add(PosixFilePermission.OTHERS_EXECUTE)
			Files.setPosixFilePermissions(p, perms)
		}
	}

	private fun onPath(cmd: String): Boolean = runCatching {
		// Create a new ProcessBuilder with the command and inherit environment
		// This should work even if PATH is not fully set in the JVM
		val p = ProcessBuilder(cmd, "-version")
			.redirectOutput(ProcessBuilder.Redirect.DISCARD)
			.redirectError(ProcessBuilder.Redirect.DISCARD)
			.start()
		p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0
	}.getOrDefault(false)

	/**
	 * Enhanced check that also tries common locations if PATH lookup fails
	 * This helps on systems where PATH might not be properly inherited by the JVM
	 */
	private fun findCommand(cmd: String): String? {
		// First try the normal PATH lookup
		if (onPath(cmd)) return cmd

		// Try common system locations
		val commonPaths = listOf(
			"/usr/bin/$cmd",
			"/usr/local/bin/$cmd",
			"/bin/$cmd",
			"/opt/bin/$cmd",
			"/usr/lib/$cmd",
			"/usr/local/lib/$cmd"
		)

		for (path in commonPaths) {
			if (Files.exists(Path.of(path)) && Files.isExecutable(Path.of(path))) {
				return path
			}
		}

		// On Windows, also check Program Files
		if (windows) {
			val programFiles = System.getenv("ProgramFiles") ?: "C:\\Program Files"
			val programFilesX86 = System.getenv("ProgramFiles(x86)") ?: "C:\\Program Files (x86)"
			val windowsPaths = listOf(
				"$programFiles\\ffmpeg\\bin\\$cmd.exe",
				"$programFilesX86\\ffmpeg\\bin\\$cmd.exe",
				"$programFiles\\yt-dlp\\$cmd.exe",
				"$programFilesX86\\yt-dlp\\$cmd.exe"
			)
			for (path in windowsPaths) {
				if (Files.exists(Path.of(path))) {
					return path
				}
			}
		}

		return null
	}

	private fun extractFromTarXz(tarXzFile: Path, entryPath: String): Boolean = runCatching {
		// Try to use system tar command to extract just the ffmpeg binary
		val tarPath = if (onPath("tar")) "tar" else null
		if (tarPath != null) {
			// Extract the specific file to binDir, but strip the directory prefix
			// The entryPath is like "ffmpeg-master-latest-linux64-gpl/bin/ffmpeg"
			// We want to extract it to binDir/ffmpeg
			val proc = ProcessBuilder(
				tarPath, "-xJf", tarXzFile.toString(), "-C", binDir.toString(), entryPath
			)
				.redirectOutput(ProcessBuilder.Redirect.DISCARD)
				.redirectError(ProcessBuilder.Redirect.DISCARD)
				.start()
			val success = proc.waitFor(30, TimeUnit.SECONDS) && proc.exitValue() == 0
			if (success) {
				// The file was extracted to binDir/ffmpeg-master-latest-linux64-gpl/bin/ffmpeg
				// We need to move it to binDir/ffmpeg
				val extractedPath = binDir.resolve(entryPath)
				if (Files.exists(extractedPath)) {
					Files.move(extractedPath, ffmpegFile, StandardCopyOption.REPLACE_EXISTING)
					// Clean up the empty directories
					var parent = extractedPath.parent
					while (parent != binDir && Files.exists(parent)) {
						val children = Files.list(parent).use { it.count() }
						if (children == 0L) {
							Files.deleteIfExists(parent)
							parent = parent.parent
						} else {
							break
						}
					}
					makeExecutable(ffmpegFile)
					return@runCatching true
				}
			}
		}
		// Fallback: try to extract using Java's built-in capabilities
		// For now, just return false and the caller will show an error
		false
	}.getOrDefault(false)
}
