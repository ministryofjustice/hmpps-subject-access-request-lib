package uk.gov.justice.digital.hmpps.subjectaccessrequest.alerting

import org.slf4j.LoggerFactory
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.bodyToMono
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
    description = "*Call to ${escape(destination)} failed:* ${escape(operation)}",
    fields = listOfNotNull(
      "Destination" to destination,
      "Operation" to operation,
      requestId?.let { "SAR ID" to it.toString() },
      serviceName?.let { "Service" to it },
    ).toMap(),
    footer = "Please investigate the service logs.",
  )

  fun sendAlert(
    title: String,
    description: String,
    fields: Map<String, String> = emptyMap(),
    footer: String? = null,
    icon: String? = null,
  ) {
    val payloadBase = mapOf(
      "text" to fallbackText(title, description, fields, footer),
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
          .bodyToMono<SlackResponse>()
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

  private fun fallbackText(title: String, description: String, fields: Map<String, String>, footer: String?) = buildList {
    addAll(
      listOf(
        title,
        plainText(description),
        "Environment: ${this@InternalServiceSlackAlertSender.environment}",
        "Source: ${this@InternalServiceSlackAlertSender.applicationName}",
      ),
    )
    fields.mapTo(this) { (name, value) -> "$name: $value" }
    addAll(listOfNotNull(footer))
  }.joinToString("\n")

  private fun blocks(
    title: String,
    icon: String?,
    description: String,
    fields: Map<String, String>,
    footer: String?,
  ): List<Map<String, Any>> {
    val sections = (listOf("Environment" to environment, "Source" to applicationName) + fields.toList())
      .chunked(MAX_SECTION_FIELDS)
      .mapIndexed { index, sectionFields ->
        buildMap {
          put("type", "section")
          if (index == 0) put("text", mrkdwn(description))
          put("fields", sectionFields.map { (name, value) -> mrkdwn("*${escape(name)}*\n${escape(value)}") })
        }
      }
      .take(MAX_FIELD_SECTIONS)

    return buildList {
      addAll(
        listOf(
          mapOf(
            "type" to "header",
            "text" to mapOf(
              "type" to "plain_text",
              "text" to listOfNotNull(title, icon).joinToString(" ").take(MAX_HEADER_LENGTH),
              "emoji" to true,
            ),
          ),
        ),
      )
      addAll(sections)
      addAll(
        listOfNotNull(
          footer?.let { mapOf("type" to "divider") },
          footer?.let {
            mapOf(
              "type" to "context",
              "elements" to listOf(
                this@InternalServiceSlackAlertSender.mrkdwn(
                  this@InternalServiceSlackAlertSender.escape(
                    it,
                  ),
                ),
              ),
            )
          },
        ),
      )
    }
  }

  private fun mrkdwn(text: String) = mapOf("type" to "mrkdwn", "text" to text.take(MAX_TEXT_LENGTH))

  private fun plainText(mrkdwn: String) = mrkdwn.replace("*", "").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

  private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

  private data class SlackResponse(val ok: Boolean = false, val error: String? = null)

  private companion object {
    private const val MAX_HEADER_LENGTH = 150
    private const val MAX_TEXT_LENGTH = 2000
    private const val MAX_SECTION_FIELDS = 10

    // Slack allows 50 blocks per message; reserve one for the header and two for the footer.
    private const val MAX_FIELD_SECTIONS = 47
    private val log = LoggerFactory.getLogger(InternalServiceSlackAlertSender::class.java)
  }
}
