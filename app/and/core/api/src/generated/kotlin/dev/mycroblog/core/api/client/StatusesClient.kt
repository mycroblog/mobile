package dev.mycroblog.core.api.client

import dev.mycroblog.core.api.models.Status
import dev.mycroblog.core.api.models.StatusContext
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

public class StatusesClient(
  private val httpClient: HttpClient,
) {
  /**
   * Get a status
   * A status that the viewer may not see is a 404, the same as a missing one. An article comes
   * with its body in `content`. A post of the board of an event (`listEventBoard`) is seen only
   * by the users who read the board.
   *
   *
   * Parameters:
   * 	 @param id The ID of the status.
   *
   * Returns:
   * 	[NetworkResult.Success] with [dev.mycroblog.core.api.models.Status] if the request was successful.
   * 	[NetworkResult.Failure] with a [NetworkError] if the request failed.
   */
  public suspend fun getStatus(id: UUID, apiConfiguration: ApiConfiguration = ApiConfiguration()): NetworkResult<Status> {
    val basePath = apiConfiguration.basePath.trimEnd('/')
    val url = basePath + """/statuses/${id}"""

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

  /**
   * Get the thread around a status
   * The ancestors and descendants of a status that the viewer may see. A status that the
   * viewer may not see is a 404, the same as a missing one. For a remote status, any request,
   * an anonymous one included, may start fetching the rest of its thread from other servers;
   * a thread is fetched once at a time, 20 levels deep and at most 100 documents, so the
   * answer may grow on a later request.
   *
   *
   * Parameters:
   * 	 @param id The ID of the status.
   *
   * Returns:
   * 	[NetworkResult.Success] with [dev.mycroblog.core.api.models.StatusContext] if the request was successful.
   * 	[NetworkResult.Failure] with a [NetworkError] if the request failed.
   */
  public suspend fun getStatusContext(id: UUID, apiConfiguration: ApiConfiguration = ApiConfiguration()): NetworkResult<StatusContext> {
    val basePath = apiConfiguration.basePath.trimEnd('/')
    val url = basePath + """/statuses/${id}/context"""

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
