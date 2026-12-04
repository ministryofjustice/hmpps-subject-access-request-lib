package uk.gov.justice.digital.hmpps.subjectaccessrequest.alerting

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.absent
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.options
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.util.UUID

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(OutputCaptureExtension::class)
class InternalServiceSlackAlertSenderTest {
  private val slack = WireMockServer(options().dynamicPort())
  private val requestId = UUID.randomUUID()

  @BeforeAll
  fun start() {
    slack.start()
  }

  @AfterAll
  fun stop() {
    slack.stop()
  }

  @BeforeEach
  fun reset() {
    slack.resetAll()
  }

  private fun sender(channels: List<String> = listOf("HAAR_CHANNEL", " HAAR_CHANNEL ")) = InternalServiceSlackAlertSender(
    slack.baseUrl(),
    "test-token",
    channels,
    "sar-worker",
    "test",
  )

  @Test
  fun `should send block alert with plain text fallback only to configured HAAR channels without duplicates`(output: CapturedOutput) {
    slack.stubFor(post(urlEqualTo("/chat.postMessage")).willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""{"ok":true}""")))

    sender().sendServiceCallFailedAlert("SAR HTML renderer", "render", requestId, "test-service")

    slack.verify(
      1,
      postRequestedFor(urlEqualTo("/chat.postMessage"))
        .withHeader("Authorization", equalTo("Bearer test-token"))
        .withRequestBody(matchingJsonPath("$.channel", equalTo("HAAR_CHANNEL")))
        .withRequestBody(matchingJsonPath("$.mrkdwn", equalTo("false")))
        .withRequestBody(
          matchingJsonPath(
            "$.text",
            equalTo(
              "Subject Access Request: Internal Service Call Failed\nCall to SAR HTML renderer failed: render\nEnvironment: test\nSource: sar-worker\n" +
                "Destination: SAR HTML renderer\nOperation: render\nSAR ID: $requestId\nService: test-service\n" +
                "Please investigate the service logs.",
            ),
          ),
        )
        .withRequestBody(matchingJsonPath("$.blocks[0].type", equalTo("header")))
        .withRequestBody(matchingJsonPath("$.blocks[0].text.text", equalTo("Subject Access Request: Internal Service Call Failed :warning:")))
        .withRequestBody(matchingJsonPath("$.blocks[1].type", equalTo("section")))
        .withRequestBody(matchingJsonPath("$.blocks[1].text.text", equalTo("*Call to SAR HTML renderer failed:* render")))
        .withRequestBody(matchingJsonPath("$.blocks[1].fields.length()", equalTo("6")))
        .withRequestBody(matchingJsonPath("$.blocks[1].fields[0].text", equalTo("*Environment*\ntest")))
        .withRequestBody(matchingJsonPath("$.blocks[1].fields[1].text", equalTo("*Source*\nsar-worker")))
        .withRequestBody(matchingJsonPath("$.blocks[1].fields[2].text", equalTo("*Destination*\nSAR HTML renderer")))
        .withRequestBody(matchingJsonPath("$.blocks[3].type", equalTo("context")))
        .withRequestBody(matchingJsonPath("$.blocks[3].elements[0].text", equalTo("Please investigate the service logs."))),
    )
    assertThat(output.all).doesNotContain("Failed to send internal service call Slack alert")
  }

  @Test
  fun `should send generic alert with title description fields and footer`() {
    slack.stubFor(post(urlEqualTo("/chat.postMessage")).willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""{"ok":true}""")))

    sender(listOf("HAAR_CHANNEL")).sendAlert(
      title = "Subject Access Request: PDF Too Large",
      description = "The generated report exceeded the size threshold.",
      fields = mapOf("SAR ID" to requestId.toString(), "Size" to "60MB <limit 50MB>"),
      footer = "Please investigate.",
    )

    slack.verify(
      1,
      postRequestedFor(urlEqualTo("/chat.postMessage"))
        .withRequestBody(matchingJsonPath("$.channel", equalTo("HAAR_CHANNEL")))
        .withRequestBody(
          matchingJsonPath(
            "$.text",
            equalTo("Subject Access Request: PDF Too Large\nThe generated report exceeded the size threshold.\nEnvironment: test\nSource: sar-worker\nSAR ID: $requestId\nSize: 60MB <limit 50MB>\nPlease investigate."),
          ),
        )
        .withRequestBody(matchingJsonPath("$.blocks[0].text.text", equalTo("Subject Access Request: PDF Too Large")))
        .withRequestBody(matchingJsonPath("$.blocks[1].text.text", equalTo("The generated report exceeded the size threshold.")))
        .withRequestBody(matchingJsonPath("$.blocks[1].fields[3].text", equalTo("*Size*\n60MB &lt;limit 50MB&gt;")))
        .withRequestBody(matchingJsonPath("$.blocks[3].elements[0].text", equalTo("Please investigate."))),
    )
  }

  @Test
  fun `should split overflow fields into additional section blocks`() {
    slack.stubFor(
      post(urlEqualTo("/chat.postMessage"))
        .willReturn(
          aResponse()
            .withHeader("Content-Type", "application/json")
            .withBody("""{"ok":true}"""),
        ),
    )

    sender(listOf("HAAR_CHANNEL")).sendAlert(
      title = "Title",
      description = "Description",
      fields = (1..9).associate { "Field $it" to "Value $it" },
      footer = "Footer",
    )

    slack.verify(
      1,
      postRequestedFor(urlEqualTo("/chat.postMessage"))
        .withRequestBody(matchingJsonPath("$.blocks[1].fields.length()", equalTo("10")))
        .withRequestBody(matchingJsonPath("$.blocks[1].text.text", equalTo("Description")))
        .withRequestBody(matchingJsonPath("$.blocks[2].type", equalTo("section")))
        .withRequestBody(matchingJsonPath("$.blocks[2].fields.length()", equalTo("1")))
        .withRequestBody(matchingJsonPath("$.blocks[2].fields[0].text", equalTo("*Field 9*\nValue 9")))
        .withRequestBody(matchingJsonPath("$.blocks[2].text", absent()))
        .withRequestBody(matchingJsonPath("$.blocks[3].type", equalTo("divider"))),
    )
  }

  @Test
  fun `should log Slack rejection and continue to other HAAR channels`(output: CapturedOutput) {
    slack.stubFor(post(urlEqualTo("/chat.postMessage")).willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""{"ok":false,"error":"channel_not_found"}""")))

    assertDoesNotThrow {
      sender(listOf("HAAR_ONE", "HAAR_TWO")).sendServiceCallFailedAlert("SAR HTML renderer", "render", requestId, "test-service")
    }

    slack.verify(2, postRequestedFor(urlEqualTo("/chat.postMessage")))
    assertThat(output.all).contains("channel_not_found")
  }

  @Test
  fun `should not propagate Slack HTTP errors or prevent other recipients being attempted`() {
    slack.stubFor(post(urlEqualTo("/chat.postMessage")).willReturn(aResponse().withStatus(500)))

    assertDoesNotThrow {
      sender(listOf("HAAR_ONE", "HAAR_TWO")).sendServiceCallFailedAlert("SAR HTML renderer", "render", requestId, "test-service")
    }

    slack.verify(2, postRequestedFor(urlEqualTo("/chat.postMessage")))
  }

  @Test
  fun `should reject missing HAAR channel configuration`() {
    assertThrows<IllegalArgumentException> { sender(listOf(" ")) }
  }
}
