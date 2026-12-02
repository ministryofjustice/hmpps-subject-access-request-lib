package uk.gov.justice.digital.hmpps.subjectaccessrequest.alerting

import org.slf4j.LoggerFactory
import org.springframework.web.reactive.function.client.WebClient
import java.time.Duration
import java.util.UUID

class InternalServiceSlackAlertSender(
  apiUrl: String,
  token: String,
  channelIds: List<String>,
  private val applicationName: String,
  private val environment: String,
) {
  private val client = WebClient.builder().baseUrl(apiUrl).defaultHeaders { it.setBearerAuth(token) }.build()
  private val recipients = channelIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

  init {
    require(token.isNotBlank()) { "Slack bot auth token must be configured" }
    require(recipients.isNotEmpty()) { "At least one HAAR Slack channel ID must be configured" }
  }

  fun sendServiceCallFailedAlert(destination: String, operation: String, requestId: UUID?, serviceName: String?) = sendAlert(
    title = "Subject Access Request: Internal Service Call Failed",
    icon = ":warning:",
    description = "A call between Subject Access Request services failed.",
    fields = listOfNotNull(
      "Destination" to destination,
      "Operation" to operation,
      requestId?.let { "SAR ID" to it.toString() },
      serviceName?.let { "Service" to it },
    ).toMap(),
    footer = "Please investigate the service logs.",
  )

  /**
   * Posts a Block Kit alert (header, description, fields grid and context footer) to every configured HAAR channel. The
   * plain text version is sent as the notification fallback. Delivery failures are logged and never thrown.
   */
  fun sendAlert(
    title: String,
    description: String,
    fields: Map<String, String> = emptyMap(),
    footer: String? = null,
    icon: String? = null,
  ) {
    val payloadBase = mapOf(
      "text" to fallbackText(title, fields, footer),
      "blocks" to blocks(title, icon, description, fields, footer),
      "mrkdwn" to false,
      "unfurl_links" to false,
      "unfurl_media" to false,
    )

    recipients.forEach { channel ->
      try {
        val response = client.post().uri("/chat.postMessage")
          .bodyValue(payloadBase + ("channel" to channel))
          .retrieve()
          .bodyToMono(SlackResponse::class.java)
          .block(Duration.ofSeconds(5))
        if (response?.ok != true) {
          log.error("Failed to send internal service call Slack alert to {}: {}", channel, response?.error ?: "empty response")
        }
      } catch (ex: Exception) {
        // Alert delivery must not replace the original failure being reported.
        log.error("Failed to send internal service call Slack alert to {}", channel, ex)
      }
    }
  }

  private fun fallbackText(title: String, fields: Map<String, String>, footer: String?) = (
    listOf(title, "Environment: $environment", "Source: $applicationName") +
      fields.map { (name, value) -> "$name: $value" } +
      listOfNotNull(footer)
    ).joinToString("\n")

  private fun blocks(
    title: String,
    icon: String?,
    description: String,
    fields: Map<String, String>,
    footer: String?,
  ): List<Map<String, Any>> {
    val section = mutableMapOf<String, Any>(
      "type" to "section",
      "text" to mrkdwn(description),
    )
    if (fields.isNotEmpty()) {
      section["fields"] = fields.entries.take(MAX_SECTION_FIELDS).map { (name, value) -> mrkdwn("*${escape(name)}*\n${escape(value)}") }
    }

    return listOf(
      mapOf(
        "type" to "header",
        "text" to mapOf("type" to "plain_text", "text" to listOfNotNull(title, icon).joinToString(" ").take(MAX_HEADER_LENGTH), "emoji" to true),
      ),
      section,
      mapOf("type" to "divider"),
      mapOf(
        "type" to "context",
        "elements" to listOfNotNull(
          footer?.let { mrkdwn(escape(it)) },
          mrkdwn("Environment: *${escape(environment)}* | Source: ${escape(applicationName)}"),
        ),
      ),
    )
  }

  private fun mrkdwn(text: String) = mapOf("type" to "mrkdwn", "text" to text.take(MAX_TEXT_LENGTH))

  private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

  private data class SlackResponse(val ok: Boolean = false, val error: String? = null)

  private companion object {
    private const val MAX_HEADER_LENGTH = 150
    private const val MAX_TEXT_LENGTH = 2000
    private const val MAX_SECTION_FIELDS = 10
    private val log = LoggerFactory.getLogger(InternalServiceSlackAlertSender::class.java)
  }
}
