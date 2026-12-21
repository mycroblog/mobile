package dev.mycroblog.core.api.client

import dev.mycroblog.core.api.models.MediaAttachment
import io.ktor.client.HttpClient
import io.ktor.client.call.NoTransformationFoundException
import io.ktor.client.call.body
import io.ktor.client.plugins.ResponseException
import io.ktor.client.request.`get`
import io.ktor.client.request.`header`
import io.ktor.client.request.headers
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.ktor.serialization.ContentConvertException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.io.IOException

public class MediaClient(
  private val httpClient: HttpClient,
) {
  /**
   * Get a media file that the user uploaded
   * Returns a media file of the authenticated user with its processing state. A file of
   * another account is a 404: other accounts see a file only as an attachment of a post.
   *
   *
   * Parameters:
   * 	 @param id The ID of the media file.
   *
   * Returns:
   * 	[NetworkResult.Success] with [dev.mycroblog.core.api.models.MediaAttachment] if the request was successful.
   * 	[NetworkResult.Failure] with a [NetworkError] if the request failed.
   */
  public suspend fun getMedia(id: UUID, apiConfiguration: ApiConfiguration = ApiConfiguration()): NetworkResult<MediaAttachment> {
    val basePath = apiConfiguration.basePath.trimEnd('/')
    val url = basePath + """/media/${id}"""

    return try {
      val response = httpClient.`get`(url) {
        `header`("Accept", "application/json")
        headers {
          apiConfiguration.customHeaders.forEach { (name, value) ->
            remove(name)
            append(name, value)
          }
        }
      }

      if (response.status.isSuccess()) {
        NetworkResult.Success(response.body())
      } else {
        val errorBody = response.bodyAsText().ifBlank { null }
        NetworkResult.Failure(NetworkError.Http(statusCode = response.status.value, statusDescription = response.status.description, body = errorBody))
      }
    } catch (e: ResponseException) {
      val status = e.response.status
      val body = runCatching { e.response.bodyAsText() }.getOrNull()?.ifBlank { null }
      NetworkResult.Failure(NetworkError.Http(status.value, status.description, body))
    } catch (e: IOException) {
      NetworkResult.Failure(NetworkError.Network(e))
    } catch (e: ContentConvertException) {
      NetworkResult.Failure(NetworkError.Serialization(e))
    } catch (e: NoTransformationFoundException) {
      NetworkResult.Failure(NetworkError.Serialization(e))
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      NetworkResult.Failure(NetworkError.Unknown(e))
    }
  }
}
