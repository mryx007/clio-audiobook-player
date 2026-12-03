package de.clio.features.cover.api

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.runner.RunWith
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@RunWith(AndroidJUnit4::class)
internal class CoverApiTest {

  @Test
  fun `parses the token and uses it to fetch cover results`(): Unit = runBlocking {
    val query = "unicorns"
    val token = "123-456"
    val image = "https://example.com/cover.jpg"
    val thumbnail = "https://example.com/thumbnail.jpg"
    val client = OkHttpClient.Builder()
      .addInterceptor { chain ->
        val request = chain.request()
        assertEquals(query, request.url.queryParameter("q"))
        val body = when (request.url.encodedPath) {
          "/" -> "vqd=$token&"
          "/i.js" -> {
            assertEquals(token, request.url.queryParameter("vqd"))
            """{"next":null,"results":[{"width":400,"height":400,"image":"$image","thumbnail":"$thumbnail"}]}"""
          }
          else -> error("Unexpected request path: ${request.url.encodedPath}")
        }
        Response.Builder()
          .request(request)
          .protocol(Protocol.HTTP_1_1)
          .code(200)
          .message("OK")
          .body(body.toResponseBody())
          .build()
      }
      .build()
    val api = CoverApi(object : CoverModule {}.internalApi(client))
    val actualToken = assertNotNull(api.token(query))
    assertEquals(token, actualToken)
    val result = api.search(query, actualToken).results.single()
    assertEquals(SearchResponse.ImageResult(400, 400, image, thumbnail), result)
  }
}
