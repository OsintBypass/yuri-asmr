package vlensys.yuriasmr.client

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * Client for searching and streaming from archive.org
 * Uses the archive.org Advanced Search API
 */
object ArchiveOrg {
	private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()
	private const val SEARCH_API = "https://archive.org/advancedsearch.php"

	/**
	 * Search for ASMR content on archive.org
	 * Returns a list of (title, directAudioUrl) pairs
	 */
	fun search(query: String, maxResults: Int = 15): List<Pair<String, String>> {
		val params = buildMap {
			put("q", "$query AND (subject:ASMR OR title:ASMR)")
			put("fl[]", "identifier,title")
			put("rows", maxResults.toString())
			put("output", "json")
			put("and[]", "mediatype:audio")
		}

		val queryString = params.entries.joinToString("&") { (k, v) -> "$k=$v" }
		val url = "$SEARCH_API?$queryString"

		return try {
			val request = HttpRequest.newBuilder(URI.create(url))
				.header("User-Agent", "yuri-asmr")
				.GET()
				.build()
			val response = http.send(request, HttpResponse.BodyHandlers.ofString())
			if (response.statusCode() != 200) return emptyList()
			parseResponse(response.body())
		} catch (e: Exception) {
			emptyList()
		}
	}

	/**
	 * Parse the JSON response from archive.org
	 */
	private fun parseResponse(json: String): List<Pair<String, String>> {
		val results = mutableListOf<Pair<String, String>>()
		
		val docsStart = json.indexOf("\"docs\":[")
		if (docsStart == -1) return results
		
		val bracketStart = json.indexOf('[', docsStart)
		if (bracketStart == -1) return results
		
		var depth = 1
		var endIndex = bracketStart + 1
		while (endIndex < json.length && depth > 0) {
			when (json[endIndex]) {
				'[' -> depth++
				']' -> depth--
			}
			endIndex++
		}
		
		if (depth != 0) return results
		
		val docsJson = json.substring(bracketStart, endIndex)
		val docStrings = docsJson.split("},".toRegex())
		
		for (docStr in docStrings) {
			val cleanDoc = docStr.trim().trimStart('[').trimEnd(']').trim()
			if (cleanDoc.isEmpty()) continue
			
			// Use simple string operations instead of regex to avoid escaping issues
			val identifier = extractJsonValue(cleanDoc, "identifier") ?: continue
			val title = extractJsonValue(cleanDoc, "title") ?: identifier
			
			val audioUrl = "https://archive.org/download/$identifier/$identifier.mp3"
			results.add(title to audioUrl)
		}
		
		return results
	}

	/**
	 * Extract a value from a JSON string like {"key": "value", ...}
	 */
	private fun extractJsonValue(json: String, key: String): String? {
		val keyStart = json.indexOf("\"$key\":\"")
		if (keyStart == -1) return null
		
		val valueStart = json.indexOf('"', keyStart + key.length + 4)
		if (valueStart == -1) return null
		
		val valueEnd = json.indexOf('"', valueStart + 1)
		if (valueEnd == -1) return null
		
		return json.substring(valueStart + 1, valueEnd)
	}

	/**
	 * Get direct download URL for an archive.org identifier
	 */
	fun getAudioUrl(identifier: String): String? {
		val formats = listOf("mp3", "ogg", "flac", "m4a", "wav")
		for (format in formats) {
			val url = "https://archive.org/download/$identifier/$identifier.$format"
			if (urlExists(url)) return url
		}
		if (urlExists("https://archive.org/download/$identifier/$identifier")) {
			return "https://archive.org/download/$identifier/$identifier"
		}
		return null
	}

	/**
	 * Check if a URL exists
	 */
	private fun urlExists(url: String): Boolean {
		return try {
			val request = HttpRequest.newBuilder(URI.create(url))
				.header("User-Agent", "yuri-asmr")
				.method("HEAD", HttpRequest.BodyPublishers.noBody())
				.build()
			val response = http.send(request, HttpResponse.BodyHandlers.discarding())
			response.statusCode() == 200
		} catch (e: Exception) {
			false
		}
	}
}
